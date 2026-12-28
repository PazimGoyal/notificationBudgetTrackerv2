package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import ca.personalbudget.local.reconcile.ImportReconciler

/** Device-local audit record. A snapshot is reversible only while it is unchanged. */
@Entity(tableName = "import_batches")
data class ImportBatch(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String?,
    val accountName: String,
    val importedAt: Long,
    val added: Int,
    val matched: Int,
    val duplicateReview: Int,
    val linked: Int,
    val previousBalance: Long?,
    val previousAsOf: Long?,
    val previousRecordedAt: Long?,
    val appliedSnapshotSignature: String?,
    val undoneAt: Long? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val skipped: Int = 0
)

@Entity(tableName = "import_batch_items", primaryKeys = ["batchId", "transactionId"])
data class ImportBatchItem(val batchId: Long, val transactionId: Long, val signature: String)

data class StatementSnapshot(val balance: Long, val asOf: Long)

/** Length-prefixed values prevent delimiter collisions in audit signatures. */
object ImportAudit {
    private fun signature(vararg values: Any?): String = ImportReconciler.hash(
        values.joinToString("") { value -> value?.toString()?.let { "${it.length}:$it" } ?: "-:" }
    )

    fun transaction(row: Transaction) = with(row) {
        val base = signature(id, sourceAccount, accountId, merchant, amountMinor, currency, occurredAt, capturedAt,
            rawText, status, kind, category, externalFingerprint, matchedTransactionId, transferGroupId,
            userConfirmed, direction)
        // Existing audit signatures remain valid when the new fields are untouched.
        if (!linkIgnored && balanceTreatment == "AUTO" && balanceTreatmentSnapshotAt == null) base
        else signature(base, linkIgnored, balanceTreatment, balanceTreatmentSnapshotAt)
    }

    fun account(row: FinancialAccount) = with(row) {
        val base = signature(id, name, institution, type, currency, balanceMinor, updatedAt, snapshotRecordedAt, notes)
        if (!valueTracked && contributionsThrough.isEmpty() && openingDepositsMinor == 0L && openingWithdrawalsMinor == 0L) base
        else signature(base, valueTracked, contributionsThrough, openingDepositsMinor, openingWithdrawalsMinor)
    }

    fun canUndo(row: Transaction, item: ImportBatchItem, receipts: List<ImportReceipt>): Boolean =
        row.id == item.transactionId && transaction(row) == item.signature &&
            row.status in setOf("REVIEW", "DUPLICATE_REVIEW") && !row.userConfirmed &&
            row.transferGroupId == null && row.matchedTransactionId == null &&
            receipts.size == 1 && receipts.single().channel == "CSV" &&
            receipts.single().transactionId == row.id && receipts.single().sourceKey == row.externalFingerprint
}
