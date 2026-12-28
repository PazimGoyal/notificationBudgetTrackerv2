package ca.personalbudget.local.data

import java.util.Locale

object CategoryEngine {
    val defaults = listOf("Bills", "Groceries", "Shopping", "Eating Out", "Fuel", "Transport", "Entertainment", "Health", "Bank fees / interest", "Transfers", "Income", "Other")

    private val rules = linkedMapOf(
        "Groceries" to listOf("WALMART", "WAL-MART", "FOODASIA", "COSTCO", "MAXI", "METRO", "SHOPPERS DRUG MART", "FOOD BASICS", "NO FRILLS", "LOBLAWS", "FRESHCO", "SOBEYS"),
        "Fuel" to listOf("SHELL", "ULTRAMAR", "PETRO-CANADA", "PETROCANADA", "ESSO", "GAS+", "COSTCO GAS", "COUCHE-TARD"),
        "Bills" to listOf("FIDO", "INSURANCE", "ROGERS", "AVIVA", "ENBRIDGE", "ALECTRA", "ENERCARE", "BELL", "TELUS", "HYDRO"),
        "Eating Out" to listOf("TIM HORTONS", "TIMHORTONS", "MCDONALD", "UBEREATS", "UBER EATS", "RESTAURANT", "SUBWAY", "CHATIME", "PIZZA", "KINTON", "BOUSTAN", "ONROUTE"),
        "Shopping" to listOf("AMAZON", "WINNERS", "MARSHALLS", "HOMESENSE", "IKEA", "CANADIAN TIRE", "DOLLARAMA", "BEST BUY", "HOME DEPOT"),
        "Transport" to listOf("UBER", "LYFT", "PRESTO", "GO TRANSIT", "TTC", "PARKING"),
        "Health" to listOf("PHARMACY", "DENTAL", "DENTIST", "CLINIC", "HOSPITAL"),
        "Entertainment" to listOf("NETFLIX", "SPOTIFY", "CINEPLEX", "DISNEY", "YOUTUBE", "PRIME VIDEO")
    )

    /** Strip only anchored, known account labels; keep the original description in rawText. */
    fun cleanMerchant(value: String): String {
        val cleaned = value.trim().replace(Regex("(?i)^CIBC\\s+COSTCO\\s+WORLD(?:\\s+MASTERCARD)?(?:\\s*[-:|,]\\s*|\\s+)"), "").trim()
        return cleaned.ifBlank { value.trim() }
    }

    fun normalize(value: String): String = cleanMerchant(value).uppercase(Locale.CANADA)
        .replace("&AMP;", "&")
        .replace("&#39;", "'")
        .replace(Regex("[^A-Z0-9+]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun categorize(text: String, merchantRules: List<MerchantRule> = emptyList()): String {
        val normalized = normalize(text)
        merchantRules.firstOrNull { rule ->
            val keyword = normalize(rule.keyword)
            keyword.isNotBlank() && normalized.contains(keyword)
        }?.let { return it.category }
        if (normalized.contains("COSTCO GAS")) return "Fuel"
        rules.forEach { (category, keywords) ->
            if (keywords.any { normalized.contains(normalize(it)) }) return category
        }
        if (listOf("PAYROLL", "DEPOSIT", "SALARY", "CREDIT RECEIVED").any(normalized::contains)) return "Income"
        if (listOf("TRANSFER", "E TRANSFER", "INTERAC").any(normalized::contains)) return "Transfers"
        return "Other"
    }
}
