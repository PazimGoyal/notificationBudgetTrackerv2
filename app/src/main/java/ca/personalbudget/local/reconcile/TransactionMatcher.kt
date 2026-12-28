package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.TransactionDao
import ca.personalbudget.local.data.TransferDismissal

/** A transfer is two opposite entries on distinct owned accounts. */
object TransactionMatcher {
    private val kinds = setOf("TRANSFER", "CARD_PAYMENT")
    fun canLink(a: Transaction, b: Transaction): Boolean =
        !a.linkIgnored && !b.linkIgnored && a.id != b.id && a.accountId != null && b.accountId != null && a.accountId != b.accountId &&
            a.matchedTransactionId == null && b.matchedTransactionId == null &&
            a.transferGroupId == null && b.transferGroupId == null &&
            a.status != "DUPLICATE_REVIEW" && b.status != "DUPLICATE_REVIEW" &&
            a.status != "PENDING" && b.status != "PENDING" && a.kind != "HOLD" && b.kind != "HOLD" &&
            a.currency.equals(b.currency, true) && a.amountMinor == b.amountMinor && a.amountMinor > 0 &&
            setOf(a.direction, b.direction) == setOf("INFLOW", "OUTFLOW") &&
            StatementDates.daysApart(a.occurredAt, b.occurredAt) <= 5

    /** FX pairs are never suggested or linked automatically: both original currency amounts must be confirmed. */
    fun canLinkForeign(a: Transaction,b: Transaction): Boolean =
        !a.linkIgnored && !b.linkIgnored && a.id!=b.id && a.accountId!=null && b.accountId!=null && a.accountId!=b.accountId &&
            a.transferGroupId==null && b.transferGroupId==null && a.matchedTransactionId==null && b.matchedTransactionId==null &&
            a.status in setOf("POSTED","REVIEW") && b.status in setOf("POSTED","REVIEW") &&
            a.kind in kinds && b.kind in kinds && !a.currency.equals(b.currency,true) &&
            a.amountMinor>0 && b.amountMinor>0 && setOf(a.direction,b.direction)==setOf("INFLOW","OUTFLOW") &&
            StatementDates.daysApart(a.occurredAt,b.occurredAt)<=5

    fun suggestions(rows: List<Transaction>, dismissed: Set<TransferDismissal> = emptySet()): List<Pair<Transaction, Transaction>> {
        val eligible = rows.filter { it.accountId != null && it.matchedTransactionId == null && it.transferGroupId == null }
        // Compare only opposite directions within identical amount/currency buckets.
        // Avoid a quadratic scan over an entire multi-year ledger.
        return eligible.groupBy { it.amountMinor to it.currency.uppercase(java.util.Locale.ROOT) }
            .values.flatMap { bucket ->
                val inflows = bucket.filter { it.direction == "INFLOW" }
                bucket.filter { it.direction == "OUTFLOW" }.flatMap { outflow ->
                    inflows.filter { inflow ->
                        canLink(outflow, inflow) && TransferDismissal.of(outflow.id, inflow.id) !in dismissed &&
                            (outflow.kind in kinds || inflow.kind in kinds || listOf(outflow.merchant, inflow.merchant).any {
                                text -> listOf("transfer", "interac", "payment received", "payment from").any { text.contains(it, true) }
                            })
                    }.map { inflow -> if (outflow.id < inflow.id) outflow to inflow else inflow to outflow }
                }
            }.sortedBy { StatementDates.daysApart(it.first.occurredAt, it.second.occurredAt) }

    }

    suspend fun linkUnambiguous(dao: TransactionDao, affectedIds: Set<Long>? = null): Int {
        val candidates = suggestions(dao.allTransactions(), dao.allTransferDismissals().toSet())
        // Require compatible explicit transfer classifications on BOTH sides, and mutual uniqueness.
        val counts = candidates.flatMap { listOf(it.first.id, it.second.id) }.groupingBy { it }.eachCount()
        var linked = 0
        for ((a,b) in candidates) {
            if (affectedIds != null && a.id !in affectedIds && b.id !in affectedIds) continue
            if (a.kind !in kinds || b.kind !in kinds || counts[a.id] != 1 || counts[b.id] != 1) continue
            val compatible = a.kind == b.kind || listOfNotNull(a.accountId, b.accountId).any { id ->
                dao.accountById(id)?.type == "CREDIT_CARD"
            }
            if (compatible && dao.linkTransferPair(a.id, b.id)) linked++
        }
        return linked
    }
}
