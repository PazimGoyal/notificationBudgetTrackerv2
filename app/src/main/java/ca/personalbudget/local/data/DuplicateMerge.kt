package ca.personalbudget.local.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import ca.personalbudget.local.reconcile.LearnedDuplicateRule
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A copy removed from the live ledger, not deleted. Its full original record and
 * source identities remain available so a user can separate it without reimporting.
 * A keeper deletion intentionally deletes its archive and tombstones all receipts.
 */
@Entity(tableName="duplicate_merges",
    foreignKeys=[ForeignKey(entity=Transaction::class,parentColumns=["id"],childColumns=["keeperId"],onDelete=ForeignKey.CASCADE)],
    indices=[Index("keeperId"),Index("mergedAt")])
data class DuplicateMerge(
    @PrimaryKey val id:String,
    val keeperId:Long,
    val mergedAt:Long,
    val automatic:Boolean,
    val reason:String,
    val originalJson:String,
    val receiptKeysJson:String,
    val channelsJson:String,
    @ColumnInfo(defaultValue = "''") val learningJson:String=""
) {
    fun original():Transaction=TransactionSnapshot.decode(JSONObject(originalJson))
    fun receiptKeys():List<String> = strings(receiptKeysJson)
    fun channels():List<String> = strings(channelsJson)
    fun learnedRule():LearnedDuplicateRule?=DuplicateLearning.decode(learningJson)
    fun withReceipt(key:String,channel:String)=copy(
        receiptKeysJson=array(receiptKeys()+key),channelsJson=array(channels()+channel))
    companion object {
        internal fun array(values:List<String>)=JSONArray(values.distinct()).toString()
        private fun strings(value:String)=JSONArray(value).let{a->(0 until a.length()).map{a.getString(it)}}
        fun from(keeperId:Long,original:Transaction,receipts:List<ImportReceipt>,automatic:Boolean,reason:String,rule:LearnedDuplicateRule?=null)=
            DuplicateMerge(UUID.randomUUID().toString(),keeperId,System.currentTimeMillis(),automatic,reason,
                TransactionSnapshot.encode(original).toString(),array(receipts.map{it.sourceKey}),array(receipts.map{it.channel}),rule?.let(DuplicateLearning::encode).orEmpty())
    }
}

/** Shared, lossless serialization for transaction backup and reversible merges. */
internal object TransactionSnapshot {
    fun encode(tx:Transaction)=JSONObject().apply{
        fun field(k:String,v:Any?){put(k,v?:JSONObject.NULL)}
        field("id",tx.id);field("sourceAccount",tx.sourceAccount);field("accountId",tx.accountId)
        field("merchant",tx.merchant);field("amountMinor",tx.amountMinor);field("currency",tx.currency)
        field("occurredAt",tx.occurredAt);field("capturedAt",tx.capturedAt);field("rawText",tx.rawText)
        field("status",tx.status);field("kind",tx.kind);field("category",tx.category)
        field("externalFingerprint",tx.externalFingerprint);field("matchedTransactionId",tx.matchedTransactionId)
        field("transferGroupId",tx.transferGroupId);field("userConfirmed",tx.userConfirmed)
        field("direction",tx.direction);field("linkIgnored",tx.linkIgnored);field("balanceTreatment",tx.balanceTreatment)
        field("balanceTreatmentSnapshotAt",tx.balanceTreatmentSnapshotAt)
    }
    fun decode(x:JSONObject):Transaction {
        fun s(k:String,d:String="")=if(x.isNull(k))d else x.optString(k,d)
        fun n(k:String,d:Long=0L)=x.optLong(k,d)
        fun b(k:String)=x.optBoolean(k,false)
        return Transaction(id=n("id"),sourceAccount=s("sourceAccount"),accountId=if(x.isNull("accountId"))null else s("accountId"),
            merchant=s("merchant"),amountMinor=n("amountMinor"),currency=s("currency","CAD"),occurredAt=n("occurredAt"),
            capturedAt=n("capturedAt"),rawText=s("rawText"),status=s("status","REVIEW"),kind=s("kind","UNKNOWN"),
            category=s("category","Other"),externalFingerprint=s("externalFingerprint"),
            matchedTransactionId=if(x.isNull("matchedTransactionId"))null else n("matchedTransactionId"),
            transferGroupId=if(x.isNull("transferGroupId"))null else s("transferGroupId"),userConfirmed=b("userConfirmed"),
            direction=s("direction","OUTFLOW"),linkIgnored=b("linkIgnored"),balanceTreatment=s("balanceTreatment","AUTO"),
            balanceTreatmentSnapshotAt=if(x.isNull("balanceTreatmentSnapshotAt"))null else n("balanceTreatmentSnapshotAt"))
    }
}

/** Stored with the merge that taught (or used) this rule. Undoing a bad
 * learned match disables the evidence that enabled it; history stays intact. */
internal object DuplicateLearning {
    fun encode(rule:LearnedDuplicateRule)=JSONObject().apply{
        put("accountId",rule.accountId);put("currency",rule.currency);put("direction",rule.direction)
        put("leftSource",rule.leftSource);put("leftMerchant",rule.leftMerchant)
        put("rightSource",rule.rightSource);put("rightMerchant",rule.rightMerchant);put("allowUnassigned",rule.allowUnassigned)
    }.toString()
    fun decode(value:String):LearnedDuplicateRule? {
        if(value.isBlank())return null
        return runCatching{
            val j=JSONObject(value)
            LearnedDuplicateRule(j.getString("accountId"),j.getString("currency"),j.getString("direction"),
                j.getString("leftSource"),j.getString("leftMerchant"),j.getString("rightSource"),j.getString("rightMerchant"),
                j.optBoolean("allowUnassigned",false))
        }.getOrNull()?.takeIf{r->r.accountId.isNotBlank()&&r.currency.length==3&&r.direction in setOf("INFLOW","OUTFLOW")&&
            r.leftSource.isNotBlank()&&r.rightSource.isNotBlank()&&r.leftSource<r.rightSource&&
            r.leftMerchant.isNotBlank()&&r.rightMerchant.isNotBlank()}
    }
}
