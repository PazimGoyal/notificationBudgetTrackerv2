package ca.personalbudget.local.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import ca.personalbudget.local.R
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.BudgetAnalytics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale

class BudgetWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = context.getSharedPreferences("wealth_settings", Context.MODE_PRIVATE)
                val budget = prefs.getLong("monthly_budget_minor",250000L)
                val usd = prefs.getString("usd_to_cad_rate",null)?.toDoubleOrNull()
                val inr = prefs.getString("inr_to_cad_rate",null)?.toDoubleOrNull()
                val cal = Calendar.getInstance().apply {
                    set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }
                val start = cal.timeInMillis
                cal.add(Calendar.MONTH, 1)
                val end = cal.timeInMillis
                val rows = BudgetDatabase.get(context).transactions().allTransactions()
                    .filter { it.status == "POSTED" && it.occurredAt >= start && it.occurredAt < end }
                val summary = BudgetAnalytics.summarize(rows,usd,inr)
                val spent = summary.expenses
                val income = summary.income
                val top = summary.categories.toList().sortedByDescending { it.second }.take(3)
                val money = NumberFormat.getCurrencyInstance(Locale.CANADA)
                fun fmt(value: Long) = money.format(java.math.BigDecimal.valueOf(value,2))
                val hidden = prefs.getBoolean("hide_widget_amounts",false)
                ids.forEach { id ->
                    val views = RemoteViews(context.packageName,R.layout.budget_widget)
                    views.setTextViewText(R.id.widget_spent, if (hidden) "Amounts hidden" else fmt(spent) + " spent")
                    views.setTextViewText(R.id.widget_remaining, if (hidden) "Open app for budget" else fmt(budget-spent) + " remaining of " + fmt(budget))
                    views.setTextViewText(R.id.widget_income, if (hidden) "Income hidden" else "Income: " + fmt(income))
                    views.setTextViewText(R.id.widget_count, rows.size.toString() + " posted transactions this month")
                    views.setTextViewText(R.id.widget_categories, if (hidden) "" else if(top.isEmpty()) "No spending yet" else top.joinToString("\n") { it.first + "  " + fmt(it.second) })
                    manager.updateAppWidget(id,views)
                }
            } finally { pending.finish() }
        }
    }
}
