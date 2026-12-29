package ca.personalbudget.local

import ca.personalbudget.local.capture.*
import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class AdvancedPlanningTest {
    private val today=LocalDate.parse("2026-12-15")
    private val month=YearMonth.from(today)
    private fun day(s:String)=StatementDates.parse(s,"YYYY-MM-DD")!!
    private fun account(id:String="a",type:String="CHEQUING",currency:String="CAD")=FinancialAccount(id,id,type=type,currency=currency,balanceMinor=100000,updatedAt=day("2026-12-01"))
    private fun tx(id:Long=1,merchant:String="SHOP",amount:Long=1234,date:String="2026-12-10",status:String="POSTED",accountId:String="a",kind:String="PURCHASE",direction:String="OUTFLOW")=
        Transaction(id=id,accountId=accountId,sourceAccount=accountId,merchant=merchant,amountMinor=amount,occurredAt=day(date),rawText="",status=status,kind=kind,category="Other",externalFingerprint="key$id",direction=direction)
    private fun rule(id:String,account:String,pattern:String)=CaptureRule(id,CaptureSources.SCOTIA,"MASKED_LAST4",pattern,account,"","","")
    @Test fun masksRouteOnlyAccountContextAndConflictsRemainUnassigned(){
        val row=NotificationRow("Interac e-Transfer",100000,"TRANSFER")
        val a=account("a");val b=account("b")
        val one=rule("1","a","0883")
        assertTrue(CaptureRouting.maskedMatch("sent using account *****07*0883 at 12:55 pm", "0883"))
        assertTrue(CaptureRouting.maskedMatch("Visa card ending in 0883", "0883"))
        assertFalse(CaptureRouting.maskedMatch("Reference 0883 at 12:55 pm","0883"))
        assertEquals(a,CaptureRouting.decide(CaptureSources.SCOTIA,"sent using account *****07*0883",row,listOf(a,b),listOf(one),b).account)
        val conflict=CaptureRouting.decide(CaptureSources.SCOTIA,"account *****07*0883",row,listOf(a,b),listOf(one,rule("2","b","0883")),b)
        assertTrue(conflict.conflict);assertNull(conflict.account)
        assertNull(CaptureRouting.decide(CaptureSources.SCOTIA,"account *****07*0883",row.copy(currency="USD"),listOf(a,b),listOf(one),b).account)
    }
    @Test fun statementUsesOneToOneMatchesAndFlagsMissingAndAppOnly(){
        val a=account()
        fun check(no:Int,row:Transaction)=CsvManager.RowCheck(no,emptyList(),emptyList(),row,null,null)
        val strong=tx(1);val missing=tx(2,"NEW",4567)
        val out=tx(3,"EXTRA",9999,date="2026-12-10")
        val audit=StatementReconciliation.compare(a,listOf(check(2,strong.copy(id=0)),check(3,missing.copy(id=0))),listOf(strong,out))
        assertEquals(1,audit.matched.size);assertEquals(1,audit.missing.size);assertEquals(listOf(out),audit.appOnly)
        val repeated=StatementReconciliation.compare(a,listOf(check(2,strong.copy(id=0)),check(3,strong.copy(id=0))),listOf(strong))
        assertEquals(0,repeated.matched.size);assertEquals(2,repeated.ambiguous.size)
        assertNull(StatementReconciliation.balanceAt(a,listOf(strong),day("2026-11-30")))
    }
    @Test fun forecastAvoidsDoubleSubtractingPayAllocationsAndAlreadyConfirmedBills(){
        val salary=IncomeSchedule("s","Salary",200000,"2026-12-01","BIWEEKLY")
        val pay=PayAllocation("p","s","Savings",50000,"SAVINGS",null)
        val funded=MonthlyReserve("r","2026-12","Property tax",60000,20000,null)
        val bill=PlannedBill("b","Internet","Internet",6000,"CAD","2026-12-20","MONTHLY",null)
        val paid=bill.copy(id="paid",firstDue="2026-12-02",lastPaidDue="2026-12-02",amount=5000)
        val actual=MonthlySummary(400000,100000,0,emptyMap())
        val plan=MonthlyPlan("2026-12",450000,600000,250000,"",false)
        val result=AdvancedPlanning.forecast(month,today,actual,plan,listOf(bill,paid),listOf(salary),listOf(pay),listOf(funded),null,null)
        assertEquals(200000L,result.futureIncome);assertEquals(600000L,result.incomePlanned)
        assertEquals(6000L,result.billsRemaining);assertEquals(60000L,result.reserve)
        assertEquals(344000L,result.safeToSpend) // household spending cap constrains the income forecast
        assertEquals(90000L,result.zeroBasedRemainder)
        assertEquals(2,result.cashEvents.size)
    }
    @Test fun unknownFxAndMissingTargetDoNotGiveFalseSpendableIncome(){
        val bill=PlannedBill("b","US bill","",1000,"USD","2026-12-20","ONCE",null)
        val actual=MonthlySummary(100000,20000,0,emptyMap())
        val plan=MonthlyPlan("2026-12",250000,400000,250000,"",false)
        assertNull(AdvancedPlanning.forecast(month,today,actual,plan,listOf(bill),emptyList(),emptyList(),emptyList(),null,null).safeToSpend)
        assertNull(AdvancedPlanning.forecast(month,today,actual,null,emptyList(),emptyList(),emptyList(),emptyList(),null,null).safeToSpend)
    }
    @Test fun mortgagePrincipalAndInterestConservePaymentAndZeroRatePaysOff(){
        val config=MortgageConfig("a",null,null,399,141600,"BIWEEKLY","SEMI_ANNUAL","2027-01-01")
        val mortgage=AdvancedPlanning.mortgage(config,59400000)
        assertNotNull(mortgage.payoff);assertFalse(mortgage.negativeAmortization)
        val first=mortgage.rows.first()
        assertEquals(first.payment,first.principal+first.interest)
        assertEquals(59400000L-first.principal,first.remaining)
        assertEquals(59400000L,mortgage.rows.sumOf{it.principal})
        assertEquals(0L,mortgage.rows.last().remaining)
        assertTrue(AdvancedPlanning.mortgage(config.copy(payment=10),59400000).negativeAmortization)
        val zero=AdvancedPlanning.mortgage(config.copy(rateBps=0,payment=100,cadence="MONTHLY"),250)
        assertEquals(listOf(100L,100L,50L),zero.rows.map{it.payment})
    }
    @Test fun registeredRoomDoesNotAutomaticallyReAddWithdrawals(){
        val plan=RegisteredPlan("r","a","Owner","TFSA",2026,700000,500000,400000)
        assertEquals(200000L,AdvancedPlanning.roomRemaining(plan))
        val funding=listOf(tx(kind="TRANSFER",direction="INFLOW"),tx(2,kind="TRANSFER",direction="OUTFLOW",amount=800))
        assertEquals(1234L to 800L,AdvancedPlanning.potentialFunding(plan,funding))
    }
    @Test fun datedReturnAndScenarioAreMathematicallyConsistent(){
        val start=LocalDate.parse("2025-01-01")
        val result=AdvancedPlanning.annualized(listOf(AdvancedPlanning.DatedFlow(start,-100000),AdvancedPlanning.DatedFlow(start.plusYears(1),110000)))
        assertEquals(0.10,result!!,0.001)
        val scenario=WealthScenario("default",100000,10000,0,0,1,160000)
        val estimate=AdvancedPlanning.project(scenario)!!
        assertEquals(220000L,estimate.nominal);assertEquals(6,estimate.milestoneMonth)
    }
    @Test fun allocationCountsAggregateInvestmentOnlyOnce(){
        val a=account("a","INVESTMENT").copy(valueTracked=true,contributionsThrough="2026-11-01")
        val property=account("p","PROPERTY").copy(balanceMinor=500000)
        val holding=AssetHolding("h","a","STOCK","Test",costBasisMinor=100000,currentValueMinor=100000)
        val allocations=AdvancedPlanning.allocation(listOf(a,property),listOf(holding),emptyMap(),emptyList(),null,null)!!
        assertEquals(100000L,allocations.first{it.group=="Investments"}.actual)
        assertEquals(500000L,allocations.first{it.group=="Property"}.actual)
    }
}
