package ca.personalbudget.local

import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test
import java.time.YearMonth

class DashboardWidgetsTest {
    private val account=FinancialAccount("a","TD, chequing",type="CHEQUING",balanceMinor=10_000)
    private val other=account.copy(id="b",name="Savings")
    private val month=YearMonth.of(2026,12)
    private fun tx(id:Long,kind:String="PURCHASE",status:String="POSTED",accountId:String="a",amount:Long=1_000,direction:String="OUTFLOW",currency:String="CAD")=
        Transaction(id=id,sourceAccount=accountId,accountId=accountId,merchant="Shop",amountMinor=amount,
            currency=currency,occurredAt=month.atDay(4).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),rawText="",status=status,kind=kind,category="Food",
            externalFingerprint="t:$id",direction=direction)

    @Test fun uniqueWidgetsSurviveLayoutAndPresetRoundTrip() {
        val first=DashboardWidgets.Spec(scope=DashboardWidgets.Scope.CATEGORY,target="Food, café / 家",title="Food, groceries")
        val second=first.copy(instance=java.util.UUID.randomUUID().toString(),title="")
        val ids=listOf(DashboardWidgets.encode(first),DashboardWidgets.encode(second))
        assertEquals(first,DashboardWidgets.decode(ids[0]))
        assertEquals(second,DashboardWidgets.decode(ids[1]))
        assertEquals(ids,ScreenLayouts.load("Home",ids.joinToString(",")))
        assertEquals(listOf(ids),ScreenLayouts.rows("Home",ids,false))
        assertNull(DashboardWidgets.decode("widget:bad"))
        val saved=DashboardWidgets.Preset("My, daily",ids,false)
        assertEquals(listOf(saved),DashboardWidgets.decodePresets("Home",DashboardWidgets.encodePresets(listOf(saved))))
    }
    @Test fun scopedWidgetsExcludeTransfersAndUnpostedRowsFromExpenses() {
        val rows=listOf(tx(1),tx(2,accountId="b"),tx(3,"TRANSFER"),tx(4,status="PENDING"),tx(5,"REFUND",amount=300,direction="INFLOW"),tx(6,currency="USD"))
        val accounts=listOf(account,other)
        val balances=mapOf("a" to 10_000L,"b" to 20_000L)
        val portfolio=PortfolioPresentation.overview(accounts,emptyList(),balances,rows,null,null)
        val spec=DashboardWidgets.Spec(scope=DashboardWidgets.Scope.ACCOUNT,target="a")
        val r=DashboardWidgets.calculate(spec,month,rows,accounts,balances,portfolio,emptyList(),null,null,listOf(Category("Food")))
        assertEquals(700L,r.amount)
        assertEquals(1,r.excluded)
        assertEquals(setOf(1L,5L,6L),r.rows.map{it.id}.toSet())
        assertEquals(700L,r.points.sumOf{it.value})
        val out=DashboardWidgets.calculate(spec.copy(metric=DashboardWidgets.Metric.OUT),month,rows,accounts,balances,portfolio,emptyList(),null,null,listOf(Category("Food")))
        assertEquals(2000L,out.amount)
    }
    @Test fun reviewProtectionRejectsUnresolvedOrInvalidRows() {
        val row=tx(1,status="REVIEW")
        assertTrue(QuickReview.canApprove(row,account))
        assertTrue(QuickReview.canApprove(row.copy(status="POSTED"),account))
        assertFalse(QuickReview.canApprove(row.copy(status="PENDING"),account))
        assertFalse(QuickReview.canApprove(row.copy(status="DUPLICATE_REVIEW"),account))
        assertFalse(QuickReview.canApprove(row.copy(kind="TRANSFER"),account))
        assertFalse(QuickReview.canApprove(row.copy(kind="HOLD"),account))
        assertFalse(QuickReview.canApprove(row.copy(transferGroupId="linked"),account))
        assertFalse(QuickReview.canApprove(row.copy(direction="INFLOW"),account))
        assertFalse(QuickReview.canApprove(row.copy(currency="USD"),account))
        assertFalse(QuickReview.canApprove(row,account.copy(archived=true)))
        assertFalse(QuickReview.canApprove(row,null))
    }
}
