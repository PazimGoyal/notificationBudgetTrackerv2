package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.Transaction
import java.util.Locale
import kotlin.math.abs

data class DuplicateCandidateGroup(
    val key: String,
    val transactions: List<Transaction>,
    val confidence: Int,
    val reason: String
)

/**
 * Finds likely duplicate ledger entries without changing data.
 *
 * A match requires the same amount/currency/direction, a close transaction date,
 * compatible transaction types, and sufficiently similar merchant/description text.
 * Results are suggestions only; callers must ask the user before merging or deleting.
 */
object DuplicateDetector {
    private const val MAX_DATE_DISTANCE_MS = 36L * 60L * 60L * 1000L
    private const val MIN_DESCRIPTION_SIMILARITY = 0.42

    fun findCandidates(transactions: List<Transaction>): List<DuplicateCandidateGroup> {
        val rows = transactions.filter {
            it.matchedTransactionId == null &&
                it.transferGroupId == null &&
                it.kind !in setOf("TRANSFER", "CARD_PAYMENT")
        }.sortedBy { it.occurredAt }

        if (rows.size < 2) return emptyList()

        val parent = rows.associate { it.id to it.id }.toMutableMap()
        val pairScores = mutableMapOf<Pair<Long, Long>, Double>()

        fun root(id: Long): Long {
            var current = id
            while (parent[current] != current) {
                current = parent[current] ?: current
            }
            var compress = id
            while (parent[compress] != current) {
                val next = parent[compress] ?: current
                parent[compress] = current
                compress = next
            }
            return current
        }

        fun union(a: Long, b: Long) {
            val ra = root(a)
            val rb = root(b)
            if (ra != rb) parent[rb] = ra
        }

        for (i in rows.indices) {
            val left = rows[i]
            for (j in i + 1 until rows.size) {
                val right = rows[j]
                val dateDistance = abs(right.occurredAt - left.occurredAt)
                if (dateDistance > MAX_DATE_DISTANCE_MS) {
                    if (right.occurredAt > left.occurredAt) break
                    continue
                }
                if (left.amountMinor != right.amountMinor ||
                    !left.currency.equals(right.currency, ignoreCase = true) ||
                    !left.direction.equals(right.direction, ignoreCase = true) ||
                    !compatibleKinds(left.kind, right.kind)
                ) continue

                val similarity = descriptionSimilarity(left, right)
                if (similarity >= MIN_DESCRIPTION_SIMILARITY) {
                    union(left.id, right.id)
                    pairScores[orderedPair(left.id, right.id)] = similarity
                }
            }
        }

        return rows.groupBy { root(it.id) }
            .values
            .filter { it.size > 1 }
            .map { group ->
                val ids = group.map { it.id }.toSet()
                val scores = pairScores.filterKeys { it.first in ids && it.second in ids }.values
                val confidence = ((scores.maxOrNull() ?: MIN_DESCRIPTION_SIMILARITY) * 100).toInt().coerceIn(42, 99)
                val ordered = group.sortedWith(compareBy<Transaction> { it.occurredAt }.thenBy { it.id })
                DuplicateCandidateGroup(
                    key = ordered.map { it.id }.sorted().joinToString("-"),
                    transactions = ordered,
                    confidence = confidence,
                    reason = "Same amount and currency · date within 36 hours · similar description"
                )
            }
            .sortedByDescending { it.confidence }
    }

    private fun compatibleKinds(a: String, b: String): Boolean {
        if (a.equals(b, ignoreCase = true)) return true
        val expenseKinds = setOf("PURCHASE", "FEE", "UNKNOWN")
        return a.uppercase(Locale.ROOT) in expenseKinds && b.uppercase(Locale.ROOT) in expenseKinds
    }

    private fun descriptionSimilarity(a: Transaction, b: Transaction): Double {
        val leftMerchant = normalize(a.merchant)
        val rightMerchant = normalize(b.merchant)
        val merchantScore = tokenSimilarity(leftMerchant, rightMerchant)
        val leftRaw = normalize(a.rawText)
        val rightRaw = normalize(b.rawText)
        val rawScore = tokenSimilarity(leftRaw, rightRaw) * 0.85
        val containment = if (leftMerchant.isNotBlank() && rightMerchant.isNotBlank() &&
            (leftMerchant.contains(rightMerchant) || rightMerchant.contains(leftMerchant))) 0.88 else 0.0
        val exact = if (leftMerchant.isNotBlank() && leftMerchant == rightMerchant) 1.0 else 0.0
        return maxOf(merchantScore, rawScore, containment, exact)
    }

    private fun normalize(value: String): String {
        val ignored = setOf("CARD", "DEBIT", "CREDIT", "PURCHASE", "TRANSACTION", "PENDING", "POSTED", "VISA", "MASTERCARD")
        return value.uppercase(Locale.ROOT)
            .replace(Regex("[^A-Z0-9 ]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length > 1 && it !in ignored && it.none(Char::isDigit) }
            .joinToString(" ")
    }

    private fun tokenSimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        val left = a.split(" ").toSet()
        val right = b.split(" ").toSet()
        val union = left union right
        if (union.isEmpty()) return 0.0
        return (left intersect right).size.toDouble() / union.size
    }

    private fun orderedPair(a: Long, b: Long): Pair<Long, Long> =
        if (a <= b) a to b else b to a
}
