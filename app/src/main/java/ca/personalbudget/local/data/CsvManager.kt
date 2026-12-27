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
        selectedAccount: FinancialAccount?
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
                    fun value(vararg names: String): String? {
                        val position = names.firstNotNullOfOrNull { name ->
                            headers.indexOf(header(name)).takeIf { it >= 0 }
                        }
                        return position?.let { cells.getOrNull(it)?.trim()?.takeIf(String::isNotBlank) }
                    }

                    val merchant = value("merchant", "description", "transaction details", "details", "memo", "name", "payee")
                        ?: throw IllegalArgumentException("Missing description")
                    val dateText = value("date", "transaction date", "posted date", "posting date", "timestamp")
                        ?: throw IllegalArgumentException("Missing date")
                    val timestamp = parseDate(dateText)
                        ?: throw IllegalArgumentException("Unrecognized date: " + dateText)
                    val debit = parseAmount(value("debit", "debit amount", "withdrawal", "withdrawal amount", "money out"))
                    val credit = parseAmount(value("credit", "credit amount", "deposit", "deposit amount", "money in"))
                    val generic = parseAmount(value("amount", "transaction amount", "amount cad"))
                    val amount = when {
                        debit != null && debit != 0.0 -> kotlin.math.abs(debit)
                        credit != null && credit != 0.0 -> kotlin.math.abs(credit)
                        generic != null && generic != 0.0 -> kotlin.math.abs(generic)
                        else -> throw IllegalArgumentException("Missing or invalid amount")
                    }
                    val direction = when {
                        debit != null && debit != 0.0 -> "OUTFLOW"
                        credit != null && credit != 0.0 -> "INFLOW"
                        generic != null && generic < 0.0 -> "INFLOW"
                        else -> "OUTFLOW"
                    }
                    val explicitType = (value("kind", "type", "transaction type") ?: "").uppercase(Locale.CANADA)
                    val raw = listOfNotNull(merchant, value("notes", "memo", "raw text")).joinToString(" | ")
                    val combined = (merchant + " " + raw + " " + explicitType).uppercase(Locale.CANADA)
                    val isCredit = (credit != null && credit != 0.0) ||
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
                        if (existing != null && linkedAccount != null) {
                            dao.assignTransactionAccount(existing.id, linkedAccount.id, linkedAccount.name)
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
                                status = if (linkedAccount == null && kind in setOf("TRANSFER", "CARD_PAYMENT")) "REVIEW" else status,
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
            val linked = ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao)
            ImportResult(imported, duplicates, skipped, linked, errors)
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

    private fun parseDate(value: String): Long? {
        val patterns = listOf(
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd", "MM/dd/yyyy", "M/d/yyyy",
            "dd/MM/yyyy", "d/M/yyyy", "MMM d, yyyy", "MMMM d, yyyy", "yyyyMMdd"
        )
        for (pattern in patterns) {
            try {
                val format = SimpleDateFormat(pattern, Locale.CANADA).apply { isLenient = false }
                format.parse(value.trim())?.let { return it.time }
            } catch (_: Exception) { }
        }
        return value.trim().toLongOrNull()?.let { raw ->
            if (raw < 10_000_000_000L) raw * 1000L else raw
        }
    }

    private fun quote(value: String): String =
        "\"" + value.replace("\"", "\"\"") + "\""

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
