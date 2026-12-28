package ca.personalbudget.local.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class CategorySpend(val category: String, val amountMinor: Long)

@Dao
interface TransactionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAccount(account: FinancialAccount)

    @Query("SELECT * FROM accounts ORDER BY type, name COLLATE NOCASE")
    fun observeAccounts(): Flow<List<FinancialAccount>>


    @Query("SELECT * FROM accounts WHERE lower(name)=lower(:name) ORDER BY id LIMIT 1")
    suspend fun findAccountByName(name: String): FinancialAccount?
    @Query("UPDATE transactions SET accountId=:accountId, sourceAccount=:accountName WHERE id=:id")
    suspend fun assignTransactionAccount(id: Long, accountId: String?, accountName: String)
    @Query("UPDATE transactions SET transferGroupId=:groupId, matchedTransactionId=:counterpartId, status='POSTED' WHERE id=:id")
    suspend fun linkTransferSide(id: Long, groupId: String, counterpartId: Long)
    @Query("DELETE FROM asset_holdings WHERE accountId=:accountId")
    suspend fun deleteHoldingsForAccount(accountId: String)

    @Query("DELETE FROM accounts WHERE id=:id")
    suspend fun deleteAccount(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveHolding(holding: AssetHolding)

    @Query("SELECT * FROM asset_holdings ORDER BY assetType, name COLLATE NOCASE")
    fun observeHoldings(): Flow<List<AssetHolding>>

    @Query("DELETE FROM asset_holdings WHERE id=:id")
    suspend fun deleteHolding(id: String)

    @Insert
    suspend fun insert(transaction: Transaction): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategories(categories: List<Category>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCategory(category: Category)

    @Query("SELECT * FROM categories ORDER BY name COLLATE NOCASE")
    fun observeCategories(): Flow<List<Category>>

    @Query("UPDATE categories SET monthlyBudgetMinor = :budgetMinor WHERE name = :name")
    suspend fun updateCategoryBudget(name: String, budgetMinor: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMerchantRule(rule: MerchantRule)

    @Query("SELECT * FROM merchant_rules ORDER BY LENGTH(keyword) DESC")
    suspend fun getMerchantRules(): List<MerchantRule>

    @Query("SELECT * FROM transactions ORDER BY occurredAt DESC")
    fun observeAll(): Flow<List<Transaction>>

    @Query("SELECT COALESCE(SUM(amountMinor),0) FROM transactions WHERE status='POSTED' AND kind='PURCHASE' AND occurredAt >= :start AND occurredAt < :end")
    fun postedPurchases(start: Long, end: Long): Flow<Long>

    @Query("SELECT COALESCE(SUM(CASE WHEN kind IN ('PURCHASE','FEE') THEN amountMinor WHEN kind='REFUND' THEN -amountMinor ELSE 0 END),0) FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end")
    fun monthlyBudgetSpent(start: Long, end: Long): Flow<Long>

    @Query("SELECT * FROM transactions WHERE externalFingerprint = :fingerprint LIMIT 1")
    suspend fun findFingerprint(fingerprint: String): Transaction?

    @Query("UPDATE transactions SET matchedTransactionId=:counterpartId WHERE id=:id")
    suspend fun setMatchedTransaction(id: Long, counterpartId: Long?)

    @Query("UPDATE transactions SET merchant=:merchant, userConfirmed=1 WHERE id=:id")
    suspend fun updateMerchant(id: Long, merchant: String)

    @Query("SELECT * FROM transactions WHERE status='PENDING' AND kind='HOLD' ORDER BY occurredAt DESC")
    suspend fun pendingHolds(): List<Transaction>

    @Query("UPDATE transactions SET status=:status, kind=:kind, category=:category WHERE id=:id")
    suspend fun updateClassification(id: Long, status: String, kind: String, category: String)

    @Query("UPDATE transactions SET merchant=:merchant, amountMinor=:amountMinor, kind=:kind, status=:status, category=:category, userConfirmed=1 WHERE id=:id")
    suspend fun updateTransaction(id: Long, merchant: String, amountMinor: Long, kind: String, status: String, category: String)

    @Query("UPDATE transactions SET merchant=:merchant, amountMinor=:amountMinor, kind=:kind, status=:status, category=:category, direction=:direction, occurredAt=:occurredAt, accountId=:accountId, sourceAccount=:sourceAccount, userConfirmed=1 WHERE id=:id")
    suspend fun updateTransactionDetails(id: Long, merchant: String, amountMinor: Long, kind: String, status: String, category: String, direction: String, occurredAt: Long, accountId: String?, sourceAccount: String)

    @Query("UPDATE transactions SET category=:category, kind=:kind, status=:status, userConfirmed=1 WHERE id IN (:ids)")
    suspend fun updateCategoryAndKindForIds(ids: List<Long>, category: String, kind: String, status: String): Int

    @Query("UPDATE transactions SET category=:category, kind=:kind, status=:status, direction=CASE WHEN :direction IS NULL THEN direction ELSE :direction END, accountId=CASE WHEN :applyAccount=1 THEN :accountId ELSE accountId END, sourceAccount=CASE WHEN :applyAccount=1 THEN :sourceAccount ELSE sourceAccount END, userConfirmed=1 WHERE id IN (:ids)")
    suspend fun bulkUpdateTransactionDetails(ids: List<Long>, category: String, kind: String, status: String, direction: String?, applyAccount: Boolean, accountId: String?, sourceAccount: String): Int

    @Query("UPDATE transactions SET category=CASE WHEN :applyCategory=1 THEN :category ELSE category END, kind=CASE WHEN :applyKind=1 THEN :kind ELSE kind END, status=CASE WHEN :applyStatus=1 THEN :status ELSE status END, direction=CASE WHEN :applyDirection=1 THEN :direction ELSE direction END, accountId=CASE WHEN :applyAccount=1 THEN :accountId ELSE accountId END, sourceAccount=CASE WHEN :applyAccount=1 THEN :sourceAccount ELSE sourceAccount END, occurredAt=CASE WHEN :applyDate=1 THEN :occurredAt ELSE occurredAt END, userConfirmed=CASE WHEN :applyStatus=1 AND :status='POSTED' THEN 1 ELSE userConfirmed END WHERE id IN (:ids)")
    suspend fun bulkUpdateSelectedFields(
        ids: List<Long>,
        applyCategory: Boolean, category: String,
        applyKind: Boolean, kind: String,
        applyStatus: Boolean, status: String,
        applyDirection: Boolean, direction: String,
        applyAccount: Boolean, accountId: String?, sourceAccount: String,
        applyDate: Boolean, occurredAt: Long
    ): Int

    @Query("SELECT COALESCE(SUM(CASE WHEN kind IN ('PURCHASE','FEE') THEN amountMinor WHEN kind='REFUND' THEN -amountMinor ELSE 0 END),0) FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end")
    suspend fun widgetSpent(start: Long, end: Long): Long

    @Query("SELECT COALESCE(SUM(amountMinor),0) FROM transactions WHERE status='POSTED' AND kind='INCOME' AND occurredAt >= :start AND occurredAt < :end")
    suspend fun widgetIncome(start: Long, end: Long): Long

    @Query("SELECT COUNT(*) FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end")
    suspend fun widgetTransactionCount(start: Long, end: Long): Int

    @Query("SELECT category, SUM(CASE WHEN kind IN ('PURCHASE','FEE') THEN amountMinor WHEN kind='REFUND' THEN -amountMinor ELSE 0 END) AS amountMinor FROM transactions WHERE status='POSTED' AND occurredAt >= :start AND occurredAt < :end AND kind IN ('PURCHASE','FEE','REFUND') GROUP BY category ORDER BY amountMinor DESC LIMIT 3")
    suspend fun widgetTopCategories(start: Long, end: Long): List<CategorySpend>

    @Query("UPDATE transactions SET rawText=:rawText WHERE id=:id")
    suspend fun updateMergedTransactionProvenance(id: Long, rawText: String)

    @Query("DELETE FROM transactions WHERE id IN (:ids)")
    suspend fun deleteTransactions(ids: List<Long>)

    @androidx.room.Transaction
    suspend fun mergeDuplicateRecords(keepId: Long, mergedRawText: String, duplicateIds: List<Long>) {
        updateMergedTransactionProvenance(keepId, mergedRawText)
        if (duplicateIds.isNotEmpty()) deleteTransactions(duplicateIds)
    }

    @Query("SELECT * FROM categories WHERE name=:name LIMIT 1")
    suspend fun findCategory(name: String): Category?

    @Query("UPDATE transactions SET category=:target WHERE category=:source")
    suspend fun reassignTransactionsForCategory(source: String, target: String)

    @Query("UPDATE merchant_rules SET category=:target WHERE category=:source")
    suspend fun reassignMerchantRulesForCategory(source: String, target: String)

    @Query("DELETE FROM categories WHERE name=:name")
    suspend fun deleteCategory(name: String)

    @androidx.room.Transaction
    suspend fun moveAndDeleteCategories(sourceNames: List<String>, targetName: String) {
        insertCategory(Category(targetName))
        sourceNames.distinct().filterNot { it.equals(targetName, ignoreCase = true) }.forEach { source ->
            reassignTransactionsForCategory(source, targetName)
            reassignMerchantRulesForCategory(source, targetName)
            deleteCategory(source)
        }
    }

    @androidx.room.Transaction
    suspend fun renameCategory(sourceName: String, newName: String) {
        val source = findCategory(sourceName) ?: return
        val cleaned = newName.trim()
        if (cleaned.isBlank() || cleaned.equals(sourceName, ignoreCase = true)) return
        insertCategory(Category(cleaned, source.monthlyBudgetMinor))
        reassignTransactionsForCategory(sourceName, cleaned)
        reassignMerchantRulesForCategory(sourceName, cleaned)
        deleteCategory(sourceName)
    }

    @Query("DELETE FROM transactions WHERE id=:id")
    suspend fun deleteTransaction(id: Long)
    @Query("DELETE FROM transactions") suspend fun clearTransactions()
    @Query("DELETE FROM categories") suspend fun clearCategories()
    @Query("DELETE FROM merchant_rules") suspend fun clearMerchantRules()
    @Query("DELETE FROM accounts") suspend fun clearAccounts()
    @Query("DELETE FROM asset_holdings") suspend fun clearHoldings()
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreTransactions(rows: List<Transaction>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreCategories(rows: List<Category>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreMerchantRules(rows: List<MerchantRule>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreAccounts(rows: List<FinancialAccount>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun restoreHoldings(rows: List<AssetHolding>)

}
