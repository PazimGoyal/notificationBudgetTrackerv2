package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.data.CategoryEngine
import ca.personalbudget.local.data.Transaction
import java.security.MessageDigest
import java.util.Locale

enum class IngestOutcome { INSERTED, MATCHED, DUPLICATE_REVIEW, REPLAY }
data class IngestResult(val id: Long?, val outcome: IngestOutcome)

object ImportReconciler {
    fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun merchant(value: String): String = CategoryEngine.cleanMerchant(value).uppercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").split(" ")
        .filter { it.isNotBlank() && it !in setOf("DEBIT", "CREDIT", "CARD", "PURCHASE", "TRANSACTION", "POS", "VISA", "MASTERCARD") }
        .joinToString(" ")

    fun sameAccount(a: Transaction, b: Transaction): Boolean =
        if (a.accountId != null && b.accountId != null) a.accountId == b.accountId
        else a.sourceAccount.isNotBlank() && a.sourceAccount.equals(b.sourceAccount, true)

    /** A formerly unassigned alert may match a newly mapped receipt, but is never a strong match. */
    private fun unassignedNotificationPair(a:Transaction,b:Transaction):Boolean =
        (a.accountId==null||b.accountId==null)&&
        a.transferGroupId==null&&b.transferGroupId==null&&a.matchedTransactionId==null&&b.matchedTransactionId==null&&
        a.status!="PENDING"&&b.status!="PENDING"&&
        NotificationDuplicates.sources(a,emptyList()).intersect(NotificationDuplicates.sources(b,emptyList())).isNotEmpty()&&
        daysNearAndSimilar(a,b)
    private fun daysNearAndSimilar(a:Transaction,b:Transaction)=StatementDates.daysApart(a.occurredAt,b.occurredAt)<=2&&similarity(a.merchant,b.merchant)>=0.9

    fun swappedDate(a: Long,b: Long): Boolean {
        val x = StatementDates.localDay(a); val y = StatementDates.localDay(b)
        return x != y && x.year == y.year && x.monthValue == y.dayOfMonth && x.dayOfMonth == y.monthValue
    }

    fun possible(a: Transaction, b: Transaction): Boolean =
        (sameAccount(a,b)||unassignedNotificationPair(a,b)) && a.currency.equals(b.currency, true) && a.amountMinor == b.amountMinor &&
            a.direction == b.direction && a.kind != "HOLD" && b.kind != "HOLD" &&
            ((StatementDates.daysApart(a.occurredAt,b.occurredAt) <= 2 &&
                (similarity(a.merchant,b.merchant) >= 0.4 || StatementDates.daysApart(a.occurredAt,b.occurredAt) == 0L)) ||
                (swappedDate(a.occurredAt,b.occurredAt) && similarity(a.merchant,b.merchant) >= 0.9))

    fun strong(a: Transaction, b: Transaction): Boolean {
        if (a.accountId == null || a.accountId != b.accountId || !possible(a, b)) return false
        val compatible = a.kind == b.kind || a.kind == "UNKNOWN" || b.kind == "UNKNOWN" ||
            (setOf(a.kind, b.kind).all { it in setOf("PURCHASE", "FEE") })
        return compatible && StatementDates.daysApart(a.occurredAt, b.occurredAt) == 0L &&
            similarity(a.merchant, b.merchant) >= 0.9
    }

    fun similarity(a: String, b: String): Double {
        val x = merchant(a); val y = merchant(b)
        if (x.isBlank() || y.isBlank()) return 0.0
        if (x == y) return 1.0
        val left = x.split(" ").toSet(); val right = y.split(" ").toSet()
        val small = if (left.size <= right.size) left else right
        val large = if (left.size <= right.size) right else left
        if (small.joinToString("").length >= 6 && large.containsAll(small)) return 0.92
        return (left intersect right).size.toDouble() / (left union right).size
    }

    /** Identical rows within a statement have separate occurrence numbers. */
    fun rowIdentity(tx: Transaction): String = listOf(
        tx.accountId ?: tx.sourceAccount.trim().lowercase(Locale.ROOT),
        StatementDates.localDay(tx.occurredAt).toString(), tx.amountMinor.toString(),
        tx.currency.uppercase(Locale.ROOT), tx.direction, merchant(tx.merchant)
    ).joinToString("|")
}
