package ca.personalbudget.local.data

import java.time.LocalDate

/** Read-only presentation models; every CAD value uses the same conversion rules as the ledger. */
object PortfolioPresentation {
    data class AccountValue(
        val account: FinancialAccount,
        val value: Long,
        val currency: String,
        val cad: Long?,
        val knownCad: Long,
        val partial: Boolean,
        val holdingCount: Int,
        val trend: List<Long>
    )

    data class Allocation(val label: String, val value: Long)
    data class Overview(val accounts: List<AccountValue>, val allocation: List<Allocation>, val assets: Long,
                        val liabilities: Long, val missingRates: Boolean, val showShares: Boolean)

    fun overview(accounts: List<FinancialAccount>, holdings: List<AssetHolding>, balances: Map<String, Long>,
                 transactions: List<Transaction>, usd: Double?, inr: Double?): Overview {
        val counted = InvestmentTracking.countedHoldings(holdings,accounts)
        val holdingsByAccount = counted.groupBy { it.accountId }
        val transactionsByAccount = transactions.groupBy { it.accountId }
        fun converted(value: Long, currency: String) = Money.cad(value,currency,usd,inr)
        val values = accounts.map { account ->
            val balance = balances[account.id] ?: account.balanceMinor
            val owned = holdingsByAccount[account.id].orEmpty()
            // Holdings are assets even if a malformed old backup assigned them to a liability.
            val components = listOf(balance to account.currency) + if (account.isLiability) emptyList()
                else owned.map { it.currentValueMinor to it.currency }
            val cad = components.map { (amount,currency) -> converted(amount,currency) }
            val complete = cad.all { it != null }
            val sameCurrency = components.all { it.second.equals(account.currency,true) }
            val display = when {
                sameCurrency -> components.sumOf { it.first } to account.currency
                complete -> cad.filterNotNull().sum() to "CAD"
                else -> balance to account.currency
            }
            AccountValue(account,display.first,display.second,if(complete) cad.filterNotNull().sum() else null,
                cad.filterNotNull().sum(),!complete,owned.size,
                if(owned.isEmpty() && !account.valueTracked && account.type!="INVESTMENT")
                    ledgerTrend(account,transactionsByAccount[account.id].orEmpty()) else emptyList())
        }
        fun cashFor(vararg types: String) = accounts.filter { !it.isLiability && it.type in types }
            .sumOf { converted(balances[it.id] ?: it.balanceMinor,it.currency) ?: 0L }
        val savings = cashFor("SAVINGS")
        val everyday = cashFor("CHEQUING","CASH")
        val investments = cashFor("INVESTMENT") + counted.sumOf { converted(it.currentValueMinor,it.currency) ?: 0L }
        val other = accounts.filter { !it.isLiability && it.type !in setOf("SAVINGS","CHEQUING","CASH","INVESTMENT") }
            .sumOf { converted(balances[it.id] ?: it.balanceMinor,it.currency) ?: 0L }
        val liabilities = accounts.filter { it.isLiability }
            .sumOf { converted(balances[it.id] ?: it.balanceMinor,it.currency) ?: 0L }
        val assets = savings+everyday+investments+other
        val allocation = listOf(Allocation("Savings",savings),Allocation("Investments",investments),
            Allocation("Chequing & cash",everyday),Allocation("Other assets",other))
            .filter { it.value != 0L || it.label != "Other assets" }
        val missing = values.any { it.partial } || counted.any { converted(it.currentValueMinor,it.currency)==null }
        return Overview(values,allocation,assets,liabilities,missing,
            !missing && assets>0 && allocation.all { it.value>=0 } && values.filterNot { it.account.isLiability }.all { (it.cad?:0)>=0 })
    }

    /** Actual ledger changes after the saved balance, not synthetic historical market prices.
     * Reconciliation overrides covering earlier days modify the starting point. */
    fun ledgerTrend(account: FinancialAccount, rows: List<Transaction>): List<Long> {
        val snapshotDay = StatementDates.localDay(account.updatedAt)
        val byDay = rows.filter { AccountLedger.effect(account,it)==BalanceEffect.APPLIED }
            .groupBy { maxOf(snapshotDay,StatementDates.localDay(it.occurredAt)) }.toSortedMap()
        var value=account.balanceMinor
        val result=mutableListOf(value)
        byDay.forEach { (_,entries) ->
            val movement=entries.sumOf { AccountLedger.signedMovement(account,it) }
            if(movement!=0L) { value+=movement; result.add(value) }
        }
        return if(result.size>1)result.takeLast(12) else emptyList()
    }
}

/** Net expenses reconcile to household totals; gross outflow is a separate view, not a budget total. */
object SpendingByAccount {
    data class Row(val account: FinancialAccount?, val expenses: Long, val outflow: Long,
                   val expenseRows: List<Transaction>, val outflowRows: List<Transaction>,
                   val expenseMissing: Int, val outflowMissing: Int) {
        val name get()=account?.name ?: "Unassigned / unknown"
    }

    fun summarize(rows: List<Transaction>, accounts: List<FinancialAccount>, usd: Double?, inr: Double?): List<Row> {
        val accountById=accounts.associateBy { it.id }
        val grouped=rows.groupBy { it.accountId?.takeIf { id -> accountById.containsKey(id) } }
        fun row(account: FinancialAccount?, entries: List<Transaction>): Row {
            val expenses=InvestmentTracking.householdRows(entries,accounts)
                .filter { it.status=="POSTED" && it.kind in setOf("PURCHASE","FEE","REFUND") }
            val out=entries.filter { it.status=="POSTED" && it.direction=="OUTFLOW" && it.kind!="HOLD" &&
                (account?.valueTracked!=true || InvestmentTracking.isFunding(it)) }
            val summary=BudgetAnalytics.summarize(expenses,usd,inr)
            val converted=out.map { Money.cad(it.amountMinor,it.currency,usd,inr) }
            return Row(account,summary.expenses,converted.filterNotNull().sum(),expenses,out,
                summary.unconverted,converted.count { it==null })
        }
        return accounts.map { row(it,grouped[it.id].orEmpty()) }
            .filter { !requireNotNull(it.account).archived || it.expenseRows.isNotEmpty() || it.outflowRows.isNotEmpty() } +
            listOf(row(null,grouped[null].orEmpty())).filter { it.expenseRows.isNotEmpty() || it.outflowRows.isNotEmpty() }
    }
}
