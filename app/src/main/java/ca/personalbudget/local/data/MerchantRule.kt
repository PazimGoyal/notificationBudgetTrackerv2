package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "merchant_rules")
data class MerchantRule(
    @PrimaryKey val keyword: String,
    val category: String
)
