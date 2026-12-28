package ca.personalbudget.local.data

import java.time.LocalDate
import java.time.YearMonth

data class MonthlySummary(val income: Long, val expenses: Long, val unconverted: Int, val categories: Map<String,Long>) {
    val savings: Long get() = income - expenses
}
data class RecurringMerchant(val merchant: String, val count: Int, val months: Int, val averageMinor: Long, val currency: String)

object BudgetAnalytics {
    fun summarize(rows: List<Transaction>, usd: Double?, inr: Double?, splits: List<TransactionSplit> = emptyList(), accounts: List<FinancialAccount> = emptyList()): MonthlySummary {
        var income = 0L; var expenses = 0L; var excluded = 0
        val categories = mutableMapOf<String,Long>()
        val byTransaction = splits.groupBy { it.transactionId }
        InvestmentTracking.householdRows(rows, accounts).filter { it.status == "POSTED" && it.kind in setOf("INCOME","PURCHASE","FEE","REFUND") }.forEach { tx ->
            val value = Money.cad(tx.amountMinor,tx.currency,usd,inr)
            if (value == null) excluded++
            else if (tx.kind == "INCOME") income += value
            else {
                val spend = if (tx.kind == "REFUND") -value else value
                expenses += spend
                val parts = byTransaction[tx.id].orEmpty()
                if (FinancePlanning.validSplits(tx,parts)) {
                    // Allocate converted cents cumulatively, preserving the exact ledger total.
                    var native = 0L; var previous = 0L
                    parts.forEach { part ->
                        native += part.amount
                        val cumulative = if (native == tx.amountMinor) value else Money.cad(native,tx.currency,usd,inr) ?: 0L
                        val amount = (cumulative - previous) * if (tx.kind == "REFUND") -1 else 1
                        categories[part.category] = (categories[part.category] ?: 0L) + amount
                        previous = cumulative
                    }
                } else categories[tx.category] = (categories[tx.category] ?: 0L) + spend
            }
        }
        return MonthlySummary(income,expenses,excluded,categories)
    }

    /** A simple pace estimate, not a promise or live market information. */
    fun spendingProjection(expenses: Long, day: LocalDate): Long = java.math.BigDecimal.valueOf(expenses)
        .multiply(java.math.BigDecimal.valueOf(day.lengthOfMonth().toLong())).divide(
            java.math.BigDecimal.valueOf(day.dayOfMonth.toLong()),0,java.math.RoundingMode.HALF_EVEN).longValueExact()

    fun recurring(rows: List<Transaction>): List<RecurringMerchant> =
        rows.filter { it.status == "POSTED" && it.kind in setOf("PURCHASE","FEE") }
            .groupBy { CategoryEngine.normalize(it.merchant) to it.currency }.values.mapNotNull { group ->
                val months = group.map { YearMonth.from(StatementDates.localDay(it.occurredAt)) }.distinct().size
                if (months < 2 || group.size < 2) null else RecurringMerchant(group.first().merchant,group.size,months,
                    group.sumOf { it.amountMinor } / group.size,group.first().currency)
            }.sortedByDescending { it.months }
}
