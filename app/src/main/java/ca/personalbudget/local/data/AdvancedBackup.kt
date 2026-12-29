package ca.personalbudget.local.data

import org.json.JSONArray
import org.json.JSONObject

data class AdvancedData(val captureRule:List<CaptureRule> = emptyList(),
    val incomeSchedule:List<IncomeSchedule> = emptyList(),
    val payAllocation:List<PayAllocation> = emptyList(),
    val monthlyReserve:List<MonthlyReserve> = emptyList(),
    val mortgageConfig:List<MortgageConfig> = emptyList(),
    val registeredPlan:List<RegisteredPlan> = emptyList(),
    val performanceBaseline:List<PerformanceBaseline> = emptyList(),
    val allocationTarget:List<AllocationTarget> = emptyList(),
    val wealthScenario:List<WealthScenario> = emptyList())

object AdvancedBackup {
    private fun obj(vararg pairs:Pair<String,Any?>)=JSONObject().apply{pairs.forEach{(k,v)->put(k,v?:JSONObject.NULL)}}
    suspend fun encode(dao:AdvancedDao)=JSONObject().apply{
        put("capture_rules",JSONArray().apply{dao.allCaptureRule().forEach{r->put(obj("id" to r.id,"source" to r.source,"mode" to r.mode,"pattern" to r.pattern,"accountId" to r.accountId,"category" to r.category,"kind" to r.kind,"merchant" to r.merchant))}})
        put("income_schedules",JSONArray().apply{dao.allIncomeSchedule().forEach{r->put(obj("id" to r.id,"name" to r.name,"amount" to r.amount,"firstDue" to r.firstDue,"cadence" to r.cadence))}})
        put("pay_allocations",JSONArray().apply{dao.allPayAllocation().forEach{r->put(obj("id" to r.id,"scheduleId" to r.scheduleId,"name" to r.name,"amount" to r.amount,"purpose" to r.purpose,"accountId" to r.accountId))}})
        put("monthly_reserves",JSONArray().apply{dao.allMonthlyReserve().forEach{r->put(obj("id" to r.id,"month" to r.month,"name" to r.name,"amount" to r.amount,"funded" to r.funded,"goalId" to r.goalId))}})
        put("mortgage_configs",JSONArray().apply{dao.allMortgageConfig().forEach{r->put(obj("id" to r.id,"propertyAccountId" to r.propertyAccountId,"propertyHoldingId" to r.propertyHoldingId,"rateBps" to r.rateBps,"payment" to r.payment,"cadence" to r.cadence,"compounding" to r.compounding,"nextDue" to r.nextDue))}})
        put("registered_plans",JSONArray().apply{dao.allRegisteredPlan().forEach{r->put(obj("id" to r.id,"accountId" to r.accountId,"owner" to r.owner,"type" to r.type,"year" to r.year,"room" to r.room,"contributed" to r.contributed,"withdrawn" to r.withdrawn))}})
        put("performance_baselines",JSONArray().apply{dao.allPerformanceBaseline().forEach{r->put(obj("id" to r.id,"day" to r.day,"openingValue" to r.openingValue))}})
        put("allocation_targets",JSONArray().apply{dao.allAllocationTarget().forEach{r->put(obj("id" to r.id,"bps" to r.bps))}})
        put("wealth_scenarios",JSONArray().apply{dao.allWealthScenario().forEach{r->put(obj("id" to r.id,"initialValue" to r.initialValue,"monthly" to r.monthly,"growthBps" to r.growthBps,"inflationBps" to r.inflationBps,"years" to r.years,"milestone" to r.milestone))}})
    }
    fun decode(root:JSONObject?,version:Int):AdvancedData {
        if(version<7)return AdvancedData()
        requireNotNull(root){"Backup is missing advanced planning data."}
        fun <T> read(key:String,parse:(JSONObject)->T):List<T>{val a=root.getJSONArray(key);return (0 until a.length()).map{parse(a.getJSONObject(it))}}
        return AdvancedData(
            captureRule=read("capture_rules"){x->CaptureRule(x.getString("id"),x.getString("source"),x.getString("mode"),x.getString("pattern"),if(x.isNull("accountId"))null else x.getString("accountId"),x.getString("category"),x.getString("kind"),x.getString("merchant"))},
            incomeSchedule=read("income_schedules"){x->IncomeSchedule(x.getString("id"),x.getString("name"),x.getLong("amount"),x.getString("firstDue"),x.getString("cadence"))},
            payAllocation=read("pay_allocations"){x->PayAllocation(x.getString("id"),x.getString("scheduleId"),x.getString("name"),x.getLong("amount"),x.getString("purpose"),if(x.isNull("accountId"))null else x.getString("accountId"))},
            monthlyReserve=read("monthly_reserves"){x->MonthlyReserve(x.getString("id"),x.getString("month"),x.getString("name"),x.getLong("amount"),x.getLong("funded"),if(x.isNull("goalId"))null else x.getString("goalId"))},
            mortgageConfig=read("mortgage_configs"){x->MortgageConfig(x.getString("id"),if(x.isNull("propertyAccountId"))null else x.getString("propertyAccountId"),if(x.isNull("propertyHoldingId"))null else x.getString("propertyHoldingId"),x.getInt("rateBps"),x.getLong("payment"),x.getString("cadence"),x.getString("compounding"),x.getString("nextDue"))},
            registeredPlan=read("registered_plans"){x->RegisteredPlan(x.getString("id"),if(x.isNull("accountId"))null else x.getString("accountId"),x.getString("owner"),x.getString("type"),x.getInt("year"),x.getLong("room"),x.getLong("contributed"),x.getLong("withdrawn"))},
            performanceBaseline=read("performance_baselines"){x->PerformanceBaseline(x.getString("id"),x.getString("day"),x.getLong("openingValue"))},
            allocationTarget=read("allocation_targets"){x->AllocationTarget(x.getString("id"),x.getInt("bps"))},
            wealthScenario=read("wealth_scenarios"){x->WealthScenario(x.getString("id"),x.getLong("initialValue"),x.getLong("monthly"),x.getInt("growthBps"),x.getInt("inflationBps"),x.getInt("years"),x.getLong("milestone"))},
        )
    }
    fun validate(d:AdvancedData){
        require(d.captureRule.map{it.id}.distinct().size==d.captureRule.size&&d.captureRule.all{AdvancedPlanning.valid(it)}){"Invalid capture_rules in backup."}
        require(d.incomeSchedule.map{it.id}.distinct().size==d.incomeSchedule.size&&d.incomeSchedule.all{AdvancedPlanning.valid(it)}){"Invalid income_schedules in backup."}
        require(d.payAllocation.map{it.id}.distinct().size==d.payAllocation.size&&d.payAllocation.all{AdvancedPlanning.valid(it)}){"Invalid pay_allocations in backup."}
        require(d.monthlyReserve.map{it.id}.distinct().size==d.monthlyReserve.size&&d.monthlyReserve.all{AdvancedPlanning.valid(it)}){"Invalid monthly_reserves in backup."}
        require(d.mortgageConfig.map{it.id}.distinct().size==d.mortgageConfig.size&&d.mortgageConfig.all{AdvancedPlanning.valid(it)}){"Invalid mortgage_configs in backup."}
        require(d.registeredPlan.map{it.id}.distinct().size==d.registeredPlan.size&&d.registeredPlan.all{AdvancedPlanning.valid(it)}){"Invalid registered_plans in backup."}
        require(d.performanceBaseline.map{it.id}.distinct().size==d.performanceBaseline.size&&d.performanceBaseline.all{AdvancedPlanning.valid(it)}){"Invalid performance_baselines in backup."}
        require(d.allocationTarget.map{it.id}.distinct().size==d.allocationTarget.size&&d.allocationTarget.all{AdvancedPlanning.valid(it)}){"Invalid allocation_targets in backup."}
        require(d.wealthScenario.map{it.id}.distinct().size==d.wealthScenario.size&&d.wealthScenario.all{AdvancedPlanning.valid(it)}){"Invalid wealth_scenarios in backup."}
        require(d.payAllocation.all{a->d.incomeSchedule.any{it.id==a.scheduleId}}){"Missing income schedule."}
        require(d.incomeSchedule.all{s->d.payAllocation.filter{it.scheduleId==s.id}.fold(0L){a,b->Math.addExact(a,b.amount)}<=s.amount}){"Pay allocations exceed income."}
        require(d.allocationTarget.sumOf{it.bps}<=10000){"Allocation targets exceed 100%."}
    }
    suspend fun replace(dao:AdvancedDao,d:AdvancedData){
        dao.clearCaptureAudit()
        dao.clearCaptureRule();dao.restoreCaptureRule(d.captureRule)
        dao.clearIncomeSchedule();dao.restoreIncomeSchedule(d.incomeSchedule)
        dao.clearPayAllocation();dao.restorePayAllocation(d.payAllocation)
        dao.clearMonthlyReserve();dao.restoreMonthlyReserve(d.monthlyReserve)
        dao.clearMortgageConfig();dao.restoreMortgageConfig(d.mortgageConfig)
        dao.clearRegisteredPlan();dao.restoreRegisteredPlan(d.registeredPlan)
        dao.clearPerformanceBaseline();dao.restorePerformanceBaseline(d.performanceBaseline)
        dao.clearAllocationTarget();dao.restoreAllocationTarget(d.allocationTarget)
        dao.clearWealthScenario();dao.restoreWealthScenario(d.wealthScenario)
    }
}
