package ca.personalbudget.local.reconcile

import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.DuplicateDismissal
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

    fun findCandidates(transactions: List<Transaction>, dismissed:Set<DuplicateDismissal> = emptySet(), channels:Map<Long,List<String>> = emptyMap(),rules:List<LearnedDuplicateRule> = emptyList()): List<DuplicateCandidateGroup> {
        val rows = transactions.sortedBy { it.occurredAt }

        if (rows.isEmpty()) return emptyList()

        val candidates = mutableListOf<DuplicateCandidateGroup>()
        val used = mutableSetOf<Long>()
        val sourceMap=rows.associate{it.id to NotificationDuplicates.sources(it,channels[it.id].orEmpty())}
        val orderedRows = rows.sortedWith(compareByDescending<Transaction> { it.matchedTransactionId != null || it.transferGroupId != null }
            .thenByDescending{it.accountId!=null&&NotificationDuplicates.isBank(sourceMap.getValue(it.id))}
            .thenByDescending { it.userConfirmed }
            .thenByDescending { it.status == "POSTED" }.thenBy { it.occurredAt })
        fun score(a: Transaction, b: Transaction): Double {
            if(DuplicateDismissal.of(a.id,b.id) in dismissed||!AutomaticDuplicates.manualCompatible(a,b)||a.amountMinor!=b.amountMinor)return 0.0
            AutomaticDuplicates.evidence(a,b,channels[a.id].orEmpty(),channels[b.id].orEmpty(),rules)?.let{return it.score/100.0}
            val asrc=sourceMap.getValue(a.id);val bsrc=sourceMap.getValue(b.id)
            if(NotificationDuplicates.possible(a,b,asrc,bsrc)){
                return if(NotificationDuplicates.strong(a,b,asrc,bsrc))0.96 else maxOf(0.42,NotificationDuplicates.merchantSimilarity(a.merchant,b.merchant)*0.8)
            }
            if (!ImportReconciler.possible(a,b)) return 0.0
            val similarity = descriptionSimilarity(a,b)
            if (a.status == "DUPLICATE_REVIEW" || b.status == "DUPLICATE_REVIEW") return maxOf(0.42, similarity)
            return if (compatibleKinds(a.kind,b.kind)) similarity else 0.0
        }
        for (left in orderedRows) {
            if (left.id in used || left.transferGroupId!=null || left.matchedTransactionId!=null) continue
            val group = mutableListOf(left)
            for (right in orderedRows) {
                if (right.id == left.id || right.id in used || right.matchedTransactionId != null || right.transferGroupId != null) continue
                if (group.all { score(it,right) >= MIN_DESCRIPTION_SIMILARITY }) group.add(right)
            }
            if (group.size < 2) continue
            used.addAll(group.map { it.id })
            val confidence = group.drop(1).minOf { (score(left,it) * 100).toInt() }.coerceIn(42,99)
            val walletPair=group.any{a->group.any{b->a.id!=b.id&&NotificationDuplicates.possible(a,b,sourceMap.getValue(a.id),sourceMap.getValue(b.id))}}
            val reason=if(walletPair)"Bank and Google Wallet alerts · same amount, currency and nearby time. Verify account and merchant."
                else "Same account, currency, amount and direction; nearby date / similar description"
            candidates.add(DuplicateCandidateGroup(group.map { it.id }.sorted().joinToString("-"),group,confidence,reason))
        }
        // Surface flagged rows even when the original has since been deleted or edited.
        rows.filter { it.status == "DUPLICATE_REVIEW" && it.id !in used }.forEach {
            candidates.add(DuplicateCandidateGroup(it.id.toString(), listOf(it), 42, "Possible duplicate; verify this record before posting"))
        }
        return candidates.sortedByDescending { it.confidence }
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
            .filter { token -> token.length > 1 && token !in ignored && token.none { ch -> ch.isDigit() } }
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
