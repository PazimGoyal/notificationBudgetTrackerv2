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
    val transferDismissals: List<TransferDismissal> = emptyList()
)

/** Owns the database and long-running operations independently of the activity lifecycle. */
class BudgetRepository(private val database: BudgetDatabase) {
    val dao = database.transactions()
    val data = combine(dao.observeAll(), dao.observeCategories(), dao.observeAccounts(),
        dao.observeHoldings(), dao.observeImportBatches()) { rows, categories, accounts, holdings, batches ->
        BudgetData(rows, categories, accounts, holdings, batches)
    }.combine(dao.observeTransferDismissals()) { current, dismissals -> current.copy(transferDismissals = dismissals) }

    suspend fun maintain() = database.withTransaction {
        dao.seedCategories()
        dao.cleanExistingMerchants()
        dao.reconcileExistingExact()
        dao.validateExistingTransferGroups()
        TransactionMatcher.linkUnambiguous(dao)
    }

    suspend fun importCsv(preview: CsvManager.CsvPreview, account: FinancialAccount?,
                          mapping: CsvManager.ImportMapping, snapshot: StatementSnapshot?, approvedSkippedRows: Set<Int>) =
        CsvManager.importTransactions(database, preview, account, mapping, snapshot, approvedSkippedRows)

    suspend fun undoImport(id: Long) = dao.undoCsvBatch(id)
}

class BudgetViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = BudgetRepository(BudgetDatabase.get(application))
    val dao = repository.dao
    val data = repository.data.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BudgetData())
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    init {
        runOperation("Database maintenance failed") { repository.maintain(); null }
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
