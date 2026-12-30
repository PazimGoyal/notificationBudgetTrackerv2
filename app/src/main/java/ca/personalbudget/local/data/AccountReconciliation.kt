package ca.personalbudget.local.data

/** A bank balance is an observation, not an income/expense or transfer.
 * A new snapshot covers already posted movements, while future movements remain separate.
 */
object AccountReconciliation {
    data class Plan(val account: FinancialAccount, val check: AccountCheck, val previousBalance: Long)

    fun validActual(account: FinancialAccount, actual: Long): Boolean =
        actual != Long.MIN_VALUE && (!account.valueTracked || actual >= 0L)

    fun difference(actual: Long, app: Long): Long? =
        runCatching { Math.subtractExact(actual, app) }.getOrNull()

    fun plan(account: FinancialAccount, rows: List<Transaction>, actual: Long, checkedAt: Long,
             updateBalance: Boolean): Plan {
        require(validActual(account, actual)) { "Enter a valid balance in the account currency." }
        val before = AccountLedger.balance(account, rows)
        require(difference(actual, before) != null) { "Balance difference is outside the supported range." }
        if (!updateBalance) return Plan(account, AccountCheck(account.id, checkedAt, actual, before, account.currency), before)
        require(!account.archived || actual == 0L) { "Restore the archived account before setting a nonzero balance." }
        require(StatementDates.localDay(account.updatedAt) <= StatementDates.localDay(checkedAt)) {
            "The saved balance is dated in the future. Review its date before reconciling."
        }
        require(rows.none { it.occurredAt > checkedAt && AccountLedger.signedMovement(account, it) != 0L }) {
            "Future-dated posted activity affects this balance. Correct its date or save a check only."
        }
        // Give every new snapshot a distinct identity so old linked-transfer overrides expire.
        val recordedAt = maxOf(checkedAt, Math.addExact(account.snapshotRecordedAt, 1L))
        val updated = account.copy(balanceMinor = actual, updatedAt = checkedAt, snapshotRecordedAt = recordedAt)
        require(InvestmentTracking.validAccount(updated)) { "Review the investment contribution baseline before updating the value." }
        val after = AccountLedger.balance(updated, rows)
        require(after == actual) { "Some posted activity would still change the new balance. Review those entries first." }
        return Plan(updated, AccountCheck(account.id, checkedAt, actual, after, account.currency), before)
    }
}
