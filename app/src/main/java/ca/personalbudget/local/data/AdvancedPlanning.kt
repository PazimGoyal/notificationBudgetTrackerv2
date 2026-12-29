package ca.personalbudget.local.data

import ca.personalbudget.local.reconcile.ImportReconciler
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.*

/** Pure calculations; scenarios never create or modify ledger transactions. */
object AdvancedPlanning {
    val cadences=listOf("WEEKLY","BIWEEKLY","MONTHLY","QUARTERLY","ANNUAL","ONCE")
    val allocationGroups=listOf("Cash","Investments","Property","Gold","Other")
    private fun day(s:String)=runCatching{LocalDate.parse(s)}.isSuccess
    private fun month(s:String)=runCatching{YearMonth.parse(s)}.isSuccess
    private fun positive(x:Long)=x in 1..100_000_000_000_000L
    private fun nonnegative(x:Long)=x in 0..100_000_000_000_000L
    fun valid(x:CaptureRule)=x.id.isNotBlank()&&x.source.isNotBlank()&&x.pattern.isNotBlank()&&x.pattern.length<=120&&
        x.mode in setOf("TEXT","MASKED_LAST4")&&(x.mode!="MASKED_LAST4"||x.pattern.matches(Regex("[0-9]{4}")))&&
        x.kind in setOf("","PURCHASE","INCOME","REFUND","TRANSFER","CARD_PAYMENT","FEE","HOLD","UNKNOWN")&&
        x.merchant.length<=100&&(x.accountId!=null||x.category.isNotBlank()||x.kind.isNotBlank()||x.merchant.isNotBlank())
    fun valid(x:IncomeSchedule)=x.id.isNotBlank()&&x.name.isNotBlank()&&positive(x.amount)&&day(x.firstDue)&&x.cadence in cadences
    fun valid(x:PayAllocation)=x.id.isNotBlank()&&x.scheduleId.isNotBlank()&&x.name.isNotBlank()&&positive(x.amount)&&x.purpose in setOf("BILLS","SAVINGS","SPENDING","OTHER")
    fun valid(x:MonthlyReserve)=x.id.isNotBlank()&&month(x.month)&&x.name.isNotBlank()&&positive(x.amount)&&x.funded in 0L..x.amount
    fun valid(x:MortgageConfig)=x.id.isNotBlank()&&!(x.propertyAccountId!=null&&x.propertyHoldingId!=null)&&x.rateBps in 0..4000&&positive(x.payment)&&
        x.cadence in listOf("WEEKLY","BIWEEKLY","MONTHLY")&&x.compounding in setOf("SEMI_ANNUAL","MONTHLY","ANNUAL")&&day(x.nextDue)
    fun valid(x:RegisteredPlan)=x.id.isNotBlank()&&x.owner.isNotBlank()&&x.type in setOf("TFSA","RRSP","FHSA")&&x.year in 1900..2200&&nonnegative(x.room)&&nonnegative(x.contributed)&&nonnegative(x.withdrawn)
    fun valid(x:PerformanceBaseline)=x.id.isNotBlank()&&day(x.day)&&nonnegative(x.openingValue)
    fun valid(x:AllocationTarget)=x.id in allocationGroups&&x.bps in 0..10000
    fun valid(x:WealthScenario)=x.id=="default"&&nonnegative(x.initialValue)&&nonnegative(x.monthly)&&x.growthBps in -5000..3000&&x.inflationBps in 0..2000&&x.years in 1..60&&nonnegative(x.milestone)

    fun dates(s:IncomeSchedule,month:YearMonth):List<LocalDate> =
        FinancePlanning.dueDates(PlannedBill(s.id,s.name,"",s.amount,"CAD",s.firstDue,s.cadence,null),month.atEndOfMonth(),month.atDay(1))
    data class CashEvent(val date:LocalDate,val name:String,val signed:Long)
    data class Forecast(val incomeActual:Long,val incomePlanned:Long?,val futureIncome:Long,val expensesActual:Long,
                        val billsRemaining:Long,val reserve:Long,val funded:Long,val safeToSpend:Long?,val weekAllowance:Long?,
                        val zeroBasedRemainder:Long?,val projectedExpenses:Long?,val projectedSavings:Long?,
                        val cashEvents:List<CashEvent>,val excluded:Int,val overdueBills:Int,val usingIncomeTarget:Boolean)
    fun forecast(month:YearMonth,today:LocalDate,actual:MonthlySummary,plan:MonthlyPlan?,bills:List<PlannedBill>,
                 schedules:List<IncomeSchedule>,allocations:List<PayAllocation>,reserves:List<MonthlyReserve>,
                 usd:Double?,inr:Double?):Forecast {
        val past=month<YearMonth.from(today)
        val future=month>YearMonth.from(today)
        val events=mutableListOf<CashEvent>()
        var unknown=actual.unconverted
        val days=schedules.filter(::valid).flatMap{s->dates(s,month).map{s to it}}
        val upcoming=days.filter{(_,d)->d>today}
        val expectedScheduled=days.sumOf{(s,_)->s.amount}
        upcoming.forEach{(s,d)->events.add(CashEvent(d,s.name,s.amount))}
        val incomeActual=actual.income
        val useTarget=schedules.isEmpty()&&(plan?.incomeTarget?:0)>0
        val futureIncome=if(useTarget&&!past)(plan!!.incomeTarget-incomeActual).coerceAtLeast(0)else upcoming.sumOf{(s,_)->s.amount}
        val projectedIncome=when {
            past -> incomeActual
            useTarget -> incomeActual+futureIncome
            schedules.isNotEmpty() -> incomeActual+futureIncome
            else -> null
        }
        val unpaid=bills.flatMap{bill->
            FinancePlanning.dueDates(bill,month.atEndOfMonth(),month.atDay(1)).filter{
                bill.lastPaidDue.isBlank()||it>LocalDate.parse(bill.lastPaidDue)
            }.map{bill to it}
        }
        var remaining=0L
        var overdue=0
        unpaid.forEach{(b,d)->
            val cad=Money.cad(b.amount,b.currency,usd,inr)
            if(cad==null)unknown++ else {
                remaining+=cad
                if(!past)events.add(CashEvent(if(d<today)today else d,b.name,-cad))
            }
            if(d<today)overdue++
        }
        val monthly=reserves.filter{it.month==month.toString()}
        // Payday allocations describe how the same money is divided. Explicit
        // monthly reserves replace auto-derived SAVINGS allocation, never add twice.
        val paySavings=days.sumOf{(s,_)->allocations.filter{it.scheduleId==s.id&&it.purpose=="SAVINGS"}.sumOf{it.amount}}
        val reserve=if(monthly.isNotEmpty())monthly.sumOf{it.amount}else paySavings
        val funded=monthly.sumOf{it.funded}
        val spendable=if(projectedIncome!=null&&unknown==0&&!past){
            val incomeBased=projectedIncome-actual.expenses-remaining-reserve
            val limit=plan?.householdLimit?.takeIf{it>0}?.let{it-actual.expenses-remaining}
            if(limit!=null)min(incomeBased,limit)else incomeBased
        }else null
        val weekly=spendable?.let{v->
            val daysLeft=if(future)month.lengthOfMonth() else today.lengthOfMonth()-today.dayOfMonth+1
            v.coerceAtLeast(0)*min(7,daysLeft)/daysLeft
        }
        val pace=when{
            past->actual.expenses
            future->null
            else->max(BudgetAnalytics.spendingProjection(actual.expenses,today),actual.expenses+remaining)
        }
        val zero=if(unknown==0&&(plan?.householdLimit?:0)>0&&(!past)) {
            val income=if(schedules.isNotEmpty())expectedScheduled else plan?.incomeTarget?.takeIf{it>0}
            income?.minus(plan!!.householdLimit)?.minus(reserve)
        } else null
        return Forecast(incomeActual,projectedIncome,futureIncome,actual.expenses,remaining,reserve,funded,spendable,weekly,zero,pace,
            if(projectedIncome!=null&&pace!=null&&unknown==0)projectedIncome-pace else null,
            events.sortedWith(compareBy<CashEvent>{it.date}.thenBy{it.signed<0}),unknown,overdue,useTarget)
    }

    data class MortgagePayment(val date:LocalDate,val payment:Long,val principal:Long,val interest:Long,val remaining:Long)
    data class MortgageProjection(val rows:List<MortgagePayment>,val payoff:LocalDate?,val totalInterest:Long,val negativeAmortization:Boolean)
    fun mortgage(config:MortgageConfig,principal:Long):MortgageProjection {
        require(valid(config)&&principal>=0)
        val perYear=when(config.cadence){"WEEKLY"->52;"BIWEEKLY"->26;else->12}
        val compounds=when(config.compounding){"SEMI_ANNUAL"->2;"MONTHLY"->12;else->1}
        val nominal=config.rateBps/10000.0
        val rate=(1+nominal/compounds).pow(compounds.toDouble()/perYear)-1
        var balance=principal
        var total=0L
        val first=LocalDate.parse(config.nextDue)
        val rows=mutableListOf<MortgagePayment>()
        val max=perYear*60
        for(i in 0 until max){
            if(balance==0L)break
            val interest=(balance*rate).roundToLong()
            if(config.payment<=interest) return MortgageProjection(rows,null,total,true)
            val paidPrincipal=min(balance,config.payment-interest)
            balance-=paidPrincipal
            total=Math.addExact(total,interest)
            val date=when(config.cadence){"WEEKLY"->first.plusWeeks(i.toLong());"BIWEEKLY"->first.plusWeeks(i*2L);else->first.plusMonths(i.toLong())}
            rows.add(MortgagePayment(date,paidPrincipal+interest,paidPrincipal,interest,balance))
        }
        return MortgageProjection(rows,rows.lastOrNull()?.date?.takeIf{balance==0L},total,false)
    }

    data class DatedFlow(val day:LocalDate,val signed:Long)
    /** Investor-perspective dated cash flows; only returns a unique root found in the
     * bounded rate interval. Placeholder/opening deposits without dates are not invented. */
    fun annualized(flows:List<DatedFlow>):Double? {
        val combined=flows.groupBy{it.day}.map{(day,rs)->DatedFlow(day,rs.sumOf{it.signed})}.filter{it.signed!=0L}.sortedBy{it.day}
        if(combined.size<2||combined.none{it.signed<0}||combined.none{it.signed>0})return null
        val origin=combined.first().day
        if(ChronoUnit.DAYS.between(origin,combined.last().day)<30)return null
        val elapsed=combined.map{ChronoUnit.DAYS.between(origin,it.day)/365.2425}
        fun npv(logRate:Double)=combined.indices.sumOf{i->combined[i].signed.toDouble()*exp(-logRate*elapsed[i])}
        val intervals=mutableListOf<Pair<Double,Double>>()
        var lo=-9.21
        var f= npv(lo)
        for(i in 1..600){
            val hi=-9.21+i*(ln(101.0)+9.21)/600
            val g=npv(hi)
            if(f.isFinite()&&g.isFinite()&&(f==0.0||g==0.0||f.sign!=g.sign))intervals.add(lo to hi)
            lo=hi;f=g
        }
        if(intervals.size!=1)return null
        var (a,b)=intervals.single()
        repeat(100){val middle=(a+b)/2;if(npv(a).sign==npv(middle).sign)a=middle else b=middle}
        return (exp((a+b)/2)-1).takeIf{it.isFinite()}
    }
    fun investmentReturn(account:FinancialAccount,baseline:PerformanceBaseline,rows:List<Transaction>):Double? {
        if(!account.valueTracked||!valid(baseline)||baseline.id!=account.id)return null
        val start=LocalDate.parse(baseline.day)
        val finish=StatementDates.localDay(account.updatedAt)
        if(start>=finish)return null
        val funding=rows.filter{it.accountId==account.id&&it.currency.equals(account.currency,true)&&InvestmentTracking.isFunding(it)&&
            StatementDates.localDay(it.occurredAt)>start&&StatementDates.localDay(it.occurredAt)<=finish}
        if(funding.any{it.status!="POSTED"})return null
        return annualized(listOf(DatedFlow(start,-baseline.openingValue))+
            funding.map{DatedFlow(StatementDates.localDay(it.occurredAt),if(it.direction=="INFLOW")-it.amountMinor else it.amountMinor)}+
            DatedFlow(finish,account.balanceMinor))
    }
    fun roomRemaining(plan:RegisteredPlan)=plan.room-plan.contributed
    fun potentialFunding(plan:RegisteredPlan,rows:List<Transaction>):Pair<Long,Long>{
        if(plan.accountId==null)return 0L to 0L
        val matching=rows.filter{it.accountId==plan.accountId&&it.status=="POSTED"&&it.currency=="CAD"&&InvestmentTracking.isFunding(it)&&StatementDates.localDay(it.occurredAt).year==plan.year}
        return matching.filter{it.direction=="INFLOW"}.sumOf{it.amountMinor} to matching.filter{it.direction=="OUTFLOW"}.sumOf{it.amountMinor}
    }
    data class Allocation(val group:String,val actual:Long,val percent:Double,val targetBps:Int?)
    fun allocation(accounts:List<FinancialAccount>,holdings:List<AssetHolding>,balances:Map<String,Long>,targets:List<AllocationTarget>,usd:Double?,inr:Double?):List<Allocation>? {
        val sums=allocationGroups.associateWith{0L}.toMutableMap()
        for(a in accounts.filter{!it.isLiability}){
            val group=when(a.type){"CHEQUING","SAVINGS","CASH"->"Cash";"INVESTMENT"->"Investments";"PROPERTY"->"Property";else->"Other"}
            val amount=Money.cad(balances[a.id]?:a.balanceMinor,a.currency,usd,inr)?:return null
            sums[group]=sums.getValue(group)+amount.coerceAtLeast(0L)
        }
        for(h in InvestmentTracking.countedHoldings(holdings,accounts)){
            val group=when(h.assetType){"PROPERTY"->"Property";"GOLD","SILVER","PRECIOUS_METAL"->"Gold";"OTHER"->"Other";else->"Investments"}
            val amount=Money.cad(h.currentValueMinor,h.currency,usd,inr)?:return null
            sums[group]=sums.getValue(group)+amount.coerceAtLeast(0)
        }
        val total=sums.values.sum()
        return allocationGroups.map{g->Allocation(g,sums.getValue(g),if(total>0)sums.getValue(g).toDouble()/total*100 else 0.0,targets.firstOrNull{it.id==g}?.bps)}
    }
    data class Projection(val nominal:Long,val real:Long,val contributions:Long,val milestoneMonth:Int?)
    fun project(s:WealthScenario):Projection?{
        require(valid(s))
        var value=s.initialValue.toDouble();var reached:Int?=if(s.milestone>0&&value>=s.milestone)0 else null
        val monthlyRate=(1+s.growthBps/10000.0).pow(1.0/12)-1
        repeat(s.years*12){i->
            value=value*(1+monthlyRate)+s.monthly
            if(reached==null&&s.milestone>0&&value>=s.milestone)reached=i+1
        }
        val real=value/(1+s.inflationBps/10000.0).pow(s.years)
        val contributed=s.initialValue.toDouble()+s.monthly.toDouble()*s.years*12
        if(listOf(value,real,contributed).any{!it.isFinite()||abs(it)>Long.MAX_VALUE/2.0})return null
        return Projection(value.roundToLong(),real.roundToLong(),contributed.roundToLong(),reached)
    }
}

/** Read-only, one-to-one statement audit. An ambiguous equal-amount entry is
 * surfaced, never used to conclude that a missing row has been reconciled. */
object StatementReconciliation {
    data class Match(val row:CsvManager.RowCheck,val existing:Transaction?,val possible:List<Transaction>)
    data class Audit(val matched:List<Match>,val missing:List<Match>,val ambiguous:List<Match>,val appOnly:List<Transaction>)
    fun compare(account:FinancialAccount,statement:List<CsvManager.RowCheck>,ledger:List<Transaction>):Audit {
        val rows=statement.filter{it.transaction?.accountId==account.id}
        if(rows.isEmpty())return Audit(emptyList(),emptyList(),emptyList(),emptyList())
        val days=rows.map{StatementDates.localDay(it.transaction!!.occurredAt)}
        val existing=ledger.filter{it.accountId==account.id&&it.currency==account.currency&&it.kind!="HOLD"&&it.status!="PENDING"}
        val bucket=existing.groupBy{Triple(it.amountMinor,it.direction,it.currency.uppercase(java.util.Locale.ROOT))}
        val candidates=rows.associateWith{row->
            val tx=row.transaction!!
            bucket[Triple(tx.amountMinor,tx.direction,tx.currency.uppercase(java.util.Locale.ROOT))].orEmpty().filter{ImportReconciler.possible(it,tx)}
        }
        val counts=candidates.values.flatten().groupingBy{it.id}.eachCount()
        val matched=mutableListOf<Match>();val missing=mutableListOf<Match>();val ambiguous=mutableListOf<Match>()
        for(row in rows){
            val possible=candidates.getValue(row)
            val one=possible.singleOrNull()
            if(one!=null&&counts[one.id]==1&&one.status!="DUPLICATE_REVIEW"&&ImportReconciler.strong(one,row.transaction!!))matched.add(Match(row,one,possible))
            else if(possible.isEmpty())missing.add(Match(row,null,emptyList()))
            else ambiguous.add(Match(row,null,possible))
        }
        val eligible=candidates.values.flatten().mapTo(hashSetOf()){it.id}
        val appOnly=existing.filter{it.status=="POSTED"&&it.id !in eligible&&StatementDates.localDay(it.occurredAt) in days.min()..days.max()}
        return Audit(matched,missing,ambiguous,appOnly)
    }
    fun balanceAt(account:FinancialAccount,ledger:List<Transaction>,asOf:Long):Long? =
        if(account.valueTracked||account.updatedAt>asOf)null
        else AccountLedger.balance(account,ledger.filter{it.occurredAt<=asOf})
}
