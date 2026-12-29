package ca.personalbudget.local.data

/** Stable IDs allow saved layouts to survive new card releases. */
object HomeDashboard {
    data class Option(val id:String,val title:String,val subtitle:String)
    val options=listOf(
        Option("net_worth","Net worth","Assets minus liabilities"),
        Option("card_budget","Credit-card spending","Monthly card limit and remaining amount"),
        Option("weekly_trend","Weekly spending trend","Posted weekly purchases and fees"),
        Option("account_spending","Spending by account","Net expenses and money out per account"),
        Option("income","Monthly income","Posted household income"),
        Option("expenses","Monthly expenses","Net purchases, fees and refunds"),
        Option("savings","Net savings","Income minus expenses"),
        Option("savings_rate","Savings rate","Net savings as a share of income"),
        Option("household_budget","Household budget","Monthly household limit and remaining"),
        Option("cash_flow","Cash flow","Income versus net expenses"),
        Option("category_spending","Category spending","Actual spending by category"),
        Option("merchant_spending","Top merchants","Posted purchases and refunds by merchant"),
        Option("daily_trend","Daily spending","Daily net expenses in the selected month"),
        Option("monthly_comparison","Month comparison","Income, expense and savings changes"),
        Option("largest_expenses","Largest expenses","Biggest posted purchases and fees"),
        Option("assets_debt","Assets & debt","Current asset and liability totals"),
        Option("liquid_balances","Liquid balances","Cash, savings and chequing balances"),
        Option("investments","Investment value","Cash and holdings without double counting"),
        Option("investment_funding","Investment contributions","Net deposits and gains for value-tracked accounts"),
        Option("account_balances","Account balances","Current balance of each account"),
        Option("card_balances","Credit-card balances","Current amount owed on each credit card"),
        Option("bills","Upcoming bills","Scheduled and unconfirmed bills this month"),
        Option("goals","Savings goals","Goal progress"),
        Option("recurring","Recurring merchants","Detected repeated expenses"),
        Option("worth_history","Net worth history","Saved daily net-worth snapshots"),
        Option("activity_review","Activity & review","Posted, pending and review transaction counts"),
        Option("refunds","Purchases & refunds","Gross spending, refunds and net total"),
        Option("income_sources","Income sources","Posted income by merchant"),
        Option("category_limits","Category limits","Actual spend versus planned category limits"),
        Option("budget_groups","Budget groups","Progress against household or card group limits"),
        Option("spending_pace","Spending pace","Average daily net expenses and projection"),
        Option("safe_spend","Safe to spend","Forecast after commitments and planned savings"),
        Option("future_income","Upcoming income","Scheduled net income for remaining month"),
        Option("monthly_reserves","Sinking funds","Monthly reserve targets and funded amount"),
        Option("zero_based","Zero-based budget","Expected income not assigned to budget or saves"),
        Option("mortgage_debt","Mortgage principal","Recorded amounts owed"),
        Option("registered_room","Registered account room","User-confirmed TFSA, RRSP and FHSA room"),
        Option("allocation_targets","Asset allocation targets","Recorded assets versus target mix"),
        Option("wealth_milestone","Wealth projection","Illustrative long-term scenario and milestone")
    )
    val defaults=listOf("net_worth","card_budget","weekly_trend","account_spending")
    fun normalize(ids:List<String>):List<String>{
        val allowed=options.mapTo(hashSetOf()){it.id}
        return ids.filter{it in allowed}.distinct()
    }
    fun load(raw:String?):List<String> = if(raw==null)defaults else normalize(raw.split(","))
    fun move(ids:List<String>,id:String,offset:Int):List<String>{
        val from=ids.indexOf(id)
        if(from<0||from+offset !in ids.indices)return ids
        return ids.toMutableList().apply{add(from+offset,removeAt(from))}
    }
}
