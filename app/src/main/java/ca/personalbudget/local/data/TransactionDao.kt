package ca.personalbudget.local.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {
    @Insert suspend fun insert(transaction: Transaction): Long
    @Query("SELECT * FROM transactions ORDER BY occurredAt DESC") fun observeAll(): Flow<List<Transaction>>
    @Query("SELECT COALESCE(SUM(amountMinor),0) FROM transactions WHERE status='POSTED' AND kind='PURCHASE' AND occurredAt >= :start AND occurredAt < :end") fun postedPurchases(start: Long, end: Long): Flow<Long>
    @Query("SELECT * FROM transactions WHERE externalFingerprint = :fingerprint LIMIT 1") suspend fun findFingerprint(fingerprint: String): Transaction?
    @Query("SELECT * FROM transactions WHERE status='PENDING' AND kind='HOLD' ORDER BY occurredAt DESC") suspend fun pendingHolds(): List<Transaction>
    @Query("UPDATE transactions SET status=:status, kind=:kind, category=:category WHERE id=:id") suspend fun updateClassification(id: Long, status: String, kind: String, category: String)
}
