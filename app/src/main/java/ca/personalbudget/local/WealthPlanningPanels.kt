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
import java.util.Locale

private val amber get() = UiPalette.warning
private fun pct(bps:Int)="%.2f%%".format(Locale.CANADA,bps/100.0)
private fun bps(text:String):Int?=Money.parse(text)?.takeIf{it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()}?.toInt()

@Composable internal fun AdvancedWealthPanel(vm:BudgetViewModel,data:BudgetData,balances:Map<String,Long>,usd:Double?,inr:Double?){
    var show by remember{mutableStateOf(false)}
    FinanceCard("Wealth planning"){
        val mortgages=data.accounts.count{it.type=="MORTGAGE"&&!it.archived}
        Detail("Mortgage accounts",mortgages.toString())
        Detail("Registered-account plans",data.advanced.registeredPlan.size.toString())
        Detail("Investment return baselines",data.advanced.performanceBaseline.size.toString())
        OutlinedButton(onClick={show=true},modifier=Modifier.fillMaxWidth()){Text("Mortgage, registered accounts & projections")}
    }
    if(show)WealthPlanningDialog(vm,data,balances,usd,inr){show=false}
}

@Composable private fun WealthPlanningDialog(vm:BudgetViewModel,data:BudgetData,balances:Map<String,Long>,usd:Double?,inr:Double?,close:()->Unit){
    val a=data.advanced
    var tab by remember{mutableStateOf("Mortgage")}
    var editMortgage by remember{mutableStateOf<MortgageConfig?>(null)}
    var editRegistered by remember{mutableStateOf<RegisteredPlan?>(null)}
    var editBaseline by remember{mutableStateOf<PerformanceBaseline?>(null)}
    var editTargets by remember{mutableStateOf(false)}
    var editScenario by remember{mutableStateOf(false)}
    val allocation=remember(data.accounts,data.holdings,balances,a.allocationTarget,usd,inr){AdvancedPlanning.allocation(data.accounts,data.holdings,balances,a.allocationTarget,usd,inr)}
    AlertDialog(onDismissRequest=close,title={Text("Wealth planning")},text={
        Column(Modifier.heightIn(max=550.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(10,5))){
            Choice("Section",tab,listOf("Mortgage","Registered","Returns","Allocation","Projection","Maturities & dividends").map{it to it}){tab=it}
            when(tab){
                "Mortgage"->{
                    Text("Use an existing mortgage liability and optional property asset. The amortization estimate does not post payments or change net worth.",style=MaterialTheme.typography.bodySmall)
                    val debts=data.accounts.filter{it.type=="MORTGAGE"&&!it.archived}
                    if(debts.isEmpty())Text("Create a Mortgage account and a Property asset in Portfolio first.",color=amber)
                    debts.forEach{debt->
                        val config=a.mortgageConfig.firstOrNull{it.id==debt.id}
                        val principal=(balances[debt.id]?:debt.balanceMinor).coerceAtLeast(0)
                        FinanceCard(debt.name){
                            Detail("Recorded principal owed",moneyForCurrency(principal,debt.currency))
                            if(config!=null){
                                val result=remember(config,principal){runCatching{AdvancedPlanning.mortgage(config,principal)}.getOrNull()}
                                val property=data.accounts.firstOrNull{it.id==config.propertyAccountId&&!it.isLiability}
                                val holding=InvestmentTracking.countedHoldings(data.holdings,data.accounts).firstOrNull{it.id==config.propertyHoldingId}
                                val value=if(property!=null)Money.cad(balances[property.id]?:property.balanceMinor,property.currency,usd,inr)else holding?.let{Money.cad(it.currentValueMinor,it.currency,usd,inr)}
                                val debtCad=Money.cad(principal,debt.currency,usd,inr)
                                if(value!=null&&debtCad!=null){Detail("Property value (CAD)",planningCad(value));Detail("Estimated equity (CAD)",planningCad(value-debtCad))}
                                if(config.propertyAccountId!=null&&property==null||config.propertyHoldingId!=null&&holding==null)Text("Linked property unavailable. Select an existing property.",color=amber,style=MaterialTheme.typography.bodySmall)
                                Detail("Interest / payment",pct(config.rateBps)+" · "+moneyForCurrency(config.payment,debt.currency))
                                Detail("Frequency",config.cadence)
                                result?.rows?.firstOrNull()?.let{next->
                                    Detail("Next payment",next.date.toString())
                                    Detail("Principal portion",moneyForCurrency(next.principal,debt.currency))
                                    Detail("Interest portion",moneyForCurrency(next.interest,debt.currency))
                                    Detail("Balance after payment",moneyForCurrency(next.remaining,debt.currency))
                                }
                                if(result?.negativeAmortization==true)Text("Payment does not cover interest; no payoff estimate.",color=amber,style=MaterialTheme.typography.bodySmall)
                                else if(result!=null){Detail("Estimated payoff",result.payoff?.toString()?:"Beyond 60 years");Detail("Estimated future interest",moneyForCurrency(result.totalInterest,debt.currency))}
                                if(result!=null&&result.rows.isNotEmpty()){
                                    Text("Next 12 payments",fontWeight=FontWeight.SemiBold)
                                    result.rows.take(12).forEach{r->Detail(r.date.toString(),moneyForCurrency(r.principal,debt.currency)+" P / "+moneyForCurrency(r.interest,debt.currency)+" I")}
                                }
                                if(LocalDate.parse(config.nextDue)<LocalDate.now())Text("Next due date is in the past; update configuration to align with the current principal.",color=amber,style=MaterialTheme.typography.bodySmall)
                            }
                            Row{TextButton(onClick={editMortgage=config?:MortgageConfig(debt.id,null,null,0,0,"BIWEEKLY","SEMI_ANNUAL",LocalDate.now().plusWeeks(2).toString())}){Text(if(config==null)"Configure" else "Edit")}
                                if(config!=null)TextButton(onClick={vm.savePlanning{vm.advancedDao.deleteMortgageConfig(config.id)}}){Text("Remove plan")}}
                        }
                    }
                    Text("Use actual lender statements to separate principal transfers from interest expenses. Do not post the entire mortgage payment as principal. Projection assumes an unchanged rate and payment.",style=MaterialTheme.typography.bodySmall)
                }
                "Registered"->{
                    Text("Track your own confirmed annual room and contributions by person. This is not a CRA calculation. Withdrawals are tracked separately and never automatically added to room.",style=MaterialTheme.typography.bodySmall)
                    Button(onClick={editRegistered=RegisteredPlan(newId(),null,"","TFSA",LocalDate.now().year,0,0,0)}){Text("Add TFSA / RRSP / FHSA plan")}
                    a.registeredPlan.sortedWith(compareBy<RegisteredPlan>{-it.year}.thenBy{it.owner}.thenBy{it.type}).forEach{p->
                        val potential=AdvancedPlanning.potentialFunding(p,data.transactions)
                        FinanceCard(p.owner+" · "+p.type+" · "+p.year){
                            Detail("Confirmed available room at year start",planningCad(p.room))
                            Detail("Confirmed contributions",planningCad(p.contributed))
                            Detail("Remaining entered room",planningCad(AdvancedPlanning.roomRemaining(p)),p.contributed>p.room)
                            Detail("Withdrawals (tracked separately)",planningCad(p.withdrawn))
                            if(p.accountId!=null){
                                Text("Account: "+(data.accounts.firstOrNull{it.id==p.accountId}?.name?:"Unavailable"),style=MaterialTheme.typography.bodySmall)
                                Detail("Possible ledger deposits",planningCad(potential.first))
                                Detail("Possible ledger withdrawals",planningCad(potential.second))
                                Text("Ledger funding can include qualifying direct transfers or other non-contributions. Confirm against account statements before changing totals.",style=MaterialTheme.typography.bodySmall)
                            }
                            Row{TextButton(onClick={editRegistered=p}){Text("Edit")};TextButton(onClick={vm.savePlanning{vm.advancedDao.deleteRegisteredPlan(p.id)}}){Text("Delete")}}
                        }
                    }
                }
                "Returns"->{
                    Text("Money-weighted annualized return uses a dated opening value, confirmed deposits/withdrawals and the last actual market-value snapshot. No assumed market prices.",style=MaterialTheme.typography.bodySmall)
                    data.accounts.filter{it.valueTracked}.forEach{account->
                        val baseline=a.performanceBaseline.firstOrNull{it.id==account.id}
                        val annual=baseline?.let{AdvancedPlanning.investmentReturn(account,it,data.transactions)}
                        FinanceCard(account.name){
                            Detail("Last reported value",moneyForCurrency(account.balanceMinor,account.currency))
                            Detail("Valuation date",StatementDates.localDay(account.updatedAt).toString())
                            Detail("Annualized dated return",annual?.let{"%.2f%%".format(Locale.CANADA,it*100)}?:"Not available")
                            if(baseline!=null){
                                Detail("Opening date",baseline.day);Detail("Opening value",moneyForCurrency(baseline.openingValue,account.currency))
                                if(annual==null)Text("Need a complete history, at least 30 days, all funding reviewed, and a unique valid return solution.",style=MaterialTheme.typography.bodySmall)
                            }
                            Row{TextButton(onClick={editBaseline=baseline?:PerformanceBaseline(account.id,StatementDates.localDay(account.updatedAt).minusYears(1).toString(),0)}){Text("Set baseline")}
                                if(baseline!=null)TextButton(onClick={vm.savePlanning{vm.advancedDao.deletePerformanceBaseline(account.id)}}){Text("Clear")}}
                        }
                    }
                    if(data.accounts.none{it.valueTracked})Text("Set Track deposits + total value on an Investment account first.")
                }
                "Allocation"->{
                    Text("Asset mix includes property, gold, investments and cash once. Liabilities are shown separately in Portfolio.",style=MaterialTheme.typography.bodySmall)
                    if(allocation==null)Text("Add missing FX rates before using asset allocations.",color=amber)
                    else allocation.forEach{g->
                        FinanceCard(g.group){
                            Detail("Recorded value",planningCad(g.actual))
                            Detail("Actual / target","%.1f%%".format(Locale.CANADA,g.percent)+" / "+(g.targetBps?.let(::pct)?:"Unset"))
                            LinearProgressIndicator(progress={(g.percent/100).coerceIn(0.0,1.0).toFloat()},modifier=Modifier.fillMaxWidth())
                            g.targetBps?.let{Detail("Difference","%+.1f pp".format(Locale.CANADA,g.percent-it/100.0))}
                        }
                    }
                    Detail("Targets assigned",pct(a.allocationTarget.sumOf{it.bps}))
                    TextButton(onClick={editTargets=true}){Text("Edit target weights")}
                }
                "Projection"->{
                    Text("Illustrative wealth/retirement scenario using your assumed annual growth, inflation, monthly contributions and years. No promise of returns or tax calculation.",style=MaterialTheme.typography.bodySmall)
                    val scenario=a.wealthScenario.firstOrNull{it.id=="default"}
                    val projection=scenario?.let{AdvancedPlanning.project(it)}
                    if(scenario!=null){
                        Detail("Starting value",planningCad(scenario.initialValue))
                        Detail("Monthly contribution",planningCad(scenario.monthly))
                        Detail("Annual growth / inflation",pct(scenario.growthBps)+" / "+pct(scenario.inflationBps))
                        Detail("Years",scenario.years.toString())
                        if(projection!=null){
                            Detail("Projected nominal value",planningCad(projection.nominal))
                            Detail("In today's dollars",planningCad(projection.real))
                            Detail("Opening + contributions",planningCad(projection.contributions))
                            if(scenario.milestone>0){
                                Detail("Milestone",planningCad(scenario.milestone))
                                Detail("Estimated time to milestone",projection.milestoneMonth?.let{"${it/12} yr ${it%12} mo"}?:"Not reached")
                            }
                        }else Text("Projection exceeds supported value range.",color=amber)
                    }
                    Button(onClick={editScenario=true}){Text(if(scenario==null)"Create scenario" else "Edit scenario")}
                }
                else->{
                    val today=LocalDate.now()
                    Text("Maturities in the next 12 months and recorded dividend/interest events.",style=MaterialTheme.typography.bodySmall)
                    val maturities=data.planning.maturities.filter{iso(it.maturityDay)?.let{d->d<=today.plusYears(1)}==true}.sortedBy{it.maturityDay}
                    maturities.forEach{m->data.holdings.firstOrNull{it.id==m.holdingId}?.let{h->
                        Detail(h.name+" · "+m.maturityDay,moneyForCurrency(h.currentValueMinor,h.currency),LocalDate.parse(m.maturityDay)<today)
                    }}
                    val income=data.planning.events.filter{it.kind in setOf("DIVIDEND","INTEREST")&&iso(it.day)?.year==today.year}
                    val converted=income.map{Money.cad(it.amount,it.currency,usd,inr)}
                    Detail("Recorded investment income this year",if(converted.any{it==null})"FX rate missing" else planningCad(converted.filterNotNull().sum()))
                    income.groupBy{it.day.take(7)}.toSortedMap().forEach{(m,events)->
                        val amounts=events.map{Money.cad(it.amount,it.currency,usd,inr)}
                        Detail(m,if(amounts.any{it==null})"FX rate missing" else planningCad(amounts.filterNotNull().sum()))
                    }
                    Text("Edit maturities and events under Portfolio → Wealth history; these journal entries are separate from the transaction ledger.",style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
    editMortgage?.let{old->
        var rate by remember(old.id){mutableStateOf(minorText(old.rateBps.toLong()))}
        var payment by remember(old.id){mutableStateOf(if(old.payment>0)minorText(old.payment)else "")}
        var freq by remember(old.id){mutableStateOf(old.cadence)}
        var compound by remember(old.id){mutableStateOf(old.compounding)}
        var next by remember(old.id){mutableStateOf(old.nextDue)}
        var property by remember(old.id){mutableStateOf(old.propertyAccountId?.let{"a:"+it}?:old.propertyHoldingId?.let{"h:"+it}.orEmpty())}
        val row=MortgageConfig(old.id,property.takeIf{it.startsWith("a:")}?.drop(2),property.takeIf{it.startsWith("h:")}?.drop(2),bps(rate)?:-1,Money.parse(payment)?:-1,freq,compound,next.trim())
        FinanceDialog("Mortgage settings",{editMortgage=null},{vm.savePlanning{require(AdvancedPlanning.valid(row));vm.advancedDao.saveMortgageConfig(row)};editMortgage=null},AdvancedPlanning.valid(row)){
            Choice("Property",property,listOf("" to "None")+data.accounts.filter{it.type=="PROPERTY"&&!it.archived}.map{"a:"+it.id to it.name}+InvestmentTracking.countedHoldings(data.holdings,data.accounts).filter{it.assetType=="PROPERTY"}.map{"h:"+it.id to it.name}){property=it}
            Field("Annual nominal interest rate (%)",rate){rate=it};Field("Regular payment (account currency)",payment){payment=it}
            Choice("Payment frequency",freq,listOf("WEEKLY","BIWEEKLY","MONTHLY").map{it to it}){freq=it}
            Choice("Interest compounding",compound,listOf("SEMI_ANNUAL","MONTHLY","ANNUAL").map{it to it.replace("_"," ")}){compound=it}
            Field("Next payment (YYYY-MM-DD)",next){next=it}
            Text("Enter the actual current loan balance in Portfolio first; this forecast starts from that amount.",style=MaterialTheme.typography.bodySmall)
        }
    }
    editRegistered?.let{old->
        var owner by remember(old.id){mutableStateOf(old.owner)}
        var type by remember(old.id){mutableStateOf(old.type)}
        var year by remember(old.id){mutableStateOf(old.year.toString())}
        var room by remember(old.id){mutableStateOf(minorText(old.room))}
        var contributed by remember(old.id){mutableStateOf(minorText(old.contributed))}
        var withdrawn by remember(old.id){mutableStateOf(minorText(old.withdrawn))}
        var account by remember(old.id){mutableStateOf(old.accountId.orEmpty())}
        val row=RegisteredPlan(old.id,account.ifBlank{null},owner.trim(),type,year.toIntOrNull()?:0,Money.parse(room)?:-1,Money.parse(contributed)?:-1,Money.parse(withdrawn)?:-1)
        val unique=a.registeredPlan.none{it.id!=row.id&&it.year==row.year&&it.type==row.type&&it.owner.equals(row.owner,true)}
        FinanceDialog("Registered contribution plan",{editRegistered=null},{vm.savePlanning{require(AdvancedPlanning.valid(row)&&unique);vm.advancedDao.saveRegisteredPlan(row)};editRegistered=null},AdvancedPlanning.valid(row)&&unique){
            Field("Account owner",owner){owner=it};Choice("Registered account type",type,listOf("TFSA","RRSP","FHSA").map{it to it}){type=it}
            Field("Year",year){year=it};Field("Confirmed beginning-of-year room (CAD)",room){room=it};Field("Confirmed contributions this year",contributed){contributed=it};Field("Confirmed withdrawals this year",withdrawn){withdrawn=it}
            Choice("Account for funding comparison",account,listOf("" to "None")+data.accounts.filter{it.type=="INVESTMENT"&&it.currency=="CAD"&&!it.archived}.map{it.id to it.name}){account=it}
            if(!unique)Text("A plan exists for this owner, type and year. Edit it instead.",color=amber)
        }
    }
    editBaseline?.let{old->
        var date by remember(old.id){mutableStateOf(old.day)}
        var value by remember(old.id){mutableStateOf(minorText(old.openingValue))}
        val row=PerformanceBaseline(old.id,date.trim(),Money.parse(value)?:-1)
        val account=data.accounts.firstOrNull{it.id==row.id}
        val valid=AdvancedPlanning.valid(row)&&account!=null&&iso(row.day)?.let{it<StatementDates.localDay(account.updatedAt)}==true
        FinanceDialog("Investment return baseline",{editBaseline=null},{vm.savePlanning{require(valid);vm.advancedDao.savePerformanceBaseline(row)};editBaseline=null},valid){
            Field("Opening valuation date",date){date=it};Field("Opening total value (${account?.currency?:"account currency"})",value){value=it}
            Text("Use the exact historical value after all movements on this day. Every later contribution and withdrawal must be present through the latest actual valuation date.",style=MaterialTheme.typography.bodySmall)
        }
    }
    if(editTargets){
        val values=remember{mutableStateMapOf<String,String>().apply{AdvancedPlanning.allocationGroups.forEach{g->put(g,a.allocationTarget.firstOrNull{it.id==g}?.bps?.let{minorText(it.toLong())}.orEmpty())}}}
        val parsed=AdvancedPlanning.allocationGroups.mapNotNull{g->values[g]?.takeIf{it.isNotBlank()}?.let{t->bps(t)?.let{AllocationTarget(g,it)}}}
        val valid=parsed.size==values.values.count{it.isNotBlank()}&&parsed.all{AdvancedPlanning.valid(it)}&&parsed.sumOf{it.bps}<=10000
        FinanceDialog("Asset allocation target (%)",{editTargets=false},{vm.savePlanning{require(valid);vm.advancedDao.clearAllocationTarget();vm.advancedDao.restoreAllocationTarget(parsed)};editTargets=false},valid){
            AdvancedPlanning.allocationGroups.forEach{g->Field(g,values[g].orEmpty()){values[g]=it}}
            Detail("Total assigned",pct(parsed.sumOf{it.bps}))
            Text("Leave blank for no target; all assigned targets must sum to at most 100%.",style=MaterialTheme.typography.bodySmall)
        }
    }
    if(editScenario){
        val old=a.wealthScenario.firstOrNull{it.id=="default"}
        var initial by remember{mutableStateOf(old?.initialValue?.let(::minorText).orEmpty())}
        var monthly by remember{mutableStateOf(old?.monthly?.let(::minorText).orEmpty())}
        var growth by remember{mutableStateOf(old?.growthBps?.let{minorText(it.toLong())}.orEmpty())}
        var inflation by remember{mutableStateOf(old?.inflationBps?.let{minorText(it.toLong())}.orEmpty())}
        var years by remember{mutableStateOf(old?.years?.toString()?:"10")}
        var milestone by remember{mutableStateOf(old?.milestone?.let(::minorText)?:"0")}
        val row=WealthScenario("default",Money.parse(initial)?:-1,Money.parse(monthly)?:-1,bps(growth)?:Int.MIN_VALUE,bps(inflation)?:-1,years.toIntOrNull()?:0,Money.parse(milestone)?:-1)
        FinanceDialog("Wealth projection",{editScenario=false},{vm.savePlanning{require(AdvancedPlanning.valid(row));vm.advancedDao.saveWealthScenario(row)};editScenario=false},AdvancedPlanning.valid(row)){
            Field("Starting value (CAD)",initial){initial=it};Field("Monthly contribution",monthly){monthly=it}
            Field("Assumed annual return (%)",growth){growth=it};Field("Assumed inflation (%)",inflation){inflation=it};Field("Years (1–60)",years){years=it}
            Field("Optional milestone (0 = none)",milestone){milestone=it}
        }
    }
}
