package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.TransactionDao
import kotlinx.coroutines.flow.first
import kotlin.math.abs

/** Conservatively links the two account-side records of a card payment or transfer. */
object TransactionMatcher {
    suspend fun linkUnambiguous(dao: TransactionDao): Int {
        val rows = dao.observeAll().first()
        val eligible = rows.filter {
            it.matchedTransactionId == null &&
                it.kind in setOf("CARD_PAYMENT", "TRANSFER") &&
                it.direction in setOf("INFLOW", "OUTFLOW")
        }
        val candidates = eligible.associate { tx ->
            tx.id to eligible.filter { other ->
                other.id != tx.id &&
                    other.sourceAccount != tx.sourceAccount &&
                    other.currency.equals(tx.currency, ignoreCase = true) &&
                    other.amountMinor == tx.amountMinor &&
                    other.direction != tx.direction &&
                    compatibleKinds(tx, other) &&
                    abs(tx.occurredAt - other.occurredAt) <= FIVE_DAYS
            }.sortedBy { abs(it.occurredAt - tx.occurredAt) }
        }
        var linked = 0
        val handled = mutableSetOf<Long>()
        for (tx in eligible) {
            if (tx.id in handled) continue
            val matches = candidates[tx.id].orEmpty()
            if (matches.size != 1) continue
            val other = matches.single()
            val reverse = candidates[other.id].orEmpty()
            if (reverse.size == 1 && reverse.single().id == tx.id) {
                dao.setMatchedTransaction(tx.id, other.id)
                dao.setMatchedTransaction(other.id, tx.id)
                handled += tx.id
                handled += other.id
                linked++
            }
        }
        return linked
    }

    private fun compatibleKinds(a: Transaction, b: Transaction): Boolean =
        (a.kind == "CARD_PAYMENT" && b.kind == "CARD_PAYMENT") ||
            (a.kind == "TRANSFER" && b.kind == "TRANSFER")

    private const val FIVE_DAYS = 5L * 24L * 60L * 60L * 1000L
}
