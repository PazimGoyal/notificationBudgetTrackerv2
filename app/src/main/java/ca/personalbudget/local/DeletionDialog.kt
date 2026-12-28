package ca.personalbudget.local

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ca.personalbudget.local.data.*

internal data class DeleteRequest(val ids:List<Long>,val title:String="Delete transaction?",
                                  val reverseCoveredDefault:Boolean=true)

/** Display the exact accounting consequences of deleting, before modifying anything. */
@Composable
internal fun TransactionDeletionDialog(request:DeleteRequest,rows:List<Transaction>,accounts:List<FinancialAccount>,
                                       onDismiss:()->Unit,onConfirm:(Boolean,Boolean,TransactionDeletion.Plan)->Unit) {
    var reverseCovered by remember(request){mutableStateOf(request.reverseCoveredDefault)}
    var includeLinked by remember(request){mutableStateOf(false)}
    val linkedExtras=remember(rows,request) {
        val byId=rows.associateBy{it.id}
        val selected=request.ids.toSet()
        selected.mapNotNull{byId[it]}.mapNotNull{ActivityEntries.counterpart(it,byId)?.id}.distinct().count{it !in selected}
    }
    val result=remember(request,rows,accounts,reverseCovered,includeLinked) {
        runCatching{TransactionDeletion.plan(request.ids,rows,accounts,reverseCovered,includeLinked)}
    }
    val plan=result.getOrNull()
    AlertDialog(onDismissRequest=onDismiss,title={Text(request.title)},text={
        Column(Modifier.heightIn(max=510.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(plan==null)Text("Could not calculate a safe balance adjustment. "+(result.exceptionOrNull()?.message?:""),color=MaterialTheme.colorScheme.error)
            else {
                Text("Permanently delete ${plan.deleted.size} transaction(s)?",fontWeight=FontWeight.SemiBold)
                if(plan.deleted.size==1)plan.deleted.first().let{Text(it.merchant+" · "+moneyForCurrency(it.amountMinor,it.currency),style=MaterialTheme.typography.bodySmall)}
                if(linkedExtras>0)Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(checked=includeLinked,onCheckedChange={includeLinked=it})
                    Column(Modifier.weight(1f)){
                        Text("Also delete linked counterpart(s)")
                        Text("$linkedExtras linked record(s) outside your selection.",style=MaterialTheme.typography.bodySmall)
                    }
                }
                if(plan.retainedForReview.isNotEmpty())Text("${plan.retainedForReview.size} linked record(s) will remain and return to Review. Their live balance effects are removed until posted again.",style=MaterialTheme.typography.bodySmall,color=Color(0xFFFFD18A))
                if(plan.coveredCount>0) {
                    HorizontalDivider()
                    Text("${plan.coveredCount} posted record(s) are already included in a saved account balance.",style=MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked=reverseCovered,onCheckedChange={reverseCovered=it})
                        Column(Modifier.weight(1f)){
                            Text("Reverse included amounts")
                            Text("Adjust the saved balance as well as removing the records.",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Leave this off when removing duplicate/history records that never changed your real bank balance. Live ledger movements are reversed either way.",style=MaterialTheme.typography.bodySmall,color=Color(0xFFB0B5BA))
                }
                HorizontalDivider()
                Text("Balance after deletion",fontWeight=FontWeight.SemiBold)
                if(plan.impacts.isEmpty())Text("No assigned account balances will change.",style=MaterialTheme.typography.bodySmall)
                plan.impacts.forEach{impact->
                    Column(verticalArrangement=Arrangement.spacedBy(3.dp)){
                        Text(impact.account.name+(if(impact.account.isLiability)" · amount owed" else ""),fontWeight=FontWeight.Medium)
                        Text(moneyForCurrency(impact.before,impact.account.currency)+" → "+moneyForCurrency(impact.after,impact.account.currency),
                            color=if(impact.before==impact.after)Color(0xFFB0B5BA)else Color(0xFF5EEAD4),style=MaterialTheme.typography.bodyMedium)
                        if(impact.snapshotChanged)Text("Saved balance correction: "+moneyForCurrency(impact.snapshotAfter,impact.account.currency),style=MaterialTheme.typography.bodySmall)
                        else if(impact.coveredDeleted>0&&!reverseCovered)Text("Saved bank balance preserved.",style=MaterialTheme.typography.bodySmall)
                    }
                }
                if(plan.noBalanceEffectCount>0) Text("${plan.noBalanceEffectCount} unposted, unassigned, or non-ledger record(s) have no balance effect.",style=MaterialTheme.typography.bodySmall,color=Color(0xFFB0B5BA))
                plan.errors.forEach{Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)}
                Text("This cannot be undone.",style=MaterialTheme.typography.bodySmall)
            }
        }
    },confirmButton={TextButton(enabled=plan!=null&&plan.deleted.isNotEmpty()&&plan.errors.isEmpty(),onClick={
        plan?.let{onConfirm(reverseCovered,includeLinked,it)}
    }){Text("Delete permanently",color=MaterialTheme.colorScheme.error)}},dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}})
}
