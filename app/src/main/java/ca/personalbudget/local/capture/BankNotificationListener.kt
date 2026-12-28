package ca.personalbudget.local.capture

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.CategoryEngine
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.reconcile.IngestOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.lang.ref.WeakReference
import kotlinx.coroutines.cancel

class BankNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        @Volatile private var connected:WeakReference<BankNotificationListener>?=null
        /** Explicit user action only. Android exposes active alerts, not dismissed history. */
        fun replayActive(packageName:String):Int? {
            val service=connected?.get()?:return null
            if(!CaptureSources.allowed(packageName,service.capturePrefs().getStringSet("allowed_packages",emptySet())?:emptySet()))return null
            return runCatching {
                val notifications=service.activeNotifications.orEmpty().filter{it.packageName==packageName}
                notifications.forEach{service.onNotificationPosted(it)}
                notifications.size
            }.getOrNull()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected=WeakReference(this)
        capturePrefs().edit().putBoolean("listener_connected", true).apply()
        recordEvent("Listener connected", "")
    }

    override fun onListenerDisconnected() {
        if(connected?.get()===this)connected=null
        capturePrefs().edit().putBoolean("listener_connected", false).apply()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if(connected?.get()===this)connected=null
        capturePrefs().edit().putBoolean("listener_connected",false).apply()
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = capturePrefs()
        val allowed = prefs.getStringSet("allowed_packages", emptySet()) ?: emptySet()
        // Do not read unrelated notification content or let it overwrite bank diagnostics.
        if (!CaptureSources.supported(sbn.packageName)) return
        if (!CaptureSources.allowed(sbn.packageName,allowed)) {
            recordEvent("Ignored: app not selected in capture settings",sbn.packageName)
            return
        }
        // Group summaries often repeat child notifications or contain aggregate amounts.
        if (sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0 && sbn.packageName==CaptureSources.TD_MYSPEND) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val body = extras.getCharSequence("android.text")?.toString().orEmpty()
        val big = extras.getCharSequence("android.bigText")?.toString().orEmpty()
        val lines = extras.getCharSequenceArray("android.textLines")?.mapNotNull { it?.toString() }.orEmpty()
        // Some apps place monetary content in expanded title, subtext or summary fields.
        val supplemental = listOf("android.title.big","android.subText","android.summaryText")
            .mapNotNull { extras.getCharSequence(it)?.toString()?.takeIf(String::isNotBlank) }
        val parsedRows=NotificationCapture.parse(sbn.packageName,title,body,big,lines,supplemental)
        if (parsedRows.isEmpty()) {
            recordEvent("No transaction amount found, or non-transaction alert skipped", sbn.packageName)
            return
        }

        val label = prefs.getString("account_" + sbn.packageName, null) ?: ("Notification · " + sbn.packageName)
        val accountId = prefs.getString("account_id_" + sbn.packageName,null)
        scope.launch {
            runCatching {
                val dao = BudgetDatabase.get(applicationContext).transactions()
                val configuredAccount = (accountId?.let { dao.accountById(it) } ?: if(sbn.packageName!=CaptureSources.TD_MYSPEND)dao.findAccountByName(label)else null)
                    ?.takeUnless { it.archived || (sbn.packageName==CaptureSources.TD_MYSPEND&&!it.currency.equals("CAD",true)) ||
                        (it.type=="CREDIT_CARD"&&parsedRows.any{row->row.kindHint=="TRANSFER"&&(row.description.contains("E-Transfer",true)||row.description.startsWith("E-TFR",true))}) }
                val merchantRules = dao.getMerchantRules()
                var inserted = 0
                var duplicateReview = 0
                var matched = 0
                var review = 0
                var unassigned = 0
                val batchIds = mutableListOf<Long>()
                val counts = mutableMapOf<String, Int>()
                val amountCounts = mutableMapOf<String, Int>()
                parsedRows.forEach { row ->
                    val matchedAccount=configuredAccount?.takeIf{row.currency==null||row.currency.equals(it.currency,true)}
                    val account=matchedAccount?.name?:label
                    val description = CategoryEngine.cleanMerchant(row.description)
                    val classification = NotificationCapture.classification(row.copy(description=description))
                    val legacy = sha256(listOf(sbn.packageName, account, row.description,
                        (row.signedMinor / 100.0).toString(), sbn.postTime.toString()).joinToString("|"))
                    val learned = CategoryEngine.categorize(description, merchantRules)
                    val category = when(classification.kind) {
                        "INCOME" -> "Income"
                        "TRANSFER","CARD_PAYMENT" -> classification.category
                        else -> if (learned == "Other") classification.category else learned
                    }
                    val signedDirection = row.direction
                    val rowKey = listOf(description, row.signedMinor.toString()).joinToString("|")
                    val ordinal = (counts[rowKey] ?: 0) + 1
                    counts[rowKey] = ordinal
                    val key = NotificationCapture.receiptKey(sbn.packageName,sbn.key,sbn.postTime,matchedAccount?.id?:account,description,row.signedMinor,ordinal)
                    val currency = row.currency ?: matchedAccount?.currency ?: "CAD"
                    val identityCurrency = row.currency ?: "CAD"
                    val amountKey="$identityCurrency|${row.amountMinor}"
                    val amountOrdinal=(amountCounts[amountKey]?:0)+1
                    amountCounts[amountKey]=amountOrdinal
                    val alertKey=NotificationCapture.alertIdentity(sbn.packageName,sbn.key,sbn.postTime,identityCurrency,row.amountMinor,amountOrdinal)
                    val tx = Transaction(sourceAccount = account, accountId = matchedAccount?.id,
                        merchant = description.take(100), amountMinor = row.amountMinor, currency = currency,
                        occurredAt = sbn.postTime, rawText = if(row.rawAlert.isNotBlank()) "[Notification] "+row.rawAlert+"\n"+row.evidence else row.description + " " + java.math.BigDecimal.valueOf(row.signedMinor, 2).toPlainString(),
                        status = if (matchedAccount == null || classification.kind in setOf("CARD_PAYMENT","TRANSFER")) "REVIEW" else classification.status,
                        kind = classification.kind, category = category, externalFingerprint = key, direction = signedDirection)
                    val result = dao.ingestNotification(tx, key, alertKey, batchIds, if (ordinal == 1) legacy else null)
                    result.id?.let { batchIds.add(it) }
                    when (result.outcome) {
                        IngestOutcome.INSERTED -> {
                            inserted++
                            if(tx.status=="REVIEW")review++
                            if(matchedAccount==null)unassigned++
                        }
                        IngestOutcome.DUPLICATE_REVIEW -> duplicateReview++
                        else -> matched++
                    }
                }
                ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao)
                recordEvent("Captured $inserted ($review to Review); matched/replayed $matched; possible duplicates $duplicateReview"+(if(unassigned>0)" · $unassigned unassigned" else ""), sbn.packageName)
            }.onFailure {
                recordEvent("Capture error: " + (it.message ?: it.javaClass.simpleName).take(100), sbn.packageName)
            }
        }
    }

    private fun capturePrefs() = getSharedPreferences("capture", MODE_PRIVATE)

    private fun recordEvent(message: String, packageName: String) {
        val now=System.currentTimeMillis()
        capturePrefs().edit()
            .putString("last_event", message)
            .putString("last_package", packageName)
            .putLong("last_event_at", now)
            .apply {
                if(CaptureSources.supported(packageName)) {
                    putString("source_event_"+packageName,message)
                    putLong("source_at_"+packageName,now)
                }
            }.apply()
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
