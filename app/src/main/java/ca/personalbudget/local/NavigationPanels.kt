package ca.personalbudget.local

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

@Composable
internal fun GlobalSearchDialog(data:BudgetData,actions:List<ChromeAction>,close:()->Unit,onAccount:(FinancialAccount)->Unit,
    onCategory:(Category)->Unit,onTransaction:(Transaction)->Unit){
    var query by remember{mutableStateOf("")}
    val q=query.trim()
    val accounts=data.accounts.filter{q.isEmpty()||it.name.contains(q,true)||it.institution.contains(q,true)}
    val categories=data.categories.filter{q.isEmpty()||it.name.contains(q,true)}
    val tx=if(q.isEmpty())emptyList() else data.transactions.filter{it.merchant.contains(q,true)||it.sourceAccount.contains(q,true)||it.category.contains(q,true)}.sortedByDescending{it.occurredAt}.take(60)
    val options=actions.filter{q.isEmpty()||it.label.contains(q,true)}
    AlertDialog(onDismissRequest=close,title={Text("Search everything")},text={
        Column(Modifier.heightIn(max=540.dp),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
            OutlinedTextField(query,{query=it},label={Text("Accounts, merchants, categories, actions")},singleLine=true,modifier=Modifier.fillMaxWidth())
            LazyColumn(Modifier.heightIn(max=430.dp)){
                if(accounts.isNotEmpty())item{Text("Accounts",color=UiPalette.accent,fontWeight=FontWeight.Medium)}
                items(accounts.take(20),key={"a:"+it.id}){a->TextButton(onClick={onAccount(a)},modifier=Modifier.fillMaxWidth()){Text(a.name,Modifier.weight(1f))}}
                if(categories.isNotEmpty())item{Text("Categories",color=UiPalette.accent,fontWeight=FontWeight.Medium)}
                items(categories.take(if(q.isBlank())8 else 30),key={"c:"+it.name}){cat->TextButton(onClick={onCategory(cat)},modifier=Modifier.fillMaxWidth()){Text(cat.name,Modifier.weight(1f))}}
                if(tx.isNotEmpty())item{Text("Transactions",color=UiPalette.accent,fontWeight=FontWeight.Medium)}
                items(tx,key={"t:"+it.id}){row->
                    Row(Modifier.fillMaxWidth().clickable{onTransaction(row)}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){Text(row.merchant);Text(row.sourceAccount+" · "+StatementDates.localDay(row.occurredAt),color=UiPalette.muted,fontSize=11.sp)}
                        Text(moneyForCurrency(row.amountMinor,row.currency),fontSize=12.sp)
                    }
                }
                if(options.isNotEmpty())item{Text("Actions & settings",color=UiPalette.accent,fontWeight=FontWeight.Medium)}
                items(options,key={"action:"+it.label}){a->TextButton(onClick={close();a.run()},modifier=Modifier.fillMaxWidth()){Text(a.label,Modifier.weight(1f))}}
                if(accounts.isEmpty()&&categories.isEmpty()&&tx.isEmpty()&&options.isEmpty())item{Text("No matches.",color=UiPalette.muted)}
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Close")}})
}

@Composable
internal fun AccountActivityHeader(account:FinancialAccount,displayedBalance:Long,portfolio:PortfolioPresentation.AccountValue?,
    rows:List<Transaction>,month:YearMonth,onReconcile:()->Unit,onEdit:()->Unit,onDetails:()->Unit){
    val posted=rows.filter{it.accountId==account.id&&it.currency.equals(account.currency,true)&&it.status=="POSTED"&&it.kind!="HOLD"}
    val incoming=posted.filter{it.direction=="INFLOW"}.sumOf{it.amountMinor}
    val outgoing=posted.filter{it.direction=="OUTFLOW"}.sumOf{it.amountMinor}
    val expenses=InvestmentTracking.householdRows(posted,listOf(account)).filter{it.kind in setOf("PURCHASE","FEE","REFUND")}
        .sumOf{if(it.kind=="REFUND")-it.amountMinor else it.amountMinor}
    FinanceCard(account.name){
        Text(if(account.isLiability)"Current amount owed" else if(account.type=="INVESTMENT"&&!account.valueTracked)"Cash balance" else "Current balance",color=UiPalette.muted,fontSize=11.sp)
        Text(moneyForCurrency(displayedBalance,account.currency),fontSize=29.sp,fontFamily=FontFamily.Monospace,color=UiPalette.accent)
        if(portfolio!=null&&portfolio.holdingCount>0)Detail("Including holdings",moneyForCurrency(portfolio.value,portfolio.currency))
        HorizontalDivider()
        Text(month.toString(),color=UiPalette.muted,fontSize=11.sp)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Column(Modifier.weight(1f)){Text("Money in",color=UiPalette.muted,fontSize=11.sp);Text(moneyForCurrency(incoming,account.currency),color=UiPalette.accent)}
            Column(Modifier.weight(1f)){Text("Money out",color=UiPalette.muted,fontSize=11.sp);Text(moneyForCurrency(outgoing,account.currency))}
        }
        Detail("Net expenses",moneyForCurrency(expenses,account.currency))
        Text("Includes ${posted.size} posted ledger entries. Money in/out includes transfers; expenses do not.",color=UiPalette.muted,fontSize=11.sp)
        Button(onClick=onReconcile,modifier=Modifier.fillMaxWidth()){Text("Reconcile account balance")}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(onClick=onEdit){Text("Edit account")}
            TextButton(onClick=onDetails){Text("Private details")}
        }
    }
}

/** Planned events and posted rows are displayed separately; the calendar never inserts entries. */
@Composable
internal fun MonthCalendarPanel(month:YearMonth,data:BudgetData,usd:Double?,inr:Double?,accountId:String?=null,onTransaction:(Transaction)->Unit){
    val today=LocalDate.now()
    var chosen by remember(month,accountId){mutableStateOf(if(YearMonth.from(today)==month)today else month.atDay(1))}
    val ledger=remember(data.transactions,month,accountId){data.transactions.filter{YearMonth.from(StatementDates.localDay(it.occurredAt))==month&&(accountId==null||it.accountId==accountId)}}
    val days=remember(ledger){ledger.groupBy{StatementDates.localDay(it.occurredAt)}}
    val bills=remember(data.planning.bills,month,accountId){
        if(accountId!=null)emptyMap() else data.planning.bills.flatMap{bill->
            FinancePlanning.dueDates(bill,month.atEndOfMonth(),month.atDay(1)).map{it to bill}
        }.groupBy({it.first},{it.second})
    }
    val income=remember(data.advanced.incomeSchedule,month,accountId){
        if(accountId!=null)emptyMap() else data.advanced.incomeSchedule.flatMap{s->runCatching{AdvancedPlanning.dates(s,month).map{it to s}}.getOrDefault(emptyList())}.groupBy({it.first},{it.second})
    }
    val offset=month.atDay(1).dayOfWeek.value-1
    val cells=(List<LocalDate?>(offset){null}+(1..month.lengthOfMonth()).map{month.atDay(it)}).let{it+List<LocalDate?>((7-it.size%7)%7){null}}
    FinanceCard("Calendar · "+month.month.getDisplayName(TextStyle.FULL,Locale.CANADA)){
        Row(Modifier.fillMaxWidth()){listOf("M","T","W","T","F","S","S").forEach{label->Box(Modifier.weight(1f),contentAlignment=Alignment.Center){Text(label,fontSize=11.sp,color=UiPalette.muted)}}}
        cells.chunked(7).forEach{week->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(3.dp)){
                week.forEach{day->
                    if(day==null)Spacer(Modifier.weight(1f).height(42.dp)) else{
                        val activity=days[day].orEmpty()
                        val posted=activity.any{it.status=="POSTED"}
                        val planned=bills[day].orEmpty().isNotEmpty()||income[day].orEmpty().isNotEmpty()
                        Column(Modifier.weight(1f).heightIn(min=42.dp).background(if(day==chosen)UiPalette.selected else UiPalette.inset,RoundedCornerShape(8.dp))
                            .clickable{chosen=day}.padding(3.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                            Text(day.dayOfMonth.toString(),fontSize=12.sp,color=if(day==chosen||day==today)UiPalette.accent else UiPalette.text)
                            Row(horizontalArrangement=Arrangement.spacedBy(3.dp)){
                                if(posted)Box(Modifier.size(5.dp).background(UiPalette.accent,RoundedCornerShape(50)))
                                if(planned)Box(Modifier.size(5.dp).background(UiPalette.warning,RoundedCornerShape(50)))
                                if(activity.any{it.status!="POSTED"})Box(Modifier.size(5.dp).background(UiPalette.danger,RoundedCornerShape(50)))
                            }
                        }
                    }
                }
            }
        }
        Text("Accent: posted · Amber: scheduled · Red: needs attention",fontSize=10.sp,color=UiPalette.muted)
        HorizontalDivider()
        Text(chosen.toString(),fontWeight=FontWeight.SemiBold)
        val entries=days[chosen].orEmpty()
        val split=BudgetAnalytics.summarize(entries,usd,inr,data.planning.splits,data.accounts)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Column(Modifier.weight(1f)){Text("Income",fontSize=11.sp,color=UiPalette.muted);Text(moneyForCurrency(split.income,"CAD"),color=UiPalette.accent)}
            Column(Modifier.weight(1f)){Text("Net expenses",fontSize=11.sp,color=UiPalette.muted);Text(moneyForCurrency(split.expenses,"CAD"))}
        }
        if(split.unconverted>0)Text("${split.unconverted} unconverted posted entries",color=UiPalette.warning,fontSize=11.sp)
        entries.sortedByDescending{it.occurredAt}.forEach{tx->
            Row(Modifier.fillMaxWidth().clickable{onTransaction(tx)}.padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text(tx.merchant);Text(tx.sourceAccount+" · "+tx.status,fontSize=10.sp,color=UiPalette.muted)}
                Text(moneyForCurrency(tx.amountMinor,tx.currency),fontSize=12.sp)
            }
        }
        if(entries.isEmpty())Text("No activity on this day.",fontSize=12.sp,color=UiPalette.muted)
        bills[chosen].orEmpty().forEach{bill->
            Detail("Bill · "+bill.name,moneyForCurrency(bill.amount,bill.currency))
        }
        income[chosen].orEmpty().forEach{s->Detail("Scheduled · "+s.name,moneyForCurrency(s.amount,"CAD"))}
        if(bills[chosen].orEmpty().isNotEmpty()||income[chosen].orEmpty().isNotEmpty())Text("Scheduled items are plans, not additional posted activity.",color=UiPalette.muted,fontSize=10.sp)
    }
}

@Composable
internal fun CalendarDialog(initial:YearMonth,data:BudgetData,usd:Double?,inr:Double?,close:()->Unit,onTransaction:(Transaction)->Unit){
    var month by remember{mutableStateOf(initial)}
    AlertDialog(onDismissRequest=close,title={Row(verticalAlignment=Alignment.CenterVertically){
        IconButton(onClick={month=month.minusMonths(1)}){Icon(Icons.Filled.ChevronLeft,"Previous month")}
        Text(month.toString(),Modifier.weight(1f),fontWeight=FontWeight.Medium)
        IconButton(onClick={month=month.plusMonths(1)}){Icon(Icons.Filled.ChevronRight,"Next month")}
    }},text={Column(Modifier.heightIn(max=550.dp).verticalScroll(rememberScrollState())){
        MonthCalendarPanel(month,data,usd,inr,onTransaction=onTransaction)
    }},confirmButton={TextButton(onClick=close){Text("Close")}})
}
