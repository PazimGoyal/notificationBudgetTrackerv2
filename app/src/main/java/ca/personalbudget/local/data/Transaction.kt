package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index

/** Amounts are stored in minor currency units (cents). */
@Entity(tableName = "transactions", indices = [Index(value = ["amountMinor","direction","occurredAt"]), Index(value = ["accountId"])])
data class Transaction(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceAccount: String,
    val accountId: String? = null,
    val merchant: String,
    val amountMinor: Long,
    val currency: String = "CAD",
    val occurredAt: Long,
    val capturedAt: Long = System.currentTimeMillis(),
    val rawText: String,
    val status: String, // PENDING, POSTED, REVIEW
    val kind: String, // PURCHASE, HOLD, TRANSFER, CARD_PAYMENT, REFUND, INCOME, FEE, UNKNOWN
    val category: String,
    val externalFingerprint: String,
    val matchedTransactionId: Long? = null,
    val transferGroupId: String? = null,
    val userConfirmed: Boolean = false,
    /** OUTFLOW for money leaving this account; INFLOW for money arriving. */
    val direction: String = "OUTFLOW",
    @androidx.room.ColumnInfo(defaultValue = "0") val linkIgnored: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "'AUTO'") val balanceTreatment: String = "AUTO",
    val balanceTreatmentSnapshotAt: Long? = null
)
