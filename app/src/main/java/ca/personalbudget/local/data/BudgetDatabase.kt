package ca.personalbudget.local.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Transaction::class, Category::class, MerchantRule::class, FinancialAccount::class, AssetHolding::class, ImportReceipt::class, CategoryAlias::class, ImportBatch::class, ImportBatchItem::class, TransferDismissal::class],
    version = 9,
    exportSchema = false
)
abstract class BudgetDatabase : RoomDatabase() {
    abstract fun transactions(): TransactionDao

    companion object {
        @Volatile private var INSTANCE: BudgetDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS categories (" +
                        "name TEXT NOT NULL PRIMARY KEY, " +
                        "monthlyBudgetMinor INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS merchant_rules (" +
                        "keyword TEXT NOT NULL PRIMARY KEY, " +
                        "category TEXT NOT NULL)"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS accounts (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, institution TEXT NOT NULL, type TEXT NOT NULL, currency TEXT NOT NULL, balanceMinor INTEGER NOT NULL, updatedAt INTEGER NOT NULL, notes TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS asset_holdings (id TEXT NOT NULL PRIMARY KEY, accountId TEXT NOT NULL, assetType TEXT NOT NULL, name TEXT NOT NULL, symbol TEXT NOT NULL, quantity TEXT NOT NULL, currency TEXT NOT NULL, costBasisMinor INTEGER NOT NULL, currentValueMinor INTEGER NOT NULL, updatedAt INTEGER NOT NULL, notes TEXT NOT NULL)")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN direction TEXT NOT NULL DEFAULT 'OUTFLOW'")
            }
        }


        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN accountId TEXT")
                db.execSQL("ALTER TABLE transactions ADD COLUMN transferGroupId TEXT")
                db.execSQL("INSERT INTO accounts (id,name,institution,type,currency,balanceMinor,updatedAt,notes) SELECT 'legacy_' || lower(replace(trim(t.sourceAccount),' ','_')), trim(t.sourceAccount), '', 'CHEQUING', 'CAD', 0, CAST(strftime('%s','now') AS INTEGER)*1000, 'Created during account-link migration; verify account type and balance' FROM transactions t WHERE trim(t.sourceAccount) <> '' AND NOT EXISTS (SELECT 1 FROM accounts a WHERE lower(trim(a.name))=lower(trim(t.sourceAccount))) GROUP BY lower(trim(t.sourceAccount))")
                db.execSQL("UPDATE transactions SET accountId = (SELECT id FROM accounts WHERE lower(trim(accounts.name)) = lower(trim(transactions.sourceAccount)) ORDER BY id LIMIT 1) WHERE accountId IS NULL")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN snapshotRecordedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE accounts SET snapshotRecordedAt=updatedAt")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_amountMinor_direction_occurredAt ON transactions (amountMinor,direction,occurredAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transactions_accountId ON transactions (accountId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS import_receipts (sourceKey TEXT NOT NULL PRIMARY KEY, channel TEXT NOT NULL, transactionId INTEGER)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_import_receipts_transactionId ON import_receipts (transactionId)")
                db.execSQL("INSERT OR IGNORE INTO import_receipts SELECT 'legacy:' || externalFingerprint, 'LEGACY', id FROM transactions WHERE externalFingerprint <> '' ORDER BY id")
                db.execSQL("CREATE TABLE IF NOT EXISTS category_aliases (sourceName TEXT NOT NULL PRIMARY KEY, targetName TEXT NOT NULL)")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS import_batches (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, accountId TEXT, accountName TEXT NOT NULL, importedAt INTEGER NOT NULL, added INTEGER NOT NULL, matched INTEGER NOT NULL, duplicateReview INTEGER NOT NULL, linked INTEGER NOT NULL, previousBalance INTEGER, previousAsOf INTEGER, previousRecordedAt INTEGER, appliedSnapshotSignature TEXT, undoneAt INTEGER)")
                db.execSQL("CREATE TABLE IF NOT EXISTS import_batch_items (batchId INTEGER NOT NULL, transactionId INTEGER NOT NULL, signature TEXT NOT NULL, PRIMARY KEY(batchId, transactionId))")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE import_batches ADD COLUMN skipped INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN linkIgnored INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN balanceTreatment TEXT NOT NULL DEFAULT 'AUTO'")
                db.execSQL("ALTER TABLE transactions ADD COLUMN balanceTreatmentSnapshotAt INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS transfer_dismissals (leftId INTEGER NOT NULL, rightId INTEGER NOT NULL, PRIMARY KEY(leftId, rightId))")
            }
        }

        fun get(context: Context): BudgetDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                BudgetDatabase::class.java,
                "personal-budget.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9).build().also { INSTANCE = it }
        }
    }
}
