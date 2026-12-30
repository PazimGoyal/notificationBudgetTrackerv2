package ca.personalbudget.local.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

@Entity(tableName = "monthly_plans")
data class MonthlyPlan(@PrimaryKey val month: String, val householdLimit: Long, val incomeTarget: Long,
                       val cardLimit: Long, val nextPayday: String, val rollover: Boolean)

@Entity(tableName = "monthly_category_limits", primaryKeys = ["month", "category"])
data class MonthlyCategoryLimit(val month: String, val category: String, val amount: Long, val fixed: Boolean = false)

@Entity(tableName = "planned_bills")
data class PlannedBill(@PrimaryKey val id: String, val name: String, val merchant: String,
                       val amount: Long, val currency: String, val firstDue: String,
                       val cadence: String, val accountId: String?, val lastPaidDue: String = "")

@Entity(tableName = "savings_goals")
data class SavingsGoal(@PrimaryKey val id: String, val name: String, val target: Long,
                       val targetDay: String, val saved: Long, val accountId: String?)

@Entity(tableName = "worth_snapshots")
data class WorthSnapshot(@PrimaryKey val day: String, val assets: Long, val liabilities: Long,
                         val investments: Long) { val netWorth get() = assets - liabilities }

@Entity(tableName = "account_checks")
data class AccountCheck(@PrimaryKey val accountId: String, val checkedAt: Long, val bankBalance: Long,
                        val appBalance: Long, val currency: String) { val difference get() = bankBalance - appBalance }

@Entity(tableName = "transaction_splits",
    foreignKeys = [ForeignKey(entity = Transaction::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["transactionId"])])
data class TransactionSplit(@PrimaryKey val id: String, val transactionId: Long,
                            val category: String, val amount: Long, val currency: String, val kind: String)

@Entity(tableName = "transaction_notes",
    foreignKeys = [ForeignKey(entity = Transaction::class, parentColumns = ["id"], childColumns = ["transactionId"], onDelete = ForeignKey.CASCADE)])
data class TransactionNote(@PrimaryKey val transactionId: Long, val tags: String, val note: String, val receiptUri: String = "", val receiptName: String = "")

@Entity(tableName = "refund_links",
    foreignKeys = [
        ForeignKey(entity = Transaction::class, parentColumns = ["id"], childColumns = ["refundId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Transaction::class, parentColumns = ["id"], childColumns = ["purchaseId"], onDelete = ForeignKey.CASCADE)
    ], indices = [Index(value = ["purchaseId"])])
data class RefundLink(@PrimaryKey val refundId: Long, val purchaseId: Long)

@Entity(tableName = "investment_events")
data class InvestmentEvent(@PrimaryKey val id: String, val holdingId: String, val name: String, val day: String,
                           val kind: String, val currency: String, val amount: Long, val notes: String)

@Entity(tableName = "holding_maturities")
data class HoldingMaturity(@PrimaryKey val holdingId: String, val maturityDay: String)

@Entity(tableName = "saved_searches")
data class SavedSearch(@PrimaryKey val name: String, val query: String, val category: String, val kind: String,
                       val status: String, val account: String, val min: String, val max: String,
                       val fromDay: String, val toDay: String, val order: String)

@Entity(tableName="manual_edit_history",foreignKeys=[ForeignKey(entity=Transaction::class,parentColumns=["id"],childColumns=["transactionId"],onDelete=ForeignKey.CASCADE)],indices=[Index(value=["transactionId"])])
data class ManualEdit(@PrimaryKey val id:String,val transactionId:Long,val changedAt:Long,
                      val oldMerchant:String,val oldCategory:String,val oldAmount:Long,val oldCurrency:String,
                      val oldKind:String,val oldStatus:String,val oldDirection:String,val oldDate:Long,
                      val oldAccountId:String?,val oldSource:String,val oldConfirmed:Boolean,
                      val afterSignature:String,val undoneAt:Long?)

data class PlanningData(
    val plans: List<MonthlyPlan> = emptyList(), val limits: List<MonthlyCategoryLimit> = emptyList(),
    val bills: List<PlannedBill> = emptyList(), val goals: List<SavingsGoal> = emptyList(),
    val worth: List<WorthSnapshot> = emptyList(), val checks: List<AccountCheck> = emptyList(),
    val splits: List<TransactionSplit> = emptyList(), val notes: List<TransactionNote> = emptyList(),
    val refunds: List<RefundLink> = emptyList(), val events: List<InvestmentEvent> = emptyList(),
    val maturities: List<HoldingMaturity> = emptyList(), val searches: List<SavedSearch> = emptyList(),
    val groupLimits: List<MonthlyGroupLimit> = emptyList(),
    val groupDefinitions:List<BudgetGroupDefinition> = emptyList()
)

object FinancePlanning {
    fun validSplits(tx: Transaction, parts: List<TransactionSplit>): Boolean =
        parts.isNotEmpty() && tx.status == "POSTED" && tx.kind in setOf("PURCHASE","FEE","REFUND") &&
            tx.transferGroupId == null &&
            parts.all { it.transactionId == tx.id && it.amount > 0 && it.currency == tx.currency && it.kind == tx.kind && it.category.isNotBlank() } &&
            runCatching { parts.fold(0L) { total, p -> Math.addExact(total,p.amount) } == tx.amountMinor }.getOrDefault(false)

    /** Monthly schedules always use the original day (Jan 31 -> Feb 28 -> Mar 31). */
    fun dueDates(bill: PlannedBill, through: LocalDate, from: LocalDate): List<LocalDate> {
        val anchor = LocalDate.parse(bill.firstDue)
        if (through < anchor || through < from) return emptyList()
        val months = when (bill.cadence) { "MONTHLY" -> 1L; "QUARTERLY" -> 3L; "ANNUAL" -> 12L; else -> 0L }
        val days = when (bill.cadence) { "WEEKLY" -> 7L; "BIWEEKLY" -> 14L; else -> 0L }
        if (days == 0L && months == 0L) return listOf(anchor).filter { it >= from && it <= through }
        val offset = if (months > 0) (ChronoUnit.MONTHS.between(YearMonth.from(anchor),YearMonth.from(from)) / months)
            else ChronoUnit.DAYS.between(anchor,from) / days
        var n = (offset - 1).coerceAtLeast(0)
        val dates = mutableListOf<LocalDate>()
        while (dates.size < 1000) {
            val date = if (months > 0) anchor.plusMonths(n * months) else anchor.plusDays(n * days)
            if (date > through) break
            if (date >= from) dates.add(date)
            n++
        }
        return dates
    }
    fun nextUnpaid(bill: PlannedBill, today: LocalDate): LocalDate? {
        val paid = bill.lastPaidDue.takeIf { it.isNotBlank() }?.let(LocalDate::parse)
        val first = LocalDate.parse(bill.firstDue)
        val from = if (paid != null) paid.plusDays(1) else first
        return dueDates(bill,today.plusYears(2),from).firstOrNull()
    }
    fun cardRows(rows: List<Transaction>, accounts: List<FinancialAccount>): List<Transaction> {
        val ids = accounts.filter { it.type == "CREDIT_CARD" }.map { it.id }.toSet()
        return rows.filter { it.accountId in ids }
    }
    fun goalSaved(goal: SavingsGoal, accounts: List<FinancialAccount>, balances: Map<String,Long>, usd: Double?, inr: Double?): Long? =
        if (goal.accountId == null) goal.saved else accounts.firstOrNull { it.id == goal.accountId && !it.isLiability }
            ?.let { Money.cad(balances[it.id] ?: it.balanceMinor,it.currency,usd,inr) }
    fun refundEligible(refund: Transaction, purchase: Transaction): Boolean =
        refund.id != purchase.id && refund.status == "POSTED" && purchase.status == "POSTED" &&
            refund.kind == "REFUND" && purchase.kind in setOf("PURCHASE","FEE") &&
            refund.direction == "INFLOW" && purchase.direction == "OUTFLOW" &&
            refund.currency == purchase.currency && refund.accountId != null && refund.accountId == purchase.accountId &&
            refund.occurredAt >= purchase.occurredAt && refund.amountMinor in 1..purchase.amountMinor

    fun spendingAnomalies(rows: List<Transaction>): List<Transaction> =
        rows.filter { it.status == "POSTED" && it.kind in setOf("PURCHASE","FEE") }.groupBy { CategoryEngine.normalize(it.merchant) to it.currency }
            .values.flatMap { group ->
                val ordered = group.sortedBy { it.occurredAt }
                ordered.mapIndexedNotNull { i, tx ->
                    val history = ordered.take(i).filter { it.occurredAt < tx.occurredAt }.map { it.amountMinor }.sorted()
                    if (history.size < 3) null else {
                        val median = history[history.size / 2]
                        tx.takeIf { median > 0 && it.amountMinor.toDouble() >= median.toDouble() * 1.5 && it.amountMinor - median >= 1000 }
                    }
                }
            }.sortedByDescending { it.occurredAt }
}

@Dao
interface PlanningDao {
    @Query("SELECT * FROM budget_group_definitions ORDER BY label COLLATE NOCASE") fun observeGroupDefinitions():Flow<List<BudgetGroupDefinition>>
    @Query("SELECT * FROM budget_group_definitions ORDER BY label COLLATE NOCASE") suspend fun allGroupDefinitions():List<BudgetGroupDefinition>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveGroupDefinition(row:BudgetGroupDefinition)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreGroupDefinitions(rows:List<BudgetGroupDefinition>)
    @Query("DELETE FROM budget_group_definitions WHERE id=:id") suspend fun deleteGroupDefinition(id:String)
    @Query("DELETE FROM budget_group_definitions") suspend fun clearGroupDefinitions()

    @Query("SELECT * FROM monthly_group_limits ORDER BY month, groupId, scope") fun observeGroupLimits(): Flow<List<MonthlyGroupLimit>>
    @Query("SELECT * FROM monthly_group_limits ORDER BY month, groupId, scope") suspend fun allGroupLimits(): List<MonthlyGroupLimit>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveGroupLimit(row: MonthlyGroupLimit)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreGroupLimits(rows: List<MonthlyGroupLimit>)
    @Query("DELETE FROM monthly_group_limits") suspend fun clearGroupLimits()
    @Query("DELETE FROM monthly_group_limits WHERE month=:month AND groupId=:groupId AND scope=:scope")
    suspend fun deleteGroupLimit(month: String, groupId: String, scope: String)
    @Query("SELECT * FROM monthly_plans ORDER BY month") fun observePlans(): Flow<List<MonthlyPlan>>
    @Query("SELECT * FROM monthly_plans ORDER BY month") suspend fun allPlans(): List<MonthlyPlan>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveMonthlyPlan(row: MonthlyPlan)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restorePlans(rows: List<MonthlyPlan>)
    @Query("DELETE FROM monthly_plans") suspend fun clearPlans()
    @Query("DELETE FROM monthly_plans WHERE month=:id") suspend fun deleteMonthlyPlan(id: String)
    @Query("SELECT * FROM monthly_category_limits ORDER BY month, category") fun observeLimits(): Flow<List<MonthlyCategoryLimit>>
    @Query("SELECT * FROM monthly_category_limits ORDER BY month, category") suspend fun allLimits(): List<MonthlyCategoryLimit>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveMonthlyCategoryLimit(row: MonthlyCategoryLimit)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreLimits(rows: List<MonthlyCategoryLimit>)
    @Query("DELETE FROM monthly_category_limits") suspend fun clearLimits()
    @Query("SELECT * FROM planned_bills ORDER BY firstDue, name") fun observeBills(): Flow<List<PlannedBill>>
    @Query("SELECT * FROM planned_bills ORDER BY firstDue, name") suspend fun allBills(): List<PlannedBill>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun savePlannedBill(row: PlannedBill)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreBills(rows: List<PlannedBill>)
    @Query("DELETE FROM planned_bills") suspend fun clearBills()
    @Query("DELETE FROM planned_bills WHERE id=:id") suspend fun deletePlannedBill(id: String)
    @Query("SELECT * FROM savings_goals ORDER BY targetDay, name") fun observeGoals(): Flow<List<SavingsGoal>>
    @Query("SELECT * FROM savings_goals ORDER BY targetDay, name") suspend fun allGoals(): List<SavingsGoal>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveSavingsGoal(row: SavingsGoal)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreGoals(rows: List<SavingsGoal>)
    @Query("DELETE FROM savings_goals") suspend fun clearGoals()
    @Query("DELETE FROM savings_goals WHERE id=:id") suspend fun deleteSavingsGoal(id: String)
    @Query("SELECT * FROM worth_snapshots ORDER BY day") fun observeWorth(): Flow<List<WorthSnapshot>>
    @Query("SELECT * FROM worth_snapshots ORDER BY day") suspend fun allWorth(): List<WorthSnapshot>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveWorthSnapshot(row: WorthSnapshot)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreWorth(rows: List<WorthSnapshot>)
    @Query("DELETE FROM worth_snapshots") suspend fun clearWorth()
    @Query("DELETE FROM worth_snapshots WHERE day=:id") suspend fun deleteWorthSnapshot(id: String)
    @Query("SELECT * FROM account_checks ORDER BY checkedAt DESC") fun observeChecks(): Flow<List<AccountCheck>>
    @Query("SELECT * FROM account_checks ORDER BY checkedAt DESC") suspend fun allChecks(): List<AccountCheck>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveAccountCheck(row: AccountCheck)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreChecks(rows: List<AccountCheck>)
    @Query("DELETE FROM account_checks") suspend fun clearChecks()
    @Query("DELETE FROM account_checks WHERE accountId=:id") suspend fun deleteAccountCheck(id: String)
    @Query("SELECT * FROM transaction_splits ORDER BY transactionId, id") fun observeSplits(): Flow<List<TransactionSplit>>
    @Query("SELECT * FROM transaction_splits ORDER BY transactionId, id") suspend fun allSplits(): List<TransactionSplit>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveTransactionSplit(row: TransactionSplit)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreSplits(rows: List<TransactionSplit>)
    @Query("DELETE FROM transaction_splits") suspend fun clearSplits()
    @Query("SELECT * FROM transaction_notes ORDER BY transactionId") fun observeNotes(): Flow<List<TransactionNote>>
    @Query("SELECT * FROM transaction_notes ORDER BY transactionId") suspend fun allNotes(): List<TransactionNote>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveTransactionNote(row: TransactionNote)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreNotes(rows: List<TransactionNote>)
    @Query("DELETE FROM transaction_notes") suspend fun clearNotes()
    @Query("DELETE FROM transaction_notes WHERE transactionId=:id") suspend fun deleteTransactionNote(id: Long)
    @Query("SELECT * FROM refund_links ORDER BY refundId") fun observeRefunds(): Flow<List<RefundLink>>
    @Query("SELECT * FROM refund_links ORDER BY refundId") suspend fun allRefunds(): List<RefundLink>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveRefundLink(row: RefundLink)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreRefunds(rows: List<RefundLink>)
    @Query("DELETE FROM refund_links") suspend fun clearRefunds()
    @Query("DELETE FROM refund_links WHERE refundId=:id") suspend fun deleteRefundLink(id: Long)
    @Query("SELECT * FROM investment_events ORDER BY day DESC") fun observeEvents(): Flow<List<InvestmentEvent>>
    @Query("SELECT * FROM investment_events ORDER BY day DESC") suspend fun allEvents(): List<InvestmentEvent>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveInvestmentEvent(row: InvestmentEvent)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreEvents(rows: List<InvestmentEvent>)
    @Query("DELETE FROM investment_events") suspend fun clearEvents()
    @Query("DELETE FROM investment_events WHERE id=:id") suspend fun deleteInvestmentEvent(id: String)
    @Query("SELECT * FROM holding_maturities ORDER BY maturityDay") fun observeMaturities(): Flow<List<HoldingMaturity>>
    @Query("SELECT * FROM holding_maturities ORDER BY maturityDay") suspend fun allMaturities(): List<HoldingMaturity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveHoldingMaturity(row: HoldingMaturity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreMaturities(rows: List<HoldingMaturity>)
    @Query("DELETE FROM holding_maturities") suspend fun clearMaturities()
    @Query("DELETE FROM holding_maturities WHERE holdingId=:id") suspend fun deleteHoldingMaturity(id: String)
    @Query("SELECT * FROM saved_searches ORDER BY name COLLATE NOCASE") fun observeSearches(): Flow<List<SavedSearch>>
    @Query("SELECT * FROM saved_searches ORDER BY name COLLATE NOCASE") suspend fun allSearches(): List<SavedSearch>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveSavedSearch(row: SavedSearch)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreSearches(rows: List<SavedSearch>)
    @Query("DELETE FROM saved_searches") suspend fun clearSearches()
    @Query("DELETE FROM saved_searches WHERE name=:id") suspend fun deleteSavedSearch(id: String)
    @Query("DELETE FROM transaction_splits WHERE transactionId=:id") suspend fun clearTransactionSplits(id: Long)
    @Query("DELETE FROM monthly_category_limits WHERE month=:month AND category=:category") suspend fun deleteLimit(month: String, category: String)
}
