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

class BankNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = getSharedPreferences("capture", MODE_PRIVATE)
        val allowed = prefs.getStringSet("allowed_packages", setOf()) ?: emptySet()
        if (allowed.isEmpty() || sbn.packageName !in allowed) return

        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val body = extras.getCharSequence("android.text")?.toString().orEmpty()
        val big = extras.getCharSequence("android.bigText")?.toString().orEmpty()
        val raw = listOf(title, body, big).filter { it.isNotBlank() }.distinct().joinToString(" | ")
        if (raw.isBlank()) return

        val amount = Regex("(?:CAD|C\\$|\\$)\\s?([0-9,]+\\.[0-9]{2})", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: return
        val account = prefs.getString("account_" + sbn.packageName, "Bank notification") ?: "Bank notification"
        val classification = TransactionClassifier.classify(raw, amount)
        val fingerprint = sha256(listOf(sbn.packageName, raw, sbn.postTime.toString()).joinToString("|"))

        scope.launch {
            val dao = BudgetDatabase.get(applicationContext).transactions()
            if (dao.findFingerprint(fingerprint) != null) return@launch
            val learned = CategoryEngine.categorize(raw, dao.getMerchantRules())
            val category = if (learned == "Other") classification.category else learned
            dao.insert(
                Transaction(
                    sourceAccount = account,
                    merchant = title.ifBlank { "Unknown merchant" },
                    amountMinor = (amount * 100).toLong(),
                    occurredAt = sbn.postTime,
                    rawText = raw,
                    status = classification.status,
                    kind = classification.kind,
                    category = category,
                    externalFingerprint = fingerprint
                )
            )
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
