package ca.personalbudget.local.reconcile

import java.util.Locale

data class Classification(val status: String, val kind: String, val category: String, val needsReview: Boolean)

object TransactionClassifier {
    /** Conservative rules: ambiguous events go to REVIEW rather than being silently excluded. */
    fun classify(text: String, amount: Double): Classification {
        val s = text.lowercase(Locale.CANADA)
        if (listOf("pre-author", "preauthor", "authorization", "authorisation", "temporary hold", "pending hold").any(s::contains))
            return Classification("PENDING", "HOLD", "Petrol / authorization hold", false)
        if (listOf("payment received", "thank you for your payment", "credit card payment", "card payment").any(s::contains))
            return Classification("POSTED", "CARD_PAYMENT", "Credit-card payment", false)
        if (listOf("interac e-transfer", "etransfer", "e-transfer", "funds transfer", "transfer to", "transfer from").any(s::contains))
            return Classification("REVIEW", "TRANSFER", "Possible account transfer", true)
        if (listOf("refund", "reversal", "returned").any(s::contains))
            return Classification("POSTED", "REFUND", "Refund", false)
        if (listOf("interest", "annual fee", "service fee", "overlimit fee").any(s::contains))
            return Classification("POSTED", "FEE", "Bank fees / interest", false)
        if (listOf("shell", "esso", "petro-canada", "ultramar", "canadian tire gas").any(s::contains))
            return Classification("REVIEW", "PURCHASE", "Fuel", true) // pending authorization and settled fuel must be reconciled
        if (listOf("no frills", "walmart", "costco", "loblaws", "freshco", "sobeys").any(s::contains))
            return Classification("POSTED", "PURCHASE", "Groceries", false)
        if (listOf("uber eats", "mcdonald", "tim hortons", "restaurant", "pizza").any(s::contains))
            return Classification("POSTED", "PURCHASE", "Restaurants", false)
        if (listOf("insurance", "aviva").any(s::contains))
            return Classification("POSTED", "PURCHASE", "Insurance", false)
        return Classification("REVIEW", "UNKNOWN", "Needs review", true)
    }
}
