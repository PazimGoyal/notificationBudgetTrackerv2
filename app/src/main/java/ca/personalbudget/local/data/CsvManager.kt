package ca.personalbudget.local.data

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.security.MessageDigest
import java.text.SimpleDateFormat
import ca.personalbudget.local.reconcile.ImportReconciler
import ca.personalbudget.local.reconcile.IngestOutcome
import ca.personalbudget.local.reconcile.TransactionMatcher
import kotlinx.coroutines.CancellationException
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
        val dateFormat: String = "AUTO"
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
        val errors: List<String>,
        val duplicateReview: Int = 0,
        val snapshotUpdated: Boolean = false
    ) {
        fun summary(): String =
            "Imported: " + imported + "\nDuplicates skipped: " + duplicates + "\nRows skipped: " + skipped + "\nCross-account pairs linked: " + linked + "\nPossible duplicates in Review: " + duplicateReview +
                "\nAccount balance snapshot: " + (if (snapshotUpdated) "Updated" else "Unchanged") +
                (if (errors.isEmpty()) "" else "\n\n" + errors.take(5).joinToString("\n"))
    }

    suspend fun importTransactions(
        database: BudgetDatabase,
        preview: CsvPreview,
        selectedAccount: FinancialAccount?,
        mapping: ImportMapping,
        snapshot: StatementSnapshot? = null
    ): ImportResult = withContext(Dispatchers.IO) {
        // Use the exact data approved in the preview; no second read of the external file.
        database.withTransaction {
            val dao = database.transactions()
            val account = selectedAccount?.let { chosen ->
                requireNotNull(dao.accountById(chosen.id)) { "The selected account was deleted." }.also {
                    require(it.currency == chosen.currency && it.type == chosen.type) { "Account type or currency changed; preview again." }
                }
            }
            var imported = 0
            var duplicates = 0
            var skipped = 0
            val errors = mutableListOf<String>()
            val records = preview.rows
            require(records.size >= 2) { "CSV has no transaction rows." }

            val headers = records.first().map(::header)
            val rules = dao.getMerchantRules()
            dao.seedCategories()
            val dates = records.drop(1).mapNotNull { it.getOrNull(mapping.dateColumn)?.trim()?.takeIf(String::isNotBlank) }
            val effectiveFormat = if (mapping.dateFormat == "AUTO") StatementDates.infer(dates)
                ?: throw IllegalArgumentException("Choose one date format before importing.")
                else mapping.dateFormat
            val batchIds = mutableListOf<Long>()
            val createdIds = mutableListOf<Long>()
            val occurrences = mutableMapOf<String,Int>()
            var duplicateReview = 0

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
                    val originalMerchant = mapped(mapping.descriptionColumn)
                        ?: throw IllegalArgumentException("Missing description")
                    val merchant = CategoryEngine.cleanMerchant(originalMerchant)
                    val dateText = mapped(mapping.dateColumn)
                        ?: throw IllegalArgumentException("Missing date")
                    val timestamp = StatementDates.parse(dateText, effectiveFormat)
                        ?: throw IllegalArgumentException("Unrecognized date: " + dateText)
                    val debit = Money.parse(mapped(mapping.debitColumn))
                    val credit = Money.parse(mapped(mapping.creditColumn))
                    val generic = Money.parse(mapped(mapping.amountColumn))
                    fun value(vararg names: String): String? = when (names.firstOrNull()) {
                        "currency" -> mapped(mapping.currencyColumn) ?: auto(*names)
                        "category" -> mapped(mapping.categoryColumn) ?: auto(*names)
                        "kind" -> mapped(mapping.typeColumn) ?: auto(*names)
                        "notes" -> auto(*names)
                        else -> auto(*names)
                    }
                    val amount = when {
                        debit != null && debit != 0L -> kotlin.math.abs(debit)
                        credit != null && credit != 0L -> kotlin.math.abs(credit)
                        generic != null && generic != 0L -> kotlin.math.abs(generic)
                        else -> throw IllegalArgumentException("Missing or invalid amount")
                    }
                    require(debit == null || credit == null || debit == 0L || credit == 0L) { "Both debit and credit are nonzero" }
                    val explicitDirection = auto("direction")?.uppercase(Locale.ROOT)?.takeIf { it in setOf("INFLOW","OUTFLOW") }
                    val direction = explicitDirection ?: when {
                        debit != null && debit != 0L -> "OUTFLOW"
                        credit != null && credit != 0L -> "INFLOW"
                        generic != null && generic < 0L -> if (mapping.positiveAmountDirection == "INFLOW") "OUTFLOW" else "INFLOW"
                        generic != null && generic > 0L -> mapping.positiveAmountDirection
                        else -> "OUTFLOW"
                    }
                    val explicitType = (value("kind", "type", "transaction type") ?: "").uppercase(Locale.CANADA)
                    val raw = listOfNotNull(originalMerchant, value("notes", "memo", "raw text"), "Original date: " + dateText).joinToString(" | ")
                    val combined = (merchant + " " + raw + " " + explicitType).uppercase(Locale.CANADA)
                    val isCredit = (credit != null && credit != 0L) || (generic != null && generic != 0L && direction == "INFLOW") ||
                        (explicitType.contains("INCOME") || explicitType.contains("DEPOSIT") || explicitType == "CREDIT" ||
                        listOf("PAYROLL", "SALARY", "CREDIT RECEIVED").any(combined::contains))

                    val kind: String
                    val status: String
                    when {
                        explicitType in setOf("PURCHASE","HOLD","TRANSFER","CARD_PAYMENT","REFUND","INCOME","FEE","UNKNOWN") -> {
                            kind = explicitType; status = "REVIEW"
                        }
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
                        else -> CategoryEngine.categorize(merchant, rules)
                    }
                    val accountName = auto("account", "source", "source account")
                    val linkedAccount = account ?: accountName?.let { dao.findAccountByName(it) }
                    val source = linkedAccount?.name ?: accountName ?: "CSV Import"
                    val currency = (value("currency") ?: linkedAccount?.currency ?: "CAD").uppercase(Locale.ROOT)
                    require(Money.validCurrency(currency)) { "Unsupported currency: " + currency }
                    require(linkedAccount == null || linkedAccount.currency.equals(currency,true)) { "Currency differs from selected account" }
                    val amountMinor = amount
                    val legacyFingerprint = sha256(listOf(source.trim().lowercase(Locale.CANADA), timestamp.toString(),
                        amountMinor.toString(), currency, CategoryEngine.normalize(originalMerchant), kind, direction).joinToString("|"))
                    val tx = Transaction(sourceAccount = source, accountId = linkedAccount?.id, merchant = merchant,
                        amountMinor = amountMinor, currency = currency, occurredAt = timestamp, rawText = raw,
                        status = "REVIEW", kind = kind, category = category, externalFingerprint = "",
                        userConfirmed = false, direction = direction)
                    val identity = ImportReconciler.rowIdentity(tx)
                    val ordinal = (occurrences[identity] ?: 0) + 1
                    occurrences[identity] = ordinal
                    val bankId = auto("transaction id", "reference number", "reference id", "transaction reference")
                    val key = "csv:" + ImportReconciler.hash(
                        if (bankId != null) listOf(linkedAccount?.id ?: source, bankId, currency, direction).joinToString("|")
                        else identity + "|" + ordinal)
                    // Without a bank reference, identical rows on one statement cannot be distinguished
                    // from an accidental doubled CSV line. Keep the extra occurrence out of normal posting.
                    val candidate = if (bankId == null && ordinal > 1) tx.copy(status = "DUPLICATE_REVIEW") else tx
                    val result = dao.ingest(candidate, key, "CSV", batchIds, if (ordinal == 1) legacyFingerprint else null)
                    result.id?.let { batchIds.add(it) }
                    when (result.outcome) {
                        IngestOutcome.REPLAY, IngestOutcome.MATCHED -> duplicates++
                        IngestOutcome.INSERTED -> { imported++; createdIds.add(requireNotNull(result.id)) }
                        IngestOutcome.DUPLICATE_REVIEW -> { imported++; duplicateReview++; createdIds.add(requireNotNull(result.id)) }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    // Fail the whole batch rather than leaving a partially committed statement.
                    throw IllegalArgumentException("Row " + (index + 2) + ": " + (e.message ?: "Invalid row") +
                        ". No rows or balance changes were saved.", e)
                }
            }
            require(imported + duplicates > 0) { "CSV has no valid transaction rows." }
            // Only advance a snapshot which is newer than the stored one; equal dates are not overwritten.
            val before = account?.takeIf { snapshot != null && snapshot.asOf > it.updatedAt }
            val applied = if (before != null && snapshot != null) {
                require(!before.isLiability || snapshot.balance >= 0L) { "Liability balance cannot be negative." }
                dao.updateAccountSnapshotIfNewer(before.id, snapshot.balance, snapshot.asOf)
                requireNotNull(dao.accountById(before.id))
            } else null
            val linked = TransactionMatcher.linkUnambiguous(dao, createdIds.toSet())
            val batch = dao.addImportBatch(ImportBatch(accountId = account?.id,
                accountName = account?.name ?: "From CSV / Unassigned", importedAt = System.currentTimeMillis(),
                added = imported, matched = duplicates, duplicateReview = duplicateReview, linked = linked,
                previousBalance = before?.balanceMinor, previousAsOf = before?.updatedAt,
                previousRecordedAt = before?.snapshotRecordedAt, appliedSnapshotSignature = applied?.let(ImportAudit::account)))
            dao.addImportBatchItems(createdIds.map { id ->
                ImportBatchItem(batch, id, ImportAudit.transaction(requireNotNull(dao.transactionById(id))))
            })
            ImportResult(imported, duplicates, skipped, linked, errors, duplicateReview, applied != null)
        }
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
                        java.math.BigDecimal.valueOf(tx.amountMinor, 2).toPlainString(),
                        tx.currency, tx.merchant, tx.category, tx.sourceAccount,
                        tx.status, tx.kind, tx.direction, tx.rawText
                    )
                    writer.appendLine(values.joinToString(",") { quote(it) })
                }
            } ?: throw IllegalStateException("Could not create the CSV file.")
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
        require(!quoted) { "CSV contains an unterminated quoted field." }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString()); rows.add(row)
        }
        return rows
    }

    private fun header(value: String): String = value.trim().lowercase(Locale.CANADA)
        .replace("_", " ").replace(Regex("\\s+"), " ")

    fun parseDateForPreview(value: String, dateFormat: String): Long? = StatementDates.parse(value, dateFormat)

    private fun quote(value: String): String =
        "\"" + value.replace("\"", "\"\"") + "\""

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
