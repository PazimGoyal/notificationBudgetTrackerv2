package ca.personalbudget.local.data
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

/** Planning records are backed up together with their ledger parents. Strict field decoding prevents partial restores. */
object PlanningBackup {
    private fun row(vararg fields: Pair<String,Any?>) = JSONObject().apply { fields.forEach { (k,v) -> put(k,v ?: JSONObject.NULL) } }
    suspend fun encode(dao: PlanningDao): JSONObject = JSONObject().apply {
        put("GroupDefinitions",JSONArray().apply{dao.allGroupDefinitions().forEach{put(row("id" to it.id,"label" to it.label))}})
        put("GroupLimits",JSONArray().apply { dao.allGroupLimits().forEach { put(row("month" to it.month,"groupId" to it.groupId,"scope" to it.scope,"amount" to it.amount,"mode" to it.mode)) } })
        put("Plans",JSONArray().apply { dao.allPlans().forEach { put(row("month" to it.month,"householdLimit" to it.householdLimit,"incomeTarget" to it.incomeTarget,"cardLimit" to it.cardLimit,"nextPayday" to it.nextPayday,"rollover" to it.rollover)) } })
        put("Limits",JSONArray().apply { dao.allLimits().forEach { put(row("month" to it.month,"category" to it.category,"amount" to it.amount,"fixed" to it.fixed)) } })
        put("Bills",JSONArray().apply { dao.allBills().forEach { put(row("id" to it.id,"name" to it.name,"merchant" to it.merchant,"amount" to it.amount,"currency" to it.currency,"firstDue" to it.firstDue,"cadence" to it.cadence,"accountId" to it.accountId,"lastPaidDue" to it.lastPaidDue)) } })
        put("Goals",JSONArray().apply { dao.allGoals().forEach { put(row("id" to it.id,"name" to it.name,"target" to it.target,"targetDay" to it.targetDay,"saved" to it.saved,"accountId" to it.accountId)) } })
        put("Worth",JSONArray().apply { dao.allWorth().forEach { put(row("day" to it.day,"assets" to it.assets,"liabilities" to it.liabilities,"investments" to it.investments)) } })
        put("Checks",JSONArray().apply { dao.allChecks().forEach { put(row("accountId" to it.accountId,"checkedAt" to it.checkedAt,"bankBalance" to it.bankBalance,"appBalance" to it.appBalance,"currency" to it.currency)) } })
        put("Splits",JSONArray().apply { dao.allSplits().forEach { put(row("id" to it.id,"transactionId" to it.transactionId,"category" to it.category,"amount" to it.amount,"currency" to it.currency,"kind" to it.kind)) } })
        put("Notes",JSONArray().apply { dao.allNotes().forEach { put(row("transactionId" to it.transactionId,"tags" to it.tags,"note" to it.note,"receiptUri" to it.receiptUri,"receiptName" to it.receiptName)) } })
        put("Refunds",JSONArray().apply { dao.allRefunds().forEach { put(row("refundId" to it.refundId,"purchaseId" to it.purchaseId)) } })
        put("Events",JSONArray().apply { dao.allEvents().forEach { put(row("id" to it.id,"holdingId" to it.holdingId,"name" to it.name,"day" to it.day,"kind" to it.kind,"currency" to it.currency,"amount" to it.amount,"notes" to it.notes)) } })
        put("Maturities",JSONArray().apply { dao.allMaturities().forEach { put(row("holdingId" to it.holdingId,"maturityDay" to it.maturityDay)) } })
        put("Searches",JSONArray().apply { dao.allSearches().forEach { put(row("name" to it.name,"query" to it.query,"category" to it.category,"kind" to it.kind,"status" to it.status,"account" to it.account,"min" to it.min,"max" to it.max,"fromDay" to it.fromDay,"toDay" to it.toDay,"order" to it.order)) } })
    }
    fun decode(root: JSONObject?, version: Int): PlanningData {
        if (version < 4) return PlanningData()
        requireNotNull(root) { "Backup is missing planning data." }
        fun <T> read(key: String, parse: (JSONObject) -> T): List<T> {
            val array = root.getJSONArray(key); return (0 until array.length()).map { parse(array.getJSONObject(it)) }
        }
        return PlanningData(
            groupDefinitions = if(version>=9)read("GroupDefinitions"){x->BudgetGroupDefinition(x.getString("id"),x.getString("label"))}else emptyList(),
            groupLimits = if (version >= 6) read("GroupLimits") { x -> MonthlyGroupLimit(x.getString("month"),x.getString("groupId"),x.getString("scope"),x.getLong("amount"),x.optString("mode","MANUAL")) } else emptyList(),
            plans = read("Plans") { x -> MonthlyPlan(x.getString("month"),x.getLong("householdLimit"),x.getLong("incomeTarget"),x.getLong("cardLimit"),x.getString("nextPayday"),x.getBoolean("rollover")) },
            limits = read("Limits") { x -> MonthlyCategoryLimit(x.getString("month"),x.getString("category"),x.getLong("amount"),x.optBoolean("fixed",false)) },
            bills = read("Bills") { x -> PlannedBill(x.getString("id"),x.getString("name"),x.getString("merchant"),x.getLong("amount"),x.getString("currency"),x.getString("firstDue"),x.getString("cadence"),if(x.isNull("accountId")) null else x.getString("accountId"),x.getString("lastPaidDue")) },
            goals = read("Goals") { x -> SavingsGoal(x.getString("id"),x.getString("name"),x.getLong("target"),x.getString("targetDay"),x.getLong("saved"),if(x.isNull("accountId")) null else x.getString("accountId")) },
            worth = read("Worth") { x -> WorthSnapshot(x.getString("day"),x.getLong("assets"),x.getLong("liabilities"),x.getLong("investments")) },
            checks = read("Checks") { x -> AccountCheck(x.getString("accountId"),x.getLong("checkedAt"),x.getLong("bankBalance"),x.getLong("appBalance"),x.getString("currency")) },
            splits = read("Splits") { x -> TransactionSplit(x.getString("id"),x.getLong("transactionId"),x.getString("category"),x.getLong("amount"),x.getString("currency"),x.getString("kind")) },
            notes = read("Notes") { x -> TransactionNote(x.getLong("transactionId"),x.getString("tags"),x.getString("note"),x.optString("receiptUri",""),x.optString("receiptName","")) },
            refunds = read("Refunds") { x -> RefundLink(x.getLong("refundId"),x.getLong("purchaseId")) },
            events = read("Events") { x -> InvestmentEvent(x.getString("id"),x.getString("holdingId"),x.getString("name"),x.getString("day"),x.getString("kind"),x.getString("currency"),x.getLong("amount"),x.getString("notes")) },
            maturities = read("Maturities") { x -> HoldingMaturity(x.getString("holdingId"),x.getString("maturityDay")) },
            searches = read("Searches") { x -> SavedSearch(x.getString("name"),x.getString("query"),x.getString("category"),x.getString("kind"),x.getString("status"),x.getString("account"),x.getString("min"),x.getString("max"),x.getString("fromDay"),x.getString("toDay"),x.getString("order")) },
        )
    }
    fun validate(p: PlanningData, transactions: List<Transaction>) {
        val ids = transactions.map { it.id }.toSet()
        fun day(value: String) = runCatching { LocalDate.parse(value) }.isSuccess
        fun month(value: String) = runCatching { YearMonth.parse(value) }.isSuccess
        require(p.plans.all { month(it.month) && it.householdLimit >= 0 && it.incomeTarget >= 0 && it.cardLimit >= 0 && (it.nextPayday.isBlank() || day(it.nextPayday)) }) { "Invalid monthly plan." }
        require(BudgetGroups.validDefinitions(p.groupDefinitions)){"Invalid budget group definitions."}
        require(p.groupLimits.all { month(it.month) && it.groupId.isNotBlank()&&BudgetGroups.validAssignment(it.groupId,p.groupDefinitions) && BudgetScope.entries.any { s -> s.name == it.scope } && it.amount >= 0 && GroupLimitMode.entries.any{m->m.name==it.mode} && (it.mode=="MANUAL"||it.amount==0L) } &&
            p.groupLimits.map { Triple(it.month,it.groupId,it.scope) }.distinct().size == p.groupLimits.size) { "Invalid budget group limits." }
        require(p.limits.all { month(it.month) && it.category.isNotBlank() && it.amount >= 0 }) { "Invalid category budget." }
        require(p.bills.all { it.name.isNotBlank() && it.amount > 0 && Money.validCurrency(it.currency) && day(it.firstDue) && (it.lastPaidDue.isBlank() || day(it.lastPaidDue)) && it.cadence in setOf("WEEKLY","BIWEEKLY","MONTHLY","QUARTERLY","ANNUAL","ONCE") }) { "Invalid bill." }
        require(p.goals.all { it.name.isNotBlank() && it.target > 0 && it.saved >= 0 && (it.targetDay.isBlank() || day(it.targetDay)) }) { "Invalid savings goal." }
        require(p.worth.all { day(it.day) }) { "Invalid net worth snapshot." }
        require(p.checks.all { Money.validCurrency(it.currency) && it.accountId.isNotBlank() }) { "Invalid reconciliation." }
        // A split may be stale after a financial edit. Keep it for review, never use it unless its total and type match.
        require(p.splits.all { it.transactionId in ids && it.amount > 0 && it.category.isNotBlank() && Money.validCurrency(it.currency) && it.kind in setOf("PURCHASE","FEE","REFUND") }) { "Invalid split allocation." }
        require(p.notes.all { it.transactionId in ids } && p.refunds.all { it.refundId in ids && it.purchaseId in ids && it.refundId != it.purchaseId }) { "Invalid transaction references." }
        require(p.events.all { day(it.day) && it.kind in setOf("DIVIDEND","INTEREST","REALIZED_GAIN","REALIZED_LOSS") && it.amount >= 0 && Money.validCurrency(it.currency) }) { "Invalid investment event." }
        require(p.maturities.all { day(it.maturityDay) }) { "Invalid maturity date." }
    }
    suspend fun replace(dao: PlanningDao, p: PlanningData) {
        dao.clearGroupLimits(); dao.restoreGroupLimits(p.groupLimits)
        dao.clearGroupDefinitions();dao.restoreGroupDefinitions(p.groupDefinitions)
        dao.clearPlans(); dao.restorePlans(p.plans)
        dao.clearLimits(); dao.restoreLimits(p.limits)
        dao.clearBills(); dao.restoreBills(p.bills)
        dao.clearGoals(); dao.restoreGoals(p.goals)
        dao.clearWorth(); dao.restoreWorth(p.worth)
        dao.clearChecks(); dao.restoreChecks(p.checks)
        dao.clearSplits(); dao.restoreSplits(p.splits)
        dao.clearNotes(); dao.restoreNotes(p.notes)
        dao.clearRefunds(); dao.restoreRefunds(p.refunds)
        dao.clearEvents(); dao.restoreEvents(p.events)
        dao.clearMaturities(); dao.restoreMaturities(p.maturities)
        dao.clearSearches(); dao.restoreSearches(p.searches)
    }
}
