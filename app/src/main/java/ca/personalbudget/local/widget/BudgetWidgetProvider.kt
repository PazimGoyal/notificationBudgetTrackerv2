package ca.personalbudget.local.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.room.withTransaction
import ca.personalbudget.local.MainActivity
import ca.personalbudget.local.R
import ca.personalbudget.local.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** All providers share the same update engine; selections are isolated by launcher widget ID. */
open class BudgetWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context:Context,manager:AppWidgetManager,ids:IntArray) {
        val pending=goAsync()
        WidgetRefresh.scope.launch {
            try { WidgetRefresh.update(context,manager,ids) } finally { pending?.finish() }
        }
    }
    override fun onAppWidgetOptionsChanged(context:Context,manager:AppWidgetManager,id:Int,newOptions:Bundle) {
        onUpdate(context,manager,intArrayOf(id))
    }
    override fun onDeleted(context:Context,ids:IntArray) {
        val edit=WidgetRefresh.config(context).edit()
        ids.forEach{edit.remove("card_$it")}
        edit.apply()
    }
    override fun onRestored(context:Context,oldIds:IntArray,newIds:IntArray) {
        val prefs=WidgetRefresh.config(context)
        val values=oldIds.map{prefs.getString("card_$it",null)}
        val edit=prefs.edit()
        oldIds.forEach{edit.remove("card_$it")}
        newIds.forEachIndexed{i,id->values.getOrNull(i)?.let{edit.putString("card_$id",it)}}
        edit.apply()
        super.onRestored(context,oldIds,newIds)
    }
}
class FinanceMetricWidgetProvider : BudgetWidgetProvider()
class FinanceChartWidgetProvider : BudgetWidgetProvider()

object WidgetRefresh {
    internal val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutex=Mutex()
    private val providers=listOf(BudgetWidgetProvider::class.java,FinanceMetricWidgetProvider::class.java,FinanceChartWidgetProvider::class.java)
    private var listener:SharedPreferences.OnSharedPreferenceChangeListener?=null
    fun config(context:Context)=context.getSharedPreferences("widget_selections",Context.MODE_PRIVATE)
    private fun settings(context:Context)=context.getSharedPreferences("wealth_settings",Context.MODE_PRIVATE)
    fun defaultCard(provider:ComponentName?)=when(provider?.className) {
        FinanceMetricWidgetProvider::class.java.name -> "net_worth"
        FinanceChartWidgetProvider::class.java.name -> "daily_trend"
        else -> WidgetDashboard.CLASSIC
    }
    fun owns(context:Context,provider:ComponentName?)=provider!=null&&provider.packageName==context.packageName&&providers.any{it.name==provider.className}
    fun selected(context:Context,id:Int,provider:ComponentName?)=WidgetDashboard.normalize(config(context).getString("card_$id",null),defaultCard(provider))
    fun refresh(context:Context) {
        val manager=AppWidgetManager.getInstance(context)
        providers.forEach{provider->
            val component=ComponentName(context,provider)
            val ids=manager.getAppWidgetIds(component)
            if(ids.isNotEmpty())context.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(component).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS,ids))
        }
    }
    /** Observe committed database invalidations, including background captures and imports. */
    @OptIn(FlowPreview::class)
    @Synchronized fun install(context:Context,db:BudgetDatabase) {
        if(listener!=null)return
        val app=context.applicationContext
        listener=SharedPreferences.OnSharedPreferenceChangeListener{_,key->
            if(key in setOf("hide_widget_amounts","monthly_budget_minor","usd_to_cad_rate","inr_to_cad_rate"))refresh(app)
        }.also{settings(app).registerOnSharedPreferenceChangeListener(it)}
        scope.launch {
            db.invalidationTracker.createFlow("transactions","accounts","asset_holdings","categories","monthly_plans",
                "monthly_category_limits","planned_bills","savings_goals","worth_snapshots","transaction_splits","monthly_group_limits","budget_group_definitions",
                "income_schedules","pay_allocations","monthly_reserves","mortgage_configs","registered_plans","performance_baselines","allocation_targets","wealth_scenarios")
                .debounce(500).collect{refresh(app)}
        }
    }
    suspend fun update(context:Context,manager:AppWidgetManager,ids:IntArray)=mutex.withLock {
        val prefs=settings(context)
        val valid=ids.distinct().mapNotNull{id->manager.getAppWidgetInfo(id)?.provider?.takeIf{owns(context,it)}?.let{id to it}}
        if(valid.isEmpty())return@withLock
        fun hidden()=prefs.getBoolean("hide_widget_amounts",false)
        val snapshot=if(hidden())null else runCatching {
            val db=BudgetDatabase.get(context)
            fun rate(key:String)=prefs.getString(key,null)?.trim()?.replace(",",".")?.toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}
            db.withTransaction {
                val dao=db.transactions();val planning=db.planning();val advanced=db.advanced()
                WidgetDashboard.Snapshot(dao.allTransactions(),dao.allAccounts(),dao.allHoldings(),dao.allCategories(),
                    PlanningData(plans=planning.allPlans(),limits=planning.allLimits(),bills=planning.allBills(),goals=planning.allGoals(),
                        worth=planning.allWorth(),splits=planning.allSplits(),groupLimits=planning.allGroupLimits(),groupDefinitions=planning.allGroupDefinitions()),
                    rate("usd_to_cad_rate"),rate("inr_to_cad_rate"),prefs.getLong("monthly_budget_minor",250000L),
                    advanced=AdvancedData(incomeSchedule=advanced.allIncomeSchedule(),payAllocation=advanced.allPayAllocation(),monthlyReserve=advanced.allMonthlyReserve(),
                        mortgageConfig=advanced.allMortgageConfig(),registeredPlan=advanced.allRegisteredPlan(),performanceBaseline=advanced.allPerformanceBaseline(),
                        allocationTarget=advanced.allAllocationTarget(),wealthScenario=advanced.allWealthScenario()))
            }
        }.getOrNull()
        val cache=mutableMapOf<String,WidgetDashboard.Card>()
        valid.forEach{(id,provider)->
            val choice=selected(context,id,provider)
            val title=WidgetDashboard.options.first{it.id==choice}.title
            val card=when {
                hidden()->WidgetDashboard.hidden(choice)
                snapshot==null->WidgetDashboard.Card(title,"Open app","Refresh unavailable")
                else->cache.getOrPut(choice){runCatching{WidgetDashboard.render(choice,snapshot)}.getOrElse{WidgetDashboard.Card(title,"Open app","Refresh unavailable")}}
            }
            // Re-check privacy immediately before delivering the view to the launcher.
            val safe=if(hidden())WidgetDashboard.hidden(choice)else card
            manager.updateAppWidget(id,views(context,manager,id,safe))
        }
    }
    private fun views(context:Context,manager:AppWidgetManager,id:Int,card:WidgetDashboard.Card):RemoteViews {
        val options=manager.getAppWidgetOptions(id)
        val height=options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,120)
        val compact=height<125
        val chart=card.series.size>=2&&card.series.any{it!=0L}&&(if(card.line)height>=155 else height>=230)
        val rowCount=when {
            compact->0
            chart&&card.line->0
            chart->((height-180)/26).coerceIn(1,7)
            else->((height-100)/26).coerceIn(1,8)
        }
        val v=RemoteViews(context.packageName,R.layout.budget_widget)
        v.setTextViewText(R.id.widget_title,card.title)
        v.setTextViewText(R.id.widget_spent,card.value)
        v.setTextColor(R.id.widget_spent,if(card.warning)Color.rgb(251,113,133)else Color.rgb(94,234,212))
        v.setTextViewText(R.id.widget_remaining,card.detail)
        v.setViewVisibility(R.id.widget_remaining,if(card.detail.isBlank()||height<100)View.GONE else View.VISIBLE)
        val visible=card.rows.take(rowCount)
        v.setTextViewText(R.id.widget_categories,visible.mapIndexed { index,row -> (if(chart&&!card.line)"${index+1}. " else "")+row.label+"  ·  "+row.value }.joinToString("\n")+
            if(visible.isNotEmpty()&&visible.size<card.rows.size)"\n+${card.rows.size-visible.size} more" else "")
        v.setViewVisibility(R.id.widget_categories,if(visible.isEmpty())View.GONE else View.VISIBLE)
        v.setViewVisibility(R.id.widget_chart,if(chart)View.VISIBLE else View.GONE)
        // Always replace the bitmap, even when hidden; never retain the previous chart.
        v.setImageViewBitmap(R.id.widget_chart,if(chart)drawChart(if(card.line)card.series else card.series.take(rowCount),card.line)else Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888))
        val flags=PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        v.setOnClickPendingIntent(R.id.widget_root,PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),flags))
        v.setOnClickPendingIntent(R.id.widget_configure,PendingIntent.getActivity(context,id,
            Intent(context,WidgetConfigActivity::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id),flags))
        return v
    }
    private fun drawChart(values:List<Long>,line:Boolean):Bitmap {
        val bitmap=Bitmap.createBitmap(480,104,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap);val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        val low=if(line)values.min().toDouble()else minOf(0.0,values.min().toDouble())
        val high=if(line)values.max().toDouble()else maxOf(0.0,values.max().toDouble())
        fun y(v:Double)=(78-((v-low)/(high-low).coerceAtLeast(1.0))*68).toFloat()
        val mint=Color.rgb(94,234,212)
        if(line) {
            paint.color=mint;paint.style=Paint.Style.STROKE;paint.strokeWidth=4f;paint.strokeCap=Paint.Cap.ROUND;paint.strokeJoin=Paint.Join.ROUND
            val path=Path()
            values.forEachIndexed{i,value->val x=8+464f*i/(values.size-1);val yy=if(low==high)52f else y(value.toDouble());if(i==0)path.moveTo(x,yy)else path.lineTo(x,yy)}
            canvas.drawPath(path,paint)
        } else {
            val zero=y(0.0);paint.color=Color.rgb(65,73,77);paint.strokeWidth=1f
            canvas.drawLine(4f,zero,476f,zero,paint)
            val step=464f/values.size
            values.forEachIndexed{i,value->
                val top=y(value.toDouble());val x=8+i*step
                paint.color=if(value<0)Color.rgb(251,113,133)else mint
                val half=(step*.30f).coerceAtMost(25f)
                canvas.drawRoundRect(x+step/2-half,minOf(zero,top),x+step/2+half,maxOf(zero,top),3f,3f,paint)
                paint.color=Color.rgb(180,189,185);paint.textSize=17f;paint.textAlign=Paint.Align.CENTER
                canvas.drawText((i+1).toString(),x+step/2,99f,paint)
            }
        }
        return bitmap
    }
}
