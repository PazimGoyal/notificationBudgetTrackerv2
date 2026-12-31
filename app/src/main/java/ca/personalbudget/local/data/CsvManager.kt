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

    /** The header is record 1; blank records are counted but not imported. */
    data class RowCheck(
        val number: Int,
        val cells: List<String>,
        val issues: List<String>,
        val transaction: Transaction?,
        val originalMerchant: String?,
        val bankId: String?,
        val ignoredReason: String? = null
    )
    data class Validation(val effectiveFormat: String?, val rows: List<RowCheck>) {
        val invalidRows get() = rows.filter { it.issues.isNotEmpty() }
        val ignoredRows get() = rows.filter { it.ignoredReason != null }
        val validRows get() = rows.filter { it.transaction != null }
        val skippedNumbers get() = invalidRows.mapTo(mutableSetOf()) { it.number }
    }

    /** A single validation path for both the wizard and the committed import. */
    fun validate(preview: CsvPreview, mapping: ImportMapping, selectedAccount: FinancialAccount?,
                 accounts: List<FinancialAccount> = emptyList(), rules: List<MerchantRule> = emptyList()): Validation {
        val headers = preview.headers.map(::header)
        val dates = preview.transactionRows.mapNotNull { it.getOrNull(mapping.dateColumn)?.trim()?.takeIf(String::isNotBlank) }
        val effectiveFormat = if (mapping.dateFormat == "AUTO") StatementDates.infer(dates) else mapping.dateFormat
        val accountsByName = accounts.sortedBy { it.id }.groupBy { it.name.lowercase(Locale.ROOT) }
        val rows = preview.rows.drop(1).mapIndexedNotNull { index, cells ->
            if (cells.all { it.isBlank() }) return@mapIndexedNotNull null
            val issues = mutableListOf<String>()
            fun mapped(column: Int?): String? = column?.let { cells.getOrNull(it)?.trim()?.takeIf(String::isNotBlank) }
            fun auto(vararg names: String): String? = mapped(names.firstNotNullOfOrNull { name -> headers.indexOf(header(name)).takeIf { it >= 0 } })
            val accountName = auto("account", "source", "source account")
            val matchingAccounts = accountName?.let { accountsByName[it.lowercase(Locale.ROOT)] }.orEmpty()
            if (selectedAccount == null && matchingAccounts.size > 1) issues.add("Multiple accounts named '$accountName'; select the destination account")
            val linkedAccount = selectedAccount ?: matchingAccounts.firstOrNull()
            val valueMode = linkedAccount?.valueTracked == true
            val explicitType = (mapped(mapping.typeColumn) ?: auto("kind", "type", "transaction type", "activity", "activity type", "action") ?: "").uppercase(Locale.CANADA)
            val funding = if (valueMode) InvestmentTracking.activity(explicitType) else InvestmentTracking.Activity.UNKNOWN
            if (valueMode && funding == InvestmentTracking.Activity.INTERNAL && issues.isEmpty())
                return@mapIndexedNotNull RowCheck(index + 2, cells, emptyList(), null, mapped(mapping.descriptionColumn), null, "Internal investment activity: $explicitType")
            if (valueMode && funding == InvestmentTracking.Activity.UNKNOWN)
                issues.add("Unrecognized funding activity '$explicitType'; map the activity type and verify cash deposits or withdrawals")
            val originalMerchant = mapped(mapping.descriptionColumn) ?: if (valueMode && explicitType.isNotBlank()) explicitType else null
            if (originalMerchant == null) issues.add("Description is missing")
            val merchant = originalMerchant?.let(CategoryEngine::cleanMerchant).orEmpty()
            val dateText = mapped(mapping.dateColumn)
            val timestamp = when {
                dateText == null -> { issues.add("Date is missing"); null }
                effectiveFormat == null && StatementDates.hasNumericOrder(dateText) -> {
                    if (StatementDates.parse(dateText, "DD/MM/YYYY") == null && StatementDates.parse(dateText, "MM/DD/YYYY") == null)
                        issues.add("Date '$dateText' is not a valid calendar date")
                    else issues.add("Numeric date '$dateText' needs an explicit DD/MM/YYYY or MM/DD/YYYY format")
                    null
                }
                else -> StatementDates.parse(dateText, effectiveFormat ?: "AUTO").also {
                    if (it == null) issues.add("Date '$dateText' is invalid for ${effectiveFormat ?: "AUTO"}")
                }
            }
            fun amountAt(column: Int?, label: String): Long? {
                val text = mapped(column) ?: return null
                return Money.parse(text).also { if (it == null) issues.add("$label '$text' is not a valid amount") }
            }
            val debit = amountAt(mapping.debitColumn, "Debit")
            val credit = amountAt(mapping.creditColumn, "Credit")
            val generic = amountAt(mapping.amountColumn, "Amount")
            if (debit != null && credit != null && debit != 0L && credit != 0L) issues.add("Both debit and credit are nonzero")
            val amount = listOfNotNull(debit, credit, generic).firstOrNull { it != 0L }?.let { kotlin.math.abs(it) }
            if (amount == null && issues.none { it.contains("valid amount") }) issues.add("Amount is missing or zero")
            val rawDirection = auto("direction")?.uppercase(Locale.ROOT)
            if (rawDirection != null && rawDirection !in setOf("INFLOW", "OUTFLOW")) issues.add("Direction '$rawDirection' must be INFLOW or OUTFLOW")
            val inferredDirection = rawDirection ?: when {
                debit != null && debit != 0L -> "OUTFLOW"
                credit != null && credit != 0L -> "INFLOW"
                generic != null && generic < 0L -> if (mapping.positiveAmountDirection == "INFLOW") "OUTFLOW" else "INFLOW"
                else -> mapping.positiveAmountDirection
            }
            val direction = when (funding) {
                InvestmentTracking.Activity.DEPOSIT -> "INFLOW"
                InvestmentTracking.Activity.WITHDRAWAL -> "OUTFLOW"
                else -> inferredDirection
            }
            if (valueMode && (rawDirection != null || (debit != null && debit != 0L) || (credit != null && credit != 0L)) && direction != inferredDirection)
                issues.add("Funding type conflicts with the debit/credit direction")
            val raw = listOfNotNull(originalMerchant, auto("notes", "memo", "raw text"), dateText?.let { "Original date: $it" }).joinToString(" | ")
            val combined = (merchant + " " + raw + " " + explicitType).uppercase(Locale.CANADA)
            val isCredit = direction == "INFLOW" || explicitType.contains("INCOME") || explicitType.contains("DEPOSIT") ||
                explicitType == "CREDIT" || listOf("PAYROLL", "SALARY", "CREDIT RECEIVED").any(combined::contains)
            val kind = when {
                valueMode -> "TRANSFER"
                explicitType in setOf("PURCHASE","HOLD","TRANSFER","CARD_PAYMENT","REFUND","INCOME","FEE","UNKNOWN") -> explicitType
                listOf("CREDIT CARD PAYMENT", "CARD PAYMENT", "PAYMENT RECEIVED", "THANK YOU FOR YOUR PAYMENT", "BILL PAYMENT", "PAYMENT TO CREDIT CARD").any(combined::contains) -> "CARD_PAYMENT"
                listOf("E-TRANSFER", "ETRANSFER", "INTERAC", "ACCOUNT TRANSFER", "TRANSFER TO", "TRANSFER FROM").any(combined::contains) || explicitType.contains("TRANSFER") -> "TRANSFER"
                listOf("REFUND", "REVERSAL", "RETURNED").any(combined::contains) || explicitType.contains("REFUND") -> "REFUND"
                listOf("INTEREST", "ANNUAL FEE", "SERVICE FEE", "OVERLIMIT FEE", "BANK FEE").any(combined::contains) || explicitType.contains("FEE") -> "FEE"
                isCredit -> "INCOME"
                else -> "PURCHASE"
            }
            val category = if (valueMode) "Transfers" else mapped(mapping.categoryColumn) ?: auto("category") ?: when (kind) {
                "INCOME" -> "Income"
                "TRANSFER" -> "Transfers"
                "FEE" -> "Bank fees / interest"
                else -> CategoryEngine.categorize(merchant, rules)
            }
            val source = linkedAccount?.name ?: accountName ?: "CSV Import"
            val currency = (mapped(mapping.currencyColumn) ?: auto("currency") ?: linkedAccount?.currency ?: "CAD").uppercase(Locale.ROOT)
            if (!Money.validCurrency(currency)) issues.add("Unsupported currency '$currency'")
            else if (linkedAccount != null && !linkedAccount.currency.equals(currency, true))
                issues.add("Currency '$currency' does not match ${linkedAccount.name} (${linkedAccount.currency})")
            val transaction = if (issues.isEmpty() && amount != null && timestamp != null)
                Transaction(sourceAccount = source, accountId = linkedAccount?.id, merchant = merchant,
                    amountMinor = amount, currency = currency, occurredAt = timestamp, rawText = raw,
                    status = "REVIEW", kind = kind, category = category, externalFingerprint = "",
                    userConfirmed = false, direction = direction) else null
            RowCheck(index + 2, cells, issues, transaction, originalMerchant,
                auto("transaction id", "reference number", "reference id", "transaction reference"))
        }
        return Validation(effectiveFormat, rows)
    }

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
        val snapshotUpdated: Boolean = false,
        val ignoredInvestmentRows: Int = 0
    ) {
        fun summary(): String =
            "Imported: " + imported + "\nDuplicates skipped: " + duplicates + "\nRows skipped: " + skipped + "\nCross-account pairs linked: " + linked + "\nPossible duplicates in Review: " + duplicateReview +
                (if (ignoredInvestmentRows > 0) "\nInternal investment rows excluded: $ignoredInvestmentRows" else "") +
                "\nAccount balance snapshot: " + (if (snapshotUpdated) "Updated" else "Unchanged") +
                (if (errors.isEmpty()) "" else "\n\n" + errors.take(5).joinToString("\n") +
                    if (errors.size > 5) "\n… and ${errors.size - 5} more skipped rows." else "")
    }

    suspend fun importTransactions(
        database: BudgetDatabase,
        preview: CsvPreview,
        selectedAccount: FinancialAccount?,
        mapping: ImportMapping,
        snapshot: StatementSnapshot? = null,
        approvedSkippedRows: Set<Int> = emptySet()
    ): ImportResult = withContext(Dispatchers.IO) {
        // Use the exact data approved in the preview; no second read of the external file.
        database.withTransaction {
            val dao = database.transactions()
            val account = selectedAccount?.let { chosen ->
                requireNotNull(dao.accountById(chosen.id)) { "The selected account was deleted." }.also {
                    require(it.currency == chosen.currency && it.type == chosen.type && it.valueTracked == chosen.valueTracked) { "Account type, currency or investment mode changed; preview again." }
                }
            }
            var imported = 0
            var duplicates = 0
            val validation = validate(preview, mapping, account, dao.allAccounts(), dao.getMerchantRules())
            val invalid = validation.invalidRows
            require(validation.skippedNumbers == approvedSkippedRows) {
                "CSV needs attention: " + invalid.take(5).joinToString("; ") { "Row ${it.number}: ${it.issues.joinToString(", ")}" } +
                    ". Reopen the preview and confirm the rows to skip. No rows or balance changes were saved."
            }
            require(validation.validRows.isNotEmpty()) { "CSV has no valid transaction rows." }
            val skipped = invalid.size
            val errors = invalid.map { "Row ${it.number}: ${it.issues.joinToString("; ")}" }
            dao.seedCategories()
            val batchIds = mutableListOf<Long>()
            val createdIds = mutableListOf<Long>()
            val occurrences = mutableMapOf<String,Int>()
            var duplicateReview = 0

            validation.validRows.forEach { row ->
                try {
                    val tx = requireNotNull(row.transaction)
                    val legacyFingerprint = sha256(listOf(tx.sourceAccount.trim().lowercase(Locale.CANADA), tx.occurredAt.toString(),
                        tx.amountMinor.toString(), tx.currency, CategoryEngine.normalize(row.originalMerchant.orEmpty()), tx.kind, tx.direction).joinToString("|"))
                    val identity = ImportReconciler.rowIdentity(tx)
                    val ordinal = (occurrences[identity] ?: 0) + 1
                    occurrences[identity] = ordinal
                    val bankId = row.bankId
                    val key = "csv:" + ImportReconciler.hash(
                        if (bankId != null) listOf(tx.accountId ?: tx.sourceAccount, bankId, tx.currency, tx.direction).joinToString("|")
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
                    throw IllegalArgumentException("Row " + row.number + ": " + (e.message ?: "Invalid row") +
                        ". No rows or balance changes were saved.", e)
                }
            }
            require(imported + duplicates > 0) { "CSV has no valid transaction rows." }
            // Reconcile after all rows exist so several nearby purchases can
            // compete fairly. Update batch totals and undo references accordingly.
            dao.reconcileAutomaticDuplicates()
            val liveCreated=createdIds.filter{dao.transactionById(it)!=null}
            duplicates+=createdIds.size-liveCreated.size
            createdIds.clear();createdIds.addAll(liveCreated)
            imported=createdIds.size
            duplicateReview=createdIds.count{dao.transactionById(it)?.status=="DUPLICATE_REVIEW"}
            // Only advance a snapshot which is newer than the stored one; equal dates are not overwritten.
            val before = account?.takeIf { !it.valueTracked && skipped == 0 && snapshot != null && snapshot.asOf > it.updatedAt }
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
                previousRecordedAt = before?.snapshotRecordedAt, appliedSnapshotSignature = applied?.let(ImportAudit::account), skipped = skipped))
            dao.addImportBatchItems(createdIds.map { id ->
                ImportBatchItem(batch, id, ImportAudit.transaction(requireNotNull(dao.transactionById(id))))
            })
            ImportResult(imported, duplicates, skipped, linked, errors, duplicateReview, applied != null, validation.ignoredRows.size)
        }
    }

    suspend fun exportProblemRows(context: Context, uri: Uri, preview: CsvPreview, rows: List<RowCheck>) =
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
                val width = maxOf(preview.headers.size, rows.maxOfOrNull { it.cells.size } ?: 0)
                val headers = List(width) { preview.headers.getOrNull(it) ?: "Extra column ${it + 1}" }
                writer.appendLine((headers + listOf("Original CSV record", "Validation issues")).joinToString(",") { quote(it) })
                rows.forEach { row ->
                    val values = List(width) { row.cells.getOrNull(it).orEmpty() } +
                        listOf(row.number.toString(), row.issues.joinToString("; "))
                    writer.appendLine(values.joinToString(",") { quote(it) })
                }
            } ?: throw IllegalStateException("Could not create the problem rows CSV.")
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
