package ca.personalbudget.local.reconcile

import ca.personalbudget.local.capture.CaptureSources
import ca.personalbudget.local.data.Transaction
import java.util.Locale
import kotlin.math.abs

/** Notification provenance is per app, not merely "NOTIFICATION".
 * Wallet/card issuer copies are matched only within a short event window.
 */
object NotificationDuplicates {
    const val PREFIX="NOTIFICATION:"
    const val LEGACY="NOTIFICATION"
    private const val WINDOW=10L*60L*1000L
    private const val VERY_CLOSE=2L*60L*1000L
    fun channel(source:String)=if(CaptureSources.supported(source))PREFIX+source else LEGACY
    private val bankSources=CaptureSources.options.map{it.second}.filter{it!=CaptureSources.WALLET}.toSet()
    fun isNotification(channel:String)=channel==LEGACY||channel.startsWith(PREFIX)
    fun sources(tx:Transaction,channels:Collection<String>):Set<String> {
        val explicit=channels.filter{it.startsWith(PREFIX)}.map{it.removePrefix(PREFIX)}.filter(CaptureSources::supported).toSet()
        if(explicit.isNotEmpty())return explicit
        // Only use explicit historical notification provenance; account names alone
        // do not distinguish a Wallet receipt from a bank alert.
        if(!tx.rawText.startsWith("[Notification]")&&channels.none(::isNotification))return emptySet()
        val source=tx.sourceAccount.removePrefix("Notification · ")
        if(tx.sourceAccount.startsWith("Notification · ")&&CaptureSources.supported(source))return setOf(source)
        val tagged=Regex("""^\[Notification] \[App: ([^\]]+)]""").find(tx.rawText)?.groupValues?.get(1)
        if(tagged!=null&&CaptureSources.supported(tagged))return setOf(tagged)
        if(tx.rawText.contains("[Merged duplicate]")||tx.rawText.contains("[Source: NOTIFICATION]"))return emptySet()
        val first=tx.rawText.substringBefore("\n[Source:").substringBefore("\n[Merged")
        if(Regex("(?i)\\bGoogle Wallet\\b").containsMatchIn(first))return setOf(CaptureSources.WALLET)
        val header=first.removePrefix("[Notification]").trim().substringBefore('\n').trim()
        val bank=CaptureSources.options.firstOrNull{(name,pkg)->pkg in bankSources&&header.equals(name,true)}?.second
        return if(bank==null)emptySet() else setOf(bank)
    }
    fun isWallet(s:Set<String>)=CaptureSources.WALLET in s
    fun isBank(s:Set<String>)=s.any{it in bankSources}
    fun opposite(a:Set<String>,b:Set<String>)=
        (isWallet(a)&&!isBank(a)&&isBank(b)&&!isWallet(b))||
        (isWallet(b)&&!isBank(b)&&isBank(a)&&!isWallet(a))
    fun merchantSimilarity(a:String,b:String):Double {
        fun clean(raw:String):String=raw.uppercase(Locale.ROOT)
            .replace(Regex("^(?:GOOGLE WALLET|GOOGLE PAY|YOU USED|TAP TO PAY|PURCHASE AT|PAYMENT TO|PAID AT)\\b[ :·-]*"),"")
            .replace(Regex("^(?:SQ|TST|SP|PAYPAL)\\s*[*·-]\\s*"),"")
            .replace(Regex("(?i)\\s+(?:ON|USING|WITH)\\s+(?:YOUR\\s+)?(?:CARD|VISA|MASTERCARD)\\b.*$"),"")
            .replace(Regex("(?i)\\s+(?:CARD\\s+)?(?:ENDING(?: IN)?|\\*{2,}|[X•]{2,})\\s*\\d{4}\\b.*$"),"")
            .replace(Regex("(?i)(?:\\s+#?\\d{3,}|\\s+#\\d+|\\s+STORE\\s+\\d+)$"),"")
            .trim(' ',':','-','·','.')
        val x=clean(a);val y=clean(b)
        val base=ImportReconciler.similarity(x,y)
        val left=ImportReconciler.merchant(x).replace(" ","");val right=ImportReconciler.merchant(y).replace(" ","")
        return if(left.length>=5&&left==right)1.0 else base
    }
    private fun compatible(a:Transaction,b:Transaction):Boolean {
        if(a.direction!=b.direction||a.amountMinor!=b.amountMinor||!a.currency.equals(b.currency,true))return false
        if(a.transferGroupId!=null||b.transferGroupId!=null||a.matchedTransactionId!=null||b.matchedTransactionId!=null)return false
        if(a.status=="PENDING"||b.status=="PENDING"||a.balanceTreatment!="AUTO"||b.balanceTreatment!="AUTO")return false
        val allowed=if(a.direction=="OUTFLOW")setOf("PURCHASE","UNKNOWN") else setOf("REFUND","UNKNOWN")
        return a.kind in allowed&&b.kind in allowed
    }
    fun possible(a:Transaction,b:Transaction,asrc:Set<String>,bsrc:Set<String>):Boolean {
        if(!opposite(asrc,bsrc)||!compatible(a,b))return false
        val gap=abs(a.occurredAt-b.occurredAt)
        return gap<=WINDOW&&(gap<=VERY_CLOSE||merchantSimilarity(a.merchant,b.merchant)>=0.55)
    }
    /** A bank mapping is authoritative only when Wallet is unmapped or agrees.
     * Contradictory account mappings, weak descriptions and conflicts go to review. */
    fun strong(a:Transaction,b:Transaction,asrc:Set<String>,bsrc:Set<String>):Boolean {
        if(!possible(a,b,asrc,bsrc)||abs(a.occurredAt-b.occurredAt)>3L*60L*1000L||a.linkIgnored||b.linkIgnored||merchantSimilarity(a.merchant,b.merchant)<0.9)return false
        val bank=if(isBank(asrc))a else b
        val wallet=if(isWallet(asrc))a else b
        return bank.accountId!=null&&(wallet.accountId==null||wallet.accountId==bank.accountId)&&
            (bank.kind!="UNKNOWN"||wallet.kind!="UNKNOWN")
    }
    /** A typed app already attached to the row means another notification from
     * that app is a separate occurrence unless its exact receipt key repeats. */
    fun sameChannel(incoming:String,channels:Collection<String>,sources:Set<String>):Boolean {
        if(incoming in channels)return true
        if(!isNotification(incoming))return false
        if(incoming==LEGACY)return channels.any(::isNotification)
        val source=incoming.removePrefix(PREFIX)
        if(source in sources)return true
        return channels.contains(LEGACY)&&sources.isEmpty()
    }
}
