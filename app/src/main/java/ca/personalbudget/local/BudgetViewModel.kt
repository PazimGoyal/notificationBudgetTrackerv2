package ca.personalbudget.local

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.TransactionMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BudgetData(
    val transactions: List<Transaction> = emptyList(),
    val categories: List<Category> = emptyList(),
    val accounts: List<FinancialAccount> = emptyList(),
    val holdings: List<AssetHolding> = emptyList(),
    val importBatches: List<ImportBatch> = emptyList(),
    val transferDismissals: List<TransferDismissal> = emptyList(),
    val planning: PlanningData = PlanningData(),
    val advanced: AdvancedData = AdvancedData(),
    val duplicateDismissals:List<DuplicateDismissal> = emptyList(),
    val notificationChannels:Map<Long,List<String>> = emptyMap(),
    val duplicateMerges:List<DuplicateMerge> = emptyList()
)

/** Owns the database and long-running operations independently of the activity lifecycle. */
class BudgetRepository(private val database: BudgetDatabase) {
    val dao = database.transactions()
    val planningDao = database.planning()
    val advancedDao = database.advanced()
    private val planning = combine(planningDao.observePlans(), planningDao.observeLimits(), planningDao.observeBills(), planningDao.observeGoals(), planningDao.observeWorth()) { plans, limits, bills, goals, worth ->
        PlanningData(plans, limits, bills, goals, worth)
    }.combine(combine(planningDao.observeChecks(), planningDao.observeSplits(), planningDao.observeNotes(), planningDao.observeRefunds()) { checks,splits,notes,refunds ->
        PlanningData(checks=checks,splits=splits,notes=notes,refunds=refunds)
    }) { a,b -> a.copy(checks=b.checks,splits=b.splits,notes=b.notes,refunds=b.refunds) }
        .combine(combine(planningDao.observeEvents(),planningDao.observeMaturities(),planningDao.observeSearches()) { events,maturities,searches -> PlanningData(events=events,maturities=maturities,searches=searches) }) { a,b -> a.copy(events=b.events,maturities=b.maturities,searches=b.searches) }
        .combine(planningDao.observeGroupLimits()) { p, limits -> p.copy(groupLimits=limits) }
        .combine(planningDao.observeGroupDefinitions()){p,defs->p.copy(groupDefinitions=defs)}
    private val advanced = combine(advancedDao.observeCaptureRule(),advancedDao.observeIncomeSchedule(),advancedDao.observePayAllocation(),advancedDao.observeMonthlyReserve()) { rules,income,pay,reserves ->
        AdvancedData(captureRule=rules,incomeSchedule=income,payAllocation=pay,monthlyReserve=reserves)
    }.combine(combine(advancedDao.observeMortgageConfig(),advancedDao.observeRegisteredPlan(),advancedDao.observePerformanceBaseline(),advancedDao.observeAllocationTarget(),advancedDao.observeWealthScenario()) { mortgage,registered,baseline,allocation,scenario ->
        AdvancedData(mortgageConfig=mortgage,registeredPlan=registered,performanceBaseline=baseline,allocationTarget=allocation,wealthScenario=scenario)
    }){a,b->a.copy(mortgageConfig=b.mortgageConfig,registeredPlan=b.registeredPlan,performanceBaseline=b.performanceBaseline,allocationTarget=b.allocationTarget,wealthScenario=b.wealthScenario)}
    val data = combine(dao.observeAll(), dao.observeCategories(), dao.observeAccounts(),
        dao.observeHoldings(), dao.observeImportBatches()) { rows, categories, accounts, holdings, batches ->
        BudgetData(rows, categories, accounts, holdings, batches)
    }.combine(dao.observeTransferDismissals()) { current, dismissals -> current.copy(transferDismissals = dismissals) }.combine(planning) { current, extra -> current.copy(planning=extra) }.combine(advanced){current,extra->current.copy(advanced=extra)}
        .combine(dao.observeDuplicateDismissals()){current,pairs->current.copy(duplicateDismissals=pairs)}
        .combine(dao.observeNotificationReceipts()){current,receipts->current.copy(notificationChannels=receipts.filter{it.transactionId!=null}.groupBy{it.transactionId!!}.mapValues{(_,v)->v.map{it.channel}.distinct()})}

        .combine(dao.observeDuplicateMerges()){current,merges->current.copy(duplicateMerges=merges)}

    suspend fun maintain(legacyDecisions:List<List<Long>> = emptyList()) = database.withTransaction {
        dao.importLegacyDuplicateDecisions(legacyDecisions)
        dao.recoverNotificationSources(advancedDao.allCaptureAudit())
        dao.seedCategories()
        dao.cleanExistingMerchants()
        dao.reconcileExistingExact()
        dao.reconcileAutomaticDuplicates()
        dao.validateExistingTransferGroups()
        TransactionMatcher.linkUnambiguous(dao)
    }

    suspend fun importCsv(preview: CsvManager.CsvPreview, account: FinancialAccount?,
                          mapping: CsvManager.ImportMapping, snapshot: StatementSnapshot?, approvedSkippedRows: Set<Int>) =
        CsvManager.importTransactions(database, preview, account, mapping, snapshot, approvedSkippedRows)

    /** Read and write the snapshot and check in one database transaction. */
    suspend fun reconcileAccount(expected: FinancialAccount, expectedBalance: Long, actual: Long,
                                 updateBalance: Boolean, checkedAt: Long = System.currentTimeMillis()): AccountReconciliation.Plan =
        database.withTransaction {
            val current = requireNotNull(dao.accountById(expected.id)) { "Account no longer exists." }
            val rows = dao.transactionsForAccount(expected.id)
            require(current == expected && AccountLedger.balance(current, rows) == expectedBalance) {
                "The account balance changed while you were reviewing it. Check the updated total and try again."
            }
            val plan = AccountReconciliation.plan(current, rows, actual, checkedAt, updateBalance)
            if (updateBalance) {
                require(dao.updateReconciledSnapshot(current.id, plan.account.balanceMinor,
                    plan.account.updatedAt, plan.account.snapshotRecordedAt, current.snapshotRecordedAt) == 1) {
                    "Could not update the account snapshot."
                }
            }
            planningDao.saveAccountCheck(plan.check)
            plan
        }

    suspend fun undoImport(id: Long) = dao.undoCsvBatch(id)
}

class BudgetViewModel(application: Application) : AndroidViewModel(application) {
    private val database = BudgetDatabase.get(application)
    private val repository = BudgetRepository(database)
    val planningDao = repository.planningDao
    val advancedDao = repository.advancedDao
    fun savePlanning(block: suspend () -> Unit) = runOperation("Could not save", { database.withTransaction { block() }; null })

    fun saveSplits(tx: Transaction, parts: List<TransactionSplit>) = savePlanning {
        val latest = requireNotNull(dao.transactionById(tx.id)) { "Transaction was removed." }
        require(latest.amountMinor == tx.amountMinor && latest.kind == tx.kind && latest.currency == tx.currency && latest.status == tx.status) { "Transaction changed. Reopen to edit." }
        require(parts.isEmpty() || FinancePlanning.validSplits(latest,parts)) { "Split totals must exactly equal the posted transaction." }
        require(parts.all { dao.findCategory(it.category) != null }) { "Choose existing categories." }
        planningDao.clearTransactionSplits(tx.id); planningDao.restoreSplits(parts)
    }
    fun saveRefund(refundId: Long, purchaseId: Long?) = savePlanning {
        if (purchaseId == null) planningDao.deleteRefundLink(refundId) else {
            val refund = requireNotNull(dao.transactionById(refundId)); val purchase = requireNotNull(dao.transactionById(purchaseId))
            require(FinancePlanning.refundEligible(refund,purchase)) { "Refund and purchase must be posted entries in the same account and currency." }
            val alreadyRefunded = planningDao.allRefunds().filter { it.purchaseId == purchaseId && it.refundId != refundId }
                .mapNotNull { dao.transactionById(it.refundId) }.filter { FinancePlanning.refundEligible(it,purchase) }.sumOf { it.amountMinor }
            require(alreadyRefunded <= purchase.amountMinor - refund.amountMinor) { "Linked refunds exceed the purchase amount." }
            planningDao.saveRefundLink(RefundLink(refundId,purchaseId))
        }
    }
    suspend fun reconcileAccount(account: FinancialAccount, expectedBalance: Long, actual: Long, updateBalance: Boolean) =
        repository.reconcileAccount(account, expectedBalance, actual, updateBalance)

    val dao = repository.dao
    val data = repository.data.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BudgetData())
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    init {
        runOperation("Database maintenance failed") {
            val duplicatePrefs=application.getSharedPreferences("duplicate_review",android.content.Context.MODE_PRIVATE)
            val legacy=duplicatePrefs.getStringSet("distinct_groups",emptySet()).orEmpty().map{key->key.split("-").mapNotNull{it.toLongOrNull()}}
            repository.maintain(legacy)
            duplicatePrefs.edit().remove("distinct_groups").apply()
            val prefs=application.getSharedPreferences("wealth_settings",android.content.Context.MODE_PRIVATE)
            if(prefs.getBoolean("automatic_recovery",false)) BackupStore.automaticRecovery(application,dao)
            null
        }
    }

    fun clearMessage() { _message.value = null }

    fun importCsv(preview: CsvManager.CsvPreview, account: FinancialAccount?,
                  mapping: CsvManager.ImportMapping, snapshot: StatementSnapshot?, approvedSkippedRows: Set<Int>) {
        runOperation("CSV import failed") {
            val result = repository.importCsv(preview, account, mapping, snapshot, approvedSkippedRows)
            "CSV import complete\n\n" + result.summary() +
                "\n\nNew unlinked rows are in Review. Recent imports are available in Settings → Import history." +
                if (result.skipped > 0) "\n\nSkipped rows were not saved. Correct those rows in the original file and import again; the account balance snapshot was left unchanged." else ""
        }
    }

    fun separateDuplicate(id:String) = runOperation("Could not separate transaction"){
        dao.separateDuplicateMerge(id)
        "Transaction separated. The original source was restored and this pair will not be merged again."
    }

    fun undoImport(id: Long) {
        runOperation("Import could not be undone") {
            val removed = repository.undoImport(id)
            "Import undone. Removed $removed untouched new record(s). Existing matched records were preserved."
        }
    }

    private fun runOperation(errorTitle: String, block: suspend () -> String?) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                block()?.let { _message.value = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _message.value = "$errorTitle: ${error.message ?: "Unknown error"}"
            } finally {
                _busy.value = false
            }
        }
    }
}
