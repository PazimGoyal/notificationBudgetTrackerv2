package ca.personalbudget.local

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ca.personalbudget.local.data.*
import java.time.LocalDate
import java.time.YearMonth

private val amber get() = UiPalette.warning
@Composable internal fun AdvancedCashFlowPanel(vm:BudgetViewModel,data:BudgetData,month:YearMonth,usd:Double?,inr:Double?,balances:Map<String,Long>){
    val today=LocalDate.now()
    val plan=data.planning.plans.firstOrNull{it.month==month.toString()}
    val p=data.advanced
    val actual=remember(data.transactions,data.accounts,data.planning.splits,month,today,usd,inr){
        BudgetAnalytics.summarize(data.transactions.filter{val date=StatementDates.localDay(it.occurredAt);YearMonth.from(date)==month&&date<=today},usd,inr,data.planning.splits,data.accounts)
    }
    val f=remember(actual,plan,data.planning.bills,p,month,today,usd,inr){
        AdvancedPlanning.forecast(month,today,actual,plan,data.planning.bills,p.incomeSchedule,p.payAllocation,p.monthlyReserve,usd,inr)
    }
    var manage by remember{mutableStateOf(false)}
    var calendar by remember{mutableStateOf(false)}
    var mode by remember{mutableStateOf("Forecast")}
    FinanceCard("Cash flow & safe to spend"){
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            listOf("Forecast","Zero-based").forEach{m->FilterChip(selected=mode==m,onClick={mode=m},label={Text(m)})}
        }
        if(mode=="Forecast"){
            Text(f.safeToSpend?.let{planningCad(it.coerceAtLeast(0))}?:"Not available",style=MaterialTheme.typography.headlineMedium,color=if((f.safeToSpend?:0)<0)amber else UiPalette.accent)
            if((f.safeToSpend?:0)<0)Text("Forecast shortfall: "+planningCad(-(f.safeToSpend?:0)),color=amber)
            Detail("Income received",planningCad(f.incomeActual))
            Detail("Expected income (incl. future)",f.incomePlanned?.let(::planningCad)?:"Set income schedule")
            Detail("Actual expenses",planningCad(f.expensesActual))
            Detail("Unconfirmed bills",planningCad(f.billsRemaining),f.overdueBills>0)
            Detail("Planned savings & sinking funds",planningCad(f.reserve))
            Detail("Funded reserves (manual)",planningCad(f.funded))
            Detail("Weekly spend allowance",f.weekAllowance?.let(::planningCad)?:"—")
            Detail("Projected expenses",f.projectedExpenses?.let(::planningCad)?:"—")
            Detail("Projected savings before reserves",f.projectedSavings?.let(::planningCad)?:"—")
            if(f.excluded>0)Text("Forecast incomplete: ${f.excluded} amounts lack conversion rates.",color=amber,style=MaterialTheme.typography.bodySmall)
            if(f.overdueBills>0)Text("${f.overdueBills} overdue bills not confirmed paid. Verify bill payment records.",color=amber,style=MaterialTheme.typography.bodySmall)
            if(f.usingIncomeTarget)Text("Using monthly income target because no recurring income schedules exist.",style=MaterialTheme.typography.bodySmall)
            Text("Plan estimate, not available bank cash. Upcoming income uses dates after today; posted income and expenses use the ledger. Unconfirmed bills are reserved separately.",style=MaterialTheme.typography.bodySmall)
        }else{
            Detail("Unassigned planned dollars",f.zeroBasedRemainder?.let(::planningCad)?:"Set monthly income and household limit",(f.zeroBasedRemainder?:0)<0)
            Text("Zero-based goal: assign income to the household spending limit (includes bills) and savings/reserves until the remainder is zero. Category/group limits describe that same spending.",style=MaterialTheme.typography.bodySmall)
        }
        if((plan?.householdLimit?:0)>0&&actual.expenses>plan!!.householdLimit)Text("Household spending exceeds the base monthly limit.",color=amber,style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton(onClick={manage=true},modifier=Modifier.weight(1f)){Text("Pay & reserves")}
            OutlinedButton(onClick={calendar=true},modifier=Modifier.weight(1f)){Text("Calendar")}
        }
    }
    if(manage)PayReserveDialog(vm,data,month){manage=false}
    if(calendar){
        val current=month==YearMonth.from(today)
        val liquid=data.accounts.filter{!it.archived&&it.type in setOf("CHEQUING","SAVINGS","CASH")}.map{a->Money.cad(balances[a.id]?:a.balanceMinor,a.currency,usd,inr)}
        val opening=if(current&&liquid.isNotEmpty()&&liquid.all{it!=null}&&f.excluded==0)liquid.filterNotNull().sum()else null
        AlertDialog(onDismissRequest={calendar=false},title={Text("Cash-flow calendar · $month")},text={
            Column(Modifier.heightIn(max=510.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
                if(opening!=null)Detail("Recorded liquid balance today",planningCad(opening))
                Text("Scheduled income and unpaid bills only. Credit-card repayments, reserves and other spending must be separately planned. Overdue bills are shown today. Same-day income is assumed recorded or still pending.",style=MaterialTheme.typography.bodySmall)
                var running=opening
                f.cashEvents.forEach{event->
                    running=running?.plus(event.signed)
                    HorizontalDivider()
                    Text(event.date.toString()+" · "+event.name,fontWeight=FontWeight.Medium)
                    Detail(if(event.signed>=0)"Expected income" else "Expected bill",planningCad(event.signed),event.signed<0)
                    running?.let{Detail("Scheduled-only balance",planningCad(it),it<0)}
                }
                if(f.cashEvents.isEmpty())Text("No scheduled events for the remaining period.")
            }
        },confirmButton={TextButton(onClick={calendar=false}){Text("Close")}})
    }
}

@Composable private fun PayReserveDialog(vm:BudgetViewModel,data:BudgetData,month:YearMonth,close:()->Unit){
    val adv=data.advanced
    var editIncome by remember{mutableStateOf<IncomeSchedule?>(null)}
    var editAllocation by remember{mutableStateOf<PayAllocation?>(null)}
    var editReserve by remember{mutableStateOf<MonthlyReserve?>(null)}
    var deleteIncome by remember{mutableStateOf<IncomeSchedule?>(null)}
    val monthly=adv.monthlyReserve.filter{it.month==month.toString()}
    AlertDialog(onDismissRequest=close,title={Text("Paycheques & sinking funds")},text={
        Column(Modifier.heightIn(max=540.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(12,6))){
            Text("Recurring net income in CAD",fontWeight=FontWeight.SemiBold)
            Text("Schedules are estimates only; they do not create income transactions.",style=MaterialTheme.typography.bodySmall)
            Button(onClick={editIncome=IncomeSchedule(newId(),"",0,LocalDate.now().toString(),"BIWEEKLY")}){Text("Add income schedule")}
            adv.incomeSchedule.forEach{s->
                FinanceCard(s.name){
                    Detail(s.cadence,planningCad(s.amount))
                    val payments=AdvancedPlanning.dates(s,month).size
                    Detail("Scheduled in $month",planningCad(s.amount*payments))
                    val allocated=adv.payAllocation.filter{it.scheduleId==s.id}
                    Detail("Unallocated per pay",planningCad(s.amount-allocated.sumOf{it.amount}))
                    Row{
                        TextButton(onClick={editIncome=s}){Text("Edit")}
                        TextButton(onClick={deleteIncome=s}){Text("Delete")}
                    }
                    allocated.forEach{a->
                        HorizontalDivider()
                        Detail(a.name+" · "+a.purpose.lowercase(),planningCad(a.amount))
                        if(a.accountId!=null)Text("Destination: "+(data.accounts.firstOrNull{it.id==a.accountId}?.name?:"Unavailable"),style=MaterialTheme.typography.bodySmall)
                        Row{TextButton(onClick={editAllocation=a}){Text("Edit")};TextButton(onClick={vm.savePlanning{vm.advancedDao.deletePayAllocation(a.id)}}){Text("Delete")}}
                    }
                    TextButton(onClick={editAllocation=PayAllocation(newId(),s.id,"",0,"SAVINGS",null)}){Text("Add allocation")}
                }
            }
            HorizontalDivider()
            Text("Savings and sinking funds · $month",fontWeight=FontWeight.SemiBold)
            Text("Reserve a monthly amount for property tax, car repairs, vacations or other goals. Explicit reserves replace the savings amount implied by pay allocations, so savings are never subtracted twice.",style=MaterialTheme.typography.bodySmall)
            Detail("Reserved",planningCad(monthly.sumOf{it.amount}));Detail("Funded",planningCad(monthly.sumOf{it.funded}))
            Button(onClick={editReserve=MonthlyReserve(newId(),month.toString(),"",0,0,null)}){Text("Add reserve")}
            val prior=adv.monthlyReserve.filter{it.month==month.minusMonths(1).toString()}
            if(monthly.isEmpty()&&prior.isNotEmpty())TextButton(onClick={vm.savePlanning{prior.forEach{vm.advancedDao.saveMonthlyReserve(it.copy(id=newId(),month=month.toString(),funded=0))}}}){Text("Copy prior month's reserve plan")}
            monthly.forEach{r->
                FinanceCard(r.name){
                    Detail("Funded / target",planningCad(r.funded)+" / "+planningCad(r.amount))
                    LinearProgressIndicator(progress={(r.funded.toDouble()/r.amount.coerceAtLeast(1)).coerceIn(0.0,1.0).toFloat()},modifier=Modifier.fillMaxWidth())
                    r.goalId?.let{id->data.planning.goals.firstOrNull{it.id==id}?.let{Text("Linked goal: "+it.name,style=MaterialTheme.typography.bodySmall)}}
                    Row{TextButton(onClick={editReserve=r}){Text("Edit / fund")};TextButton(onClick={vm.savePlanning{vm.advancedDao.deleteMonthlyReserve(r.id)}}){Text("Delete")}}
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
    editIncome?.let{old->
        var name by remember(old.id){mutableStateOf(old.name)}
        var amount by remember(old.id){mutableStateOf(if(old.amount>0)minorText(old.amount)else "")}
        var first by remember(old.id){mutableStateOf(old.firstDue)}
        var cadence by remember(old.id){mutableStateOf(old.cadence)}
        val row=IncomeSchedule(old.id,name.trim(),Money.parse(amount)?:-1,first.trim(),cadence)
        FinanceDialog("Income schedule",{editIncome=null},{vm.savePlanning{vm.advancedDao.saveIncomeScheduleChecked(row)};editIncome=null},
            AdvancedPlanning.valid(row)&&adv.payAllocation.filter{it.scheduleId==row.id}.sumOf{it.amount}<=row.amount){
            Field("Name (salary, rent, etc.)",name){name=it};Field("Net amount per pay (CAD)",amount){amount=it}
            Field("First payment (YYYY-MM-DD)",first){first=it}
            Choice("Frequency",cadence,AdvancedPlanning.cadences.map{it to it}){cadence=it}
        }
    }
    editAllocation?.let{old->
        var name by remember(old.id){mutableStateOf(old.name)}
        var amount by remember(old.id){mutableStateOf(if(old.amount>0)minorText(old.amount)else "")}
        var purpose by remember(old.id){mutableStateOf(old.purpose)}
        var account by remember(old.id){mutableStateOf(old.accountId.orEmpty())}
        val row=PayAllocation(old.id,old.scheduleId,name.trim(),Money.parse(amount)?:-1,purpose,account.ifBlank{null})
        val schedule=adv.incomeSchedule.firstOrNull{it.id==old.scheduleId}
        val available=(schedule?.amount?:0)-adv.payAllocation.filter{it.scheduleId==old.scheduleId&&it.id!=old.id}.sumOf{it.amount}
        FinanceDialog("Allocate each payday",{editAllocation=null},{vm.savePlanning{vm.advancedDao.savePayAllocationChecked(row)};editAllocation=null},AdvancedPlanning.valid(row)&&row.amount<=available){
            Field("Allocation name",name){name=it};Field("Amount per pay",amount){amount=it}
            Choice("Purpose",purpose,listOf("BILLS","SAVINGS","SPENDING","OTHER").map{it to it}){purpose=it}
            Choice("Destination",account,listOf("" to "Planning only")+data.accounts.filterNot{it.archived}.map{it.id to it.name}){account=it}
            Detail("Available for this allocation",planningCad(available))
            Text("This is a plan, not an automatic bank transfer.",style=MaterialTheme.typography.bodySmall)
        }
    }
    editReserve?.let{old->
        var name by remember(old.id){mutableStateOf(old.name)}
        var amount by remember(old.id){mutableStateOf(if(old.amount>0)minorText(old.amount)else "")}
        var funded by remember(old.id){mutableStateOf(minorText(old.funded))}
        var goal by remember(old.id){mutableStateOf(old.goalId.orEmpty())}
        val row=MonthlyReserve(old.id,old.month,name.trim(),Money.parse(amount)?:-1,Money.parse(funded)?:-1,goal.ifBlank{null})
        FinanceDialog("Monthly reserve",{editReserve=null},{vm.savePlanning{require(AdvancedPlanning.valid(row));vm.advancedDao.saveMonthlyReserve(row)};editReserve=null},AdvancedPlanning.valid(row)){
            Field("Name",name){name=it};Field("Monthly target (CAD)",amount){amount=it};Field("Already funded (CAD)",funded){funded=it}
            Choice("Savings goal (optional)",goal,listOf("" to "None")+data.planning.goals.map{it.id to it.name}){goal=it}
            Text("Funding is manually verified; this does not move money or alter a linked goal's saved balance.",style=MaterialTheme.typography.bodySmall)
        }
    }
    deleteIncome?.let{s->
        AlertDialog(onDismissRequest={deleteIncome=null},title={Text("Delete income schedule?")},text={Text("Its payday allocations are removed. Existing transactions and savings goals are unchanged.")},
            confirmButton={TextButton(onClick={vm.savePlanning{vm.advancedDao.deleteIncomeWithAllocations(s.id)};deleteIncome=null}){Text("Delete")}},dismissButton={TextButton(onClick={deleteIncome=null}){Text("Cancel")}})
    }
}
