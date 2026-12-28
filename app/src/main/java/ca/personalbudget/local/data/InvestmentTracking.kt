package ca.personalbudget.local.data

import java.time.LocalDate
import java.util.Locale

/** Aggregate value mode: use total market value (cash + securities), not a trading ledger. */
object InvestmentTracking {
    enum class Activity { DEPOSIT, WITHDRAWAL, INTERNAL, UNKNOWN }
    fun activity(raw: String): Activity = when (raw.trim().uppercase(Locale.ROOT).replace(Regex("[_-]+"), " ").replace(Regex("\\s+"), " ")) {
        "DEPOSIT", "DEP", "CASH DEPOSIT", "CONTRIBUTION", "CASH CONTRIBUTION", "CASH TRANSFER IN" -> Activity.DEPOSIT
        "WITHDRAWAL", "WITHDRAW", "WD", "CASH WITHDRAWAL", "CASH TRANSFER OUT" -> Activity.WITHDRAWAL
        "BUY", "SELL", "PURCHASE", "TRADE", "DIVIDEND", "DIV", "INTEREST", "INT", "FEE", "COMMISSION",
        "REINVESTMENT", "DRIP", "STOCK SPLIT", "FX", "CURRENCY CONVERSION", "TAX", "WITHHOLDING TAX", "DISTRIBUTION" -> Activity.INTERNAL
        else -> Activity.UNKNOWN
    }
    fun isFunding(tx: Transaction): Boolean =
        tx.kind in setOf("TRANSFER", "CARD_PAYMENT") && tx.direction in setOf("INFLOW", "OUTFLOW")

    fun householdRows(rows: List<Transaction>, accounts: List<FinancialAccount>): List<Transaction> {
        val excluded = accounts.filter { it.valueTracked }.mapTo(hashSetOf()) { it.id }
        return rows.filterNot { it.accountId in excluded }
    }

    fun countedHoldings(holdings: List<AssetHolding>, accounts: List<FinancialAccount>): List<AssetHolding> {
        val covered = accounts.filter { it.valueTracked }.mapTo(hashSetOf()) { it.id }
        return holdings.filterNot { it.accountId in covered }
    }

    fun validAccount(account: FinancialAccount): Boolean =
        if (!account.valueTracked) true else account.type == "INVESTMENT" && account.balanceMinor >= 0L &&
            account.openingDepositsMinor >= 0L && account.openingWithdrawalsMinor >= 0L &&
            runCatching { LocalDate.parse(account.contributionsThrough) <= StatementDates.localDay(account.updatedAt) }.getOrDefault(false)

    data class Summary(val deposits: Long, val withdrawals: Long, val estimatedValue: Long, val reviewCount: Int) {
        val netContributions get() = deposits - withdrawals
        val gain get() = estimatedValue - netContributions
        val simpleReturn get() = if (netContributions > 0) gain.toDouble() / netContributions * 100 else null
    }

    /** Prior cash flows are represented by the user-confirmed baseline, inclusive of its date. */
    fun summarize(account: FinancialAccount, rows: List<Transaction>, today: LocalDate = LocalDate.now()): Summary {
        require(account.valueTracked && validAccount(account))
        val through = LocalDate.parse(account.contributionsThrough)
        val matching = rows.filter { it.accountId == account.id && it.currency.equals(account.currency, true) && isFunding(it) &&
            StatementDates.localDay(it.occurredAt) > through && StatementDates.localDay(it.occurredAt) <= today }
        val posted = matching.filter { it.status == "POSTED" }
        return Summary(account.openingDepositsMinor + posted.filter { it.direction == "INFLOW" }.sumOf { it.amountMinor },
            account.openingWithdrawalsMinor + posted.filter { it.direction == "OUTFLOW" }.sumOf { it.amountMinor },
            AccountLedger.balance(account, rows.filter { StatementDates.localDay(it.occurredAt) <= today }),
            matching.count { it.status != "POSTED" })
    }
}
