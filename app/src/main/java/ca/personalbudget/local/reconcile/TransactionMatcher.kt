package ca.personalbudget.local.reconcile
import ca.personalbudget.local.data.TransactionDao
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import java.util.UUID

/** Conservatively links opposite-side entries belonging to two different accounts. */
object TransactionMatcher {
    suspend fun linkUnambiguous(dao: TransactionDao): Int {
        val rows = dao.observeAll().first()
        val eligible = rows.filter { it.matchedTransactionId == null && it.accountId != null &&
            it.kind in setOf("CARD_PAYMENT", "TRANSFER") && it.direction in setOf("INFLOW", "OUTFLOW") }
        val candidates = eligible.associate { tx -> tx.id to eligible.filter { other ->
            other.id != tx.id && other.accountId != tx.accountId && other.currency.equals(tx.currency, true) &&
                other.amountMinor == tx.amountMinor && other.direction != tx.direction &&
                compatibleKinds(tx.kind, other.kind) && abs(tx.occurredAt - other.occurredAt) <= FIVE_DAYS
        }.sortedBy { abs(it.occurredAt - tx.occurredAt) } }
        var linked = 0
        val handled = mutableSetOf<Long>()
        for (tx in eligible) {
            if (tx.id in handled) continue
            val matches = candidates[tx.id].orEmpty()
            if (matches.size != 1) continue
            val other = matches.single()
            val reverse = candidates[other.id].orEmpty()
            if (reverse.size == 1 && reverse.single().id == tx.id) {
                val group = UUID.randomUUID().toString()
                dao.linkTransferSide(tx.id, group, other.id)
                dao.linkTransferSide(other.id, group, tx.id)
                handled += tx.id; handled += other.id; linked++
            }
        }
        return linked
    }
    private fun compatibleKinds(a: String, b: String) =
        (a == "CARD_PAYMENT" && b == "CARD_PAYMENT") || (a == "TRANSFER" && b == "TRANSFER")
    private const val FIVE_DAYS = 5L * 24L * 60L * 60L * 1000L
}