package ca.personalbudget.local.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index

/** Source identities survive merges and deliberate deletions (null transactionId is a tombstone). */
@Entity(tableName = "import_receipts", indices = [Index("transactionId")])
data class ImportReceipt(
    @PrimaryKey val sourceKey: String,
    val channel: String,
    val transactionId: Long?
)

@Entity(tableName = "category_aliases")
data class CategoryAlias(@PrimaryKey val sourceName: String, val targetName: String)
