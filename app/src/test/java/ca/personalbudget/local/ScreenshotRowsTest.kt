package ca.personalbudget.local

import ca.personalbudget.local.data.ScreenshotRows
import ca.personalbudget.local.data.StatementDates
import org.junit.Assert.*
import org.junit.Test

class ScreenshotRowsTest {
    private fun row(text:String,top:Int,left:Int=0,right:Int=200)=ScreenshotRows.Line(text,top,left,right,top+18)
    @Test fun closelyPackedRowsAndRightAlignedAmountsStaySeparate(){
        val input=listOf(row("Dec 12, 2026",0),row("FIRST STORE",31),row("\$12.34",34,300,400),
            row("SECOND STORE",56),row("\$5.67",57,300,400),row("Running balance \$1,234.56",82),
            row("THIRD STORE",108),row("\$3.21",111,300,400))
        val results=ScreenshotRows.parse(input,"CREDIT_CARD","AUTO",2026)
        assertEquals(listOf("FIRST STORE","SECOND STORE","THIRD STORE"),results.map{it.description})
        assertEquals(listOf(1234L,567L,321L),results.map{it.amountMinor})
        assertTrue(results.all{it.ready&&StatementDates.localDay(it.date!!).toString()=="2026-12-12"})
    }
    @Test fun ambiguousDatesAndRunningBalanceAmountsRequireAttention(){
        val results=ScreenshotRows.parse(ScreenshotRows.plainLines("12/05/2026\nEXAMPLE STORE \$20.00 \$900.00"),"CHEQUING","AUTO",2026)
        assertEquals(1,results.size)
        assertNull(results.single().date)
        assertFalse(results.single().ready)
        assertEquals(listOf(2000L,90000L),results.single().amountOptions)
        val explicit=ScreenshotRows.parse(ScreenshotRows.plainLines("12/05/2026 EXAMPLE STORE -\$20.00"),"CHEQUING","DD/MM/YYYY",2026).single()
        assertEquals("2026-05-12",StatementDates.localDay(explicit.date!!).toString())
        assertEquals("OUTFLOW",explicit.direction)
    }
    @Test fun cardsCreditsAndBankDebitsUseCorrectSign(){
        val lines=ScreenshotRows.plainLines("2026-12-15 FIRST STORE \$19.99\n2026-12-16 REFUND STORE (\$5.00)\n2026-12-17 PAYMENT THANK YOU \$40.00 CR")
        val card=ScreenshotRows.parse(lines,"CREDIT_CARD","AUTO",2026)
        assertEquals(listOf("OUTFLOW","INFLOW","INFLOW"),card.map{it.direction})
        assertEquals(listOf(1999L,500L,4000L),card.map{it.amountMinor})
        val bank=ScreenshotRows.parse(ScreenshotRows.plainLines("2026-12-12 PAYROLL +\$100.00\n2026-12-12 STORE -\$12.00"),"CHEQUING","AUTO",2026)
        assertEquals(listOf("INFLOW","OUTFLOW"),bank.map{it.direction})
    }
    @Test fun missingDateDoesNotGetSilentlySetToToday(){
        val row=ScreenshotRows.parse(ScreenshotRows.plainLines("EXAMPLE STORE \$12.34"),"CREDIT_CARD","AUTO",2026).single()
        assertNull(row.date);assertFalse(row.ready)
    }
}
