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
    @Test fun automaticCategoryAllocationManualCapAndCardScopeStaySeparate(){
        val month="2026-12"
        val cats=listOf(Category("Groceries",60000),Category("Eating Out",30000),Category("Shopping",20000))
        val summary=MonthlySummary(0,18000,0,mapOf("Groceries" to 12000L,"Eating Out" to 6000L))
        val monthly=listOf(MonthlyCategoryLimit(month,"Eating Out",25000),
            MonthlyCategoryLimit("2026-11","Groceries",45000))
        fun food(scope:BudgetScope,limits:List<MonthlyGroupLimit> = emptyList(),categories:List<Category> = cats)=
            BudgetGroups.calculate(summary,categories,limits,month,scope,monthlyCategoryLimits=monthly).first{it.group.name=="FOOD"}
        val automatic=food(BudgetScope.HOUSEHOLD)
        assertEquals(85000L,automatic.limit!!)
        assertEquals(85000L,automatic.categoryAllocated)
        assertEquals(0L,automatic.allocationDifference!!)
        assertEquals(18000L,automatic.spent)
        val cap=food(BudgetScope.HOUSEHOLD,listOf(MonthlyGroupLimit(month,"FOOD","HOUSEHOLD",75000)))
        assertEquals(-10000L,cap.allocationDifference!!)
        assertEquals(75000L,cap.limit!!)
        assertNull(food(BudgetScope.CARD).limit)
        assertEquals(85000L,food(BudgetScope.CARD,listOf(MonthlyGroupLimit(month,"FOOD","CARD",0,"AUTO"))).limit!!)
        assertNull(food(BudgetScope.HOUSEHOLD,listOf(MonthlyGroupLimit(month,"FOOD","HOUSEHOLD",0,"NONE"))).limit)
        assertEquals(0L,food(BudgetScope.HOUSEHOLD,listOf(MonthlyGroupLimit(month,"FOOD","HOUSEHOLD",0))).limit!!)
        assertEquals(60000L,food(BudgetScope.HOUSEHOLD,categories=cats.map{if(it.name=="Eating Out")it.copy(budgetGroup="MISC")else it}).limit!!)
        val frozen=BudgetGroups.calculate(summary,listOf(Category("Groceries")),emptyList(),month,BudgetScope.HOUSEHOLD,
            monthlyCategoryLimits=listOf(MonthlyCategoryLimit(month,"Groceries",0))).first{it.group.name=="FOOD"}
        assertEquals(0L,frozen.limit!!)
    }

}
