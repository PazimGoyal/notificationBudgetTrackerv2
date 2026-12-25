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
        val raw = (listOf(title, body, big) + lines).filter { it.isNotBlank() }.distinct().joinToString(" | ")
        if (raw.isBlank()) {
            recordEvent("Ignored: notification had no readable text", sbn.packageName)
            return
        }

        val amount = extractAmount(raw)
        if (amount == null || amount <= 0.0) {
            recordEvent("Ignored: no supported currency amount found", sbn.packageName)
            return
        }

        val account = prefs.getString("account_" + sbn.packageName, "Bank notification") ?: "Bank notification"
        val classification = TransactionClassifier.classify(raw, amount)
        val fingerprint = sha256(listOf(sbn.packageName, raw, sbn.postTime.toString()).joinToString("|"))

        scope.launch {
            runCatching {
                val dao = BudgetDatabase.get(applicationContext).transactions()
                if (dao.findFingerprint(fingerprint) != null) {
                    recordEvent("Duplicate notification ignored", sbn.packageName)
                    return@launch
                }
                val matchedAccount = dao.findAccountByName(account)
                val learned = CategoryEngine.categorize(raw, dao.getMerchantRules())
                val category = if (learned == "Other") classification.category else learned
                dao.insert(
                    Transaction(
                        sourceAccount = account,
                        accountId = matchedAccount?.id,
                        merchant = title.ifBlank { raw.take(80) },
                        amountMinor = (amount * 100).toLong(),
                        occurredAt = sbn.postTime,
                        rawText = raw,
                        status = if (matchedAccount == null || classification.kind in setOf("CARD_PAYMENT", "TRANSFER")) "REVIEW" else classification.status,
                        kind = classification.kind,
                        category = category,
                        externalFingerprint = fingerprint,
                        direction = if (listOf("payment received", "thank you for your payment", "payment credited", "credit to your account", "deposit received", "incoming transfer", "transfer from").any(raw.lowercase(Locale.CANADA)::contains)) "INFLOW" else "OUTFLOW"
                    )
                )
                ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao)
                recordEvent("Captured transaction: " + String.format(Locale.CANADA, "$%.2f", amount), sbn.packageName)
            }.onFailure {
                recordEvent("Capture error: " + (it.message ?: it.javaClass.simpleName).take(100), sbn.packageName)
            }
        }
    }

    private fun extractAmount(text: String): Double? {
        // Require a currency marker so dates and reference numbers are not mistaken for charges.
        val patterns = listOf(
            Regex("(?:CAD|C\\$|\\$)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE),
            Regex("([0-9][0-9,]*\\.[0-9]{2})\\s*(?:CAD|C\\$)", RegexOption.IGNORE_CASE)
        )
        return patterns.asSequence().mapNotNull { it.find(text)?.groupValues?.get(1) }
            .mapNotNull { it.replace(",", "").toDoubleOrNull() }.firstOrNull()
    }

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
