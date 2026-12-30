package ca.personalbudget.local

import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test

class AccountReconciliationTest {
    private val now=1_700_000_000_000L
    private val base=FinancialAccount("a","Chequing",type="CHEQUING",balanceMinor=100_000,
        updatedAt=now-86_400_000,snapshotRecordedAt=now-86_400_000)
    private fun tx(id:Long,at:Long,amount:Long,kind:String="PURCHASE",direction:String="OUTFLOW",
                   status:String="POSTED",account:String="a")=Transaction(id=id,sourceAccount=account,accountId=account,
        merchant="Test",amountMinor=amount,occurredAt=at,capturedAt=at,rawText="",status=status,kind=kind,
        category="Other",externalFingerprint="test:$id",direction=direction)

    @Test fun correctionRebasesLedgerRatherThanCreatingAnExpense() {
        val posted=tx(1,now-1_000,12_500)
        val pending=tx(2,now-500,2_000,status="PENDING")
        val other=tx(3,now-100,9_000,account="b")
        val rows=listOf(posted,pending,other)
        val plan=AccountReconciliation.plan(base,rows,85_000,now,true)
        assertEquals(87_500L,plan.previousBalance)
        assertEquals(85_000L,plan.account.balanceMinor)
        assertEquals(now,plan.account.updatedAt)
        assertEquals(0L,plan.check.difference)
        assertEquals(85_000L,AccountLedger.balance(plan.account,rows))
        assertEquals(84_000L,AccountLedger.balance(plan.account,rows+tx(4,now+1,1_000)))
        assertEquals(12_500L,BudgetAnalytics.summarize(listOf(posted),null,null).expenses)
    }

    @Test fun comparisonOnlyDoesNotChangeSnapshot() {
        val plan=AccountReconciliation.plan(base,listOf(tx(1,now-1,500)),90_000,now,false)
        assertEquals(base,plan.account)
        assertEquals(-9_500L,plan.check.difference)
    }

    @Test fun oldLinkedOverridesExpireAndCounterpartIsUnchanged() {
        val from=tx(1,now-100_000_000,2_500,"TRANSFER").copy(transferGroupId="p",matchedTransactionId=2,
            balanceTreatment="APPLY",balanceTreatmentSnapshotAt=base.snapshotRecordedAt)
        val to=tx(2,now-100_000_000,2_500,"TRANSFER","INFLOW",account="b").copy(transferGroupId="p",matchedTransactionId=1)
        val other=base.copy(id="b",name="Savings",type="SAVINGS")
        val before=AccountLedger.balance(other,listOf(to))
        val plan=AccountReconciliation.plan(base,listOf(from,to),96_000,now,true)
        assertEquals(96_000L,AccountLedger.balance(plan.account,listOf(from,to)))
        assertEquals(BalanceEffect.COVERED_BY_SNAPSHOT,AccountLedger.effect(plan.account,from))
        assertEquals(before,AccountLedger.balance(other,listOf(from,to)))
    }

    @Test fun owedBalanceUsesLiabilityDirectionAndAllowsCredit() {
        val credit=base.copy(type="CREDIT_CARD")
        val purchase=tx(1,now-1000,500)
        val plan=AccountReconciliation.plan(credit,listOf(purchase),-1_500,now,true)
        assertEquals(-1_500L,plan.check.appBalance)
        assertEquals(-1_000L,AccountLedger.balance(plan.account,listOf(purchase,tx(2,now+1000,500))))
    }

    @Test fun investmentValuePreservesContributionBaselineAndRejectsNegativeValue() {
        val investment=base.copy(type="INVESTMENT",valueTracked=true,contributionsThrough="2020-01-01",
            openingDepositsMinor=50_000,openingWithdrawalsMinor=5_000)
        val rows=listOf(tx(1,now-1000,3_000,"TRANSFER","INFLOW"),tx(2,now-500,1000))
        val plan=AccountReconciliation.plan(investment,rows,120_000,now,true)
        assertEquals(investment.openingDepositsMinor,plan.account.openingDepositsMinor)
        assertEquals(investment.contributionsThrough,plan.account.contributionsThrough)
        assertEquals(120_000L,AccountLedger.balance(plan.account,rows))
        assertFalse(AccountReconciliation.validActual(investment,-1))
    }

    @Test fun sameDayStatementSnapshotCanBeCorrectedButFuturePostedRowsRequireReview() {
        val statement=base.copy(updatedAt=StatementDates.endOfDay(now),snapshotRecordedAt=now)
        val plan=AccountReconciliation.plan(statement,emptyList(),10,now,true)
        assertEquals(now,plan.account.updatedAt)
        assertTrue(plan.account.snapshotRecordedAt>statement.snapshotRecordedAt)
        assertTrue(runCatching{AccountReconciliation.plan(base,listOf(tx(1,now+1000,500)),10,now,true)}.isFailure)
        assertEquals(base,AccountReconciliation.plan(base,listOf(tx(1,now+1000,500)),10,now,false).account)
    }
}
