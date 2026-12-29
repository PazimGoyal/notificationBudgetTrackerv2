package ca.personalbudget.local.capture

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import ca.personalbudget.local.data.BudgetDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlinx.coroutines.cancel

class BankNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        @Volatile private var connected:WeakReference<BankNotificationListener>?=null
        /** Explicit user action only. Android exposes active alerts, not dismissed history. */
        fun replayActive(packageName:String):Int? {
            val service=connected?.get()?:return null
            if(!CaptureSources.allowed(packageName,service.capturePrefs().getStringSet("allowed_packages",emptySet())?:emptySet()))return null
            return runCatching {
                val notifications=service.activeNotifications.orEmpty().filter{it.packageName==packageName}
                notifications.forEach{service.onNotificationPosted(it)}
                notifications.size
            }.getOrNull()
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
        val prefs = capturePrefs()
        val allowed = prefs.getStringSet("allowed_packages", emptySet()) ?: emptySet()
        // Do not read unrelated notification content or let it overwrite bank diagnostics.
        if (!CaptureSources.supported(sbn.packageName)) return
        if (!CaptureSources.allowed(sbn.packageName,allowed)) {
            recordEvent("Ignored: app not selected in capture settings",sbn.packageName)
            return
        }
        // Group summaries often repeat child notifications or contain aggregate amounts.
        if (sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0 && sbn.packageName==CaptureSources.TD_MYSPEND) {
            scope.launch { runCatching { CaptureProcessor.ignored(BudgetDatabase.get(applicationContext),sbn.packageName,sbn.key,sbn.postTime,"Group summary skipped to avoid double capture.") } }
            return
        }
        val extras = sbn.notification.extras
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val body = extras.getCharSequence("android.text")?.toString().orEmpty()
        val big = extras.getCharSequence("android.bigText")?.toString().orEmpty()
        val lines = extras.getCharSequenceArray("android.textLines")?.mapNotNull { it?.toString() }.orEmpty()
        // Some apps place monetary content in expanded title, subtext or summary fields.
        val supplemental = listOf("android.title.big","android.subText","android.summaryText")
            .mapNotNull { extras.getCharSequence(it)?.toString()?.takeIf(String::isNotBlank) }
        val parsedRows=NotificationCapture.parse(sbn.packageName,title,body,big,lines,supplemental)
        val label = prefs.getString("account_" + sbn.packageName, null)
        val accountId = prefs.getString("account_id_" + sbn.packageName,null)
        scope.launch {
            runCatching {
                val db=BudgetDatabase.get(applicationContext)
                if(parsedRows.isEmpty()) {
                    val detail="No transaction amount found, or non-transaction alert skipped"
                    CaptureProcessor.ignored(db,sbn.packageName,sbn.key,sbn.postTime,detail)
                    recordEvent(detail,sbn.packageName)
                } else {
                    val result=CaptureProcessor.process(db,sbn.packageName,sbn.key,sbn.postTime,parsedRows,accountId,label,
                        (listOf(title,body,big)+lines+supplemental).joinToString("\n"))
                    recordEvent(result.description,sbn.packageName)
                }
            }.onFailure { recordEvent("Capture error; recheck active alert.",sbn.packageName) }
        }
    }

    private fun capturePrefs() = getSharedPreferences("capture", MODE_PRIVATE)

    private fun recordEvent(message: String, packageName: String) {
        val now=System.currentTimeMillis()
        capturePrefs().edit()
            .putString("last_event", message)
            .putString("last_package", packageName)
            .putLong("last_event_at", now)
            .apply {
                if(CaptureSources.supported(packageName)) {
                    putString("source_event_"+packageName,message)
                    putLong("source_at_"+packageName,now)
                }
            }.apply()
    }

}
