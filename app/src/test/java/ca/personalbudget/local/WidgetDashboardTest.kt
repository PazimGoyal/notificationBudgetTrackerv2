package ca.personalbudget.local

import ca.personalbudget.local.data.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class WidgetDashboardTest {
    private val today=LocalDate.parse("2026-12-28")
    private fun tx(id:Long,kind:String,amount:Long,category:String="Groceries",status:String="POSTED",direction:String="OUTFLOW",account:String="card",currency:String="CAD")=
        Transaction(id=id,sourceAccount=account,accountId=account,merchant="Merchant $id",amountMinor=amount,currency=currency,
            occurredAt=StatementDates.parse("2026-12-03","YYYY-MM-DD")!!,rawText="",status=status,kind=kind,category=category,externalFingerprint="widget$id",direction=direction)

    @Test fun everyOptionHasAnEmptyStateAndPrivacyState() {
        val ids=WidgetDashboard.options.map{it.id}
        assertEquals(34,ids.distinct().size)
        assertTrue(ids.containsAll(HomeDashboard.options.map{it.id}))
        val empty=WidgetDashboard.Snapshot(today=today)
        ids.forEach{id->
            val card=WidgetDashboard.render(id,empty)
            assertTrue("$id has title",card.title.isNotBlank())
            assertTrue("$id has value",card.value.isNotBlank())
            val hidden=WidgetDashboard.hidden(id)
            assertEquals("Amounts hidden",hidden.value)
            assertTrue(hidden.rows.isEmpty());assertTrue(hidden.series.isEmpty())
        }
        assertEquals("net_worth",WidgetDashboard.normalize("missing","net_worth"))
    }
    @Test fun widgetsUseSameReconciledLedgerAndScope() {
        val accounts=listOf(FinancialAccount("card","CIBC",type="CREDIT_CARD",balanceMinor=0),
            FinancialAccount("bank","Scotia",type="CHEQUING",balanceMinor=0))
        val transactions=listOf(tx(1,"PURCHASE",10000),tx(2,"REFUND",1000,direction="INFLOW"),
            tx(3,"TRANSFER",5000,account="bank"),tx(4,"CARD_PAYMENT",5000,direction="INFLOW"),
            tx(5,"INCOME",30000,direction="INFLOW",account="bank"),tx(6,"PURCHASE",1500,status="DUPLICATE_REVIEW"),
            tx(7,"FEE",500,account="bank",category="Bills"),tx(8,"PURCHASE",300,currency="USD"))
        val categories=listOf(Category("Groceries",budgetGroup="LIFESTYLE"),Category("Bills"))
        val snapshot=WidgetDashboard.Snapshot(transactions=transactions,accounts=accounts,categories=categories,today=today)
        assertEquals(9500L,snapshot.summary.expenses)
        assertEquals(9000L,snapshot.card.expenses)
        assertEquals(WidgetDashboard.money(9500),WidgetDashboard.render("expenses",snapshot).value)
        assertEquals(WidgetDashboard.money(20500),WidgetDashboard.render("savings",snapshot).value)
        assertEquals(WidgetDashboard.money(9000),WidgetDashboard.render("card_budget",snapshot).value)
        assertEquals(WidgetDashboard.money(15500),WidgetDashboard.render("money_out",snapshot).value)
        assertEquals(WidgetDashboard.money(9500),WidgetDashboard.render("budget_groups",snapshot).value)
        assertTrue(WidgetDashboard.render("card_groups",snapshot).rows.any{it.label==BudgetGroup.LIFESTYLE.label&&it.value==WidgetDashboard.money(9000)})
        assertTrue(WidgetDashboard.render("expenses",snapshot).detail.contains("missing FX"))
        assertEquals(9500L,WidgetDashboard.render("daily_trend",snapshot).series.sum())
        WidgetDashboard.options.forEach{WidgetDashboard.render(it.id,snapshot)}
    }
    @Test fun groupCreationAndReassignmentPreserveTotals() {
        val categories=listOf(Category("Groceries",40000,"FOOD"))
        assertNotNull(BudgetGroups.newCategoryError(" groceries ",categories))
        assertNotNull(BudgetGroups.newCategoryError("TRANSFERs",categories))
        assertNull(BudgetGroups.newCategoryError("Baby supplies",categories))
        val added=categories+Category("Baby supplies",budgetGroup="LIFESTYLE")
        val summary=MonthlySummary(20000,5000,0,mapOf("Groceries" to 5000L))
        val groups=BudgetGroups.calculate(summary,added,emptyList(),"2026-12",BudgetScope.HOUSEHOLD)
        assertEquals(0L,groups.first{it.group==BudgetGroup.LIFESTYLE}.children.getValue("Baby supplies"))
        val moved=added.map{if(it.name=="Groceries")it.copy(budgetGroup="LIFESTYLE")else it}
        val after=BudgetGroups.calculate(summary,moved,emptyList(),"2026-12",BudgetScope.CARD)
        assertEquals(5000L,after.sumOf{it.spent})
        assertEquals(5000L,after.first{it.group==BudgetGroup.LIFESTYLE}.spent)
        assertEquals(40000L,moved.first().monthlyBudgetMinor)
    }
}
