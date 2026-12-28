package ca.personalbudget.local.data

import android.content.SharedPreferences
import ca.personalbudget.local.reconcile.ImportReconciler
import org.json.JSONObject

/** A column profile is valid only for the same destination account and exact ordered headers. */
object CsvProfiles {
    private fun key(accountId:String,headers:List<String>):String =
        "csv_profile_"+ImportReconciler.hash(accountId+"|"+headers.joinToString(""){"${it.length}:$it"})
    fun save(prefs:SharedPreferences,accountId:String,headers:List<String>,mapping:CsvManager.ImportMapping) {
        val json=JSONObject().apply {
            put("date",mapping.dateColumn);put("description",mapping.descriptionColumn)
            put("amount",mapping.amountColumn?:-1);put("debit",mapping.debitColumn?:-1)
            put("credit",mapping.creditColumn?:-1);put("balance",mapping.balanceColumn?:-1)
            put("currency",mapping.currencyColumn?:-1);put("category",mapping.categoryColumn?:-1);put("type",mapping.typeColumn?:-1)
            put("direction",mapping.positiveAmountDirection);put("format",mapping.dateFormat)
        }
        prefs.edit().putString(key(accountId,headers),json.toString()).apply()
    }
    fun load(prefs:SharedPreferences,accountId:String,headers:List<String>):CsvManager.ImportMapping? = runCatching {
        val json=JSONObject(prefs.getString(key(accountId,headers),null) ?: return null)
        fun column(name:String) = json.getInt(name).takeIf{it in headers.indices}
        CsvManager.ImportMapping(column("date")?:return null,column("description")?:return null,column("amount"),
            column("debit"),column("credit"),column("balance"),column("currency"),column("category"),column("type"),
            json.getString("direction"),json.getString("format"))
    }.getOrNull()
}
