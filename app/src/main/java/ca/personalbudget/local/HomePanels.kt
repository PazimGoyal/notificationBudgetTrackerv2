package ca.personalbudget.local

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale

private val mint get() = UiPalette.accent
private val muted get() = UiPalette.muted
private val rose get() = UiPalette.danger
private fun cad(value:Long)=moneyForCurrency(value,"CAD")
private fun delta(value:Long)=(if(value>0)"+" else "")+cad(value)
private fun pct(value:Double)="%.1f%%".format(Locale.CANADA,value)

@Composable
internal fun ScreenLayoutEditor(screen:String,current:List<String>,categories:List<Category>,accounts:List<FinancialAccount>,
    prefs:SharedPreferences,compact:Boolean,definitions:List<BudgetGroupDefinition>,onDismiss:()->Unit,onSave:(List<String>,Boolean)->Unit){
    val options=remember(screen,categories,definitions){ScreenLayouts.options(screen,categories,definitions)}
    val required=ScreenLayouts.required(screen)
    var selected by remember(screen){mutableStateOf(ScreenLayouts.normalize(screen,current,categories,definitions))}
    var search by remember(screen){mutableStateOf("")}
    var adding by remember(screen){mutableStateOf(false)}
    var compactSelection by remember(screen){mutableStateOf(compact)}
    val presetKey=DashboardWidgets.presetKey(screen)
    var presets by remember(screen){mutableStateOf(DashboardWidgets.decodePresets(screen,presetKey?.let{prefs.getString(it,null)}))}
    var presetName by remember(screen){mutableStateOf("")}
    var presetDialog by remember(screen){mutableStateOf(false)}
    var widgetEditor by remember(screen){mutableStateOf(false)}
    var widgetGallery by remember(screen){mutableStateOf(false)}
    var editWidgetId by remember(screen){mutableStateOf<String?>(null)}
    val customOptions=selected.mapNotNull{id->DashboardWidgets.decode(id)?.let{w->HomeDashboard.Option(id,w.label(accounts),w.size.label+" · "+w.style.label)}}
    val byId=(options+customOptions).associateBy{it.id}
    val visible=selected.filter{it in byId}
    AlertDialog(onDismissRequest=onDismiss,title={Text("Customize "+ScreenLayouts.label(screen))},text={
        Column(verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
            Text("${visible.size} cards selected",color=muted,fontSize=12.sp)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(selected=!adding,onClick={adding=false},label={Text("My cards (${visible.size})")},modifier=Modifier.weight(1f))
                FilterChip(selected=adding,onClick={adding=true},label={Text("Add cards")},modifier=Modifier.weight(1f))
            }
            if(!adding&&ScreenLayouts.supportsCompact(screen)){
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth()){
                    Column(Modifier.weight(1f)){
                        Text("Compact number cards · 2 across",fontSize=13.sp,fontWeight=FontWeight.Medium)
                        Text("Pairs number cards; charts remain full width. Tap tiles for details.",color=muted,fontSize=11.sp)
                    }
                    Switch(checked=compactSelection,onCheckedChange={compactSelection=it})
                }
                if(compactSelection)Text("${visible.count{ScreenLayouts.smallCard(screen,it,compactSelection)}} small cards · ${ScreenLayouts.rows(screen,visible,compactSelection).count{it.size==2}} paired rows",color=muted,fontSize=11.sp)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                if(ScreenLayouts.supportsCompact(screen))OutlinedButton(onClick={editWidgetId=null;widgetEditor=true},modifier=Modifier.weight(1f)){Text("+ Custom widget")}
                OutlinedButton(onClick={presetDialog=true},modifier=Modifier.weight(1f)){Text("Presets")}
            }
            if(ScreenLayouts.supportsCompact(screen)&&adding)TextButton(onClick={widgetGallery=true}){Text("Browse widget & chart gallery")}
            if(adding)OutlinedTextField(search,{search=it},label={Text("Search available cards")},singleLine=true,modifier=Modifier.fillMaxWidth())
            LazyColumn(Modifier.heightIn(max=270.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                if(!adding){
                    item{Text("Hold and drag the handle, or use ↑ / ↓. Uncheck to remove.",color=muted,fontSize=12.sp)}
                    if(visible.isEmpty())item{Text("No cards selected. Open Add cards to get started.",color=muted,fontSize=12.sp)}
                    items(visible,key={"selected-"+it}){id->
                        val option=byId.getValue(id)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Checkbox(checked=true,enabled=id !in required,onCheckedChange={selected=selected.filterNot{it==id}})
                            Column(Modifier.weight(1f)){
                                Text(option.title,fontWeight=FontWeight.Medium,fontSize=13.sp)
                                Text(option.subtitle+(if(id in required)" · Always available" else "")+(if(ScreenLayouts.compactMetric(screen,id)!=null)" · Compact eligible" else ""),color=muted,fontSize=11.sp)
                            }
                            if(DashboardWidgets.decode(id)!=null)IconButton(onClick={editWidgetId=id;widgetEditor=true},modifier=Modifier.size(36.dp)){Icon(Icons.Filled.Edit,"Edit widget",tint=mint)}
                            Box(Modifier.size(32.dp).pointerInput(id){
                                var distance=0f
                                detectDragGesturesAfterLongPress(onDragStart={distance=0f},onDragCancel={distance=0f},onDragEnd={distance=0f}){change,drag->
                                    change.consume();distance+=drag.y
                                    val threshold=42.dp.toPx()
                                    if(distance>threshold){selected=HomeDashboard.move(selected,id,1);distance=0f}
                                    else if(distance< -threshold){selected=HomeDashboard.move(selected,id,-1);distance=0f}
                                }
                            },contentAlignment=Alignment.Center){Icon(Icons.Filled.DragHandle,"Drag to reorder",tint=muted)}
                            IconButton(onClick={selected=HomeDashboard.move(visible,id,-1)},enabled=visible.indexOf(id)>0,modifier=Modifier.size(32.dp)){
                                Icon(Icons.Filled.KeyboardArrowUp,"Move ${option.title} up",tint=if(visible.indexOf(id)>0)mint else muted)
                            }
                            IconButton(onClick={selected=HomeDashboard.move(visible,id,1)},enabled=visible.indexOf(id)<visible.lastIndex,modifier=Modifier.size(32.dp)){
                                Icon(Icons.Filled.KeyboardArrowDown,"Move ${option.title} down",tint=if(visible.indexOf(id)<visible.lastIndex)mint else muted)
                            }
                        }
                        HorizontalDivider(color=UiPalette.outline.copy(alpha=.07f))
                    }
                } else {
                    val available=options.filter{it.id !in selected&&(search.isBlank()||it.title.contains(search,true)||it.subtitle.contains(search,true))}
                    if(available.isEmpty())item{Text("No additional matching cards.",color=muted,fontSize=12.sp)}
                    items(available,key={"available-"+it.id}){option->
                        Row(Modifier.fillMaxWidth().clickable{selected=(selected+option.id).distinct()},verticalAlignment=Alignment.CenterVertically){
                            Checkbox(checked=false,onCheckedChange={selected=(selected+option.id).distinct()})
                            Column(Modifier.weight(1f)){
                                Text(option.title,fontWeight=FontWeight.Medium,fontSize=13.sp)
                                Text(option.subtitle+(if(ScreenLayouts.compactMetric(screen,option.id)!=null)" · Compact eligible" else ""),color=muted,fontSize=11.sp)
                            }
                        }
                        HorizontalDivider(color=UiPalette.outline.copy(alpha=.07f))
                    }
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(onClick={selected=ScreenLayouts.defaults(screen);compactSelection=true;adding=false}){Text("Restore defaults")}
                TextButton(onClick={selected=visible.filter{it in required};adding=true}){Text("Clear optional")}
            }
        }
    },confirmButton={TextButton(onClick={onSave(ScreenLayouts.normalize(screen,selected,categories,definitions),compactSelection)}){Text("Save layout")}},dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}})
    if(widgetGallery)AlertDialog(onDismissRequest={widgetGallery=false},title={Text("Widget & chart gallery")},text={
        val templates=remember{DashboardWidgets.templates()}
        LazyColumn(Modifier.heightIn(max=440.dp),verticalArrangement=Arrangement.spacedBy(UiPalette.space(6,3))){
            items(templates,key={it.instance}){spec->
                Row(Modifier.fillMaxWidth().clickable{
                    selected=selected+DashboardWidgets.encode(spec.copy(instance=java.util.UUID.randomUUID().toString()))
                    widgetGallery=false;adding=false
                }.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(spec.label(accounts),fontWeight=FontWeight.Medium)
                        Text(spec.style.label+" · "+spec.size.label,fontSize=11.sp,color=muted)
                    }
                    Text("+ Add",color=mint,fontSize=12.sp)
                }
                HorizontalDivider()
            }
        }
    },confirmButton={TextButton(onClick={widgetGallery=false}){Text("Close")}})
    if(widgetEditor)CustomWidgetEditor(editWidgetId?.let(DashboardWidgets::decode),accounts,categories,{widgetEditor=false}){spec->
        val encoded=DashboardWidgets.encode(spec)
        selected=if(editWidgetId==null)selected+encoded else selected.map{if(it==editWidgetId)encoded else it}
        widgetEditor=false;adding=false
    }
    if(presetDialog)AlertDialog(onDismissRequest={presetDialog=false},title={Text("Layout presets")},text={
        Column(Modifier.heightIn(max=400.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
            Field("Preset name",presetName){presetName=it.take(60)}
            OutlinedButton(enabled=presetName.trim().isNotBlank()&&presetKey!=null,onClick={
                val name=presetName.trim()
                presets=(presets.filterNot{it.name.equals(name,true)}+DashboardWidgets.Preset(name,selected,compactSelection)).takeLast(10)
                prefs.edit().putString(requireNotNull(presetKey),DashboardWidgets.encodePresets(presets)).apply();presetName=""
            }){Text("Save current layout")}
            presets.forEach{p->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(p.name,Modifier.weight(1f))
                    TextButton(onClick={selected=ScreenLayouts.normalize(screen,p.ids,categories,definitions);compactSelection=p.compact;presetDialog=false;adding=false}){Text("Load")}
                    TextButton(onClick={presets=presets.filterNot{it.name==p.name};presetKey?.let{prefs.edit().putString(it,DashboardWidgets.encodePresets(presets)).apply()}}){Text("Delete")}
                }
            }
            Text("Load a preset, then Save layout to apply it.",color=muted,fontSize=11.sp)
        }
    },confirmButton={TextButton(onClick={presetDialog=false}){Text("Done")}})
}

/** Per-dashboard immutable metrics; account and month selection are resolved once by the parent. */
internal data class HomeCardData(
    val month:YearMonth,val rows:List<Transaction>,val householdRows:List<Transaction>,val data:BudgetData,
    val summary:MonthlySummary,val prior:MonthlySummary,val cardSummary:MonthlySummary,
    val portfolio:PortfolioPresentation.Overview,val balances:Map<String,Long>,
    val spending:List<SpendingByAccount.Row>,val usd:Double?,val inr:Double?,
    val defaultCardLimit:Long
)

@Composable
private fun MetricValue(value:String,subtitle:String?=null,color:Color=UiPalette.text){
    Text(value,fontSize=27.sp,fontFamily=FontFamily.Monospace,color=color,fontWeight=FontWeight.Medium)
    if(subtitle!=null)Text(subtitle,color=muted,fontSize=11.sp)
}
@Composable
private fun AmountRow(label:String,value:String,color:Color=UiPalette.text){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
        Text(label,Modifier.weight(1f),fontSize=13.sp,color=muted)
        Text(value,fontFamily=FontFamily.Monospace,fontSize=13.sp,color=color)
    }
}
@Composable
private fun BarRows(values:List<Pair<String,Long>>,empty:String="No posted data for this period."){
    if(values.isEmpty()){Text(empty,color=muted,fontSize=12.sp);return}
    val max=values.maxOf{ kotlin.math.abs(it.second.toDouble()) }.coerceAtLeast(1.0)
    values.forEach{(label,amount)->
        AmountRow(label,cad(amount),if(amount<0)mint else UiPalette.text)
        LinearProgressIndicator(progress={(kotlin.math.abs(amount.toDouble())/max).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(4.dp),color=if(amount<0)UiPalette.secondary else mint,trackColor=UiPalette.track)
    }
}
@Composable
private fun RateNotice(missing:Int){if(missing>0)Text("$missing foreign-currency entries excluded from CAD totals.",color=UiPalette.warning,fontSize=11.sp)}

private data class CompactValue(val amount:String,val detail:String,val tone:Color=UiPalette.text,val warning:String?=null)

private fun compactValue(id:String,c:HomeCardData):CompactValue{
    val month=c.month.toString()
    val missing=c.summary.unconverted.takeIf{it>0}?.let{"$it unconverted"}
    val portfolioWarning=if(c.portfolio.missingRates)"Missing FX rate" else null
    val plan=c.data.planning.plans.firstOrNull{it.month==month}
    fun valued(value:Long,description:String,color:Color=UiPalette.text,warning:String?=missing)=
        CompactValue(cad(value),description,color,warning)
    return when(id){
        "net_worth"->valued(c.portfolio.assets-c.portfolio.liabilities,"Current · CAD",mint,portfolioWarning)
        "card_budget"->{
            val limit=plan?.cardLimit?:c.defaultCardLimit
            valued(c.cardSummary.expenses,if(limit>0)"${cad(limit-c.cardSummary.expenses)} remaining" else "Posted · $month",
                if(limit>0&&c.cardSummary.expenses>limit)rose else mint,c.cardSummary.unconverted.takeIf{it>0}?.let{"$it unconverted"})
        }
        "income"->valued(c.summary.income,month,mint)
        "expenses"->valued(c.summary.expenses,month)
        "savings"->valued(c.summary.savings,month,if(c.summary.savings>=0)mint else rose)
        "savings_rate"->CompactValue(if(c.summary.income>0)pct(c.summary.savings.toDouble()/c.summary.income*100)else "—",
            if(c.summary.income>0)month else "No posted income",if(c.summary.savings>=0)mint else rose,missing)
        "household_budget"->{
            val prior=c.data.planning.plans.firstOrNull{it.month==c.month.minusMonths(1).toString()}
            val rollover=if(plan?.rollover==true&&prior!=null&&prior.householdLimit>0&&c.prior.unconverted==0)
                (prior.householdLimit-c.prior.expenses.coerceAtLeast(0)).coerceAtLeast(0) else 0L
            val limit=plan?.householdLimit?:0L
            if(limit>0)valued(limit+rollover-c.summary.expenses,"Remaining · $month",if(limit+rollover>=c.summary.expenses)mint else rose)
            else CompactValue("Set limit","Monthly household budget",warning=missing)
        }
        "assets_debt"->valued(c.portfolio.assets,"Debt: ${cad(c.portfolio.liabilities)}",mint,portfolioWarning)
        "liquid_balances"->{
            val cash=c.portfolio.accounts.filter{it.account.type in setOf("CHEQUING","SAVINGS","CASH")}
            val amounts=cash.map{Money.cad(c.balances[it.account.id]?:it.account.balanceMinor,it.account.currency,c.usd,c.inr)}
            valued(amounts.filterNotNull().sum(),"Cash & savings",mint,if(amounts.any{it==null})"Missing FX rate" else null)
        }
        "investments"->valued(c.portfolio.allocation.firstOrNull{it.label=="Investments"}?.value?:0L,"Current value",mint,portfolioWarning)
        "card_balances","mortgage_debt"->{
            val type=if(id=="card_balances")"CREDIT_CARD" else "MORTGAGE"
            val selected=c.data.accounts.filter{!it.archived&&it.type==type}
            val amounts=selected.map{Money.cad(c.balances[it.id]?:it.balanceMinor,it.currency,c.usd,c.inr)}
            valued(amounts.filterNotNull().sum(),"Owing · ${selected.size} accounts",rose,if(amounts.any{it==null})"Missing FX rate" else null)
        }
        "bills"->{
            val bills=c.data.planning.bills.flatMap{b->FinancePlanning.dueDates(b,c.month.atEndOfMonth(),c.month.atDay(1)).map{b to it}}
                .filter{(bill,day)->bill.lastPaidDue.isBlank()||day>LocalDate.parse(bill.lastPaidDue)}
            val amounts=bills.map{(bill,_)->Money.cad(bill.amount,bill.currency,c.usd,c.inr)}
            valued(amounts.filterNotNull().sum(),"${bills.size} unconfirmed · $month",warning=if(amounts.any{it==null})"Missing FX rate" else null)
        }
        "activity_review"->CompactValue(c.rows.count{it.status=="REVIEW"||it.status=="DUPLICATE_REVIEW"}.toString(),
            "${c.rows.count{it.status=="POSTED"}} posted · needs review",warning=null)
        "refunds"->{
            val expenses=c.householdRows.filter{it.status=="POSTED"&&it.kind in setOf("PURCHASE","FEE","REFUND")}
            val refunds=expenses.filter{it.kind=="REFUND"}.mapNotNull{Money.cad(it.amountMinor,it.currency,c.usd,c.inr)}.sum()
            valued(refunds,"Refunds · $month",mint,if(expenses.any{Money.cad(it.amountMinor,it.currency,c.usd,c.inr)==null})"Missing FX rate" else null)
        }
        "spending_pace"->{
            val today=LocalDate.now()
            val days=if(c.month==YearMonth.from(today))today.dayOfMonth else c.month.lengthOfMonth()
            valued(c.summary.expenses/days,"Net expenses / day")
        }
        else->error("Not a compact metric: $id")
    }
}

@Composable
internal fun CompactMetricPair(screen:String,ids:List<String>,c:HomeCardData,householdLabel:Boolean=false,onOpen:(String)->Unit){
    val metrics=ids.filter{DashboardWidgets.decode(it)!=null||ScreenLayouts.compactMetric(screen,it)!=null}
    @Composable fun Tile(raw:String,modifier:Modifier){
        val spec=DashboardWidgets.decode(raw)
        if(spec!=null){CustomWidgetTile(spec,c,modifier){onOpen(raw)};return}
        val id=ScreenLayouts.compactMetric(screen,raw)?:return
        val value=compactValue(id,c)
        val title=HomeDashboard.options.first{it.id==id}.title
        Surface(onClick={onOpen(id)},modifier=modifier,shape=RoundedCornerShape(16.dp),color=UiPalette.panel,
            border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.08f))){
            BoxWithConstraints(Modifier.padding(10.dp)){
                val scale=LocalDensity.current.fontScale
                // Size the monetary text to the actual content width, not the device's display width.
                val amountSize=((maxWidth.value-2f)/((value.amount.length.coerceAtLeast(1))*0.64f*scale)).coerceIn(12f,21f)
                Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Text(title,color=UiPalette.secondary,fontSize=12.sp,fontWeight=FontWeight.Medium)
                    Text(value.amount,color=value.tone,fontFamily=FontFamily.Monospace,fontWeight=FontWeight.SemiBold,fontSize=amountSize.sp)
                    Text((if(householdLabel)"Household · " else "")+value.detail,color=muted,fontSize=10.sp)
                    value.warning?.let{Text(it,color=UiPalette.warning,fontSize=10.sp)}
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()){
        // Two columns on normal phones (including smaller display-size settings).
        // Preserve readable one-column tiles for truly narrow widths or large accessibility fonts.
        if(metrics.size==2&&maxWidth>=260.dp&&LocalDensity.current.fontScale<=1.4f){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                metrics.forEach{metric->Tile(metric,Modifier.weight(1f).heightIn(min=UiPalette.space(112,82)))}
            }
        }else Column(verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
            metrics.forEach{metric->Tile(metric,Modifier.fillMaxWidth())}
        }
    }
}

@Composable
internal fun ExtraHomeCard(id:String,c:HomeCardData,onTransaction:(Transaction)->Unit,onAccount:(FinancialAccount)->Unit,onBudget:()->Unit,onPortfolio:()->Unit,householdLabel:Boolean=false,showBudgetLink:Boolean=true,showPortfolioLink:Boolean=true){
    val title=HomeDashboard.options.firstOrNull{it.id==id}?.title ?: return
    val posted=c.householdRows.filter{it.status=="POSTED"}
    val expenses=posted.filter{it.kind in setOf("PURCHASE","FEE","REFUND")}
    fun convert(tx:Transaction)=Money.cad(tx.amountMinor,tx.currency,c.usd,c.inr)
    fun spend(tx:Transaction)=convert(tx)?.let{if(tx.kind=="REFUND")-it else it}
    val plan=c.data.planning.plans.firstOrNull{it.month==c.month.toString()}
    val income=c.summary.income
    val net=c.summary.expenses
    val today=LocalDate.now()
    if(id=="account_spending"){
        AccountSpendingPanel(c.spending,(if(householdLabel)"Household · " else "")+c.month.toString(),onTransaction);return
    }
    FinanceCard(title){
        if(householdLabel)Text("Household-wide metric",color=muted,fontSize=10.sp)
        when(id){
            "net_worth"->{MetricValue(cad(c.portfolio.assets-c.portfolio.liabilities),"Current net worth");AmountRow("Assets",cad(c.portfolio.assets),mint);AmountRow("Debt",cad(c.portfolio.liabilities),rose)
                if(c.portfolio.missingRates)Text("Some balances excluded: missing FX rate.",color=muted,fontSize=11.sp)}
            "card_budget"->{
                val limit=plan?.cardLimit?:c.defaultCardLimit
                MetricValue(cad(c.cardSummary.expenses),"Posted net credit-card spending")
                if(limit>0){AmountRow("Limit",cad(limit));AmountRow("Remaining",cad(limit-c.cardSummary.expenses),if(c.cardSummary.expenses>limit)rose else mint)
                    LinearProgressIndicator(progress={(c.cardSummary.expenses.toDouble()/limit).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())}
                else Text("Card limit not set.",color=muted)
                RateNotice(c.cardSummary.unconverted);if(showBudgetLink)TextButton(onClick=onBudget){Text("Open budget")}
            }
            "weekly_trend"->{
                val values=(0 until (c.month.lengthOfMonth()+6)/7).map{week->expenses.filter{it.kind!="REFUND"&&(StatementDates.localDay(it.occurredAt).dayOfMonth-1)/7==week}.mapNotNull(::convert).sum()}
                MetricValue(cad(values.sum()),"Gross weekly purchases and fees")
                if(values.any{it>0})SpendingTrendLine(values) else Text("No posted purchases or fees.",color=muted)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){values.indices.forEach{Text("W"+(it+1),fontSize=10.sp,color=muted)}}
                RateNotice(expenses.count{convert(it)==null})
            }
            "income"->{MetricValue(cad(income),c.month.toString(),mint);RateNotice(c.summary.unconverted)}
            "expenses"->{MetricValue(cad(net),c.month.toString());RateNotice(c.summary.unconverted)}
            "savings"->{MetricValue(cad(c.summary.savings),c.month.toString(),if(c.summary.savings>=0)mint else rose);RateNotice(c.summary.unconverted)}
            "savings_rate"->{
                MetricValue(if(income>0)pct(c.summary.savings.toDouble()/income*100) else "—","Income minus expenses, divided by income")
                RateNotice(c.summary.unconverted)
            }
            "household_budget"->{
                val priorPlan=c.data.planning.plans.firstOrNull{it.month==c.month.minusMonths(1).toString()}
                val rollover=if(plan?.rollover==true&&priorPlan!=null&&priorPlan.householdLimit>0&&c.prior.unconverted==0)
                    (priorPlan.householdLimit-c.prior.expenses.coerceAtLeast(0)).coerceAtLeast(0) else 0L
                val limit=plan?.householdLimit?:0L
                if(limit>0){val total=limit+rollover;MetricValue(cad(total-net),"Remaining of "+cad(total),if(total>=net)mint else rose)
                    LinearProgressIndicator(progress={(net.toDouble()/total).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                }else Text("Monthly household limit not set.",color=muted)
                RateNotice(c.summary.unconverted);if(showBudgetLink)TextButton(onClick=onBudget){Text("Open budget")}
            }
            "cash_flow"->{BarRows(listOf("Income" to income,"Expenses" to net));AmountRow("Net savings",cad(c.summary.savings),if(c.summary.savings>=0)mint else rose);RateNotice(c.summary.unconverted)}
            "category_spending"->{BarRows(c.summary.categories.toList().filter{it.second!=0L}.sortedByDescending{it.second}.take(10));RateNotice(c.summary.unconverted)}
            "merchant_spending"->{
                val totals=expenses.groupBy{CategoryEngine.normalize(it.merchant)}.values.mapNotNull{group->
                    val values=group.mapNotNull(::spend);if(values.isEmpty())null else group.first().merchant to values.sum()
                }.filter{it.second!=0L}.sortedByDescending{it.second}.take(8)
                BarRows(totals);RateNotice(expenses.count{convert(it)==null})
            }
            "daily_trend"->{
                val days=if(c.month==YearMonth.from(today))today.dayOfMonth else c.month.lengthOfMonth()
                val byDay=expenses.groupBy{StatementDates.localDay(it.occurredAt).dayOfMonth}
                val values=(1..days).map{day->byDay[day].orEmpty().mapNotNull(::spend).sum()}
                MetricValue(cad(values.sum()),"Daily net expenses · ${c.month}")
                if(values.size>=2&&values.any{it!=0L}){
                    MiniLedgerLine(values,mint,Modifier.fillMaxWidth().height(70.dp))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Day 1",color=muted,fontSize=10.sp);Text("Day $days",color=muted,fontSize=10.sp)}
                }else Text("Not enough posted expense data for a trend.",color=muted,fontSize=11.sp)
                RateNotice(expenses.count{convert(it)==null})
            }
            "monthly_comparison"->{Text("${c.month} vs ${c.month.minusMonths(1)}",color=muted,fontSize=11.sp);AmountRow("Income",delta(income-c.prior.income));AmountRow("Expenses",delta(net-c.prior.expenses));AmountRow("Savings",delta(c.summary.savings-c.prior.savings));RateNotice(c.summary.unconverted+c.prior.unconverted)}
            "largest_expenses"->{
                val top=expenses.filter{it.kind!="REFUND"}.mapNotNull{tx->convert(tx)?.let{tx to it}}.sortedByDescending{it.second}.take(5)
                if(top.isEmpty())Text("No posted purchases or fees.",color=muted,fontSize=12.sp)
                top.forEach{(tx,amount)->Column(Modifier.fillMaxWidth().clickable{onTransaction(tx)}.padding(vertical=4.dp)){AmountRow(tx.merchant,cad(amount));Text(StatementDates.localDay(tx.occurredAt).toString(),color=muted,fontSize=10.sp)}}
                RateNotice(expenses.count{convert(it)==null})
            }
            "assets_debt"->{AmountRow("Assets",cad(c.portfolio.assets),mint);AmountRow("Debt",cad(c.portfolio.liabilities),rose);AmountRow("Net worth",cad(c.portfolio.assets-c.portfolio.liabilities));if(c.portfolio.missingRates)Text("Some balances excluded: missing FX rate.",color=muted,fontSize=11.sp)}
            "liquid_balances"->{
                val cash=c.portfolio.accounts.filter{it.account.type in setOf("CHEQUING","SAVINGS","CASH")}
                val converted=cash.map{Money.cad(c.balances[it.account.id]?:it.account.balanceMinor,it.account.currency,c.usd,c.inr)}
                MetricValue(cad(converted.filterNotNull().sum()),"Current cash, chequing and savings")
                cash.take(8).forEach{v->AmountRow(v.account.name,moneyForCurrency(c.balances[v.account.id]?:v.account.balanceMinor,v.account.currency))}
                RateNotice(converted.count{it==null})
            }
            "investments"->{
                val value=c.portfolio.allocation.firstOrNull{it.label=="Investments"}?.value?:0L
                MetricValue(cad(value),"Current reported values and confirmed cash movements")
                c.portfolio.accounts.filter{it.account.type=="INVESTMENT"}.forEach{v->AmountRow(v.account.name,moneyForCurrency(v.value,v.currency))}
                if(c.portfolio.missingRates)Text("Some portfolio amounts may be excluded from CAD totals.",color=muted,fontSize=11.sp)
                if(showPortfolioLink)TextButton(onClick=onPortfolio){Text("Open Portfolio")}
            }
            "investment_funding"->{
                val tracked=c.data.accounts.filter{it.valueTracked&&InvestmentTracking.validAccount(it)}
                if(tracked.isEmpty())Text("Enable total-value tracking in an investment account.",color=muted,fontSize=12.sp)
                tracked.forEach{a->
                    val s=InvestmentTracking.summarize(a,c.data.transactions)
                    Text(a.name,fontWeight=FontWeight.Medium,fontSize=13.sp)
                    AmountRow("Net contributed",moneyForCurrency(s.netContributions,a.currency))
                    AmountRow("Estimated gain / loss",moneyForCurrency(s.gain,a.currency),if(s.gain>=0)mint else rose)
                }
                if(showPortfolioLink)TextButton(onClick=onPortfolio){Text("Open Portfolio")}
            }
            "account_balances","card_balances"->{
                val list=c.portfolio.accounts.filter{!it.account.archived&&(id!="card_balances"||it.account.type=="CREDIT_CARD")}
                if(list.isEmpty())Text("No matching accounts yet.",color=muted,fontSize=12.sp)
                list.forEach{v->Column(Modifier.fillMaxWidth().clickable{onAccount(v.account)}.padding(vertical=3.dp)){
                    AmountRow(v.account.name,moneyForCurrency(v.value,v.currency),if(v.account.isLiability)rose else UiPalette.text)
                    if(v.partial)Text("Partial · missing FX rate",color=muted,fontSize=10.sp)
                }}
            }
            "bills"->{
                val bills=c.data.planning.bills.flatMap{b->FinancePlanning.dueDates(b,c.month.atEndOfMonth(),c.month.atDay(1)).map{b to it}}
                    .filter{(bill,day)->bill.lastPaidDue.isBlank()||day>LocalDate.parse(bill.lastPaidDue)}.sortedBy{it.second}
                val conversions=bills.map{(b,_)->Money.cad(b.amount,b.currency,c.usd,c.inr)}
                MetricValue(cad(conversions.filterNotNull().sum()),"Unconfirmed bills · ${c.month}")
                bills.take(6).forEach{(bill,day)->AmountRow(bill.name+" · "+day.dayOfMonth,moneyForCurrency(bill.amount,bill.currency))}
                RateNotice(conversions.count{it==null})
            }
            "goals"->{
                if(c.data.planning.goals.isEmpty())Text("No savings goals yet.",color=muted,fontSize=12.sp)
                c.data.planning.goals.take(6).forEach{goal->
                    val saved=FinancePlanning.goalSaved(goal,c.data.accounts,c.balances,c.usd,c.inr)
                    AmountRow(goal.name,if(saved==null)"—" else cad(saved)+" / "+cad(goal.target))
                    if(saved!=null&&goal.target>0)LinearProgressIndicator(progress={(saved.toDouble()/goal.target).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(4.dp))
                }
            }
            "recurring"->{
                val list=BudgetAnalytics.recurring(InvestmentTracking.householdRows(c.data.transactions,c.data.accounts)).take(6)
                if(list.isEmpty())Text("No repeated merchants detected yet.",color=muted,fontSize=12.sp)
                list.forEach{m->AmountRow(m.merchant,moneyForCurrency(m.averageMinor,m.currency));Text("${m.count} payments · ${m.months} months",fontSize=10.sp,color=muted)}
            }
            "worth_history"->{
                val history=c.data.planning.worth.sortedBy{it.day}.takeLast(30)
                if(history.size>=2){
                    MetricValue(cad(history.last().netWorth),"Change "+delta(history.last().netWorth-history.first().netWorth))
                    MiniLedgerLine(history.map{it.netWorth},mint,Modifier.fillMaxWidth().height(64.dp))
                    Text("${history.first().day} to ${history.last().day}",color=muted,fontSize=11.sp)
                }else Text("Save at least two daily snapshots in Portfolio to see a real trend.",color=muted,fontSize=12.sp)
                if(showPortfolioLink)TextButton(onClick=onPortfolio){Text("Open Portfolio")}
            }
            "activity_review"->{AmountRow("Posted",c.rows.count{it.status=="POSTED"}.toString());AmountRow("Pending",c.rows.count{it.status=="PENDING"}.toString());AmountRow("Review",c.rows.count{it.status=="REVIEW"}.toString());AmountRow("Possible duplicates",c.rows.count{it.status=="DUPLICATE_REVIEW"}.toString())}
            "refunds"->{
                val gross=expenses.filter{it.kind!="REFUND"}.mapNotNull(::convert).sum()
                val refunds=expenses.filter{it.kind=="REFUND"}.mapNotNull(::convert).sum()
                AmountRow("Purchases and fees",cad(gross));AmountRow("Refunds",cad(refunds),mint);AmountRow("Net expenses",cad(gross-refunds));RateNotice(expenses.count{convert(it)==null})
            }
            "income_sources"->{
                val entries=posted.filter{it.kind=="INCOME"}
                BarRows(entries.groupBy{CategoryEngine.normalize(it.merchant)}.values.mapNotNull{group->
                    val values=group.mapNotNull(::convert);if(values.isEmpty())null else group.first().merchant to values.sum()
                }.sortedByDescending{it.second}.take(8));RateNotice(entries.count{convert(it)==null})
            }
            "category_limits"->{
                val limits=c.data.categories.map{cat->cat.name to (c.data.planning.limits.firstOrNull{it.month==c.month.toString()&&it.category==cat.name}?.amount?:cat.monthlyBudgetMinor)}
                    .filter{it.second>0}.sortedByDescending{it.second}
                if(limits.isEmpty())Text("No category limits set.",color=muted,fontSize=12.sp)
                limits.take(8).forEach{(name,limit)->
                    val actual=c.summary.categories[name]?:0L
                    AmountRow(name,cad(actual)+" / "+cad(limit),if(actual>limit)rose else UiPalette.text)
                    LinearProgressIndicator(progress={(actual.toDouble()/limit).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(4.dp),color=if(actual>limit)rose else mint)
                }
                if(showBudgetLink)TextButton(onClick=onBudget){Text("Open budget")}
            }
            "budget_groups"->{
                var groupScope by remember { mutableStateOf(BudgetScope.HOUSEHOLD) }
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    BudgetScope.entries.forEach{option->FilterChip(selected=groupScope==option,onClick={groupScope=option},label={Text(option.label)})}
                }
                val groupSummary=if(groupScope==BudgetScope.HOUSEHOLD)c.summary else c.cardSummary
                val groups=BudgetGroups.calculate(groupSummary,c.data.categories,c.data.planning.groupLimits,c.month.toString(),groupScope,c.data.planning.groupDefinitions,c.data.planning.limits)
                groups.forEach{group->
                    val limit=group.limit
                    AmountRow(group.group.label,if(limit==null)cad(group.spent) else cad(group.spent)+" / "+cad(limit),
                        if(limit!=null&&group.spent>limit)rose else UiPalette.text)
                    if(limit!=null&&limit>0)LinearProgressIndicator(progress={(group.spent.toDouble()/limit).toFloat().coerceIn(0f,1f)},
                        modifier=Modifier.fillMaxWidth().height(4.dp),color=if(group.spent>limit)rose else mint)
                }
                RateNotice(groupSummary.unconverted)
                if(showBudgetLink)TextButton(onClick=onBudget){Text("Manage budget groups")}
            }
            "safe_spend","future_income","monthly_reserves","zero_based"->{
                val adv=c.data.advanced
                val actual=BudgetAnalytics.summarize(c.rows.filter{StatementDates.localDay(it.occurredAt)<=today},c.usd,c.inr,c.data.planning.splits,c.data.accounts)
                val f=AdvancedPlanning.forecast(c.month,today,actual,plan,c.data.planning.bills,adv.incomeSchedule,adv.payAllocation,adv.monthlyReserve,c.usd,c.inr)
                when(id){
                    "safe_spend"->{MetricValue(f.safeToSpend?.let{cad(it.coerceAtLeast(0))}?:"Set plan","Forecast only",if((f.safeToSpend?:0)<0)rose else mint)
                        AmountRow("Unconfirmed bills",cad(f.billsRemaining));AmountRow("Reserves",cad(f.reserve))}
                    "future_income"->{MetricValue(cad(f.futureIncome),"Expected remaining income");f.cashEvents.filter{it.signed>0}.take(5).forEach{AmountRow(it.name+" · "+it.date.dayOfMonth,cad(it.signed))}}
                    "monthly_reserves"->{MetricValue(cad(f.funded)+" / "+cad(f.reserve),"Funded / reserved");adv.monthlyReserve.filter{it.month==c.month.toString()}.forEach{AmountRow(it.name,cad(it.funded)+" / "+cad(it.amount))}}
                    else->MetricValue(f.zeroBasedRemainder?.let(::cad)?:"Set plan","Unassigned planned funds",if((f.zeroBasedRemainder?:0)<0)rose else mint)
                }
                RateNotice(f.excluded);if(showBudgetLink)TextButton(onClick=onBudget){Text("Open cash-flow plan")}
            }
            "mortgage_debt"->{
                val debts=c.data.accounts.filter{it.type=="MORTGAGE"&&!it.archived}
                if(debts.isEmpty())Text("Add a mortgage account.",color=muted)
                debts.forEach{a->AmountRow(a.name,moneyForCurrency(c.balances[a.id]?:a.balanceMinor,a.currency),rose)}
                if(showPortfolioLink)TextButton(onClick=onPortfolio){Text("Open Portfolio")}
            }
            "registered_room"->{
                val plans=c.data.advanced.registeredPlan.filter{it.year==c.month.year}
                if(plans.isEmpty())Text("No registered-account plan for ${c.month.year}.",color=muted)
                plans.forEach{AmountRow(it.owner+" · "+it.type,cad(AdvancedPlanning.roomRemaining(it)),if(AdvancedPlanning.roomRemaining(it)<0)rose else mint)}
                if(showPortfolioLink)TextButton(onClick=onPortfolio){Text("Manage registered plans")}
            }
            "allocation_targets"->{
                val a=AdvancedPlanning.allocation(c.data.accounts,c.data.holdings,c.balances,c.data.advanced.allocationTarget,c.usd,c.inr)
                if(a==null)Text("Set missing conversion rates.",color=muted)
                else a.forEach{g->AmountRow(g.group,pct(g.percent)+(g.targetBps?.let{" / "+pct(it/100.0)}?:""))
                    LinearProgressIndicator(progress={(g.percent/100).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(4.dp))}
                if(showPortfolioLink)TextButton(onClick=onPortfolio){Text("Manage asset targets")}
            }
            "wealth_milestone"->{
                val scenario=c.data.advanced.wealthScenario.firstOrNull()
                val projected=scenario?.let{AdvancedPlanning.project(it)}
                if(projected==null||scenario==null)Text("Create a wealth scenario.",color=muted)
                else {MetricValue(cad(projected.nominal),"Illustrative result · "+scenario.years+" years")
                    AmountRow("Today's dollars",cad(projected.real))
                    AmountRow("Milestone",projected.milestoneMonth?.let{"${it/12} yr ${it%12} mo"}?:"—")}
                if(showPortfolioLink)TextButton(onClick=onPortfolio){Text("Open wealth projection")}
            }
            "spending_pace"->{
                val days=if(c.month==YearMonth.from(today))today.dayOfMonth else c.month.lengthOfMonth()
                MetricValue(cad(net/days),"Average net expenses per day")
                if(c.month==YearMonth.from(today))AmountRow("Projected month total",cad(BudgetAnalytics.spendingProjection(net,today)))
                RateNotice(c.summary.unconverted)
            }
        }
    }
}

@Composable
internal fun EmptyScreenLayout(onEdit:()->Unit){
    FinanceCard("No cards selected"){
        Text("Choose the cards you want to see.",color=muted)
        TextButton(onClick=onEdit){Text("Choose cards")}
    }
}

@Composable
internal fun BudgetCategoryTile(category:Category,spent:Long,plan:MonthlyCategoryLimit?,selected:Boolean,onOpen:(()->Unit)?,onEdit:()->Unit,modifier:Modifier=Modifier.fillMaxWidth(),compact:Boolean=false){
    val limit=plan?.amount?:category.monthlyBudgetMinor
    if(compact){
        Surface(modifier=modifier.then(if(onOpen!=null)Modifier.clickable(onClick=onOpen)else Modifier),color=UiPalette.panel,
            shape=RoundedCornerShape(13.dp),border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.08f))){
            Column(Modifier.padding(UiPalette.space(11,8)),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Text(category.name+(if(plan?.fixed==true)" · Fixed" else "")+(if(selected)" ✓" else ""),fontSize=12.sp,fontWeight=FontWeight.SemiBold,color=mint,maxLines=2)
                Text(cad(spent),fontSize=18.sp,fontFamily=FontFamily.Monospace,fontWeight=FontWeight.SemiBold)
                Text(if(limit>0)"of "+cad(limit) else "No limit",fontSize=10.sp,color=muted)
                if(limit>0){
                    LinearProgressIndicator(progress={(spent.toDouble()/limit).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(4.dp),color=if(spent>limit)rose else mint)
                    Text(if(limit>=spent)cad(limit-spent)+" left" else cad(spent-limit)+" over",fontSize=10.sp,color=if(limit>=spent)muted else rose)
                }
                TextButton(onClick=onEdit,contentPadding=PaddingValues(horizontal=3.dp,vertical=0.dp),modifier=Modifier.heightIn(min=32.dp)){Text(if(limit>0)"Edit limit" else "Set budget",fontSize=11.sp)}
            }
        }
        return
    }
    FinanceCard(category.name+(if(plan?.fixed==true)" · Fixed" else "")+(if(selected)"  ✓" else "")){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f).then(if(onOpen!=null)Modifier.clickable(onClick=onOpen)else Modifier)){
                Text(if(limit>0)cad(spent)+" of "+cad(limit) else cad(spent)+" spent",style=MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick=onEdit){Text(if(limit>0)"Edit limit" else "Set budget")}
        }
        if(limit>0){
            LinearProgressIndicator(progress={(spent.toDouble()/limit).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
            val remaining=limit-spent
            Text(if(remaining>=0)cad(remaining)+" remaining" else cad(kotlin.math.abs(remaining))+" over budget",color=if(remaining>=0)muted else rose,fontSize=12.sp)
        }
        if(onOpen!=null)TextButton(onClick=onOpen){Text("View category activity")}
    }
}


@Composable internal fun BudgetCategoryRow(categories:List<Category>,summary:MonthlySummary,plans:List<MonthlyCategoryLimit>,
    month:YearMonth,selected:String?,onOpen:(Category)->Unit,onEdit:(Category)->Unit){
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val two=maxWidth>=260.dp&&LocalDensity.current.fontScale<=1.4f
        @Composable fun Tile(category:Category,modifier:Modifier){
            BudgetCategoryTile(category,summary.categories[category.name]?:0L,plans.firstOrNull{it.month==month.toString()&&it.category==category.name},
                selected==category.name,{onOpen(category)},{onEdit(category)},modifier,compact=true)
        }
        if(two)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp)){
            categories.forEach{Tile(it,Modifier.weight(1f))}
            if(categories.size==1)Spacer(Modifier.weight(1f))
        }else Column(verticalArrangement=Arrangement.spacedBy(6.dp)){categories.forEach{Tile(it,Modifier.fillMaxWidth())}}
    }
}
