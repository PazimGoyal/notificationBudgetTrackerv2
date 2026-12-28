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
    val evidence:String="", val requiresReview:Boolean=false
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

    fun parse(packageName:String,title:String,body:String,big:String="",lines:List<String> = emptyList()):List<NotificationRow> {
        val fields=listOf(big,lines.joinToString("\n"),body).filter{it.isNotBlank()}.distinct()
        if(packageName==CaptureSources.TD_MYSPEND) {
            // Daily digests and aggregate balance/spend messages must never become transactions.
            if(summary.containsMatchIn(title))return emptyList()
            val candidates=(fields+title).filter{it.isNotBlank()}.distinct()
            val direct=candidates.mapNotNull{tdRow(title,it)}
            // A title may hold the amount while the description is in the body, or vice versa.
            val combined=fields.filterNot{it.equals(title,true)||it.contains(title,true)&&title.isNotBlank()}
                .mapNotNull{tdRow(title,listOf(title,it).filter{v->v.isNotBlank()}.joinToString(" "))}
            val rows=(direct+combined).distinct()
            if(rows.isEmpty())return emptyList()
            // Different monetary amounts in different text representations are ambiguous.
            if(rows.map{it.amountMinor}.distinct().size!=1)return emptyList()
            return listOf(rows.firstOrNull{!it.requiresReview&&it.kindHint!=null} ?: rows.firstOrNull{it.kindHint!=null} ?: rows.first())
        }
        if(packageName==CaptureSources.SCOTIA) {
            // Scotia sends individual Interac alerts as sentences; they are not the
            // merchant/amount lines used by the Last Five Transactions alert.
            val transferAlert=scotiaTransfer.containsMatchIn(title)||fields.any{scotiaTransfer.containsMatchIn(it)}
            if(transferAlert) {
                val candidates=fields.mapNotNull{scotiaTransferRow(title,it)}+listOfNotNull(scotiaTransferRow(title,title))
                if(candidates.isNotEmpty()) {
                    if(candidates.map{it.signedMinor}.distinct().size!=1)return emptyList()
                    return listOf(candidates.first())
                }
                // A failed/request/aggregate transfer alert must not fall through
                // to the generic parser. Preserve genuine legacy batches below.
                val batch=fields.map{legacyRows(it)}.maxByOrNull{it.size}.orEmpty()
                return if(batch.isNotEmpty()&&!scotiaTransfer.containsMatchIn(title)&&fields.none{rejectedTransfer.containsMatchIn(it)})batch else emptyList()
            }
        }
        if(packageName==CaptureSources.WALLET) {
            return walletRow(listOf(title,fields.firstOrNull().orEmpty()).filter{it.isNotBlank()}.distinct().joinToString(" "))?.let(::listOf).orEmpty()
        }
        // Parse each field and select the richest actual batch. No multiline-regex counting bug.
        return (fields+title).map{legacyRows(it)}.maxByOrNull{it.size}.orEmpty()
    }

    /** Preserve old keys for other sources. MySpend replay identity does not change when the user maps an account. */
    fun receiptKey(packageName:String,notificationKey:String,postTime:Long,accountIdentity:String,description:String,signedMinor:Long,ordinal:Int):String =
        "notification:"+ImportReconciler.hash(listOf(packageName,notificationKey,postTime.toString(),
            if(packageName==CaptureSources.TD_MYSPEND)"myspend" else accountIdentity,description,signedMinor.toString(),ordinal.toString()).joinToString("|"))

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
        val monetary=amount.findAll(text).toList()
        if(monetary.size!=1)return null
        val match=monetary.single()
        val number=Money.parse(match.groupValues[1])?.takeIf{it!=0L}?:return null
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
                title.isNotBlank()&&!transactionWord.containsMatchIn(title)&&!genericLabel.matches(title)&&!amount.containsMatchIn(title)->title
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
        val review=hint==null||hint in setOf("TRANSFER","HOLD","INCOME")
        return NotificationRow(cleaned,signed,hint,eventContext.take(500),review)
    }

    fun classification(row:NotificationRow):Classification {
        val base=TransactionClassifier.classify(row.description+" "+row.evidence,row.amountMinor/100.0)
        if(row.kindHint==null)return if(row.requiresReview) Classification("REVIEW","UNKNOWN","Needs review",true) else base
        return when(row.kindHint) {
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
    }

    private fun walletRow(text:String):NotificationRow? {
        val lower=text.lowercase(Locale.ROOT)
        if(listOf("loyalty","offer","boarding pass","transit pass","added to wallet").any{lower.contains(it)})return null
        val match=Regex("(?i)(?:CAD|USD)?\\s*\\$\\s*(-?[0-9][0-9,]*\\.[0-9]{2})").find(text)?:return null
        val value=Money.parse(match.groupValues[1])?:return null
        val description=(text.substring(0,match.range.first)+" "+text.substring(match.range.last+1))
            .replace(Regex("(?i)google wallet|you used|purchase at|payment to|tap to pay|card ending in \\d+")," ")
            .replace(Regex("\\s+")," ").trim(' ','-','·',':','.')
        if(description.isBlank()||value==0L)return null
        val signed=if(listOf("refund","reversed","reversal","returned").any{lower.contains(it)})-abs(value)else abs(value)
        return NotificationRow(description.take(80),signed)
    }
}
