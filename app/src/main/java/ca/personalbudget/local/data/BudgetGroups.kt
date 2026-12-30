package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.ColumnInfo
import java.util.Locale

/** Stable IDs: user-facing names can change without invalidating saved monthly limits. */
data class BudgetGroup(val name:String,val label:String) {
    companion object {
        val FOOD=BudgetGroup("FOOD","Food & Dining")
        val LIFESTYLE=BudgetGroup("LIFESTYLE","Shopping & Lifestyle")
        val BILLS=BudgetGroup("BILLS","Bills & Subscriptions")
        val TRANSPORT=BudgetGroup("TRANSPORT","Transportation")
        val UNEXPECTED=BudgetGroup("UNEXPECTED","Unexpected & One-Time Expenses")
        val IRREGULAR=BudgetGroup("IRREGULAR","Planned Irregular Expenses")
        val MISC=BudgetGroup("MISC","Miscellaneous")
        val entries=listOf(FOOD,LIFESTYLE,BILLS,TRANSPORT,UNEXPECTED,IRREGULAR,MISC)
    }
}

/** Built-in group IDs remain stable; custom groups use independent UUID IDs. */
@Entity(tableName="budget_group_definitions")
data class BudgetGroupDefinition(@PrimaryKey val id:String,val label:String)

enum class BudgetScope(val label: String) { HOUSEHOLD("All accounts"), CARD("Credit cards") }

@Entity(tableName = "monthly_group_limits", primaryKeys = ["month", "groupId", "scope"])
data class MonthlyGroupLimit(val month: String, val groupId: String, val scope: String, val amount: Long,
    @ColumnInfo(defaultValue="'MANUAL'") val mode:String="MANUAL")

enum class GroupLimitMode(val label:String){
    AUTO("Sum category budgets"),MANUAL("Independent group cap"),NONE("No limit")
}

data class GroupBudget(val group: BudgetGroup, val spent: Long, val limit: Long?, val children: Map<String, Long>,
    val categoryLimits:Map<String,Long> = emptyMap(),val limitMode:GroupLimitMode=GroupLimitMode.MANUAL) {
    val remaining: Long? get() = limit?.minus(spent)
    val categoryAllocated:Long get()=categoryLimits.values.sum()
    val allocationDifference:Long? get()=limit?.minus(categoryAllocated)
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
    fun isCustomId(id:String)=id.matches(Regex("CUSTOM_[0-9a-f]{32}"))
    fun catalog(definitions:List<BudgetGroupDefinition> = emptyList()):List<BudgetGroup> {
        val names=definitions.associateBy{it.id}
        return BudgetGroup.entries.map{g->g.copy(label=names[g.name]?.label?:g.label)}+
            definitions.filter{isCustomId(it.id)}.map{BudgetGroup(it.id,it.label)}.sortedBy{normalize(it.label)}
    }
    fun groupOf(name:String,categories:List<Category>,definitions:List<BudgetGroupDefinition> = emptyList()):BudgetGroup {
        val assigned=categories.firstOrNull{it.name.equals(name,true)}?.budgetGroup
        val groups=catalog(definitions)
        return groups.firstOrNull{it.name==assigned}?:groups.first{it.name==automatic(name).name}
    }
    fun validAssignment(id:String,definitions:List<BudgetGroupDefinition> = emptyList())=
        id.isEmpty()||catalog(definitions).any{it.name==id}
    fun labelError(label:String,definitions:List<BudgetGroupDefinition>,exceptId:String?=null):String?=when{
        label.trim().isEmpty()->"Enter a group name."
        label.trim().length>80->"Use 80 characters or fewer."
        catalog(definitions).any{it.name!=exceptId&&normalize(it.label)==normalize(label)}->"A group already has this name."
        else->null
    }
    fun validDefinitions(definitions:List<BudgetGroupDefinition>):Boolean =
        definitions.map{it.id}.distinct().size==definitions.size&&definitions.all{d->
            (isCustomId(d.id)||BudgetGroup.entries.any{it.name==d.id})&&labelError(d.label,definitions,d.id)==null
        }
    fun expenseCategory(name: String) = normalize(name) !in setOf("income", "transfers")

    /** Validate new names before inserting; aliases are checked against the database at save time. */
    fun newCategoryError(name: String, categories: List<Category>): String? = when {
        name.trim().isEmpty() -> "Enter a category name."
        name.trim().length > 80 -> "Use 80 characters or fewer."
        !expenseCategory(name) -> "Income and Transfers are not expense categories."
        categories.any { normalize(it.name)==normalize(name) } -> "Already exists. Select the existing category instead."
        else -> null
    }

    fun defaultMode(scope:BudgetScope)=if(scope==BudgetScope.HOUSEHOLD)GroupLimitMode.AUTO else GroupLimitMode.NONE
    /** Explicit monthly limits, including zero freezes, take precedence over defaults.
     * A zero default is an unbudgeted category, not a spending freeze. */
    fun categoryLimit(name:String,categories:List<Category>,monthly:List<MonthlyCategoryLimit>,month:String):Long? =
        monthly.firstOrNull{it.month==month&&it.category.equals(name,true)}?.amount
            ?:categories.firstOrNull{it.name.equals(name,true)}?.monthlyBudgetMinor?.takeIf{it>0L}

    /** Aggregate net expenses once. Group limits are either sums of category plans,
     * deliberate manual caps, or unset; they never add to the category allocations. */
    fun calculate(summary: MonthlySummary, categories: List<Category>, limits: List<MonthlyGroupLimit>,
                  month: String, scope: BudgetScope, definitions:List<BudgetGroupDefinition> = emptyList(),
                  monthlyCategoryLimits:List<MonthlyCategoryLimit> = emptyList()): List<GroupBudget> {
        val allNames = (categories.map{it.name}+summary.categories.keys+
            monthlyCategoryLimits.filter{it.month==month}.map{it.category}).filter(::expenseCategory).distinct()
        val buckets = allNames.groupBy { groupOf(it,categories,definitions) }
        return catalog(definitions).map { group ->
            val children = buckets[group].orEmpty().associateWith { summary.categories[it] ?: 0L }
            val assignedLimits=children.keys.mapNotNull{name->categoryLimit(name,categories,monthlyCategoryLimits,month)?.let{name to it}}.toMap()
            val explicit=limits.firstOrNull { it.month == month && it.scope == scope.name && it.groupId == group.name }
            val mode=GroupLimitMode.entries.firstOrNull{it.name==explicit?.mode}?:defaultMode(scope)
            val limit=when(mode){
                GroupLimitMode.AUTO->assignedLimits.values.sum().takeIf{assignedLimits.isNotEmpty()}
                GroupLimitMode.MANUAL->explicit?.amount
                GroupLimitMode.NONE->null
            }
            GroupBudget(group, children.values.sum(), limit, children,assignedLimits,mode)
        }
    }
}
