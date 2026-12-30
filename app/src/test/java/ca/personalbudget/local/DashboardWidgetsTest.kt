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
    @Test fun galleryMetricsAndChartsUseRealLedgerData(){
        val rows=listOf(tx(1,amount=1000),tx(2,amount=3000),tx(3,"TRANSFER",amount=900),tx(4,"REFUND",amount=200,direction="INFLOW"),
            tx(5,status="REVIEW").copy(accountId=null),tx(6,status="DUPLICATE_REVIEW"),tx(7,status="PENDING"),
            tx(8,amount=800).copy(occurredAt=month.minusMonths(1).atDay(3).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()))
        val accounts=listOf(account,other);val balances=mapOf("a" to 10_000L,"b" to 20_000L)
        val portfolio=PortfolioPresentation.overview(accounts,emptyList(),balances,rows,null,null)
        fun calc(metric:DashboardWidgets.Metric,style:DashboardWidgets.Style=DashboardWidgets.Style.NUMBER)=
            DashboardWidgets.calculate(DashboardWidgets.Spec(metric=metric,size=DashboardWidgets.Size.MEDIUM,style=style),month,rows,accounts,balances,portfolio,emptyList(),null,null,listOf(Category("Food")))
        assertEquals(4000L,calc(DashboardWidgets.Metric.GROSS_PURCHASES).amount)
        assertEquals(2000L,calc(DashboardWidgets.Metric.AVG_PURCHASE).amount)
        assertEquals(3000L,calc(DashboardWidgets.Metric.LARGEST_PURCHASE).amount)
        assertEquals(900L,calc(DashboardWidgets.Metric.TRANSFER_OUT).amount)
        assertEquals(1L,calc(DashboardWidgets.Metric.UNASSIGNED_COUNT).amount)
        assertEquals(1L,calc(DashboardWidgets.Metric.DUPLICATE_COUNT).amount)
        assertEquals(3800L,calc(DashboardWidgets.Metric.EXPENSES,DashboardWidgets.Style.CUMULATIVE).chartPoints.last().value)
        assertEquals(3800L,calc(DashboardWidgets.Metric.EXPENSES,DashboardWidgets.Style.WEEKLY).chartPoints.sumOf{it.value})
        val history=calc(DashboardWidgets.Metric.EXPENSES,DashboardWidgets.Style.HISTORY)
        assertEquals(6,history.chartPoints.size)
        assertEquals(800L,history.chartPoints[4].value)
        assertEquals(3800L,calc(DashboardWidgets.Metric.EXPENSES,DashboardWidgets.Style.CATEGORY_RANK).segments.sumOf{it.value})
        assertTrue(DashboardWidgets.templates().all{DashboardWidgets.valid(it)&&DashboardWidgets.decode(DashboardWidgets.encode(it))==it})
    }
}
