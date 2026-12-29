package ca.personalbudget.local

import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test

class DashboardPortfolioTest {
    private fun day(value:String)=StatementDates.parse(value,"YYYY-MM-DD")!!
    private fun account(id:String,type:String="CHEQUING",balance:Long=0,currency:String="CAD")=
        FinancialAccount(id,id,type=type,currency=currency,balanceMinor=balance,updatedAt=day("2020-01-01"))
    private fun tx(id:Long,account:String?,kind:String,amount:Long,status:String="POSTED",direction:String="OUTFLOW",currency:String="CAD")=
        Transaction(id=id,sourceAccount=account?:"Unknown",accountId=account,merchant="Sample",amountMinor=amount,currency=currency,
            occurredAt=day("2020-01-02"),rawText="",status=status,kind=kind,category="Other",externalFingerprint="test$id",direction=direction)

    @Test fun perAccountExpensesReconcileAndExcludeTransfers(){
        val credit=account("CIBC","CREDIT_CARD")
        val bank=account("Scotia")
        val invest=account("WS","INVESTMENT").copy(valueTracked=true,contributionsThrough="2019-12-31")
        val foreign=account("USD","CREDIT_CARD",currency="USD")
        val accounts=listOf(credit,bank,invest,foreign)
        val rows=listOf(tx(1,"CIBC","PURCHASE",5_000),tx(2,"CIBC","REFUND",500,direction="INFLOW"),
            tx(3,"Scotia","FEE",300),tx(4,"Scotia","TRANSFER",5_000),tx(5,"CIBC","CARD_PAYMENT",5_000,direction="INFLOW"),
            tx(6,"WS","PURCHASE",20_000),tx(7,"WS","TRANSFER",1000),tx(8,"CIBC","PURCHASE",500,status="DUPLICATE_REVIEW"),
            tx(9,"USD","PURCHASE",1000,currency="USD"),tx(10,null,"PURCHASE",200),
            tx(11,"Scotia","HOLD",1000,status="PENDING"))
        val by=SpendingByAccount.summarize(rows,accounts,1.5,null)
        val household=BudgetAnalytics.summarize(rows,1.5,null,accounts=accounts)
        assertEquals(household.expenses,by.sumOf{it.expenses})
        assertEquals(household.expenses,BudgetGroups.calculate(household,emptyList(),emptyList(),"2020-01",BudgetScope.HOUSEHOLD).sumOf{it.spent})
        val cardSummary=BudgetAnalytics.summarize(FinancePlanning.cardRows(rows,accounts),1.5,null)
        assertEquals(by.filter{it.account?.type=="CREDIT_CARD"}.sumOf{it.expenses},
            BudgetGroups.calculate(cardSummary,emptyList(),emptyList(),"2020-01",BudgetScope.CARD).sumOf{it.spent})
        assertEquals(4_500L,by.first{it.account==credit}.expenses)
        assertEquals(5_000L,by.first{it.account==credit}.outflow)
        assertEquals(5_300L,by.first{it.account==bank}.outflow)
        assertEquals(0L,by.first{it.account==invest}.expenses)
        assertEquals(1_000L,by.first{it.account==invest}.outflow)
        assertEquals(200L,by.first{it.account==null}.expenses)
        val missing=SpendingByAccount.summarize(rows,accounts,null,null).first{it.account==foreign}
        assertEquals(1,missing.expenseMissing)
        assertEquals(1,missing.outflowMissing)
    }

    @Test fun aggregateAndDetailedHoldingsOnlyCountOnce(){
        val savings=account("Savings","SAVINGS",100_000)
        val value=account("WS","INVESTMENT",50_000).copy(valueTracked=true,contributionsThrough="2019-12-31")
        val detailed=account("Broker","INVESTMENT",10_000)
        val card=account("Credit","CREDIT_CARD",8_000)
        val accounts=listOf(savings,value,detailed,card)
        val holdings=listOf(AssetHolding("1","WS","ETF","Covered",costBasisMinor=25_000,currentValueMinor=40_000),
            AssetHolding("2","Broker","ETF","Other",currency="USD",costBasisMinor=6_000,currentValueMinor=10_000))
        val overview=PortfolioPresentation.overview(accounts,holdings,accounts.associate{it.id to it.balanceMinor},emptyList(),1.5,null)
        assertEquals(175_000L,overview.assets)
        assertEquals(8_000L,overview.liabilities)
        assertEquals(75_000L,overview.allocation.first{it.label=="Investments"}.value)
        assertEquals(50_000L,overview.accounts.first{it.account==value}.value)
        assertEquals(25_000L,overview.accounts.first{it.account==detailed}.value)
        assertTrue(overview.showShares)
        val incomplete=PortfolioPresentation.overview(accounts,holdings,emptyMap(),emptyList(),null,null)
        assertFalse(incomplete.showShares)
        assertTrue(incomplete.accounts.first{it.account==detailed}.partial)
        assertEquals(10_000L,incomplete.accounts.first{it.account==detailed}.value)
    }

    @Test fun trendUsesOnlyRealPostedAppliedMovements(){
        val bank=account("bank",balance=10_000)
        val rows=listOf(tx(1,"bank","PURCHASE",1_000),tx(2,"bank","TRANSFER",2_000,direction="INFLOW"),
            tx(3,"bank","PURCHASE",800,status="REVIEW"),tx(4,"elsewhere","PURCHASE",900))
        assertEquals(listOf(10_000L,11_000L),PortfolioPresentation.ledgerTrend(bank,rows))
        assertTrue(PortfolioPresentation.ledgerTrend(bank,emptyList()).isEmpty())
    }

    @Test fun dashboardHasThirtyNineUniqueOptionsAndRoundTripsOrder(){
        assertEquals(39,HomeDashboard.options.size)
        assertEquals(39,HomeDashboard.options.map{it.id}.distinct().size)
        assertEquals(HomeDashboard.defaults,HomeDashboard.load(null))
        assertTrue(HomeDashboard.load("").isEmpty())
        val order=HomeDashboard.normalize(listOf("income","expenses","income","unknown","net_worth"))
        assertEquals(listOf("income","expenses","net_worth"),order)
        assertEquals(listOf("expenses","income","net_worth"),HomeDashboard.move(order,"income",1))
        assertEquals(order,HomeDashboard.load(order.joinToString(",")))
        assertEquals(order,HomeDashboard.move(order,"income",-1))
    }
}
