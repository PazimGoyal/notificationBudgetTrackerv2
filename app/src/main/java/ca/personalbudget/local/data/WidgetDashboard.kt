package ca.personalbudget.local.data

import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency
import java.util.Locale

/** A read-only, launcher-independent presentation of the same ledger used by Home. */
object WidgetDashboard {
    const val CLASSIC = "classic_budget"
    val options = listOf(HomeDashboard.Option(CLASSIC,"Budget overview","Card spending, remaining, income and top categories")) +
        HomeDashboard.options + listOf(HomeDashboard.Option("money_out","Money out by account","Gross posted outflows including transfers and card payments"),
            HomeDashboard.Option("card_groups","Card budget groups","Credit-card spending against group limits"))
    fun normalize(id: String?, fallback: String = CLASSIC) = options.firstOrNull { it.id == id }?.id
        ?: options.firstOrNull { it.id == fallback }?.id ?: CLASSIC
    data class Row(val label: String,val value: String)
    data class Card(val title:String,val value:String,val detail:String="",val rows:List<Row> = emptyList(),
                    val series:List<Long> = emptyList(),val line:Boolean=false,val warning:Boolean=false)
    data class Snapshot(
        val transactions:List<Transaction> = emptyList(),val accounts:List<FinancialAccount> = emptyList(),
        val holdings:List<AssetHolding> = emptyList(),val categories:List<Category> = emptyList(),
        val planning:PlanningData=PlanningData(),val usd:Double?=null,val inr:Double?=null,
        val cardLimit:Long=250000L,val today:LocalDate=LocalDate.now(),val advanced:AdvancedData=AdvancedData()
    ) {
        val month=YearMonth.from(today)
        val rows by lazy { transactions.filter { YearMonth.from(StatementDates.localDay(it.occurredAt))==month } }
        val posted by lazy { InvestmentTracking.householdRows(rows,accounts).filter { it.status=="POSTED" } }
        val expenses by lazy { posted.filter { it.kind in setOf("PURCHASE","FEE","REFUND") } }
        val summary by lazy { BudgetAnalytics.summarize(rows,usd,inr,planning.splits,accounts) }
        val prior by lazy { BudgetAnalytics.summarize(transactions.filter { YearMonth.from(StatementDates.localDay(it.occurredAt))==month.minusMonths(1) },usd,inr,planning.splits,accounts) }
        val card by lazy { BudgetAnalytics.summarize(FinancePlanning.cardRows(rows,accounts),usd,inr,planning.splits) }
        val plan by lazy { planning.plans.firstOrNull { it.month==month.toString() } }
        val balances by lazy { val byAccount=transactions.groupBy{it.accountId}; accounts.associate { it.id to AccountLedger.balance(it,byAccount[it.id].orEmpty()) } }
        val portfolio by lazy { PortfolioPresentation.overview(accounts,holdings,balances,transactions,usd,inr) }
        val byAccount by lazy { SpendingByAccount.summarize(rows,accounts,usd,inr) }
        fun convert(tx:Transaction)=Money.cad(tx.amountMinor,tx.currency,usd,inr)
        fun spend(tx:Transaction)=convert(tx)?.let { if(tx.kind=="REFUND")-it else it }
    }
    fun money(value:Long,currency:String="CAD")=try {
        NumberFormat.getCurrencyInstance(Locale.CANADA).apply { this.currency=Currency.getInstance(currency) }.format(BigDecimal.valueOf(value,2))
    } catch (_:IllegalArgumentException) { currency+" "+BigDecimal.valueOf(value,2).toPlainString() }
    fun hidden(id:String)=Card(options.first { it.id==normalize(id) }.title,"Amounts hidden","Open app to view")
    fun render(id:String,s:Snapshot):Card {
        val selected=normalize(id)
        val title=options.first { it.id==selected }.title
        val period=s.month.toString()
        fun missing(n:Int)=if(n>0)" · $n missing FX" else ""
        fun totals(values:List<Pair<String,Long>>)=values.map { Row(it.first,money(it.second)) }
        fun chart(values:List<Pair<String,Long>>,value:String,detail:String=period,warning:Boolean=false)=
            Card(title,value,detail,totals(values.take(8)),values.take(8).map { it.second },warning=warning)
        fun metric(value:Long,detail:String=period,warning:Boolean=false)=Card(title,money(value),detail,warning=warning)
        fun groupTransactions(rows:List<Transaction>,conversion:(Transaction)->Long?)=rows.groupBy { CategoryEngine.normalize(it.merchant) }.values.mapNotNull { group ->
            val values=group.mapNotNull(conversion); if(values.isEmpty())null else group.first().merchant to values.sum()
        }.filter { it.second!=0L }.sortedByDescending { it.second }
        val fx=missing(s.summary.unconverted)
        val portfolioFx by lazy { if(s.portfolio.missingRates)" · partial FX" else "" }
        val income=s.summary.income; val net=s.summary.expenses; val savings=s.summary.savings
        return when(selected) {
            CLASSIC,"card_budget" -> {
                val limit=s.plan?.cardLimit?:s.cardLimit
                val remaining=limit-s.card.expenses
                val details=if(limit>0) money(remaining)+" remaining of "+money(limit) else "Card limit not set"
                val rows=if(selected==CLASSIC) listOf(Row("Income",money(income)),Row("Posted transactions",s.rows.count{it.status=="POSTED"}.toString()))+
                    totals(s.card.categories.toList().sortedByDescending { it.second }.take(3))
                    else listOf(Row("Card limit",if(limit>0)money(limit) else "Not set"),Row("Remaining",if(limit>0)money(remaining) else "—"))
                Card(title,money(s.card.expenses),details+missing(s.card.unconverted),rows,warning=limit>0&&remaining<0)
            }
            "net_worth" -> Card(title,money(s.portfolio.assets-s.portfolio.liabilities),"Current balances"+portfolioFx,
                totals(listOf("Assets" to s.portfolio.assets,"Debt" to s.portfolio.liabilities)))
            "weekly_trend" -> {
                val values=(0 until (s.month.lengthOfMonth()+6)/7).map { week ->
                    s.expenses.filter{it.kind!="REFUND"&&(StatementDates.localDay(it.occurredAt).dayOfMonth-1)/7==week}.mapNotNull(s::convert).sum()
                }
                chart(values.mapIndexed { i,v -> "Week "+(i+1) to v },money(values.sum()),"Gross purchases & fees · "+period+missing(s.expenses.count{s.convert(it)==null}))
            }
            "account_spending","money_out" -> {
                val out=selected=="money_out"
                val amounts=s.byAccount.map { it.name to if(out)it.outflow else it.expenses }.sortedByDescending{it.second}
                chart(amounts,money(amounts.sumOf { it.second }),if(out)"Gross outflow · "+period+missing(s.byAccount.sumOf{it.outflowMissing}) else "Net expenses · "+period+fx)
            }
            "income" -> metric(income,period+fx)
            "expenses" -> metric(net,period+fx)
            "savings" -> metric(savings,period+fx,savings<0)
            "savings_rate" -> Card(title,if(income>0)"%.1f%%".format(Locale.CANADA,savings.toDouble()/income*100) else "—","Net savings / income"+fx,warning=savings<0)
            "household_budget" -> {
                val previous=s.planning.plans.firstOrNull { it.month==s.month.minusMonths(1).toString() }
                val rollover=if(s.plan?.rollover==true&&previous!=null&&previous.householdLimit>0&&s.prior.unconverted==0)
                    (previous.householdLimit-s.prior.expenses.coerceAtLeast(0)).coerceAtLeast(0) else 0
                val limit=s.plan?.householdLimit?:0
                if(limit>0)Card(title,money(limit+rollover-net),"Remaining of "+money(limit+rollover)+fx,totals(listOf("Net spent" to net,"Rollover" to rollover)),warning=net>limit+rollover)
                else Card(title,"Not set","Set monthly household limit in Budget",totals(listOf("Net spent" to net)))
            }
            "cash_flow" -> chart(listOf("Income" to income,"Expenses" to net,"Savings" to savings),money(savings),"Net savings · "+period+fx,savings<0)
            "category_spending" -> chart(s.summary.categories.toList().filter{it.second!=0L}.sortedByDescending{it.second},money(net),period+fx)
            "merchant_spending" -> chart(groupTransactions(s.expenses,s::spend),money(net),period+fx)
            "daily_trend" -> {
                val values=(1..s.today.dayOfMonth).map { day -> s.expenses.filter{StatementDates.localDay(it.occurredAt).dayOfMonth==day}.mapNotNull(s::spend).sum() }
                Card(title,money(values.sum()),"Days 1–"+s.today.dayOfMonth+" · "+period+fx,series=values,line=true)
            }
            "monthly_comparison" -> chart(listOf("Income" to income-s.prior.income,"Expenses" to net-s.prior.expenses,"Savings" to savings-s.prior.savings),
                money(savings-s.prior.savings),"Savings change vs "+s.month.minusMonths(1)+missing(s.summary.unconverted+s.prior.unconverted))
            "largest_expenses" -> {
                val top=s.expenses.filter{it.kind!="REFUND"}.mapNotNull{tx->s.convert(tx)?.let{tx.merchant to it}}.sortedByDescending{it.second}.take(8)
                chart(top,top.firstOrNull()?.let{money(it.second)}?:"—","Largest purchase / fee · "+period+fx)
            }
            "assets_debt" -> chart(listOf("Assets" to s.portfolio.assets,"Debt" to s.portfolio.liabilities),money(s.portfolio.assets-s.portfolio.liabilities),"Net worth"+portfolioFx)
            "liquid_balances" -> {
                val cash=s.portfolio.accounts.filter{it.account.type in setOf("CHEQUING","SAVINGS","CASH")}
                val vals=cash.map{it.account.name to (Money.cad(s.balances[it.account.id]?:it.account.balanceMinor,it.account.currency,s.usd,s.inr))}
                chart(vals.mapNotNull{(name,v)->v?.let{name to it}},money(vals.sumOf{it.second?:0}),"Cash, chequing & savings"+missing(vals.count{it.second==null}))
            }
            "investments" -> Card(title,money(s.portfolio.allocation.firstOrNull{it.label=="Investments"}?.value?:0),"Reported value"+portfolioFx,
                s.portfolio.accounts.filter{it.account.type=="INVESTMENT"}.map{Row(it.account.name,money(it.value,it.currency)+(if(it.partial)" · partial" else ""))})
            "investment_funding" -> {
                val tracked=s.accounts.filter{it.valueTracked&&InvestmentTracking.validAccount(it)}
                val contributions=tracked.map{a->a to InvestmentTracking.summarize(a,s.transactions,s.today)}
                val converted=contributions.map{(a,v)->Money.cad(v.netContributions,a.currency,s.usd,s.inr)}
                Card(title,if(tracked.isEmpty())"Not set" else money(converted.filterNotNull().sum()),"Net deposits"+missing(converted.count{it==null}),
                    contributions.flatMap{(a,v)->listOf(Row(a.name,money(v.netContributions,a.currency)),Row("Estimated gain / loss",money(v.gain,a.currency)))})
            }
            "account_balances","card_balances" -> {
                val list=s.portfolio.accounts.filter{!it.account.archived&&(selected!="card_balances"||it.account.type=="CREDIT_CARD")}
                val value=if(selected=="card_balances")list.sumOf{it.knownCad} else list.sumOf{if(it.account.isLiability)-it.knownCad else it.knownCad}
                Card(title,money(value),(if(selected=="card_balances")"Total card debt" else "Net account balances")+(if(list.any{it.partial})" · partial FX" else ""),
                    list.map{Row(it.account.name,money(it.value,it.currency)+(if(it.account.isLiability)" owed" else "")+(if(it.partial)" · partial" else ""))})
            }
            "bills" -> {
                val bills=s.planning.bills.flatMap{b->FinancePlanning.dueDates(b,s.month.atEndOfMonth(),s.month.atDay(1)).map{b to it}}
                    .filter{(b,d)->b.lastPaidDue.isBlank()||d>LocalDate.parse(b.lastPaidDue)}.sortedBy{it.second}
                val values=bills.map{(b,_)->Money.cad(b.amount,b.currency,s.usd,s.inr)}
                Card(title,money(values.filterNotNull().sum()),"Unconfirmed this month"+missing(values.count{it==null}),
                    bills.map{(b,d)->Row(b.name+" · "+d.dayOfMonth,money(b.amount,b.currency))})
            }
            "goals" -> {
                val goals=s.planning.goals.map{it to FinancePlanning.goalSaved(it,s.accounts,s.balances,s.usd,s.inr)}
                Card(title,if(goals.isEmpty())"No goals" else goals.count{(g,v)->v!=null&&v>=g.target}.toString()+" / "+goals.size,
                    "Goals completed",goals.map{(g,v)->Row(g.name,(v?.let{money(it)}?:"—")+" / "+money(g.target))})
            }
            "recurring" -> {
                val rows=BudgetAnalytics.recurring(InvestmentTracking.householdRows(s.transactions,s.accounts))
                Card(title,rows.size.toString(),"Detected repeated merchants",rows.map{Row(it.merchant,money(it.averageMinor,it.currency)+" avg")})
            }
            "worth_history" -> {
                val history=s.planning.worth.sortedBy{it.day}.takeLast(30)
                if(history.size<2)Card(title,"Not enough data","Save at least 2 net-worth snapshots")
                else Card(title,money(history.last().netWorth),"Change "+money(history.last().netWorth-history.first().netWorth)+" · "+history.first().day+"–"+history.last().day,
                    series=history.map{it.netWorth},line=true)
            }
            "activity_review" -> {
                val counts=listOf("Posted" to "POSTED","Pending" to "PENDING","Review" to "REVIEW","Possible duplicates" to "DUPLICATE_REVIEW")
                Card(title,s.rows.count{it.status in setOf("REVIEW","DUPLICATE_REVIEW")}.toString(),"Transactions need review · "+period,counts.map{(l,status)->Row(l,s.rows.count{it.status==status}.toString())})
            }
            "refunds" -> {
                val gross=s.expenses.filter{it.kind!="REFUND"}.mapNotNull(s::convert).sum()
                val refunds=s.expenses.filter{it.kind=="REFUND"}.mapNotNull(s::convert).sum()
                chart(listOf("Purchases & fees" to gross,"Refunds" to refunds,"Net expenses" to gross-refunds),money(refunds),"Refunds · "+period+fx)
            }
            "income_sources" -> chart(groupTransactions(s.posted.filter{it.kind=="INCOME"},s::convert),money(income),period+fx)
            "category_limits" -> {
                val limits=s.categories.map{cat->cat.name to (s.planning.limits.firstOrNull{it.month==period&&it.category==cat.name}?.amount?:cat.monthlyBudgetMinor)}.filter{it.second>0}
                val overs=limits.count{(n,l)->(s.summary.categories[n]?:0)>l}
                Card(title,if(limits.isEmpty())"Not set" else "$overs / ${limits.size} over","Category limits · "+period+fx,
                    limits.sortedByDescending{it.second}.map{(n,l)->Row(n,money(s.summary.categories[n]?:0)+" / "+money(l))},warning=overs>0)
            }
            "budget_groups","card_groups" -> {
                val scope=if(selected=="card_groups")BudgetScope.CARD else BudgetScope.HOUSEHOLD
                val summary=if(scope==BudgetScope.CARD)s.card else s.summary
                val groups=BudgetGroups.calculate(summary,s.categories,s.planning.groupLimits,period,scope,s.planning.groupDefinitions,s.planning.limits)
                Card(title,money(summary.expenses),scope.label+" · "+period+missing(summary.unconverted),groups.map{Row(it.group.label,money(it.spent)+(it.limit?.let{l->" / "+money(l)}?:""))},
                    groups.map{it.spent},warning=groups.any{it.limit!=null&&it.spent>it.limit})
            }
            "spending_pace" -> metric(net/s.today.dayOfMonth,"Per day · projected "+money(BudgetAnalytics.spendingProjection(net,s.today))+fx)
                "safe_spend","future_income","monthly_reserves","zero_based" -> {
                val actual=BudgetAnalytics.summarize(s.rows.filter{StatementDates.localDay(it.occurredAt)<=s.today},s.usd,s.inr,s.planning.splits,s.accounts)
                val f=AdvancedPlanning.forecast(s.month,s.today,actual,s.plan,s.planning.bills,s.advanced.incomeSchedule,s.advanced.payAllocation,s.advanced.monthlyReserve,s.usd,s.inr)
                when(selected){
                    "safe_spend"->Card(title,f.safeToSpend?.let{money(it.coerceAtLeast(0))}?:"Set plan","Forecast only"+missing(f.excluded),listOf(Row("Unconfirmed bills",money(f.billsRemaining)),Row("Reserves",money(f.reserve))),warning=(f.safeToSpend?:0)<0)
                    "future_income"->Card(title,money(f.futureIncome),"Remaining month estimate",f.cashEvents.filter{it.signed>0}.take(8).map{Row(it.name+" · "+it.date.dayOfMonth,money(it.signed))})
                    "monthly_reserves"->Card(title,money(f.funded)+" / "+money(f.reserve),"Reserved this month",s.advanced.monthlyReserve.filter{it.month==period}.map{Row(it.name,money(it.funded)+" / "+money(it.amount))})
                    else->Card(title,f.zeroBasedRemainder?.let{money(it)}?:"Set plan","Unassigned planned funds",warning=(f.zeroBasedRemainder?:0)<0)
                }
            }
            "mortgage_debt"->{
                val debts=s.accounts.filter{it.type=="MORTGAGE"&&!it.archived}
                val vals=debts.map{a->a to (s.balances[a.id]?:a.balanceMinor)}
                val converted=vals.map{(a,value)->Money.cad(value,a.currency,s.usd,s.inr)}
                Card(title,if(debts.isEmpty())"Not set" else money(converted.filterNotNull().sum()),"Recorded mortgage debt"+missing(converted.count{it==null}),vals.map{(a,v)->Row(a.name,money(v,a.currency))})
            }
            "registered_room"->{
                val plans=s.advanced.registeredPlan.filter{it.year==s.today.year}
                Card(title,if(plans.isEmpty())"Not set" else plans.size.toString()+" plans","Confirmed amounts · "+s.today.year,
                    plans.map{Row(it.owner+" · "+it.type,money(AdvancedPlanning.roomRemaining(it)))},warning=plans.any{AdvancedPlanning.roomRemaining(it)<0})
            }
            "allocation_targets"->{
                val allocation=AdvancedPlanning.allocation(s.accounts,s.holdings,s.balances,s.advanced.allocationTarget,s.usd,s.inr)
                if(allocation==null)Card(title,"Missing FX","Set currency rates")
                else Card(title,"%.1f%%".format(Locale.CANADA,s.advanced.allocationTarget.sumOf{it.bps}/100.0),"Target weights assigned",
                    allocation.map{g->Row(g.group,"%.1f%%".format(Locale.CANADA,g.percent)+(g.targetBps?.let{" / %.1f%%".format(Locale.CANADA,it/100.0)}?:""))},allocation.map{it.actual})
            }
            "wealth_milestone"->{
                val scenario=s.advanced.wealthScenario.firstOrNull()
                val projected=scenario?.let{AdvancedPlanning.project(it)}
                if(projected==null||scenario==null)Card(title,"Not set","Create a wealth scenario")
                else Card(title,money(projected.nominal),"Scenario · "+scenario.years+" years",listOf(Row("Today's dollars",money(projected.real)),Row("Milestone",projected.milestoneMonth?.let{"${it/12}y ${it%12}m"}?:"—")))
            }
        else -> error("Unregistered widget")
        }
    }
}
