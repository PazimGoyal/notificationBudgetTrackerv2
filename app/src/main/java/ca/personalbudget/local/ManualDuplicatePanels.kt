package ca.personalbudget.local

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import ca.personalbudget.local.reconcile.AutomaticDuplicates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Explicit selection does not depend on the automatic candidate detector. */
@Composable
internal fun ManualDuplicateDialog(
    data:BudgetData,dao:TransactionDao,fromId:Long?,targetId:Long?,
    close:()->Unit,onMerged:(Long,Int)->Unit
){
    var firstId by remember(fromId,targetId){mutableStateOf(fromId)}
    var secondId by remember(fromId,targetId){mutableStateOf(targetId)}
    var search by remember{mutableStateOf("")}
    var rememberPattern by remember{mutableStateOf(true)}
    var working by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    val first=data.transactions.firstOrNull{it.id==firstId}
    val second=data.transactions.firstOrNull{it.id==secondId}
    val pairValid=first!=null&&second!=null&&AutomaticDuplicates.manualCompatible(first,second)
    val preferredId=if(first!=null&&second!=null){
        listOf(first,second).sortedWith(compareByDescending<Transaction>{it.accountId!=null}
            .thenByDescending{it.status=="POSTED"}.thenByDescending{it.userConfirmed}.thenBy{it.id}).first().id
    }else null
    var selectedKeeper by remember(firstId,secondId){mutableStateOf(preferredId)}
    val keeper=if(selectedKeeper==first?.id)first else second
    val copy=if(selectedKeeper==first?.id)second else first
    val candidates=remember(data.transactions,first,search){
        data.transactions.asSequence()
            .filter(AutomaticDuplicates::manualEligible)
            .filter{first==null||AutomaticDuplicates.manualCompatible(first,it)}
            .filter{row->
                val term=search.trim()
                term.isEmpty()||listOf(row.merchant,row.sourceAccount,row.rawText,
                    moneyForCurrency(row.amountMinor,row.currency),StatementDates.localDay(row.occurredAt).toString())
                    .any{it.contains(term,true)}||Money.parse(term)==row.amountMinor
            }.sortedWith(compareByDescending<Transaction>{first!=null&&it.amountMinor==first.amountMinor}
                .thenByDescending{first?.accountId!=null&&it.accountId==first.accountId}
                .thenByDescending{if(first==null)0.0 else AutomaticDuplicates.merchantSimilarity(first.merchant,it.merchant)}
                .thenBy{if(first==null)Long.MAX_VALUE-it.occurredAt else abs(it.occurredAt-first.occurredAt)}
                .thenByDescending{it.occurredAt}).toList()
    }
    AlertDialog(onDismissRequest={if(!working)close()},title={Text("Mark as duplicate")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                if(firstId!=null&&first==null||secondId!=null&&second==null){
                    Text("One of the selected records was merged or removed. Choose again.",color=UiPalette.warning,fontSize=12.sp)
                    TextButton(onClick={firstId=null;secondId=null;search="";error=null}){Text("Choose again")}
                }else if(!pairValid){
                    Text(if(first==null)"Choose the first transaction." else "Find the other copy, even if the description or date is different.",fontSize=12.sp,color=UiPalette.muted)
                    first?.let{row->
                        ManualDuplicateRecord(row,data)
                        TextButton(onClick={firstId=null;secondId=null;search="";error=null}){Text("Change first transaction")}
                    }
                    OutlinedTextField(search,{search=it},label={Text("Search merchant, amount, account or date")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    if(candidates.isEmpty())Text("No compatible transactions found. Linked transfers, pending holds and different accounts cannot be merged.",fontSize=12.sp,color=UiPalette.muted)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max=300.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                        items(candidates,key={it.id}){row->
                            Surface(onClick={
                                if(first==null){firstId=row.id;search=""}else secondId=row.id
                                error=null
                            },shape=RoundedCornerShape(10.dp),color=UiPalette.inset,modifier=Modifier.fillMaxWidth()){
                                Column(Modifier.padding(9.dp)){ManualDuplicateRecord(row,data)}
                            }
                        }
                    }
                }else{
                    Text("Choose which original to retain in Activity. The other will be archived and can be separated later.",fontSize=12.sp,color=UiPalette.muted)
                    listOfNotNull(first,second).forEach{row->
                        val other=if(row.id==firstId)second else first
                        val canKeep=row.accountId!=null||other?.accountId==null
                        Surface(onClick={selectedKeeper=row.id;error=null},enabled=canKeep&&!working,
                            color=UiPalette.inset,shape=RoundedCornerShape(10.dp),modifier=Modifier.fillMaxWidth()){
                            Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                                RadioButton(selected=selectedKeeper==row.id,onClick={selectedKeeper=row.id;error=null},enabled=canKeep&&!working)
                                Column(Modifier.weight(1f)){
                                    ManualDuplicateRecord(row,data)
                                    Text(if(!canKeep)"Unassigned · keep the mapped account" else if(selectedKeeper==row.id)"RETAIN" else "ARCHIVE COPY",
                                        fontSize=10.sp,color=if(selectedKeeper==row.id)UiPalette.accent else UiPalette.muted)
                                }
                            }
                        }
                    }
                    if(first?.amountMinor!=second?.amountMinor)Text("Different amounts. Only the retained amount will count. No matching rule will be learned from this pair.",fontSize=12.sp,color=UiPalette.warning)
                    else if(keeper?.status!="POSTED"&&copy?.status=="POSTED")Text("The retained record is not posted. It will need approval before counting in your balance.",fontSize=12.sp,color=UiPalette.warning)
                    if(data.duplicateDismissals.any{it==DuplicateDismissal.of(requireNotNull(firstId),requireNotNull(secondId))})
                        Text("This pair was previously kept distinct. Confirming now overrides that decision for this pair.",fontSize=12.sp,color=UiPalette.warning)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(rememberPattern,{rememberPattern=it},enabled=!working&&first?.amountMinor==second?.amountMinor)
                        Column(Modifier.weight(1f)){
                            Text("Remember this matching pattern",fontSize=13.sp)
                            Text("Learn merchant aliases for these sources and account when evidence is sufficient. Future matches still require equal amounts and nearby dates.",fontSize=11.sp,color=UiPalette.muted)
                        }
                    }
                    TextButton(onClick={secondId=null;search="";error=null},enabled=!working){Text("Choose another copy")}
                }
                error?.let{Text(it,color=UiPalette.danger,fontSize=12.sp)}
            }
        },
        confirmButton={
            Button(enabled=pairValid&&keeper!=null&&copy!=null&&!working&&
                (keeper.accountId!=null||copy.accountId==null),onClick={
                val retained=keeper?:return@Button;val archived=copy?:return@Button
                working=true;error=null
                scope.launch{
                    try{
                        val additional=dao.manuallyMergeDuplicate(retained,archived,rememberPattern)
                        val latest=dao.transactionById(retained.id)?.id
                            ?:dao.receipt(retained.externalFingerprint)?.transactionId
                            ?:retained.id
                        onMerged(latest,additional)
                    }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Unable to merge. Keep the record with saved details."}
                    finally{working=false}
                }
            }){Text(if(working)"Merging…" else "Merge & keep selected")}
        },dismissButton={TextButton(onClick=close,enabled=!working){Text("Cancel")}})
}

@Composable
private fun ManualDuplicateRecord(row:Transaction,data:BudgetData){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){
            Text(row.merchant,fontSize=13.sp,fontWeight=FontWeight.SemiBold,maxLines=2)
            Text(row.sourceAccount+" · "+sourceLabel(row,data.notificationChannels[row.id].orEmpty()),fontSize=10.sp,color=UiPalette.muted,maxLines=2)
            Text(SimpleDateFormat("MMM d, yyyy HH:mm",Locale.CANADA).format(Date(row.occurredAt))+" · "+row.status.replace('_',' '),fontSize=10.sp,color=UiPalette.muted)
        }
        Text(moneyForCurrency(row.amountMinor,row.currency),fontSize=13.sp,fontWeight=FontWeight.SemiBold)
    }
}

@Composable
internal fun DuplicateLearningPanel(data:BudgetData,dao:TransactionDao){
    val scope=rememberCoroutineScope()
    val patterns=data.duplicateMerges.filter{!it.automatic&&it.learnedRule()!=null}.distinctBy{it.learningJson}
    var error by remember{mutableStateOf<String?>(null)}
    Text("Learned matching rules · ${patterns.size}",fontWeight=FontWeight.SemiBold,fontSize=14.sp)
    Text("Rules are local to this device and backed up with transaction history. Separating a learned match disables its pattern; the exact rejected pair remains distinct.",fontSize=11.sp,color=UiPalette.muted)
    if(patterns.isEmpty())Text("Manually merge two copies from different identifiable sources to teach the app.",fontSize=12.sp,color=UiPalette.muted)
    patterns.forEach{merge->
        val rule=merge.learnedRule()?:return@forEach
        Surface(color=UiPalette.inset,shape=RoundedCornerShape(10.dp),modifier=Modifier.fillMaxWidth()){
            Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Text(rule.leftMerchant+" ↔ "+rule.rightMerchant,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                Text(mergeSource(rule.leftSource)+" ↔ "+mergeSource(rule.rightSource),fontSize=11.sp,color=UiPalette.muted)
                Text((data.accounts.firstOrNull{it.id==rule.accountId}?.name?:"Previous account")+" · "+rule.currency+" · "+rule.direction.lowercase(Locale.ROOT),fontSize=10.sp,color=UiPalette.muted)
                TextButton(onClick={scope.launch{
                    try{dao.forgetDuplicatePattern(merge.learningJson)}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Couldn't forget rule"}
                }}){Text("Forget rule")}
            }
        }
    }
    error?.let{Text(it,color=UiPalette.danger,fontSize=11.sp)}
}
