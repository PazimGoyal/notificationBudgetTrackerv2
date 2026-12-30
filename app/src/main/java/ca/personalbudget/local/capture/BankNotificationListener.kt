package ca.personalbudget.local.capture

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ca.personalbudget.local.data.BudgetDatabase
import kotlinx.coroutines.*
import java.lang.ref.WeakReference

class BankNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Actual completed results, not a count of work queued to run later. */
    data class ReplaySummary(val alerts:Int,val newRows:Int,val review:Int,val merged:Int,val replayed:Int,
        val duplicates:Int,val unassigned:Int,val repaired:Int,val ignored:Int,val failed:Int) {
        val description get()="Read $alerts active alerts · new $newRows ($review review) · merged $merged · already captured $replayed · possible duplicates $duplicates · unassigned $unassigned · repaired $repaired · ignored $ignored · failed $failed."
    }

    companion object {
        @Volatile private var connected:WeakReference<BankNotificationListener>?=null
        /** Explicit user action; Android exposes active alerts, NOT dismissed notification history. */
        suspend fun replayActive(packageName:String?=null,limit:Int?=null):ReplaySummary? = withContext(Dispatchers.IO){
            val service=connected?.get()?:return@withContext null
            val allowed=service.capturePrefs().getStringSet("allowed_packages",emptySet())?:emptySet()
            if(packageName!=null&&!CaptureSources.allowed(packageName,allowed))return@withContext null
            val active=try{service.activeNotifications.orEmpty()}catch(e:Exception){return@withContext null}
            val selected=active.filter{CaptureSources.allowed(it.packageName,allowed)&&(packageName==null||it.packageName==packageName)}
                .sortedByDescending{it.postTime}.let{if(limit!=null)it.take(limit.coerceAtLeast(0))else it}
                .sortedBy{it.postTime}
            var newRows=0;var review=0;var merged=0;var replayed=0;var duplicates=0;var unassigned=0;var repaired=0;var ignored=0;var failed=0
            for(sbn in selected){
                try{
                    val result=service.capture(sbn)
                    if(result==null)ignored++ else{
                        newRows+=result.inserted;review+=result.reviewed;merged+=result.merged;replayed+=result.replayed
                        duplicates+=result.duplicates;unassigned+=result.unassigned;repaired+=result.repaired
                    }
                }catch(e:CancellationException){throw e}catch(e:Exception){failed++}
            }
            ReplaySummary(selected.size,newRows,review,merged,replayed,duplicates,unassigned,repaired,ignored,failed)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected=WeakReference(this)
        capturePrefs().edit().putBoolean("listener_connected", true).apply()
        recordEvent("Listener connected", "")
    }

    override fun onListenerDisconnected() {
        if(connected?.get()===this)connected=null
        capturePrefs().edit().putBoolean("listener_connected", false).apply()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if(connected?.get()===this)connected=null
        capturePrefs().edit().putBoolean("listener_connected",false).apply()
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Never inspect content of unrelated apps.
        if(!CaptureSources.supported(sbn.packageName))return
        scope.launch {
            try{capture(sbn)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){recordEvent("Capture error; recheck active alert.",sbn.packageName)}
        }
    }

    private suspend fun capture(sbn:StatusBarNotification):CaptureResult? {
        val prefs=capturePrefs()
        val allowed=prefs.getStringSet("allowed_packages",emptySet())?:emptySet()
        if(!CaptureSources.supported(sbn.packageName))return null
        if(!CaptureSources.allowed(sbn.packageName,allowed)){
            recordEvent("Ignored: app not selected in capture settings",sbn.packageName);return null
        }
        val db=BudgetDatabase.get(applicationContext)
        val extras=sbn.notification.extras
        val title=extras.getCharSequence("android.title")?.toString().orEmpty()
        val body=extras.getCharSequence("android.text")?.toString().orEmpty()
        val big=extras.getCharSequence("android.bigText")?.toString().orEmpty()
        val lines=extras.getCharSequenceArray("android.textLines")?.mapNotNull{it?.toString()}.orEmpty()
        val supplemental=listOf("android.title.big","android.subText","android.summaryText")
            .mapNotNull{extras.getCharSequence(it)?.toString()?.takeIf(String::isNotBlank)}
        if(sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY!=0&&sbn.packageName==CaptureSources.TD_MYSPEND&&
            !Regex("(?i)\\b(?:last|recent|latest)\\s+(?:five\\s+|5\\s+)?transactions?\\b").containsMatchIn(title)){
            CaptureProcessor.ignored(db,sbn.packageName,sbn.key,sbn.postTime,"Group summary skipped to avoid double capture.");return null
        }
        val rows=NotificationCapture.parse(sbn.packageName,title,body,big,lines,supplemental)
        if(rows.isEmpty()){
            val detail="No transaction amount found, or non-transaction alert skipped"
            CaptureProcessor.ignored(db,sbn.packageName,sbn.key,sbn.postTime,detail)
            recordEvent(detail,sbn.packageName);return null
        }
        val result=CaptureProcessor.process(db,sbn.packageName,sbn.key,sbn.postTime,rows,
            prefs.getString("account_id_"+sbn.packageName,null),prefs.getString("account_"+sbn.packageName,null),
            (listOf(title,body,big)+lines+supplemental).joinToString("\n"))
        recordEvent(result.description,sbn.packageName)
        return result
    }

    private fun capturePrefs()=getSharedPreferences("capture",MODE_PRIVATE)
    private fun recordEvent(message:String,packageName:String) {
        val now=System.currentTimeMillis()
        capturePrefs().edit().putString("last_event",message).putString("last_package",packageName)
            .putLong("last_event_at",now).apply{
                if(CaptureSources.supported(packageName)){putString("source_event_"+packageName,message);putLong("source_at_"+packageName,now)}
            }.apply()
    }
}
