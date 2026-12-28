package ca.personalbudget.local.data

import androidx.room.Entity
import java.util.Locale

/** Stable IDs: user-facing names can change without invalidating saved monthly limits. */
enum class BudgetGroup(val label: String) {
    FOOD("Food & Dining"),
    LIFESTYLE("Shopping & Lifestyle"),
    BILLS("Bills & Subscriptions"),
    TRANSPORT("Transportation"),
    UNEXPECTED("Unexpected & One-Time Expenses"),
    IRREGULAR("Planned Irregular Expenses"),
    MISC("Miscellaneous")
}

enum class BudgetScope(val label: String) { HOUSEHOLD("All accounts"), CARD("Credit cards") }

@Entity(tableName = "monthly_group_limits", primaryKeys = ["month", "groupId", "scope"])
data class MonthlyGroupLimit(val month: String, val groupId: String, val scope: String, val amount: Long)

data class GroupBudget(val group: BudgetGroup, val spent: Long, val limit: Long?, val children: Map<String, Long>) {
    val remaining: Long? get() = limit?.minus(spent)
}

object BudgetGroups {
    private fun normalize(value: String) = value.trim().lowercase(Locale.ROOT)
    private val defaults = mapOf(
        BudgetGroup.FOOD to listOf("groceries", "eating out", "food", "dining", "restaurants", "takeout", "coffee", "food & dining"),
        BudgetGroup.LIFESTYLE to listOf("shopping", "entertainment", "lifestyle", "clothing", "electronics", "personal care", "hobbies", "shopping & lifestyle"),
        BudgetGroup.BILLS to listOf("bills", "subscriptions", "mortgage", "rent", "utilities", "insurance", "phone", "internet", "car payments", "bills & subscriptions"),
        BudgetGroup.TRANSPORT to listOf("fuel", "transport", "transportation", "parking", "tolls", "public transit"),
        BudgetGroup.UNEXPECTED to listOf("unexpected bills", "unexpected expenses", "emergency expenses", "one-time bills", "one-time expenses", "home repairs", "car repairs", "repairs", "penalties", "bank fees / interest", "bank fees", "unexpected & one-time expenses"),
        BudgetGroup.IRREGULAR to listOf("property tax", "annual memberships", "vacations", "travel", "gifts", "seasonal maintenance", "major purchases", "planned irregular expenses"),
        BudgetGroup.MISC to listOf("other", "misc", "miscellaneous", "health")
    ).flatMap { (group, names) -> names.map { it to group } }.toMap()

    fun automatic(category: String): BudgetGroup {
        val name = normalize(category)
        // Exact matches win; a known parent supplies the fallback for custom subcategories.
        return defaults[name] ?: defaults[normalize(name.substringBefore(" / "))] ?: BudgetGroup.MISC
    }
    fun groupOf(name: String, categories: List<Category>): BudgetGroup {
        val assigned = categories.firstOrNull { it.name.equals(name, ignoreCase = true) }?.budgetGroup
        return BudgetGroup.entries.firstOrNull { it.name == assigned } ?: automatic(name)
    }
    fun validAssignment(id: String): Boolean = id.isEmpty() || BudgetGroup.entries.any { it.name == id }
    fun expenseCategory(name: String) = normalize(name) !in setOf("income", "transfers")

    /** Validate new names before inserting; aliases are checked against the database at save time. */
    fun newCategoryError(name: String, categories: List<Category>): String? = when {
        name.trim().isEmpty() -> "Enter a category name."
        name.trim().length > 80 -> "Use 80 characters or fewer."
        !expenseCategory(name) -> "Income and Transfers are not expense categories."
        categories.any { normalize(it.name)==normalize(name) } -> "Already exists. Select the existing category instead."
        else -> null
    }

    /** Aggregate the already-reconciled net expense allocations, never the raw account movements. */
    fun calculate(summary: MonthlySummary, categories: List<Category>, limits: List<MonthlyGroupLimit>,
                  month: String, scope: BudgetScope): List<GroupBudget> {
        val allNames = (categories.filter { expenseCategory(it.name) }.map { it.name } + summary.categories.keys).distinct()
        val buckets = allNames.groupBy { groupOf(it,categories) }
        return BudgetGroup.entries.map { group ->
            val children = buckets[group].orEmpty().associateWith { summary.categories[it] ?: 0L }
            val limit = limits.firstOrNull { it.month == month && it.scope == scope.name && it.groupId == group.name }?.amount
            GroupBudget(group, children.values.sum(), limit, children)
        }
    }
}
