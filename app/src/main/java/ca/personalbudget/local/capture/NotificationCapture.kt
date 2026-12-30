package ca.personalbudget.local.capture

import ca.personalbudget.local.data.Money
import ca.personalbudget.local.reconcile.Classification
import ca.personalbudget.local.reconcile.ImportReconciler
import ca.personalbudget.local.reconcile.TransactionClassifier
import java.util.Locale
import kotlin.math.abs

/** The notification allow-list is explicit. TD Canada and TD MySpend are different Android apps. */
object CaptureSources {
    const val SCOTIA = "com.scotiabank.banking"
    const val TD_CANADA = "com.td"
    const val TD_MYSPEND = "com.td.myspend"
    const val WALLET = "com.google.android.apps.walletnfcrel"
    val options = listOf(
        "Scotiabank" to SCOTIA,
        "CIBC" to "com.cibc.android.mobi",
        "TD Canada" to TD_CANADA,
        "TD MySpend" to TD_MYSPEND,
        "Wealthsimple" to "com.wealthsimple.trade",
        "Google Wallet" to WALLET
    )
    fun supported(packageName:String)=options.any { it.second==packageName }
    fun allowed(packageName:String,selected:Set<String>)=supported(packageName)&&packageName in selected
}

data class NotificationRow(
    val description:String, val signedMinor:Long, val kindHint:String?=null,
    val evidence:String="", val requiresReview:Boolean=false,
    val currency:String?=null, val rawAlert:String="", val historical:Boolean=false, val transactionAt:Long?=null
) {
    val amountMinor get()=abs(signedMinor)
    val direction get()=if(signedMinor<0)"INFLOW" else "OUTFLOW"
}

/** Pure parser: try representations of a notification independently, never count the same text twice. */
object NotificationCapture {
    private val legacyRow=Regex("^\\s*(.+?)\\s+\\$\\s*(-?[0-9][0-9,]*\\.[0-9]{2})\\s*$",RegexOption.IGNORE_CASE)
    private val amount=Regex("(?i)(?:CAD\\s*|C\\s*)?\\$\\s*([+-]?(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\\.[0-9]{2})(?![0-9])")
    private val summary=Regex("(?i)\\b(daily digest|daily summary|monthly summary|spending summary|spending update|spending meter|total spending|spending total|budget alert|spending goal|typical spending|spending limit|available balance|account balance|balance alert|security alert|verification code|one.time passcode|sign.in|log.in|password|welcome to|congratulations|reminder)\\b")
    private val summaryTail=Regex("(?i)(?:[.!]\\s+|\\n+)(?:your |you(?:'ve| have) )?(?:spending|total spending|monthly spending|typical spending|budget|balance|tap|view|see|open|learn)\\b.*$")
    private val transactionWord=Regex("(?i)\\b(spent|spend|purchase|purchased|transaction|charged|paid|payment|refund|refunded|reversed|reversal|returned|deposit|deposited|credited|received|transfer|withdrawal|withdrew)\\b")
    private val purchaseWord=Regex("(?i)\\b(spent|purchase|purchased|charged|paid|debit purchase|card purchase)\\b")
    private val refundWord=Regex("(?i)\\b(refund|refunded|reversed|reversal|returned)\\b")
    private val transferWord=Regex("(?i)\\b(?:interac|e[- ]?transfer|transfer(?:red)?|card payment|payment (?:from|received|to credit card)|bill payment)\\b")
    private val incomeWord=Regex("(?i)\\b(deposit(?:ed)?|payroll|salary|direct deposit)\\b")
    private val inflowWord=Regex("(?i)\\b(received|credited|deposit(?:ed)?|refund(?:ed)?|reversed|reversal|returned|transfer from)\\b")
    private val holdWord=Regex("(?i)\\b(pre[- ]?authori[sz](?:ation|ed)|authori[sz]ation|temporary hold|pending hold)\\b")
    private val accountTail=Regex("(?i)\\s+(?:on|using|from|to)\\s+(?:your\\s+)?(?:TD\\s+)?(?:chequing|checking|savings|credit card|debit card|bank account|account ending|account\\s+\\*+|visa|mastercard)\\b.*$")
    private val tdTransferDescriptor=Regex("(?i)^(?:E[- ]?TFR|E[- ]?TRANSFER|INTERAC(?:\\s+E[- ]?TRANSFER)?)\\b")
    private val creditOf=Regex("(?i)\\bcredit\\s+of\\b|\\b(?:credit|deposited|received)\\s*:")
    private val debitOf=Regex("(?i)\\bdebit\\s+of\\b|\\b(?:debit|withdrawal|sent)\\s*:")
    private val scotiaTransfer=Regex("(?i)\\binterac\\s+e[- ]?transfer\\b")
    private val rejectedTransfer=Regex("(?i)\\b(?:cancelled|canceled|expired|failed|declined|request(?:ed)?|not sent|not received|could not|unable to|pending|scheduled)\\b")
    private val sentTransfer=Regex("(?i)\\b(?:sent|debited|withdrawn)\\b")
    private val receivedTransfer=Regex("(?i)\\b(?:received|deposited|credited|autodeposit(?:ed)?)\\b")
    private val genericLabel=Regex("(?i)^(?:(?:td\\s+)?myspend|new transaction|transaction alert|transaction notification|new purchase|purchase alert|purchase|transaction|debit|credit|refund|deposit|payment|spending|receipt|virtual receipt|your account|your card|td)$")

    // Extract money independently of wording. Currency-marked whole numbers, one/two
    // decimal places, comma-separated amounts and currency codes on either side work.
    // Unmarked numbers need a money label or an amount-only field; never parse dates,
    // times, percentages, balances' account numbers or verification codes as money.
    private val numberPattern = """(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\.[0-9]{1,2})?"""
    private val currencyPrefix = """(?:CAD\s*\$?|USD\s*\$?|EUR\s*€?|GBP\s*£?|INR\s*₹?|C\$|US\$|CA\$|\$|€|£|₹)"""
    private val prefixMoney = Regex("""(?i)(?<![\p{L}\d])([+-]?)\s*($currencyPrefix)\s*([+-]?)($numberPattern)(?![\d,]|\.\d|\s*%)""")
    private val suffixMoney = Regex("""(?i)(?<![\d.,:/-])([+-]?$numberPattern)\s*(CAD|USD|EUR|GBP|INR|dollars?)\b""")
    private val labelledMoney = Regex("""(?i)\b(?:amount|total|debited|credited|debit|credit|charged|paid|spent|deposit|withdrawal|refund|purchase|payment|transfer|received|sent)\s*(?:of\s+|for\s+|:\s*|=\s*|is\s+)?([+-]?$numberPattern)(?![\d,/:]|\.\d|\s*%)""")
    private val unmarkedDecimal = Regex("""(?<![\p{L}\d.,:/])([+-]?(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\.[0-9]{2})(?![\d:/]|\.\d|\s*%)""")
    private val onlyMoney = Regex("""^\s*([+-]?$numberPattern)\s*$""")
    private val failure = Regex("""(?i)\b(?:declined|failed|cancelled|canceled|expired|not completed|not sent|not received|could not|unable to|payment due|payment request|transfer request)\b""")
    private val nonTransaction = Regex("""(?i)\b(?:loyalty|boarding pass|transit pass|added to wallet|verification code|one.time passcode|security alert|sign.in|log.in|password|offer|cashback offer|promotion)\b""")
    private data class Monetary(val signed:Long,val currency:String?,val range:IntRange)
    private fun currencyOf(marker:String):String? = when(marker.uppercase(Locale.ROOT).replace(" ","").trimEnd('$','€','£','₹')) {
        "CAD","C","CA","DOLLAR","DOLLARS"->"CAD"
        "USD","US"->"USD"
        "EUR"->"EUR"
        "GBP"->"GBP"
        "INR"->"INR"
        else->when(marker){"€"->"EUR";"£"->"GBP";"₹"->"INR";else->null}
    }
    private fun money(value:String, allowUnmarked:Boolean):List<Monetary> {
        val out=mutableListOf<Monetary>()
        fun add(raw:String,code:String?,range:IntRange) {
            val minor=Money.parse(raw)?.takeIf{it!=0L}?:return
            if(out.none{it.range.first<=range.last&&range.first<=it.range.last})
                out.add(Monetary(minor,code,range))
        }
        // A suffix code can explicitly specify currency even when preceded by "$".
        suffixMoney.findAll(value).forEach{m->add(m.groupValues[1],currencyOf(m.groupValues[2]),m.range)}
        prefixMoney.findAll(value).forEach{m->
            add((m.groupValues[3].ifBlank{m.groupValues[1]})+m.groupValues[4],currencyOf(m.groupValues[2]),m.range)
        }
        if(allowUnmarked) {
            labelledMoney.findAll(value).forEach{m->add(m.groupValues[1],null,m.range)}
            unmarkedDecimal.findAll(value).forEach{m->add(m.groupValues[1],null,m.range)}
            // An unlabelled integer could be an account number or verification code.
            onlyMoney.matchEntire(value)?.takeIf{it.groupValues[1].contains('.')||it.groupValues[1].contains(',')}?.let{m->add(m.groupValues[1],null,m.range)}
        }
        return out.sortedBy{it.range.first}
    }
    private fun uniqueMoney(values:List<Monetary>):List<Monetary> =
        values.sortedByDescending{it.currency!=null}.fold(mutableListOf<Monetary>()){acc,m->
            if(acc.none{abs(it.signed)==abs(m.signed)&&(it.currency==m.currency||it.currency==null||m.currency==null)})acc.add(m)
            acc
        }

    fun parse(packageName:String,title:String,body:String,big:String="",lines:List<String> = emptyList(),additionalFields:List<String> = emptyList()):List<NotificationRow> {
        val fields=listOf(big,lines.joinToString("\n"),body).filter{it.isNotBlank()}.distinct()
        val representations=(fields+additionalFields+title).filter{it.isNotBlank()}.distinct()
        val context=(listOf(title)+fields+additionalFields).filter{it.isNotBlank()}.distinct().joinToString("\n")
        if(summary.containsMatchIn(title)||nonTransaction.containsMatchIn(title)||failure.containsMatchIn(title))return emptyList()
        // A last-five/recent transaction list can be repeated in body, big text and textLines.
        // Always choose one complete representation, retain repeated equal-value rows, and
        // never book a historical list at notification-arrival time without review.
        val listTitle=Regex("""(?i)\b(?:last|recent|latest)\s+(?:five\s+|5\s+)?transactions?\b""").containsMatchIn(title)
        val batch=fields.map{field->historicalRows(field,listTitle)}.maxByOrNull{it.size}.orEmpty()
        if((listTitle&&batch.isNotEmpty())||(!listTitle&&packageName!=CaptureSources.TD_MYSPEND&&packageName!=CaptureSources.WALLET&&batch.size>1&&
            fields.any{field->field.lineSequence().filter{it.isNotBlank()}.count()==batch.size&&legacyRows(field).size==batch.size}))return batch
        // Skip clearly non-financial/security or aggregate alerts, not unfamiliar descriptions.
        val primary=fields.firstOrNull().orEmpty()
        if(nonTransaction.containsMatchIn(primary)||failure.containsMatchIn(primary)||
            (summary.containsMatchIn(primary)&&!transactionWord.containsMatchIn(primary.replace(summaryTail,""))))return emptyList()
        if(summary.containsMatchIn(primary.replace(summaryTail,""))&&
            Regex("(?i)^\\s*(?:your\\s+)?(?:daily|monthly|spending|total spending|budget|available balance|account balance|balance alert)").containsMatchIn(primary))return emptyList()
        val amounts=uniqueMoney(representations.flatMap{field->money(field,true)+field.lineSequence().filter{it!=field}.flatMap{money(it,true).asSequence()}.toList()})
        if(amounts.isEmpty())return emptyList()
        val raw=redact(context)
        val transferAlert=scotiaTransfer.containsMatchIn(context)
        if(transferAlert&&rejectedTransfer.containsMatchIn(context))return emptyList()
        val single=amounts.singleOrNull()
        if(single!=null&&single.currency in listOf(null,"CAD")) {
            if(packageName==CaptureSources.SCOTIA&&transferAlert) {
                val candidates=fields.mapNotNull{scotiaTransferRow(title,it)}+listOfNotNull(scotiaTransferRow(title,title))
                if(candidates.isNotEmpty()&&candidates.map{it.signedMinor}.distinct().size==1&&candidates.first().amountMinor==abs(single.signed))
                    return listOf(candidates.first().copy(currency=single.currency,rawAlert=raw))
            }
            if(packageName==CaptureSources.WALLET) {
                val row=walletRow(listOf(title,primary).filter{it.isNotBlank()}.distinct().joinToString(" "))
                if(row!=null&&row.amountMinor==abs(single.signed))return listOf(row.copy(currency=single.currency,rawAlert=raw))
            }
            // Try the established typed parser for every source, not just TD.
            val direct=representations.mapNotNull{tdRow(title,it)}
            val combined=fields.filterNot{it.equals(title,true)||it.contains(title,true)&&title.isNotBlank()}
                .mapNotNull{tdRow(title,listOf(title,it).filter{v->v.isNotBlank()}.joinToString(" "))}
            val rows=(direct+combined).distinct().filter{it.amountMinor==abs(single.signed)}
            if(rows.isNotEmpty()&&rows.map{it.signedMinor}.distinct().size==1) {
                val row=rows.firstOrNull{!it.requiresReview&&it.kindHint!=null} ?: rows.firstOrNull{it.kindHint!=null} ?: rows.first()
                return listOf(row.copy(currency=single.currency,rawAlert=raw))
            }
        }
        // No known template is required. Uncertain direction, foreign-currency
        // amounts, or multiple values are review candidates, never booked movements.
        return amounts.map{m->
            val reason=if(amounts.size>1)"Multiple amounts — confirm this amount" else "Unrecognized monetary alert — confirm details"
            val description=redact(listOf(title,primary).filter{it.isNotBlank()}.distinct().joinToString(" · "))
                .replace(Regex("\\s+")," ").take(100).ifBlank{"Monetary alert"}
            val inflow=m.signed<0||inflowWord.containsMatchIn(context)||creditOf.containsMatchIn(context)
            val hint=if(amounts.size!=1)null else when{
                transferWord.containsMatchIn(context)->"TRANSFER"
                refundWord.containsMatchIn(context)->"REFUND"
                incomeWord.containsMatchIn(context)->"INCOME"
                holdWord.containsMatchIn(context)->"HOLD"
                purchaseWord.containsMatchIn(context)->"PURCHASE"
                else->null
            }
            NotificationRow(description,if(inflow)-abs(m.signed)else abs(m.signed),hint,reason,true,m.currency,raw)
        }
    }

    // Keep original notification context for review but don't retain long account/card IDs.
    private fun redact(value:String):String=value.replace(Regex("""(?<!\d)\d{7,}(?!\d)"""),"[redacted]").take(1200)

    /** Stable alias in addition to the pre-existing receipt key. Independent of mapping,
     * description and inferred direction, even if the notification parser changes. */
    fun alertIdentity(packageName:String,notificationKey:String,postTime:Long,currency:String,amountMinor:Long,ordinal:Int):String =
        "notification-alert:"+ImportReconciler.hash(listOf(packageName,notificationKey,postTime.toString(),currency.uppercase(Locale.ROOT),amountMinor.toString(),ordinal.toString()).joinToString("|"))

    /** Preserve old keys for other sources. MySpend replay identity does not change when the user maps an account. */
    fun receiptKey(packageName:String,notificationKey:String,postTime:Long,accountIdentity:String,description:String,signedMinor:Long,ordinal:Int):String =
        "notification:"+ImportReconciler.hash(listOf(packageName,notificationKey,postTime.toString(),
            if(packageName==CaptureSources.TD_MYSPEND)"myspend" else accountIdentity,description,signedMinor.toString(),ordinal.toString()).joinToString("|"))

    private val rowDate=Regex("""(?i)(?<!\d)(?:\d{4}-\d{2}-\d{2}|\d{1,2}[/\-]\d{1,2}[/\-]\d{4}|(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\s+\d{1,2},?\s+\d{4})(?!\d)""")
    private fun historicalRows(value:String,explicit:Boolean):List<NotificationRow> {
        val lines=value.lineSequence().filter{it.isNotBlank()}.toList()
        if(!explicit&&legacyRows(value).size!=lines.size)return emptyList()
        val numericOrder=ca.personalbudget.local.data.StatementDates.infer(lines.mapNotNull{rowDate.find(it)?.value})
        return lines.mapNotNull{line->
            if(summary.containsMatchIn(line)||failure.containsMatchIn(line)||nonTransaction.containsMatchIn(line))return@mapNotNull null
            val date=rowDate.find(line)?.value
            val parsedDate=date?.let{ca.personalbudget.local.data.StatementDates.parse(it,if(ca.personalbudget.local.data.StatementDates.hasNumericOrder(it))numericOrder?:"AUTO" else "AUTO")}
            val text=line.replace(rowDate,"").replace(Regex("""^\s*(?:[•·]|\d+[.)])\s*"""),"").trim(' ','|','·','-','—')
            val m=money(text,true).singleOrNull()?:return@mapNotNull null
            val descriptor=(text.substring(0,m.range.first)+" "+text.substring(m.range.last+1)).replace(Regex("""\s+""")," ").trim(' ','|','·','-','—',':')
            if(descriptor.isBlank()||descriptor.none(Char::isLetter))return@mapNotNull null
            val typed=tdRow("",text)
            val signed=typed?.signedMinor?:m.signed
            NotificationRow(typed?.description?:descriptor,signed,typed?.kindHint,
                "Historical list · "+if(parsedDate==null)"date unavailable/ambiguous; verify date" else "explicit date",
                true,m.currency,redact(line),true,parsedDate)
        }
    }

    private fun legacyRows(value:String)=value.lineSequence().mapNotNull{line->
        val match=legacyRow.matchEntire(line.trim())?:return@mapNotNull null
        val merchant=match.groupValues[1].trim().trimEnd(':')
        val valueMinor=Money.parse(match.groupValues[2])?:return@mapNotNull null
        if(valueMinor==0L||merchant.isBlank())null else NotificationRow(merchant,valueMinor)
    }.toList()

    private fun scotiaTransferRow(title:String,raw:String):NotificationRow? {
        // Strip fraud-advice footer; keep only the event itself, never account numbers.
        val text=raw.split(Regex("(?i)\\s*if\\s+you\\s+didn['’]?t\\s+do\\s+this")).first()
        val context=title+" "+text
        if(!scotiaTransfer.containsMatchIn(context)||rejectedTransfer.containsMatchIn(context)||summary.containsMatchIn(title))return null
        val amounts=amount.findAll(text).toList()
        if(amounts.size!=1)return null
        val magnitude=Money.parse(amounts.single().groupValues[1])?.let(::abs)?.takeIf{it>0}?:return null
        val sent=sentTransfer.containsMatchIn(context)
        val received=receivedTransfer.containsMatchIn(context)
        if(sent==received)return null
        return NotificationRow("Interac e-Transfer",if(received)-magnitude else magnitude,"TRANSFER",
            if(received)"Interac e-Transfer received" else "Interac e-Transfer sent",true)
    }

    private fun tdRow(title:String,raw:String):NotificationRow? {
        val text=raw.replace(summaryTail,"").replace(Regex("\\s+")," ").trim()
        if(text.isEmpty()||summary.containsMatchIn(text)||Regex("(?i)\\b(?:USD|EUR|GBP|INR)\\s*\\$|US\\$").containsMatchIn(text))return null
        val monetary=money(text,true)
        if(monetary.size!=1)return null
        val match=monetary.single()
        if(match.currency !in listOf(null,"CAD"))return null
        val number=match.signed
        val context=title+" "+text
        val before=text.substring(0,match.range.first).trim()
        val after=text.substring(match.range.last+1).trim()
        // Prefer explicit merchant delimiters on either side of the monetary amount.
        val afterMerchant=Regex("(?i)^(?:(?:purchase|transaction|refund|deposit|payment)\\s+)?(?:(?:was|has been)\\s+(?:made|charged|spent|paid|deposited|credited|refunded)\\s+)?(?:at|from|to|for|by)\\s+(.+)$").find(after)?.groupValues?.get(1)
        val beforeMerchant=Regex("(?i)\\b(?:at|from|to|by)\\s+(.+?)(?:\\s+(?:for|of|in the amount of|in the amount|amount|total|was|charged))?\\s*[:—-]?$").find(before)?.groupValues?.get(1)
        var merchant=afterMerchant?:beforeMerchant
        if(merchant==null) {
            // "Merchant: $12.34", "$12.34 — Merchant", or title=merchant/body=amount.
            val leading=before.replace(Regex("(?i)^(?:TD\\s+MySpend\\s*[:—-]?\\s*)?(?:new (?:purchase|transaction)|purchase alert|transaction alert|purchase|transaction|refund|deposit|payment)\\s*[:—-]\\s*"),"")
                .trim(' ',':','-','—','·')
            val trailing=after.trim(' ',':','-','—','·')
            merchant=when {
                leading.isNotBlank()&&!transactionWord.containsMatchIn(leading)&&!genericLabel.matches(leading)->leading
                trailing.isNotBlank()&&!transactionWord.containsMatchIn(trailing)&&!genericLabel.matches(trailing)->trailing
                title.isNotBlank()&&!transactionWord.containsMatchIn(title)&&!genericLabel.matches(title)&&money(title,true).isEmpty()->title
                else->null
            }
        }
        val cleaned=merchant?.replace(accountTail,"")?.replace(Regex("(?i)\\s+(?:for|of|in the amount of|in the amount|amount|total|was|charged)\\s*$"),"")
            ?.trim(' ',':','-','—','·','!','.')
            ?.take(100)?.takeIf{it.length>=2&&!genericLabel.matches(it)&&!summary.containsMatchIn(it)&&it.any(Char::isLetter)}
            ?:return null
        // A merchant can contain terms such as "Deposit", "Transfer" or "Refund".
        // Infer the event type from the notification wording, not the merchant name.
        val eventContext=context.replace(Regex(Regex.escape(cleaned),RegexOption.IGNORE_CASE)," ")
        val credited=creditOf.containsMatchIn(eventContext)||inflowWord.containsMatchIn(eventContext)
        val debited=debitOf.containsMatchIn(eventContext)||sentTransfer.containsMatchIn(eventContext)||purchaseWord.containsMatchIn(eventContext)
        val taggedTransfer=tdTransferDescriptor.containsMatchIn(cleaned)
        val hint=when {
            holdWord.containsMatchIn(eventContext)->"HOLD"
            taggedTransfer -> if(credited!=debited)"TRANSFER" else null
            transferWord.containsMatchIn(eventContext)->"TRANSFER"
            refundWord.containsMatchIn(eventContext)->"REFUND"
            incomeWord.containsMatchIn(eventContext)->"INCOME"
            purchaseWord.containsMatchIn(eventContext)->"PURCHASE"
            debitOf.containsMatchIn(eventContext)&&!credited->"PURCHASE"
            else->null
        }
        val signed=when {
            hint in setOf("REFUND","INCOME")->-abs(number)
            hint=="PURCHASE"||hint=="HOLD"->abs(number)
            credited&&!debited->-abs(number)
            debited&&!credited->abs(number)
            else->number
        }
        // For an amount-only or untyped native alert, preserve it for review instead of guessing.
        val review=hint==null||hint in setOf("TRANSFER","HOLD","INCOME")||(debitOf.containsMatchIn(eventContext)&&!purchaseWord.containsMatchIn(eventContext))
        return NotificationRow(cleaned,signed,hint,eventContext.take(500),review)
    }

    fun classification(row:NotificationRow):Classification {
        val base=TransactionClassifier.classify(row.description+" "+row.evidence,row.amountMinor/100.0)
        if(row.kindHint==null)return if(row.requiresReview) {
            if(row.historical&&base.kind!="UNKNOWN")base.copy(status="REVIEW",needsReview=true)
            else Classification("REVIEW","UNKNOWN","Needs review",true)
        } else base
        val result=when(row.kindHint) {
            "PURCHASE"->when {
                base.kind=="PURCHASE"->base
                else->Classification("POSTED","PURCHASE","Other",false)
            }
            "REFUND"->Classification("POSTED","REFUND","Other",false)
            // A deposit could be money moved from the user's own account. Confirm before
            // treating it as new income, even if the bank labels it a deposit.
            "INCOME"->Classification("REVIEW","INCOME","Income",true)
            "HOLD"->Classification("PENDING","HOLD","Fuel",false)
            "TRANSFER"->TransactionClassifier.classify(row.evidence,row.amountMinor/100.0).let {
                if(it.kind=="CARD_PAYMENT")it else Classification("REVIEW","TRANSFER","Transfers",true)
            }
            else->base
        }
        return if(row.historical||row.requiresReview&&result.status=="POSTED")result.copy(status="REVIEW",needsReview=true) else result
    }

    private fun walletRow(text:String):NotificationRow? {
        val lower=text.lowercase(Locale.ROOT)
        if(listOf("loyalty","offer","boarding pass","transit pass","added to wallet").any{lower.contains(it)})return null
        val match=Regex("(?i)(?:CAD|USD)?\\s*\\$\\s*(-?[0-9][0-9,]*\\.[0-9]{2})").find(text)?:return null
        val value=Money.parse(match.groupValues[1])?:return null
        val description=(text.substring(0,match.range.first)+" "+text.substring(match.range.last+1))
            .replace(Regex("(?i)google wallet|you used|purchase at|payment to|paid at|tap to pay|card ending in \\d+")," ")
            .replace(Regex("\\s+")," ").trim(' ','-','·',':','.')
        if(description.isBlank()||value==0L)return null
        val signed=if(listOf("refund","reversed","reversal","returned").any{lower.contains(it)})-abs(value)else abs(value)
        // Wallet receipts often have no bank-shaped transaction verb. Retain
        // unknown receipts for review, while explicitly described payments/refunds
        // have a type that the matching engine can compare to the issuer alert.
        val kind=if(signed<0)"REFUND" else if(Regex("(?i)\\b(?:purchase|payment|paid|you used|tap to pay)\\b").containsMatchIn(text))"PURCHASE" else null
        return NotificationRow(description.take(80),signed,kind,evidence=text.take(500),requiresReview=kind==null)
    }
}
