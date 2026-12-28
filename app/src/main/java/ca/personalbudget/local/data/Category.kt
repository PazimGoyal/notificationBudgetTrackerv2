package ca.personalbudget.local.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "categories")
data class Category(
    @PrimaryKey val name: String,
    @ColumnInfo(defaultValue = "0") val monthlyBudgetMinor: Long = 0L,
    @ColumnInfo(defaultValue = "''") val budgetGroup: String = ""
)
