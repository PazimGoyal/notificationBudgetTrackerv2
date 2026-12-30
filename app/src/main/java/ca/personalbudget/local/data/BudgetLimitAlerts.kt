package ca.personalbudget.local.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.room.withTransaction
import ca.personalbudget.local.MainActivity
import ca.personalbudget.local.reconcile.ImportReconciler
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.YearMonth

/** Optional private reminders, evaluated on committed database changes. No background
 * service or financial values on the lock screen, and no repeated alert per crossing. */
object BudgetLimitAlerts {
    private const val CHANNEL="budget_limit_reminders"
    private const val ID=2408
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var installed=false
    private val mutex=Mutex()
    @OptIn(FlowPreview::class)
    @Synchronized fun install(context:Context,db:BudgetDatabase){
        if(installed)return
        installed=true
        scope.launch{
            db.invalidationTracker.createFlow("transactions","accounts","categories","monthly_plans","monthly_category_limits","monthly_group_limits","budget_group_definitions","transaction_splits")
                .debounce(750).collect{runCatching{mutex.withLock{check(context,db)}}}
        }
    }
    fun refresh(context:Context,db:BudgetDatabase){scope.launch{runCatching{mutex.withLock{check(context,db)}}}}
    private suspend fun check(context:Context,db:BudgetDatabase){
        val prefs=context.getSharedPreferences("wealth_settings",Context.MODE_PRIVATE)
        val manager=context.getSystemService(NotificationManager::class.java)?:return
        if(!prefs.getBoolean("budget_limit_alerts",false)){manager.cancel(ID);return}
        if(Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        if(!manager.areNotificationsEnabled())return
        val today=LocalDate.now()
        val month=YearMonth.from(today).toString()
        val current=db.withTransaction{
            val dao=db.transactions();val planning=db.planning()
            val accounts=dao.allAccounts()
            val all=dao.allTransactions().filter{val date=StatementDates.localDay(it.occurredAt);YearMonth.from(date).toString()==month&&date<=today}
            fun rate(key:String)=prefs.getString(key,null)?.replace(",",".")?.toDoubleOrNull()?.takeIf{it.isFinite()&&it>0}
            val usd=rate("usd_to_cad_rate");val inr=rate("inr_to_cad_rate")
            val splits=planning.allSplits()
            val household=BudgetAnalytics.summarize(all,usd,inr,splits,accounts)
            val card=BudgetAnalytics.summarize(FinancePlanning.cardRows(all,accounts),usd,inr,splits,accounts)
            val limits=planning.allLimits().filter{it.month==month}
            val categories=dao.observeCategories().first()
            val plan=planning.allPlans().firstOrNull{it.month==month}
            val over=mutableSetOf<String>()
            if(household.unconverted==0){
                val prior=planning.allPlans().firstOrNull{it.month==YearMonth.from(today).minusMonths(1).toString()}
                val priorRows=if(plan?.rollover==true&&prior!=null)dao.allTransactions().filter{YearMonth.from(StatementDates.localDay(it.occurredAt))==YearMonth.from(today).minusMonths(1)} else emptyList()
                val priorSummary=BudgetAnalytics.summarize(priorRows,usd,inr,splits,accounts)
                val rollover=if(plan?.rollover==true&&prior!=null&&prior.householdLimit>0&&priorSummary.unconverted==0)(prior.householdLimit-priorSummary.expenses.coerceAtLeast(0)).coerceAtLeast(0)else 0
                if((plan?.householdLimit?:0)>0&&household.expenses>plan!!.householdLimit+rollover)over.add("household")
                categories.forEach{c->val explicit=limits.firstOrNull{it.category==c.name}
                    val limit=explicit?.amount?:c.monthlyBudgetMinor
                    if((explicit!=null||limit>0)&& (household.categories[c.name]?:0)>limit)over.add("category:"+c.name)}
                BudgetGroups.calculate(household,categories,planning.allGroupLimits(),month,BudgetScope.HOUSEHOLD,planning.allGroupDefinitions(),limits).forEach{g->if(g.limit!=null&&g.spent>g.limit)over.add("household:"+g.group.name)}
            }
            val cardLimit=plan?.cardLimit?:prefs.getLong("monthly_budget_minor",250000)
            if(card.unconverted==0){
                if(cardLimit>0&&card.expenses>cardLimit)over.add("card")
                BudgetGroups.calculate(card,categories,planning.allGroupLimits(),month,BudgetScope.CARD,planning.allGroupDefinitions(),limits).forEach{g->if(g.limit!=null&&g.spent>g.limit)over.add("card:"+g.group.name)}
            }
            over.mapTo(hashSetOf()){ImportReconciler.hash(it)}
        }
        val state=context.getSharedPreferences("budget_alert_state",Context.MODE_PRIVATE)
        val previous=if(state.getString("month",null)==month)state.getStringSet("over",emptySet()).orEmpty()else emptySet()
        if(current.any{it !in previous}){
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Budget limit reminders",NotificationManager.IMPORTANCE_DEFAULT))
            val intent=PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notice=Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Budget limit exceeded").setContentText("Open Personal Budget to review your spending.")
                .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(intent).setAutoCancel(true).build()
            manager.notify(ID,notice)
        }else if(current.isEmpty())manager.cancel(ID)
        state.edit().putString("month",month).putStringSet("over",current).apply()
    }
}
