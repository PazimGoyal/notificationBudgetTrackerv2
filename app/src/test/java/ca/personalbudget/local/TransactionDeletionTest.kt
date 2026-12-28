package ca.personalbudget.local

import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test

class TransactionDeletionTest {
    private fun day(s:String)=StatementDates.parse(s,"YYYY-MM-DD")!!
    private val beforeSnapshot=day("2020-01-02")
    private val snapshot=day("2020-01-03")
    private val afterSnapshot=day("2020-01-04")
    private fun account(id:String="bank",type:String="CHEQUING",balance:Long=100000)=
        FinancialAccount(id,id,type=type,balanceMinor=balance,updatedAt=snapshot,snapshotRecordedAt=99)
    private fun tx(id:Long=1,account:String?="bank",time:Long=afterSnapshot,amount:Long=2500,
                   direction:String="OUTFLOW",kind:String="PURCHASE",status:String="POSTED",currency:String="CAD")=
        Transaction(id=id,accountId=account,sourceAccount=account?:"Unassigned",merchant="test",amountMinor=amount,currency=currency,
            occurredAt=time,rawText="",status=status,kind=kind,category="Other",externalFingerprint="test$id",direction=direction)
    private fun impact(row:Transaction,acct:FinancialAccount,reverse:Boolean=true)=
        TransactionDeletion.plan(listOf(row.id),listOf(row),listOf(acct),reverse).impacts.single()

    @Test fun livePurchaseIncomeAndRefundReverseWithoutChangingSnapshot() {
        val bank=account()
        val expense=impact(tx(),bank)
        assertEquals(97500L,expense.before);assertEquals(100000L,expense.after)
        assertEquals(100000L,expense.snapshotAfter);assertFalse(expense.snapshotChanged)
        for(kind in listOf("INCOME","REFUND")){
            val credit=impact(tx(kind=kind,direction="INFLOW"),bank)
            assertEquals(102500L,credit.before);assertEquals(100000L,credit.after)
        }
        assertEquals(100000L,impact(tx(),bank,false).after)
    }

    @Test fun deletingCoveredPurchaseCanCorrectOrPreserveSnapshot() {
        val bank=account()
        val old=tx(time=beforeSnapshot)
        val reverse=impact(old,bank)
        assertEquals(100000L,reverse.before);assertEquals(102500L,reverse.after)
        assertEquals(102500L,reverse.snapshotAfter);assertEquals(1,reverse.coveredDeleted)
        val preserve=impact(old,bank,false)
        assertEquals(100000L,preserve.before);assertEquals(100000L,preserve.after)
        assertFalse(preserve.snapshotChanged)
        val credit=impact(tx(time=beforeSnapshot,kind="INCOME",direction="INFLOW"),bank)
        assertEquals(97500L,credit.snapshotAfter)
    }

    @Test fun creditCardDebtUsesOppositeMovementSign() {
        val card=account(type="CREDIT_CARD",balance=10000)
        assertEquals(12500L,impact(tx(),card).before)
        assertEquals(10000L,impact(tx(),card).after)
        assertEquals(7500L,impact(tx(time=beforeSnapshot),card).after)
        val refund=impact(tx(time=beforeSnapshot,kind="REFUND",direction="INFLOW"),card)
        assertEquals(12500L,refund.after)
    }

    @Test fun duplicateReviewPendingAndWrongCurrencyHaveNoBalanceImpact() {
        val bank=account()
        val rows=listOf(tx(1,time=beforeSnapshot,status="DUPLICATE_REVIEW"),tx(2,status="PENDING",kind="HOLD"),
            tx(3,time=beforeSnapshot,status="REVIEW"),tx(4,currency="USD"),tx(5,account=null))
        val p=TransactionDeletion.plan(rows.map{it.id},rows,listOf(bank),true)
        assertEquals(5,p.noBalanceEffectCount)
        assertEquals(0,p.coveredCount)
        assertEquals(100000L,p.impacts.single().before)
        assertEquals(100000L,p.impacts.single().after)
    }

    @Test fun linkedTransferDeletesBothOrRetainsOneInReview() {
        val bank=account();val other=account("td","SAVINGS",50000)
        val outgoing=tx(1,kind="TRANSFER",time=afterSnapshot).copy(transferGroupId="g",matchedTransactionId=2)
        val incoming=tx(2,"td",kind="TRANSFER",time=beforeSnapshot,direction="INFLOW").copy(transferGroupId="g",matchedTransactionId=1)
        val rows=listOf(outgoing,incoming)
        val both=TransactionDeletion.plan(listOf(1),rows,listOf(bank,other),true,true)
        assertEquals(listOf(1L,2L),both.deleted.map{it.id})
        assertTrue(both.retainedForReview.isEmpty())
        assertEquals(100000L,both.impacts.first{it.account.id=="bank"}.after)
        assertEquals(47500L,both.impacts.first{it.account.id=="td"}.after)
        val single=TransactionDeletion.plan(listOf(1),rows,listOf(bank,other),true,false)
        assertEquals(listOf(2L),single.retainedForReview.map{it.id})
        assertEquals(50000L,single.impacts.first{it.account.id=="td"}.after)
        val bothLive=rows.map{it.copy(occurredAt=afterSnapshot)}
        val justOne=TransactionDeletion.plan(listOf(1),bothLive,listOf(bank,other),true,false)
        assertEquals(50000L,justOne.impacts.first{it.account.id=="td"}.after)
    }

    @Test fun explicitApplyOverrideOnOlderRowIsNotReversedTwice() {
        val bank=account();val other=account("td")
        val from=tx(1,time=beforeSnapshot,kind="TRANSFER").copy(transferGroupId="g",matchedTransactionId=2,balanceTreatment="APPLY",balanceTreatmentSnapshotAt=99)
        val to=tx(2,"td",time=beforeSnapshot,kind="TRANSFER",direction="INFLOW").copy(transferGroupId="g",matchedTransactionId=1,balanceTreatment="INCLUDED",balanceTreatmentSnapshotAt=99)
        val p=TransactionDeletion.plan(listOf(1,2),listOf(from,to),listOf(bank,other),true)
        assertEquals(1,p.coveredCount)
        assertEquals(100000L,p.impacts.first{it.account.id=="bank"}.snapshotAfter)
        assertEquals(100000L,p.impacts.first{it.account.id=="bank"}.after)
        assertEquals(97500L,p.impacts.first{it.account.id=="td"}.snapshotAfter)
    }

    @Test fun bulkDeletionDeduplicatesIdsAndPreservesOtherMovements() {
        val bank=account()
        val a=tx(1,time=beforeSnapshot);val b=tx(2,amount=1000);val keep=tx(3,amount=700,direction="INFLOW",kind="REFUND")
        val plan=TransactionDeletion.plan(listOf(1,1,2),listOf(a,b,keep),listOf(bank),true)
        assertEquals(2,plan.deleted.size)
        val change=plan.impacts.single()
        assertEquals(99700L,change.before)
        assertEquals(103200L,change.after)
        assertEquals(102500L,change.snapshotAfter)
    }

    @Test fun aggregateInvestmentInternalTradesAreNotLedgerMovements() {
        val ws=account("ws","INVESTMENT",5000).copy(valueTracked=true,contributionsThrough="2020-01-01")
        val trade=tx(account="ws",time=beforeSnapshot)
        assertEquals(5000L,impact(trade,ws).after)
        val impossibleFunding=tx(account="ws",time=beforeSnapshot,amount=6000,kind="TRANSFER",direction="INFLOW")
        val plan=TransactionDeletion.plan(listOf(1),listOf(impossibleFunding),listOf(ws),true)
        assertTrue(plan.errors.isNotEmpty())
        assertTrue(TransactionDeletion.plan(listOf(1),listOf(impossibleFunding),listOf(ws),false).errors.isEmpty())
    }
}
