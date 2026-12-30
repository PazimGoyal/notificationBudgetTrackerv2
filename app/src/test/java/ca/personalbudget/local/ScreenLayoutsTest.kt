package ca.personalbudget.local

import ca.personalbudget.local.data.*
import org.junit.Assert.*
import org.junit.Test

class ScreenLayoutsTest {
    @Test fun allScreensHaveUniqueStableKeysAndOptions() {
        assertEquals(12, ScreenLayouts.screens.size)
        val keys=ScreenLayouts.screens.map{ScreenLayouts.preferenceKey(it)}
        assertEquals(keys.size,keys.toSet().size)
        assertEquals("home_card_order",ScreenLayouts.preferenceKey(ScreenLayouts.HOME))
        ScreenLayouts.screens.forEach { screen ->
            val ids=ScreenLayouts.options(screen).map{it.id}
            assertEquals(ids.size,ids.toSet().size)
            assertTrue(ids.containsAll(ScreenLayouts.defaults(screen)))
            assertEquals(ScreenLayouts.defaults(screen),ScreenLayouts.load(screen,null))
            assertTrue(ScreenLayouts.defaults(screen).containsAll(ScreenLayouts.required(screen)))
        }
    }

    @Test fun budgetOffersAllMetricsAndIndividualGroupsAndCategories() {
        val names=listOf("Groceries","Food, café / 家","Income","Transfers")
        val cats=names.map{Category(it)}
        val ids=ScreenLayouts.options("Budget",cats).map{it.id}
        assertTrue(ids.containsAll(HomeDashboard.options.map{ScreenLayouts.METRIC+it.id}))
        assertTrue(ids.containsAll(BudgetGroup.entries.map{ScreenLayouts.GROUP+it.name}))
        assertTrue(ids.contains(ScreenLayouts.categoryId(names[0])))
        assertTrue(ids.contains(ScreenLayouts.categoryId(names[1])))
        assertFalse(ids.contains(ScreenLayouts.categoryId(names[2])))
        assertFalse(ids.contains(ScreenLayouts.categoryId(names[3])))
        assertEquals(names[1],ScreenLayouts.categoryName(ScreenLayouts.categoryId(names[1])))
    }

    @Test fun layoutsCanBeIndependentEmptyAndRoundTrip() {
        val category=Category("Food, café / 家")
        val id=ScreenLayouts.categoryId(category.name)
        val budget=listOf("groups",id,"metric:income")
        val portfolio=listOf("accounts","metric:net_worth")
        val home=listOf("income","weekly_trend")
        assertEquals(budget,ScreenLayouts.load("Budget",budget.joinToString(",")))
        assertEquals(budget,ScreenLayouts.load("Budget",budget.joinToString(","),listOf(category)))
        assertEquals(portfolio,ScreenLayouts.load("Portfolio",portfolio.joinToString(",")))
        assertEquals(home,ScreenLayouts.load("Home",home.joinToString(",")))
        assertEquals(emptyList<String>(),ScreenLayouts.load("Budget",""))
        assertEquals(emptyList<String>(),ScreenLayouts.load("Home",""))
        assertEquals(listOf("groups","metric:income"),ScreenLayouts.load("Budget",budget.joinToString(","),emptyList()))
        assertEquals(listOf("groups"),ScreenLayouts.normalize("Budget",listOf("groups","unknown","groups")))
    }

    @Test fun essentialControlsCannotBeRemoved() {
        listOf("Transactions","Account Activity","Settings","Category Detail","Search & Filters").forEach{screen->
            assertEquals(ScreenLayouts.required(screen).toList(),ScreenLayouts.load(screen,""))
        }
        assertEquals(listOf("ledger","summary","filters"),ScreenLayouts.normalize("Transactions",listOf("ledger","summary","invalid")))
    }
    @Test fun compactRowsKeepOrderAndFullWidthCards() {
        val ids=listOf("income","expenses","weekly_trend","savings","savings_rate","net_worth")
        assertEquals(listOf(listOf("income","expenses"),listOf("weekly_trend"),listOf("savings","savings_rate"),listOf("net_worth")),
            ScreenLayouts.rows("Home",ids,true))
        assertEquals(ids.map{listOf(it)},ScreenLayouts.rows("Home",ids,false))
        val budget=listOf("metric:income","groups","metric:expenses","metric:savings","metric:savings_rate")
        val rows=ScreenLayouts.rows("Budget",budget,true)
        assertEquals(listOf(listOf("metric:income"),listOf("groups"),listOf("metric:expenses","metric:savings"),listOf("metric:savings_rate")),rows)
        assertEquals(budget,rows.flatten())
        assertEquals(emptyList<List<String>>(),ScreenLayouts.rows("Budget",emptyList(),true))
        assertNull(ScreenLayouts.compactKey("Settings"))
        assertNotEquals(ScreenLayouts.compactKey("Home"),ScreenLayouts.compactKey("Budget"))
        assertEquals("income",ScreenLayouts.compactMetric("Account Activity","metric:income"))
        assertNull(ScreenLayouts.compactMetric("Budget","income"))
    }
}
