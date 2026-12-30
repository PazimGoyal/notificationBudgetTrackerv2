package ca.personalbudget.local

import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class StabilityTest {
    private fun date(value: String) = StatementDates.parse(value,"YYYY-MM-DD")!!
    private fun tx(id: Long = 1, account: String = "a", amount: Long = 250,
                   direction: String = "OUTFLOW", kind: String = "PURCHASE",
                   description: String = "TIM HORTONS", occurred: Long = date("2026-12-27"),
                   status: String = "POSTED", currency: String = "CAD") =
        Transaction(id=id, sourceAccount=account,accountId=account,merchant=description,amountMinor=amount,
            currency=currency,occurredAt=occurred,rawText=description,status=status,kind=kind,category="Other",
            externalFingerprint="test-" + id,direction=direction)

    @Test fun exactMinorUnits() {
        assertEquals(29L,Money.parse("0.29"))
        assertEquals(113L,Money.parse("1.13"))
        assertEquals(1999L,Money.parse("19.99"))
        assertEquals(-123456L,Money.parse("(1,234.56)"))
        assertNull(Money.parse("NaN"))
        assertNull(Money.parse("12.345"))
        assertEquals(135L,Money.cad(100,"USD",1.35))
        assertNull(Money.cad(100,"INR",1.35))
        assertEquals(2L,Money.cad(100,"INR",1.35,0.02))
    }

    @Test fun strictStatementDates() {
        assertEquals("DD/MM/YYYY",StatementDates.infer(listOf("04/08/2026","13/08/2026")))
        assertEquals("MM/DD/YYYY",StatementDates.infer(listOf("08/04/2026","08/13/2026")))
        assertNull(StatementDates.infer(listOf("13/08/2026","08/13/2026")))
        assertNull(StatementDates.infer(listOf("04/08/2026")))
        assertEquals(LocalDate.of(2026,8,4),StatementDates.localDay(StatementDates.parse("04/08/2026","DD/MM/YYYY")!!))
        assertEquals(LocalDate.of(2026,4,8),StatementDates.localDay(StatementDates.parse("04/08/2026","MM/DD/YYYY")!!))
        assertEquals(LocalDate.of(2026,8,13),StatementDates.localDay(StatementDates.parse("13-08-2026T12:30","DD/MM/YYYY")!!))
        assertNotNull(StatementDates.parse("08/08/2026","AUTO"))
        assertNull(StatementDates.parse("2026-02-30","AUTO"))
        assertNull(StatementDates.parse("20260832","AUTO"))
        assertNull(StatementDates.parse("2026-12-27 junk","AUTO"))
        assertNotNull(StatementDates.parse("2024-02-29","AUTO"))
        assertEquals(LocalDate.of(2026,12,13), StatementDates.localDay(StatementDates.parse("Dec 13, 2026","AUTO")!!))
        assertEquals(LocalDate.of(2026,12,13), StatementDates.localDay(StatementDates.parse("December 13 2026","AUTO")!!))
    }

    @Test fun duplicateIdentityDoesNotConfuseTransfersOrAccounts() {
        val a = tx(description="CIBC Costco World - TIM HORTONS")
        val b = tx(id=2,description="TIM HORTONS")
        assertTrue(ImportReconciler.strong(a,b))
        assertEquals(ImportReconciler.rowIdentity(a),ImportReconciler.rowIdentity(b))
        assertFalse(ImportReconciler.possible(a,b.copy(accountId="other",sourceAccount="other")))
        assertFalse(ImportReconciler.possible(a,b.copy(direction="INFLOW")))
        assertFalse(ImportReconciler.possible(a,b.copy(currency="USD")))
        assertEquals("TIM HORTONS",CategoryEngine.cleanMerchant(a.merchant))
        assertEquals("Fuel",CategoryEngine.categorize("COSTCO GAS"))
        assertNotEquals(ImportReconciler.hash(ImportReconciler.rowIdentity(a)+"|1"),
            ImportReconciler.hash(ImportReconciler.rowIdentity(b)+"|2"))
    }

    @Test fun transferConservesNetWorthAndRequiresOppositeSides() {
        val from = tx(kind="TRANSFER",amount=2500)
        val to = tx(id=2,account="b",kind="TRANSFER",amount=2500,direction="INFLOW")
        assertTrue(TransactionMatcher.canLink(from,to))
        assertFalse(TransactionMatcher.canLink(from,to.copy(direction="OUTFLOW")))
        assertFalse(TransactionMatcher.canLink(from,to.copy(status="DUPLICATE_REVIEW")))
        assertFalse(TransactionMatcher.canLink(from,to.copy(matchedTransactionId=3)))
        val a = FinancialAccount("a","A",type="CHEQUING",balanceMinor=10000,updatedAt=date("2026-12-26"))
        val b = FinancialAccount("b","B",type="SAVINGS",balanceMinor=5000,updatedAt=date("2026-12-26"))
        assertEquals(7500L,AccountLedger.balance(a,listOf(from,to)))
        assertEquals(7500L,AccountLedger.balance(b,listOf(from,to)))
        assertEquals(15000L,AccountLedger.balance(a,listOf(from,to))+AccountLedger.balance(b,listOf(from,to)))
        val card = b.copy(type="CREDIT_CARD")
        assertEquals(2500L,AccountLedger.balance(card,listOf(to)))
        assertEquals(10000L,AccountLedger.balance(a,listOf(from.copy(status="REVIEW"))))
        assertEquals(10000L,AccountLedger.balance(a.copy(updatedAt=date("2026-12-28")),listOf(from)))
    }
    @Test fun budgetIgnoresTransfersAndDuplicateReview() {
        val rows = listOf(tx(kind="INCOME",direction="INFLOW",amount=10000),
            tx(id=2,amount=2500),tx(id=3,kind="TRANSFER",amount=5000),
            tx(id=4,status="DUPLICATE_REVIEW",amount=2500),tx(id=5,currency="USD",amount=100),
            tx(id=6,currency="INR",amount=100))
        val result = BudgetAnalytics.summarize(rows,1.35,null)
        assertEquals(10000L,result.income)
        assertEquals(2635L,result.expenses)
        assertEquals(7365L,result.savings)
        assertEquals(1,result.unconverted)
    }

    @Test fun encryptedBackupsRejectWrongPassword() {
        val pass = "a long test password".toCharArray()
        val encrypted = BackupCrypto.encrypt("example financial data",pass)
        assertFalse(encrypted.contains("financial data"))
        assertEquals("example financial data",BackupCrypto.decrypt(encrypted,pass))
        assertTrue(runCatching { BackupCrypto.decrypt(encrypted,"wrong".toCharArray()) }.isFailure)
    }

    @Test fun importUndoProtectsConfirmedEditedOrCorroboratedRecords() {
        val row = tx(status = "REVIEW").copy(externalFingerprint = "csv:test")
        val item = ImportBatchItem(1, row.id, ImportAudit.transaction(row))
        val receipt = ImportReceipt(row.externalFingerprint, "CSV", row.id)
        assertTrue(ImportAudit.canUndo(row, item, listOf(receipt)))
        assertFalse(ImportAudit.canUndo(row.copy(status = "POSTED"), item, listOf(receipt)))
        assertFalse(ImportAudit.canUndo(row.copy(category = "Groceries"), item, listOf(receipt)))
        assertFalse(ImportAudit.canUndo(row.copy(transferGroupId = "pair"), item, listOf(receipt)))
        assertFalse(ImportAudit.canUndo(row, item, listOf(receipt, ImportReceipt("notification:1","NOTIFICATION",row.id))))
        assertFalse(ImportAudit.canUndo(row.copy(rawText = "updated"), item, listOf(receipt)))
        assertFalse(ImportAudit.canUndo(row, item, emptyList()))
    }

    @Test fun merchantSpecificityAndWordBoundaries() {
        assertEquals("Fuel", CategoryEngine.categorize("CIBC COSTCO WORLD - Costco Gasoline #123"))
        assertEquals("Eating Out", CategoryEngine.categorize("UBER EATS"))
        assertEquals("Eating Out", CategoryEngine.categorize("TACO BELL"))
        assertEquals("Health", CategoryEngine.categorize("SHOPPERS DRUG MART"))
        assertEquals("Entertainment", CategoryEngine.categorize("AMAZON PRIME VIDEO"))
        assertEquals("Other", CategoryEngine.categorize("BELLWOOD"))
        assertEquals("Custom", CategoryEngine.categorize("COSTCO GAS", listOf(MerchantRule("COSTCO GAS", "Custom"))))
    }

    @Test fun transferSuggestionsExcludeWrongCurrenciesAndDirections() {
        val a = tx(kind = "TRANSFER")
        val b = tx(id = 2, account = "b", kind = "TRANSFER", direction = "INFLOW")
        val c = b.copy(id = 3, currency = "USD")
        val d = b.copy(id = 4, direction = "OUTFLOW", accountId = "d", amountMinor = 999)
        assertEquals(listOf(a to b), TransactionMatcher.suggestions(listOf(a, b, c, d)))
    }

    @Test fun csvValidationReportsOriginalRowNumbersAndAllReasons() {
        val headers = listOf("Date", "Merchant", "Debit", "Credit", "Currency")
        val valid = listOf("2026-12-27", "Grocery", "22.50", "", "CAD")
        val invalid = listOf("2026-02-30", "", "broken", "", "USD")
        val doubleAmount = listOf("2026-12-26", "Shop", "1", "2", "CAD")
        val preview = CsvManager.CsvPreview(headers, listOf(headers, valid, emptyList(), invalid, doubleAmount))
        val account = FinancialAccount("a", "Chequing", type = "CHEQUING", balanceMinor = 0)
        val result = CsvManager.validate(preview, CsvManager.ImportMapping(0, 1, debitColumn = 2,
            creditColumn = 3, currencyColumn = 4, dateFormat = "AUTO"), account)
        assertEquals(listOf(2), result.validRows.map { it.number })
        assertEquals(setOf(4, 5), result.skippedNumbers)
        assertEquals(4, result.invalidRows.first().issues.size)
        assertTrue(result.invalidRows.first().issues.any { it.contains("Date") })
        assertTrue(result.invalidRows.first().issues.any { it.contains("Description") })
        assertTrue(result.invalidRows.first().issues.any { it.contains("Debit") })
        assertTrue(result.invalidRows.first().issues.any { it.contains("Currency") })
        assertTrue(result.invalidRows.last().issues.any { it.contains("Both debit and credit") })
    }

    @Test fun csvAmbiguousDatesNeverInventMonthDayOrder() {
        val headers = listOf("Date", "Merchant", "Amount")
        val rows = listOf(headers, listOf("04/08/2026", "Shop", "10"),
            listOf("2026-12-27", "Groceries", "25"), listOf("99/12/2026", "Bad date", "2"))
        val mapping = CsvManager.ImportMapping(0, 1, amountColumn = 2)
        val preview = CsvManager.CsvPreview(headers, rows)
        val auto = CsvManager.validate(preview, mapping, null)
        assertNull(auto.effectiveFormat)
        assertEquals(setOf(2,4), auto.skippedNumbers)
        assertEquals(listOf(3), auto.validRows.map { it.number })
        val chosen = CsvManager.validate(preview, mapping.copy(dateFormat = "DD/MM/YYYY"), null)
        assertEquals(setOf(4), chosen.skippedNumbers)
        assertEquals(LocalDate.of(2026,8,4), StatementDates.localDay(chosen.validRows.first().transaction!!.occurredAt))
    }

    @Test fun invalidDateDoesNotOverrideValidFormatEvidence() {
        assertEquals("DD/MM/YYYY", StatementDates.infer(listOf("13/08/2026", "08/99/2026")))
    }

    @Test fun linkedTransferAppearsOnceEvenWhenOnlyOneSideMatchesFilter() {
        val from = tx(kind="TRANSFER",amount=2500).copy(matchedTransactionId=2,transferGroupId="pair")
        val to = tx(id=2,account="b",kind="TRANSFER",amount=2500,direction="INFLOW").copy(matchedTransactionId=1,transferGroupId="pair")
        val other = tx(id=3)
        val all = listOf(to,other,from)
        val grouped = ActivityEntries.group(all, all)
        assertEquals(2,grouped.size)
        assertEquals(from,grouped.first().from)
        assertEquals(to,grouped.first().to)
        val filtered = ActivityEntries.group(listOf(from),all).single()
        assertEquals(to,filtered.counterpart)
        assertEquals(grouped.first().key,filtered.key)
        assertEquals(2,ActivityEntries.group(listOf(from,to.copy(matchedTransactionId=3)),listOf(from,to.copy(matchedTransactionId=3))).size)
    }

    @Test fun linkedReconciliationUpdatesBothAccountsWithoutDoubleCountingNewSnapshots() {
        val from = tx(kind="TRANSFER",amount=2500).copy(matchedTransactionId=2,transferGroupId="pair")
        val to = tx(id=2,account="b",kind="TRANSFER",amount=2500,direction="INFLOW").copy(matchedTransactionId=1,transferGroupId="pair")
        val a = FinancialAccount("a","A",type="CHEQUING",balanceMinor=10000,updatedAt=date("2026-12-26"),snapshotRecordedAt=10)
        val b = FinancialAccount("b","B",type="SAVINGS",balanceMinor=5000,updatedAt=date("2026-12-28"),snapshotRecordedAt=20)
        assertEquals(BalanceEffect.COVERED_BY_SNAPSHOT,AccountLedger.effect(b,to))
        val reconciled = to.copy(balanceTreatment="APPLY",balanceTreatmentSnapshotAt=20)
        val rows = listOf(from,reconciled)
        assertEquals(7500L,AccountLedger.balance(a,rows))
        assertEquals(7500L,AccountLedger.balance(b,rows))
        assertEquals(15000L,AccountLedger.balance(a,rows)+AccountLedger.balance(b,rows))
        val newer = b.copy(balanceMinor=7500,updatedAt=date("2026-12-29"),snapshotRecordedAt=30)
        assertEquals(7500L,AccountLedger.balance(newer,rows))
        assertEquals(2500L,AccountLedger.balance(b.copy(type="CREDIT_CARD",balanceMinor=5000),rows))
        assertEquals(0L,BudgetAnalytics.summarize(rows,null,null).income)
        assertEquals(0L,BudgetAnalytics.summarize(rows,null,null).expenses)
    }

    @Test fun ignoredTransactionsAndDismissedPairsCannotBeAutomaticallySuggested() {
        val a = tx(kind="TRANSFER")
        val b = tx(id=2,account="b",kind="TRANSFER",direction="INFLOW")
        assertEquals(1,TransactionMatcher.suggestions(listOf(a,b)).size)
        assertTrue(TransactionMatcher.suggestions(listOf(a,b),setOf(TransferDismissal.of(2,1))).isEmpty())
        assertTrue(TransactionMatcher.suggestions(listOf(a.copy(linkIgnored=true),b)).isEmpty())
        assertFalse(TransactionMatcher.canLink(a,b.copy(linkIgnored=true)))
    }
}
