package ca.personalbudget.local.capture

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.CategoryEngine
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.reconcile.TransactionClassifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.Locale

class BankNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        capturePrefs().edit().putBoolean("listener_connected", true).apply()
        recordEvent("Listener connected", "")
    }

    override fun onListenerDisconnected() {
        capturePrefs().edit().putBoolean("listener_connected", false).apply()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = capturePrefs()
        val allowed = prefs.getStringSet("allowed_packages", emptySet()) ?: emptySet()
        if (sbn.packageName !in allowed) {
            recordEvent(if (allowed.isEmpty()) "No banking apps selected" else "Ignored: app not selected", sbn.packageName)
            return
        }

        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val body = extras.getCharSequence("android.text")?.toString().orEmpty()
        val big = extras.getCharSequence("android.bigText")?.toString().orEmpty()
        val lines = extras.getCharSequenceArray("android.textLines")?.mapNotNull { it?.toString() }.orEmpty()
        // Scotia's "last five transactions" alert is a batch: each transaction is on its own line.
        // Prefer the richest notification field instead of flattening the whole alert into one string.
        val transactionText = listOf(big, lines.joinToString("\n"), body)
            .filter { it.isNotBlank() }
            .maxByOrNull { candidate -> transactionLineRegex.findAll(candidate).count() }
            .orEmpty()
        val parsedRows = parseTransactionRows(transactionText)
        if (parsedRows.isEmpty()) {
            recordEvent("Ignored: no transaction rows found in notification", sbn.packageName)
            return
        }

        val account = prefs.getString("account_" + sbn.packageName, "Bank notification") ?: "Bank notification"
        scope.launch {
            runCatching {
                val dao = BudgetDatabase.get(applicationContext).transactions()
                val matchedAccount = dao.findAccountByName(account)
                val merchantRules = dao.getMerchantRules()
                var inserted = 0
                parsedRows.forEach { row ->
                    val classification = TransactionClassifier.classify(row.description, row.amount)
                    val fingerprint = sha256(listOf(sbn.packageName, account, row.description, row.signedAmount.toString(), sbn.postTime.toString()).joinToString("|"))
                    if (dao.findFingerprint(fingerprint) != null) return@forEach

                    val learned = CategoryEngine.categorize(row.description, merchantRules)
                    val category = if (learned == "Other") classification.category else learned
                    val signedDirection = if (row.signedAmount < 0.0) "INFLOW" else "OUTFLOW"
                    dao.insert(
                        Transaction(
                            sourceAccount = account,
                            accountId = matchedAccount?.id,
                            merchant = row.description.take(80),
                            amountMinor = (row.amount * 100).toLong(),
                            occurredAt = sbn.postTime,
                            rawText = row.description + " $" + String.format(Locale.US, "%.2f", row.signedAmount),
                            status = if (matchedAccount == null || classification.kind in setOf("CARD_PAYMENT", "TRANSFER")) "REVIEW" else classification.status,
                            kind = classification.kind,
                            category = category,
                            externalFingerprint = fingerprint,
                            direction = signedDirection
                        )
                    )
                    inserted++
                }
                ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao)
                recordEvent("Captured $inserted transaction row(s) from notification", sbn.packageName)
            }.onFailure {
                recordEvent("Capture error: " + (it.message ?: it.javaClass.simpleName).take(100), sbn.packageName)
            }
        }
    }

    private data class ParsedNotificationRow(val description: String, val signedAmount: Double) {
        val amount: Double get() = kotlin.math.abs(signedAmount)
    }

    private val transactionLineRegex = Regex(
        "^\\s*(.+?)\\s+\\$\\s*(-?[0-9][0-9,]*\\.[0-9]{2})\\s*$",
        RegexOption.IGNORE_CASE
    )

    private fun parseTransactionRows(text: String): List<ParsedNotificationRow> =
        text.lineSequence().mapNotNull { line ->
            val match = transactionLineRegex.find(line.trim()) ?: return@mapNotNull null
            val description = match.groupValues[1].trim().trimEnd(':')
            val amount = match.groupValues[2].replace(",", "").toDoubleOrNull() ?: return@mapNotNull null
            if (description.isBlank()) null else ParsedNotificationRow(description, amount)
        }.toList()

    private fun capturePrefs() = getSharedPreferences("capture", MODE_PRIVATE)

    private fun recordEvent(message: String, packageName: String) {
        capturePrefs().edit()
            .putString("last_event", message)
            .putString("last_package", packageName)
            .putLong("last_event_at", System.currentTimeMillis())
            .apply()
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
