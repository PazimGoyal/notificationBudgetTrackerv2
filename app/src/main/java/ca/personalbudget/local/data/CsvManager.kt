package ca.personalbudget.local.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CsvManager {
    data class CsvPreview(val headers: List<String>, val rows: List<List<String>>) {
        val transactionRows: List<List<String>> get() = rows.drop(1).filter { row -> row.any { it.isNotBlank() } }
    }

    data class ImportMapping(
        val dateColumn: Int,
        val descriptionColumn: Int,
        val amountColumn: Int? = null,
        val debitColumn: Int? = null,
        val creditColumn: Int? = null,
        val balanceColumn: Int? = null,
        val currencyColumn: Int? = null,
        val categoryColumn: Int? = null,
        val typeColumn: Int? = null,
        val positiveAmountDirection: String = "OUTFLOW",
        dateFormat: String = "AUTO"
    )

    suspend fun readPreview(context: Context, uri: Uri): CsvPreview = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
        } ?: throw IllegalStateException("Could not open the selected file.")
        val rows = parseCsv(text.removePrefix("\uFEFF"))
        if (rows.isEmpty()) throw IllegalArgumentException("CSV is empty.")
        CsvPreview(rows.first(), rows)
    }

    data class ImportResult(
        val imported: Int,
        val duplicates: Int,
        val skipped: Int,
        val linked: Int,
        val errors: List<String>
    ) {
        fun summary(): String =
            "Imported: " + imported + "\nDuplicates skipped: " + duplicates + "\nRows skipped: " + skipped + "\nCross-account pairs linked: " + linked +
                if (errors.isEmpty()) "" else "\n\n" + errors.take(5).joinToString("\n")
    }

    suspend fun importTransactions(
        context: Context,
        uri: Uri,
        dao: TransactionDao,
        selectedAccount: FinancialAccount?,
        mapping: ImportMapping
    ): ImportResult =
        withContext(Dispatchers.IO) {
            var imported = 0
            var duplicates = 0
            var skipped = 0
            val errors = mutableListOf<String>()
            val text = context.contentResolver.openInputStream(uri)?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
            } ?: return@withContext ImportResult(0, 0, 0, 0, listOf("Could not open the selected file."))

            val records = parseCsv(text.removePrefix("\uFEFF"))
            if (records.size < 2) return@withContext ImportResult(0, 0, 0, 0, listOf("CSV has no transaction rows."))

            val headers = records.first().map(::header)
            val rules = dao.getMerchantRules()
            val categoryNames = dao.observeCategories().first().map { it.name }.toMutableSet()
            for (name in CategoryEngine.defaults) {
                dao.insertCategory(Category(name))
                categoryNames.add(name)
            }

            records.drop(1).forEachIndexed { index, cells ->
                if (cells.all { it.isBlank() }) return@forEachIndexed
                try {
                    fun mapped(index: Int?): String? =
                        index?.let { cells.getOrNull(it)?.trim()?.takeIf(String::isNotBlank) }
                    fun auto(vararg names: String): String? {
                        val position = names.firstNotNullOfOrNull { name ->
                            headers.indexOf(header(name)).takeIf { it >= 0 }
                        }
                        return mapped(position)
                    }
                    val merchant = mapped(mapping.descriptionColumn)
                        ?: throw IllegalArgumentException("Missing description")
                    val dateText = mapped(mapping.dateColumn)
                        ?: throw IllegalArgumentException("Missing date")
                    val timestamp = parseDate(dateText, mapping.dateFormat)
                        ?: throw IllegalArgumentException("Unrecognized date: " + dateText)
                    val debit = parseAmount(mapped(mapping.debitColumn))
                    val credit = parseAmount(mapped(mapping.creditColumn))
                    val generic = parseAmount(mapped(mapping.amountColumn))
                    fun value(vararg names: String): String? = when (names.firstOrNull()) {
                        "currency" -> mapped(mapping.currencyColumn) ?: auto(*names)
                        "category" -> mapped(mapping.categoryColumn) ?: auto(*names)
                        "kind" -> mapped(mapping.typeColumn) ?: auto(*names)
                        "notes" -> auto(*names)
                        else -> auto(*names)
                    }
                    val amount = when {
                        debit != null && debit != 0.0 -> kotlin.math.abs(debit)
                        credit != null && credit != 0.0 -> kotlin.math.abs(credit)
                        generic != null && generic != 0.0 -> kotlin.math.abs(generic)
                        else -> throw IllegalArgumentException("Missing or invalid amount")
                    }
                    val direction = when {
                        debit != null && debit != 0.0 -> "OUTFLOW"
                        credit != null && credit != 0.0 -> "INFLOW"
                        generic != null && generic < 0.0 -> if (mapping.positiveAmountDirection == "INFLOW") "OUTFLOW" else "INFLOW"
                        generic != null && generic > 0.0 -> mapping.positiveAmountDirection
                        else -> "OUTFLOW"
                    }
                    val explicitType = (value("kind", "type", "transaction type") ?: "").uppercase(Locale.CANADA)
                    val raw = listOfNotNull(merchant, value("notes", "memo", "raw text")).joinToString(" | ")
                    val combined = (merchant + " " + raw + " " + explicitType).uppercase(Locale.CANADA)
                    val isCredit = (credit != null && credit != 0.0) || (generic != null && generic != 0.0 && direction == "INFLOW") ||
                        (explicitType.contains("INCOME") || explicitType.contains("DEPOSIT") || explicitType == "CREDIT" ||
                        listOf("PAYROLL", "SALARY", "CREDIT RECEIVED").any(combined::contains))

                    val kind: String
                    val status: String
                    when {
                        listOf("CREDIT CARD PAYMENT", "CARD PAYMENT", "PAYMENT RECEIVED", "THANK YOU FOR YOUR PAYMENT", "BILL PAYMENT", "PAYMENT TO CREDIT CARD").any(combined::contains) -> {
                            kind = "CARD_PAYMENT"; status = "POSTED"
                        }
                        listOf("E-TRANSFER", "ETRANSFER", "INTERAC", "ACCOUNT TRANSFER", "TRANSFER TO", "TRANSFER FROM").any(combined::contains) || explicitType.contains("TRANSFER") -> {
                            kind = "TRANSFER"; status = "REVIEW"
                        }
                        listOf("REFUND", "REVERSAL", "RETURNED").any(combined::contains) || explicitType.contains("REFUND") -> {
                            kind = "REFUND"; status = "POSTED"
                        }
                        listOf("INTEREST", "ANNUAL FEE", "SERVICE FEE", "OVERLIMIT FEE", "BANK FEE").any(combined::contains) || explicitType.contains("FEE") -> {
                            kind = "FEE"; status = "POSTED"
                        }
                        isCredit -> { kind = "INCOME"; status = "POSTED" }
                        else -> { kind = "PURCHASE"; status = "POSTED" }
                    }

                    val category = value("category") ?: when (kind) {
                        "INCOME" -> "Income"
                        "TRANSFER" -> "Transfers"
                        "REFUND" -> CategoryEngine.categorize(merchant, rules)
                        "FEE" -> "Bank fees / interest"
                        else -> CategoryEngine.categorize(merchant + " " + raw, rules)
                    }
                    if (categoryNames.add(category)) dao.insertCategory(Category(category))
                    val source = selectedAccount?.name ?: "CSV Import"
                    val linkedAccount = selectedAccount
                    val currency = (value("currency") ?: "CAD").uppercase(Locale.CANADA)
                    val normalizedMerchant = CategoryEngine.normalize(merchant)
                    val amountMinor = (amount * 100.0).toLong()
                    val fingerprint = sha256(
                        listOf(source.trim().lowercase(Locale.CANADA), timestamp.toString(),
                            amountMinor.toString(), currency, normalizedMerchant, kind, direction).joinToString("|")
                    )

                    val existingRows = dao.observeAll().first()
                    val sameBankDuplicate = existingRows.any { existing ->
                        existing.sourceAccount.equals(source, ignoreCase = true) &&
                            existing.currency.equals(currency, ignoreCase = true) &&
                            existing.amountMinor == amountMinor &&
                            existing.direction == direction &&
                            existing.kind == kind &&
                            sameCalendarDay(existing.occurredAt, timestamp) &&
                            CategoryEngine.normalize(existing.merchant) == normalizedMerchant
                    }
                    if (dao.findFingerprint(fingerprint) != null || sameBankDuplicate) {
                        val existing = existingRows.firstOrNull { row ->
                            row.sourceAccount.equals(source, ignoreCase = true) &&
                                row.currency.equals(currency, ignoreCase = true) &&
                                row.amountMinor == amountMinor && row.direction == direction &&
                                row.kind == kind && sameCalendarDay(row.occurredAt, timestamp) &&
                                CategoryEngine.normalize(row.merchant) == normalizedMerchant
                        }
                        duplicates++
                    } else {
                        dao.insert(
                            Transaction(
                                sourceAccount = source,
                                accountId = linkedAccount?.id,
                                merchant = merchant,
                                amountMinor = amountMinor,
                                currency = currency,
                                occurredAt = timestamp,
                                rawText = raw,
                                status = "REVIEW", // CSV imports always require explicit user approval.
                                kind = kind,
                                category = category,
                                externalFingerprint = fingerprint,
                                userConfirmed = false,
                                direction = direction
                            )
                        )
                        imported++
                    }
                } catch (e: Exception) {
                    skipped++
                    if (errors.size < 10) errors.add("Row " + (index + 2) + ": " + (e.message ?: "Invalid row"))
                }
            }
            ImportResult(imported, duplicates, skipped, 0, errors)
        }

    suspend fun exportTransactions(context: Context, uri: Uri, dao: TransactionDao) =
        withContext(Dispatchers.IO) {
            val rows = dao.observeAll().first()
            context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
                writer.appendLine("Date,Amount,Currency,Merchant,Category,Account,Status,Kind,Direction,Notes")
                val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CANADA)
                rows.forEach { tx ->
                    val values = listOf(
                        dateFormat.format(Date(tx.occurredAt)),
                        "%.2f".format(Locale.CANADA, tx.amountMinor / 100.0),
                        tx.currency, tx.merchant, tx.category, tx.sourceAccount,
                        tx.status, tx.kind, tx.direction, tx.rawText
                    )
                    writer.appendLine(values.joinToString(",") { quote(it) })
                }
            } ?: throw IllegalStateException("Could not create the CSV file.")
        }

    private fun sameCalendarDay(a: Long, b: Long): Boolean {
        val day = 24L * 60L * 60L * 1000L
        return a / day == b / day
    }

    private fun parseCsv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' && quoted && i + 1 < text.length && text[i + 1] == '"' -> {
                    cell.append('"'); i++
                }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> {
                    row.add(cell.toString()); cell.setLength(0)
                }
                (c == '\n' || c == '\r') && !quoted -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(cell.toString()); cell.setLength(0)
                    rows.add(row); row = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString()); rows.add(row)
        }
        return rows
    }

    private fun header(value: String): String = value.trim().lowercase(Locale.CANADA)
        .replace("_", " ").replace(Regex("\\s+"), " ")

    private fun parseAmount(value: String?): Double? {
        if (value.isNullOrBlank()) return null
        val cleaned = value.trim().replace("CAD", "", true).replace("USD", "", true)
            .replace("C$", "").replace("$", "").replace(",", "")
            .replace("(", "-").replace(")", "").trim()
        return cleaned.toDoubleOrNull()
    }

    fun parseDateForPreview(value: String, dateFormat: String): Long? = parseDate(value, dateFormat)

    private fun parseDate(value: String, dateFormat: String): Long? {
        val text = value.trim()
        val slashParts = Regex("""^(\d{1,2})[/-](\d{1,2})[/-](\d{4})(?:[ T](\d{1,2}:\d{2}(?::\d{2})?))?$""").matchEntire(text)
        if (slashParts != null) {
            val first = slashParts.groupValues[1].toIntOrNull() ?: return null
            val second = slashParts.groupValues[2].toIntOrNull() ?: return null
            val time = slashParts.groupValues[4]
            val pattern = when (dateFormat) {
                "DD/MM/YYYY" -> "dd/MM/yyyy"
                "MM/DD/YYYY" -> "MM/dd/yyyy"
                "AUTO" -> when { first > 12 && second in 1..12 -> "dd/MM/yyyy"; second > 12 && first in 1..12 -> "MM/dd/yyyy"; else -> return null }
                else -> return null
            } + when { time.isBlank() -> ""; time.count { it == ':' } == 1 -> " HH:mm"; else -> " HH:mm:ss" }
            return parseStrict(text, pattern)
        }
        val patterns = when (dateFormat) {
            "YYYY-MM-DD" -> listOf("yyyy-MM-dd", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm")
            "YYYYMMDD" -> listOf("yyyyMMdd")
            else -> listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd", "MMM d, yyyy", "MMMM d, yyyy", "yyyyMMdd")
        }
        for (pattern in patterns) parseStrict(text, pattern)?.let { return it }
        return text.toLongOrNull()?.let { raw -> if (raw < 10_000_000_000L) raw * 1000L else raw }
    }

    private fun parseStrict(value: String, pattern: String): Long? = try {
        SimpleDateFormat(pattern, Locale.CANADA).apply { isLenient = false }.parse(value)?.time
    } catch (_: Exception) { null }
    private fun quote(value: String): String =
        "\"" + value.replace("\"", "\"\"") + "\""

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
