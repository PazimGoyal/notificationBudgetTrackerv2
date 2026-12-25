package ca.personalbudget.local.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Transaction::class, Category::class, MerchantRule::class, FinancialAccount::class, AssetHolding::class],
    version = 5,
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

        fun get(context: Context): BudgetDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                BudgetDatabase::class.java,
                "personal-budget.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { INSTANCE = it }
        }
    }
}
