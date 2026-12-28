package ca.personalbudget.local

import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class InvestmentTrackingTest {
    private fun date(text: String) = StatementDates.parse(text, "YYYY-MM-DD")!!
    private val account = FinancialAccount("ws","Wealthsimple TFSA",type="INVESTMENT",balanceMinor=110_000,
        updatedAt=StatementDates.endOfDay(date("2020-01-10")),valueTracked=true,contributionsThrough="2019-12-31",
        openingDepositsMinor=100_000,openingWithdrawalsMinor=10_000,snapshotRecordedAt=0)
    private fun tx(kind:String,direction:String,amount:Long,day:String,status:String="POSTED",accountId:String="ws") =
        Transaction(sourceAccount=accountId,accountId=accountId,merchant=kind,amountMinor=amount,
            occurredAt=date(day),rawText=kind,status=status,kind=kind,category="Other",
            externalFingerprint="test",direction=direction)

    @Test fun fundingOnlyAndBaseline() {
        val rows=listOf(
            tx("TRANSFER","INFLOW",50_000,"2019-12-31"),
            tx("TRANSFER","INFLOW",5_000,"2020-01-05"),
            tx("TRANSFER","INFLOW",20_000,"2020-01-11"),
            tx("TRANSFER","OUTFLOW",4_000,"2020-01-12"),
            tx("TRANSFER","OUTFLOW",1_000,"2020-01-13","REVIEW"),
            tx("TRANSFER","INFLOW",999,"2020-01-13","DUPLICATE_REVIEW"),
            tx("PURCHASE","OUTFLOW",25_000,"2020-01-12"),
            tx("INCOME","INFLOW",10_000,"2020-01-12"),
            tx("FEE","OUTFLOW",100,"2020-01-12"))
        val summary=InvestmentTracking.summarize(account,rows,LocalDate.parse("2020-01-15"))
        assertEquals(125_000L,summary.deposits)
        assertEquals(14_000L,summary.withdrawals)
        assertEquals(111_000L,summary.netContributions)
        assertEquals(126_000L,summary.estimatedValue)
        assertEquals(15_000L,summary.gain)
        assertEquals(2,summary.reviewCount)
        val household=BudgetAnalytics.summarize(rows,null,null,accounts=listOf(account))
        assertEquals(0L,household.income)
        assertEquals(0L,household.expenses)
        assertEquals(126_000L,AccountLedger.balance(account,rows))
    }

    @Test fun transferMovesValueWithoutChangingNetWorth() {
        val bank=FinancialAccount("bank","Bank",type="CHEQUING",balanceMinor=50_000,updatedAt=date("2020-01-10"))
        val rows=listOf(tx("TRANSFER","INFLOW",30_000,"2020-01-11"),
            tx("TRANSFER","OUTFLOW",30_000,"2020-01-11",accountId="bank"))
        assertEquals(160_000L,AccountLedger.balance(account,rows)+AccountLedger.balance(bank,rows))
        val holding=AssetHolding("h","ws","ETF","ETF",costBasisMinor=100_000,currentValueMinor=110_000)
        assertTrue(InvestmentTracking.countedHoldings(listOf(holding),listOf(account)).isEmpty())
        assertEquals(listOf(holding),InvestmentTracking.countedHoldings(listOf(holding),listOf(account.copy(valueTracked=false))))
    }

    @Test fun csvFundingImportsWithoutAssumingSecuritiesTransfersAreCash() {
        val headers=listOf("Date","Activity","Amount","Balance")
        val rows=listOf(headers,listOf("2020-01-11","Deposit","200.00","250.00"),
            listOf("2020-01-12","BUY","-100.00","150.00"),listOf("2020-01-13","SELL","40.00","190.00"),
            listOf("2020-01-14","Withdrawal","40.00","150.00"),listOf("2020-01-15","DIV","1.00","151.00"),
            listOf("2020-01-16","Transfer In","200.00","351.00"))
        val validation=CsvManager.validate(CsvManager.CsvPreview(headers,rows),
            CsvManager.ImportMapping(0,-1,amountColumn=2,balanceColumn=3,typeColumn=1,dateFormat="YYYY-MM-DD"),account)
        assertEquals(2,validation.validRows.size)
        assertEquals(3,validation.ignoredRows.size)
        assertEquals(1,validation.invalidRows.size)
        assertEquals("INFLOW",validation.validRows[0].transaction!!.direction)
        assertEquals("OUTFLOW",validation.validRows[1].transaction!!.direction)
        assertTrue(validation.validRows.all { it.transaction!!.kind=="TRANSFER" && it.transaction.status=="REVIEW" })
    }

    @Test fun modeMustHaveAnExplicitBaselineAndValidSnapshot() {
        assertTrue(InvestmentTracking.validAccount(account))
        assertFalse(InvestmentTracking.validAccount(account.copy(contributionsThrough="")))
        assertFalse(InvestmentTracking.validAccount(account.copy(contributionsThrough="2020-02-01")))
        assertFalse(InvestmentTracking.validAccount(account.copy(type="CHEQUING")))
        assertFalse(InvestmentTracking.validAccount(account.copy(openingDepositsMinor=-1)))
    }
}
