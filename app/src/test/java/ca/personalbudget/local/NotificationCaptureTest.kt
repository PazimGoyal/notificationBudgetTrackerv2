package ca.personalbudget.local

import ca.personalbudget.local.capture.CaptureSources
import ca.personalbudget.local.capture.NotificationCapture
import ca.personalbudget.local.reconcile.ImportReconciler
import org.junit.Assert.*
import org.junit.Test

class NotificationCaptureTest {
    private val mySpend=CaptureSources.TD_MYSPEND
    private fun parse(title:String,body:String,big:String="",lines:List<String> = emptyList())=
        NotificationCapture.parse(mySpend,title,body,big,lines)
    private fun single(title:String,body:String)=parse(title,body).single()

    @Test fun mySpendIsSeparateExplicitlyOptedInSource() {
        assertTrue(CaptureSources.supported(mySpend))
        assertFalse(CaptureSources.allowed(mySpend,setOf(CaptureSources.TD_CANADA)))
        assertTrue(CaptureSources.allowed(mySpend,setOf(mySpend)))
        assertFalse(CaptureSources.allowed("com.unrelated",setOf("com.unrelated")))
    }

    @Test fun parsesPurchasePhrasingsAndCleansMerchant() {
        val examples=listOf(
            "TD MySpend" to "You spent \$12.34 at SAMPLE STORE.",
            "Purchase notification" to "A purchase of \$12.34 was made at SAMPLE STORE.",
            "TD MySpend" to "You made a purchase at SAMPLE STORE for \$12.34",
            "Purchase" to "SAMPLE STORE: \$12.34",
            "TD MySpend" to "Your \$12.34 purchase at SAMPLE STORE",
            "TD MySpend" to "\$12.34 was spent at SAMPLE STORE using your TD debit card"
        )
        examples.forEach{(title,body)->
            val row=single(title,body)
            assertEquals(body,"SAMPLE STORE",row.description)
            assertEquals(body,1234L,row.amountMinor)
            assertEquals(body,"OUTFLOW",row.direction)
            val classification=NotificationCapture.classification(row)
            assertEquals(body,"PURCHASE",classification.kind)
            assertEquals(body,"POSTED",classification.status)
        }
    }

    @Test fun typedRefundAndDepositReflectInflowAndTransfersStayReview() {
        val refund=single("TD MySpend","Refund of \$3.45 from SAMPLE STORE")
        assertEquals("REFUND",NotificationCapture.classification(refund).kind)
        assertEquals("INFLOW",refund.direction)
        val deposit=single("TD MySpend","You received a deposit of \$500.00 from SAMPLE EMPLOYER")
        assertEquals("INCOME",NotificationCapture.classification(deposit).kind)
        assertEquals("REVIEW",NotificationCapture.classification(deposit).status)
        assertEquals("INFLOW",deposit.direction)
        val transfer=single("TD MySpend","You received a transfer of \$50.00 from SAMPLE PERSON")
        assertEquals("TRANSFER",NotificationCapture.classification(transfer).kind)
        assertEquals("REVIEW",NotificationCapture.classification(transfer).status)
        assertEquals("INFLOW",transfer.direction)
        val hold=single("TD MySpend","Pre-authorization of \$200.00 at SAMPLE STATION")
        assertEquals("HOLD",NotificationCapture.classification(hold).kind)
        assertEquals("PENDING",NotificationCapture.classification(hold).status)
    }

    @Test fun merchantWordsDoNotChangeExplicitPurchaseIntoIncomeOrRefund() {
        listOf("THE DEPOSIT CAFE","REFUND STORE","TRANSFER SHOP").forEach{merchant->
            val row=single("TD MySpend","You spent \$12.34 at $merchant")
            assertEquals(merchant,row.description)
            assertEquals("OUTFLOW",row.direction)
            assertEquals("PURCHASE",NotificationCapture.classification(row).kind)
        }
    }

    @Test fun ambiguousAmountsAndSummariesNeverBecomeExpenses() {
        assertTrue(parse("Daily Digest","You spent \$99.00 at SAMPLE STORE").isEmpty())
        assertTrue(parse("TD MySpend","Your spending total is \$500.00").isEmpty())
        assertTrue(parse("TD MySpend","Available balance: \$500.00").isEmpty())
        assertTrue(parse("Verification code","Purchase of \$12.34 at SAMPLE STORE").isEmpty())
        assertTrue(parse("TD MySpend","You spent \$12.34 at SAMPLE STORE and \$42.00 at OTHER STORE").isEmpty())
        assertTrue(parse("TD MySpend","New purchase").isEmpty())
        val untyped=single("New transaction","SAMPLE STORE \$12.34")
        assertEquals("REVIEW",NotificationCapture.classification(untyped).status)
        assertEquals("UNKNOWN",NotificationCapture.classification(untyped).kind)
    }

    @Test fun duplicateNotificationFieldsAndSplitTitleAreNotSeparateTransactions() {
        val body="You spent \$12.34 at SAMPLE STORE."
        val parsed=parse("TD MySpend",body,body,listOf(body))
        assertEquals(1,parsed.size)
        assertEquals("SAMPLE STORE",parsed.single().description)
        val split=single("SAMPLE STORE","Purchase: \$12.34")
        assertEquals("SAMPLE STORE",split.description)
        assertEquals("PURCHASE",NotificationCapture.classification(split).kind)
        val tailored=single("TD MySpend","You spent \$12.34 at SAMPLE STORE. Your spending is above typical spending.")
        assertEquals("SAMPLE STORE",tailored.description)
    }

    @Test fun legacyBatchAndWalletStillParse() {
        val rows=NotificationCapture.parse("com.scotiabank.banking","Last transactions","SAMPLE STORE \$3.00",
            lines=listOf("SAMPLE STORE \$3.00","OTHER STORE \$5.25","OTHER STORE \$-1.00"))
        assertEquals(listOf(300L,525L,-100L),rows.map{it.signedMinor})
        assertEquals(1,NotificationCapture.parse(CaptureSources.WALLET,"Google Wallet","Purchase at SAMPLE STORE \$4.20").size)
    }

    @Test fun receiptIdentitySurvivesMappingChangesAndPreservesExistingKeys() {
        fun key(source:String,account:String)=NotificationCapture.receiptKey(source,"notification-key",1L,account,"SAMPLE STORE",1234L,1)
        assertEquals(key(mySpend,"unassigned"),key(mySpend,"td-chequing"))
        assertEquals("notification:"+ImportReconciler.hash("com.td|notification-key|1|td-chequing|SAMPLE STORE|1234|1"),key(CaptureSources.TD_CANADA,"td-chequing"))
        assertNotEquals(key(mySpend,"td-chequing"),NotificationCapture.receiptKey(mySpend,"different-notification",1L,"td-chequing","SAMPLE STORE",1234L,1))
    }
}
