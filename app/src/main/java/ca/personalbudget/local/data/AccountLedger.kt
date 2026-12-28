package ca.personalbudget.local.data

/** A balance is a statement/manual snapshot. Only later posted movements affect it. */
object AccountLedger {
    fun balance(account: FinancialAccount, rows: List<Transaction>): Long {
        return account.balanceMinor + rows.asSequence()
            .filter { it.accountId == account.id && it.currency.equals(account.currency, true) &&
                it.status == "POSTED" && it.kind != "HOLD" && (it.occurredAt > account.updatedAt ||
                    (it.externalFingerprint.startsWith("manual:") && it.capturedAt > account.snapshotRecordedAt &&
                        StatementDates.localDay(it.occurredAt) == StatementDates.localDay(account.updatedAt) &&
                        StatementDates.localDay(it.occurredAt) == StatementDates.localDay(it.capturedAt))) }
            .sumOf { tx ->
                val signed = if (tx.direction == "INFLOW") tx.amountMinor else -tx.amountMinor
                if (account.isLiability) -signed else signed
            }
    }
}
