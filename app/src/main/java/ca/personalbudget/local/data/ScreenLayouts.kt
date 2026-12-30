package ca.personalbudget.local.data

import java.util.Base64

/** Presentation-only preferences; no ledger or budget data is modified by a layout. */
object ScreenLayouts {
    const val HOME="Home"
    const val ACTIVITY="Transactions"
    const val ACCOUNT_ACTIVITY="Account Activity"
    const val METRIC="metric:"
    const val CATEGORY="category:"
    const val GROUP="group:"
    private fun section(id:String,title:String,subtitle:String)=HomeDashboard.Option(id,title,subtitle)
    private val budget=listOf(
        section("plan","Monthly plan","Edit household and credit-card limits; income and spending"),
        section("forecast","Cash flow & safe to spend","Forecast, zero-based budget, paycheques and cash-flow calendar"),
        section("account_spending","Spending by account","Detailed purchases and gross money out by bank account"),
        section("groups","All budget groups","Edit group limits and category assignments"),
        section("subcategories","Parent / child groups","Totals for named subcategories"),
        section("categories","All category budgets","Editable limits and transaction drill-down for every expense category"),
        section("bill_manager","Bills & subscriptions","Manage bill schedules, due dates and confirmations"),
        section("goal_manager","Savings goals","Manage goals and contributions"),
        section("calendar","Budget calendar","Daily posted activity, upcoming bills, and income")
    )
    private val portfolio=listOf(
        section("allocation","Portfolio overview","Net worth, assets, debt and allocation breakdown"),
        section("accounts","Account cards","Compact account grid with account activity and management"),
        section("holdings","Holdings & performance","Investment asset values, cost basis and price imports"),
        section("planning","Wealth planning","Mortgage, registered accounts, return, allocation targets and projections"),
        section("history","History & investment journal","Net worth snapshots, investment income and maturity tracking")
    )
    private val activity=listOf(
        section("summary","Activity summary","Income, spending and number of transactions"),
        section("transfers","Find transfer matches","Review and link transfers and card payments"),
        section("duplicates","Find duplicates","Review and merge possible duplicate records"),
        section("filters","Search & filters","Search, saved filters, sort and bulk-edit matching transactions"),
        section("ledger","Transaction list","All matching activity and linked transfer details"),
        section("notice","Ledger guidance","How review records and transfers affect totals"),
        section("calendar","Calendar","Daily posted activity and scheduled payments")
    )
    private val settings=listOf(
        section("capture_status","Capture status","Android permission and listener connectivity"),
        section("backup","Data & backup","Export, restore and encrypted recovery"),
        section("privacy","Privacy & security","App lock, screenshot protection and widget privacy"),
        section("imports","Import & export","CSV, PDF, history, integrity and bulk rename"),
        section("quick_actions","Budget alerts & quick actions","Overspending reminders, new transactions and categories"),
        section("categories","Manage categories","Rename, merge and reassign categories"),
        section("capture","Bank connections & capture","Bank notification mapping, inbox, rules and Gmail"),
        section("reader","On-screen reader","Accessibility permission and captured screen review"),
        section("diagnostics","Diagnostics","Last notification event and connection status")
    )
    private val native=linkedMapOf(
        "Budget" to budget, "Portfolio" to portfolio, ACTIVITY to activity, ACCOUNT_ACTIVITY to activity,
        "Settings" to settings,
        "Insights" to listOf(section("spending","Spending by category","Category totals and cash flow"),
            section("comparison","Month-over-month comparison","Income, expenses and savings changes"),section("anomalies","Unusual spending","Review larger than usual merchant charges")),
        "Accounts" to listOf(section("accounts","Account list","Balances and account activity")),
        "Category Detail" to listOf(section("records","Category transactions","Transactions belonging to the selected category"),
            section("category_summary","Category summary","Selected category spending, limit and remaining budget")),
        "Bills & Subscriptions" to listOf(section("bills","Payment calendar","Manage recurring bills and subscriptions"),section("recurring","Recurring merchant candidates","Repeated expenses that may be subscriptions")),
        "Goals" to listOf(section("goals","Savings targets","Manage goals and saved funds")),
        "Search & Filters" to listOf(section("search","Search controls","Find transactions and open detailed filters"),section("results","Search results","Matching transaction records"))
    )
    val screens=listOf(HOME)+native.keys
    fun label(screen:String)=if(screen==ACTIVITY)"Activity" else screen
    fun preferenceKey(screen:String):String?=when {
        screen==HOME->"home_card_order"
        screen in native->"screen_layout_"+screen.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]+"),"_")
        else->null
    }
    private val compactMetrics=setOf(
        "net_worth","card_budget","income","expenses","savings","savings_rate","household_budget",
        "assets_debt","liquid_balances","investments","card_balances","bills","activity_review",
        "refunds","spending_pace","mortgage_debt"
    )
    fun supportsCompact(screen:String)=screen in setOf(HOME,"Budget","Portfolio",ACTIVITY,ACCOUNT_ACTIVITY,"Insights","Accounts","Bills & Subscriptions","Goals")
    fun compactKey(screen:String):String?=if(supportsCompact(screen))preferenceKey(screen)?.let{"compact_"+it}else null
    fun compactMetric(screen:String,id:String):String? {
        val metric=if(screen==HOME)id else if(id.startsWith(METRIC))id.removePrefix(METRIC) else return null
        return metric.takeIf{supportsCompact(screen)&&it in compactMetrics}
    }
    fun smallCard(screen:String,id:String,compact:Boolean):Boolean =
        supportsCompact(screen) && (DashboardWidgets.decode(id)?.let{it.size==DashboardWidgets.Size.SMALL}
            ?: (compact&&compactMetric(screen,id)!=null))
    fun isCompactRow(screen:String,row:List<String>,compact:Boolean):Boolean =
        row.isNotEmpty() && row.all { smallCard(screen,it,compact) }

    /** Pack numeric cards in pairs even when a full-width card occurs between them.
     * A full-width card is deferred only until the pending pair is complete.
     * Numeric and full-width relative order are preserved independently. */
    fun rows(screen:String,ids:List<String>,compact:Boolean):List<List<String>> {
        if(!supportsCompact(screen))return ids.map{listOf(it)}
        return buildList {
            var pending:String?=null
            val deferred=mutableListOf<String>()
            for(id in ids){
                if(smallCard(screen,id,compact)){
                    val first=pending
                    if(first==null)pending=id else {
                        add(listOf(first,id));pending=null
                        deferred.forEach{add(listOf(it))};deferred.clear()
                    }
                }else if(pending==null)add(listOf(id))else deferred.add(id)
            }
            pending?.let{add(listOf(it))}
            deferred.forEach{add(listOf(it))}
        }
    }
    fun required(screen:String):Set<String> = when(screen){
        ACTIVITY,ACCOUNT_ACTIVITY->setOf("filters","ledger")
        "Settings"->setOf("backup")
        "Category Detail"->setOf("records")
        "Search & Filters"->setOf("search","results")
        else->emptySet()
    }
    fun defaults(screen:String):List<String> = when(screen){
        HOME->HomeDashboard.defaults
        "Budget"->budget.take(6).map{it.id}
        "Category Detail"->listOf("records")
        ACTIVITY,ACCOUNT_ACTIVITY->activity.filterNot{it.id=="calendar"}.map{it.id}
        else->native[screen].orEmpty().map{it.id}
    }
    fun categoryId(name:String)=CATEGORY+Base64.getUrlEncoder().withoutPadding().encodeToString(name.toByteArray(Charsets.UTF_8))
    fun categoryName(id:String):String? {
        if(!id.startsWith(CATEGORY)||id.length>800)return null
        return runCatching{String(Base64.getUrlDecoder().decode(id.removePrefix(CATEGORY)),Charsets.UTF_8)}
            .getOrNull()?.takeIf{it.isNotBlank()&&it.length<=160&&BudgetGroups.expenseCategory(it)&&categoryId(it)==id}
    }
    fun group(id:String,definitions:List<BudgetGroupDefinition> = emptyList()):BudgetGroup?=if(id.startsWith(GROUP))BudgetGroups.catalog(definitions).firstOrNull{it.name==id.removePrefix(GROUP)}else null
    fun options(screen:String,categories:List<Category> = emptyList(),definitions:List<BudgetGroupDefinition> = emptyList()):List<HomeDashboard.Option> {
        if(screen==HOME)return HomeDashboard.options
        val base=native[screen]?:return emptyList()
        val specific=if(screen=="Budget"){
            BudgetGroups.catalog(definitions).map{section(GROUP+it.name,it.label,"Individual budget group · editable limits and categories")}+
                categories.filter{BudgetGroups.expenseCategory(it.name)}.distinctBy{it.name}.sortedBy{it.name.lowercase(java.util.Locale.ROOT)}
                    .map{section(categoryId(it.name),it.name,"Individual category · spending, limit and activity")}
        }else emptyList()
        val metrics=if(screen in setOf("Budget","Portfolio",ACTIVITY,ACCOUNT_ACTIVITY,"Insights","Accounts","Bills & Subscriptions","Goals")){
            HomeDashboard.options.map{it.copy(id=METRIC+it.id,subtitle="Household metric · "+it.subtitle)}
        }else emptyList()
        return base+specific+metrics
    }
    /** Without a category list, retain valid category IDs for backup and app start.
     * With a list, only display/edit categories that currently exist. */
    fun normalize(screen:String,ids:List<String>,categories:List<Category>?=null,definitions:List<BudgetGroupDefinition>?=null):List<String>{
        val allowed=options(screen,categories.orEmpty(),definitions.orEmpty()).mapTo(hashSetOf()){it.id}
        val instances=mutableSetOf<String>()
        val picked=ids.filter{id->
            val widget=DashboardWidgets.decode(id)
            when{
                widget!=null&&supportsCompact(screen)->instances.add(widget.instance)
                id in allowed->true
                screen=="Budget"&&categories==null&&categoryName(id)!=null->true
                screen=="Budget"&&definitions==null&&id.startsWith(GROUP)&&BudgetGroups.isCustomId(id.removePrefix(GROUP))->true
                else->false
            }
        }.distinct()
        return picked+required(screen).filterNot{it in picked}
    }
    fun load(screen:String,raw:String?,categories:List<Category>?=null,definitions:List<BudgetGroupDefinition>?=null):List<String> =
        normalize(screen,if(raw==null)defaults(screen) else raw.split(","),categories,definitions)
}
