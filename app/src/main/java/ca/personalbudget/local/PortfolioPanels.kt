package ca.personalbudget.local

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import java.util.Locale

private val mint get() = UiPalette.accent
private val muted get() = UiPalette.muted
private val rose get() = UiPalette.danger
private val surface get() = UiPalette.panel
private fun cad(value:Long)=moneyForCurrency(value,"CAD")
internal fun accountTypeLabel(account:FinancialAccount):String=when(account.type){
    "CHEQUING"->"Everyday"
    "INVESTMENT"->"Investments"
    "CREDIT_CARD"->"Credit card"
    else->account.type.lowercase(Locale.ROOT).replace('_',' ').replaceFirstChar { it.uppercase() }
}
private fun institutionInitials(account:FinancialAccount):String {
    val label=account.institution.takeUnless{it.isBlank()||it.equals("Other",true)}?:account.name
    return when {
        label.contains("wealthsimple",true)->"WS"
        label.contains("scotia",true)->"SC"
        label.contains("cibc",true)->"CI"
        label.contains("td",true)->"TD"
        else->label.take(2).uppercase(Locale.ROOT)
    }
}
internal enum class PortfolioAction { DETAILS, CHECK, EDIT, DELETE, INVESTMENT, ARCHIVE }

@Composable
internal fun PortfolioOverviewPanel(overview:PortfolioPresentation.Overview,onAdd:()->Unit,
    onOpen:(FinancialAccount)->Unit,onAction:(FinancialAccount,PortfolioAction)->Unit,showOverview:Boolean=true,showAccounts:Boolean=true,showHeader:Boolean=true) {
    var archived by remember { mutableStateOf(false) }
    val colors=listOf(mint,UiPalette.secondary,Color(0xFF66716E),Color(0xFFD7B987))
    val visible=overview.accounts.filterNot { it.account.archived }
    val archivedAccounts=overview.accounts.filter { it.account.archived }
    Column(verticalArrangement=Arrangement.spacedBy(UiPalette.space(14,7))){
        if(showHeader)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Portfolio",fontSize=28.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
            TextButton(onClick=onAdd){Text("+ Account")}
        }
        if(showOverview)Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),color=surface,border=BorderStroke(1.dp,UiPalette.outline.copy(alpha=.07f))){
            Column(Modifier.padding(UiPalette.space(14,8)),verticalArrangement=Arrangement.spacedBy(11.dp)){
                Text("Net worth · CAD",color=muted,fontSize=11.sp)
                Text(cad(overview.assets-overview.liabilities),fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Medium,fontSize=29.sp)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Column(Modifier.weight(1f)){Text("Assets",color=muted,fontSize=11.sp);Text(cad(overview.assets),fontSize=15.sp,color=mint)}
                    Column(Modifier.weight(1f)){Text("Debt",color=muted,fontSize=11.sp);Text(cad(overview.liabilities),fontSize=15.sp,color=rose)}
                }
                if(overview.showShares){
                    Row(Modifier.fillMaxWidth().height(6.dp),horizontalArrangement=Arrangement.spacedBy(2.dp)){
                        overview.allocation.forEachIndexed{index,allocation->
                            if(allocation.value>0)Box(Modifier.weight((allocation.value.toDouble()/overview.assets).toFloat())
                                .fillMaxHeight().background(colors[index],RoundedCornerShape(3.dp)))
                        }
                    }
                }
                val legend=overview.allocation+PortfolioPresentation.Allocation("Debt",overview.liabilities)
                legend.chunked(2).forEachIndexed{rowIndex,entries->
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        entries.forEachIndexed{index,entry->
                            val color=if(entry.label=="Debt")rose else colors[(rowIndex*2+index).coerceAtMost(colors.lastIndex)]
                            Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.Top){
                                Box(Modifier.padding(top=4.dp).size(8.dp).background(color,RoundedCornerShape(2.dp)))
                                Column(Modifier.weight(1f)){
                                    Text(entry.label,color=muted,fontSize=11.sp)
                                    Text(cad(entry.value),fontFamily=FontFamily.Monospace,fontSize=11.sp)
                                }
                                if(overview.showShares&&entry.label!="Debt")
                                    Text("%.1f%%".format(Locale.CANADA,entry.value.toDouble()/overview.assets*100),color=muted,fontSize=10.sp)
                            }
                        }
                        if(entries.size==1)Spacer(Modifier.weight(1f))
                    }
                }
                if(overview.missingRates)Text("CAD totals exclude amounts without an exchange rate.",color=UiPalette.warning,fontSize=11.sp)
            }
        }
        if(showAccounts){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Accounts",fontWeight=FontWeight.SemiBold,fontSize=18.sp,modifier=Modifier.weight(1f))
            Text("${visible.size} active",fontSize=11.sp,color=muted)
        }
        // Keep the user’s account names and order by type, then descending value.
        val sorted=visible.sortedWith(compareBy<PortfolioPresentation.AccountValue> {
            when(it.account.type){"SAVINGS"->0;"INVESTMENT"->1;"CHEQUING","CASH"->2;else->if(it.account.isLiability)4 else 3}
        }.thenByDescending{it.knownCad}.thenBy{it.account.name})
        AccountGrid(sorted,overview,onOpen,onAction)
        if(visible.isEmpty())Text("Add a bank, credit-card or investment account to get started.",color=muted,fontSize=12.sp)
        if(archivedAccounts.isNotEmpty()){
            TextButton(onClick={archived=!archived}){Text(if(archived)"Hide archived accounts" else "Archived accounts (${archivedAccounts.size})")}
            if(archived)AccountGrid(archivedAccounts,overview,onOpen,onAction)
        }
        }
    }
}

@Composable
private fun AccountGrid(values:List<PortfolioPresentation.AccountValue>,overview:PortfolioPresentation.Overview,
    onOpen:(FinancialAccount)->Unit,onAction:(FinancialAccount,PortfolioAction)->Unit){
    val fontScale=LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val columns=if(maxWidth<320.dp||fontScale>1.25f)1 else if(maxWidth>=780.dp)4 else if(maxWidth>=540.dp)3 else 2
        Column(verticalArrangement=Arrangement.spacedBy(UiPalette.space(10,5))){
            values.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    row.forEach { value ->
                        key(value.account.id){
                            CompactAccountCard(value,overview,Modifier.weight(1f),{onOpen(value.account)},{onAction(value.account,it)})
                        }
                    }
                    repeat(columns-row.size){Spacer(Modifier.weight(1f))}
                }
            }
        }
    }
}

@Composable
private fun CompactAccountCard(value:PortfolioPresentation.AccountValue,overview:PortfolioPresentation.Overview,
    modifier:Modifier,onOpen:()->Unit,onAction:(PortfolioAction)->Unit){
    val account=value.account
    var menu by remember { mutableStateOf(false) }
    val accent=if(account.isLiability)rose else mint
    val indicator=when {
        account.isLiability -> if(value.value<0)"Credit" else "Owing"
        overview.showShares&&value.cad!=null -> "%.1f%%".format(Locale.CANADA,value.cad.toDouble()/overview.assets*100)
        else -> ""
    }
    Surface(modifier.clickable(onClick=onOpen),shape=RoundedCornerShape(17.dp),color=surface,
        border=BorderStroke(1.dp,UiPalette.outline.copy(alpha=.08f))){
        Column(Modifier.padding(UiPalette.space(12,7)).heightIn(min=UiPalette.space(144,110)),verticalArrangement=Arrangement.spacedBy(5.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Surface(shape=RoundedCornerShape(50),color=accent.copy(alpha=.06f),border=BorderStroke(1.dp,accent.copy(alpha=.19f))){
                    Box(Modifier.size(32.dp),contentAlignment=Alignment.Center){
                        Text(institutionInitials(account),color=accent,fontSize=11.sp,fontFamily=FontFamily.Monospace)
                    }
                }
                Spacer(Modifier.weight(1f))
                if(indicator.isNotEmpty())Text(indicator,fontSize=10.sp,color=if(account.isLiability)rose else muted,maxLines=1)
                Box{
                    IconButton(onClick={menu=true},modifier=Modifier.size(36.dp)){
                        Icon(Icons.Filled.MoreVert,"Actions for ${account.name}",Modifier.size(17.dp),tint=muted)
                    }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        fun choose(action:PortfolioAction){menu=false;onAction(action)}
                        DropdownMenuItem(text={Text("Activity")},onClick={menu=false;onOpen()})
                        if(account.type=="INVESTMENT")
                            DropdownMenuItem(text={Text(if(account.valueTracked)"Update value / contributions" else "Track deposits + total value")},onClick={choose(PortfolioAction.INVESTMENT)})
                        DropdownMenuItem(text={Text("Private account details")},onClick={choose(PortfolioAction.DETAILS)})
                        DropdownMenuItem(text={Text("Reconcile balance")},onClick={choose(PortfolioAction.CHECK)})
                        DropdownMenuItem(text={Text("Edit account")},onClick={choose(PortfolioAction.EDIT)})
                        DropdownMenuItem(text={Text(if(account.archived)"Restore account" else "Archive account")},onClick={choose(PortfolioAction.ARCHIVE)})
                        DropdownMenuItem(text={Text("Delete account",color=rose)},onClick={choose(PortfolioAction.DELETE)})
                    }
                }
            }
            Text(account.name,fontSize=14.sp,fontWeight=FontWeight.SemiBold,minLines=2,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text(accountTypeLabel(account)+(if(value.partial&&value.holdingCount>0)" · Partial" else ""),fontSize=11.sp,color=muted,maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(moneyForCurrency(value.value,value.currency),fontSize=18.sp,fontFamily=FontFamily.Monospace,
                fontWeight=FontWeight.Medium,color=if(account.isLiability)rose else UiPalette.text)
            Box(Modifier.fillMaxWidth().heightIn(min=32.dp)){
            if(value.trend.size>=2){
                Column(verticalArrangement=Arrangement.spacedBy(2.dp)){
                MiniLedgerLine(value.trend,color=if(account.isLiability)rose else mint,modifier=Modifier.fillMaxWidth().height(20.dp))
                Text("Ledger changes",fontSize=9.sp,color=muted)
                }
            }else{
                Text(if(value.partial)"FX rate needed" else if(account.valueTracked)"Value · ${StatementDates.localDay(account.updatedAt)}" else "Saved ${StatementDates.localDay(account.updatedAt)}",
                    fontSize=10.sp,color=muted,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.align(Alignment.BottomStart))
            }
            }
        }
    }
}

@Composable
internal fun MiniLedgerLine(values:List<Long>,color:Color,modifier:Modifier=Modifier){
    if(values.size<2)return
    Canvas(modifier){
        val low=values.minOrNull()!!.toDouble()
        val high=values.maxOrNull()!!.toDouble()
        val range=(high-low).coerceAtLeast(1.0)
        val inset=2.dp.toPx()
        val path=Path()
        values.forEachIndexed{index,value->
            val x=inset+(size.width-inset*2)*index/(values.size-1)
            val y=size.height-inset-((value.toDouble()-low)/range*(size.height-inset*2)).toFloat()
            if(index==0)path.moveTo(x,y)else path.lineTo(x,y)
        }
        drawPath(path,color,style=Stroke(width=1.7.dp.toPx(),cap=StrokeCap.Round))
    }
}

@Composable
internal fun AccountSpendingPanel(rows:List<SpendingByAccount.Row>,month:String,onTransaction:(Transaction)->Unit){
    var outflow by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<SpendingByAccount.Row?>(null) }
    val sorted=rows.sortedWith(compareByDescending<SpendingByAccount.Row>{if(outflow)it.outflow else it.expenses}.thenBy{it.name})
    FinanceCard("Spending by account · $month"){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            FilterChip(selected=!outflow,onClick={outflow=false},label={Text("Net expenses")})
            FilterChip(selected=outflow,onClick={outflow=true},label={Text("Money out")})
        }
        Text(if(outflow)"Posted outgoing amounts, including transfers and card payments. Do not add these to expenses." else "Purchases + fees − refunds. Transfers and internal investment trades excluded.",color=muted,fontSize=11.sp)
        if(sorted.isEmpty())Text("No accounts or posted spending yet.",color=muted,fontSize=12.sp)
        val max=sorted.maxOfOrNull{if(outflow)it.outflow else it.expenses}?.coerceAtLeast(1L)?:1L
        sorted.forEach { row ->
            val number=if(outflow)row.outflow else row.expenses
            val missing=if(outflow)row.outflowMissing else row.expenseMissing
            Column(Modifier.fillMaxWidth().clickable{detail=row}.padding(vertical=3.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Column(Modifier.weight(1f)){
                        Text(row.name,fontSize=13.sp,fontWeight=FontWeight.Medium)
                        Text((row.account?.let(::accountTypeLabel)?:"Needs account assignment")+if(missing>0)" · $missing unconverted" else "",fontSize=10.sp,color=muted)
                    }
                    Text(cad(number),fontFamily=FontFamily.Monospace,fontSize=13.sp,color=if(number<0)mint else UiPalette.text)
                    Text("›",color=muted)
                }
                if(number>0)LinearProgressIndicator(progress={(number.toDouble()/max).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(3.dp),color=mint,trackColor=UiPalette.track)
            }
        }
        if(!outflow&&rows.isNotEmpty()){
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Total net expenses",fontWeight=FontWeight.Medium);Text(cad(rows.sumOf{it.expenses}),fontWeight=FontWeight.SemiBold)}
        }
    }
    detail?.let{row->
        val entries=(if(outflow)row.outflowRows else row.expenseRows).sortedByDescending{it.occurredAt}
        AlertDialog(onDismissRequest={detail=null},title={Text(row.name+" · "+month)},text={
            Column(verticalArrangement=Arrangement.spacedBy(UiPalette.space(6,3))){
                Text((if(outflow)"Money out: " else "Net expenses: ")+cad(if(outflow)row.outflow else row.expenses),fontWeight=FontWeight.SemiBold)
                if((if(outflow)row.outflowMissing else row.expenseMissing)>0)Text("Some transactions are missing CAD exchange rates.",color=UiPalette.warning,fontSize=11.sp)
                if(entries.isEmpty())Text("No posted transactions for this view.",color=muted)
                LazyColumn(Modifier.heightIn(max=390.dp),verticalArrangement=Arrangement.spacedBy(UiPalette.space(6,3))){
                    items(entries,key={it.id}){tx->
                        Row(Modifier.fillMaxWidth().clickable{detail=null;onTransaction(tx)}.padding(vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            Column(Modifier.weight(1f)){
                                Text(tx.merchant,fontSize=13.sp)
                                Text("${StatementDates.localDay(tx.occurredAt)} · ${tx.kind}",fontSize=10.sp,color=muted)
                            }
                            Text(moneyForCurrency(if(!outflow&&tx.kind=="REFUND")-tx.amountMinor else tx.amountMinor,tx.currency),fontSize=12.sp,fontFamily=FontFamily.Monospace)
                        }
                        HorizontalDivider(color=UiPalette.outline.copy(alpha=.05f))
                    }
                }
            }
        },confirmButton={TextButton(onClick={detail=null}){Text("Close")}})
    }
}
