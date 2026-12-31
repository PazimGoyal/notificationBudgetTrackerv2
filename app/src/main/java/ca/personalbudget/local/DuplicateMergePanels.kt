package ca.personalbudget.local

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.capture.CaptureSources
import ca.personalbudget.local.data.DuplicateMerge
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.reconcile.NotificationDuplicates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun mergeDate(at:Long)=SimpleDateFormat("MMM d, yyyy HH:mm",Locale.CANADA).format(Date(at))
internal fun mergeSource(channel:String):String=when {
    channel.startsWith(NotificationDuplicates.PREFIX)->CaptureSources.options.firstOrNull{it.second==channel.removePrefix(NotificationDuplicates.PREFIX)}?.first?:"Bank notification"
    channel=="GMAIL"->"Gmail"
    channel=="CSV"->"CSV statement"
    channel=="SCREENSHOT"->"Screenshot"
    channel=="PDF"->"PDF statement"
    channel=="MANUAL"->"Manual entry"
    channel=="LEGACY"->"Earlier import"
    channel=="NOTIFICATION"->"Notification"
    else->channel
}

/** Compact, individually reversible copy. The raw source is expanded on demand. */
@Composable
internal fun DuplicateMergeCard(vm:BudgetViewModel,merge:DuplicateMerge,keeper:Transaction?,openKeeper:(()->Unit)?=null){
    val original=remember(merge.originalJson){merge.original()}
    var expanded by remember(merge.id){mutableStateOf(false)}
    var confirming by remember(merge.id){mutableStateOf(false)}
    var working by remember(merge.id){mutableStateOf(false)}
    var error by remember(merge.id){mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    val source=remember(merge.channelsJson){merge.channels().map(::mergeSource).distinct().joinToString(" + ").ifBlank{"Earlier record"}}
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(12.dp),color=UiPalette.inset){
        Column(Modifier.padding(UiPalette.space(12,8)),verticalArrangement=Arrangement.spacedBy(UiPalette.space(6,3))){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(if(merge.automatic)"AUTO MERGED" else "MANUALLY MERGED",color=UiPalette.accent,fontSize=10.sp,fontWeight=FontWeight.SemiBold)
                Text(mergeDate(merge.mergedAt),color=UiPalette.muted,fontSize=9.sp)
            }
            if(openKeeper!=null&&keeper!=null){
                Text("Kept: "+keeper.merchant,color=UiPalette.text,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                Text(keeper.sourceAccount+" · "+moneyForCurrency(keeper.amountMinor,keeper.currency),color=UiPalette.muted,fontSize=11.sp)
                TextButton(onClick=openKeeper,contentPadding=PaddingValues(0.dp)){Text("Open retained transaction",fontSize=11.sp)}
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Column(Modifier.weight(1f)){
                    Text(original.merchant,fontWeight=FontWeight.SemiBold,fontSize=13.sp)
                    Text(original.sourceAccount+" · "+source,color=UiPalette.muted,fontSize=10.sp)
                    Text(mergeDate(original.occurredAt)+" · "+original.status,color=UiPalette.muted,fontSize=10.sp)
                }
                Text(moneyForCurrency(original.amountMinor,original.currency),fontWeight=FontWeight.SemiBold,fontSize=13.sp)
            }
            Text(merge.reason,color=UiPalette.muted,fontSize=10.sp)
            if(merge.learnedRule()!=null)Text(if(merge.automatic)"Applied your learned matching rule" else "Taught a reusable matching rule",color=UiPalette.accent,fontSize=10.sp)
            if(expanded){
                Detail("Category",original.category)
                Detail("Type / direction",original.kind+" / "+original.direction)
                Text("Original source text",color=UiPalette.muted,fontSize=10.sp)
                Text(original.rawText.ifBlank{"No source text saved."},fontSize=11.sp)
            }
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(onClick={expanded=!expanded},contentPadding=PaddingValues(horizontal=4.dp)){Text(if(expanded)"Hide source" else "View source",fontSize=11.sp)}
                TextButton(onClick={confirming=true},enabled=!working&&keeper!=null,contentPadding=PaddingValues(horizontal=4.dp)){
                    Text(if(working)"Separating…" else "Separate",color=UiPalette.warning,fontSize=11.sp)
                }
            }
            error?.let{Text(it,color=UiPalette.danger,fontSize=11.sp)}
        }
    }
    if(confirming)AlertDialog(onDismissRequest={confirming=false},title={Text("Separate this transaction?")},
        text={Text("Restore "+original.merchant+" · "+moneyForCurrency(original.amountMinor,original.currency)+
            " as its own transaction and remember that it is not the same as the retained record. Posted amounts will be counted separately; unresolved entries return to Review."+
            if(merge.learnedRule()!=null)" This also disables the learned matching pattern." else "")},
        confirmButton={TextButton(onClick={
            confirming=false;working=true;error=null
            scope.launch{
                try{vm.dao.separateDuplicateMerge(merge.id)}
                catch(e:CancellationException){throw e}
                catch(e:Exception){error=e.message?:"Could not separate this source."}
                finally{working=false}
            }
        }){Text("Separate and keep distinct")}},dismissButton={TextButton(onClick={confirming=false}){Text("Cancel")}})
}

@Composable
internal fun MergedSourcesSection(vm:BudgetViewModel,tx:Transaction,data:BudgetData){
    val merges=data.duplicateMerges.filter{it.keeperId==tx.id}
    if(merges.isNotEmpty()){
        FinanceCard("Merged sources · ${merges.size}"){
            Text("One ledger transaction. Each merged original remains available below.",color=UiPalette.muted,fontSize=11.sp)
            var retainedSource by remember(tx.id){mutableStateOf(false)}
            TextButton(onClick={retainedSource=!retainedSource}){Text(if(retainedSource)"Hide retained source" else "View retained source")}
            if(retainedSource)Text(tx.rawText.ifBlank{"No source text saved."},fontSize=11.sp)
            merges.forEach{merge->key(merge.id){DuplicateMergeCard(vm,merge,tx)}}
        }
    }
    // Original versions concatenated text and discarded structured rows.
    // Display that evidence honestly, without offering a fabricated undo.
    if(tx.rawText.contains("\n[Merged")||tx.rawText.contains("\n[Source:")){
        var show by remember(tx.id){mutableStateOf(false)}
        TextButton(onClick={show=!show}){Text(if(show)"Hide older merge notes" else "Show older merge notes")}
        if(show){
            Text("Older versions saved these notes but not the full original records. They cannot be separated automatically.",color=UiPalette.warning,fontSize=11.sp)
            Text(tx.rawText,fontSize=11.sp)
        }
    }
}
