package ca.personalbudget.local.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

object BackupStore {
    private const val VERSION = 1
    private fun item(vararg fields: Pair<String, Any?>) = JSONObject().apply { fields.forEach { (k,v) -> put(k,v ?: JSONObject.NULL) } }
    private fun JSONObject.s(k:String,d:String="") = optString(k,d).let { if(it=="null") d else it }
    private fun JSONObject.n(k:String,d:Long=0L) = optLong(k,d)
    private fun JSONObject.b(k:String,d:Boolean=false) = optBoolean(k,d)

    suspend fun export(context:Context, uri:Uri, dao:TransactionDao) {
        val tx=dao.observeAll().first(); val cats=dao.observeCategories().first()
        val accounts=dao.observeAccounts().first(); val holdings=dao.observeHoldings().first(); val rules=dao.getMerchantRules()
        val root=JSONObject().put("format","personal-budget-backup").put("version",VERSION).put("createdAt",System.currentTimeMillis())
        root.put("transactions",JSONArray().apply { tx.forEach { put(item("id" to it.id,"sourceAccount" to it.sourceAccount,"accountId" to it.accountId,"merchant" to it.merchant,"amountMinor" to it.amountMinor,"currency" to it.currency,"occurredAt" to it.occurredAt,"capturedAt" to it.capturedAt,"rawText" to it.rawText,"status" to it.status,"kind" to it.kind,"category" to it.category,"externalFingerprint" to it.externalFingerprint,"matchedTransactionId" to it.matchedTransactionId,"transferGroupId" to it.transferGroupId,"userConfirmed" to it.userConfirmed,"direction" to it.direction)) } })
        root.put("categories",JSONArray().apply { cats.forEach { put(item("name" to it.name,"monthlyBudgetMinor" to it.monthlyBudgetMinor)) } })
        root.put("accounts",JSONArray().apply { accounts.forEach { put(item("id" to it.id,"name" to it.name,"institution" to it.institution,"type" to it.type,"currency" to it.currency,"balanceMinor" to it.balanceMinor,"updatedAt" to it.updatedAt,"notes" to it.notes)) } })
        root.put("holdings",JSONArray().apply { holdings.forEach { put(item("id" to it.id,"accountId" to it.accountId,"assetType" to it.assetType,"name" to it.name,"symbol" to it.symbol,"quantity" to it.quantity,"currency" to it.currency,"costBasisMinor" to it.costBasisMinor,"currentValueMinor" to it.currentValueMinor,"updatedAt" to it.updatedAt,"notes" to it.notes)) } })
        root.put("merchantRules",JSONArray().apply { rules.forEach { put(item("keyword" to it.keyword,"category" to it.category)) } })
        val prefs=context.getSharedPreferences("wealth_settings",Context.MODE_PRIVATE)
        root.put("settings",item("monthly_budget_minor" to prefs.getLong("monthly_budget_minor",250000L),"usd_to_cad_rate" to prefs.getString("usd_to_cad_rate",null)))
        val capture=context.getSharedPreferences("capture",Context.MODE_PRIVATE)
        root.put("capture",item("allowed_packages" to JSONArray(capture.getStringSet("allowed_packages",emptySet<String>())?.toList() ?: emptyList<String>())))
        context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(root.toString(2)) } ?: error("Could not open the backup destination.")
    }

    suspend fun restore(context:Context, uri:Uri, dao:TransactionDao):String {
        val raw=context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Could not read the backup file.")
        val root=JSONObject(raw)
        require(root.optString("format")=="personal-budget-backup") { "This is not a Personal Budget backup." }
        require(root.optInt("version",0) in 1..VERSION) { "This backup version is not supported." }
        fun arr(k:String)=root.optJSONArray(k) ?: JSONArray()
        val tx=(0 until arr("transactions").length()).map { i -> arr("transactions").getJSONObject(i).let { x -> Transaction(id=x.n("id"),sourceAccount=x.s("sourceAccount"),accountId=if(x.isNull("accountId")) null else x.s("accountId"),merchant=x.s("merchant"),amountMinor=x.n("amountMinor"),currency=x.s("currency","CAD"),occurredAt=x.n("occurredAt"),capturedAt=x.n("capturedAt"),rawText=x.s("rawText"),status=x.s("status","REVIEW"),kind=x.s("kind","UNKNOWN"),category=x.s("category","Other"),externalFingerprint=x.s("externalFingerprint"),matchedTransactionId=if(x.isNull("matchedTransactionId")) null else x.n("matchedTransactionId"),transferGroupId=if(x.isNull("transferGroupId")) null else x.s("transferGroupId"),userConfirmed=x.b("userConfirmed"),direction=x.s("direction","OUTFLOW")) } }
        val cats=(0 until arr("categories").length()).map { i -> arr("categories").getJSONObject(i).let { Category(it.s("name"),it.n("monthlyBudgetMinor")) } }
        val ac=(0 until arr("accounts").length()).map { i -> arr("accounts").getJSONObject(i).let { FinancialAccount(it.s("id"),it.s("name"),it.s("institution"),it.s("type"),it.s("currency","CAD"),it.n("balanceMinor"),it.n("updatedAt"),it.s("notes")) } }
        val hs=(0 until arr("holdings").length()).map { i -> arr("holdings").getJSONObject(i).let { AssetHolding(it.s("id"),it.s("accountId"),it.s("assetType"),it.s("name"),it.s("symbol"),it.s("quantity","1"),it.s("currency","CAD"),it.n("costBasisMinor"),it.n("currentValueMinor"),it.n("updatedAt"),it.s("notes")) } }
        val rs=(0 until arr("merchantRules").length()).map { i -> arr("merchantRules").getJSONObject(i).let { MerchantRule(it.s("keyword"),it.s("category")) } }
        dao.clearTransactions(); dao.clearCategories(); dao.clearMerchantRules(); dao.clearHoldings(); dao.clearAccounts()
        if(tx.isNotEmpty()) dao.restoreTransactions(tx); if(cats.isNotEmpty()) dao.restoreCategories(cats)
        if(ac.isNotEmpty()) dao.restoreAccounts(ac); if(hs.isNotEmpty()) dao.restoreHoldings(hs); if(rs.isNotEmpty()) dao.restoreMerchantRules(rs)
        root.optJSONObject("settings")?.let { p -> context.getSharedPreferences("wealth_settings",Context.MODE_PRIVATE).edit().putLong("monthly_budget_minor",p.n("monthly_budget_minor",250000L)).apply { if(p.isNull("usd_to_cad_rate")) remove("usd_to_cad_rate") else putString("usd_to_cad_rate",p.s("usd_to_cad_rate")) }.apply() }
        root.optJSONObject("capture")?.optJSONArray("allowed_packages")?.let { a -> context.getSharedPreferences("capture",Context.MODE_PRIVATE).edit().putStringSet("allowed_packages",(0 until a.length()).map { a.optString(it) }.toSet()).apply() }
        return "Restored ${tx.size} transactions, ${cats.size} categories, ${ac.size} accounts, ${hs.size} holdings and ${rs.size} merchant rules."
    }
}
