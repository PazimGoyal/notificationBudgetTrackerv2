package ca.personalbudget.local

import ca.personalbudget.local.capture.*
import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.*
import org.junit.Assert.*
import org.junit.Test

class CaptureConsistencyTest {
    private val bank=CaptureSources.SCOTIA
    private val checking=FinancialAccount("c","Scotia Chequing",type="CHEQUING",balanceMinor=0)
    private val saving=checking.copy(id="s",name="Scotia Savings",type="SAVINGS")
    private val card=checking.copy(id="v",name="Scotia Visa",type="CREDIT_CARD")
    private val td=checking.copy(id="td",name="TD Chequing")
    @Test fun confidentInstitutionAndTypeRoutingButNoGuessBetweenAccounts(){
        val row=NotificationRow("SAMPLE STORE",2500,"PURCHASE")
        val accounts=listOf(checking,saving,card,td)
        assertNull(CaptureRouting.decide(bank,"Purchase at SAMPLE STORE",row,accounts,emptyList(),null).account)
        assertEquals(card,CaptureRouting.decide(bank,"Purchase at SAMPLE STORE using your Visa card",row,accounts,emptyList(),null).account)
        assertEquals(checking,CaptureRouting.decide(bank,"Purchase at SAMPLE STORE using your debit card",row,accounts,emptyList(),card).account)
        assertEquals(checking,CaptureRouting.decide(bank,"Purchase at SAMPLE STORE",row,listOf(checking,td),emptyList(),null).account)
        assertNull(CaptureRouting.decide(bank,"Purchase at SAMPLE STORE",row.copy(currency="USD"),accounts,emptyList(),checking).account)
        assertNull(CaptureRouting.decide(bank,"Purchase at SAMPLE STORE",row,accounts,emptyList(),td).account)
        assertNull(CaptureRouting.decide(CaptureSources.WALLET,"Purchase at SAMPLE STORE",row,accounts,emptyList(),null).account)
    }
    @Test fun exactFiveRowsRepeatedFieldsAndAmbiguousDates(){
        val lines=listOf("2026-12-12 SAMPLE STORE \$12.34","2026-12-12 SAMPLE STORE \$12.34",
            "Dec 13, 2026 OTHER STORE \$5.25","12/05/2026 GAS STATION \$60.00","SAMPLE REFUND \$-3.45")
        val rows=NotificationCapture.parse(bank,"Last 5 transactions",lines.first(),lines.joinToString("\n"),lines)
        assertEquals(listOf(1234L,1234L,525L,6000L,-345L),rows.map{it.signedMinor})
        assertTrue(rows.all{it.historical&&NotificationCapture.classification(it).status=="REVIEW"})
        assertEquals(StatementDates.parse("2026-12-12","AUTO"),rows.first().transactionAt)
        assertEquals(StatementDates.parse("2026-12-13","AUTO"),rows[2].transactionAt)
        assertNull(rows[3].transactionAt)
        assertNull(rows[4].transactionAt)
    }
    @Test fun replayAndMergeAreDifferentAndLinksSurviveRoundTrip(){
        assertEquals("MATCHED",CaptureResult(merged=1).status)
        assertEquals("REPLAYED",CaptureResult(replayed=1).status)
        assertEquals("MIXED",CaptureResult(inserted=1,merged=1).status)
        val link=CaptureAuditTrail.Link("notification-alert:abc","MATCHED · Shop · CAD 12.00")
        val detail=CaptureAuditTrail.detail("Merged into existing",listOf(link,link))
        assertEquals("Merged into existing",CaptureAuditTrail.summary(detail))
        assertEquals(listOf(link),CaptureAuditTrail.links(detail))
    }
    @Test fun unassignedAndMappedCopiesCanBeReviewedButNeverStrongMatched(){
        val a=Transaction(id=1,sourceAccount="Notification · "+bank,merchant="SAMPLE STORE",amountMinor=1000,occurredAt=100000L,
            rawText="[Notification] [App: "+bank+"] SAMPLE STORE",status="REVIEW",kind="PURCHASE",category="Other",externalFingerprint="old")
        val b=a.copy(id=2,sourceAccount=checking.name,accountId=checking.id,status="POSTED",externalFingerprint="new")
        assertTrue(ImportReconciler.possible(a,b));assertFalse(ImportReconciler.strong(a,b))
        assertFalse(ImportReconciler.possible(a,b.copy(rawText="[Notification] [App: "+CaptureSources.TD_CANADA+"] SAMPLE STORE")))
        assertFalse(QuickReview.canApprove(b.copy(status="REVIEW",rawText="[Historical list]"),checking))
    }
}
