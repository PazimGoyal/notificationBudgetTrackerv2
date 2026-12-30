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
private fun resultFor(spec:WidgetSpec,c:HomeCardData)=DashboardWidgets.calculate(spec,c.month,c.rows,c.data.accounts,c.balances,c.portfolio,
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
            if(metric==DashboardWidgets.Metric.SAVINGS&&style==DashboardWidgets.Style.DONUT)style=DashboardWidgets.Style.BAR
        }
        Choice("Scope",scope.name,DashboardWidgets.Scope.entries.filter{metric!=DashboardWidgets.Metric.BALANCE||it!=DashboardWidgets.Scope.CATEGORY}.map{it.name to it.label}){v->
            scope=DashboardWidgets.Scope.valueOf(v)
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
            (size!=DashboardWidgets.Size.SMALL&&metric!=DashboardWidgets.Metric.BALANCE||it==DashboardWidgets.Style.NUMBER)&&
                (metric!=DashboardWidgets.Metric.SAVINGS||it!=DashboardWidgets.Style.DONUT)
        }.map{it.name to it.label}){style=DashboardWidgets.Style.valueOf(it)}
        Text("Each widget is independent. Charts use actual posted activity in the selected month. Balance widgets reflect the current ledger.",fontSize=12.sp,color=UiPalette.muted)
    }
}

@Composable
internal fun CustomWidgetTile(spec:WidgetSpec,c:HomeCardData,modifier:Modifier=Modifier.fillMaxWidth(),onOpen:()->Unit){
    val result=remember(spec,c){resultFor(spec,c)}
    val amount=valueText(result)
    Surface(onClick=onOpen,modifier=modifier.animateContentSize(),shape=RoundedCornerShape(16.dp),color=UiPalette.panel,
        border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.10f))){
        Column(Modifier.padding(if(spec.size==DashboardWidgets.Size.SMALL)10.dp else 16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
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
            if(result.excluded>0)Text("Missing FX data · ${result.excluded}",color=UiPalette.warning,fontSize=11.sp)
            if(spec.style!=DashboardWidgets.Style.NUMBER&&!result.unavailable)WidgetGraph(spec,result)
        }
    }
}

@Composable
private fun WidgetGraph(spec:WidgetSpec,result:DashboardWidgets.Result){
    val points=result.points
    if(points.isEmpty()||points.all{it.value==0L}){Text("No posted activity",color=UiPalette.muted,fontSize=12.sp);return}
    var selected by remember(spec.instance,points){mutableIntStateOf(-1)}
    val height=if(spec.size==DashboardWidgets.Size.FULL)154.dp else 94.dp
    val accent=UiPalette.accent;val negative=UiPalette.danger;val neutral=UiPalette.track
    if(spec.style==DashboardWidgets.Style.DONUT){
        val positive=points.filter{it.value>0}.sortedByDescending{it.value}
        val segments=positive.take(5).map{it.day.dayOfMonth.toString() to it.value}+
            listOfNotNull(positive.drop(5).sumOf{it.value}.takeIf{it>0}?.let{"Other" to it})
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
                        Text(if(label=="Other")label else "Day $label",Modifier.weight(1f).padding(start=5.dp),fontSize=11.sp)
                        Text(valueText(result,value),fontSize=10.sp)
                    }
                }
            }
        }
        Text("Positive daily values only"+if(selected in segments.indices)" · "+segments[selected].first+": "+valueText(result,segments[selected].second) else "",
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
        if(spec.style==DashboardWidgets.Style.BAR)points.forEachIndexed{i,p->
            val point=y(p.value);val top=kotlin.math.min(zero,point)
            drawRect(if(p.value<0)negative else accent,Offset(i*dx+dx*.17f,top),Size(dx*.66f,abs(zero-point).coerceAtLeast(1f)),
                alpha=if(selected<0||selected==i)1f else .45f)
        }else{
            val path=Path()
            points.forEachIndexed{i,p->val x=(i+.5f)*dx;if(i==0)path.moveTo(x,y(p.value))else path.lineTo(x,y(p.value))}
            drawPath(path,accent,style=Stroke(2.dp.toPx()))
        }
        if(selected in points.indices)drawCircle(accent,4.dp.toPx(),Offset((selected+.5f)*dx,y(points[selected].value)))
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Day 1",fontSize=10.sp,color=UiPalette.muted);Text("Day ${points.size}",fontSize=10.sp,color=UiPalette.muted)}
    if(selected in points.indices)Text("${points[selected].day}: ${valueText(result,points[selected].value)} · ${points[selected].count} entries",fontSize=11.sp,color=UiPalette.secondary)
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
                Text("${rows.size} posted entries",fontSize=11.sp,color=UiPalette.muted)
                LazyColumn(Modifier.heightIn(max=250.dp)){
                    items(rows,key={it.id}){tx->
                        Row(Modifier.fillMaxWidth().clickable{onTransaction(tx)}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){Text(tx.merchant);Text(tx.sourceAccount+" · "+tx.category,fontSize=11.sp,color=UiPalette.muted)}
                            Text(moneyForCurrency(tx.amountMinor,tx.currency),fontSize=12.sp)
                        };HorizontalDivider()
                    }
                }
                if(spec.scope==DashboardWidgets.Scope.CATEGORY)Text("Individual entries show their original amount; widget totals respect split-category allocations.",fontSize=10.sp,color=UiPalette.muted)
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}
