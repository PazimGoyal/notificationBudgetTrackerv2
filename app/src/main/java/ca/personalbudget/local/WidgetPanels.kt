package ca.personalbudget.local

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import kotlin.math.abs
import kotlin.math.floor

internal typealias WidgetSpec = DashboardWidgets.Spec
private fun resultFor(spec:WidgetSpec,c:HomeCardData)=DashboardWidgets.calculate(spec,c.month,c.data.transactions,c.data.accounts,c.balances,c.portfolio,
    c.data.planning.splits,c.usd,c.inr,c.data.categories)
private fun valueText(result:DashboardWidgets.Result,value:Long?=result.amount):String=
    if(value==null)"—" else if(result.count)value.toString() else moneyForCurrency(value,result.currency)

@Composable
internal fun CustomWidgetEditor(existing:WidgetSpec?,accounts:List<FinancialAccount>,categories:List<Category>,close:()->Unit,save:(WidgetSpec)->Unit){
    val start=remember{existing?:DashboardWidgets.Spec()}
    var metric by remember{mutableStateOf(start.metric)}
    var scope by remember{mutableStateOf(start.scope)}
    var target by remember{mutableStateOf(start.target)}
    var size by remember{mutableStateOf(start.size)}
    var style by remember{mutableStateOf(start.style)}
    var title by remember{mutableStateOf(start.title)}
    val spec=start.copy(metric=metric,scope=scope,target=target,size=size,style=style,title=title.trim())
    FinanceDialog(if(existing==null)"Add custom widget" else "Edit custom widget",close,{save(spec)},DashboardWidgets.valid(spec)){
        Field("Custom title (optional)",title){title=it.take(80)}
        Choice("Metric",metric.name,DashboardWidgets.Metric.entries.map{it.name to it.label}){v->
            metric=DashboardWidgets.Metric.valueOf(v)
            if(metric==DashboardWidgets.Metric.BALANCE){style=DashboardWidgets.Style.NUMBER;if(scope==DashboardWidgets.Scope.CATEGORY){scope=DashboardWidgets.Scope.HOUSEHOLD;target=""}}
            if(!DashboardWidgets.styleAllowed(metric,scope,size,style))style=DashboardWidgets.Style.NUMBER
        }
        Choice("Scope",scope.name,DashboardWidgets.Scope.entries.filter{metric!=DashboardWidgets.Metric.BALANCE||it!=DashboardWidgets.Scope.CATEGORY}.map{it.name to it.label}){v->
            scope=DashboardWidgets.Scope.valueOf(v)
            if(!DashboardWidgets.styleAllowed(metric,scope,size,style))style=DashboardWidgets.Style.NUMBER
            target=when(scope){
                DashboardWidgets.Scope.HOUSEHOLD->""
                DashboardWidgets.Scope.ACCOUNT->accounts.firstOrNull{!it.archived}?.id.orEmpty()
                DashboardWidgets.Scope.CATEGORY->categories.firstOrNull()?.name.orEmpty()
            }
        }
        if(scope==DashboardWidgets.Scope.ACCOUNT)Choice("Account",target,accounts.filter{!it.archived||it.id==target}.map{it.id to it.name}){target=it}
        if(scope==DashboardWidgets.Scope.CATEGORY)Choice("Category",target,categories.map{it.name to it.name}){target=it}
        Choice("Size",size.name,DashboardWidgets.Size.entries.map{it.name to it.label}){v->
            size=DashboardWidgets.Size.valueOf(v);if(size==DashboardWidgets.Size.SMALL)style=DashboardWidgets.Style.NUMBER
        }
        Choice("Visualization",style.name,DashboardWidgets.Style.entries.filter{
            DashboardWidgets.styleAllowed(metric,scope,size,it)
        }.map{it.name to it.label}){style=DashboardWidgets.Style.valueOf(it)}
        Text("Each widget is independent. Charts use the selected month, unless six-month trend is selected. Review and pending counters use their actual statuses; money totals use posted activity. Balance is current.",fontSize=12.sp,color=UiPalette.muted)
    }
}

@Composable
internal fun CustomWidgetTile(spec:WidgetSpec,c:HomeCardData,modifier:Modifier=Modifier.fillMaxWidth(),onOpen:()->Unit){
    val result=remember(spec,c){resultFor(spec,c)}
    val amount=valueText(result)
    Surface(onClick=onOpen,modifier=modifier.animateContentSize(),shape=RoundedCornerShape(16.dp),color=UiPalette.panel,
        border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.10f))){
        Column(Modifier.padding(if(spec.size==DashboardWidgets.Size.SMALL)UiPalette.space(10,7) else UiPalette.space(16,10)),verticalArrangement=Arrangement.spacedBy(UiPalette.space(6,3))){
            Text(spec.label(c.data.accounts),fontSize=if(spec.size==DashboardWidgets.Size.SMALL)12.sp else 14.sp,
                color=UiPalette.secondary,fontWeight=FontWeight.Medium)
            BoxWithConstraints(Modifier.fillMaxWidth()){
                val scale=LocalDensity.current.fontScale
                val size=((maxWidth.value-2)/((amount.length.coerceAtLeast(1))*0.64f*scale))
                    .coerceIn(12f,if(spec.size==DashboardWidgets.Size.SMALL)21f else 30f)
                Text(amount,fontSize=size.sp,fontFamily=FontFamily.Monospace,fontWeight=FontWeight.SemiBold,color=UiPalette.accent)
            }
            Text(if(spec.metric==DashboardWidgets.Metric.BALANCE)"Current" else c.month.toString(),fontSize=11.sp,color=UiPalette.muted)
            if(result.unavailable)Text("Account or category unavailable. Edit this widget.",color=UiPalette.warning,fontSize=11.sp)
            if(result.excluded>0||result.historyExcluded>0)Text("Missing FX data · ${maxOf(result.excluded,result.historyExcluded)}",color=UiPalette.warning,fontSize=11.sp)
            if(spec.style!=DashboardWidgets.Style.NUMBER&&!result.unavailable)WidgetGraph(spec,result)
        }
    }
}

@Composable
private fun WidgetGraph(spec:WidgetSpec,result:DashboardWidgets.Result){
    val points=result.chartPoints
    if((points.isEmpty()||points.all{it.value==0L})&&result.segments.isEmpty()){Text("No matching activity",color=UiPalette.muted,fontSize=12.sp);return}
    var selected by remember(spec.instance,points){mutableIntStateOf(-1)}
    val height=if(spec.size==DashboardWidgets.Size.FULL)154.dp else 94.dp
    val accent=UiPalette.accent;val negative=UiPalette.danger;val neutral=UiPalette.track
    if(spec.style in setOf(DashboardWidgets.Style.CATEGORY_RANK,DashboardWidgets.Style.ACCOUNT_RANK,DashboardWidgets.Style.MERCHANT_RANK)){
        val top=result.segments.take(8)
        val max=top.maxOfOrNull{abs(it.value.toDouble())}?.coerceAtLeast(1.0)?:1.0
        if(top.isEmpty())Text("No matching groups",color=UiPalette.muted,fontSize=12.sp)
        top.forEachIndexed{i,segment->
            Column(Modifier.fillMaxWidth().clickable{selected=i},verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(segment.label,Modifier.weight(1f),fontSize=11.sp,color=UiPalette.secondary,maxLines=1)
                    Text(valueText(result,segment.value),fontSize=11.sp,color=if(segment.value<0)negative else accent)
                }
                Box(Modifier.fillMaxWidth().height(7.dp).background(neutral,RoundedCornerShape(4.dp))){
                    Box(Modifier.fillMaxWidth((abs(segment.value.toDouble())/max).toFloat()).fillMaxHeight().background(if(segment.value<0)negative else accent,RoundedCornerShape(4.dp)))
                }
            }
        }
        if(result.segments.size>top.size)Text("Top 8 of ${result.segments.size} groups",fontSize=10.sp,color=UiPalette.muted)
        return
    }
    if(spec.style==DashboardWidgets.Style.HEATMAP){
        val magnitude=points.maxOf{abs(it.value.toDouble())}.coerceAtLeast(1.0)
        val offset=points.first().day.dayOfWeek.value-1
        val cells=List<DashboardWidgets.Point?>(offset){null}+points
        val padded=cells+List<DashboardWidgets.Point?>((7-cells.size%7)%7){null}
        Row(Modifier.fillMaxWidth()){listOf("M","T","W","T","F","S","S").forEach{d->Box(Modifier.weight(1f),contentAlignment=Alignment.Center){Text(d,color=UiPalette.muted,fontSize=10.sp)}}}
        padded.chunked(7).forEach{week->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                week.forEach{p->
                    if(p==null)Spacer(Modifier.weight(1f).height(30.dp))
                    else Box(Modifier.weight(1f).height(30.dp).background(
                        if(p.value==0L)neutral.copy(alpha=.32f)else (if(p.value<0)negative else accent).copy(alpha=(.20+.72*abs(p.value.toDouble())/magnitude).toFloat()),
                        RoundedCornerShape(5.dp)).clickable{selected=points.indexOf(p)},contentAlignment=Alignment.Center){
                        Text(p.day.dayOfMonth.toString(),fontSize=10.sp,color=if(p.value!=0L&&abs(p.value.toDouble())/magnitude>.6)UiPalette.onAccent else UiPalette.text)
                    }
                }
            }
        }
        Text("Darker cells: higher magnitude · pink: negative",fontSize=10.sp,color=UiPalette.muted)
        if(selected in points.indices)Text("${points[selected].day}: ${valueText(result,points[selected].value)}",fontSize=11.sp,color=UiPalette.secondary)
        return
    }
    if(spec.style in setOf(DashboardWidgets.Style.DONUT,DashboardWidgets.Style.CATEGORY_DONUT)){
        val raw=if(spec.style==DashboardWidgets.Style.CATEGORY_DONUT)result.segments.map{it.label to it.value}
            else points.map{"Day "+it.day.dayOfMonth to it.value}
        val positive=raw.filter{it.second>0}.sortedByDescending{it.second}
        val segments=positive.take(5)+listOfNotNull(positive.drop(5).sumOf{it.second}.takeIf{it>0}?.let{"Other" to it})
        if(segments.isEmpty()){Text("No positive amounts to chart",color=UiPalette.muted);return}
        val total=segments.sumOf{it.second}.toDouble()
        val colors=listOf(accent,Color(0xFF82B8FF),Color(0xFFC4A7FF),Color(0xFFFFD18A),Color(0xFFA2B3AC),neutral)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
            Canvas(Modifier.size(height.coerceAtMost(132.dp))){
                var start=-90f
                segments.forEachIndexed{i,(_,value)->
                    val sweep=(value/total*360).toFloat()
                    drawArc(colors[i],start,sweep,false,style=Stroke(width=18.dp.toPx()))
                    start+=sweep
                }
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                segments.forEachIndexed{i,(label,value)->
                    Row(Modifier.fillMaxWidth().clickable{selected=i}.padding(vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.size(8.dp).background(colors[i],RoundedCornerShape(2.dp)))
                        Text(label,Modifier.weight(1f).padding(start=5.dp),fontSize=11.sp,maxLines=2)
                        Text(valueText(result,value),fontSize=10.sp)
                    }
                }
            }
        }
        Text("Positive values only"+if(selected in segments.indices)" · "+segments[selected].first+": "+valueText(result,segments[selected].second) else "",
            color=UiPalette.muted,fontSize=10.sp)
        return
    }
    val min=points.minOf{it.value}.coerceAtMost(0L).toDouble()
    val max=points.maxOf{it.value}.coerceAtLeast(0L).toDouble()
    val range=(max-min).coerceAtLeast(1.0)
    Canvas(Modifier.fillMaxWidth().height(height).pointerInput(points){
        detectTapGestures{p->selected=floor(p.x/size.width*points.size).toInt().coerceIn(points.indices)}
    }){
        fun y(v:Long)=(size.height*(1-(v.toDouble()-min)/range)).toFloat()
        val dx=size.width/points.size
        val zero=y(0)
        drawLine(neutral,Offset(0f,zero),Offset(size.width,zero),strokeWidth=1.dp.toPx())
        if(spec.style in setOf(DashboardWidgets.Style.BAR,DashboardWidgets.Style.WEEKLY))points.forEachIndexed{i,p->
            val point=y(p.value);val top=kotlin.math.min(zero,point)
            drawRect(if(p.value<0)negative else accent,Offset(i*dx+dx*.17f,top),Size(dx*.66f,abs(zero-point).coerceAtLeast(1f)),
                alpha=if(selected<0||selected==i)1f else .45f)
        }else{
            val path=Path()
            points.forEachIndexed{i,p->val x=(i+.5f)*dx;if(i==0)path.moveTo(x,y(p.value))else path.lineTo(x,y(p.value))}
            if(spec.style==DashboardWidgets.Style.AREA){
                val fill=Path()
                fill.moveTo(dx*.5f,zero)
                points.forEachIndexed{i,p->fill.lineTo((i+.5f)*dx,y(p.value))}
                fill.lineTo((points.size-.5f)*dx,zero);fill.close()
                drawPath(fill,accent.copy(alpha=.22f))
            }
            drawPath(path,accent,style=Stroke(2.dp.toPx()))
        }
        if(selected in points.indices)drawCircle(accent,4.dp.toPx(),Offset((selected+.5f)*dx,y(points[selected].value)))
    }
    fun axis(p:DashboardWidgets.Point)=when(spec.style){
        DashboardWidgets.Style.HISTORY->java.time.YearMonth.from(p.day).toString()
        DashboardWidgets.Style.WEEKLY->"Week "+((p.day.dayOfMonth-1)/7+1)
        else->"Day "+p.day.dayOfMonth
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(axis(points.first()),fontSize=10.sp,color=UiPalette.muted);Text(axis(points.last()),fontSize=10.sp,color=UiPalette.muted)}
    if(selected in points.indices)Text("${axis(points[selected])}: ${valueText(result,points[selected].value)} · ${points[selected].count} entries",fontSize=11.sp,color=UiPalette.secondary)
    if(spec.style==DashboardWidgets.Style.HISTORY)Text("Selected month shown above · last six months in graph",fontSize=10.sp,color=UiPalette.muted)
}

@Composable
internal fun CustomWidgetDetails(spec:WidgetSpec,c:HomeCardData,close:()->Unit,onTransaction:(Transaction)->Unit,onAccount:(FinancialAccount)->Unit){
    val result=remember(spec,c){resultFor(spec,c)}
    var day by remember(spec.instance){mutableStateOf("")}
    val rows=result.rows.filter{day.isBlank()||StatementDates.localDay(it.occurredAt).toString()==day}
    AlertDialog(onDismissRequest=close,title={Text(spec.label(c.data.accounts))},text={
        Column(Modifier.heightIn(max=540.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Text(valueText(result),fontSize=27.sp,color=UiPalette.accent,fontFamily=FontFamily.Monospace)
            if(spec.style!=DashboardWidgets.Style.NUMBER&&!result.unavailable)WidgetGraph(spec,result)
            if(result.excluded>0)Text("${result.excluded} entries or balances excluded / partial",color=UiPalette.warning,fontSize=11.sp)
            if(spec.metric==DashboardWidgets.Metric.BALANCE){
                c.data.accounts.firstOrNull{it.id==spec.target&&spec.scope==DashboardWidgets.Scope.ACCOUNT}?.let{account->
                    TextButton(onClick={onAccount(account)}){Text("Open account activity")}
                }
                Text("Balance widgets use the current ledger and separately counted holdings.",color=UiPalette.muted,fontSize=12.sp)
            }else{
                val days=result.points.filter{it.count>0}
                Choice("Activity date",day,listOf("" to "All days")+days.map{it.day.toString() to "${it.day.dayOfMonth} · ${valueText(result,it.value)}"}){day=it}
                Text("${rows.size} matching entries in selected month",fontSize=11.sp,color=UiPalette.muted)
                LazyColumn(Modifier.heightIn(max=250.dp)){
                    items(rows,key={it.id}){tx->
                        Row(Modifier.fillMaxWidth().clickable{onTransaction(tx)}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){Text(tx.merchant);Text(tx.sourceAccount+" · "+tx.category+" · "+tx.status,fontSize=11.sp,color=UiPalette.muted)}
                            Text(moneyForCurrency(tx.amountMinor,tx.currency),fontSize=12.sp)
                        };HorizontalDivider()
                    }
                }
                if(spec.scope==DashboardWidgets.Scope.CATEGORY)Text("Individual entries show their original amount; widget totals respect split-category allocations.",fontSize=10.sp,color=UiPalette.muted)
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}
