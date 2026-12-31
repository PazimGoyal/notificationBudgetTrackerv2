package ca.personalbudget.local

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun sourceLabel(tx:Transaction,channels:List<String>):String{
    val fingerprint=tx.externalFingerprint.lowercase(java.util.Locale.ROOT)
    val apps=ca.personalbudget.local.reconcile.NotificationDuplicates.sources(tx,channels)
    val appLabels=ca.personalbudget.local.capture.CaptureSources.options.filter{it.second in apps}.map{it.first}
    val labels=channels.mapNotNull{channel->
        val key=channel.uppercase(java.util.Locale.ROOT)
        when{
            key.contains("CSV")->"CSV"
            key.contains("GMAIL")||key.contains("EMAIL")->"Email"
            key.contains("WALLET")->"Google Wallet"
            key.contains("NOTIFICATION")->"Notification"
            key.contains("SCREENSHOT")||key.contains("PDF")||key.contains("OCR")->"OCR"
            key.contains("MANUAL")->"Manual"
            else->null
        }
    }.toMutableList()
    when{
        fingerprint.startsWith("manual:")->labels.add("Manual")
        fingerprint.startsWith("csv:")->labels.add("CSV")
        fingerprint.startsWith("notification:")->labels.add("Notification")
        fingerprint.startsWith("gmail:")||fingerprint.startsWith("email:")->labels.add("Email")
        fingerprint.startsWith("screenshot:")||fingerprint.startsWith("pdf:")->labels.add("OCR")
    }
    return (appLabels+labels).distinct().joinToString(" · ").ifBlank{"Imported / local"}
}

@Composable
internal fun QuickReviewDialog(tx:Transaction,data:BudgetData,dao:TransactionDao,close:()->Unit,edit:()->Unit,
    duplicate:()->Unit,transfer:()->Unit,noLink:(()->Unit)?,manualDuplicate:()->Unit,onApproved:()->Unit,saveRoute:suspend (CaptureRule)->Unit){
    val account=data.accounts.firstOrNull{it.id==tx.accountId}
    var category by remember(tx.id){mutableStateOf(tx.category)}
    var search by remember(tx.id){mutableStateOf("")}
    var showPicker by remember(tx.id){mutableStateOf(false)}
    var busy by remember(tx.id){mutableStateOf(false)}
    var error by remember(tx.id){mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    val eligible=QuickReview.canApprove(tx,account)
    val source=ca.personalbudget.local.reconcile.NotificationDuplicates.sources(tx,data.notificationChannels[tx.id].orEmpty()).singleOrNull()
    val canAssign=tx.accountId==null&&tx.status=="REVIEW"&&!tx.userConfirmed&&source!=null
    var chosenAccount by remember(tx.id){mutableStateOf("")}
    var rememberRoute by remember(tx.id){mutableStateOf(false)}
    val last4=Regex("""(?<!\d)\d{4}(?!\d)""").findAll(tx.rawText).map{it.value}.distinct()
        .filter{ca.personalbudget.local.capture.CaptureRouting.maskedMatch(tx.rawText,it)}.toList().singleOrNull()

    val categories=data.categories.sortedBy{it.name.lowercase(java.util.Locale.ROOT)}
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("Review transaction")},text={
        Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(9.dp)){
            Text(tx.merchant,fontWeight=FontWeight.SemiBold,fontSize=19.sp)
            Text((if(tx.direction=="INFLOW")"+" else "−")+moneyForCurrency(tx.amountMinor,tx.currency),fontSize=25.sp,color=UiPalette.accent)
            Detail("Account",account?.name?:tx.sourceAccount)
            Detail("Date",StatementDates.localDay(tx.occurredAt).toString())
            Detail("Type",tx.kind.replace('_',' '))
            Detail("Source",sourceLabel(tx,data.notificationChannels[tx.id].orEmpty()))
            Detail("Status",if(tx.status=="POSTED"&&tx.userConfirmed)"Reviewed" else tx.status.replace('_',' '))
            if(canAssign){
                Choice("Assign account",chosenAccount,listOf("" to "Choose account")+data.accounts.filter{!it.archived&&it.currency.equals(tx.currency,true)}.map{it.id to it.name}){chosenAccount=it}
                if(last4!=null)Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(rememberRoute,{rememberRoute=it});Text("Remember masked account ending $last4 for this source",fontSize=12.sp)
                }
                OutlinedButton(enabled=chosenAccount.isNotBlank()&&!busy,onClick={
                    val selected=data.accounts.firstOrNull{it.id==chosenAccount}?:return@OutlinedButton
                    busy=true;error=null;scope.launch{
                        try{
                            require(dao.repairNotificationReview(tx.id,tx.copy(accountId=selected.id,sourceAccount=selected.name))){"Record changed; open full Edit to assign it."}
                            dao.reconcileAutomaticDuplicates()
                            if(rememberRoute&&last4!=null&&source!=null)saveRoute(CaptureRule(java.util.UUID.randomUUID().toString(),source,"MASKED_LAST4",last4,selected.id,"","",""))
                            onApproved()
                        }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Could not assign account."}
                        finally{busy=false}
                    }
                }){Text("Assign & keep in Review")}
            }
            if(eligible){
                OutlinedButton(onClick={showPicker=!showPicker},modifier=Modifier.fillMaxWidth(),enabled=!busy){Text("Category: $category")}
                if(showPicker){
                    OutlinedTextField(search,{search=it},label={Text("Search categories")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    categories.filter{it.name.contains(search,true)}.take(20).forEach{c->
                        TextButton(onClick={category=c.name;showPicker=false},modifier=Modifier.fillMaxWidth()){Text(c.name)}
                    }
                }
                if(data.planning.splits.any{it.transactionId==tx.id})Text("Existing split allocations are preserved.",fontSize=12.sp,color=UiPalette.muted)
                Text(if(tx.status=="POSTED")"Mark reviewed without changing its amount or account." else "Approve this record only after confirming it is a genuine posted transaction.",fontSize=12.sp,color=UiPalette.muted)
            }else{
                Text(QuickReview.reason(tx,account),color=UiPalette.warning,fontSize=12.sp)
                if(tx.status=="DUPLICATE_REVIEW")OutlinedButton(onClick=duplicate){Text("Resolve duplicates")}
                if(tx.kind in setOf("TRANSFER","CARD_PAYMENT")||tx.transferGroupId!=null)OutlinedButton(onClick=transfer){Text("Review transfer")}
                noLink?.let{TextButton(onClick=it){Text("No link needed")}}
            }
            error?.let{Text(it,color=MaterialTheme.colorScheme.error,fontSize=12.sp);TextButton(onClick=duplicate){Text("Find duplicates")}}
            if(ca.personalbudget.local.reconcile.AutomaticDuplicates.manualEligible(tx))
                OutlinedButton(onClick=manualDuplicate,enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Mark as duplicate of…")}
            TextButton(onClick=edit,enabled=!busy){Text("Edit all transaction fields")}
        }
    },confirmButton={
        if(eligible)Button(enabled=!busy&&categories.any{it.name==category},onClick={
            busy=true;error=null;scope.launch{
                try{dao.approveQuickReview(tx,category);onApproved()}
                catch(e:CancellationException){throw e}
                catch(e:Exception){error=e.message?:"Could not approve."}
                finally{busy=false}
            }
        }){Text(if(busy)"Saving…" else if(tx.status=="POSTED")"Mark reviewed" else "Approve")}
        else TextButton(onClick=edit){Text("Edit")}
    },dismissButton={TextButton(onClick=close,enabled=!busy){Text("Close")}})
}

@Composable
internal fun ReviewInboxDialog(data:BudgetData,close:()->Unit,onReview:(Transaction)->Unit,onDuplicates:()->Unit,onTransfers:()->Unit,onCapture:()->Unit){
    var mode by remember{mutableStateOf("Needs review")}
    val modes=listOf("Needs review","Duplicates","Pending","Unconfirmed posted")
    val review=data.transactions.filter{it.status=="REVIEW"}
    val duplicate=data.transactions.filter{it.status=="DUPLICATE_REVIEW"}
    val pending=data.transactions.filter{it.status=="PENDING"}
    val unconfirmed=data.transactions.filter{it.status=="POSTED"&&!it.userConfirmed&&it.transferGroupId==null}
    val rows=when(mode){modes[1]->duplicate;modes[2]->pending;modes[3]->unconfirmed;else->review}.sortedByDescending{it.occurredAt}
    AlertDialog(onDismissRequest=close,title={Text("Review inbox")},text={
        Column(Modifier.heightIn(max=550.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Choice("Queue",mode,modes.zip(listOf(review,duplicate,pending,unconfirmed)).map{(label,list)->label to "$label · ${list.size}"}){mode=it}
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(onClick=onDuplicates){Text("Duplicates")}
                TextButton(onClick=onTransfers){Text("Transfers")}
                TextButton(onClick=onCapture){Text("Capture log")}
            }
            if(rows.isEmpty())Text("You're caught up in this queue.",color=UiPalette.accent)
            LazyColumn(Modifier.heightIn(max=390.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                items(rows,key={it.id}){tx->
                    Column(Modifier.fillMaxWidth().clickable{onReview(tx)}.padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){Text(tx.merchant,fontWeight=FontWeight.Medium);Text(tx.sourceAccount+" · "+tx.category,fontSize=11.sp,color=UiPalette.muted)}
                            Text(moneyForCurrency(tx.amountMinor,tx.currency),color=UiPalette.accent)
                        }
                        Text(StatementDates.localDay(tx.occurredAt).toString()+" · "+sourceLabel(tx,data.notificationChannels[tx.id].orEmpty()),color=UiPalette.muted,fontSize=10.sp)
                    }
                    HorizontalDivider()
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
}

/** A deliberate horizontal swipe opens a non-destructive action; vertical scroll remains native. */
internal fun Modifier.reviewSwipe(enabled:Boolean,review:()->Unit,edit:()->Unit):Modifier = composed {
    val onReview by rememberUpdatedState(review)
    val onEdit by rememberUpdatedState(edit)
    if(!enabled)this else pointerInput(enabled){
        var distance=0f
        detectHorizontalDragGestures(onDragStart={distance=0f},onDragCancel={distance=0f},
            onDragEnd={
                val threshold=72.dp.toPx()
                if(distance>threshold)onReview() else if(distance< -threshold)onEdit()
                distance=0f
            }){change,delta->change.consume();distance+=delta}
    }
}
