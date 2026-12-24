package ca.personalbudget.local.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Transaction::class, Category::class, MerchantRule::class, FinancialAccount::class, AssetHolding::class],
    version = 4,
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

        fun get(context: Context): BudgetDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                BudgetDatabase::class.java,
                "personal-budget.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build().also { INSTANCE = it }
        }
    }
}
