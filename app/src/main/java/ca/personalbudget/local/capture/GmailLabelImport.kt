package ca.personalbudget.local.capture

import android.text.Html
import android.util.Base64
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.reconcile.ImportReconciler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** Direct read-only Gmail REST client. Only explicitly selected user labels are
 * fetched. No persisted tokens, attachments, mailbox modifications, or bank login. */
object GmailLabelImport {
    const val SCOPE="https://www.googleapis.com/auth/gmail.readonly"
    data class Label(val id:String,val name:String)
    data class Page(val processed:Int,val inserted:Int,val review:Int,val matched:Int,val duplicates:Int,val ignored:Int,val failed:Int,val nextPage:String?)
    private fun enc(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun get(token:String,path:String):JSONObject{
        require(path.startsWith("/")&&!path.startsWith("//"))
        val connection=URL("https://gmail.googleapis.com/gmail/v1/users/me"+path).openConnection() as HttpsURLConnection
        try{
            connection.requestMethod="GET";connection.instanceFollowRedirects=false
            connection.connectTimeout=15000;connection.readTimeout=20000
            connection.setRequestProperty("Authorization","Bearer $token")
            connection.setRequestProperty("Accept","application/json")
            val status=connection.responseCode
            check(status==200){when(status){401,403->"Gmail authorization expired or is not configured. Reconnect using Google consent.";429->"Gmail rate limit reached. Try again later.";else->"Gmail request failed (HTTP $status)."}}
            val text=connection.inputStream.bufferedReader().use{reader->
                val buf=CharArray(8192);val out=StringBuilder();var n=reader.read(buf)
                while(n>=0){out.append(buf,0,n);check(out.length<=2_000_000){"Gmail message was too large; skipped."};n=reader.read(buf)}
                out.toString()
            }
            return JSONObject(text)
        }finally{connection.disconnect()}
    }
    suspend fun labels(token:String):List<Label> = withContext(Dispatchers.IO){
        val a=get(token,"/labels").optJSONArray("labels")
        if(a==null)emptyList() else (0 until a.length()).map{a.getJSONObject(it)}
            .filter{it.optString("type").equals("user",true)}
            .map{Label(it.getString("id"),it.getString("name"))}.sortedBy{it.name.lowercase()}
    }
    private fun textPart(payload:JSONObject,wanted:String):String {
        if(payload.optString("filename").isNotBlank())return ""
        val mime=payload.optString("mimeType")
        if(mime.equals(wanted,true)) {
            val data=payload.optJSONObject("body")?.optString("data").orEmpty()
            if(data.isBlank()||data.length>300_000)return ""
            val decoded=runCatching{String(Base64.decode(data,Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),Charsets.UTF_8)}.getOrDefault("")
            return if(wanted=="text/html")Html.fromHtml(decoded,Html.FROM_HTML_MODE_LEGACY).toString().take(6000) else decoded.take(6000)
        }
        val parts=payload.optJSONArray("parts")?:return ""
        return (0 until parts.length()).map{parts.getJSONObject(it)}.map{p->textPart(p,wanted)}.filter{it.isNotBlank()}.joinToString("\n").take(6000)
    }
    private fun header(payload:JSONObject,name:String):String {
        val h=payload.optJSONArray("headers")?:return ""
        return (0 until h.length()).map{h.getJSONObject(it)}.firstOrNull{it.optString("name").equals(name,true)}?.optString("value").orEmpty().take(300)
    }
    suspend fun pull(db:BudgetDatabase,token:String,label:Label,page:String?,defaultAccountId:String?):Page = withContext(Dispatchers.IO){
        // The namespace prevents unrelated Gmail accounts' opaque message IDs colliding.
        val mailbox=get(token,"/profile").getString("emailAddress")
        val namespace=ImportReconciler.hash(mailbox.lowercase(java.util.Locale.ROOT))
        val listing=get(token,"/messages?labelIds="+enc(label.id)+"&maxResults=50&includeSpamTrash=false"+(page?.let{"&pageToken="+enc(it)}?:""))
        val arr=listing.optJSONArray("messages")
        var inserted=0;var review=0;var matched=0;var duplicate=0;var ignored=0;var failed=0;var processed=0
        for(i in 0 until (arr?.length()?:0)){
            coroutineContext.ensureActive()
            val messageId=arr!!.getJSONObject(i).getString("id")
            val key=namespace+":"+messageId
            var date=0L
            try{
                val msg=get(token,"/messages/"+enc(messageId)+"?format=full")
                date=msg.optString("internalDate").toLongOrNull()?.takeIf{it>0}?:error("Missing message date.")
                val labels=msg.optJSONArray("labelIds")
                // A label may have been removed between list and get.
                if(labels==null||(0 until labels.length()).none{labels.optString(it)==label.id}){ignored++;continue}
                val payload=msg.optJSONObject("payload")?:error("Missing message content.")
                val subject=header(payload,"Subject")
                val from=header(payload,"From")
                val body=textPart(payload,"text/plain").ifBlank{textPart(payload,"text/html")}.ifBlank{msg.optString("snippet")}
                val rows=NotificationCapture.parse("GMAIL",subject,body)
                if(rows.isEmpty()){
                    ignored++;CaptureProcessor.ignored(db,"GMAIL",key,date,"No transaction amount found or non-transaction email.")
                }else{
                    val result=CaptureProcessor.process(db,"GMAIL",key,date,rows,defaultAccountId,null,"$from\n$subject\n$body",email=true)
                    inserted+=result.inserted;review+=result.reviewed;matched+=result.replayed+result.merged;duplicate+=result.duplicates
                }
                processed++
            }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){
                // Never record email contents or authorization tokens on failure.
                failed++
                db.advanced().recordCapture(ca.personalbudget.local.data.CaptureAudit(CaptureProcessor.auditId("GMAIL",key,date),"GMAIL",date,System.currentTimeMillis(),"FAILED","Could not process Gmail message. Retry this label.","",1))
                // Authorization/rate-limit errors need user action rather than 50 retries.
                if(e.message?.contains("authorization")==true||e.message?.contains("rate limit")==true)throw e
            }
        }
        Page(processed,inserted,review,matched,duplicate,ignored,failed,listing.optString("nextPageToken").takeIf{it.isNotBlank()})
    }
}
