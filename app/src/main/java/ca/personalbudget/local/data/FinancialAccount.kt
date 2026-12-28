package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** balanceMinor is non-negative; liability types are subtracted from net worth. */
@Entity(tableName = "accounts")
data class FinancialAccount(
    @PrimaryKey val id: String,
    val name: String,
    val institution: String = "",
    val type: String,
    val currency: String = "CAD",
    val balanceMinor: Long,
    val updatedAt: Long = System.currentTimeMillis(),
    val notes: String = "",
    @androidx.room.ColumnInfo(defaultValue = "0") val snapshotRecordedAt: Long = System.currentTimeMillis(),
    @androidx.room.ColumnInfo(defaultValue = "0") val archived: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "0") val valueTracked: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "''") val contributionsThrough: String = "",
    @androidx.room.ColumnInfo(defaultValue = "0") val openingDepositsMinor: Long = 0,
    @androidx.room.ColumnInfo(defaultValue = "0") val openingWithdrawalsMinor: Long = 0
) {
    val isLiability: Boolean
        get() = type in setOf("CREDIT_CARD", "LOAN", "MORTGAGE")
}
