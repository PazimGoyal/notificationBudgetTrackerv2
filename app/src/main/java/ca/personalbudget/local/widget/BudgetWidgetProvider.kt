package ca.personalbudget.local.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import ca.personalbudget.local.R
import ca.personalbudget.local.data.BudgetDatabase
import kotlinx.coroutines.runBlocking
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale

class BudgetWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val db = BudgetDatabase.get(context)
        val cal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        cal.add(Calendar.MONTH, 1)
        val end = cal.timeInMillis
        val dao = db.transactions()
        val spentMinor = runBlocking { dao.widgetSpent(start, end) }
        val incomeMinor = runBlocking { dao.widgetIncome(start, end) }
        val count = runBlocking { dao.widgetTransactionCount(start, end) }
        val top = runBlocking { dao.widgetTopCategories(start, end) }
        val money = NumberFormat.getCurrencyInstance(Locale.CANADA).apply { maximumFractionDigits = 2 }
        val spent = spentMinor / 100.0
        val remaining = 2500.0 - spent
        val categories = if (top.isEmpty()) "No spending yet" else top.joinToString("\n") {
            it.category + "  " + money.format(it.amountMinor / 100.0)
        }
        ids.forEach { id ->
            val views = RemoteViews(context.packageName, R.layout.budget_widget)
            views.setTextViewText(R.id.widget_spent, money.format(spent) + " spent")
            views.setTextViewText(R.id.widget_remaining, money.format(remaining) + " remaining of " + money.format(2500.0))
            views.setTextViewText(R.id.widget_income, "Income: " + money.format(incomeMinor / 100.0))
            views.setTextViewText(R.id.widget_count, count.toString() + " posted transactions this month")
            views.setTextViewText(R.id.widget_categories, categories)
            manager.updateAppWidget(id, views)
        }
    }
}
