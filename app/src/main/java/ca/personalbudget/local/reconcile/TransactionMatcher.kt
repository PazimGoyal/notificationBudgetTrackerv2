package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.TransactionDao

/** A transfer is two opposite entries on distinct owned accounts. */
object TransactionMatcher {
    private val kinds = setOf("TRANSFER", "CARD_PAYMENT")
    fun canLink(a: Transaction, b: Transaction): Boolean =
        a.id != b.id && a.accountId != null && b.accountId != null && a.accountId != b.accountId &&
            a.matchedTransactionId == null && b.matchedTransactionId == null &&
            a.transferGroupId == null && b.transferGroupId == null &&
            a.status != "DUPLICATE_REVIEW" && b.status != "DUPLICATE_REVIEW" &&
            a.status != "PENDING" && b.status != "PENDING" && a.kind != "HOLD" && b.kind != "HOLD" &&
            a.currency.equals(b.currency, true) && a.amountMinor == b.amountMinor && a.amountMinor > 0 &&
            setOf(a.direction, b.direction) == setOf("INFLOW", "OUTFLOW") &&
            StatementDates.daysApart(a.occurredAt, b.occurredAt) <= 5

    fun suggestions(rows: List<Transaction>): List<Pair<Transaction, Transaction>> {
        val eligible = rows.filter { it.accountId != null && it.matchedTransactionId == null && it.transferGroupId == null }
        return eligible.flatMap { left -> eligible.filter { right ->
            right.id > left.id && canLink(left, right) &&
                (left.kind in kinds || right.kind in kinds || listOf(left.merchant, right.merchant).any {
                    text -> listOf("transfer", "interac", "payment received", "payment from").any { text.contains(it, true) }
                })
        }.map { left to it } }.sortedBy { StatementDates.daysApart(it.first.occurredAt, it.second.occurredAt) }
    }

    suspend fun linkUnambiguous(dao: TransactionDao): Int {
        val candidates = suggestions(dao.allTransactions())
        // Require compatible explicit transfer classifications on BOTH sides, and mutual uniqueness.
        val counts = candidates.flatMap { listOf(it.first.id, it.second.id) }.groupingBy { it }.eachCount()
        var linked = 0
        for ((a,b) in candidates) {
            if (a.kind == b.kind && a.kind in kinds && counts[a.id] == 1 && counts[b.id] == 1 &&
                dao.linkTransferPair(a.id, b.id)) linked++
        }
        return linked
    }
}
