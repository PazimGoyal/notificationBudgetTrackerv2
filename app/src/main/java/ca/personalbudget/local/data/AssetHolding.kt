package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** quantity is text to preserve decimal precision; monetary values use minor units. */
@Entity(tableName = "asset_holdings")
data class AssetHolding(
    @PrimaryKey val id: String,
    val accountId: String,
    val assetType: String,
    val name: String,
    val symbol: String = "",
    val quantity: String = "1",
    val currency: String = "CAD",
    val costBasisMinor: Long,
    val currentValueMinor: Long,
    val updatedAt: Long = System.currentTimeMillis(),
    val notes: String = ""
)
