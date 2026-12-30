package ca.personalbudget.local

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.capture.*
import ca.personalbudget.local.data.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val warning get() = UiPalette.warning
private fun sourceLabel(id:String)=if(id=="GMAIL")"Gmail" else CaptureSources.options.firstOrNull{it.second==id}?.first?:id
private fun eventTime(at:Long)=if(at<=0)"Unknown time" else Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d · h:mm a"))

@Composable internal fun LatestCaptureResult(vm:BudgetViewModel,onOpen:()->Unit){
    val latest by vm.advancedDao.observeLatestCapture().collectAsState(initial=null)
    Surface(onClick=onOpen,color=UiPalette.panel,shape=androidx.compose.foundation.shape.RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()){
        Row(Modifier.padding(UiPalette.space(12,8)),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text("Capture history"+(latest?.let{" · "+it.status.replace('_',' ')}?:""),fontSize=12.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.Medium,color=UiPalette.accent)
                Text(latest?.let{CaptureAuditTrail.summary(it.detail).substringBefore('\n')}?:"See notification and duplicate results",fontSize=10.sp,color=UiPalette.muted,maxLines=2)
            }
            Text("View",fontSize=12.sp,color=UiPalette.accent)
        }
    }
}

@Composable internal fun CaptureInboxDialog(vm:BudgetViewModel,close:()->Unit,openActivity:()->Unit,openRetained:(Long)->Unit) {
    val records by vm.advancedDao.observeCaptureAudit().collectAsState(initial=emptyList())
    var filter by remember{mutableStateOf("All")}
    var source by remember{mutableStateOf("ALL")}
    var confirmClear by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    var message by remember{mutableStateOf<String?>(null)}
    val filtered=records.filter{(filter=="All"||it.status==filter||filter=="Duplicate activity"&&
        (it.status in setOf("MATCHED","REPLAYED","DUPLICATE_REVIEW","MATCHED_OR_REPLAYED","MIXED")||
            CaptureAuditTrail.links(it.detail).any{link->link.label.startsWith("MATCHED")||link.label.startsWith("REPLAY")||link.label.startsWith("DUPLICATE")}))
        &&(source=="ALL"||it.source==source)}
    AlertDialog(onDismissRequest=close,title={Text("Capture inbox")},text={
        Column(Modifier.heightIn(max=520.dp),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
            Text("Recent 1,500 selected-source events. Ignored security/summary alerts retain no content. Capture history is device-only.",style=MaterialTheme.typography.bodySmall)
            Choice("Status",filter,listOf("All","Duplicate activity","PROCESSED","REVIEW","DUPLICATE_REVIEW","MATCHED","REPLAYED","MIXED","MATCHED_OR_REPLAYED","IGNORED","FAILED").map{it to it.replace("_"," ")}){filter=it}
            Choice("Source",source,listOf("ALL" to "All")+(CaptureSources.options.map{(name,id)->id to name})+("GMAIL" to "Gmail")){source=it}
            Text("${filtered.size} events · ${records.count{it.status=="FAILED"}} failures",style=MaterialTheme.typography.bodySmall)
            message?.let{Text(it,color=warning,fontSize=12.sp)}
            LazyColumn(Modifier.weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
                items(filtered,key={it.id}){r->
                    FinanceCard(sourceLabel(r.source)+" · "+r.status.replace("_"," ")){
                        Text(eventTime(r.occurredAt)+" · attempts ${r.attempts}",style=MaterialTheme.typography.bodySmall)
                        Text(CaptureAuditTrail.summary(r.detail),style=MaterialTheme.typography.bodySmall,color=if(r.status=="FAILED"||r.status=="DUPLICATE_REVIEW")warning else MaterialTheme.colorScheme.onSurface)
                        CaptureAuditTrail.links(r.detail).forEach{link->
                            Text(link.label,style=MaterialTheme.typography.bodySmall,color=UiPalette.secondary)
                            TextButton(onClick={scope.launch{
                                val id=vm.dao.receipt(link.key)?.transactionId
                                if(id!=null&&vm.dao.transactionById(id)!=null){close();openRetained(id)}
                                else message="This record was deleted or the receipt no longer exists."
                            }}){Text("Open transaction")}
                        }
                        if(r.preview.isNotBlank())Text(r.preview.take(600),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if(filtered.isEmpty())item{Text("No matching events yet. Enable capture or import a Gmail label.",style=MaterialTheme.typography.bodySmall)}
            }
            TextButton(onClick={confirmClear=true}){Text("Clear inbox history")}
        }
    },confirmButton={TextButton(onClick=openActivity){Text("Open transactions")}},dismissButton={TextButton(onClick=close){Text("Close")}})
    if(confirmClear)AlertDialog(onDismissRequest={confirmClear=false},title={Text("Clear capture history?")},text={Text("Transactions and duplicate-prevention receipts will be kept.")},
        confirmButton={TextButton(onClick={vm.savePlanning{vm.advancedDao.clearCaptureAudit()};confirmClear=false}){Text("Clear")}},dismissButton={TextButton(onClick={confirmClear=false}){Text("Cancel")}})
}

@Composable internal fun CaptureRulesDialog(vm:BudgetViewModel,data:BudgetData,close:()->Unit) {
    var editing by remember{mutableStateOf<CaptureRule?>(null)}
    AlertDialog(onDismissRequest=close,title={Text("Capture automation rules")},text={
        Column(Modifier.heightIn(max=500.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
            Text("Route by masked last four digits or an exact text fragment. Choose All sources or a single bank/Gmail. Conflicting rules return to Review.",style=MaterialTheme.typography.bodySmall)
            Button(onClick={editing=CaptureRule(newId(),"ALL","MASKED_LAST4","",null,"","","")}){Text("Add rule")}
            data.advanced.captureRule.forEach{r->
                FinanceCard(sourceLabel(r.source)+" · "+r.pattern){
                    Text("Account: "+(data.accounts.firstOrNull{it.id==r.accountId}?.name?:if(r.accountId==null)"No override" else "Unavailable"),style=MaterialTheme.typography.bodySmall)
                    Text(listOf(r.merchant,r.category,r.kind).filter{it.isNotBlank()}.joinToString(" · ").ifBlank{"Routing only"},style=MaterialTheme.typography.bodySmall)
                    Row{TextButton(onClick={editing=r}){Text("Edit")};TextButton(onClick={vm.savePlanning{vm.advancedDao.deleteCaptureRule(r.id)}}){Text("Delete")}}
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Done")}})
    editing?.let{old->
        var source by remember(old.id){mutableStateOf(old.source)}
        var mode by remember(old.id){mutableStateOf(old.mode)}
        var pattern by remember(old.id){mutableStateOf(old.pattern)}
        var account by remember(old.id){mutableStateOf(old.accountId.orEmpty())}
        var category by remember(old.id){mutableStateOf(old.category)}
        var kind by remember(old.id){mutableStateOf(old.kind)}
        var merchant by remember(old.id){mutableStateOf(old.merchant)}
        val rule=CaptureRule(old.id,source,mode,pattern.trim(),account.ifBlank{null},category,kind,merchant.trim())
        FinanceDialog("Capture rule",{editing=null},{vm.savePlanning{require(AdvancedPlanning.valid(rule));vm.advancedDao.saveCaptureRule(rule)};editing=null},AdvancedPlanning.valid(rule)){
            Choice("Source",source,listOf("ALL" to "All enabled sources")+CaptureSources.options.map{(name,id)->id to name}+("GMAIL" to "Gmail")){source=it}
            Choice("Match",mode,listOf("MASKED_LAST4" to "Masked account/card last 4","TEXT" to "Text contains")){mode=it;pattern=""}
            Field(if(mode=="MASKED_LAST4")"Last four digits (not full number)" else "Text fragment",pattern){pattern=it}
            Choice("Route to",account,listOf("" to "No override")+data.accounts.filterNot{it.archived}.map{it.id to it.name}){account=it}
            Choice("Category",category,listOf("" to "Automatic")+data.categories.map{it.name to it.name}){category=it}
            Choice("Type",kind,listOf("" to "Automatic")+listOf("PURCHASE","REFUND","INCOME","FEE","TRANSFER","CARD_PAYMENT","HOLD","UNKNOWN").map{it to it}){kind=it}
            Field("Merchant replacement (optional)",merchant){merchant=it}
            Text("Type changes and unfamiliar alerts still require confirmation. Never enter PINs, passwords or full account numbers here.",style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable internal fun GmailLabelDialog(vm:BudgetViewModel,data:BudgetData,close:()->Unit){
    val context=LocalContext.current
    val activity=remember(context) {
        var c:android.content.Context?=context
        while(c is android.content.ContextWrapper&&c !is Activity){val next=c.baseContext;if(next===c)break;c=next}
        c as? Activity
    }
    val db=remember{BudgetDatabase.get(context)}
    val scope=rememberCoroutineScope()
    var active by remember{mutableStateOf(true)}
    DisposableEffect(Unit){onDispose{active=false}}
    var token by remember{mutableStateOf<String?>(null)}
    var labels by remember{mutableStateOf<List<GmailLabelImport.Label>>(emptyList())}
    var labelId by remember{mutableStateOf("")}
    var accountId by remember{mutableStateOf("")}
    var next by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    fun authorized(result:AuthorizationResult){
        if(!active)return
        val access=result.accessToken
        if(access.isNullOrBlank()){busy=false;message="Google did not grant Gmail read-only access.";return}
        scope.launch{
            try{
                labels=GmailLabelImport.labels(access)
                token=access;labelId="";next=null
                message=if(labels.isEmpty())"Create a transaction label in Gmail first." else "Choose exactly one transaction label."
            }catch(e:CancellationException){throw e}catch(e:Exception){token=null;message=e.message?:"Could not read labels."}
            finally{busy=false}
        }
    }
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){result->
        if(activity!=null&&result.resultCode==Activity.RESULT_OK&&result.data!=null){
            runCatching{Identity.getAuthorizationClient(activity).getAuthorizationResultFromIntent(result.data!!)}
                .onSuccess{authorized(it)}.onFailure{busy=false;message="Google authorization failed. Check OAuth setup for this app."}
        }else{busy=false;message="Google authorization canceled."}
    }
    fun pull(page:String?){
        val access=token?:return
        val label=labels.firstOrNull{it.id==labelId}?:return
        busy=true;message="Reading up to 50 messages from ${label.name}…"
        scope.launch{
            try{
                val r=GmailLabelImport.pull(db,access,label,page,accountId.ifBlank{null})
                next=r.nextPage
                message="Processed ${r.processed} · new Review ${r.review} · matched/replayed ${r.matched} · possible duplicates ${r.duplicates} · ignored ${r.ignored} · failed ${r.failed}."
            }catch(e:CancellationException){throw e}catch(e:Exception){message=e.message?:"Gmail import failed. Retry safely."}
            finally{busy=false}
        }
    }
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("Gmail label import")},text={
        Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(10,5))){
            Text("Connect directly to Google with read-only authorization. Only messages in the selected custom label are fetched; new entries go to Review. Tokens are not saved by this app.",style=MaterialTheme.typography.bodySmall)
            Text("First use requires Gmail API enabled and an Android OAuth client registered for the installed APK's signing SHA-1.",color=warning,style=MaterialTheme.typography.bodySmall)
            if(token==null)Button(enabled=!busy&&activity!=null,onClick={
                if(activity!=null){
                    busy=true;message="Requesting Google consent…"
                    val request=AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(GmailLabelImport.SCOPE))).build()
                    Identity.getAuthorizationClient(activity).authorize(request).addOnSuccessListener{r->
                        if(active){
                            if(r.hasResolution()){
                                val pending=r.pendingIntent
                                if(pending!=null)launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                                else {busy=false;message="Google authorization unavailable."}
                            }else authorized(r)
                        }
                    }.addOnFailureListener{if(active){busy=false;message="Google authorization failed. Check registered OAuth client and consent test user."}}
                }
            }){Text("Connect Google")}
            if(token!=null){
                if(!busy){
                    Choice("Gmail label",labelId,listOf("" to "Select label")+labels.map{it.id to it.name}){labelId=it;next=null}
                    Choice("Fallback account",accountId,listOf("" to "Unassigned / use routing rules")+data.accounts.filterNot{it.archived}.map{it.id to it.name}){accountId=it;next=null}
                }else Text("Import in progress",style=MaterialTheme.typography.bodySmall)
                Button(enabled=!busy&&labelId.isNotBlank(),onClick={pull(null)}){Text("Import latest 50")}
                if(next!=null)OutlinedButton(enabled=!busy,onClick={pull(next)}){Text("Import next 50 older messages")}
                TextButton(enabled=!busy&&activity!=null,onClick={
                    busy=true;token=null;labels=emptyList();next=null;labelId=""
                    if(activity!=null)Identity.getAuthorizationClient(activity).revokeAccess(RevokeAccessRequest.builder().setScopes(listOf(Scope(GmailLabelImport.SCOPE))).build())
                        .addOnSuccessListener{if(active){busy=false;message="Google access revoked. Existing ledger entries remain."}}
                        .addOnFailureListener{if(active){busy=false;message="Local session cleared. Revoke access in your Google account if needed."}}
                }){Text("Disconnect Google")}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(enabled=!busy,onClick=close){Text("Close")}})
}

@Composable internal fun StatementAuditDialog(audit:StatementReconciliation.Audit,close:()->Unit){
    var filter by remember{mutableStateOf("Missing")}
    val rows=when(filter){"Missing"->audit.missing;"Ambiguous"->audit.ambiguous;else->audit.matched}
    AlertDialog(onDismissRequest=close,title={Text("Statement reconciliation")},text={
        Column(Modifier.heightIn(max=540.dp),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
            Text("Strong one-to-one matches: ${audit.matched.size} · missing: ${audit.missing.size} · ambiguous: ${audit.ambiguous.size} · app-only posted: ${audit.appOnly.size}",style=MaterialTheme.typography.bodySmall)
            Text("App-only means not found in the selected CSV date range, not necessarily an error. Confirm the CSV covers the complete statement.",style=MaterialTheme.typography.bodySmall,color=warning)
            Choice("Show",filter,listOf("Missing","Ambiguous","Matched","App-only").map{it to it}){filter=it}
            LazyColumn(Modifier.weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))){
                if(filter=="App-only"){
                    items(audit.appOnly,key={it.id}){tx->FinanceCard(tx.merchant){
                        Text("${StatementDates.localDay(tx.occurredAt)} · "+moneyForCurrency(tx.amountMinor,tx.currency)+" · "+tx.direction,style=MaterialTheme.typography.bodySmall)
                    }}
                }else items(rows,key={it.row.number}){m->
                    val tx=m.row.transaction!!
                    FinanceCard("CSV row ${m.row.number} · "+tx.merchant){
                        Text("${StatementDates.localDay(tx.occurredAt)} · "+moneyForCurrency(tx.amountMinor,tx.currency)+" · "+tx.direction,style=MaterialTheme.typography.bodySmall)
                        if(m.existing!=null)Text("Matched to #${m.existing.id} · ${m.existing.status}",style=MaterialTheme.typography.bodySmall)
                        else if(m.possible.isNotEmpty())m.possible.take(5).forEach{candidate->Text("#${candidate.id} · ${candidate.merchant} · ${StatementDates.localDay(candidate.occurredAt)} · ${candidate.status}",style=MaterialTheme.typography.bodySmall)}
                        else Text("Not found in the account ledger.",style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("Back to CSV")}})
}
