package ca.personalbudget.local.data

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Currency
import java.util.Locale

/** Parse statement amounts without binary floating-point rounding. */
object Money {
    fun parse(value: String?, currency: String = "CAD"): Long? {
        if (value.isNullOrBlank()) return null
        val cleaned = value.trim().replace(Regex("(?i)^(CAD|USD|INR|EUR|GBP)\\s*"), "")
            .replace(Regex("(?i)\\s*(CAD|USD|INR|EUR|GBP)$"), "")
            .replace("C\$", "").replace("US\$", "").replace("\$", "").replace("₹", "")
            .replace(",", "").replace("(", "-").replace(")", "").trim()
        if (!cleaned.matches(Regex("[+-]?\\d+(?:\\.\\d+)?"))) return null
        // The existing ledger stores all supported currencies in hundredths.
        // Reject excess precision rather than silently truncating it.
        return runCatching { BigDecimal(cleaned).movePointRight(2).longValueExact() }
            .getOrNull()?.takeUnless { it == Long.MIN_VALUE }
    }

    fun validCurrency(code: String): Boolean = runCatching {
        Currency.getInstance(code.uppercase(Locale.ROOT)).defaultFractionDigits == 2
    }.getOrDefault(false)

    fun cad(amountMinor: Long, currency: String, usdToCad: Double?, inrToCad: Double? = null): Long? = when (currency.uppercase(Locale.ROOT)) {
        "CAD" -> amountMinor
        "USD", "INR" -> (if (currency.equals("USD",true)) usdToCad else inrToCad)?.takeIf { it.isFinite() && it > 0 }?.let { rate ->
            runCatching { BigDecimal.valueOf(amountMinor).multiply(BigDecimal.valueOf(rate))
                .setScale(0, RoundingMode.HALF_EVEN).longValueExact() }.getOrNull()
        }
        else -> null
    }
}
