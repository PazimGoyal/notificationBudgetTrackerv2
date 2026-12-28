package ca.personalbudget.local.data

enum class BalanceEffect { APPLIED, COVERED_BY_SNAPSHOT, NOT_POSTED, WRONG_ACCOUNT, INVESTMENT_INTERNAL }

/** Account balances are statement/manual snapshots plus later posted movements.
 * A confirmed reconciliation exception belongs only to the current snapshot and linked pair.
 */
object AccountLedger {
    fun effect(account: FinancialAccount, tx: Transaction): BalanceEffect {
        if (tx.accountId != account.id || !tx.currency.equals(account.currency, true)) return BalanceEffect.WRONG_ACCOUNT
        if (tx.status != "POSTED" || tx.kind == "HOLD") return BalanceEffect.NOT_POSTED
        if (account.valueTracked && (!InvestmentTracking.isFunding(tx) || StatementDates.localDay(tx.occurredAt) > java.time.LocalDate.now())) return BalanceEffect.INVESTMENT_INTERNAL
        if (tx.transferGroupId != null && tx.matchedTransactionId != null &&
            tx.balanceTreatmentSnapshotAt == account.snapshotRecordedAt) {
            if (tx.balanceTreatment == "APPLY") return BalanceEffect.APPLIED
            if (tx.balanceTreatment == "INCLUDED") return BalanceEffect.COVERED_BY_SNAPSHOT
        }
        return if (tx.occurredAt > account.updatedAt ||
            (tx.externalFingerprint.startsWith("manual:") && tx.capturedAt > account.snapshotRecordedAt &&
                StatementDates.localDay(tx.occurredAt) == StatementDates.localDay(account.updatedAt) &&
                StatementDates.localDay(tx.occurredAt) == StatementDates.localDay(tx.capturedAt)))
            BalanceEffect.APPLIED else BalanceEffect.COVERED_BY_SNAPSHOT
    }

    fun signedMovement(account: FinancialAccount, tx: Transaction): Long {
        if (effect(account, tx) != BalanceEffect.APPLIED) return 0L
        return movementSign(account,tx)
    }

    /** The booked movement whether applied dynamically or already included in the saved balance. */
    fun bookedMovement(account: FinancialAccount, tx: Transaction): Long =
        when(effect(account,tx)) {
            BalanceEffect.APPLIED,BalanceEffect.COVERED_BY_SNAPSHOT -> movementSign(account,tx)
            else -> 0L
        }

    private fun movementSign(account:FinancialAccount,tx:Transaction):Long {
        val signed=if(tx.direction=="INFLOW")tx.amountMinor else -tx.amountMinor
        return if(account.isLiability)-signed else signed
    }

    fun balance(account: FinancialAccount, rows: List<Transaction>): Long =
        account.balanceMinor + rows.sumOf { signedMovement(account, it) }
}
