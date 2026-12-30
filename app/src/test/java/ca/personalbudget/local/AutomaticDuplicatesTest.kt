package ca.personalbudget.local

import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.AutomaticDuplicates
import org.junit.Assert.*
import org.junit.Test

class AutomaticDuplicatesTest {
    private val time=StatementDates.parse("2026-12-27","AUTO")!!
    private val row=Transaction(id=1,accountId="account",sourceAccount="Chequing",merchant="SAMPLE MARKET",
        amountMinor=550,occurredAt=time,rawText="receipt",status="POSTED",kind="PURCHASE",category="Groceries",externalFingerprint="bank")
    @Test fun sameSourceAndTransfersAreNeverAutoMerged(){
        val other=row.copy(id=2,externalFingerprint="other")
        assertTrue(AutomaticDuplicates.strong(row,other,listOf("CSV"),listOf("SCREENSHOT")))
        assertFalse(AutomaticDuplicates.strong(row,other,listOf("CSV"),listOf("CSV")))
        assertFalse(AutomaticDuplicates.strong(row,other.copy(accountId="other"),listOf("CSV"),listOf("SCREENSHOT")))
        assertFalse(AutomaticDuplicates.strong(row,other.copy(direction="INFLOW"),listOf("CSV"),listOf("SCREENSHOT")))
        assertFalse(AutomaticDuplicates.strong(row.copy(kind="TRANSFER"),other.copy(kind="TRANSFER"),listOf("CSV"),listOf("SCREENSHOT")))
        assertFalse(AutomaticDuplicates.strong(row,other.copy(status="PENDING"),listOf("CSV"),listOf("SCREENSHOT")))
        assertFalse(AutomaticDuplicates.strong(row.copy(userConfirmed=true),other.copy(userConfirmed=true),listOf("CSV"),listOf("SCREENSHOT")))
    }
    @Test fun closeStatementDatesAndAmbiguousDescriptions(){
        val next=row.copy(id=2,occurredAt=StatementDates.parse("2026-12-28","AUTO")!!)
        assertTrue(AutomaticDuplicates.strong(row,next,listOf("CSV"),listOf("GMAIL")))
        assertFalse(AutomaticDuplicates.strong(row,next.copy(merchant="OTHER STORE"),listOf("CSV"),listOf("GMAIL")))
        assertFalse(AutomaticDuplicates.strong(row,next.copy(rawText="[Historical list]"),listOf("CSV"),listOf("GMAIL")))
    }
    @Test fun customGroupsRetainStableLimitsAndAggregateExactlyOnce(){
        val id="CUSTOM_"+"a".repeat(32)
        val definitions=listOf(BudgetGroupDefinition("FOOD","Meals"),BudgetGroupDefinition(id,"Home repairs custom"))
        val cats=listOf(Category("Groceries"),Category("Repairs",budgetGroup=id))
        val summary=MonthlySummary(income=0,expenses=1500,unconverted=0,categories=mapOf("Groceries" to 300L,"Repairs" to 1200L))
        val limits=listOf(MonthlyGroupLimit("2026-12","FOOD","HOUSEHOLD",600),MonthlyGroupLimit("2026-12",id,"HOUSEHOLD",2000))
        val calculated=BudgetGroups.calculate(summary,cats,limits,"2026-12",BudgetScope.HOUSEHOLD,definitions)
        assertEquals(1500L,calculated.sumOf{it.spent})
        assertEquals("Meals",calculated.first{it.group.name=="FOOD"}.group.label)
        assertEquals(600L,calculated.first{it.group.name=="FOOD"}.limit)
        assertEquals(1200L,calculated.first{it.group.name==id}.spent)
        assertEquals(2000L,calculated.first{it.group.name==id}.limit)
        assertTrue(BudgetGroups.validDefinitions(definitions))
        assertFalse(BudgetGroups.validDefinitions(definitions+BudgetGroupDefinition("BILLS","Meals")))
        val card=ScreenLayouts.GROUP+id
        assertTrue(ScreenLayouts.options("Budget",cats,definitions).any{it.id==card})
        assertTrue(ScreenLayouts.normalize("Budget",listOf(card),cats,definitions).contains(card))
    }
}
