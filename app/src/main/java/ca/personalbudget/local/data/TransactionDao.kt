package ca.personalbudget.local.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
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

    @Query("SELECT * FROM transactions WHERE status='PENDING' AND kind='HOLD' ORDER BY occurredAt DESC")
    suspend fun pendingHolds(): List<Transaction>

    @Query("UPDATE transactions SET status=:status, kind=:kind, category=:category WHERE id=:id")
    suspend fun updateClassification(id: Long, status: String, kind: String, category: String)

    @Query("UPDATE transactions SET merchant=:merchant, amountMinor=:amountMinor, kind=:kind, status=:status, category=:category, userConfirmed=1 WHERE id=:id")
    suspend fun updateTransaction(id: Long, merchant: String, amountMinor: Long, kind: String, status: String, category: String)

    @Query("DELETE FROM transactions WHERE id=:id")
    suspend fun deleteTransaction(id: Long)
}
