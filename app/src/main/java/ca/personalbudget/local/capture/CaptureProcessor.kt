package ca.personalbudget.local.capture

import androidx.room.withTransaction
import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.*
import kotlinx.coroutines.CancellationException

/** A user-defined rule may route an alert, but conflicting rules or mismatched
 * currencies must never silently attach it to an arbitrary account. */
object CaptureRouting {
    data class Decision(val account:FinancialAccount?,val category:String?,val kind:String?,val merchant:String?,val conflict:Boolean,val reason:String="")
    fun maskedMatch(text:String,suffix:String):Boolean {
        if(!suffix.matches(Regex("[0-9]{4}")))return false
        val end=Regex.escape(suffix)
        return Regex("""(?i)\b(?:account|acct|card|visa|mastercard)\b[^\n$]{0,45}?(?:ending(?:\s+in)?\s*[:#-]?\s*|[x*•●]{2,}[0-9x*•● -]{0,20})$end(?![0-9])""").containsMatchIn(text)
    }
    private val prefixes=mapOf(
        "SCOTIA" to Regex("""(?i)\b(?:scotiabank|scotia|bank of nova scotia)\b"""),
        "TD" to Regex("""(?i)\b(?:td|td canada trust|toronto.dominion)\b"""),
        "CIBC" to Regex("""(?i)\b(?:cibc|canadian imperial bank of commerce)\b"""),
        "WS" to Regex("""(?i)\b(?:wealthsimple|wealth simple)\b"""))
    private fun bank(text:String)=prefixes.filterValues{it.containsMatchIn(text)}.keys.singleOrNull()
    private fun sourceBank(source:String)=when(source){
        CaptureSources.SCOTIA->"SCOTIA";CaptureSources.TD_CANADA,CaptureSources.TD_MYSPEND->"TD"
        "com.cibc.android.mobi"->"CIBC";"com.wealthsimple.trade"->"WS";else->null
    }
    private fun accountBank(a:FinancialAccount)=bank(a.institution).takeUnless{a.institution.isBlank()}?:bank(a.name)
    private fun accountTypes(text:String,row:NotificationRow):Set<String>? {
        // Explicit account wording, not general merchant words; Interac is not a credit-card charge.
        val context=text.replace(row.description,"",ignoreCase=true)
        val types=mutableSetOf<String>()
        if(Regex("""(?i)\b(?:chequing|checking|debit card)\b""").containsMatchIn(context))types.add("CHEQUING")
        if(Regex("""(?i)\bsavings(?: account)?\b""").containsMatchIn(context))types.add("SAVINGS")
        if(Regex("""(?i)\b(?:credit card|visa|mastercard|costco world)\b""").containsMatchIn(context)||Regex("""(?i)\bCIBC\s+COSTCO\s+WORLD\b""").containsMatchIn(text))types.add("CREDIT_CARD")
        if(Regex("""(?i)\b(?:tfsa|rrsp|fhsa|investment account)\b""").containsMatchIn(context))types.add("INVESTMENT")
        if(types.size==1)return types
        if(types.size>1)return emptySet()
        if(row.kindHint=="TRANSFER"&&(row.description.contains("E-Transfer",true)||row.description.startsWith("E-TFR",true)||row.description.contains("Interac",true)))
            return setOf("CHEQUING","SAVINGS","CASH")
        return null
    }
    fun decide(source:String,text:String,row:NotificationRow,accounts:List<FinancialAccount>,rules:List<CaptureRule>,default:FinancialAccount?):Decision {
        // For batches, callers pass row-local text rather than all five merchant lines.
        val matched=rules.filter{AdvancedPlanning.valid(it)&&(it.source==source||it.source=="ALL")&&
            if(it.mode=="MASKED_LAST4")maskedMatch(text,it.pattern) else text.contains(it.pattern,true)}
        val ids=matched.mapNotNull{it.accountId}.distinct()
        val category=matched.map{it.category}.filter{it.isNotBlank()}.distinct()
        val kinds=matched.map{it.kind}.filter{it.isNotBlank()}.distinct()
        val merchants=matched.map{it.merchant}.filter{it.isNotBlank()}.distinct()
        val family=sourceBank(source)?:if(source==CaptureSources.WALLET&&Regex("""(?i)\b(?:card|visa|mastercard|ending|costco world)\b""").containsMatchIn(text))bank(text.substringBefore("\n[Source:")) else null
        val requestedTypes=accountTypes(text,row)
        val currency=row.currency?:if(source==CaptureSources.TD_MYSPEND)"CAD" else null
        fun baseSafe(a:FinancialAccount)=!a.archived&&(currency==null||currency.equals(a.currency,true))&&
            (requestedTypes==null||a.type in requestedTypes)
        fun compatible(a:FinancialAccount)=baseSafe(a)&&(family==null||accountBank(a)==null||accountBank(a)==family)
        val explicit=ids.singleOrNull()?.let{id->accounts.firstOrNull{it.id==id}}?.takeIf(::compatible)
        val fallback=default?.takeIf(::compatible)
        val institutional=accounts.filter{family!=null&&accountBank(it)==family&&baseSafe(it)}
        // No guessing between multiple accounts or banks, or if an explicit rule conflicts.
        val conflict=ids.size>1||ids.isNotEmpty()&&explicit==null||category.size>1||kinds.size>1||merchants.size>1
        val chosen=if(conflict)null else explicit?:fallback?:institutional.singleOrNull()
        val reason=when{
            conflict->"Conflicting or incompatible capture rules"
            explicit!=null->"Matched account routing rule"
            fallback!=null->"Configured source account"
            chosen!=null->"Unique bank"+if(requestedTypes!=null)" and account type" else " account"
            institutional.size>1->"Several matching bank accounts; select the correct one"
            default!=null->"Configured account conflicts with alert"
            else->"No unique account match"
        }
        return Decision(chosen,category.singleOrNull(),kinds.singleOrNull(),merchants.singleOrNull(),conflict,reason)
    }
}

data class CaptureResult(val inserted:Int=0,val reviewed:Int=0,val duplicates:Int=0,val replayed:Int=0,val unassigned:Int=0,val merged:Int=0,val repaired:Int=0) {
    val status get()=when {
        listOf(inserted>0,duplicates>0,replayed>0,merged>0).count{it}>1 -> "MIXED"
        duplicates>0->"DUPLICATE_REVIEW";merged>0->"MATCHED";replayed>0->"REPLAYED"
        inserted>0&&reviewed>0->"REVIEW";inserted>0->"PROCESSED";else->"IGNORED"
    }
    val description get()="New $inserted ($reviewed to Review) · merged $merged · already captured $replayed · possible duplicates $duplicates"+
        (if(unassigned>0)" · $unassigned unassigned" else "")+(if(repaired>0)" · $repaired account/classification repaired" else "")
}

/** Text audit format uses stable source receipt IDs instead of row IDs, since row IDs can be merged later.
 * Keep readable summaries before machine references; older audit entries remain readable. */
object CaptureAuditTrail {
    private const val marker="\n[Receipt] "
    data class Link(val key:String,val label:String)
    fun detail(summary:String,links:List<Link>)=summary+links.distinctBy{it.key}.take(50).joinToString(""){marker+it.key+" "+it.label.replace('\n',' ').take(180)}
    fun summary(detail:String)=detail.substringBefore(marker)
    fun links(detail:String)=detail.split(marker).drop(1).mapNotNull{line->
        val key=line.substringBefore(' '); if(key.isNotBlank()&&key.length<=150)Link(key,line.substringAfter(' ',"Open retained transaction").substringBefore('\n'))else null
    }
}
object CaptureProcessor {
    fun auditId(source:String,key:String,at:Long)=ImportReconciler.hash("$source|$key|$at")
    suspend fun ignored(db:BudgetDatabase,source:String,key:String,at:Long,detail:String) {
        db.advanced().recordCapture(CaptureAudit(auditId(source,key,at),source,at,System.currentTimeMillis(),"IGNORED",detail,"",1))
    }
    /** Backfill existing unassigned review rows using the same conservative rule engine.
     * Never auto-post old activity or change the original amount/date. */
    suspend fun repairExisting(db:BudgetDatabase,defaults:Map<String,String>):Pair<Int,Int> = db.withTransaction {
        val dao=db.transactions()
        val accounts=dao.allAccounts()
        val rules=db.advanced().allCaptureRule()
        val merchants=dao.getMerchantRules()
        var repaired=0;var remaining=0
        for(tx in dao.allTransactions().filter{it.status=="REVIEW"&&!it.userConfirmed&&(it.accountId==null||it.kind=="UNKNOWN"||it.category in setOf("Other","Needs review"))}){
            val sources=NotificationDuplicates.sources(tx,dao.receiptChannels(tx.id))
            val source=sources.singleOrNull()?:continue
            val raw=tx.rawText.substringBefore("\n[Source:").substringBefore("\n[Routing]").substringBefore("\n[Merged")
                .removePrefix("[Notification]").replace(Regex("""^\s*\[App: [^]]+]\s*"""),"")
            val parsed=NotificationCapture.parse(source,"",raw).singleOrNull()?.takeIf{
                it.amountMinor==tx.amountMinor&&it.direction==tx.direction&&(it.currency==null||it.currency.equals(tx.currency,true))
            }
            val row=parsed?:NotificationRow(tx.merchant,if(tx.direction=="INFLOW")-tx.amountMinor else tx.amountMinor,
                tx.kind.takeUnless{it=="UNKNOWN"},currency=tx.currency)
            val default=accounts.firstOrNull{it.id==tx.accountId}?:accounts.firstOrNull{it.id==defaults[source]}
            val route=CaptureRouting.decide(source,raw,row,accounts,rules,default)
            val account=route.account
            if(account==null){remaining++;continue}
            val kind=route.kind?:NotificationCapture.classification(row).kind
            val merchant=route.merchant?:CategoryEngine.cleanMerchant(row.description)
            val category=when(kind){"INCOME"->"Income";"TRANSFER","CARD_PAYMENT"->"Transfers";else->route.category?:CategoryEngine.categorize(merchant,merchants)}
            if(dao.repairNotificationReview(tx.id,tx.copy(accountId=account.id,sourceAccount=account.name,merchant=merchant,kind=kind,category=category)))repaired++
            else if(tx.accountId==null)remaining++
        }
        dao.reconcileAutomaticDuplicates()
        repaired to remaining
    }

    suspend fun process(db:BudgetDatabase,source:String,key:String,at:Long,rows:List<NotificationRow>,
                        defaultAccountId:String?,defaultName:String?,routingText:String,email:Boolean=false):CaptureResult {
        val id=auditId(source,key,at)
        return try {
            db.withTransaction {
                val dao=db.transactions()
                val routes=db.advanced().allCaptureRule()
                val accounts=dao.allAccounts()
                val default=accounts.firstOrNull{it.id==defaultAccountId}
                    ?: if(source!=CaptureSources.TD_MYSPEND&&defaultAccountId==null) accounts.filter{it.name.equals(defaultName,true)}.singleOrNull() else null
                val merchantRules=dao.getMerchantRules()
                var inserted=0;var duplicateReview=0;var replayed=0;var merged=0;var review=0;var unassigned=0;var repaired=0
                val auditLinks=mutableListOf<CaptureAuditTrail.Link>()
                val createdIds=mutableListOf<Long>()
                val batchIds=mutableListOf<Long>()
                val counts=mutableMapOf<String,Int>()
                val amountCounts=mutableMapOf<String,Int>()
                for(row in rows){
                    val route=CaptureRouting.decide(source,if(row.historical)row.rawAlert+"\n"+row.description else routingText+"\n"+row.description,row,accounts,routes,default)
                    val account=route.account
                    val accountName=account?.name?:if(email)"Gmail · Unassigned" else "Notification · $source"
                    val original=CategoryEngine.cleanMerchant(row.description)
                    val merchant=route.merchant?:original
                    val classification=NotificationCapture.classification(row.copy(description=original))
                    val learned=CategoryEngine.categorize(merchant,merchantRules)
                    val likelyPurchase=classification.kind=="UNKNOWN"&&row.direction=="OUTFLOW"&&!row.evidence.startsWith("Multiple amounts")&&
                        learned !in setOf("Other","Income","Transfers","Needs review")
                    // Known spending merchant can receive a proposed purchase classification, never auto-posted.
                    val kind=route.kind?:if(likelyPurchase)"PURCHASE" else classification.kind
                    val direction=when(kind){"INCOME","REFUND"->"INFLOW";"PURCHASE","FEE","HOLD"->"OUTFLOW";else->row.direction}
                    val category=when(kind){
                        "INCOME"->"Income"
                        "TRANSFER","CARD_PAYMENT"->"Transfers"
                        else->route.category?:if(learned=="Other")classification.category else learned
                    }
                    val rowKey="$original|${row.signedMinor}"
                    val ordinal=(counts[rowKey]?:0)+1;counts[rowKey]=ordinal
                    val currency=row.currency?:account?.currency?:"CAD"
                    val identityCurrency=row.currency?:"CAD"
                    val amountKey="$identityCurrency|${row.amountMinor}"
                    val amountOrdinal=(amountCounts[amountKey]?:0)+1;amountCounts[amountKey]=amountOrdinal
                    val alertKey=NotificationCapture.alertIdentity(source,key,at,identityCurrency,row.amountMinor,amountOrdinal)
                    // Don't auto-post user rule overrides that contradict the recognized type.
                    // Gmail is untrusted email content; new rows must be reviewed.
                    val status=if(email||row.historical||account==null||route.conflict||kind!=classification.kind||direction!=row.direction||kind in setOf("TRANSFER","CARD_PAYMENT","UNKNOWN"))"REVIEW" else classification.status
                    val legacyKey=if(email)alertKey else NotificationCapture.receiptKey(source,key,at,account?.id?:accountName,original,row.signedMinor,ordinal)
                    val oldFingerprint=if(email)null else ImportReconciler.hash(listOf(source,accountName,row.description,(row.signedMinor/100.0).toString(),at.toString()).joinToString("|"))
                    val raw=if(row.rawAlert.isNotBlank())row.rawAlert+"\n"+row.evidence else row.description+" "+java.math.BigDecimal.valueOf(row.signedMinor,2).toPlainString()
                    val tx=Transaction(sourceAccount=accountName,accountId=account?.id,merchant=merchant.take(100),
                        amountMinor=row.amountMinor,currency=currency,occurredAt=row.transactionAt?:at,rawText=(if(email)"[Gmail] " else "[Notification] [App: $source] ")+raw.take(1500)+
                            "\n[Routing] "+route.reason+(if(row.historical)"\n[Historical list] Verify date and amount before posting." else ""),
                        status=status,kind=kind,category=category,externalFingerprint=legacyKey,direction=direction,linkIgnored=email||route.conflict||row.historical)
                    val result=if(email)dao.ingest(tx,alertKey,"GMAIL",batchIds) else dao.ingestNotification(tx,legacyKey,alertKey,batchIds,if(ordinal==1)oldFingerprint else null,source)
                    result.id?.let{batchIds.add(it)}
                    when(result.outcome){
                        IngestOutcome.INSERTED->{inserted++;if(status=="REVIEW")review++;if(account==null)unassigned++;result.id?.let{createdIds.add(it)}}
                        IngestOutcome.DUPLICATE_REVIEW->{duplicateReview++;result.id?.let{createdIds.add(it)}}
                        IngestOutcome.MATCHED->merged++
                        IngestOutcome.REPLAY->{
                            replayed++
                            if(!email&&account!=null&&result.id!=null&&dao.repairNotificationReview(result.id,tx))repaired++
                        }
                    }
                    auditLinks.add(CaptureAuditTrail.Link(alertKey,
                        result.outcome.name.replace('_',' ')+" · "+merchant.take(65)+" · "+currency+" "+java.math.BigDecimal.valueOf(row.amountMinor,2).toPlainString()+" · "+accountName.take(60)))

                }
                if(duplicateReview>0||repaired>0){
                    dao.reconcileAutomaticDuplicates()
                    val live=createdIds.mapNotNull{dao.transactionById(it)}
                    merged+=createdIds.size-live.size
                    duplicateReview=live.count{it.status=="DUPLICATE_REVIEW"}
                    inserted=live.size-duplicateReview
                    review=live.count{it.status=="REVIEW"}
                    unassigned=live.count{it.accountId==null}
                }
                if(!email)TransactionMatcher.linkUnambiguous(dao)
                val result=CaptureResult(inserted,review,duplicateReview,replayed,unassigned,merged,repaired)
                db.advanced().recordCapture(CaptureAudit(id,source,at,System.currentTimeMillis(),result.status,CaptureAuditTrail.detail(result.description,auditLinks),
                    rows.joinToString("\n"){it.rawAlert.ifBlank{it.description}}.take(1000),1))
                result
            }
        }catch(e:CancellationException){throw e}catch(e:Exception){
            runCatching{db.advanced().recordCapture(CaptureAudit(id,source,at,System.currentTimeMillis(),"FAILED","Capture failed; recheck this alert.","",1))}
            throw e
        }
    }
}
