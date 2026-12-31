package ca.personalbudget.local.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.room.withTransaction

object BackupStore {
    private const val VERSION = 10
    private fun item(vararg fields: Pair<String, Any?>) = JSONObject().apply { fields.forEach { (k,v) -> put(k,v ?: JSONObject.NULL) } }
    private fun JSONObject.s(k:String,d:String="") = optString(k,d).let { if(it=="null") d else it }
    private fun JSONObject.n(k:String,d:Long=0L) = optLong(k,d)
    private fun JSONObject.b(k:String,d:Boolean=false) = optBoolean(k,d)

    private suspend fun payload(context:Context, dao:TransactionDao): JSONObject = BudgetDatabase.get(context).withTransaction {
        val tx=dao.observeAll().first(); val cats=dao.observeCategories().first()
        val accounts=dao.observeAccounts().first(); val holdings=dao.observeHoldings().first(); val rules=dao.getMerchantRules()
        val root=JSONObject().put("format","personal-budget-backup").put("version",VERSION).put("createdAt",System.currentTimeMillis())
        root.put("transactions",JSONArray().apply { tx.forEach { put(TransactionSnapshot.encode(it)) } })
        root.put("categories",JSONArray().apply { cats.forEach { put(item("name" to it.name,"monthlyBudgetMinor" to it.monthlyBudgetMinor,"budgetGroup" to it.budgetGroup)) } })
        root.put("accounts",JSONArray().apply { accounts.forEach { put(item("id" to it.id,"name" to it.name,"institution" to it.institution,"type" to it.type,"currency" to it.currency,"balanceMinor" to it.balanceMinor,"updatedAt" to it.updatedAt,"notes" to it.notes,"snapshotRecordedAt" to it.snapshotRecordedAt,"archived" to it.archived,"valueTracked" to it.valueTracked,"contributionsThrough" to it.contributionsThrough,"openingDepositsMinor" to it.openingDepositsMinor,"openingWithdrawalsMinor" to it.openingWithdrawalsMinor)) } })
        root.put("holdings",JSONArray().apply { holdings.forEach { put(item("id" to it.id,"accountId" to it.accountId,"assetType" to it.assetType,"name" to it.name,"symbol" to it.symbol,"quantity" to it.quantity,"currency" to it.currency,"costBasisMinor" to it.costBasisMinor,"currentValueMinor" to it.currentValueMinor,"updatedAt" to it.updatedAt,"notes" to it.notes)) } })
        root.put("merchantRules",JSONArray().apply { rules.forEach { put(item("keyword" to it.keyword,"category" to it.category)) } })
        root.put("importReceipts",JSONArray().apply { dao.allReceipts().forEach { put(item("sourceKey" to it.sourceKey,"channel" to it.channel,"transactionId" to it.transactionId)) } })
        root.put("transferDismissals", JSONArray().apply { dao.allTransferDismissals().forEach { put(item("leftId" to it.leftId,"rightId" to it.rightId)) } })
        root.put("duplicateDismissals", JSONArray().apply { dao.allDuplicateDismissals().forEach { put(item("leftId" to it.leftId,"rightId" to it.rightId)) } })
        root.put("duplicateMerges",JSONArray().apply{dao.allDuplicateMerges().forEach{m->
            put(item("id" to m.id,"keeperId" to m.keeperId,"mergedAt" to m.mergedAt,"automatic" to m.automatic,
                "reason" to m.reason,"originalJson" to m.originalJson,"receiptKeysJson" to m.receiptKeysJson,"channelsJson" to m.channelsJson,"learningJson" to m.learningJson))
        }})
        root.put("categoryAliases",JSONArray().apply { dao.allCategoryAliases().forEach { put(item("sourceName" to it.sourceName,"targetName" to it.targetName)) } })
        root.put("planning",PlanningBackup.encode(BudgetDatabase.get(context).planning()))
        root.put("advanced",AdvancedBackup.encode(BudgetDatabase.get(context).advanced()))
        root.put("manualEdits",JSONArray().apply{dao.allManualEdits().forEach{e->put(item(
            "id" to e.id,"transactionId" to e.transactionId,"changedAt" to e.changedAt,"oldMerchant" to e.oldMerchant,
            "oldCategory" to e.oldCategory,"oldAmount" to e.oldAmount,"oldCurrency" to e.oldCurrency,"oldKind" to e.oldKind,
            "oldStatus" to e.oldStatus,"oldDirection" to e.oldDirection,"oldDate" to e.oldDate,"oldAccountId" to e.oldAccountId,
            "oldSource" to e.oldSource,"oldConfirmed" to e.oldConfirmed,"afterSignature" to e.afterSignature,"undoneAt" to e.undoneAt))}})
        val prefs=context.getSharedPreferences("wealth_settings",Context.MODE_PRIVATE)
        root.put("settings",item("monthly_budget_minor" to prefs.getLong("monthly_budget_minor",250000L),"usd_to_cad_rate" to prefs.getString("usd_to_cad_rate",null),"inr_to_cad_rate" to prefs.getString("inr_to_cad_rate",null),"home_card_order" to prefs.getString("home_card_order",null)))
        root.put("screenLayouts",JSONObject().apply {
            ScreenLayouts.screens.filter{it!=ScreenLayouts.HOME}.forEach{screen->
                val key=requireNotNull(ScreenLayouts.preferenceKey(screen))
                prefs.getString(key,null)?.let{put(screen,ScreenLayouts.load(screen,it,cats,BudgetDatabase.get(context).planning().allGroupDefinitions()).joinToString(","))}
            }
        })
        root.put("compactScreens",JSONObject().apply{
            ScreenLayouts.screens.forEach{screen->ScreenLayouts.compactKey(screen)?.let{key->if(prefs.contains(key))put(screen,prefs.getBoolean(key,true))}}
        })
        root.put("dashboardPresets",JSONObject().apply{
            ScreenLayouts.screens.forEach{screen->DashboardWidgets.presetKey(screen)?.let{key->
                prefs.getString(key,null)?.let{put(screen,DashboardWidgets.encodePresets(DashboardWidgets.decodePresets(screen,it)))}
            }}
        })
        root.put("uiTheme",prefs.getString("ui_theme","MINT"))
        root.put("uiDense",prefs.getBoolean("ui_dense",false))
        root.put("csvProfiles",JSONObject().apply { prefs.all.filter { (k,v) -> k.startsWith("csv_profile_") || k.startsWith("csv_date_") || k.startsWith("csv_direction_") }.forEach { (k,v) -> if(v is String) put(k,v) } })
        val capture=context.getSharedPreferences("capture",Context.MODE_PRIVATE)
        root.put("capture",item("allowed_packages" to JSONArray(capture.getStringSet("allowed_packages",emptySet<String>())?.toList() ?: emptyList<String>()),
            "accountMappings" to JSONObject().apply{
                ca.personalbudget.local.capture.CaptureSources.options.forEach{(_,pkg)->capture.getString("account_id_"+pkg,null)?.let{id->if(accounts.any{it.id==id})put(pkg,id)}}
            }))
        root
    }

    suspend fun export(context:Context, uri:Uri, dao:TransactionDao, password: CharArray = charArrayOf()) = withContext(Dispatchers.IO) {
        val root = payload(context,dao)
        val plaintext = root.toString(2)
        val output = if (password.isEmpty()) plaintext else BackupCrypto.encrypt(plaintext,password)
        context.contentResolver.openOutputStream(uri,"wt")?.bufferedWriter()?.use { it.write(output) } ?: error("Could not open the backup destination.")
    }

    suspend fun automaticRecovery(context:Context,dao:TransactionDao,force:Boolean=false) = withContext(Dispatchers.IO) {
        val target=DeviceBackup.file(context)
        if(force || !target.exists() || System.currentTimeMillis()-target.lastModified()>=86_400_000L)
            DeviceBackup.write(target,DeviceBackup.encrypt(payload(context,dao).toString()))
    }
    suspend fun restoreDeviceRecovery(context:Context,dao:TransactionDao,preRestore:Boolean=false):String = withContext(Dispatchers.IO) {
        val raw=android.util.AtomicFile(if(preRestore) java.io.File(context.noBackupFilesDir,"pre-restore-recovery.enc") else DeviceBackup.file(context)).readFully().toString(Charsets.UTF_8)
        restorePayload(context,dao,DeviceBackup.decrypt(raw))
    }
    suspend fun restore(context:Context, uri:Uri, dao:TransactionDao, password: CharArray = charArrayOf()):String = withContext(Dispatchers.IO) {
        val raw=context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Could not read the backup file.")
        restorePayload(context,dao,if (raw.startsWith(BackupCrypto.FORMAT + ".")) BackupCrypto.decrypt(raw,password) else raw)
    }
    private suspend fun restorePayload(context:Context,dao:TransactionDao,raw:String):String {
        val root=JSONObject(raw)
        require(root.optString("format")=="personal-budget-backup") { "This is not a Personal Budget backup." }
        require(root.optInt("version",0) in 1..VERSION) { "This backup version is not supported." }
        val required = listOf("transactions","categories","accounts","holdings","merchantRules")
        require(required.all { root.optJSONArray(it) != null }) { "Backup is incomplete; existing data was not replaced." }
        fun arr(k:String)=root.optJSONArray(k) ?: JSONArray()
        val tx=(0 until arr("transactions").length()).map { i -> TransactionSnapshot.decode(arr("transactions").getJSONObject(i)) }
        val cats=(0 until arr("categories").length()).map { i -> arr("categories").getJSONObject(i).let { Category(it.s("name"),it.n("monthlyBudgetMinor"),it.s("budgetGroup")) } }
        val ac=(0 until arr("accounts").length()).map { i -> arr("accounts").getJSONObject(i).let { FinancialAccount(it.s("id"),it.s("name"),it.s("institution"),it.s("type"),it.s("currency","CAD"),it.n("balanceMinor"),it.n("updatedAt"),it.s("notes"),it.n("snapshotRecordedAt",it.n("updatedAt")),it.b("archived"),it.b("valueTracked"),it.s("contributionsThrough"),it.n("openingDepositsMinor"),it.n("openingWithdrawalsMinor")) } }
        val hs=(0 until arr("holdings").length()).map { i -> arr("holdings").getJSONObject(i).let { AssetHolding(it.s("id"),it.s("accountId"),it.s("assetType"),it.s("name"),it.s("symbol"),it.s("quantity","1"),it.s("currency","CAD"),it.n("costBasisMinor"),it.n("currentValueMinor"),it.n("updatedAt"),it.s("notes")) } }
        val rs=(0 until arr("merchantRules").length()).map { i -> arr("merchantRules").getJSONObject(i).let { MerchantRule(it.s("keyword"),it.s("category")) } }
        require(tx.all { it.id > 0 && it.amountMinor >= 0 } && tx.map { it.id }.distinct().size == tx.size) { "Invalid transaction IDs or amounts." }
        require(ac.all(InvestmentTracking::validAccount)) { "Invalid investment tracking settings." }
        require(ac.all { it.id.isNotBlank() } && ac.map { it.id }.distinct().size == ac.size) { "Invalid account IDs." }
        require(cats.all { it.name.isNotBlank() } && cats.map { it.name.lowercase(java.util.Locale.ROOT) }.distinct().size == cats.size) { "Invalid or duplicate categories." }
        val receipts = if (root.optInt("version") >= 2) {
            require(root.optJSONArray("importReceipts") != null && root.optJSONArray("categoryAliases") != null) { "Backup is incomplete." }
            (0 until arr("importReceipts").length()).map { i -> arr("importReceipts").getJSONObject(i).let { x ->
                ImportReceipt(x.s("sourceKey"),x.s("channel"),if(x.isNull("transactionId")) null else x.n("transactionId"))
            } }
        } else tx.filter { it.externalFingerprint.isNotBlank() }.distinctBy { it.externalFingerprint }.map {
            ImportReceipt("legacy:" + it.externalFingerprint,"LEGACY",it.id)
        }
        val aliases = (0 until arr("categoryAliases").length()).map { i -> arr("categoryAliases").getJSONObject(i).let { x -> CategoryAlias(x.s("sourceName"),x.s("targetName")) } }
        val txIds = tx.map { it.id }.toSet()
        if (root.optInt("version") >= 3) require(root.optJSONArray("transferDismissals") != null) { "Backup is missing transfer decisions." }
        val dismissals = (0 until arr("transferDismissals").length()).map { i ->
            arr("transferDismissals").getJSONObject(i).let { TransferDismissal.of(it.n("leftId"),it.n("rightId")) }
        }.distinct()
        require(dismissals.all { it.leftId < it.rightId && it.leftId in txIds && it.rightId in txIds }) { "Invalid dismissed transfer references." }
        if(root.optInt("version")>=8)require(root.optJSONArray("duplicateDismissals")!=null){"Backup is missing duplicate decisions."}
        val duplicateDismissals=(0 until arr("duplicateDismissals").length()).map{i->
            arr("duplicateDismissals").getJSONObject(i).let{DuplicateDismissal.of(it.n("leftId"),it.n("rightId"))}
        }.distinct()
        require(duplicateDismissals.all{it.leftId<it.rightId&&it.leftId in txIds&&it.rightId in txIds}){"Invalid duplicate decisions."}
        require(tx.all { it.balanceTreatment in setOf("AUTO","APPLY","INCLUDED") }) { "Invalid account balance reconciliation." }
        require(receipts.all { it.sourceKey.isNotBlank() && (it.transactionId == null || it.transactionId in txIds) } &&
            receipts.map { it.sourceKey }.distinct().size == receipts.size) { "Invalid import history." }
        if(root.optInt("version")>=9)require(root.optJSONArray("duplicateMerges")!=null){"Backup is missing reversible merge history."}
        val merges=(0 until arr("duplicateMerges").length()).map{i->arr("duplicateMerges").getJSONObject(i).let{m->
            DuplicateMerge(m.s("id"),m.n("keeperId"),m.n("mergedAt"),m.b("automatic"),m.s("reason"),
                m.s("originalJson"),m.s("receiptKeysJson"),m.s("channelsJson"),m.s("learningJson"))
        }}
        val receiptOwners=receipts.associate{it.sourceKey to it.transactionId}
        val archivedKeys=merges.flatMap{it.receiptKeys()}
        require(merges.map{it.id}.distinct().size==merges.size&&archivedKeys.distinct().size==archivedKeys.size&&
            merges.all{m->val original=m.original()
                m.id.isNotBlank()&&m.keeperId in txIds&&m.mergedAt>0&&original.amountMinor>=0&&
                original.matchedTransactionId==null&&original.transferGroupId==null&&
                original.balanceTreatment in setOf("AUTO","APPLY","INCLUDED")&&
                original.direction in setOf("OUTFLOW","INFLOW")&&m.receiptKeys().all{receiptOwners[it]==m.keeperId}&&
                m.channels().all{it.isNotBlank()}&&(m.learningJson.isBlank()||m.learningJson=="DISABLED"||m.learnedRule()!=null)
            }){"Invalid reversible merge history."}
        val planning = PlanningBackup.decode(root.optJSONObject("planning"),root.optInt("version"))
        PlanningBackup.validate(planning,tx)
        require(cats.all{BudgetGroups.validAssignment(it.budgetGroup,planning.groupDefinitions)}){"Invalid category group assignments."}
        val advanced=AdvancedBackup.decode(root.optJSONObject("advanced"),root.optInt("version"))
        AdvancedBackup.validate(advanced)
        val edits=(0 until arr("manualEdits").length()).map{i->arr("manualEdits").getJSONObject(i).let{e->
            ManualEdit(e.s("id"),e.n("transactionId"),e.n("changedAt"),e.s("oldMerchant"),e.s("oldCategory"),e.n("oldAmount"),e.s("oldCurrency"),e.s("oldKind"),e.s("oldStatus"),e.s("oldDirection"),e.n("oldDate"),if(e.isNull("oldAccountId"))null else e.s("oldAccountId"),e.s("oldSource"),e.b("oldConfirmed"),e.s("afterSignature"),if(e.isNull("undoneAt"))null else e.n("undoneAt"))
        }}
        require(edits.all{it.transactionId in txIds&&it.oldAmount>=0&&it.id.isNotBlank()}&&edits.map{it.id}.distinct().size==edits.size){"Invalid manual edit history."}
        // An app-private recovery copy is saved before any destructive replacement.
        val recovery = java.io.File(context.noBackupFilesDir, "pre-restore-recovery.enc")
        DeviceBackup.write(recovery,DeviceBackup.encrypt(payload(context,dao).toString()))
        java.io.File(context.filesDir,"pre-restore-recovery.json").delete()
        BudgetDatabase.get(context).withTransaction {
            dao.replaceBackup(tx,cats,ac,hs,rs,receipts,aliases,dismissals,duplicateDismissals)
            dao.restoreDuplicateMerges(merges)
            PlanningBackup.replace(BudgetDatabase.get(context).planning(),planning)
            AdvancedBackup.replace(BudgetDatabase.get(context).advanced(),advanced)
            dao.restoreManualEdits(edits)
        }
        context.getSharedPreferences("duplicate_review",Context.MODE_PRIVATE).edit().remove("distinct_groups").apply()
        root.optJSONObject("settings")?.let { p -> context.getSharedPreferences("wealth_settings",Context.MODE_PRIVATE).edit().putLong("monthly_budget_minor",p.n("monthly_budget_minor",250000L)).apply { if(p.isNull("usd_to_cad_rate")) remove("usd_to_cad_rate") else putString("usd_to_cad_rate",p.s("usd_to_cad_rate")); if(p.isNull("inr_to_cad_rate")) remove("inr_to_cad_rate") else putString("inr_to_cad_rate",p.s("inr_to_cad_rate")); if(p.has("home_card_order")) { if(p.isNull("home_card_order")) remove("home_card_order") else putString("home_card_order",ScreenLayouts.load(ScreenLayouts.HOME,p.s("home_card_order")).joinToString(",")) } }.apply() }
        val profiles=context.getSharedPreferences("wealth_settings",Context.MODE_PRIVATE)
        val edit=profiles.edit()
        val savedLayouts=root.optJSONObject("screenLayouts")
        ScreenLayouts.screens.filter{it!=ScreenLayouts.HOME}.forEach{screen->
            val key=requireNotNull(ScreenLayouts.preferenceKey(screen))
            val saved=savedLayouts?.opt(screen) as? String
            if(saved==null)edit.remove(key)
            else edit.putString(key,ScreenLayouts.load(screen,saved,cats).joinToString(","))
        }
        val compactScreens=root.optJSONObject("compactScreens")
        ScreenLayouts.screens.forEach{screen->ScreenLayouts.compactKey(screen)?.let{key->
            val value=compactScreens?.opt(screen) as? Boolean
            if(value==null)edit.remove(key) else edit.putBoolean(key,value)
        }}
        val presetJson=root.optJSONObject("dashboardPresets")
        ScreenLayouts.screens.forEach{screen->DashboardWidgets.presetKey(screen)?.let{key->
            val raw=presetJson?.opt(screen) as? String
            if(raw==null)edit.remove(key) else edit.putString(key,DashboardWidgets.encodePresets(DashboardWidgets.decodePresets(screen,raw)))
        }}
        edit.putBoolean("ui_dense",root.optBoolean("uiDense",false))
        root.optString("uiTheme","MINT").takeIf{it in setOf("MINT","BLUE","PURPLE","GOLD","AMOLED","LIGHT")}?.let{edit.putString("ui_theme",it)}
        profiles.all.keys.filter{it.startsWith("csv_profile_")||it.startsWith("csv_date_")||it.startsWith("csv_direction_")}.forEach{edit.remove(it)}
        root.optJSONObject("csvProfiles")?.let{json->json.keys().forEach{k->if(k.startsWith("csv_profile_")||k.startsWith("csv_date_")||k.startsWith("csv_direction_"))edit.putString(k,json.getString(k))}}
        edit.apply()
        root.optJSONObject("capture")?.let{c->
            val capturePrefs=context.getSharedPreferences("capture",Context.MODE_PRIVATE)
            val e=capturePrefs.edit()
            c.optJSONArray("allowed_packages")?.let{a->e.putStringSet("allowed_packages",(0 until a.length()).map{a.optString(it)}.filter{ca.personalbudget.local.capture.CaptureSources.supported(it)}.toSet())}
            if(root.optInt("version")>=7){
                ca.personalbudget.local.capture.CaptureSources.options.forEach{(_,pkg)->
                    e.remove("account_id_"+pkg).remove("account_"+pkg)
                    c.optJSONObject("accountMappings")?.optString(pkg)?.takeIf{id->ac.any{it.id==id}}?.let{id->e.putString("account_id_"+pkg,id)}
                }
            }
            e.apply()
        }
        return "Restored ${tx.size} transactions, ${cats.size} categories, ${ac.size} accounts, ${hs.size} holdings and ${rs.size} merchant rules."
    }
}
