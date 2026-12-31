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

    @Test fun accountReconciliationPersistsSnapshotAndCheckAtomicallyWithoutLedgerEdits() = runBlocking {
        val repository=BudgetRepository(db)
        val now=System.currentTimeMillis()
        val row=Transaction(sourceAccount=account.name,accountId=account.id,merchant="Purchase",amountMinor=500,
            occurredAt=now-1000,capturedAt=now-1000,rawText="",status="POSTED",kind="PURCHASE",category="Other",
            externalFingerprint="reconcile-db-test")
        dao.insert(row)
        val originalRows=dao.allTransactions()
        val before=AccountLedger.balance(account,originalRows)
        val checkOnly=repository.reconcileAccount(account,before,90_000,false,now)
        assertEquals(account,dao.accountById(account.id))
        assertEquals(checkOnly.check,db.planning().allChecks().single())
        val applied=repository.reconcileAccount(account,before,90_000,true,now+1)
        assertEquals(applied.account,dao.accountById(account.id))
        assertEquals(0L,db.planning().allChecks().single().difference)
        assertEquals(originalRows,dao.allTransactions())
        assertTrue(runCatching{repository.reconcileAccount(account,before,80_000,true,now+2)}.isFailure)
        assertEquals(applied.account,dao.accountById(account.id))
        assertEquals(applied.check,db.planning().allChecks().single())
    }

    @Test fun aggregateInvestmentImportIsIdempotentAndCannotOverwriteTotalValue() = runBlocking {
        val ws=FinancialAccount("ws","Wealthsimple",type="INVESTMENT",balanceMinor=120_000,updatedAt=0,
            valueTracked=true,contributionsThrough="1969-01-01",openingDepositsMinor=0)
        dao.saveAccount(ws)
        val h=listOf("Date","Activity","Amount","Balance")
        val csv=CsvManager.CsvPreview(h,listOf(h,listOf("2020-01-11","Deposit","20.00","40.00"),
            listOf("2020-01-12","BUY","-5.00","35.00")))
        val m=CsvManager.ImportMapping(0,-1,amountColumn=2,balanceColumn=3,typeColumn=1)
        val result=CsvManager.importTransactions(db,csv,ws,m,StatementSnapshot(3500,1000))
        assertEquals(1,result.imported)
        assertEquals(1,result.ignoredInvestmentRows)
        assertFalse(result.snapshotUpdated)
        assertEquals(ws,dao.accountById(ws.id))
        assertEquals(1,CsvManager.importTransactions(db,csv,ws,m).duplicates)
        assertEquals(1,dao.allTransactions().size)
    }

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

    private suspend fun transferRows(): Pair<Transaction,Transaction> {
        dao.saveAccount(account.copy(id="b",name="Savings",type="SAVINGS",balanceMinor=50000,updatedAt=0,snapshotRecordedAt=2))
        val date = StatementDates.parse("27/12/2026","DD/MM/YYYY")!!
        val out = Transaction(sourceAccount=account.name,accountId=account.id,merchant="TRANSFER TO SAVINGS",amountMinor=5000,
            occurredAt=date,rawText="out",status="REVIEW",kind="TRANSFER",category="Transfers",externalFingerprint="test:from",direction="OUTFLOW")
        val into = out.copy(sourceAccount="Savings",accountId="b",merchant="TRANSFER FROM CHEQUING",rawText="in",externalFingerprint="test:to",direction="INFLOW")
        val a = requireNotNull(dao.ingest(out,out.externalFingerprint,"CSV",emptyList()).id)
        val b = requireNotNull(dao.ingest(into,into.externalFingerprint,"CSV",emptyList()).id)
        return requireNotNull(dao.transactionById(a)) to requireNotNull(dao.transactionById(b))
    }

    @Test fun dismissedAndUnlinkedPairStaysUnlinkedUntilRestored() = runBlocking {
        val (a,b) = transferRows()
        dao.dismissTransferPair(a.id,b.id)
        assertFalse(dao.linkTransferPair(a.id,b.id))
        assertEquals(0,ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao))
        val pair = TransferDismissal.of(a.id,b.id)
        dao.deleteTransferDismissal(pair.leftId,pair.rightId)
        assertTrue(dao.linkTransferPair(a.id,b.id))
        assertEquals(95000L,AccountLedger.balance(account,dao.allTransactions()))
        assertEquals(55000L,AccountLedger.balance(requireNotNull(dao.accountById("b")),dao.allTransactions()))
        assertEquals(1,ActivityEntries.group(dao.allTransactions(),dao.allTransactions()).size)
        dao.unlinkAndDismiss(a.id)
        assertEquals(0,ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao))
        assertNull(dao.transactionById(a.id)?.matchedTransactionId)
        assertNull(dao.transactionById(b.id)?.matchedTransactionId)
        dao.confirmNoLink(a.id,"TRANSFER")
        assertTrue(requireNotNull(dao.transactionById(a.id)).linkIgnored)
        assertEquals("POSTED",dao.transactionById(a.id)?.status)
        assertFalse(dao.linkTransferPair(a.id,b.id))
    }

    @Test fun reconciliationIsBoundToTheCurrentSnapshot() = runBlocking {
        val (a,b) = transferRows()
        val newer = requireNotNull(dao.accountById("b")).copy(updatedAt=b.occurredAt+1,snapshotRecordedAt=123)
        dao.saveAccount(newer)
        assertTrue(dao.linkTransferPair(a.id,b.id))
        assertEquals(50000L,AccountLedger.balance(newer,dao.allTransactions()))
        val group = requireNotNull(dao.transactionById(b.id)?.transferGroupId)
        dao.reconcileLinkedSide(b.id,group,123,"APPLY")
        assertEquals(55000L,AccountLedger.balance(newer,dao.allTransactions()))
        val after = newer.copy(balanceMinor=55000,snapshotRecordedAt=124)
        dao.saveAccount(after)
        assertEquals(55000L,AccountLedger.balance(after,dao.allTransactions()))
        assertTrue(runCatching { dao.reconcileLinkedSide(b.id,group,123,"APPLY") }.isFailure)
    }

    @Test fun existingSourceCanCreateMissingCounterpartButNotDuplicateAnExistingOne() = runBlocking {
        val (a,b) = transferRows()
        assertTrue(runCatching { dao.createMissingCounterpart(a.id,"b") }.isFailure)
        assertEquals(2,dao.allTransactions().size)
        dao.deleteTransaction(b.id)
        dao.createMissingCounterpart(a.id,"b")
        val rows = dao.allTransactions()
        assertEquals(2,rows.size)
        assertEquals(1,ActivityEntries.group(rows,rows).size)
        assertEquals(95000L,AccountLedger.balance(account,rows))
        assertEquals(55000L,AccountLedger.balance(requireNotNull(dao.accountById("b")),rows))
    }
    @Test fun planningRecordsPersistAndTransactionDetailsCascade() = runBlocking {
        CsvManager.importTransactions(db,preview(row),account,mapping)
        val tx=dao.allTransactions().single()
        val planning=db.planning()
        planning.saveMonthlyPlan(MonthlyPlan("2026-12",400000,700000,250000,"2026-12-31",true))
        planning.saveTransactionNote(TransactionNote(tx.id,"test","original note"))
        assertTrue(runCatching{dao.undoCsvBatch(dao.observeImportBatches().first().single().id)}.isFailure)
        dao.deleteTransaction(tx.id)
        assertTrue(planning.allNotes().isEmpty())
        assertEquals(400000L,planning.allPlans().single().householdLimit)
        val encoded=PlanningBackup.encode(planning)
        val restored=PlanningBackup.decode(encoded,4)
        PlanningBackup.validate(restored,emptyList())
        assertEquals(planning.allPlans(),restored.plans)
    }
    @Test fun coveredDeletionCorrectsSnapshotAtomicallyAndPreservesReceipt() = runBlocking {
        val saved=account.copy(updatedAt=1000,snapshotRecordedAt=9)
        dao.saveAccount(saved)
        val purchase=Transaction(sourceAccount=saved.name,accountId=saved.id,merchant="Test purchase",amountMinor=5000,
            occurredAt=500,rawText="test",status="POSTED",kind="PURCHASE",category="Other",externalFingerprint="delete-covered")
        val id=requireNotNull(dao.ingest(purchase,purchase.externalFingerprint,"CSV",emptyList()).id)
        val plan=TransactionDeletion.plan(listOf(id),dao.allTransactions(),dao.allAccounts(),true)
        assertEquals(105000L,plan.impacts.single().after)
        assertEquals(1,dao.deleteTransactions(listOf(id,id),true,false,plan))
        val corrected=requireNotNull(dao.accountById(saved.id))
        assertEquals(105000L,corrected.balanceMinor)
        assertEquals(saved.updatedAt,corrected.updatedAt)
        assertEquals(saved.snapshotRecordedAt,corrected.snapshotRecordedAt)
        assertTrue(dao.allTransactions().isEmpty())
        assertNull(dao.receipt(purchase.externalFingerprint)?.transactionId)
        assertNotNull(dao.receipt(purchase.externalFingerprint))
        assertEquals(0,dao.deleteTransactions(listOf(id)))
        assertEquals(corrected,dao.accountById(saved.id))
        assertEquals(ca.personalbudget.local.reconcile.IngestOutcome.REPLAY,dao.ingest(purchase,purchase.externalFingerprint,"CSV",emptyList()).outcome)
    }

    @Test fun staleDeletionPreviewCannotChangeAccountOrDeleteRecord() = runBlocking {
        val saved=account.copy(updatedAt=1000,snapshotRecordedAt=9)
        dao.saveAccount(saved)
        val purchase=Transaction(sourceAccount=saved.name,accountId=saved.id,merchant="Test",amountMinor=5000,
            occurredAt=500,rawText="test",status="POSTED",kind="PURCHASE",category="Other",externalFingerprint="stale-delete")
        val id=dao.insert(purchase)
        val plan=TransactionDeletion.plan(listOf(id),dao.allTransactions(),dao.allAccounts(),true)
        dao.saveAccount(saved.copy(balanceMinor=70000))
        assertTrue(runCatching{dao.deleteTransactions(listOf(id),true,false,plan)}.isFailure)
        assertEquals(70000L,dao.accountById(saved.id)!!.balanceMinor)
        assertNotNull(dao.transactionById(id))
        assertEquals(1,dao.deleteTransactions(listOf(id),false))
        assertEquals(70000L,dao.accountById(saved.id)!!.balanceMinor)
    }

    @Test fun deleteLinkedTransferReversesBothLegsIncludingCoveredCredit() = runBlocking {
        val (a,b)=transferRows()
        val newest=requireNotNull(dao.accountById("b")).copy(updatedAt=b.occurredAt+1,balanceMinor=55000,snapshotRecordedAt=123)
        dao.saveAccount(newest)
        assertTrue(dao.linkTransferPair(a.id,b.id))
        val plan=TransactionDeletion.plan(listOf(a.id),dao.allTransactions(),dao.allAccounts(),true,true)
        assertEquals(2,dao.deleteTransactions(listOf(a.id),true,true,plan))
        assertTrue(dao.allTransactions().isEmpty())
        assertEquals(100000L,AccountLedger.balance(requireNotNull(dao.accountById("a")),dao.allTransactions()))
        assertEquals(50000L,AccountLedger.balance(requireNotNull(dao.accountById("b")),dao.allTransactions()))
    }

    @Test fun groupLimitsAndCategoryOverridesPersistAndRestore() = runBlocking {
        dao.insertCategory(Category("Travel"))
        dao.updateCategoryGroup("Travel","LIFESTYLE")
        assertEquals("LIFESTYLE",dao.findCategory("Travel")!!.budgetGroup)
        dao.renameCategory("Travel","Trips")
        assertEquals("LIFESTYLE",dao.findCategory("Trips")!!.budgetGroup)
        val planning=db.planning()
        val limit=MonthlyGroupLimit("2026-12","FOOD","CARD",80000)
        planning.saveGroupLimit(limit)
        val encoded=PlanningBackup.encode(planning)
        val restored=PlanningBackup.decode(encoded,6)
        PlanningBackup.validate(restored,emptyList())
        assertEquals(listOf(limit),restored.groupLimits)
        planning.clearGroupLimits()
        PlanningBackup.replace(planning,restored)
        assertEquals(listOf(limit),planning.allGroupLimits())
        assertTrue(PlanningBackup.decode(encoded,5).groupLimits.isEmpty())
    }
    @Test fun manualEditUndoRestoresOriginalAndRefusesChangedRow() = runBlocking {
        CsvManager.importTransactions(db,preview(row),account,mapping)
        val tx=dao.allTransactions().single()
        dao.updateTransactionDetails(tx.id,"New name",tx.amountMinor,tx.kind,tx.status,tx.category,tx.direction,tx.occurredAt,tx.accountId,tx.sourceAccount)
        val edit=dao.manualEdits(tx.id).single()
        dao.undoManualEdit(edit.id)
        assertEquals(tx,dao.transactionById(tx.id))
        assertNotNull(dao.manualEdits(tx.id).single().undoneAt)
        assertTrue(runCatching{dao.undoManualEdit(edit.id)}.isFailure)
    }

    @Test fun notificationAliasPreventsReplayAfterMappingOrParserChangesAndDeletion() = runBlocking {
        val first=Transaction(sourceAccount="Unassigned",merchant="Unfamiliar alert",amountMinor=1234,
            occurredAt=1000,rawText="alert",status="REVIEW",kind="UNKNOWN",category="Other",externalFingerprint="initial-notification")
        val one=dao.ingestNotification(first,"old-key","stable-alert",emptyList(),null)
        val next=first.copy(sourceAccount=account.name,accountId=account.id,merchant="SAMPLE SHOP",direction="INFLOW")
        val replay=dao.ingestNotification(next,"changed-key","stable-alert",emptyList(),null)
        assertEquals(ca.personalbudget.local.reconcile.IngestOutcome.REPLAY,replay.outcome)
        assertEquals(one.id,replay.id)
        assertEquals(1,dao.allTransactions().size)
        dao.deleteTransaction(requireNotNull(one.id))
        val deletedReplay=dao.ingestNotification(next,"changed-again","stable-alert",emptyList(),null)
        assertEquals(ca.personalbudget.local.reconcile.IngestOutcome.REPLAY,deletedReplay.outcome)
        assertNull(deletedReplay.id)
        assertTrue(dao.allTransactions().isEmpty())
    }

    @Test fun advancedPlansPersistAndBackupRoundTrip() = runBlocking {
        val advanced=db.advanced()
        val income=IncomeSchedule("salary","Salary",240000,"2026-12-01","BIWEEKLY")
        advanced.saveIncomeScheduleChecked(income)
        advanced.savePayAllocationChecked(PayAllocation("alloc",income.id,"Savings",50000,"SAVINGS",null))
        assertTrue(runCatching{advanced.savePayAllocationChecked(PayAllocation("too-much",income.id,"Too much",300000,"SAVINGS",null))}.isFailure)
        advanced.saveMonthlyReserve(MonthlyReserve("reserve","2026-12","Tax",40000,20000,null))
        advanced.saveCaptureRule(CaptureRule("rule","ALL","MASKED_LAST4","1234",account.id,"","",""))
        advanced.recordCapture(CaptureAudit("audit","GMAIL",1000,1001,"IGNORED","No amount","",1))
        advanced.recordCapture(CaptureAudit("audit","GMAIL",1000,1002,"IGNORED","No amount","",1))
        assertEquals(2,advanced.captureById("audit")!!.attempts)
        val restored=AdvancedBackup.decode(AdvancedBackup.encode(advanced),7)
        AdvancedBackup.validate(restored)
        assertEquals(listOf(income),restored.incomeSchedule)
        AdvancedBackup.replace(advanced,restored)
        assertEquals(1,advanced.allPayAllocation().size)
        assertTrue(advanced.allCaptureAudit().isEmpty())
        assertEquals(AdvancedData(),AdvancedBackup.decode(null,6))
    }

    @Test fun assigningEmailCandidateChecksExistingLedgerAndExplicitKeepDistinctWorks() = runBlocking {
        val t=Transaction(sourceAccount=account.name,accountId=account.id,merchant="SAMPLE SHOP",amountMinor=1234,occurredAt=1000,
            rawText="bank",status="POSTED",kind="PURCHASE",category="Other",externalFingerprint="bank")
        dao.ingest(t,"bank","NOTIFICATION",emptyList())
        val email=t.copy(accountId=null,sourceAccount="Gmail",rawText="email",status="REVIEW",externalFingerprint="mail")
        val id=requireNotNull(dao.ingest(email,"mail","GMAIL",emptyList()).id)
        dao.updateTransactionDetails(id,t.merchant,t.amountMinor,t.kind,"POSTED",t.category,t.direction,t.occurredAt,account.id,account.name)
        assertEquals("DUPLICATE_REVIEW",dao.transactionById(id)!!.status)
        dao.keepDistinct(listOf(id))
        dao.updateTransactionDetails(id,t.merchant,t.amountMinor,t.kind,"POSTED",t.category,t.direction,t.occurredAt,account.id,account.name)
        assertEquals("POSTED",dao.transactionById(id)!!.status)
    }

    @Test fun walletAndBankReceiptsMergeInEitherOrderAndBalanceCountsOnce() = runBlocking {
        val bank=ca.personalbudget.local.capture.CaptureSources.TD_MYSPEND
        val wallet=ca.personalbudget.local.capture.CaptureSources.WALLET
        val tx=Transaction(sourceAccount=account.name,accountId=account.id,merchant="TIM HORTONS #0123",amountMinor=500,
            occurredAt=1798482000000L,rawText="bank",status="POSTED",kind="PURCHASE",category="Eating Out",externalFingerprint="bank")
        val w=tx.copy(accountId=null,sourceAccount="Unassigned",merchant="TimHortons",occurredAt=tx.occurredAt+10000,rawText="wallet",status="REVIEW")
        val first=dao.ingestNotification(w,"wallet-1","wallet-alert-1",emptyList(),null,wallet)
        val second=dao.ingestNotification(tx,"bank-1","bank-alert-1",emptyList(),null,bank)
        assertEquals(ca.personalbudget.local.reconcile.IngestOutcome.MATCHED,second.outcome)
        assertEquals(first.id,second.id)
        val posted=dao.allTransactions().single()
        assertEquals(account.id,posted.accountId)
        assertEquals("POSTED",posted.status)
        assertEquals(99500L,AccountLedger.balance(account,listOf(posted)))
        assertEquals(4,dao.receiptsFor(posted.id).size)
        val other=tx.copy(occurredAt=tx.occurredAt+86400000,amountMinor=600)
        val otherWallet=w.copy(occurredAt=other.occurredAt+1000,amountMinor=600)
        val b=dao.ingestNotification(other,"bank-2","bank-alert-2",emptyList(),null,bank)
        val matched=dao.ingestNotification(otherWallet,"wallet-2","wallet-alert-2",emptyList(),null,wallet)
        assertEquals(b.id,matched.id)
        assertEquals(2,dao.allTransactions().size)
        assertEquals(98900L,AccountLedger.balance(account,dao.allTransactions()))
        assertEquals(ca.personalbudget.local.reconcile.IngestOutcome.REPLAY,dao.ingestNotification(w,"wallet-1","wallet-alert-1",emptyList(),null,wallet).outcome)
        val later=tx.copy(merchant="SAMPLE MARKET",occurredAt=tx.occurredAt+3600000)
        val laterWallet=later.copy(occurredAt=later.occurredAt+2000)
        val bankLater=dao.ingestNotification(later,"bank-3","bank-alert-3",emptyList(),null,bank)
        // The bank may be in review due to the older same-amount purchase;
        // confirm its valid identity so the Wallet receipt can reconcile.
        if(bankLater.outcome==ca.personalbudget.local.reconcile.IngestOutcome.DUPLICATE_REVIEW){
            dao.keepDistinct(listOf(posted.id,requireNotNull(bankLater.id)))
            dao.updateTransactionDetails(requireNotNull(bankLater.id),later.merchant,later.amountMinor,later.kind,"POSTED",later.category,later.direction,later.occurredAt,account.id,account.name)
        }
        val walletLater=dao.ingestNotification(laterWallet,"wallet-3","wallet-alert-3",emptyList(),null,wallet)
        assertEquals(bankLater.id,walletLater.id)
        assertEquals(3,dao.allTransactions().size)
    }

    @Test fun distinctPairsPersistAcrossScansAndMergeKeepsDecision() = runBlocking {
        val t=Transaction(sourceAccount=account.name,accountId=account.id,merchant="SAMPLE STORE",amountMinor=500,
            occurredAt=1798482000000L,rawText="bank",status="POSTED",kind="PURCHASE",category="Other",externalFingerprint="one")
        val a=dao.insert(t)
        val b=dao.insert(t.copy(externalFingerprint="two",status="DUPLICATE_REVIEW"))
        dao.keepDistinct(listOf(a,b))
        assertEquals(setOf(DuplicateDismissal.of(a,b)),dao.allDuplicateDismissals().toSet())
        assertTrue(ca.personalbudget.local.reconcile.DuplicateDetector.findCandidates(dao.allTransactions(),dao.allDuplicateDismissals().toSet()).isEmpty())
        val c=dao.insert(t.copy(externalFingerprint="third",status="REVIEW"))
        dao.mergeDuplicateRecords(a,"merged",listOf(c))
        assertEquals(setOf(DuplicateDismissal.of(a,b)),dao.allDuplicateDismissals().toSet())
        assertTrue(runCatching{dao.mergeDuplicateRecords(a,"wrong",listOf(b))}.isFailure)
        dao.deleteTransaction(b)
        assertTrue(dao.allDuplicateDismissals().isEmpty())
    }

    @Test fun oldBankWalletPairsRepairOnlyIfUniqueAndNotDismissed() = runBlocking {
        val bank=ca.personalbudget.local.capture.CaptureSources.TD_MYSPEND
        val wallet=ca.personalbudget.local.capture.CaptureSources.WALLET
        val t=Transaction(sourceAccount=account.name,accountId=account.id,merchant="SAMPLE STORE",amountMinor=500,
            occurredAt=1798482000000L,rawText="bank",status="DUPLICATE_REVIEW",kind="PURCHASE",category="Other",externalFingerprint="bank")
        val b=dao.insert(t);val w=dao.insert(t.copy(externalFingerprint="wallet",rawText="wallet",status="POSTED",occurredAt=t.occurredAt+1000))
        dao.addReceipt(ImportReceipt("bank",ca.personalbudget.local.reconcile.NotificationDuplicates.channel(bank),b))
        dao.addReceipt(ImportReceipt("wallet",ca.personalbudget.local.reconcile.NotificationDuplicates.channel(wallet),w))
        assertEquals(1,dao.reconcileWalletDuplicates())
        assertEquals(w,dao.allTransactions().single().id)
        assertEquals(2,dao.receiptsFor(w).size)
        assertEquals(0,dao.reconcileWalletDuplicates())
    }
    @Test fun importedDuplicateIsReversibleAndReplayReturnsToOriginal() = runBlocking {
        val t=Transaction(sourceAccount=account.name,accountId=account.id,merchant="SAMPLE MARKET",amountMinor=500,
            occurredAt=1798482000000L,rawText="original CSV",status="POSTED",kind="PURCHASE",category="Groceries",externalFingerprint="csv")
        val first=dao.ingest(t,"csv","CSV",emptyList())
        val copy=t.copy(rawText="original email",externalFingerprint="mail")
        val second=dao.ingest(copy,"email","GMAIL",emptyList())
        assertEquals(first.id,second.id)
        assertEquals(ca.personalbudget.local.reconcile.IngestOutcome.MATCHED,second.outcome)
        val merge=dao.allDuplicateMerges().single()
        assertTrue(merge.automatic)
        assertEquals(copy.rawText,merge.original().rawText)
        assertEquals(listOf("email"),merge.receiptKeys())
        assertEquals(99500L,AccountLedger.balance(account,dao.allTransactions()))
        val restored=dao.separateDuplicateMerge(merge.id)
        assertEquals("original email",dao.transactionById(restored)!!.rawText)
        assertEquals(99000L,AccountLedger.balance(account,dao.allTransactions()))
        assertEquals(restored,dao.receipt("email")!!.transactionId)
        assertEquals(first.id,dao.receipt("csv")!!.transactionId)
        assertTrue(dao.isDuplicateDismissed(minOf(first.id!!,restored),maxOf(first.id!!,restored)))
        assertEquals(0,dao.reconcileAutomaticDuplicates())
        assertEquals(restored,dao.ingest(copy,"email","GMAIL",emptyList()).id)
        assertTrue(dao.allDuplicateMerges().isEmpty())
        assertEquals(2,dao.allTransactions().size)
    }

    @Test fun walletFirstPromotionArchivesOriginalAndRestoresBothReceiptKeys() = runBlocking {
        val bank=ca.personalbudget.local.capture.CaptureSources.TD_MYSPEND
        val wallet=ca.personalbudget.local.capture.CaptureSources.WALLET
        val original=Transaction(sourceAccount="Unassigned",accountId=null,merchant="SAMPLE MARKET",amountMinor=500,
            occurredAt=1798482000000L,rawText="wallet receipt",status="REVIEW",kind="PURCHASE",category="Other",externalFingerprint="wallet")
        val a=dao.ingestNotification(original,"wallet","wallet-alert",emptyList(),null,wallet)
        val bankRow=original.copy(sourceAccount=account.name,accountId=account.id,rawText="bank receipt",status="POSTED",externalFingerprint="bank")
        val b=dao.ingestNotification(bankRow,"bank","bank-alert",emptyList(),null,bank)
        assertEquals(a.id,b.id)
        val merge=dao.allDuplicateMerges().single()
        assertEquals(original.rawText,merge.original().rawText)
        assertEquals(setOf("wallet","wallet-alert"),merge.receiptKeys().toSet())
        // A replay may contain a new representation of the same alert.
        assertEquals(a.id,dao.ingestNotification(original,"wallet-updated","wallet-alert",emptyList(),null,wallet).id)
        assertTrue("wallet-updated" in dao.duplicateMerge(merge.id)!!.receiptKeys())
        val restored=dao.separateDuplicateMerge(merge.id)
        assertEquals(restored,dao.receipt("wallet-updated")!!.transactionId)
        assertNull(dao.transactionById(restored)!!.accountId)
        assertEquals("REVIEW",dao.transactionById(restored)!!.status)
        assertEquals(account.id,dao.transactionById(a.id!!)!!.accountId)
        assertEquals(restored,dao.ingestNotification(original,"wallet","wallet-alert",emptyList(),null,wallet).id)
        assertEquals(a.id,dao.ingestNotification(bankRow,"bank","bank-alert",emptyList(),null,bank).id)
        assertEquals(0,dao.reconcileAutomaticDuplicates())
    }

    @Test fun manualSelectionTeachesFutureImportsAndUndoDisablesLearning() = runBlocking {
        val base=Transaction(sourceAccount=account.name,accountId=account.id,merchant="ODD STATEMENT DESCRIPTOR",amountMinor=500,
            occurredAt=1798482000000L,rawText="csv",status="POSTED",kind="PURCHASE",category="Other",externalFingerprint="teach-csv")
        val alias=base.copy(merchant="FAMILIAR SHOP DISPLAY",rawText="email",externalFingerprint="teach-email")
        val a=dao.insert(base);val b=dao.insert(alias)
        dao.addReceipt(ImportReceipt("teach-csv","CSV",a));dao.addReceipt(ImportReceipt("teach-email","GMAIL",b))
        assertEquals(0,dao.reconcileAutomaticDuplicates())
        dao.manuallyMergeDuplicate(dao.transactionById(a)!!,dao.transactionById(b)!!,true)
        assertEquals(1,dao.allTransactions().size)
        assertEquals(1,dao.learnedDuplicateRules().size)
        assertEquals(1,dao.allDuplicateMerges().size)
        val later=base.copy(amountMinor=1234,occurredAt=base.occurredAt+14L*86400000L,externalFingerprint="later-csv")
        val laterCopy=alias.copy(amountMinor=1234,occurredAt=later.occurredAt,externalFingerprint="later-email")
        val bank=dao.ingest(later,"later-csv","CSV",emptyList())
        val email=dao.ingest(laterCopy,"later-email","GMAIL",emptyList())
        assertEquals(bank.id,email.id)
        val learned=dao.allDuplicateMerges().single{it.automatic}
        assertNotNull(learned.learnedRule())
        val restored=dao.separateDuplicateMerge(learned.id)
        assertTrue(dao.learnedDuplicateRules().isEmpty())
        assertEquals(restored,dao.ingest(laterCopy,"later-email","GMAIL",emptyList()).id)
        assertEquals(0,dao.reconcileAutomaticDuplicates())
        assertTrue(dao.isDuplicateDismissed(minOf(bank.id!!,restored),maxOf(bank.id!!,restored)))
        assertEquals(3,dao.allTransactions().size)
        assertEquals(0,dao.reconcileAutomaticDuplicates())
        assertTrue(dao.learnedDuplicateRules().isEmpty())
    }

    @Test fun manualSelectionCanMergeMissedDateButCannotCombineAccountLedgers() = runBlocking {
        val t=Transaction(sourceAccount=account.name,accountId=account.id,merchant="ORIGINAL",amountMinor=500,
            occurredAt=1798482000000L,rawText="first",status="POSTED",kind="PURCHASE",category="Other",externalFingerprint="original")
        val a=dao.insert(t);val b=dao.insert(t.copy(merchant="DIFFERENT NAME",occurredAt=t.occurredAt+30L*86400000L,externalFingerprint="second"))
        dao.addReceipt(ImportReceipt("original","CSV",a));dao.addReceipt(ImportReceipt("second","GMAIL",b))
        dao.manuallyMergeDuplicate(dao.transactionById(a)!!,dao.transactionById(b)!!,true)
        assertEquals(1,dao.allTransactions().size)
        assertTrue(dao.learnedDuplicateRules().isEmpty())
        val other=account.copy(id="other",name="Other account")
        dao.saveAccount(other)
        val c=dao.insert(t.copy(accountId=other.id,sourceAccount=other.name,externalFingerprint="third"))
        assertTrue(runCatching{dao.manuallyMergeDuplicate(dao.transactionById(a)!!,dao.transactionById(c)!!,true)}.isFailure)
        assertEquals(2,dao.allTransactions().size)
    }

}
