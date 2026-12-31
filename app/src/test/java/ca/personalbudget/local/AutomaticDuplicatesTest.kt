package ca.personalbudget.local

import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.AutomaticDuplicates
import ca.personalbudget.local.reconcile.DuplicateEvidence
import ca.personalbudget.local.reconcile.NotificationDuplicates
import ca.personalbudget.local.capture.CaptureSources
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
    @Test fun learnedAliasesStayScopedToAccountSourcesAndFinancialIdentity(){
        val a=row.copy(merchant="ODD STATEMENT DESCRIPTOR")
        val b=row.copy(id=2,merchant="FAMILIAR SHOP DISPLAY")
        assertFalse(AutomaticDuplicates.strong(a,b,listOf("CSV"),listOf("GMAIL")))
        val rule=requireNotNull(AutomaticDuplicates.learn(a,b,listOf("CSV"),listOf("GMAIL")))
        assertEquals(rule,AutomaticDuplicates.learn(b,a,listOf("GMAIL"),listOf("CSV")))
        val later=time+14L*86400000L
        val c=a.copy(id=3,amountMinor=1234,occurredAt=later)
        val d=b.copy(id=4,amountMinor=1234,occurredAt=later+86400000L)
        val evidence=AutomaticDuplicates.evidence(c,d,listOf("CSV"),listOf("GMAIL"),listOf(rule))
        assertEquals(rule,evidence?.rule)
        assertTrue(requireNotNull(evidence).score>=AutomaticDuplicates.AUTO_SCORE)
        assertNull(AutomaticDuplicates.evidence(c,d.copy(amountMinor=1235),listOf("CSV"),listOf("GMAIL"),listOf(rule)))
        assertNull(AutomaticDuplicates.evidence(c,d.copy(accountId="different"),listOf("CSV"),listOf("GMAIL"),listOf(rule)))
        assertNull(AutomaticDuplicates.evidence(c,d.copy(direction="INFLOW"),listOf("CSV"),listOf("GMAIL"),listOf(rule)))
        assertNull(AutomaticDuplicates.evidence(c,d,listOf("CSV"),listOf("CSV"),listOf(rule)))
        assertNull(AutomaticDuplicates.evidence(c,d.copy(occurredAt=later+10L*86400000L),listOf("CSV"),listOf("GMAIL"),listOf(rule)))
        assertNull(AutomaticDuplicates.learn(a,b.copy(amountMinor=999),listOf("CSV"),listOf("GMAIL")))
    }
    @Test fun rankingDoesNotCollapseRepeatedPurchasesAndNormalizesMerchant(){
        val high=DuplicateEvidence(98,"strong");val weak=DuplicateEvidence(48,"weak")
        assertEquals(1,AutomaticDuplicates.best(listOf(1 to high,2 to weak))?.first)
        assertNull(AutomaticDuplicates.best(listOf(1 to high,2 to high)))
        assertEquals(1,AutomaticDuplicates.best(listOf(1 to high,2 to high)){_,_->false}?.first)
        assertEquals(1.0,AutomaticDuplicates.merchantSimilarity("CIBC COSTCO WORLD COSTCO WHSE 524","Costco Wholesale"),0.0)
        assertTrue(AutomaticDuplicates.strong(row.copy(merchant="COSTCO WHSE 524"),row.copy(id=2,merchant="Costco Wholesale",
            occurredAt=time+4L*86400000L),listOf("CSV"),listOf("GMAIL")))
    }
    @Test fun timestampOnlyWalletMatchRequiresMappedSameAccount(){
        val bank=listOf(NotificationDuplicates.channel(CaptureSources.TD_MYSPEND))
        val wallet=listOf(NotificationDuplicates.channel(CaptureSources.WALLET))
        val a=row.copy(merchant="STATEMENT NAME")
        val b=row.copy(id=2,merchant="UNRELATED DISPLAY",occurredAt=time+30_000L)
        assertTrue(AutomaticDuplicates.strong(a,b,bank,wallet))
        assertFalse(AutomaticDuplicates.strong(a,b.copy(accountId=null),bank,wallet))
        assertFalse(AutomaticDuplicates.strong(a,b.copy(accountId="other"),bank,wallet))
        assertFalse(AutomaticDuplicates.strong(a,b.copy(occurredAt=time+120_000L),bank,wallet))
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
