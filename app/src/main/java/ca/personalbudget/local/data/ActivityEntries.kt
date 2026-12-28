package ca.personalbudget.local.data

/** Presentation only: two persisted legs remain separate for balances, filtering and audit. */
data class ActivityEntry(val primary: Transaction, val counterpart: Transaction? = null) {
    val key: String get() = if (counterpart != null) "transfer:${minOf(primary.id,counterpart.id)}:${maxOf(primary.id,counterpart.id)}" else "transaction:" + primary.id
    val from: Transaction get() = if (primary.direction == "OUTFLOW") primary else counterpart ?: primary
    val to: Transaction get() = if (primary.direction == "INFLOW") primary else counterpart ?: primary
}

object ActivityEntries {
    fun counterpart(tx: Transaction, byId: Map<Long, Transaction>): Transaction? {
        val other = tx.matchedTransactionId?.let { byId[it] } ?: return null
        return other.takeIf {
            tx.transferGroupId != null && it.transferGroupId == tx.transferGroupId &&
                it.id != tx.id && it.matchedTransactionId == tx.id && tx.accountId != null && it.accountId != null &&
                tx.accountId != it.accountId && tx.amountMinor > 0 && it.amountMinor > 0 &&
                (!tx.currency.equals(it.currency,true) || tx.amountMinor == it.amountMinor) && setOf(tx.direction,it.direction) == setOf("OUTFLOW","INFLOW") &&
                tx.status == "POSTED" && it.status == "POSTED" && tx.kind in setOf("TRANSFER","CARD_PAYMENT") && it.kind == tx.kind
        }
    }

    fun group(visibleRows: List<Transaction>, allRows: List<Transaction>): List<ActivityEntry> {
        val byId = allRows.associateBy { it.id }
        val shown = mutableSetOf<String>()
        return visibleRows.mapNotNull { tx ->
            val entry = ActivityEntry(tx, counterpart(tx, byId))
            if (shown.add(entry.key)) entry else null
        }
    }
}
