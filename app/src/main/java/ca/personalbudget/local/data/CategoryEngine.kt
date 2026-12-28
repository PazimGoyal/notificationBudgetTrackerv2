package ca.personalbudget.local.data

import java.util.Locale

object CategoryEngine {
    val defaults = listOf("Bills", "Groceries", "Shopping", "Eating Out", "Fuel", "Transport", "Entertainment", "Health", "Bank fees / interest", "Transfers", "Income", "Other", "Subscriptions", "Property Tax", "Home Repairs", "Car Repairs", "Unexpected Bills", "One-Time Bills", "Gifts", "Travel", "Annual Memberships")

    private val rules = linkedMapOf(
        "Groceries" to listOf("WALMART", "WAL-MART", "FOODASIA", "COSTCO", "MAXI", "METRO", "FOOD BASICS", "NO FRILLS", "LOBLAWS", "FRESHCO", "SOBEYS", "FORTINOS", "LONGOS", "LONGO S", "REAL CANADIAN SUPERSTORE", "T AND T", "NATIONS FRESH FOODS", "FARM BOY"),
        "Fuel" to listOf("SHELL", "ULTRAMAR", "PETRO-CANADA", "PETROCANADA", "ESSO", "GAS+", "COSTCO GAS", "COSTCO GASOLINE", "COSTCO FUEL", "COUCHE-TARD", "PIONEER GAS", "CANADIAN TIRE GAS"),
        "Bills" to listOf("FIDO", "INSURANCE", "ROGERS", "AVIVA", "ENBRIDGE", "ALECTRA", "ENERCARE", "BELL", "TELUS", "HYDRO", "PEEL WATER", "KOO DOO", "KOODO", "VIRGIN PLUS", "FREEDOM MOBILE", "PROPERTY TAX"),
        "Eating Out" to listOf("TIM HORTONS", "TIMHORTONS", "MCDONALD", "MCDONALDS", "MCDONALD S", "UBEREATS", "UBER EATS", "RESTAURANT", "SUBWAY", "CHATIME", "PIZZA", "KINTON", "BOUSTAN", "ONROUTE", "TACO BELL", "DOORDASH", "SKIPTHEDISHES", "STARBUCKS", "A W", "POPEYES"),
        "Shopping" to listOf("AMAZON", "WINNERS", "MARSHALLS", "HOMESENSE", "IKEA", "CANADIAN TIRE", "DOLLARAMA", "BEST BUY", "HOME DEPOT", "RONA", "WALMART ONLINE", "TEMU", "SHEIN", "APPLE STORE"),
        "Transport" to listOf("UBER", "LYFT", "PRESTO", "GO TRANSIT", "TTC", "PARKING", "BRAMPTON TRANSIT", "MIWAY", "407 ETR", "METROLINX"),
        "Health" to listOf("PHARMACY", "DENTAL", "DENTIST", "CLINIC", "HOSPITAL", "SHOPPERS DRUG MART", "REXALL", "LIFELABS"),
        "Entertainment" to listOf("NETFLIX", "SPOTIFY", "CINEPLEX", "DISNEY", "YOUTUBE", "PRIME VIDEO", "AMAZON PRIME VIDEO", "APPLE MUSIC", "DISNEY PLUS")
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
        merchantRules.sortedByDescending { normalize(it.keyword).length }.firstOrNull { rule ->
            val keyword = normalize(rule.keyword)
            keyword.isNotBlank() && normalized.contains(keyword)
        }?.let { return it.category }
        fun containsPhrase(keyword: String): Boolean = (" " + normalized + " ").contains(" " + normalize(keyword) + " ")
        // Prefer the longest matching phrase, not the first category in a map.
        // This keeps Costco Gas, Uber Eats and Taco Bell out of groceries, transit and bills.
        rules.flatMap { (category, keywords) -> keywords.map { category to it } }
            .filter { (_, keyword) -> containsPhrase(keyword) }
            .maxByOrNull { (_, keyword) -> normalize(keyword).length }
            ?.let { return it.first }
        if (listOf("PAYROLL", "DEPOSIT", "SALARY", "CREDIT RECEIVED").any(::containsPhrase)) return "Income"
        if (listOf("TRANSFER", "E TRANSFER", "INTERAC").any(::containsPhrase)) return "Transfers"
        return "Other"
    }
}
