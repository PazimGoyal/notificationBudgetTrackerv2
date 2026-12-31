package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.data.Transaction
import java.util.Locale
import kotlin.math.abs

/** A learned alias is scoped to the original account, direction and two import
 * channels. It never relaxes amount, currency, chronology or ambiguity checks. */
data class LearnedDuplicateRule(
    val accountId:String,val currency:String,val direction:String,
    val leftSource:String,val leftMerchant:String,val rightSource:String,val rightMerchant:String,
    val allowUnassigned:Boolean
) {
    fun matches(a:Transaction,b:Transaction,left:Set<String>,right:Set<String>):Boolean {
        if(!a.currency.equals(currency,true)||!b.currency.equals(currency,true)||a.direction!=direction||b.direction!=direction)return false
        if(a.accountId!=accountId&&b.accountId!=accountId)return false
        if(listOfNotNull(a.accountId,b.accountId).any{it!=accountId}||(!allowUnassigned&&(a.accountId==null||b.accountId==null)))return false
        val x=AutomaticDuplicates.merchantKey(a.merchant);val y=AutomaticDuplicates.merchantKey(b.merchant)
        return (leftSource in left&&rightSource in right&&x==leftMerchant&&y==rightMerchant)||
            (rightSource in left&&leftSource in right&&x==rightMerchant&&y==leftMerchant)
    }
}

data class DuplicateEvidence(val score:Int,val reason:String,val rule:LearnedDuplicateRule?=null)

/** Scores are ranking evidence, not probabilities. Hard financial conflicts and
 * overlapping source occurrences can never be auto merged. */
object AutomaticDuplicates {
    private val statements=setOf("CSV","PDF","SCREENSHOT")
    private const val MINUTE=60000L
    const val SEARCH_WINDOW=6L*86400000L
    const val AUTO_SCORE=80
    private const val MARGIN=8
    fun eligible(row:Transaction)=row.status in setOf("POSTED","REVIEW","DUPLICATE_REVIEW")&&
        row.kind !in setOf("HOLD","TRANSFER","CARD_PAYMENT")&&row.transferGroupId==null&&row.matchedTransactionId==null&&
        row.balanceTreatment=="AUTO"&&!row.rawText.contains("[Historical list]")&&row.amountMinor>0

    fun manualEligible(row:Transaction)=row.status in setOf("POSTED","REVIEW","DUPLICATE_REVIEW")&&
        row.kind!="HOLD"&&row.transferGroupId==null&&row.matchedTransactionId==null&&row.balanceTreatment=="AUTO"&&row.amountMinor>0

    // Explicit confirmation may override name/date/amount but never mix two
    // account ledgers or an incoming and outgoing side of a transfer.
    fun manualCompatible(a:Transaction,b:Transaction)=manualEligible(a)&&manualEligible(b)&&a.id!=b.id&&
        a.currency.equals(b.currency,true)&&a.direction==b.direction&&
        (a.accountId==null||b.accountId==null||a.accountId==b.accountId)&&
        (a.kind !in setOf("TRANSFER","CARD_PAYMENT")&&b.kind !in setOf("TRANSFER","CARD_PAYMENT")||a.kind==b.kind)

    fun sourceTags(row:Transaction,channels:Collection<String>):Set<String> {
        val tagged=channels.filter{it.isNotBlank()&&it !in setOf("LEGACY",NotificationDuplicates.LEGACY)}.toMutableSet()
        tagged.addAll(NotificationDuplicates.sources(row,channels).map(NotificationDuplicates::channel))
        return tagged
    }
    fun distinctSources(left:Collection<String>,right:Collection<String>):Boolean {
        val a=left.filter{it !in setOf("LEGACY",NotificationDuplicates.LEGACY)&&it.isNotBlank()}.toSet()
        val b=right.filter{it !in setOf("LEGACY",NotificationDuplicates.LEGACY)&&it.isNotBlank()}.toSet()
        return a.isNotEmpty()&&b.isNotEmpty()&&a.intersect(b).isEmpty()
    }

    fun merchantKey(raw:String):String {
        val value=ca.personalbudget.local.data.CategoryEngine.cleanMerchant(raw)
            .uppercase(Locale.ROOT)
            .replace(Regex("^(?:GOOGLE WALLET|GOOGLE PAY|PURCHASE AT|PAYMENT TO|PAID AT|YOU USED|TAP TO PAY)\\b[ :·-]*"),"")
            .replace(Regex("^(?:SQ|TST|SP|PAYPAL)\\s*[*·-]\\s*"),"")
            .replace(Regex("\\s+(?:ON|WITH|USING)\\s+(?:YOUR\\s+)?(?:CARD|VISA|MASTERCARD)\\b.*$"),"")
            .replace(Regex("\\s+(?:#?\\d{3,}|#\\d+|STORE\\s+\\d+)$"),"")
            .replace(Regex("\\bWHSE\\b"),"WHOLESALE")
            .replace(Regex("\\bINTL\\b"),"INTERNATIONAL")
            .replace(Regex("\\bRESTAURANTS?\\b"),"RESTAURANT")
        return ImportReconciler.merchant(value)
    }
    private val generic=setOf("UNKNOWN","UNASSIGNED","OTHER","PAYMENT","PURCHASE","TRANSACTION","TRANSFER","E TRANSFER","INTERAC","DEPOSIT","WITHDRAWAL","CASH","BANK","ONLINE","STORE","MERCHANT")
    private fun meaningful(key:String)=key.length>=4&&key !in generic&&key.any{it.isLetter()}
    fun merchantSimilarity(a:String,b:String):Double {
        val x=merchantKey(a);val y=merchantKey(b)
        if(!meaningful(x)||!meaningful(y))return 0.0
        if(x.replace(" ","")==y.replace(" ",""))return 1.0
        return maxOf(ImportReconciler.similarity(x,y),NotificationDuplicates.merchantSimilarity(x,y))
    }
    private fun base(a:Transaction,b:Transaction)=eligible(a)&&eligible(b)&&!(a.userConfirmed&&b.userConfirmed)&&
        a.amountMinor==b.amountMinor&&a.currency.equals(b.currency,true)&&a.direction==b.direction&&
        (a.accountId==null||b.accountId==null||a.accountId==b.accountId)&&
        (a.kind==b.kind||a.kind=="UNKNOWN"||b.kind=="UNKNOWN"||setOf(a.kind,b.kind).all{it in setOf("PURCHASE","FEE")})
    private fun window(a:Transaction,b:Transaction,left:Set<String>,right:Set<String>):Boolean {
        val days=StatementDates.daysApart(a.occurredAt,b.occurredAt)
        val gap=abs(a.occurredAt-b.occurredAt)
        val bothNotifications=left.any(NotificationDuplicates::isNotification)&&right.any(NotificationDuplicates::isNotification)
        if(bothNotifications)return gap<=15*MINUTE
        if((left+right).any{it in statements})return days<=5L
        if((left+right).contains("GMAIL"))return gap<=60*MINUTE||days==0L
        return days<=1L
    }
    fun learn(a:Transaction,b:Transaction,left:Collection<String>,right:Collection<String>):LearnedDuplicateRule? {
        // User confirmation is precisely the evidence needed if the merchant
        // texts are different. Don't learn from a changed amount or old date.
        if(!base(a.copy(userConfirmed=false),b.copy(userConfirmed=false)))return null
        val ac=sourceTags(a,left);val bc=sourceTags(b,right)
        val l=ac.singleOrNull()?:return null;val r=bc.singleOrNull()?:return null
        if(l==r||!window(a,b,ac,bc))return null
        val account=a.accountId?:b.accountId?:return null
        val x=merchantKey(a.merchant);val y=merchantKey(b.merchant)
        if(!meaningful(x)||!meaningful(y))return null
        val unassigned=a.accountId==null||b.accountId==null
        return if(l<r)LearnedDuplicateRule(account,a.currency.uppercase(Locale.ROOT),a.direction,l,x,r,y,unassigned)
        else LearnedDuplicateRule(account,a.currency.uppercase(Locale.ROOT),a.direction,r,y,l,x,unassigned)
    }
    fun evidence(a:Transaction,b:Transaction,left:Collection<String>,right:Collection<String>,rules:List<LearnedDuplicateRule> = emptyList()):DuplicateEvidence? {
        if(!base(a,b))return null
        val ac=sourceTags(a,left);val bc=sourceTags(b,right)
        if(!distinctSources(ac,bc)||!window(a,b,ac,bc))return null
        val days=StatementDates.daysApart(a.occurredAt,b.occurredAt)
        val gap=abs(a.occurredAt-b.occurredAt)
        val similarity=merchantSimilarity(a.merchant,b.merchant)
        val mapped=a.accountId!=null&&a.accountId==b.accountId
        val asrc=NotificationDuplicates.sources(a,left);val bsrc=NotificationDuplicates.sources(b,right)
        val walletPair=NotificationDuplicates.opposite(asrc,bsrc)
        val bankMapped=walletPair&&if(NotificationDuplicates.isBank(asrc))a.accountId!=null else b.accountId!=null
        val learned=rules.firstOrNull{it.matches(a,b,ac,bc)}
        if(learned!=null)return DuplicateEvidence(99,"Learned from your confirmed merge · same amount and source pattern",learned)
        if(walletPair&&bankMapped&&!a.linkIgnored&&!b.linkIgnored&&
            (a.kind!="UNKNOWN"||b.kind!="UNKNOWN")&&
            (gap<=3*MINUTE&&similarity>=0.6||gap<=15*MINUTE&&similarity>=0.9))
            return DuplicateEvidence(if(gap<=3*MINUTE&&similarity>=0.9)98 else 92,"Bank and Wallet · same amount, nearby time and merchant")
        // An issuer and Wallet on the SAME mapped account within 90 seconds
        // are compelling even if their descriptions disagree. Reviewable archive
        // is intentional; do not use time alone on an unmapped card.
        if(walletPair&&mapped&&gap<=90_000L&&!a.linkIgnored&&!b.linkIgnored&&
            (a.kind!="UNKNOWN"||b.kind!="UNKNOWN"))
            return DuplicateEvidence(84,"Bank and Wallet · exact mapped account, amount and time; merchant differs")
        if(!mapped)return if(walletPair&&gap<=3*MINUTE)DuplicateEvidence(45,"Unmapped Wallet or bank alert") else null
        val bothNotifications=ac.any(NotificationDuplicates::isNotification)&&bc.any(NotificationDuplicates::isNotification)
        if(bothNotifications){
            if(gap<=3*MINUTE&&similarity>=0.6||similarity>=0.9)
                return DuplicateEvidence(if(gap<=3*MINUTE)96 else 87,"Different alerts · same account, amount and merchant")
            return DuplicateEvidence(45,"Same amount and nearby alerts")
        }
        if(days==0L&&similarity>=0.9)return DuplicateEvidence(93,"Same account, amount, day and normalized merchant")
        if(days==0L&&similarity>=0.6)return DuplicateEvidence(83,"Same account, amount and day · similar merchant")
        if(days<=2L&&similarity>=0.9)return DuplicateEvidence(88,"Same account and amount · merchant matches nearby posting date")
        if(days<=5L&&similarity>=0.95)return DuplicateEvidence(81,"Same account and amount · matching merchant and statement posting date")
        return if(days==0L||similarity>=0.4)DuplicateEvidence(45+(similarity*20).toInt(),"Possible match · weaker merchant or date evidence") else null
    }
    fun strong(a:Transaction,b:Transaction,left:Collection<String>,right:Collection<String>)=
        (evidence(a,b,left,right)?.score?:0)>=AUTO_SCORE

    /** Reject close competitors, but a weak same-amount suggestion must not
     * block an otherwise convincing match. Equal-ranked repeats stay separate. */
    fun <T> best(options:List<Pair<T,DuplicateEvidence>>,competes:(T,T)->Boolean={_,_->true}):Pair<T,DuplicateEvidence>? {
        val sorted=options.sortedByDescending{it.second.score}
        val first=sorted.firstOrNull()?:return null
        return first.takeIf{it.second.score>=AUTO_SCORE&&sorted.drop(1).none{other->
            first.second.score-other.second.score<MARGIN&&competes(first.first,other.first)}}
    }
}
