package ca.personalbudget.local.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName="capture_audit")
data class CaptureAudit(@PrimaryKey val id:String, val source:String, val occurredAt:Long, val lastAt:Long, val status:String, val detail:String, val preview:String, val attempts:Int)

@Entity(tableName="capture_rules")
data class CaptureRule(@PrimaryKey val id:String, val source:String, val mode:String, val pattern:String, val accountId:String?, val category:String, val kind:String, val merchant:String)

@Entity(tableName="income_schedules")
data class IncomeSchedule(@PrimaryKey val id:String, val name:String, val amount:Long, val firstDue:String, val cadence:String)

@Entity(tableName="pay_allocations")
data class PayAllocation(@PrimaryKey val id:String, val scheduleId:String, val name:String, val amount:Long, val purpose:String, val accountId:String?)

@Entity(tableName="monthly_reserves")
data class MonthlyReserve(@PrimaryKey val id:String, val month:String, val name:String, val amount:Long, val funded:Long, val goalId:String?)

@Entity(tableName="mortgage_configs")
data class MortgageConfig(@PrimaryKey val id:String, val propertyAccountId:String?, val propertyHoldingId:String?, val rateBps:Int, val payment:Long, val cadence:String, val compounding:String, val nextDue:String)

@Entity(tableName="registered_plans")
data class RegisteredPlan(@PrimaryKey val id:String, val accountId:String?, val owner:String, val type:String, val year:Int, val room:Long, val contributed:Long, val withdrawn:Long)

@Entity(tableName="performance_baselines")
data class PerformanceBaseline(@PrimaryKey val id:String, val day:String, val openingValue:Long)

@Entity(tableName="allocation_targets")
data class AllocationTarget(@PrimaryKey val id:String, val bps:Int)

@Entity(tableName="wealth_scenarios")
data class WealthScenario(@PrimaryKey val id:String, val initialValue:Long, val monthly:Long, val growthBps:Int, val inflationBps:Int, val years:Int, val milestone:Long)

@Dao
interface AdvancedDao {
    @Query("SELECT * FROM capture_audit ORDER BY lastAt DESC")
    fun observeCaptureAudit():Flow<List<CaptureAudit>>
    @Query("SELECT * FROM capture_audit ORDER BY lastAt DESC LIMIT 1")
    fun observeLatestCapture():Flow<CaptureAudit?>
    @Query("SELECT * FROM capture_audit") suspend fun allCaptureAudit():List<CaptureAudit>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveCaptureAudit(row:CaptureAudit)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreCaptureAudit(rows:List<CaptureAudit>)
    @Query("DELETE FROM capture_audit WHERE id=:id") suspend fun deleteCaptureAudit(id:String)
    @Query("DELETE FROM capture_audit") suspend fun clearCaptureAudit()
    @Query("SELECT * FROM capture_rules ORDER BY id")
    fun observeCaptureRule():Flow<List<CaptureRule>>
    @Query("SELECT * FROM capture_rules") suspend fun allCaptureRule():List<CaptureRule>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveCaptureRule(row:CaptureRule)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreCaptureRule(rows:List<CaptureRule>)
    @Query("DELETE FROM capture_rules WHERE id=:id") suspend fun deleteCaptureRule(id:String)
    @Query("DELETE FROM capture_rules") suspend fun clearCaptureRule()
    @Query("SELECT * FROM income_schedules ORDER BY id")
    fun observeIncomeSchedule():Flow<List<IncomeSchedule>>
    @Query("SELECT * FROM income_schedules") suspend fun allIncomeSchedule():List<IncomeSchedule>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveIncomeSchedule(row:IncomeSchedule)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreIncomeSchedule(rows:List<IncomeSchedule>)
    @Query("DELETE FROM income_schedules WHERE id=:id") suspend fun deleteIncomeSchedule(id:String)
    @Query("DELETE FROM income_schedules") suspend fun clearIncomeSchedule()
    @Query("SELECT * FROM pay_allocations ORDER BY id")
    fun observePayAllocation():Flow<List<PayAllocation>>
    @Query("SELECT * FROM pay_allocations") suspend fun allPayAllocation():List<PayAllocation>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun savePayAllocation(row:PayAllocation)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restorePayAllocation(rows:List<PayAllocation>)
    @Query("DELETE FROM pay_allocations WHERE id=:id") suspend fun deletePayAllocation(id:String)
    @Query("DELETE FROM pay_allocations") suspend fun clearPayAllocation()
    @Query("SELECT * FROM monthly_reserves ORDER BY id")
    fun observeMonthlyReserve():Flow<List<MonthlyReserve>>
    @Query("SELECT * FROM monthly_reserves") suspend fun allMonthlyReserve():List<MonthlyReserve>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveMonthlyReserve(row:MonthlyReserve)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreMonthlyReserve(rows:List<MonthlyReserve>)
    @Query("DELETE FROM monthly_reserves WHERE id=:id") suspend fun deleteMonthlyReserve(id:String)
    @Query("DELETE FROM monthly_reserves") suspend fun clearMonthlyReserve()
    @Query("SELECT * FROM mortgage_configs ORDER BY id")
    fun observeMortgageConfig():Flow<List<MortgageConfig>>
    @Query("SELECT * FROM mortgage_configs") suspend fun allMortgageConfig():List<MortgageConfig>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveMortgageConfig(row:MortgageConfig)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreMortgageConfig(rows:List<MortgageConfig>)
    @Query("DELETE FROM mortgage_configs WHERE id=:id") suspend fun deleteMortgageConfig(id:String)
    @Query("DELETE FROM mortgage_configs") suspend fun clearMortgageConfig()
    @Query("SELECT * FROM registered_plans ORDER BY id")
    fun observeRegisteredPlan():Flow<List<RegisteredPlan>>
    @Query("SELECT * FROM registered_plans") suspend fun allRegisteredPlan():List<RegisteredPlan>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveRegisteredPlan(row:RegisteredPlan)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreRegisteredPlan(rows:List<RegisteredPlan>)
    @Query("DELETE FROM registered_plans WHERE id=:id") suspend fun deleteRegisteredPlan(id:String)
    @Query("DELETE FROM registered_plans") suspend fun clearRegisteredPlan()
    @Query("SELECT * FROM performance_baselines ORDER BY id")
    fun observePerformanceBaseline():Flow<List<PerformanceBaseline>>
    @Query("SELECT * FROM performance_baselines") suspend fun allPerformanceBaseline():List<PerformanceBaseline>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun savePerformanceBaseline(row:PerformanceBaseline)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restorePerformanceBaseline(rows:List<PerformanceBaseline>)
    @Query("DELETE FROM performance_baselines WHERE id=:id") suspend fun deletePerformanceBaseline(id:String)
    @Query("DELETE FROM performance_baselines") suspend fun clearPerformanceBaseline()
    @Query("SELECT * FROM allocation_targets ORDER BY id")
    fun observeAllocationTarget():Flow<List<AllocationTarget>>
    @Query("SELECT * FROM allocation_targets") suspend fun allAllocationTarget():List<AllocationTarget>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveAllocationTarget(row:AllocationTarget)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreAllocationTarget(rows:List<AllocationTarget>)
    @Query("DELETE FROM allocation_targets WHERE id=:id") suspend fun deleteAllocationTarget(id:String)
    @Query("DELETE FROM allocation_targets") suspend fun clearAllocationTarget()
    @Query("SELECT * FROM wealth_scenarios ORDER BY id")
    fun observeWealthScenario():Flow<List<WealthScenario>>
    @Query("SELECT * FROM wealth_scenarios") suspend fun allWealthScenario():List<WealthScenario>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun saveWealthScenario(row:WealthScenario)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun restoreWealthScenario(rows:List<WealthScenario>)
    @Query("DELETE FROM wealth_scenarios WHERE id=:id") suspend fun deleteWealthScenario(id:String)
    @Query("DELETE FROM wealth_scenarios") suspend fun clearWealthScenario()
    @Query("SELECT * FROM capture_audit WHERE id=:id LIMIT 1") suspend fun captureById(id:String):CaptureAudit?
    @Query("DELETE FROM capture_audit WHERE id IN (SELECT id FROM capture_audit ORDER BY lastAt DESC LIMIT -1 OFFSET 1500)") suspend fun pruneCapture()
    @androidx.room.Transaction suspend fun recordCapture(row:CaptureAudit) {
        val old=captureById(row.id)
        val trail=ca.personalbudget.local.capture.CaptureAuditTrail
        val previous=old?.let{val text=trail.summary(it.detail);text.substringAfter("\nFirst outcome: ",text.substringBefore("\nPrevious attempt:"))}
        val summary=trail.summary(row.detail)+(if(previous!=null&&previous!=trail.summary(row.detail))"\nFirst outcome: "+previous.take(400) else "")
        val detail=trail.detail(summary,old?.let{trail.links(it.detail)}.orEmpty()+trail.links(row.detail))
        saveCaptureAudit(row.copy(attempts=(old?.attempts?:0)+1,preview=row.preview.ifBlank{old?.preview.orEmpty()},detail=detail))
        pruneCapture()
    }
    @Query("DELETE FROM pay_allocations WHERE scheduleId=:scheduleId") suspend fun deleteAllocations(scheduleId:String)
    @androidx.room.Transaction suspend fun deleteIncomeWithAllocations(id:String){deleteAllocations(id);deleteIncomeSchedule(id)}
    @androidx.room.Transaction suspend fun savePayAllocationChecked(row:PayAllocation) {
        val schedule=requireNotNull(allIncomeSchedule().firstOrNull{it.id==row.scheduleId}){"Pay schedule was removed."}
        require(row.amount>0&&row.name.isNotBlank()&&row.purpose in setOf("BILLS","SAVINGS","SPENDING","OTHER"))
        val other=allPayAllocation().filter{it.scheduleId==row.scheduleId&&it.id!=row.id}.sumOf{it.amount}
        require(Math.addExact(other,row.amount)<=schedule.amount){"Allocations exceed this paycheque."}
        savePayAllocation(row)
    }
    @androidx.room.Transaction suspend fun saveIncomeScheduleChecked(row:IncomeSchedule){
        require(AdvancedPlanning.valid(row))
        require(allPayAllocation().filter{it.scheduleId==row.id}.sumOf{it.amount}<=row.amount){"Reduce existing payday allocations before reducing income."}
        saveIncomeSchedule(row)
    }
}
