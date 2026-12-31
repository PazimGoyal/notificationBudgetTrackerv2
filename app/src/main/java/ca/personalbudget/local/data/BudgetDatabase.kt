package ca.personalbudget.local.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Transaction::class, Category::class, MerchantRule::class, FinancialAccount::class, AssetHolding::class, ImportReceipt::class, CategoryAlias::class, ImportBatch::class, ImportBatchItem::class, TransferDismissal::class, DuplicateDismissal::class, DuplicateMerge::class, BudgetGroupDefinition::class, MonthlyPlan::class, MonthlyCategoryLimit::class, PlannedBill::class, SavingsGoal::class, WorthSnapshot::class, AccountCheck::class, TransactionSplit::class, TransactionNote::class, RefundLink::class, InvestmentEvent::class, HoldingMaturity::class, SavedSearch::class, ManualEdit::class, MonthlyGroupLimit::class, CaptureAudit::class, CaptureRule::class, IncomeSchedule::class, PayAllocation::class, MonthlyReserve::class, MortgageConfig::class, RegisteredPlan::class, PerformanceBaseline::class, AllocationTarget::class, WealthScenario::class],
    version = 16,
    exportSchema = false
)
abstract class BudgetDatabase : RoomDatabase() {
    abstract fun transactions(): TransactionDao
    abstract fun planning(): PlanningDao
    abstract fun advanced(): AdvancedDao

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

        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS monthly_plans (month TEXT NOT NULL PRIMARY KEY, householdLimit INTEGER NOT NULL, incomeTarget INTEGER NOT NULL, cardLimit INTEGER NOT NULL, nextPayday TEXT NOT NULL, rollover INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS monthly_category_limits (month TEXT NOT NULL, category TEXT NOT NULL, amount INTEGER NOT NULL, fixed INTEGER NOT NULL, PRIMARY KEY(month,category))")
                db.execSQL("CREATE TABLE IF NOT EXISTS planned_bills (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, merchant TEXT NOT NULL, amount INTEGER NOT NULL, currency TEXT NOT NULL, firstDue TEXT NOT NULL, cadence TEXT NOT NULL, accountId TEXT, lastPaidDue TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS savings_goals (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, target INTEGER NOT NULL, targetDay TEXT NOT NULL, saved INTEGER NOT NULL, accountId TEXT)")
                db.execSQL("CREATE TABLE IF NOT EXISTS worth_snapshots (day TEXT NOT NULL PRIMARY KEY, assets INTEGER NOT NULL, liabilities INTEGER NOT NULL, investments INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS account_checks (accountId TEXT NOT NULL PRIMARY KEY, checkedAt INTEGER NOT NULL, bankBalance INTEGER NOT NULL, appBalance INTEGER NOT NULL, currency TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS transaction_splits (id TEXT NOT NULL PRIMARY KEY, transactionId INTEGER NOT NULL, category TEXT NOT NULL, amount INTEGER NOT NULL, currency TEXT NOT NULL, kind TEXT NOT NULL, FOREIGN KEY(transactionId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transaction_splits_transactionId ON transaction_splits(transactionId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS transaction_notes (transactionId INTEGER NOT NULL PRIMARY KEY, tags TEXT NOT NULL, note TEXT NOT NULL, receiptUri TEXT NOT NULL, receiptName TEXT NOT NULL, FOREIGN KEY(transactionId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE TABLE IF NOT EXISTS refund_links (refundId INTEGER NOT NULL PRIMARY KEY, purchaseId INTEGER NOT NULL, FOREIGN KEY(refundId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(purchaseId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_refund_links_purchaseId ON refund_links(purchaseId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS investment_events (id TEXT NOT NULL PRIMARY KEY, holdingId TEXT NOT NULL, name TEXT NOT NULL, day TEXT NOT NULL, kind TEXT NOT NULL, currency TEXT NOT NULL, amount INTEGER NOT NULL, notes TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS holding_maturities (holdingId TEXT NOT NULL PRIMARY KEY, maturityDay TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS manual_edit_history (id TEXT NOT NULL PRIMARY KEY, transactionId INTEGER NOT NULL, changedAt INTEGER NOT NULL, oldMerchant TEXT NOT NULL, oldCategory TEXT NOT NULL, oldAmount INTEGER NOT NULL, oldCurrency TEXT NOT NULL, oldKind TEXT NOT NULL, oldStatus TEXT NOT NULL, oldDirection TEXT NOT NULL, oldDate INTEGER NOT NULL, oldAccountId TEXT, oldSource TEXT NOT NULL, oldConfirmed INTEGER NOT NULL, afterSignature TEXT NOT NULL, undoneAt INTEGER, FOREIGN KEY(transactionId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_manual_edit_history_transactionId ON manual_edit_history(transactionId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS saved_searches (name TEXT NOT NULL PRIMARY KEY, query TEXT NOT NULL, category TEXT NOT NULL, kind TEXT NOT NULL, status TEXT NOT NULL, account TEXT NOT NULL, min TEXT NOT NULL, max TEXT NOT NULL, fromDay TEXT NOT NULL, toDay TEXT NOT NULL, `order` TEXT NOT NULL)")
            }
        }

        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN valueTracked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE accounts ADD COLUMN contributionsThrough TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE accounts ADD COLUMN openingDepositsMinor INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE accounts ADD COLUMN openingWithdrawalsMinor INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE categories ADD COLUMN budgetGroup TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE TABLE IF NOT EXISTS monthly_group_limits (month TEXT NOT NULL, groupId TEXT NOT NULL, scope TEXT NOT NULL, amount INTEGER NOT NULL, PRIMARY KEY(month,groupId,scope))")
            }
        }

        internal val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS capture_audit (id TEXT NOT NULL PRIMARY KEY, source TEXT NOT NULL, occurredAt INTEGER NOT NULL, lastAt INTEGER NOT NULL, status TEXT NOT NULL, detail TEXT NOT NULL, preview TEXT NOT NULL, attempts INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS capture_rules (id TEXT NOT NULL PRIMARY KEY, source TEXT NOT NULL, mode TEXT NOT NULL, pattern TEXT NOT NULL, accountId TEXT, category TEXT NOT NULL, kind TEXT NOT NULL, merchant TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS income_schedules (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, amount INTEGER NOT NULL, firstDue TEXT NOT NULL, cadence TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS pay_allocations (id TEXT NOT NULL PRIMARY KEY, scheduleId TEXT NOT NULL, name TEXT NOT NULL, amount INTEGER NOT NULL, purpose TEXT NOT NULL, accountId TEXT)")
                db.execSQL("CREATE TABLE IF NOT EXISTS monthly_reserves (id TEXT NOT NULL PRIMARY KEY, month TEXT NOT NULL, name TEXT NOT NULL, amount INTEGER NOT NULL, funded INTEGER NOT NULL, goalId TEXT)")
                db.execSQL("CREATE TABLE IF NOT EXISTS mortgage_configs (id TEXT NOT NULL PRIMARY KEY, propertyAccountId TEXT, propertyHoldingId TEXT, rateBps INTEGER NOT NULL, payment INTEGER NOT NULL, cadence TEXT NOT NULL, compounding TEXT NOT NULL, nextDue TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS registered_plans (id TEXT NOT NULL PRIMARY KEY, accountId TEXT, owner TEXT NOT NULL, type TEXT NOT NULL, year INTEGER NOT NULL, room INTEGER NOT NULL, contributed INTEGER NOT NULL, withdrawn INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS performance_baselines (id TEXT NOT NULL PRIMARY KEY, day TEXT NOT NULL, openingValue INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS allocation_targets (id TEXT NOT NULL PRIMARY KEY, bps INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS wealth_scenarios (id TEXT NOT NULL PRIMARY KEY, initialValue INTEGER NOT NULL, monthly INTEGER NOT NULL, growthBps INTEGER NOT NULL, inflationBps INTEGER NOT NULL, years INTEGER NOT NULL, milestone INTEGER NOT NULL)")
            }
        }

        internal val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS duplicate_dismissals (leftId INTEGER NOT NULL, rightId INTEGER NOT NULL, PRIMARY KEY(leftId,rightId), FOREIGN KEY(leftId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(rightId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_duplicate_dismissals_rightId ON duplicate_dismissals(rightId)")
            }
        }

        internal val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS duplicate_merges (id TEXT NOT NULL PRIMARY KEY, keeperId INTEGER NOT NULL, mergedAt INTEGER NOT NULL, automatic INTEGER NOT NULL, reason TEXT NOT NULL, originalJson TEXT NOT NULL, receiptKeysJson TEXT NOT NULL, channelsJson TEXT NOT NULL, FOREIGN KEY(keeperId) REFERENCES transactions(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_duplicate_merges_keeperId ON duplicate_merges(keeperId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_duplicate_merges_mergedAt ON duplicate_merges(mergedAt)")
                db.execSQL("CREATE TABLE IF NOT EXISTS budget_group_definitions (id TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL)")
                db.execSQL("ALTER TABLE monthly_group_limits ADD COLUMN mode TEXT NOT NULL DEFAULT 'MANUAL'")
            }
        }

        internal val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE duplicate_merges ADD COLUMN learningJson TEXT NOT NULL DEFAULT ''")
            }
        }

        fun get(context: Context): BudgetDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                BudgetDatabase::class.java,
                "personal-budget.db"
            ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16).build().also { INSTANCE = it; ca.personalbudget.local.widget.WidgetRefresh.install(context,it); BudgetLimitAlerts.install(context.applicationContext,it) }
        }
    }
}
