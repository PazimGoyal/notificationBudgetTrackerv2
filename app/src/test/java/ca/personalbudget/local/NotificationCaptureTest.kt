package ca.personalbudget.local

import ca.personalbudget.local.capture.CaptureSources
import ca.personalbudget.local.capture.NotificationCapture
import ca.personalbudget.local.reconcile.ImportReconciler
import ca.personalbudget.local.reconcile.TransactionMatcher
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.BudgetAnalytics
import ca.personalbudget.local.data.StatementDates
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
        val multiple=parse("TD MySpend","You spent \$12.34 at SAMPLE STORE and \$42.00 at OTHER STORE")
        assertEquals(setOf(1234L,4200L),multiple.map{it.amountMinor}.toSet())
        assertTrue(multiple.all{NotificationCapture.classification(it).status=="REVIEW"})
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

    @Test fun actualMySpendCreditAndScotiaSentAlertsFormOppositeTransferLegs() {
        // User-provided notification templates, with the masked reference/account
        // identifiers replaced by synthetic placeholders.
        val td=single("TD MySpend","Credit of \$1,000.00 from E-TFR ***ABC EPAY")
        val scotia=NotificationCapture.parse(CaptureSources.SCOTIA,"Interac e-Transfer sent",
            "An Interac e-Transfer for \$1,000.00 was sent using account *****00*0000 at 12:55 pm ET. If you didn't do this, call the bank.").single()
        assertEquals(100000L,td.amountMinor)
        assertEquals(100000L,scotia.amountMinor)
        assertEquals("INFLOW",td.direction)
        assertEquals("OUTFLOW",scotia.direction)
        assertEquals("E-TFR ***ABC EPAY",td.description)
        assertEquals("Interac e-Transfer",scotia.description)
        val time=StatementDates.parse("2026-12-28","YYYY-MM-DD")!!
        fun transaction(row:ca.personalbudget.local.capture.NotificationRow,id:Long,account:String):Transaction {
            val c=NotificationCapture.classification(row)
            assertEquals("TRANSFER",c.kind)
            assertEquals("REVIEW",c.status)
            return Transaction(id=id,sourceAccount=account,accountId=account,merchant=row.description,amountMinor=row.amountMinor,
                currency="CAD",occurredAt=time,rawText="",status=c.status,kind=c.kind,category=c.category,externalFingerprint="alert$id",direction=row.direction)
        }
        val legs=listOf(transaction(scotia,1,"scotia"),transaction(td,2,"td"))
        assertTrue(TransactionMatcher.canLink(legs[0],legs[1]))
        assertEquals(1,TransactionMatcher.suggestions(legs).size)
        val summary=BudgetAnalytics.summarize(legs.map{it.copy(status="POSTED")},null,null)
        assertEquals(0L,summary.income)
        assertEquals(0L,summary.expenses)
    }

    @Test fun debitTransferAndOtherCreditAreNotMisclassified() {
        val debit=single("TD MySpend","Debit of \$1,000.00 from E-TFR ***ABC EPAY")
        assertEquals("OUTFLOW",debit.direction)
        assertEquals("TRANSFER",NotificationCapture.classification(debit).kind)
        val credit=single("TD MySpend","Credit of \$100.00 from SAMPLE STORE")
        assertEquals("INFLOW",credit.direction)
        assertEquals("REVIEW",NotificationCapture.classification(credit).status)
        assertTrue(NotificationCapture.parse(CaptureSources.SCOTIA,"Interac e-Transfer failed",
            "An Interac e-Transfer for \$50.00 could not be sent.").isEmpty())
        assertTrue(NotificationCapture.parse(CaptureSources.SCOTIA,"Interac e-Transfer request",
            "An Interac e-Transfer for \$50.00 was requested.").isEmpty())
        val received=NotificationCapture.parse(CaptureSources.SCOTIA,"Interac e-Transfer received",
            "An Interac e-Transfer for \$50.00 was deposited into your account.").single()
        assertEquals("INFLOW",received.direction)
        assertEquals("TRANSFER",NotificationCapture.classification(received).kind)
    }

    @Test fun receiptIdentitySurvivesMappingChangesAndPreservesExistingKeys() {
        fun key(source:String,account:String)=NotificationCapture.receiptKey(source,"notification-key",1L,account,"SAMPLE STORE",1234L,1)
        assertEquals(key(mySpend,"unassigned"),key(mySpend,"td-chequing"))
        assertEquals("notification:"+ImportReconciler.hash("com.td|notification-key|1|td-chequing|SAMPLE STORE|1234|1"),key(CaptureSources.TD_CANADA,"td-chequing"))
        assertNotEquals(key(mySpend,"td-chequing"),NotificationCapture.receiptKey(mySpend,"different-notification",1L,"td-chequing","SAMPLE STORE",1234L,1))
    }

    @Test fun unfamiliarMonetaryAlertsAcrossEveryEnabledSourceAreCaptured() {
        CaptureSources.options.forEach{(_,source)->
            listOf("New alert" to "Something happened: \$25",
                "New alert" to "SAMPLE SHOP · CAD 25.50",
                "New alert" to "SAMPLE SHOP · 25.50 CAD",
                "New alert" to "SAMPLE SHOP · 25.50",
                "New alert" to "Amount: 25",
                "New alert" to "SAMPLE SHOP · C\$1,234.5").forEach{(title,body)->
                val row=NotificationCapture.parse(source,title,body).single()
                assertTrue(body,row.amountMinor>0)
                assertEquals(body,"REVIEW",NotificationCapture.classification(row).status)
                assertTrue(body,row.rawAlert.contains(body))
            }
        }
    }

    @Test fun repeatedMoneyAcrossAllFieldsIsOneCandidateAndForeignAmountsNeverPost() {
        val text="SAMPLE SHOP · USD 25.75"
        val row=NotificationCapture.parse(CaptureSources.SCOTIA,"New alert",text,text,listOf(text),listOf(text)).single()
        assertEquals(2575L,row.amountMinor)
        assertEquals("USD",row.currency)
        assertEquals("REVIEW",NotificationCapture.classification(row).status)
        val extra=NotificationCapture.parse(CaptureSources.SCOTIA,"New alert","Tap to view",additionalFields=listOf("Amount: \$7.50")).single()
        assertEquals(750L,extra.amountMinor)
        assertEquals("REVIEW",NotificationCapture.classification(extra).status)
    }

    @Test fun multipleAmountsNeverBookEitherCandidateAndNoDatesOrCodesBecomeMoney() {
        val rows=NotificationCapture.parse(CaptureSources.TD_CANADA,"New alert",
            "Payment at sample shop \$12.34. Available balance \$1,234.56")
        assertEquals(setOf(1234L,123456L),rows.map{it.amountMinor}.toSet())
        assertTrue(rows.all{NotificationCapture.classification(it).status=="REVIEW"})
        listOf("Posted at 12:55 on 12/28/2026","Account ending 12345678","Interest rate 3.25%").forEach{
            assertTrue(it,NotificationCapture.parse(CaptureSources.SCOTIA,"New alert",it).isEmpty())
        }
        assertTrue(NotificationCapture.parse(CaptureSources.SCOTIA,"Verification code","Use 123456 for the \$500 purchase").isEmpty())
    }

    @Test fun explicitTypedPurchaseRecognizedOnOtherBanksAndWholeAmounts() {
        val row=NotificationCapture.parse("com.cibc.android.mobi","Purchase","You spent CAD 25 at SAMPLE STORE").single()
        assertEquals(2500L,row.amountMinor)
        assertEquals("SAMPLE STORE",row.description)
        assertEquals("POSTED",NotificationCapture.classification(row).status)
    }

    @Test fun stableAlertIdentitySeparatesRealOccurrencesAndCurrencies() {
        fun key(currency:String="CAD",ordinal:Int=1,time:Long=1)=NotificationCapture.alertIdentity(CaptureSources.SCOTIA,"key",time,currency,10000L,ordinal)
        assertEquals(key(),key())
        assertNotEquals(key(),key(ordinal=2))
        assertNotEquals(key(),key(time=2))
        assertNotEquals(key(),key(currency="USD"))
    }
}
