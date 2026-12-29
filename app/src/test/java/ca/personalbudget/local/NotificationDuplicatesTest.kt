package ca.personalbudget.local

import ca.personalbudget.local.capture.CaptureSources
import ca.personalbudget.local.capture.NotificationCapture
import ca.personalbudget.local.data.DuplicateDismissal
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.reconcile.DuplicateDetector
import ca.personalbudget.local.reconcile.NotificationDuplicates
import org.junit.Assert.*
import org.junit.Test

class NotificationDuplicatesTest {
    private val bank=setOf(CaptureSources.TD_MYSPEND)
    private val wallet=setOf(CaptureSources.WALLET)
    private val time=1798482000000L
    private fun row(id:Long,merchant:String,account:String?="card",at:Long=time,kind:String="PURCHASE",direction:String="OUTFLOW")=
        Transaction(id=id,sourceAccount=account?:"Unassigned",accountId=account,merchant=merchant,
            amountMinor=1234,occurredAt=at,rawText="",status="POSTED",kind=kind,category="Other",externalFingerprint="row$id",direction=direction)
    @Test fun walletAndBankMatchAcrossNamesAndUnmappedWallet() {
        val a=row(1,"TIM HORTONS #0123")
        val b=row(2,"TimHortons",null,time+45000)
        assertTrue(NotificationDuplicates.strong(a,b,bank,wallet))
        assertTrue(NotificationDuplicates.strong(b,a,wallet,bank))
        assertFalse(NotificationDuplicates.strong(a,b.copy(accountId="different"),bank,wallet))
        assertTrue(NotificationDuplicates.possible(a,b.copy(accountId="different"),bank,wallet))
        assertFalse(NotificationDuplicates.strong(a,b.copy(currency="USD"),bank,wallet))
        assertFalse(NotificationDuplicates.possible(a,b.copy(direction="INFLOW"),bank,wallet))
        assertFalse(NotificationDuplicates.possible(a,b.copy(kind="TRANSFER"),bank,wallet))
        assertFalse(NotificationDuplicates.possible(a,b.copy(kind="HOLD"),bank,wallet))
        assertFalse(NotificationDuplicates.strong(a,b.copy(occurredAt=time+600000),bank,wallet))
        assertFalse(NotificationDuplicates.strong(a,b.copy(merchant="SAMPLE GAS"),bank,wallet))
        assertTrue(NotificationDuplicates.possible(a,b.copy(merchant="SAMPLE GAS"),bank,wallet))
    }
    @Test fun sameAppAndAlreadyMergedSourcesCannotBeAutoPaired() {
        val a=row(1,"TIM HORTONS")
        val b=row(2,"TIM HORTONS",at=time+5000)
        assertFalse(NotificationDuplicates.possible(a,b,bank,bank))
        assertFalse(NotificationDuplicates.possible(a,b,bank+wallet,wallet))
        val bankChannel=NotificationDuplicates.channel(CaptureSources.TD_MYSPEND)
        val walletChannel=NotificationDuplicates.channel(CaptureSources.WALLET)
        assertTrue(NotificationDuplicates.sameChannel(bankChannel,listOf(bankChannel),bank))
        assertFalse(NotificationDuplicates.sameChannel(walletChannel,listOf(bankChannel),bank))
        assertTrue(NotificationDuplicates.sameChannel(walletChannel,listOf(NotificationDuplicates.LEGACY),emptySet()))
    }
    @Test fun rejectedPairsRemainHiddenButNewCandidatesCanStillAppear() {
        val a=row(1,"SAMPLE STORE")
        val b=row(2,"SAMPLE STORE",at=time+1000)
        val c=row(3,"SAMPLE STORE",at=time+2000)
        val dismissed=setOf(DuplicateDismissal.of(1,2))
        assertTrue(DuplicateDetector.findCandidates(listOf(a,b),dismissed).isEmpty())
        val rescanned=DuplicateDetector.findCandidates(listOf(a,b,c),dismissed)
        assertTrue(rescanned.isNotEmpty())
        assertTrue(rescanned.none{g->g.transactions.any{it.id==1L}&&g.transactions.any{it.id==2L}})
        val channels=mapOf(1L to listOf(NotificationDuplicates.channel(CaptureSources.TD_MYSPEND)),
            2L to listOf(NotificationDuplicates.channel(CaptureSources.WALLET)))
        val unknownWallet=b.copy(accountId=null,sourceAccount="Unassigned")
        assertEquals(1,DuplicateDetector.findCandidates(listOf(a,unknownWallet),channels=channels).size)
        assertTrue(DuplicateDetector.findCandidates(listOf(a,unknownWallet),dismissed,channels).isEmpty())
    }
    @Test fun explicitWalletPaymentHasPurchaseType() {
        val parsed=NotificationCapture.parse(CaptureSources.WALLET,"Google Wallet","Purchase at SAMPLE STORE \$12.34").single()
        assertEquals("PURCHASE",parsed.kindHint)
        assertEquals(1234L,parsed.amountMinor)
        assertEquals("POSTED",NotificationCapture.classification(parsed).status)
    }
}
