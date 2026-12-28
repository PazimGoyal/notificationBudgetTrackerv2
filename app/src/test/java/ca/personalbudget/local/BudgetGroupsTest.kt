package ca.personalbudget.local

import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test

class BudgetGroupsTest {
    @Test fun defaultsAndOverrides() {
        assertEquals(BudgetGroup.FOOD,BudgetGroups.automatic("Groceries"))
        assertEquals(BudgetGroup.FOOD,BudgetGroups.automatic("Eating Out"))
        assertEquals(BudgetGroup.LIFESTYLE,BudgetGroups.automatic("Entertainment"))
        assertEquals(BudgetGroup.BILLS,BudgetGroups.automatic("Bills / Insurance"))
        assertEquals(BudgetGroup.IRREGULAR,BudgetGroups.automatic("Property Tax"))
        assertEquals(BudgetGroup.UNEXPECTED,BudgetGroups.automatic("Car Repairs"))
        assertEquals(BudgetGroup.TRANSPORT,BudgetGroups.automatic("Fuel"))
        assertEquals(BudgetGroup.MISC,BudgetGroups.automatic("Custom"))
        assertEquals(BudgetGroup.IRREGULAR,BudgetGroups.groupOf("Shopping",listOf(Category("Shopping",budgetGroup="IRREGULAR"))))
    }

    @Test fun groupSpendingReconcilesWithNetLedgerAndLimitScope() {
        val summary=MonthlySummary(20000,8000,0,mapOf("Groceries" to 5000L,"Eating Out" to 2000L,"Shopping" to 1300L,"Fuel" to -300L))
        val limits=listOf(MonthlyGroupLimit("2026-12","FOOD","CARD",6000),MonthlyGroupLimit("2026-12","FOOD","HOUSEHOLD",9000),MonthlyGroupLimit("2026-11","FOOD","CARD",100),MonthlyGroupLimit("2026-12","TRANSPORT","CARD",0))
        val rows=BudgetGroups.calculate(summary,emptyList(),limits,"2026-12",BudgetScope.CARD)
        val food=rows.first { it.group==BudgetGroup.FOOD }
        assertEquals(summary.expenses,rows.sumOf { it.spent })
        assertEquals(7000L,food.spent)
        assertEquals(6000L,food.limit!!)
        assertEquals(-1000L,food.remaining!!)
        assertEquals(300L,rows.first { it.group==BudgetGroup.TRANSPORT }.remaining!!)
        assertNull(rows.first { it.group==BudgetGroup.LIFESTYLE }.limit)
        assertEquals(9000L,BudgetGroups.calculate(summary,emptyList(),limits,"2026-12",BudgetScope.HOUSEHOLD).first { it.group==BudgetGroup.FOOD }.limit!!)
    }
}
