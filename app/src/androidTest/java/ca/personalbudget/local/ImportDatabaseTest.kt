package ca.personalbudget.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import ca.personalbudget.local.data.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportDatabaseTest {
    private lateinit var db: BudgetDatabase
    private val dao get() = db.transactions()
    private val account = FinancialAccount("a", "Chequing", type = "CHEQUING", balanceMinor = 100000,
        updatedAt = 0, snapshotRecordedAt = 0)
    private val headers = listOf("Date", "Merchant", "Amount")
    private val mapping = CsvManager.ImportMapping(0, 1, amountColumn = 2, dateFormat = "DD/MM/YYYY")
    private val row = listOf("27/12/2026", "TIM HORTONS", "5.00")
    private fun preview(vararg rows: List<String>) = CsvManager.CsvPreview(headers, listOf(headers) + rows.toList())

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), BudgetDatabase::class.java).build()
        runBlocking { dao.saveAccount(account) }
    }
    @After fun close() { db.close() }

    @Test fun malformedRowRollsBackWholeStatement() = runBlocking {
        val bad = row.toMutableList().apply { this[2] = "bad" }
        val result = runCatching { CsvManager.importTransactions(db, preview(row,bad), account, mapping, StatementSnapshot(999, 1)) }
        assertTrue(result.isFailure)
        assertTrue(dao.allTransactions().isEmpty())
        assertTrue(dao.allReceipts().isEmpty())
        assertTrue(dao.observeImportBatches().first().isEmpty())
        assertEquals(account, dao.accountById(account.id))
    }

    @Test fun repeatedConcurrentImportsStayIdempotentAndUndoIsReimportable() = runBlocking {
        val results = coroutineScope {
            List(2) { async { CsvManager.importTransactions(db, preview(row), account, mapping, StatementSnapshot(99000, 10)) } }.awaitAll()
        }
        assertEquals(1, results.sumOf { it.imported })
        assertEquals(1, results.sumOf { it.duplicates })
        assertEquals(1, dao.allTransactions().size)
        val batch = dao.observeImportBatches().first().single { it.added == 1 }
        assertEquals(1, dao.undoCsvBatch(batch.id))
        assertEquals(account, dao.accountById(account.id))
        assertTrue(dao.allTransactions().isEmpty())
        assertTrue(dao.allReceipts().isEmpty())
        assertEquals(1, CsvManager.importTransactions(db, preview(row), account, mapping).imported)
    }

    @Test fun undoCannotDeleteEditedOrPostedRecords() = runBlocking {
        CsvManager.importTransactions(db, preview(row), account, mapping)
        val batch = dao.observeImportBatches().first().single()
        val record = dao.allTransactions().single()
        dao.updateMerchant(record.id, "Corrected merchant")
        assertTrue(runCatching { dao.undoCsvBatch(batch.id) }.isFailure)
        assertEquals("Corrected merchant", dao.allTransactions().single().merchant)
        assertNull(dao.importBatch(batch.id)?.undoneAt)
    }

    @Test fun duplicateReceiptsAndTransferPairPersistAtomically() = runBlocking {
        val other = account.copy(id = "b", name = "Savings", type = "SAVINGS")
        dao.saveAccount(other)
        val transfer = listOf("27/12/2026", "TRANSFER TO SAVINGS", "25.00")
        CsvManager.importTransactions(db, preview(transfer), account, mapping)
        val incoming = transfer.toMutableList().apply { this[1] = "TRANSFER FROM CHEQUING"; this[2] = "-25.00" }
        val result = CsvManager.importTransactions(db, preview(incoming), other, mapping)
        assertEquals(1, result.linked)
        val rows = dao.allTransactions()
        assertEquals(rows[0].transferGroupId, rows[1].transferGroupId)
        assertNotNull(rows[0].transferGroupId)
        assertEquals(rows[1].id, rows[0].matchedTransactionId)
        assertEquals(0L, BudgetAnalytics.summarize(rows, null, null).expenses)
        assertEquals(0L, BudgetAnalytics.summarize(rows, null, null).income)
        assertTrue(runCatching { dao.undoCsvBatch(dao.observeImportBatches().first().first().id) }.isFailure)
    }

    @Test fun identicalRowsWithoutBankReferenceRequireDuplicateReview() = runBlocking {
        val result = CsvManager.importTransactions(db, preview(row, row), account, mapping)
        assertEquals(2, result.imported)
        assertEquals(1, result.duplicateReview)
        assertEquals(1, dao.allTransactions().count { it.status == "DUPLICATE_REVIEW" })
        assertEquals(2, CsvManager.importTransactions(db, preview(row, row), account, mapping).duplicates)
        assertEquals(2, dao.allTransactions().size)
    }

    @Test fun approvedPartialImportPreservesSnapshotAndCanReimportCorrectedFile() = runBlocking {
        val bad = listOf("28/12/2026", "SHOP", "bad")
        val result = CsvManager.importTransactions(db, preview(row,bad), account, mapping,
            StatementSnapshot(999, 10), approvedSkippedRows = setOf(3))
        assertEquals(1, result.imported)
        assertEquals(1, result.skipped)
        assertFalse(result.snapshotUpdated)
        assertEquals(account, dao.accountById(account.id))
        assertEquals(1, dao.allReceipts().size)
        assertEquals(1, dao.observeImportBatches().first().single().skipped)
        val corrected = bad.toMutableList().apply { this[2] = "4.50" }
        val retry = CsvManager.importTransactions(db, preview(row,corrected), account, mapping)
        assertEquals(1, retry.imported)
        assertEquals(1, retry.duplicates)
        assertEquals(2, dao.allTransactions().size)
    }

    @Test fun approvalMustMatchActualInvalidRows() = runBlocking {
        val bad = listOf("28/12/2026", "SHOP", "bad")
        val result = runCatching { CsvManager.importTransactions(db, preview(row,bad), account, mapping,
            approvedSkippedRows = setOf(2)) }
        assertTrue(result.isFailure)
        assertTrue(dao.allTransactions().isEmpty())
        assertTrue(dao.allReceipts().isEmpty())
    }
}
