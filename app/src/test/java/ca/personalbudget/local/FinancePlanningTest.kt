package ca.personalbudget.local

import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.TransactionMatcher
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class FinancePlanningTest {
    private fun tx(id:Long=1, amount:Long=25000, account:String="card", kind:String="PURCHASE",currency:String="CAD",direction:String="OUTFLOW") =
        Transaction(id=id, sourceAccount=account,accountId=account, merchant="Costco", amountMinor=amount,
            currency=currency,occurredAt=StatementDates.parse("2026-12-10","YYYY-MM-DD")!!,rawText="",status="POSTED",
            kind=kind,category="Other",externalFingerprint="test:$id",direction=direction)
    @Test fun splitsPreserveLedgerAndConvertedCents() {
        val row=tx(amount=101,currency="USD")
        val splits=listOf(TransactionSplit("1",row.id,"Groceries",51,"USD","PURCHASE"),TransactionSplit("2",row.id,"Fuel",50,"USD","PURCHASE"))
        assertTrue(FinancePlanning.validSplits(row,splits))
        val summary=BudgetAnalytics.summarize(listOf(row),1.35,null,splits)
        assertEquals(136L,summary.expenses)
        assertEquals(summary.expenses,summary.categories.values.sum())
        val changed=row.copy(amountMinor=102)
        assertFalse(FinancePlanning.validSplits(changed,splits))
        assertEquals(mapOf("Other" to 138L),BudgetAnalytics.summarize(listOf(changed),1.35,null,splits).categories)
        assertFalse(FinancePlanning.validSplits(row.copy(status="REVIEW"),splits))
        val refund=row.copy(kind="REFUND",direction="INFLOW")
        val refunds=splits.map{it.copy(kind="REFUND")}
        assertEquals(-136L,BudgetAnalytics.summarize(listOf(refund),1.35,null,refunds).categories.values.sum())
    }
    @Test fun cardBudgetExcludesChequingAndTransfers() {
        val accounts=listOf(FinancialAccount("card","Visa",type="CREDIT_CARD",balanceMinor=0),FinancialAccount("cash","Chequing",type="CHEQUING",balanceMinor=0))
        val rows=listOf(tx(),tx(id=2,account="cash"),tx(id=3,kind="CARD_PAYMENT",direction="INFLOW"))
        assertEquals(50000L,BudgetAnalytics.summarize(rows,null,null).expenses)
        assertEquals(25000L,BudgetAnalytics.summarize(FinancePlanning.cardRows(rows,accounts),null,null).expenses)
    }
    @Test fun recurrenceClampsButKeepsOriginalAnchor() {
        val bill=PlannedBill("a","Bill","Bill",3000,"CAD","2027-01-31","MONTHLY",null)
        assertEquals(listOf("2027-01-31","2027-02-28","2027-03-31"),FinancePlanning.dueDates(bill,LocalDate.parse("2027-03-31"),LocalDate.parse("2027-01-01")).map{it.toString()})
        assertEquals(LocalDate.parse("2027-02-28"),FinancePlanning.nextUnpaid(bill.copy(lastPaidDue="2027-01-31"),LocalDate.parse("2027-02-10")))
        val biweekly=bill.copy(firstDue="2027-01-01",cadence="BIWEEKLY")
        assertEquals(listOf("2027-01-01","2027-01-15","2027-01-29"),FinancePlanning.dueDates(biweekly,LocalDate.parse("2027-01-31"),LocalDate.parse("2027-01-01")).map{it.toString()})
    }
    @Test fun foreignTransferRequiresExplicitMatchingAndPreservesNativeAmounts() {
        val a=tx(kind="TRANSFER",amount=13500,account="cad")
        val b=tx(id=2,kind="TRANSFER",amount=10000,account="usd",currency="USD",direction="INFLOW")
        assertFalse(TransactionMatcher.canLink(a,b))
        assertTrue(TransactionMatcher.canLinkForeign(a,b))
        assertTrue(TransactionMatcher.suggestions(listOf(a,b)).isEmpty())
        val legs=listOf(a.copy(transferGroupId="fx",matchedTransactionId=2),b.copy(transferGroupId="fx",matchedTransactionId=1))
        assertEquals(1,ActivityEntries.group(legs,legs).size)
        assertEquals(0L,BudgetAnalytics.summarize(legs,1.35,null).expenses)
        assertEquals(0L,BudgetAnalytics.summarize(legs,1.35,null).income)
    }
    @Test fun refundsRequireSameAccountCurrencyAndDirection() {
        val purchase=tx()
        val refund=tx(id=2,kind="REFUND",amount=1000,direction="INFLOW")
        assertTrue(FinancePlanning.refundEligible(refund,purchase))
        assertFalse(FinancePlanning.refundEligible(refund.copy(accountId="different"),purchase))
        assertFalse(FinancePlanning.refundEligible(refund.copy(amountMinor=26000),purchase))
        assertFalse(FinancePlanning.refundEligible(refund.copy(direction="OUTFLOW"),purchase))
    }
    @Test fun plainLanguageSearchUsesExplicitFilters() {
        val q=FinanceSearch.interpret("Show me Costco over 100 last month",LocalDate.parse("2026-12-28"))
        assertEquals("Costco",q.merchant)
        assertEquals("100.01",q.minimum)
        assertEquals("2026-11-01",q.from);assertEquals("2026-11-30",q.to)
        assertEquals(1234L,HoldingPrices.total("1.2345","10.00"))
        assertNull(HoldingPrices.total("-1","10"))
    }
}
