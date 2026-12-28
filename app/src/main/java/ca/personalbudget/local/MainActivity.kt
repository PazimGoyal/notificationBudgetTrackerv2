package ca.personalbudget.local

import android.content.Intent
import android.content.ComponentName
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.capture.BankNotificationListener
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.BackupStore
import ca.personalbudget.local.data.Category
import ca.personalbudget.local.data.CategoryEngine
import ca.personalbudget.local.data.CsvManager
import ca.personalbudget.local.data.MerchantRule
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.TransactionDao
import ca.personalbudget.local.reconcile.DuplicateDetector
import ca.personalbudget.local.data.FinancialAccount
import ca.personalbudget.local.data.AssetHolding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dao = BudgetDatabase.get(this).transactions()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF5EEAD4),
                    onPrimary = Color(0xFF0A0B0D),
                    secondary = Color(0xFF5EEAD4),
                    onSecondary = Color(0xFF0A0B0D),
                    background = Color(0xFF0A0B0D),
                    onBackground = Color(0xFFF2F4F0),
                    surface = Color(0xFF14161A),
                    onSurface = Color(0xFFF2F4F0),
                    surfaceVariant = Color(0xFF1B1E23),
                    onSurfaceVariant = Color(0xFF92979D),
                    error = Color(0xFFFB7185),
                    onError = Color(0xFF0A0B0D)
                )
            ) {
                BudgetScreen(
                    dao = dao,
                    onNotificationAccess = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                )
            }
        }
    }
}

@Composable
private fun BudgetScreen(dao: TransactionDao, onNotificationAccess: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableStateOf("Home") }
    var parentTab by remember { mutableStateOf("Home") }
    var transactions by remember { mutableStateOf<List<Transaction>>(emptyList()) }
    var categories by remember { mutableStateOf<List<Category>>(emptyList()) }
    var accounts by remember { mutableStateOf<List<FinancialAccount>>(emptyList()) }
    var holdings by remember { mutableStateOf<List<AssetHolding>>(emptyList()) }
    var showAccountDialog by remember { mutableStateOf(false) }
    var pendingCsvUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var showImportAccountDialog by remember { mutableStateOf(false) }
    var importAccountId by remember { mutableStateOf<String?>(null) }
    var importAccountMenu by remember { mutableStateOf(false) }
    var csvPreview by remember { mutableStateOf<CsvManager.CsvPreview?>(null) }
    var csvPreviewLoading by remember { mutableStateOf(false) }
    var csvDateColumn by remember { mutableStateOf<Int?>(null) }
    var csvDateFormat by remember { mutableStateOf("AUTO") }
    var csvDateFormatMenu by remember { mutableStateOf(false) }
    var csvDescriptionColumn by remember { mutableStateOf<Int?>(null) }
    var csvAmountColumn by remember { mutableStateOf<Int?>(null) }
    var csvDebitColumn by remember { mutableStateOf<Int?>(null) }
    var csvCreditColumn by remember { mutableStateOf<Int?>(null) }
    var csvBalanceColumn by remember { mutableStateOf<Int?>(null) }
    var csvCurrencyColumn by remember { mutableStateOf<Int?>(null) }
    var csvCategoryColumn by remember { mutableStateOf<Int?>(null) }
    var csvTypeColumn by remember { mutableStateOf<Int?>(null) }
    var csvPositiveDirection by remember { mutableStateOf("INFLOW") }
    var csvDirectionMenu by remember { mutableStateOf(false) }
    var csvClosingBalanceText by remember { mutableStateOf("") }
    var editingAccount by remember { mutableStateOf<FinancialAccount?>(null) }
    val settingsPrefs = remember { context.getSharedPreferences("wealth_settings", android.content.Context.MODE_PRIVATE) }
    var monthlyBudgetMinor by remember { mutableLongStateOf(settingsPrefs.getLong("monthly_budget_minor", 250000L)) }
    var usdToCadText by remember { mutableStateOf(settingsPrefs.getString("usd_to_cad_rate", "").orEmpty()) }
    var showMonthlyBudgetDialog by remember { mutableStateOf(false) }
    var showExchangeRateDialog by remember { mutableStateOf(false) }
    var showHoldingDialog by remember { mutableStateOf(false) }
    var editingHolding by remember { mutableStateOf<AssetHolding?>(null) }
    var monthOffset by remember { mutableIntStateOf(0) }
    var dialogMessage by remember { mutableStateOf<String?>(null) }
    var restoreBackupUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var editingTransaction by remember { mutableStateOf<Transaction?>(null) }
    var showTransactionDialog by remember { mutableStateOf(false) }
    var showCategoryDialog by remember { mutableStateOf(false) }
    var showManageCategoryDialog by remember { mutableStateOf(false) }
    var budgetCategory by remember { mutableStateOf<Category?>(null) }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    var searchText by remember { mutableStateOf("") }
    var showAdvancedFilters by remember { mutableStateOf(false) }
    var minAmountText by remember { mutableStateOf("") }
    var maxAmountText by remember { mutableStateOf("") }
    var dateFromText by remember { mutableStateOf("") }
    var dateToText by remember { mutableStateOf("") }
    var filterKind by remember { mutableStateOf("All types") }
    var filterStatus by remember { mutableStateOf("All statuses") }
    var filterAccount by remember { mutableStateOf("All accounts") }
    var sortOrder by remember { mutableStateOf("Newest first") }
    var showBulkCategoryDialog by remember { mutableStateOf(false) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }
    var bulkDeleteIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var bulkApplyAccount by remember { mutableStateOf(false) }
    var bulkAccountId by remember { mutableStateOf<String?>(null) }
    var bulkDirection by remember { mutableStateOf("Keep existing") }
    var bulkStatus by remember { mutableStateOf("Automatic from type") }
    var showBulkRenameDialog by remember { mutableStateOf(false) }
    var showTransferMatchDialog by remember { mutableStateOf(false) }
    var showDuplicateDialog by remember { mutableStateOf(false) }
    var duplicateDeleteTarget by remember { mutableStateOf<Transaction?>(null) }
    var dismissedDuplicateGroups by remember { mutableStateOf<Set<String>>(emptySet()) }
    val capturePrefs = remember { context.getSharedPreferences("capture", android.content.Context.MODE_PRIVATE) }
    var selectedCapturePackages by remember { mutableStateOf(capturePrefs.getStringSet("allowed_packages", emptySet())?.toSet() ?: emptySet()) }
    var captureDiagnosticsVersion by remember { mutableIntStateOf(0) }
    var showScreenPreview by remember { mutableStateOf(false) }
    var screenPreviewText by remember { mutableStateOf("") }
    val bankingApps = listOf("Scotiabank" to "com.scotiabank.banking", "CIBC" to "com.cibc.android.mobi", "TD Canada" to "com.td", "Wealthsimple" to "com.wealthsimple.trade", "Google Wallet" to "com.google.android.apps.walletnfcrel")
    val listenerAccessGranted = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        ?.split(":")
        ?.any { it == ComponentName(context, BankNotificationListener::class.java).flattenToString() } == true
    val lastCaptureEvent = remember(captureDiagnosticsVersion) { capturePrefs.getString("last_event", "No notification activity recorded yet") ?: "No notification activity recorded yet" }
    val lastCapturePackage = remember(captureDiagnosticsVersion) { capturePrefs.getString("last_package", "").orEmpty() }
    val lastCaptureAt = remember(captureDiagnosticsVersion) { capturePrefs.getLong("last_event_at", 0L) }
    val listenerConnected = remember(captureDiagnosticsVersion) { capturePrefs.getBoolean("listener_connected", false) }

    LaunchedEffect(dao) {
        dao.insertCategories(CategoryEngine.defaults.map { Category(it) })
        launch { dao.observeAll().collectLatest { transactions = it } }
        launch { dao.observeCategories().collectLatest { categories = it } }
        launch { dao.observeAccounts().collectLatest { accounts = it } }
        launch { dao.observeHoldings().collectLatest { holdings = it } }
    }

    val month = remember(monthOffset) {
        Calendar.getInstance().apply {
            add(Calendar.MONTH, monthOffset)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }
    val start = month.timeInMillis
    val end = Calendar.getInstance().apply {
        timeInMillis = start
        add(Calendar.MONTH, 1)
    }.timeInMillis
    val monthRows = transactions.filter { it.occurredAt >= start && it.occurredAt < end }
    val weeklySpend = (0..3).map { weekIndex ->
        val weekStart = Calendar.getInstance().apply { timeInMillis = start; add(Calendar.DAY_OF_MONTH, weekIndex * 7) }.timeInMillis
        val weekEnd = Calendar.getInstance().apply { timeInMillis = start; add(Calendar.DAY_OF_MONTH, (weekIndex + 1) * 7) }.timeInMillis
        monthRows.filter { it.occurredAt >= weekStart && it.occurredAt < weekEnd && it.status == "POSTED" && (it.kind == "PURCHASE" || it.kind == "FEE") }.sumOf { it.amountMinor }
    }
    val maxWeeklySpend = (weeklySpend.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val postedExpenses = monthRows.filter {
        it.status == "POSTED" && (it.kind == "PURCHASE" || it.kind == "FEE")
    }.sumOf { it.amountMinor }
    val refunds = monthRows.filter { it.status == "POSTED" && it.kind == "REFUND" }.sumOf { it.amountMinor }
    val netSpentMinor = postedExpenses - refunds
    val incomeMinor = monthRows.filter { it.status == "POSTED" && it.kind == "INCOME" }.sumOf { it.amountMinor }
    val netIncomeMinor = incomeMinor - netSpentMinor
    val usdToCadRate = usdToCadText.trim().replace(",", ".").toDoubleOrNull()?.takeIf { it > 0.0 }
    val convertedAccountAssets = accounts.filter { !it.isLiability }.sumOf { convertMinorToCad(it.balanceMinor, it.currency, usdToCadRate) ?: 0L }
    val convertedAccountLiabilities = accounts.filter { it.isLiability }.sumOf { convertMinorToCad(it.balanceMinor, it.currency, usdToCadRate) ?: 0L }
    val convertedHoldingValue = holdings.sumOf { convertMinorToCad(it.currentValueMinor, it.currency, usdToCadRate) ?: 0L }
    val convertedHoldingCost = holdings.sumOf { convertMinorToCad(it.costBasisMinor, it.currency, usdToCadRate) ?: 0L }
    val portfolioGain = convertedHoldingValue - convertedHoldingCost
    val portfolioReturnPercent = if (convertedHoldingCost > 0L) portfolioGain.toDouble() / convertedHoldingCost * 100.0 else 0.0
    val allocationByType = holdings.groupBy { it.assetType.replace("_", " ") }
        .mapValues { (_, rows) -> rows.sumOf { convertMinorToCad(it.currentValueMinor, it.currency, usdToCadRate) ?: 0L } }
        .filterValues { it > 0L }.toList().sortedByDescending { it.second }
    val hasUnconvertedBalances = (accounts.map { it.currency } + holdings.map { it.currency })
        .any { it != "CAD" && !(it == "USD" && usdToCadRate != null) }
    val cadAssets = convertedAccountAssets + convertedHoldingValue
    val cadLiabilities = convertedAccountLiabilities
    val cadNetWorth = cadAssets - cadLiabilities
    val budgetCategories = categories.filterNot { it.name == "Income" || it.name == "Transfers" }
    val minAmountMinor = minAmountText.trim().replace(",", "").toDoubleOrNull()?.let { (it * 100.0).toLong() }
    val maxAmountMinor = maxAmountText.trim().replace(",", "").toDoubleOrNull()?.let { (it * 100.0).toLong() }
    val fromMillis = parseFilterDate(dateFromText, false)
    val toMillis = parseFilterDate(dateToText, true)
    val hasSearchFilters = searchText.isNotBlank() || selectedCategory != null ||
        minAmountText.isNotBlank() || maxAmountText.isNotBlank() ||
        dateFromText.isNotBlank() || dateToText.isNotBlank() ||
        filterKind != "All types" || filterStatus != "All statuses" ||
        filterAccount != "All accounts" || sortOrder != "Newest first"
    val matchingTransactions = transactions.filter { tx ->
        (searchText.isBlank() || tx.merchant.contains(searchText.trim(), ignoreCase = true) ||
            tx.rawText.contains(searchText.trim(), ignoreCase = true) ||
            tx.sourceAccount.contains(searchText.trim(), ignoreCase = true)) &&
            (selectedCategory == null || tx.category.equals(selectedCategory, ignoreCase = true)) &&
            (minAmountText.isBlank() || (minAmountMinor != null && tx.amountMinor >= minAmountMinor)) &&
            (maxAmountText.isBlank() || (maxAmountMinor != null && tx.amountMinor <= maxAmountMinor)) &&
            (dateFromText.isBlank() || (fromMillis != null && tx.occurredAt >= fromMillis)) &&
            (dateToText.isBlank() || (toMillis != null && tx.occurredAt <= toMillis)) &&
            (minAmountMinor == null || maxAmountMinor == null || minAmountMinor <= maxAmountMinor) &&
            (filterKind == "All types" || tx.kind == filterKind) &&
            (filterStatus == "All statuses" || tx.status == filterStatus) &&
            (filterAccount == "All accounts" || tx.sourceAccount.equals(filterAccount, ignoreCase = true))
    }.let { rows ->
        when (sortOrder) {
            "Oldest first" -> rows.sortedBy { it.occurredAt }
            "Highest amount" -> rows.sortedByDescending { it.amountMinor }
            "Lowest amount" -> rows.sortedBy { it.amountMinor }
            else -> rows.sortedByDescending { it.occurredAt }
        }
    }
    val displayedTransactions = if (hasSearchFilters) matchingTransactions else monthRows
    val money = remember { NumberFormat.getCurrencyInstance(Locale.CANADA) }
    val monthName = remember(monthOffset) { SimpleDateFormat("MMMM yyyy", Locale.CANADA).format(month.time) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingCsvUri = uri
            importAccountId = accounts.firstOrNull()?.id
            csvPreview = null
            csvPreviewLoading = true
            csvClosingBalanceText = ""
            csvDateFormat = "AUTO"
            showImportAccountDialog = true
            scope.launch {
                runCatching { CsvManager.readPreview(context, uri) }
                    .onSuccess { preview ->
                        csvPreview = preview
                        val headers = preview.headers
                        fun guess(vararg candidates: String): Int? =
                            headers.indexOfFirst { h -> candidates.any { h.trim().equals(it, true) } }.takeIf { it >= 0 }
                        csvDateColumn = guess("date", "transaction date", "posted date", "posting date", "timestamp")
                        csvDescriptionColumn = guess("description", "merchant", "transaction details", "details", "memo", "payee", "name")
                        csvAmountColumn = guess("amount", "transaction amount", "amount cad")
                        csvDebitColumn = guess("debit", "debit amount", "withdrawal", "withdrawal amount", "money out")
                        csvCreditColumn = guess("credit", "credit amount", "deposit", "deposit amount", "money in")
                        csvBalanceColumn = guess("balance", "running balance", "available balance", "ledger balance")
                        csvCurrencyColumn = guess("currency")
                        csvCategoryColumn = guess("category")
                        csvTypeColumn = guess("type", "kind", "transaction type")
                        csvPositiveDirection = if (accounts.firstOrNull { it.id == importAccountId }?.type == "CREDIT_CARD") "OUTFLOW" else "INFLOW"
                    }
                    .onFailure { dialogMessage = "Could not read CSV: " + (it.message ?: "Unknown error"); showImportAccountDialog = false }
                csvPreviewLoading = false
            }
        }
    }
    if (showImportAccountDialog) {
        val preview = csvPreview
        val selectedImportAccount = accounts.firstOrNull { it.id == importAccountId }
        val rows = preview?.transactionRows.orEmpty()
        fun cell(row: List<String>, column: Int?): String? = column?.let { row.getOrNull(it)?.trim()?.takeIf(String::isNotBlank) }
        fun amountAt(row: List<String>, column: Int?): Double? = parseCsvPreviewAmount(cell(row, column))
        val previewIn = rows.sumOf { row ->
            val credit = amountAt(row, csvCreditColumn)
            val amount = amountAt(row, csvAmountColumn)
            when {
                credit != null && credit != 0.0 -> kotlin.math.abs(credit)
                amount != null && ((amount > 0.0 && csvPositiveDirection == "INFLOW") || (amount < 0.0 && csvPositiveDirection == "OUTFLOW")) -> kotlin.math.abs(amount)
                else -> 0.0
            }
        }
        val previewOut = rows.sumOf { row ->
            val debit = amountAt(row, csvDebitColumn)
            val amount = amountAt(row, csvAmountColumn)
            when {
                debit != null && debit != 0.0 -> kotlin.math.abs(debit)
                amount != null && ((amount > 0.0 && csvPositiveDirection == "OUTFLOW") || (amount < 0.0 && csvPositiveDirection == "INFLOW")) -> kotlin.math.abs(amount)
                else -> 0.0
            }
        }
        val previewDates = rows.mapNotNull { row -> cell(row, csvDateColumn)?.let { CsvManager.parseDateForPreview(it, csvDateFormat) } }.sorted()
        val ambiguousDateRows = rows.count { row ->
            val rawDate = cell(row, csvDateColumn)
            rawDate != null && CsvManager.parseDateForPreview(rawDate, csvDateFormat) == null &&
                rawDate.matches(Regex("""\d{1,2}[/-]\d{1,2}[/-]\d{4}.*"""))
        }
        val previewDateRange = if (previewDates.isNotEmpty()) {
            SimpleDateFormat("yyyy-MM-dd", Locale.CANADA).format(Date(previewDates.first())) + " → " +
                SimpleDateFormat("yyyy-MM-dd", Locale.CANADA).format(Date(previewDates.last()))
        } else "Date range unavailable"
        val invalidRows = rows.count { row ->
            cell(row, csvDateColumn) == null || cell(row, csvDescriptionColumn) == null ||
                (amountAt(row, csvAmountColumn) == null && amountAt(row, csvDebitColumn) == null && amountAt(row, csvCreditColumn) == null)
        }
        val potentialDuplicates = rows.count { row ->
            val parsedDate = cell(row, csvDateColumn)?.let { CsvManager.parseDateForPreview(it, csvDateFormat) }
            val dateStart = parsedDate
            val dateEnd = parsedDate?.plus(24L * 60L * 60L * 1000L - 1L)
            val merchant = cell(row, csvDescriptionColumn)
            val debit = amountAt(row, csvDebitColumn)
            val credit = amountAt(row, csvCreditColumn)
            val generic = amountAt(row, csvAmountColumn)
            val amount = listOfNotNull(debit?.takeIf { it != 0.0 }, credit?.takeIf { it != 0.0 }, generic?.takeIf { it != 0.0 }).firstOrNull()
            val currency = (cell(row, csvCurrencyColumn) ?: selectedImportAccount?.currency ?: "CAD").uppercase(Locale.CANADA)
            dateStart != null && dateEnd != null && merchant != null && amount != null &&
                transactions.any { existing ->
                    existing.sourceAccount.equals(selectedImportAccount?.name ?: "CSV Import", true) &&
                        existing.currency.equals(currency, true) &&
                        existing.amountMinor == (kotlin.math.abs(amount) * 100.0).toLong() &&
                        existing.occurredAt >= dateStart && existing.occurredAt <= dateEnd &&
                        CategoryEngine.normalize(existing.merchant) == CategoryEngine.normalize(merchant)
                }
        }
        val runningBalanceCurrencyMatches = selectedImportAccount != null &&
            (csvCurrencyColumn == null || rows.mapNotNull { row -> cell(row, csvCurrencyColumn) }
                .all { it.equals(selectedImportAccount.currency, ignoreCase = true) })
        val proposedRunningBalance = if (selectedImportAccount != null && !selectedImportAccount.isLiability &&
            runningBalanceCurrencyMatches) {
            rows.asReversed().firstNotNullOfOrNull { row -> amountAt(row, csvBalanceColumn) }
        } else null
        val closingBalance = csvClosingBalanceText.trim().replace(",", "").toDoubleOrNull()
        val canImport = preview != null && csvDateColumn != null && csvDescriptionColumn != null &&
            (csvAmountColumn != null || csvDebitColumn != null || csvCreditColumn != null) &&
            ambiguousDateRows == 0 &&
            (selectedImportAccount?.type != "CREDIT_CARD" || csvClosingBalanceText.isBlank() || (closingBalance != null && closingBalance >= 0.0))
        AlertDialog(
            onDismissRequest = { showImportAccountDialog = false; pendingCsvUri = null; csvPreview = null },
            title = { Text("Review CSV import") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 590.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (csvPreviewLoading) {
                        CircularProgressIndicator()
                        Text("Reading CSV file…")
                    } else if (preview == null) {
                        Text("Could not load the CSV preview.", color = MaterialTheme.colorScheme.error)
                    } else {
                        Text("1 · DESTINATION ACCOUNT", color = Color(0xFF5EEAD4), fontWeight = FontWeight.SemiBold)
                        Text("All imported transactions will be assigned to this account.")
                        Box {
                            OutlinedButton(onClick = { importAccountMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Account: " + (selectedImportAccount?.name ?: "Unassigned"))
                            }
                            DropdownMenu(expanded = importAccountMenu, onDismissRequest = { importAccountMenu = false }) {
                                accounts.forEach { account -> DropdownMenuItem(text = { Text(account.name) }, onClick = { importAccountId = account.id; importAccountMenu = false }) }
                                DropdownMenuItem(text = { Text("Unassigned") }, onClick = { importAccountId = null; importAccountMenu = false })
                            }
                        }
                        Divider(color = Color.White.copy(alpha = .08f))
                        Text("2 · MAP CSV COLUMNS", color = Color(0xFF5EEAD4), fontWeight = FontWeight.SemiBold)
                        Text("Choose which columns contain each value. The import will not guess after you confirm these mappings.")
                        CsvColumnPicker("Date *", preview.headers, csvDateColumn, { csvDateColumn = it })
                        Box {
                            OutlinedButton(onClick = { csvDateFormatMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Date format: " + if (csvDateFormat == "AUTO") "Auto (reject ambiguous dates)" else csvDateFormat)
                            }
                            DropdownMenu(expanded = csvDateFormatMenu, onDismissRequest = { csvDateFormatMenu = false }) {
                                listOf("AUTO", "DD/MM/YYYY", "MM/DD/YYYY", "YYYY-MM-DD", "YYYYMMDD").forEach { option ->
                                    DropdownMenuItem(text = { Text(if (option == "AUTO") "Auto (reject ambiguous dates)" else option) }, onClick = { csvDateFormat = option; csvDateFormatMenu = false })
                                }
                            }
                        }
                        CsvColumnPicker("Description / merchant *", preview.headers, csvDescriptionColumn, { csvDescriptionColumn = it })
                        CsvColumnPicker("Amount (signed)", preview.headers, csvAmountColumn, { csvAmountColumn = it }, allowNone = true)
                        if (csvAmountColumn != null) {
                            Box {
                                OutlinedButton(onClick = { csvDirectionMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Positive amount means: " + if (csvPositiveDirection == "INFLOW") "Money in / credit" else "Money out / debit")
                                }
                                DropdownMenu(expanded = csvDirectionMenu, onDismissRequest = { csvDirectionMenu = false }) {
                                    DropdownMenuItem(text = { Text("Money out / debit") }, onClick = { csvPositiveDirection = "OUTFLOW"; csvDirectionMenu = false })
                                    DropdownMenuItem(text = { Text("Money in / credit") }, onClick = { csvPositiveDirection = "INFLOW"; csvDirectionMenu = false })
                                }
                            }
                        }
                        Text("Or use separate debit / credit columns:", style = MaterialTheme.typography.bodySmall)
                        CsvColumnPicker("Debit / money out", preview.headers, csvDebitColumn, { csvDebitColumn = it }, allowNone = true)
                        CsvColumnPicker("Credit / money in", preview.headers, csvCreditColumn, { csvCreditColumn = it }, allowNone = true)
                        CsvColumnPicker("Running balance (chequing / savings)", preview.headers, csvBalanceColumn, { csvBalanceColumn = it }, allowNone = true)
                        CsvColumnPicker("Currency", preview.headers, csvCurrencyColumn, { csvCurrencyColumn = it }, allowNone = true)
                        CsvColumnPicker("Category", preview.headers, csvCategoryColumn, { csvCategoryColumn = it }, allowNone = true)
                        CsvColumnPicker("Transaction type", preview.headers, csvTypeColumn, { csvTypeColumn = it }, allowNone = true)
                        Divider(color = Color.White.copy(alpha = .08f))
                        Text("3 · IMPORT PREVIEW", color = Color(0xFF5EEAD4), fontWeight = FontWeight.SemiBold)
                        Text("Rows found: " + rows.size + "   ·   Rows needing attention: " + invalidRows)
                        Text("Potential duplicates: " + potentialDuplicates, style = MaterialTheme.typography.bodySmall)
                        Text("Date range: " + previewDateRange, style = MaterialTheme.typography.bodySmall)
                        if (ambiguousDateRows > 0) {
                            Text("$ambiguousDateRows ambiguous date(s). Select DD/MM/YYYY or MM/DD/YYYY above before importing.", color = Color(0xFFFFD18A), style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Money in: " + moneyForCurrency((previewIn * 100).toLong(), selectedImportAccount?.currency ?: "CAD") +
                            "   ·   Money out: " + moneyForCurrency((previewOut * 100).toLong(), selectedImportAccount?.currency ?: "CAD"))
                        if (rows.isNotEmpty()) {
                            Text("Sample rows", fontWeight = FontWeight.SemiBold)
                            rows.take(5).forEach { row ->
                                val date = cell(row, csvDateColumn) ?: "—"
                                val merchant = cell(row, csvDescriptionColumn) ?: "Missing description"
                                val amount = cell(row, csvAmountColumn) ?: listOfNotNull(cell(row, csvDebitColumn), cell(row, csvCreditColumn)).joinToString(" / ").ifBlank { "Missing amount" }
                                Text("$date  ·  $merchant  ·  $amount", style = MaterialTheme.typography.bodySmall, color = Color(0xFFC7CDCA))
                            }
                        }
                        if (selectedImportAccount != null && !selectedImportAccount.isLiability) {
                            if (csvBalanceColumn != null) {
                                Text(
                                    if (proposedRunningBalance != null) "Proposed account balance: " + moneyForCurrency((proposedRunningBalance * 100).toLong(), selectedImportAccount.currency)
                                    else "No valid running balance found in the selected column.",
                                    color = Color(0xFF5EEAD4)
                                )
                                Text("The last valid running balance in the file will update this account's Portfolio balance.", style = MaterialTheme.typography.bodySmall)
                            } else if (csvBalanceColumn != null && !runningBalanceCurrencyMatches) {
                                Text("CSV currency does not match this account. Its Portfolio balance will be left unchanged.", color = Color(0xFFFFD18A), style = MaterialTheme.typography.bodySmall)
                            } else {
                                Text("No running balance mapped. The account balance will remain unchanged.", style = MaterialTheme.typography.bodySmall)
                            }
                        } else if (selectedImportAccount?.type == "CREDIT_CARD") {
                            OutlinedTextField(
                                value = csvClosingBalanceText,
                                onValueChange = { csvClosingBalanceText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                                label = { Text("Statement closing amount owed (optional)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("Credit card transactions do not provide a running account balance. Leave blank to keep the current Portfolio balance.", style = MaterialTheme.typography.bodySmall)
                        }
                        Text("All new transactions will be added to Review. Nothing is saved until you confirm.", color = Color(0xFFFFD18A), fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canImport && !csvPreviewLoading,
                    onClick = {
                        val uri = pendingCsvUri
                        val account = selectedImportAccount
                        val mapping = CsvManager.ImportMapping(
                            dateColumn = csvDateColumn!!,
                            descriptionColumn = csvDescriptionColumn!!,
                            amountColumn = csvAmountColumn,
                            debitColumn = csvDebitColumn,
                            creditColumn = csvCreditColumn,
                            balanceColumn = csvBalanceColumn,
                            currencyColumn = csvCurrencyColumn,
                            categoryColumn = csvCategoryColumn,
                            typeColumn = csvTypeColumn,
                            positiveAmountDirection = csvPositiveDirection,
                            dateFormat = csvDateFormat
                        )
                        showImportAccountDialog = false
                        pendingCsvUri = null
                        if (uri != null) scope.launch {
                            runCatching {
                                val result = CsvManager.importTransactions(context, uri, dao, account, mapping)
                                if (account != null && !account.isLiability && csvBalanceColumn != null && runningBalanceCurrencyMatches) {
                                    val finalBalance = rows.asReversed().firstNotNullOfOrNull { row -> amountAt(row, csvBalanceColumn) }
                                    if (finalBalance != null && finalBalance >= 0.0) dao.saveAccount(account.copy(balanceMinor = (finalBalance * 100.0).toLong(), updatedAt = System.currentTimeMillis()))
                                } else if (account?.type == "CREDIT_CARD" && closingBalance != null && closingBalance >= 0.0) {
                                    dao.saveAccount(account.copy(balanceMinor = (closingBalance * 100.0).toLong(), updatedAt = System.currentTimeMillis()))
                                }
                                result
                            }
                                .onSuccess { dialogMessage = "CSV import complete\n\n" + it.summary() + "\n\nAll imported rows are waiting in Review." }
                                .onFailure { dialogMessage = "CSV import failed: " + (it.message ?: "Unknown error") }
                        }
                    }
                ) { Text("Import to Review") }
            },
            dismissButton = {
                TextButton(onClick = { showImportAccountDialog = false; pendingCsvUri = null; csvPreview = null }) { Text("Cancel") }
            }
        )
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) scope.launch {
            runCatching { CsvManager.exportTransactions(context, uri, dao) }
                .onSuccess { dialogMessage = "CSV export completed." }
                .onFailure { dialogMessage = "CSV export failed: " + (it.message ?: "Unknown error") }
        }
    }


    val backupExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch { runCatching { BackupStore.export(context, uri, dao) }.onSuccess { dialogMessage = "Full backup exported. Keep this file somewhere safe." }.onFailure { dialogMessage = "Backup export failed: ${it.message ?: "Unknown error"}" } }
    }
    val backupImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) restoreBackupUri = uri }

    Scaffold(
        bottomBar = {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
                    .windowInsetsPadding(WindowInsets.navigationBars),
                color = Color(0xFF14161A),
                shape = RoundedCornerShape(28.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f)),
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    @Composable
                    fun DockItem(label: String, selected: Boolean, icon: @Composable () -> Unit, onClick: () -> Unit) {
                        Column(
                            modifier = Modifier.weight(1f).clickable(onClick = onClick).padding(vertical = 3.dp),
                            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Box(Modifier.height(23.dp), contentAlignment = androidx.compose.ui.Alignment.Center) { icon() }
                            Text(label, color = if (selected) Color(0xFF5EEAD4) else Color(0xFF8B9490), fontSize = 9.sp, maxLines = 1)
                        }
                    }
                    DockItem("Home", selectedTab == "Home", { Icon(Icons.Filled.Home, contentDescription = "Home", tint = if (selectedTab == "Home") Color(0xFF5EEAD4) else Color(0xFF8B9490), modifier = Modifier.size(20.dp)) }) { selectedTab = "Home" }
                    DockItem("Activity", selectedTab == "Transactions", { Icon(Icons.Filled.ReceiptLong, contentDescription = "Activity", tint = if (selectedTab == "Transactions") Color(0xFF5EEAD4) else Color(0xFF8B9490), modifier = Modifier.size(20.dp)) }) { selectedTab = "Transactions" }
                    Box(Modifier.weight(1f).clickable { editingTransaction = null; showTransactionDialog = true }.padding(vertical = 1.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        Surface(color = Color(0xFF5EEAD4), shape = RoundedCornerShape(50), modifier = Modifier.size(42.dp)) {
                            Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Text("+", color = Color(0xFF0A0B0D), fontSize = 29.sp, fontWeight = FontWeight.Light)
                            }
                        }
                    }
                    DockItem("Budget", selectedTab == "Budget", { Icon(Icons.Filled.PieChart, contentDescription = "Budget", tint = if (selectedTab == "Budget") Color(0xFF5EEAD4) else Color(0xFF8B9490), modifier = Modifier.size(20.dp)) }) { selectedTab = "Budget" }
                    DockItem("Portfolio", selectedTab == "Portfolio", { Icon(Icons.Filled.AccountBalanceWallet, contentDescription = "Portfolio", tint = if (selectedTab == "Portfolio") Color(0xFF5EEAD4) else Color(0xFF8B9490), modifier = Modifier.size(20.dp)) }) { selectedTab = "Portfolio" }
                    DockItem("Settings", selectedTab == "Settings", { Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = if (selectedTab == "Settings") Color(0xFF5EEAD4) else Color(0xFF8B9490), modifier = Modifier.size(20.dp)) }) { selectedTab = "Settings" }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().background(Color(0xFF0A0B0D)).padding(padding).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(top = 24.dp, bottom = 36.dp)
        ) {

            if (selectedTab == "Home") {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("HOUSEHOLD  /  OVERVIEW", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.7.sp)
                                Text("Your money.", color = Color(0xFFF2F4F3), fontSize = 30.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.7).sp)
                            }
                            Surface(color = Color(0xFF14161A), shape = RoundedCornerShape(50), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                                Text("LOCAL", Modifier.padding(horizontal = 12.dp, vertical = 7.dp), color = Color(0xFF5EEAD4), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(monthName.uppercase(Locale.CANADA), color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                TextButton(onClick = { monthOffset-- }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("PREV", color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                                TextButton(onClick = { if (monthOffset < 0) monthOffset++ }, enabled = monthOffset < 0, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("NEXT", color = Color(0xFF5EEAD4), fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                            }
                        }
                    }
                }
                item {
                    Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("NET WORTH", color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.7.sp)
                            Text(money.format(cadNetWorth / 100.0), color = Color(0xFFF2F4F3), fontSize = 40.sp, fontWeight = FontWeight.Light, fontFamily = FontFamily.Monospace, maxLines = 1)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("ASSETS", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(cadAssets / 100.0), color = Color(0xFFC7CDCA), fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("LIABILITIES", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(cadLiabilities / 100.0), color = Color(0xFFFB7185), fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                            HorizontalDivider(color = Color.White.copy(alpha = .07f))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(if (usdToCadRate != null) "USD → CAD  ·  %.4f".format(Locale.CANADA, usdToCadRate) else "CAD balances only", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                TextButton(onClick = { showExchangeRateDialog = true }, contentPadding = PaddingValues(0.dp)) { Text("EXCHANGE RATE  ↗", color = Color(0xFF5EEAD4), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = .8.sp) }
                            }
                            if (hasUnconvertedBalances) Text("Some currencies are excluded from this total.", color = Color(0xFFFBBF24), fontSize = 11.sp)
                        }
                    }
                }
                item {
                    val fraction = if (monthlyBudgetMinor > 0) (netSpentMinor.toFloat() / monthlyBudgetMinor).coerceIn(0f, 1f) else 0f
                    val sweep by androidx.compose.animation.core.animateFloatAsState(fraction, androidx.compose.animation.core.tween(250), label = "budget-ring")
                    Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text("MONTHLY SPENDING", color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
                                Text("POSTED", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
                            }
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                Box(Modifier.size(132.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                    Canvas(Modifier.fillMaxSize()) {
                                        drawArc(Color.White.copy(alpha = .08f), -90f, 360f, false, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
                                        drawArc(Color(0xFF5EEAD4), -90f, 360f * sweep, false, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
                                    }
                                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text((fraction * 100).toInt().toString() + "%", color = Color(0xFFF2F4F3), fontSize = 24.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light)
                                        Text("USED", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    }
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(money.format(netSpentMinor / 100.0), color = Color(0xFF5EEAD4), fontSize = 25.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light, maxLines = 1)
                                    Text("OF  " + money.format(monthlyBudgetMinor / 100.0) + "  LIMIT", color = Color(0xFF8B9490), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = .7.sp)
                                    val left = monthlyBudgetMinor - netSpentMinor
                                    Text(if (left >= 0) money.format(left / 100.0) + " LEFT" else money.format(kotlin.math.abs(left) / 100.0) + " OVER", color = if (left >= 0) Color(0xFFC7CDCA) else Color(0xFFFB7185), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    TextButton(onClick = { showMonthlyBudgetDialog = true }, contentPadding = PaddingValues(0.dp)) { Text("EDIT LIMIT  ↗", color = Color(0xFF8B9490), fontSize = 9.sp, fontFamily = FontFamily.Monospace) }
                                }
                            }
                            HorizontalDivider(color = Color.White.copy(alpha = .07f))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("INCOME", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(incomeMinor / 100.0), color = Color(0xFFC7CDCA), fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("NET CASH FLOW", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(netIncomeMinor / 100.0), color = if (netIncomeMinor >= 0) Color(0xFF5EEAD4) else Color(0xFFFB7185), fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
                item {
                    Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text("SPENDING TREND", color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
                                Text("WEEKLY", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
                            }
                            Text(money.format(weeklySpend.sum() / 100.0), color = Color(0xFFF2F4F3), fontSize = 22.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light)
                            if (weeklySpend.any { it > 0L }) SpendingTrendLine(weeklySpend) else Text("Your trend appears when posted purchases are recorded.", color = Color(0xFF8B9490), fontSize = 12.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { (0..3).forEach { Text("W" + (it + 1), color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace) } }
                        }
                    }
                }
                item {
                    Button(onClick = { editingTransaction = null; showTransactionDialog = true }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5EEAD4), contentColor = Color(0xFF0A0B0D))) {
                        Text("+  ADD TRANSACTION", fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (selectedTab == "Insights" || selectedTab == "Accounts" || selectedTab == "Category Detail" || selectedTab == "Bills & Subscriptions" || selectedTab == "Goals" || selectedTab == "Search & Filters") {
                item {
                    TextButton(onClick = { selectedTab = parentTab }) { Text("← BACK", color = Color(0xFF5EEAD4)) }
                    Text(selectedTab.uppercase(Locale.CANADA), color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    Text(when (selectedTab) { "Insights" -> "Your patterns."; "Accounts" -> "Your accounts."; "Category Detail" -> selectedCategory ?: "Choose a category"; "Goals" -> "Savings goals."; "Bills & Subscriptions" -> "Recurring costs."; else -> "Find a transaction." }, color = Color(0xFFF2F4F3), fontSize = 28.sp)
                }
                if (selectedTab == "Insights") {
                    item {
                        val grouped = monthRows.filter { it.status == "POSTED" && it.kind in setOf("PURCHASE", "FEE", "REFUND") }.groupBy { it.category }.mapValues { (_, rows) -> rows.filter { it.kind != "REFUND" }.sumOf { it.amountMinor } - rows.filter { it.kind == "REFUND" }.sumOf { it.amountMinor } }.filterValues { it > 0 }.toList().sortedByDescending { it.second }
                        Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(18.dp)) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("SPENDING BY CATEGORY", color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace); if (grouped.isEmpty()) Text("No posted spending to analyze yet.", color = Color(0xFF8B9490)); grouped.take(8).forEach { Text(it.first + "     " + money.format(it.second / 100.0), color = Color(0xFFC7CDCA), fontFamily = FontFamily.Monospace, fontSize = 12.sp) }; Text("Income  " + money.format(incomeMinor / 100.0), color = Color(0xFF5EEAD4)); Text("Net cash flow  " + money.format(netIncomeMinor / 100.0), color = Color(0xFFF2F4F3)) } }
                    }
                }
                if (selectedTab == "Accounts") {
                    item { TextButton(onClick = { editingAccount = null; showAccountDialog = true }) { Text("+ ADD ACCOUNT", color = Color(0xFF5EEAD4)) }; Text("Balances are manually maintained. No external bank aggregator is connected.", color = Color(0xFF8B9490), fontSize = 11.sp) }
                    items(accounts, key = { "account-feature-" + it.id }) { account -> Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(16.dp)) { Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) { Column(Modifier.weight(1f)) { Text(account.name, color = Color(0xFFF2F4F3)); Text(account.institution + " · " + account.type + " · " + account.currency, color = Color(0xFF8B9490), fontSize = 10.sp) }; Text(moneyForCurrency(account.balanceMinor, account.currency), color = Color(0xFFC7CDCA), fontFamily = FontFamily.Monospace) } } }
                }
                if (selectedTab == "Category Detail") {
                    if (selectedCategory == null) item { Text("Choose a category from Budget to see its monthly activity.", color = Color(0xFF8B9490)) }
                    else { val rows = monthRows.filter { it.category.equals(selectedCategory, true) }; item { Text(rows.size.toString() + " records this month", color = Color(0xFF8B9490)) }; items(rows, key = { "category-feature-" + it.id }) { tx -> Surface(Modifier.fillMaxWidth().clickable { editingTransaction = tx; showTransactionDialog = true }, color = Color(0xFF14161A), shape = RoundedCornerShape(14.dp)) { Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(tx.merchant, color = Color(0xFFF2F4F3)); Text(moneyForCurrency(tx.amountMinor, tx.currency), color = Color(0xFFC7CDCA), fontFamily = FontFamily.Monospace) } } } }
                }
                if (selectedTab == "Bills & Subscriptions" || selectedTab == "Goals") {
                    item { Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("COMING SOON", color = Color(0xFF5EEAD4), fontSize = 10.sp, fontFamily = FontFamily.Monospace); Text(if (selectedTab == "Goals") "Plan and track savings targets." else "Review recurring payments.", color = Color(0xFFF2F4F3), fontSize = 18.sp); Text(if (selectedTab == "Goals") "Planned: create named goals, set target amounts and dates, assign contributions and follow progress. This will remain local to your device." else "Planned: recurring merchant insights, estimated billing cadence, due dates and subscription review. Automatic detection and scheduling are not active yet.", color = Color(0xFF8B9490), fontSize = 12.sp) } } }
                }
                if (selectedTab == "Search & Filters") {
                    item { OutlinedTextField(value = searchText, onValueChange = { searchText = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Merchant, account or raw text") }, singleLine = true); TextButton(onClick = { selectedTab = "Transactions"; showAdvancedFilters = true }) { Text("OPEN FILTERS & RESULTS", color = Color(0xFF5EEAD4)) }; Text(matchingTransactions.size.toString() + " matching records", color = Color(0xFF8B9490)) }
                    items(matchingTransactions.take(30), key = { "search-feature-" + it.id }) { tx -> Surface(Modifier.fillMaxWidth().clickable { editingTransaction = tx; showTransactionDialog = true }, color = Color(0xFF14161A), shape = RoundedCornerShape(14.dp)) { Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(tx.merchant, color = Color(0xFFF2F4F3)); Text(moneyForCurrency(tx.amountMinor, tx.currency), color = Color(0xFFC7CDCA), fontFamily = FontFamily.Monospace) } } }
                }
            }
            if (selectedTab == "Portfolio") {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("YOUR FINANCES", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.8.sp)
                                Text("Portfolio", color = Color(0xFFF2F4F3), fontSize = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.8).sp)
                                Text("A complete view of your accounts and assets.", color = Color(0xFF92979D), fontSize = 12.sp)
                            }
                            Surface(color = Color(0xFF1B2926), shape = RoundedCornerShape(14.dp), modifier = Modifier.clickable { editingAccount = null; showAccountDialog = true }) {
                                Text("+ Account", color = Color(0xFF5EEAD4), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp))
                            }
                        }
                        Surface(Modifier.fillMaxWidth(), color = Color(0xFF142522), shape = RoundedCornerShape(24.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF5EEAD4).copy(alpha = .22f))) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Text("TOTAL NET WORTH", color = Color(0xFF9ABAB1), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
                                Text(money.format(cadNetWorth / 100.0), color = Color(0xFFF4FAF7), fontSize = 32.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                Text("Accounts and manually tracked investments · CAD equivalent", color = Color(0xFF9ABAB1), fontSize = 10.sp)
                                HorizontalDivider(color = Color.White.copy(alpha = .12f))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("ASSETS", color = Color(0xFF9ABAB1), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        Text(money.format(cadAssets / 100.0), color = Color(0xFF5EEAD4), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("LIABILITIES", color = Color(0xFF9ABAB1), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        Text(money.format(cadLiabilities / 100.0), color = Color(0xFFFFA6A6), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                        if (hasUnconvertedBalances) {
                            Surface(Modifier.fillMaxWidth(), color = Color(0xFF302719), shape = RoundedCornerShape(12.dp)) {
                                Text("Some foreign-currency balances are excluded from CAD totals. Add the USD/CAD rate in Settings to convert USD balances.", color = Color(0xFFFFD18A), fontSize = 11.sp, modifier = Modifier.padding(12.dp))
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("BANK & CASH ACCOUNTS", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.3.sp)
                                Text("Everyday money", color = Color(0xFFF2F4F3), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = { editingAccount = null; showAccountDialog = true }) { Text("＋ Add", color = Color(0xFF5EEAD4)) }
                        }
                        val accountGroups = listOf(
                            "CHEQUING & SAVINGS" to accounts.filter { it.type in setOf("CHEQUING", "SAVINGS") },
                            "CASH & OTHER ACCOUNTS" to accounts.filter { it.type !in setOf("CHEQUING", "SAVINGS", "CREDIT_CARD") && !it.isLiability },
                            "CREDIT CARDS & LOANS" to accounts.filter { it.isLiability || it.type == "CREDIT_CARD" }
                        )
                        accountGroups.forEach { (heading, group) ->
                            if (group.isNotEmpty()) {
                                Text(heading, color = Color(0xFF8B9490), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                group.forEach { account ->
                                    val brandColor = when (account.institution.lowercase(Locale.ROOT)) {
                                        "scotia", "scotiabank" -> Color(0xFFE53935)
                                        "td", "td canada trust" -> Color(0xFF2E9B50)
                                        "cibc" -> Color(0xFFC62828)
                                        "rbc", "royal bank" -> Color(0xFF2874C8)
                                        "sbi", "state bank of india" -> Color(0xFF2874C8)
                                        "hdfc", "hdfc bank" -> Color(0xFF315A9B)
                                        else -> Color(0xFF56616B)
                                    }
                                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF171A1F)), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .07f))) {
                                        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                                                Surface(color = brandColor.copy(alpha = .18f), shape = RoundedCornerShape(13.dp)) {
                                                    Box(Modifier.size(44.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                                        Text(account.institution.take(2).uppercase().ifBlank { "?" }, color = brandColor, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                                    }
                                                }
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                    Text(account.name, color = Color(0xFFF2F4F3), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                                    Text(account.institution.ifBlank { "Other institution" } + " · " + account.type.replace("_", " ").lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }, color = Color(0xFF92979D), fontSize = 10.sp)
                                                }
                                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(if (account.isLiability || account.type == "CREDIT_CARD") "OWED" else "BALANCE", color = Color(0xFF7D8682), fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                                                    Text(moneyForCurrency(account.balanceMinor, account.currency), color = if (account.isLiability || account.type == "CREDIT_CARD") Color(0xFFFFA6A6) else Color(0xFFF2F4F3), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                                }
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                                TextButton(onClick = { editingAccount = account; showAccountDialog = true }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("EDIT", fontSize = 10.sp) }
                                                TextButton(onClick = { scope.launch { dao.deleteHoldingsForAccount(account.id); dao.deleteAccount(account.id) } }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("DELETE", color = MaterialTheme.colorScheme.error, fontSize = 10.sp) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (accounts.isEmpty()) {
                            Surface(Modifier.fillMaxWidth(), color = Color(0xFF171A1F), shape = RoundedCornerShape(16.dp)) {
                                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("No accounts added yet", color = Color(0xFFF2F4F3), fontWeight = FontWeight.SemiBold)
                                    Text("Add chequing, savings, credit-card or cash accounts to include them in your net worth.", color = Color(0xFF92979D), fontSize = 12.sp)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("INVESTMENTS", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.3.sp)
                                Text("Your assets", color = Color(0xFFF2F4F3), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = { editingHolding = null; showHoldingDialog = true }) { Text("＋ Add asset", color = Color(0xFF5EEAD4)) }
                        }
                        Surface(Modifier.fillMaxWidth(), color = Color(0xFF171A1F), shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .07f))) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("INVESTMENT VALUE", color = Color(0xFF8B9490), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        Text(money.format(convertedHoldingValue / 100.0), color = Color(0xFFF2F4F3), fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("UNREALIZED RETURN", color = Color(0xFF8B9490), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        Text((if (portfolioGain >= 0) "+" else "−") + money.format(kotlin.math.abs(portfolioGain) / 100.0), color = if (portfolioGain >= 0) Color(0xFF5EEAD4) else Color(0xFFFFA6A6), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                        Text("%.2f".format(Locale.CANADA, portfolioReturnPercent) + "%", color = if (portfolioGain >= 0) Color(0xFF5EEAD4) else Color(0xFFFFA6A6), fontSize = 10.sp)
                                    }
                                }
                                HorizontalDivider(color = Color.White.copy(alpha = .08f))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Cost basis", color = Color(0xFF92979D), fontSize = 11.sp)
                                    Text(money.format(convertedHoldingCost / 100.0), color = Color(0xFFC7CDCA), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                        if (holdings.isEmpty()) {
                            Text("No investment holdings yet. Track stocks, ETFs, GICs, bonds, gold and other assets.", color = Color(0xFF92979D), fontSize = 12.sp)
                        } else {
                            holdings.forEach { holding ->
                                val gain = holding.currentValueMinor - holding.costBasisMinor
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF171A1F))) {
                                    Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Surface(color = Color(0xFF25312E), shape = RoundedCornerShape(12.dp)) {
                                            Box(Modifier.size(40.dp), contentAlignment = androidx.compose.ui.Alignment.Center) { Text(holding.assetType.take(2).uppercase(), color = Color(0xFF5EEAD4), fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(holding.name + if (holding.symbol.isNotBlank()) " (" + holding.symbol + ")" else "", color = Color(0xFFF2F4F3), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            Text(holding.assetType.replace("_", " ") + " · Qty " + holding.quantity + " · " + holding.currency, color = Color(0xFF92979D), fontSize = 10.sp)
                                            Text("Cost " + moneyForCurrency(holding.costBasisMinor, holding.currency), color = Color(0xFF92979D), fontSize = 10.sp)
                                        }
                                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(moneyForCurrency(holding.currentValueMinor, holding.currency), color = Color(0xFFF2F4F3), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text((if (gain >= 0) "+" else "−") + moneyForCurrency(kotlin.math.abs(gain), holding.currency), color = if (gain >= 0) Color(0xFF5EEAD4) else Color(0xFFFFA6A6), fontSize = 10.sp)
                                            Row {
                                                TextButton(onClick = { editingHolding = holding; showHoldingDialog = true }, contentPadding = PaddingValues(0.dp)) { Text("Edit", fontSize = 9.sp) }
                                                TextButton(onClick = { scope.launch { dao.deleteHolding(holding.id) } }, contentPadding = PaddingValues(0.dp)) { Text("Delete", color = MaterialTheme.colorScheme.error, fontSize = 9.sp) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (allocationByType.isNotEmpty()) {
                            Text("ASSET ALLOCATION", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.3.sp)
                            Surface(Modifier.fillMaxWidth(), color = Color(0xFF171A1F), shape = RoundedCornerShape(18.dp)) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    allocationByType.forEach { (assetType, value) ->
                                        val share = if (convertedHoldingValue > 0L) value.toDouble() / convertedHoldingValue else 0.0
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(assetType, color = Color(0xFFC7CDCA), fontSize = 11.sp)
                                            Text(money.format(value / 100.0) + " · " + "%.1f".format(Locale.CANADA, share * 100) + "%", color = Color(0xFFC7CDCA), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        }
                                        LinearProgressIndicator(progress = share.toFloat().coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth(), color = Color(0xFF5EEAD4), trackColor = Color(0xFF30363B))
                                    }
                                }
                            }
                        }
                        Text("Balances and investment values are entered manually. Returns use the saved cost basis and current value; dividends, fees and currency movements may not be included.", color = Color(0xFF7D8682), fontSize = 10.sp)
                    }
                }
            }
            if (selectedTab == "Settings") {
            item {
                Text("PERSONAL FINANCE  /  PREFERENCES", color=Color(0xFF7D8682), fontSize=10.sp, fontFamily=FontFamily.Monospace, letterSpacing=1.5.sp)
                Text("Settings", color=Color(0xFFF2F4F3), fontSize=30.sp, fontWeight=FontWeight.SemiBold, letterSpacing=(-.7).sp)
                Text("Manage your data, bank connections and app permissions.", color=Color(0xFF92979D), fontSize=13.sp)
            }
            item {
                Surface(Modifier.fillMaxWidth(), color=Color(0xFF172522), shape=RoundedCornerShape(18.dp), border=androidx.compose.foundation.BorderStroke(1.dp,Color(0xFF5EEAD4).copy(alpha=.2f))) {
                    Row(Modifier.padding(16.dp), verticalAlignment=androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Surface(color=Color(0xFF5EEAD4).copy(alpha=.13f), shape=RoundedCornerShape(13.dp)) { Box(Modifier.size(44.dp),contentAlignment=androidx.compose.ui.Alignment.Center) { Icon(Icons.Filled.Settings,contentDescription=null,tint=Color(0xFF5EEAD4),modifier=Modifier.size(23.dp)) } }
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                            Text("Capture status",color=Color(0xFFF2F4F3),fontWeight=FontWeight.SemiBold)
                            Text((if(listenerAccessGranted) "Notification access enabled" else "Notification access needs setup")+" · "+(if(listenerConnected) "Listener connected" else "Listener inactive"),color=Color(0xFFB6C3BE),fontSize=11.sp)
                        }
                        Text(if(listenerAccessGranted&&listenerConnected) "READY" else "CHECK",color=if(listenerAccessGranted&&listenerConnected) Color(0xFF5EEAD4) else Color(0xFFFFC078),fontSize=9.sp,fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Bold)
                    }
                }
            }
            item {
                SettingsGroupLabel("DATA & BACKUP")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=Color(0xFF14161A)),border=androidx.compose.foundation.BorderStroke(1.dp,Color.White.copy(alpha=.07f))) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            Surface(color=Color(0xFF5EEAD4).copy(alpha=.12f),shape=RoundedCornerShape(11.dp)) { Box(Modifier.size(38.dp),contentAlignment=androidx.compose.ui.Alignment.Center) { Icon(Icons.Filled.AccountBalanceWallet,contentDescription=null,tint=Color(0xFF5EEAD4)) } }
                            Column { Text("Full backup",color=Color(0xFFF2F4F3),fontWeight=FontWeight.SemiBold); Text("Save or restore your complete finance setup",color=Color(0xFF92979D),fontSize=11.sp) }
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(onClick={backupExportLauncher.launch("PersonalBudget-backup.json")},modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=RoundedCornerShape(12.dp)){Text("Export backup")}
                            OutlinedButton(onClick={backupImportLauncher.launch(arrayOf("application/json","text/*","*/*"))},modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=RoundedCornerShape(12.dp)){Text("Restore")}
                        }
                        Text("Includes transactions, categories, budgets, accounts, holdings, merchant rules and preferences. Restoring replaces current app data.",color=Color(0xFF92979D),fontSize=10.sp)
                    }
                }
            }
            item {
                SettingsGroupLabel("IMPORT & EXPORT")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=Color(0xFF14161A)),border=androidx.compose.foundation.BorderStroke(1.dp,Color.White.copy(alpha=.07f))) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        SettingsActionRow("Import transactions","Bring in a bank CSV file",{importLauncher.launch(arrayOf("text/*","application/csv","application/vnd.ms-excel"))})
                        SettingsActionRow("Export transactions","Create a spreadsheet-compatible CSV",{exportLauncher.launch("MyBudget-transactions.csv")})
                        SettingsActionRow("Bulk rename transactions","Find and replace merchant or description text",{showBulkRenameDialog=true})
                    }
                }
            }
            item {
                SettingsGroupLabel("QUICK ACTIONS")
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick={editingTransaction=null;showTransactionDialog=true},modifier=Modifier.weight(1f).heightIn(min=50.dp),shape=RoundedCornerShape(12.dp)){Text("+ Transaction")}
                    OutlinedButton(onClick={showCategoryDialog=true},modifier=Modifier.weight(1f).heightIn(min=50.dp),shape=RoundedCornerShape(12.dp)){Text("+ Category")}
                }
            }
            item {
                SettingsActionRow("Manage categories", "Rename, merge, reassign or delete categories", { showManageCategoryDialog = true })
            }
            item {
                SettingsGroupLabel("BANK CONNECTIONS & CAPTURE")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=Color(0xFF14161A)),border=androidx.compose.foundation.BorderStroke(1.dp,Color.White.copy(alpha=.07f))) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Notification access",color=Color(0xFFF2F4F3),fontWeight=FontWeight.SemiBold)
                        Text("Select only the apps whose transaction alerts you want this app to read.",color=Color(0xFF92979D),fontSize=11.sp)
                        SettingsActionRow("Android notification access",if(listenerAccessGranted) "Permission granted" else "Tap to grant permission",onNotificationAccess)
                        HorizontalDivider(color=Color.White.copy(alpha=.07f))
                        bankingApps.forEach { (appName,packageName) ->
                            Row(Modifier.fillMaxWidth().clickable {
                                val updated=selectedCapturePackages.toMutableSet().apply { if(packageName in this) remove(packageName) else add(packageName) }
                                selectedCapturePackages=updated;capturePrefs.edit().putStringSet("allowed_packages",updated).apply();captureDiagnosticsVersion++
                            }.padding(vertical=4.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                    Text(appName,color=Color(0xFFF2F4F3),fontSize=13.sp,fontWeight=FontWeight.Medium)
                                    Text(if(packageName=="com.google.android.apps.walletnfcrel") "Purchase and payment alerts" else "Transaction notifications",color=Color(0xFF92979D),fontSize=10.sp)
                                }
                                Checkbox(checked=packageName in selectedCapturePackages,onCheckedChange={checked->
                                    val updated=selectedCapturePackages.toMutableSet().apply { if(checked) add(packageName) else remove(packageName) }
                                    selectedCapturePackages=updated;capturePrefs.edit().putStringSet("allowed_packages",updated).apply();captureDiagnosticsVersion++
                                })
                            }
                        }
                    }
                }
            }
            item {
                SettingsGroupLabel("ON-SCREEN READER")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=Color(0xFF14161A)),border=androidx.compose.foundation.BorderStroke(1.dp,Color.White.copy(alpha=.07f))) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Read transactions from your banking app",color=Color(0xFFF2F4F3),fontWeight=FontWeight.SemiBold)
                        Text("Open Scotia, TD or Wealthsimple, use the floating Read transactions control, then return here to review the extracted text.",color=Color(0xFF92979D),fontSize=11.sp)
                        SettingsActionRow("Accessibility permission","Enable the manual on-screen reader",{context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))})
                        SettingsActionRow("Review captured screen","View the latest extracted banking text",{
                            screenPreviewText=context.getSharedPreferences("screen_reader",android.content.Context.MODE_PRIVATE).getString("last_screen_text","No screen has been captured yet.") ?: ""
                            showScreenPreview=true
                        })
                    }
                }
            }
            item {
                SettingsGroupLabel("DIAGNOSTICS")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=Color(0xFF14161A)),border=androidx.compose.foundation.BorderStroke(1.dp,Color.White.copy(alpha=.07f))) {
                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text("LATEST CAPTURE",color=Color(0xFF7D8682),fontSize=9.sp,fontFamily=FontFamily.Monospace,letterSpacing=1.1.sp)
                        Text(lastCaptureEvent,color=Color(0xFFF2F4F3),fontSize=12.sp)
                        if(lastCapturePackage.isNotBlank()) Text("Source: "+lastCapturePackage,color=Color(0xFF92979D),fontSize=10.sp)
                        if(lastCaptureAt>0L) Text("Received: "+SimpleDateFormat("MMM d, h:mm a",Locale.CANADA).format(Date(lastCaptureAt)),color=Color(0xFF92979D),fontSize=10.sp)
                        Text("Android access: "+(if(listenerAccessGranted) "Granted" else "Not granted")+" · Listener: "+(if(listenerConnected) "Connected" else "Not connected"),color=Color(0xFF92979D),fontSize=10.sp)
                        SettingsActionRow("Refresh capture status","Recheck notification listener connection",{captureDiagnosticsVersion++})
                    }
                }
            }
            }
            if (selectedTab == "Budget") {
            item {
                Text("PLAN  /  SPENDING LIMITS", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.6.sp)
                Text("Your budgets.", color = Color(0xFFF2F4F3), fontSize = 28.sp, fontWeight = FontWeight.Normal, letterSpacing = (-.5).sp)
                Text("Set monthly limits and track posted spending by category.", color = Color(0xFF8B9490), fontSize = 13.sp)
            }
            items(budgetCategories, key = { "category-" + it.name }) { category ->
                val categoryRows = monthRows.filter { it.category.equals(category.name, ignoreCase = true) && it.status == "POSTED" }
                val spent = categoryRows.filter { it.kind == "PURCHASE" || it.kind == "FEE" }.sumOf { it.amountMinor } -
                    categoryRows.filter { it.kind == "REFUND" }.sumOf { it.amountMinor }
                Card(
                    Modifier.fillMaxWidth().clickable { selectedCategory = if (selectedCategory == category.name) null else category.name },
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF14161A)),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(category.name + if (selectedCategory == category.name) "  ✓" else "", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = { budgetCategory = category }) { Text(if (category.monthlyBudgetMinor > 0) money.format(category.monthlyBudgetMinor / 100.0) else "Set budget") }
                        }
                        Text(
                            if (category.monthlyBudgetMinor > 0)
                                money.format(spent / 100.0) + " of " + money.format(category.monthlyBudgetMinor / 100.0)
                            else money.format(spent / 100.0) + " spent",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (category.monthlyBudgetMinor > 0) {
                            LinearProgressIndicator(
                                progress = (spent.toDouble() / category.monthlyBudgetMinor.toDouble()).coerceIn(0.0, 1.0).toFloat(),
                                modifier = Modifier.fillMaxWidth()
                            )
                            val remaining = category.monthlyBudgetMinor - spent
                            Text(
                                if (remaining >= 0) money.format(remaining / 100.0) + " remaining"
                                else money.format(kotlin.math.abs(remaining) / 100.0) + " over budget",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
            }
            if (selectedTab == "Transactions") {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("MONEY MOVEMENT  /  LEDGER", color = Color(0xFF7D8682), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.6.sp)
                        Text("Activity", color = Color(0xFFF2F4F3), fontSize = 28.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.5).sp)
                        Text("Every transaction, in one place.", color = Color(0xFF8B9490), fontSize = 12.sp)
                    }
                }
                item {
                    val activityIncome = monthRows.filter { it.status == "POSTED" && it.kind == "INCOME" }.sumOf { it.amountMinor }
                    val activitySpend = monthRows.filter { it.status == "POSTED" && (it.kind == "PURCHASE" || it.kind == "FEE") }.sumOf { it.amountMinor } -
                        monthRows.filter { it.status == "POSTED" && it.kind == "REFUND" }.sumOf { it.amountMinor }
                    Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(monthName.uppercase(Locale.CANADA), color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.4.sp)
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    TextButton(onClick = { monthOffset-- }, contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp)) { Text("←", color = Color(0xFF8B9490)) }
                                    TextButton(onClick = { if (monthOffset < 0) monthOffset++ }, enabled = monthOffset < 0, contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp)) { Text("→", color = Color(0xFF5EEAD4)) }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("MONEY IN", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                    Text(money.format(activityIncome / 100.0), color = Color(0xFF5EEAD4), fontSize = 17.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("MONEY OUT", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                    Text(money.format(activitySpend / 100.0), color = Color(0xFFF2F4F3), fontSize = 17.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("RECORDS", color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                    Text(monthRows.size.toString(), color = Color(0xFFF2F4F3), fontSize = 17.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
                item {
                    OutlinedButton(onClick = { showTransferMatchDialog = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text("FIND TRANSFER MATCHES", fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = .5.sp)
                    }
                }
                item {
                    OutlinedButton(onClick = { dismissedDuplicateGroups = emptySet(); showDuplicateDialog = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text("FIND DUPLICATES", fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = .5.sp)
                    }
                }
                item {
                    Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                        OutlinedTextField(
                            value = searchText, onValueChange = { searchText = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("Search merchant, description or account") }, singleLine = true,
                            leadingIcon = { Text("⌕", color = Color(0xFF8B9490), fontSize = 22.sp) },
                            trailingIcon = { if (searchText.isNotEmpty()) TextButton(onClick = { searchText = "" }) { Text("CLEAR", color = Color(0xFF5EEAD4), fontSize = 9.sp) } },
                            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent,
                                focusedLabelColor = Color(0xFF5EEAD4), unfocusedLabelColor = Color(0xFF8B9490),
                                focusedTextColor = Color(0xFFF2F4F3), unfocusedTextColor = Color(0xFFF2F4F3)
                            )
                        )
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(if (hasSearchFilters) matchingTransactions.size.toString() + " MATCHES" else monthRows.size.toString() + " RECORDS", color = Color(0xFFC7CDCA), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                            Text(if (hasSearchFilters) "Filtered results" else "For " + monthName, color = Color(0xFF7D8682), fontSize = 10.sp)
                        }
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            TextButton(onClick = { showAdvancedFilters = !showAdvancedFilters }, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)) {
                                Text(if (showAdvancedFilters) "FILTERS −" else "FILTERS +", color = Color(0xFF5EEAD4), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            }
                            TextButton(onClick = {
                                searchText = ""; selectedCategory = null; minAmountText = ""; maxAmountText = ""; dateFromText = ""; dateToText = ""
                                filterKind = "All types"; filterStatus = "All statuses"; filterAccount = "All accounts"; sortOrder = "Newest first"
                            }, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)) { Text("RESET", color = Color(0xFF8B9490), fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                        }
                    }
                }
                if (showAdvancedFilters) {
                    item {
                        Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("REFINE RESULTS", color = Color(0xFF8B9490), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.4.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(value = minAmountText, onValueChange = { minAmountText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, modifier = Modifier.weight(1f), label = { Text("Min amount ($)") }, singleLine = true)
                                    OutlinedTextField(value = maxAmountText, onValueChange = { maxAmountText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, modifier = Modifier.weight(1f), label = { Text("Max amount ($)") }, singleLine = true)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(value = dateFromText, onValueChange = { dateFromText = it }, modifier = Modifier.weight(1f), label = { Text("From (YYYY-MM-DD)") }, singleLine = true)
                                    OutlinedTextField(value = dateToText, onValueChange = { dateToText = it }, modifier = Modifier.weight(1f), label = { Text("To (YYYY-MM-DD)") }, singleLine = true)
                                }
                                if ((dateFromText.isNotBlank() && fromMillis == null) || (dateToText.isNotBlank() && toMillis == null)) Text("Enter dates as YYYY-MM-DD.", color = Color(0xFFFB7185), fontSize = 11.sp)
                                if ((minAmountText.isNotBlank() && minAmountMinor == null) || (maxAmountText.isNotBlank() && maxAmountMinor == null)) Text("Enter valid amounts, for example 25.50.", color = Color(0xFFFB7185), fontSize = 11.sp)
                                if (minAmountMinor != null && maxAmountMinor != null && minAmountMinor > maxAmountMinor) Text("Minimum cannot exceed maximum.", color = Color(0xFFFB7185), fontSize = 11.sp)
                                FilterDropdown("Category", selectedCategory ?: "All categories", listOf("All categories") + categories.map { it.name }) { selectedCategory = if (it == "All categories") null else it }
                                FilterDropdown("Transaction type", filterKind, listOf("All types", "PURCHASE", "INCOME", "REFUND", "FEE", "TRANSFER", "CARD_PAYMENT", "HOLD", "UNKNOWN")) { filterKind = it }
                                FilterDropdown("Status", filterStatus, listOf("All statuses", "POSTED", "PENDING", "REVIEW")) { filterStatus = it }
                                FilterDropdown("Account / source", filterAccount, listOf("All accounts") + transactions.map { it.sourceAccount }.distinct().sorted()) { filterAccount = it }
                                FilterDropdown("Sort results", sortOrder, listOf("Newest first", "Oldest first", "Highest amount", "Lowest amount")) { sortOrder = it }
                            }
                        }
                    }
                }
                if (hasSearchFilters && matchingTransactions.isNotEmpty()) {
                    item { OutlinedButton(onClick = { showBulkCategoryDialog = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text("BULK EDIT CATEGORY / TYPE  ·  " + matchingTransactions.size, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = .6.sp)
                    } }
                }
                if (displayedTransactions.isEmpty()) {
                    item {
                        Surface(Modifier.fillMaxWidth(), color = Color(0xFF14161A), shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                            Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("NO ACTIVITY FOUND", color = Color(0xFFC7CDCA), fontSize = 11.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                Text("Try changing your search or filters, or import a bank CSV.", color = Color(0xFF8B9490), fontSize = 12.sp)
                            }
                        }
                    }
                } else {
                    items(displayedTransactions, key = { "transaction-" + it.id }) { tx ->
                        Surface(Modifier.fillMaxWidth().clickable { editingTransaction = tx; showTransactionDialog = true },
                            color = Color(0xFF14161A), shape = RoundedCornerShape(15.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .06f))) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Surface(color = Color(0xFF0E1013), shape = RoundedCornerShape(12.dp)) {
                                    Box(Modifier.size(42.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                        TransactionCategoryIcon(tx.category, tx.kind)
                                    }
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(tx.merchant, color = Color(0xFFF2F4F3), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text(tx.category + "  ·  " + tx.sourceAccount, color = Color(0xFF8B9490), fontSize = 10.sp, maxLines = 1)
                                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Text(SimpleDateFormat("MMM d, yyyy", Locale.CANADA).format(Date(tx.occurredAt)), color = Color(0xFF7D8682), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        if (tx.matchedTransactionId != null) Text("LINKED", color = Color(0xFF5EEAD4), fontSize = 8.sp, fontFamily = FontFamily.Monospace, letterSpacing = .8.sp)
                                        if (tx.status != "POSTED" || tx.kind == "TRANSFER" || tx.kind == "HOLD") Text("REVIEW", color = Color(0xFFFB7185), fontSize = 8.sp, fontFamily = FontFamily.Monospace, letterSpacing = .8.sp)
                                    }
                                }
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text((if (tx.direction == "INFLOW") "+" else "−") + money.format(tx.amountMinor / 100.0), color = if (tx.direction == "INFLOW") Color(0xFF5EEAD4) else Color(0xFFF2F4F3), fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text(tx.status, color = Color(0xFF7D8682), fontSize = 8.sp, fontFamily = FontFamily.Monospace, letterSpacing = .6.sp)
                                }
                            }
                        }
                    }
                }
                item { Text("Captured records may need review. Transfers, card payments and pending holds are excluded from purchase totals.", color = Color(0xFF7D8682), fontSize = 10.sp) }
            }
        }
    }

    if (showTransferMatchDialog) {
        val suggestions = transactions.filter { it.matchedTransactionId == null && it.accountId != null }
            .flatMap { left -> transactions.filter { right ->
                right.id > left.id && right.matchedTransactionId == null && right.accountId != null &&
                    right.accountId != left.accountId && right.currency.equals(left.currency, true) &&
                    right.amountMinor == left.amountMinor && right.direction != left.direction &&
                    kotlin.math.abs(right.occurredAt - left.occurredAt) <= 5L * 24L * 60L * 60L * 1000L &&
                    (left.kind in setOf("TRANSFER", "CARD_PAYMENT") || right.kind in setOf("TRANSFER", "CARD_PAYMENT") ||
                        listOf(left.merchant, left.rawText, right.merchant, right.rawText).any { text ->
                            text.contains("INTERAC", true) || text.contains("E-TRANSFER", true) ||
                                text.contains("ETRANSFER", true) || text.contains("TRANSFER", true)
                        })
            }.map { right -> left to right } }
        AlertDialog(
            onDismissRequest = { showTransferMatchDialog = false },
            title = { Text("Possible transfer matches") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text("Review these pairs before linking. Amount, currency, direction, account and date are checked; descriptions may differ.", style = MaterialTheme.typography.bodySmall)
                    if (suggestions.isEmpty()) Text("No likely cross-account pairs found. Check that each CSV was assigned to the correct account.", style = MaterialTheme.typography.bodyMedium)
                    suggestions.take(20).forEach { (left, right) ->
                        Surface(color = Color(0xFF14161A), shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))) {
                            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(money.format(left.amountMinor / 100.0) + "  ·  " + left.currency, color = Color(0xFF5EEAD4), fontWeight = FontWeight.SemiBold)
                                Text(left.sourceAccount + " · " + left.merchant, color = Color(0xFFF2F4F3), fontSize = 12.sp)
                                Text("↔", color = Color(0xFF8B9490))
                                Text(right.sourceAccount + " · " + right.merchant, color = Color(0xFFF2F4F3), fontSize = 12.sp)
                                TextButton(onClick = {
                                    val group = java.util.UUID.randomUUID().toString()
                                    scope.launch {
                                        dao.linkTransferSide(left.id, group, right.id)
                                        dao.linkTransferSide(right.id, group, left.id)
                                    }
                                }) { Text("LINK THESE TWO", color = Color(0xFF5EEAD4)) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTransferMatchDialog = false }) { Text("DONE") } }
        )
    }

    if (showDuplicateDialog) {
        val groups = DuplicateDetector.findCandidates(transactions)
            .filterNot { it.key in dismissedDuplicateGroups }
        AlertDialog(
            onDismissRequest = { showDuplicateDialog = false },
            title = { Text("Possible duplicates") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())
                ) {
                    Text(
                        "All unlinked transactions are scanned. Already-linked transfer pairs are skipped. Amount, currency, date and description similarity are compared; nothing is removed unless you choose an action.",
                        color = Color(0xFF92979D), fontSize = 11.sp
                    )
                    if (groups.isEmpty()) {
                        Text("No likely duplicates found.", color = Color(0xFF5EEAD4), fontSize = 13.sp)
                    }
                    groups.forEach { group ->
                        Surface(
                            Modifier.fillMaxWidth(),
                            color = Color(0xFF14161A),
                            shape = RoundedCornerShape(14.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .08f))
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text(if (group.confidence >= 78) "HIGH CONFIDENCE" else "REVIEW MATCH", color = if (group.confidence >= 78) Color(0xFF5EEAD4) else Color(0xFFFFD18A), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                    Text("${group.confidence}% match", color = Color(0xFF92979D), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                }
                                Text(group.reason, color = Color(0xFF92979D), fontSize = 10.sp)
                                group.transactions.forEachIndexed { index, tx ->
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text((if (index == 0) "KEEP CANDIDATE · " else "POSSIBLE COPY · ") + tx.merchant, color = Color(0xFFF2F4F3), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            tx.sourceAccount + " · " + SimpleDateFormat("MMM d, yyyy", Locale.CANADA).format(Date(tx.occurredAt)) +
                                                " · " + moneyForCurrency(tx.amountMinor, tx.currency),
                                            color = Color(0xFF92979D), fontSize = 10.sp
                                        )
                                        Text(tx.rawText.take(150), color = Color(0xFF7D8682), fontSize = 9.sp, maxLines = 2)
                                        TextButton(
                                            onClick = { duplicateDeleteTarget = tx; showDuplicateDialog = false },
                                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                                        ) { Text("DELETE THIS RECORD", color = Color(0xFFFFA6A6), fontSize = 9.sp) }
                                    }
                                    if (index < group.transactions.lastIndex) HorizontalDivider(color = Color.White.copy(alpha = .07f))
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = {
                                        val keeper = group.transactions.first()
                                        val copies = group.transactions.drop(1)
                                        scope.launch {
                                            val provenance = copies.joinToString("\n\n") { copy ->
                                                "[Merged duplicate] Source: ${copy.sourceAccount}; Merchant: ${copy.merchant}; Date: ${copy.occurredAt}; Description: ${copy.rawText}"
                                            }
                                            val mergedRaw = (keeper.rawText + "\n\n" + provenance).take(16000)
                                            dao.mergeDuplicateRecords(keeper.id, mergedRaw, copies.map { it.id })
                                        }
                                        dismissedDuplicateGroups = dismissedDuplicateGroups + group.key
                                    }) { Text("MERGE", color = Color(0xFF5EEAD4), fontSize = 10.sp) }
                                    TextButton(onClick = {
                                        dismissedDuplicateGroups = dismissedDuplicateGroups + group.key
                                    }) { Text("KEEP BOTH", color = Color(0xFF92979D), fontSize = 10.sp) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDuplicateDialog = false }) { Text("DONE") } }
        )
    }

    duplicateDeleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { duplicateDeleteTarget = null },
            title = { Text("Delete transaction?") },
            text = { Text("Delete ${target.merchant} for ${moneyForCurrency(target.amountMinor, target.currency)}? This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    val id = target.id
                    duplicateDeleteTarget = null
                    scope.launch { dao.deleteTransaction(id) }
                }) { Text("DELETE", color = Color(0xFFFFA6A6)) }
            },
            dismissButton = { TextButton(onClick = { duplicateDeleteTarget = null }) { Text("CANCEL") } }
        )
    }

    restoreBackupUri?.let { uri ->
        AlertDialog(onDismissRequest = { restoreBackupUri = null }, title = { Text("Replace app data?") },
            text = { Text("This will replace the transactions, categories, accounts, holdings and preferences currently stored in this app. Export a backup of current data first if you may need it.") },
            confirmButton = { TextButton(onClick = { val selected=uri; restoreBackupUri=null; scope.launch { runCatching { BackupStore.restore(context,selected,dao) }.onSuccess { dialogMessage=it }.onFailure { dialogMessage="Restore failed: ${it.message ?: "Unknown error"}" } } }) { Text("Replace and restore") } },
            dismissButton = { TextButton(onClick = { restoreBackupUri=null }) { Text("Cancel") } })
    }

    if (showScreenPreview) {
        AlertDialog(
            onDismissRequest = { showScreenPreview = false },
            title = { Text("Captured banking screen") },
            text = { Column { Text("Raw visible text only. No transactions have been imported.", style = MaterialTheme.typography.bodySmall); Text(screenPreviewText.ifBlank { "No readable text was captured." }, style = MaterialTheme.typography.bodySmall) } },
            confirmButton = { TextButton(onClick = { showScreenPreview = false }) { Text("Close") } }
        )
    }
    if (showAccountDialog) {
        AccountEditor(
            existing = editingAccount,
            onDismiss = { showAccountDialog = false },
            onSave = { name, institution, type, currency, balanceMinor ->
                val old = editingAccount
                scope.launch {
                    dao.saveAccount(FinancialAccount(
                        id = old?.id ?: java.util.UUID.randomUUID().toString(),
                        name = name, institution = institution, type = type,
                        currency = currency, balanceMinor = balanceMinor
                    ))
                }
                showAccountDialog = false
            }
        )
    }

    if (showHoldingDialog) {
        HoldingEditor(
            existing = editingHolding,
            accounts = accounts.filter { it.type == "INVESTMENT" },
            onDismiss = { showHoldingDialog = false },
            onSave = { accountId, assetType, name, symbol, quantity, currency, costBasisMinor, currentValueMinor ->
                val old = editingHolding
                scope.launch {
                    dao.saveHolding(AssetHolding(
                        id = old?.id ?: java.util.UUID.randomUUID().toString(),
                        accountId = accountId, assetType = assetType, name = name,
                        symbol = symbol, quantity = quantity, currency = currency,
                        costBasisMinor = costBasisMinor, currentValueMinor = currentValueMinor
                    ))
                }
                showHoldingDialog = false
            }
        )
    }

    if (dialogMessage != null) {
        AlertDialog(
            onDismissRequest = { dialogMessage = null },
            title = { Text("Import / export") },
            text = { Text(dialogMessage.orEmpty()) },
            confirmButton = { TextButton(onClick = { dialogMessage = null }) { Text("OK") } }
        )
    }

    if (showTransactionDialog) {
        TransactionEditor(
            existing = editingTransaction,
            categories = categories.map { it.name },
            accounts = accounts,
            onDismiss = { showTransactionDialog = false },
            onSave = { merchant, amountMinor, category, kind, remember, sourceAccountId, targetAccountId, direction, statusChoice, occurredAt ->
                scope.launch {
                    dao.insertCategory(Category(category))
                    val status = if (statusChoice == "Automatic") when (kind) { "TRANSFER", "CARD_PAYMENT", "UNKNOWN" -> "REVIEW"; "HOLD" -> "PENDING"; else -> "POSTED" } else statusChoice
                    val normalizedMerchant = merchant.trim()
                    val current = editingTransaction
                    val sourceAccount = accounts.firstOrNull { it.id == sourceAccountId }
                    val targetAccount = accounts.firstOrNull { it.id == targetAccountId }
                    if (current == null) {
                        val timestamp = System.currentTimeMillis()
                        val fingerprint = MessageDigest.getInstance("SHA-256")
                            .digest(("manual|" + timestamp + "|" + normalizedMerchant + "|" + amountMinor).toByteArray())
                            .joinToString("") { "%02x".format(it) }
                        dao.insert(
                            Transaction(
                                sourceAccount = sourceAccount?.name ?: "Unassigned",
                                accountId = sourceAccount?.id,
                                merchant = normalizedMerchant,
                                amountMinor = amountMinor,
                                occurredAt = occurredAt,
                                rawText = "Manually added",
                                status = status,
                                kind = kind,
                                category = category,
                                externalFingerprint = fingerprint,
                                userConfirmed = true,
                                direction = direction
                            )
                        ).let { newId ->
                            if (kind in setOf("TRANSFER", "CARD_PAYMENT") && sourceAccount != null && targetAccount != null && sourceAccount.id != targetAccount.id) {
                                val groupId = java.util.UUID.randomUUID().toString()
                                val counterpartId = dao.insert(Transaction(
                                    sourceAccount = targetAccount.name,
                                    accountId = targetAccount.id,
                                    merchant = normalizedMerchant,
                                    amountMinor = amountMinor,
                                    currency = sourceAccount.currency,
                                    occurredAt = occurredAt,
                                    rawText = "Paired manually with transaction #$newId",
                                    status = "POSTED",
                                    kind = kind,
                                    category = category,
                                    externalFingerprint = "manual-pair-" + groupId + "-in",
                                    userConfirmed = true,
                                    direction = "INFLOW"
                                ))
                                dao.linkTransferSide(newId, groupId, counterpartId)
                                dao.linkTransferSide(counterpartId, groupId, newId)
                            }
                        }
                    } else {
                        dao.updateTransactionDetails(current.id, normalizedMerchant, amountMinor, kind, status, category, direction, occurredAt, sourceAccount?.id, sourceAccount?.name ?: "Unassigned")
                    }
                    if (remember) {
                        dao.saveMerchantRule(MerchantRule(CategoryEngine.normalize(normalizedMerchant), category))
                    }
                }
                showTransactionDialog = false
            },
            onDelete = editingTransaction?.let { tx ->
                {
                    scope.launch { dao.deleteTransaction(tx.id) }
                    showTransactionDialog = false
                }
            }
        )
    }

    if (showBulkCategoryDialog) {
        var applyCategory by remember { mutableStateOf(false) }
        var bulkCategory by remember { mutableStateOf(categories.firstOrNull()?.name ?: "Other") }
        var applyKind by remember { mutableStateOf(false) }
        var bulkKind by remember { mutableStateOf("PURCHASE") }
        var applyAccount by remember { mutableStateOf(false) }
        var selectedAccountId by remember { mutableStateOf<String?>(accounts.firstOrNull()?.id) }
        var applyDirection by remember { mutableStateOf(false) }
        var directionChoice by remember { mutableStateOf("OUTFLOW") }
        var applyStatus by remember { mutableStateOf(false) }
        var statusChoice by remember { mutableStateOf("REVIEW") }
        var applyDate by remember { mutableStateOf(false) }
        var bulkDateText by remember { mutableStateOf(SimpleDateFormat("yyyy-MM-dd", Locale.CANADA).format(Date())) }
        var bulkMenu by remember { mutableStateOf(false) }
        var bulkKindMenu by remember { mutableStateOf(false) }
        var bulkAccountMenu by remember { mutableStateOf(false) }
        var bulkDirectionMenu by remember { mutableStateOf(false) }
        var bulkStatusMenu by remember { mutableStateOf(false) }
        val parsedBulkDate = runCatching {
            SimpleDateFormat("yyyy-MM-dd", Locale.CANADA).apply { isLenient = false }.parse(bulkDateText.trim())?.time
        }.getOrNull()
        val hasBulkChanges = applyCategory || applyKind || applyAccount || applyDirection || applyStatus || applyDate
        AlertDialog(
            onDismissRequest = { showBulkCategoryDialog = false },
            title = { Text("Update matching transactions") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text("Select only the fields you want to change. Every unchecked field stays exactly as it is for each transaction.")
                    Text(matchingTransactions.size.toString() + " matching transactions", color = Color(0xFF5EEAD4), fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = applyCategory, onCheckedChange = { applyCategory = it })
                        Text("Change category")
                    }
                    if (applyCategory) {
                        Box {
                            OutlinedButton(onClick = { bulkMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Category: " + bulkCategory) }
                            DropdownMenu(expanded = bulkMenu, onDismissRequest = { bulkMenu = false }) {
                                categories.forEach { option -> DropdownMenuItem(text = { Text(option.name) }, onClick = { bulkCategory = option.name; bulkMenu = false }) }
                            }
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = applyKind, onCheckedChange = { applyKind = it })
                        Text("Change transaction type")
                    }
                    if (applyKind) {
                        Box {
                            OutlinedButton(onClick = { bulkKindMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Type: " + bulkKind.replace("_", " ")) }
                            DropdownMenu(expanded = bulkKindMenu, onDismissRequest = { bulkKindMenu = false }) {
                                listOf("PURCHASE", "INCOME", "REFUND", "FEE", "TRANSFER", "CARD_PAYMENT", "HOLD", "UNKNOWN").forEach { option ->
                                    DropdownMenuItem(text = { Text(option.replace("_", " ")) }, onClick = { bulkKind = option; bulkKindMenu = false })
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = applyAccount, onCheckedChange = { applyAccount = it })
                        Text("Change account")
                    }
                    if (applyAccount) {
                        Box {
                            OutlinedButton(onClick = { bulkAccountMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Account: " + (accounts.firstOrNull { it.id == selectedAccountId }?.name ?: "Unassigned"))
                            }
                            DropdownMenu(expanded = bulkAccountMenu, onDismissRequest = { bulkAccountMenu = false }) {
                                accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { selectedAccountId = a.id; bulkAccountMenu = false }) }
                                DropdownMenuItem(text = { Text("Unassigned") }, onClick = { selectedAccountId = null; bulkAccountMenu = false })
                            }
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = applyDirection, onCheckedChange = { applyDirection = it })
                        Text("Change money direction")
                    }
                    if (applyDirection) {
                        Box {
                            OutlinedButton(onClick = { bulkDirectionMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Direction: " + directionChoice) }
                            DropdownMenu(expanded = bulkDirectionMenu, onDismissRequest = { bulkDirectionMenu = false }) {
                                listOf("OUTFLOW", "INFLOW").forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { directionChoice = option; bulkDirectionMenu = false }) }
                            }
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = applyStatus, onCheckedChange = { applyStatus = it })
                        Text("Change status")
                    }
                    if (applyStatus) {
                        Box {
                            OutlinedButton(onClick = { bulkStatusMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Status: " + statusChoice) }
                            DropdownMenu(expanded = bulkStatusMenu, onDismissRequest = { bulkStatusMenu = false }) {
                                listOf("POSTED", "PENDING", "REVIEW").forEach { option -> DropdownMenuItem(text = { Text(option) }, onClick = { statusChoice = option; bulkStatusMenu = false }) }
                            }
                        }
                    }
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = applyDate, onCheckedChange = { applyDate = it })
                        Text("Change date")
                    }
                    if (applyDate) {
                        OutlinedTextField(
                            value = bulkDateText,
                            onValueChange = { bulkDateText = it },
                            label = { Text("New date (yyyy-MM-dd)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            isError = parsedBulkDate == null
                        )
                    }
                    Divider(color = Color.White.copy(alpha = .08f))
                    TextButton(
                        onClick = {
                            bulkDeleteIds = matchingTransactions.map { it.id }
                            showBulkCategoryDialog = false
                            showBulkDeleteConfirm = true
                        },
                        enabled = matchingTransactions.isNotEmpty(),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("DELETE ALL " + matchingTransactions.size + " MATCHING TRANSACTIONS") }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = hasBulkChanges && (!applyDate || parsedBulkDate != null) && matchingTransactions.isNotEmpty(),
                    onClick = {
                        val ids = matchingTransactions.map { it.id }
                        val targetAccount = accounts.firstOrNull { it.id == selectedAccountId }
                        val newAccountName = targetAccount?.name ?: "Unassigned"
                        scope.launch {
                            if (applyCategory) dao.insertCategory(Category(bulkCategory))
                            dao.bulkUpdateSelectedFields(
                                ids = ids,
                                applyCategory = applyCategory,
                                category = bulkCategory,
                                applyKind = applyKind,
                                kind = bulkKind,
                                applyStatus = applyStatus,
                                status = statusChoice,
                                applyDirection = applyDirection,
                                direction = directionChoice,
                                applyAccount = applyAccount,
                                accountId = selectedAccountId,
                                sourceAccount = newAccountName,
                                applyDate = applyDate,
                                occurredAt = parsedBulkDate ?: 0L
                            )
                        }
                        showBulkCategoryDialog = false
                    }
                ) { Text("Update selected fields") }
            },
            dismissButton = { TextButton(onClick = { showBulkCategoryDialog = false }) { Text("Cancel") } }
        )
    }

    if (showBulkDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBulkDeleteConfirm = false; bulkDeleteIds = emptyList() },
            title = { Text("Delete matching transactions?") },
            text = {
                Text("This will permanently delete " + bulkDeleteIds.size + " transaction(s). This cannot be undone.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val ids = bulkDeleteIds
                        showBulkDeleteConfirm = false
                        bulkDeleteIds = emptyList()
                        if (ids.isNotEmpty()) scope.launch {
                            dao.deleteTransactions(ids)
                            dialogMessage = "Deleted " + ids.size + " transaction(s)."
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete permanently") }
            },
            dismissButton = {
                TextButton(onClick = { showBulkDeleteConfirm = false; bulkDeleteIds = emptyList() }) { Text("Cancel") }
            }
        )
    }

    if (showBulkRenameDialog) {
        var findText by remember { mutableStateOf("") }
        var replaceText by remember { mutableStateOf("") }
        val searchValue = findText.trim()
        val renameMatches = if (searchValue.isBlank()) emptyList() else
            transactions.filter { it.merchant.contains(searchValue, ignoreCase = true) }
        AlertDialog(
            onDismissRequest = { showBulkRenameDialog = false },
            title = { Text("Bulk find & replace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Find text in transaction names and replace every occurrence across your transaction history. Matching is case-insensitive.")
                    OutlinedTextField(
                        value = findText,
                        onValueChange = { findText = it },
                        label = { Text("Find (e.g. CIBC Master)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = replaceText,
                        onValueChange = { replaceText = it },
                        label = { Text("Replace with") },
                        singleLine = true
                    )
                    Text(
                        renameMatches.size.toString() + " matching transactions will be updated.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text("Only transaction names are changed. Amounts, dates, categories, accounts and original notification text stay untouched.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = searchValue.isNotBlank() && replaceText != searchValue && renameMatches.isNotEmpty(),
                    onClick = {
                        val oldValue = searchValue
                        val newValue = replaceText
                        val rowsToRename = renameMatches
                        scope.launch {
                            rowsToRename.forEach { tx ->
                                val renamed = tx.merchant.replace(oldValue, newValue, ignoreCase = true)
                                if (renamed != tx.merchant) dao.updateMerchant(tx.id, renamed)
                            }
                            dialogMessage = "Bulk rename complete. Updated " + rowsToRename.size + " transaction(s)."
                        }
                        showBulkRenameDialog = false
                    }
                ) { Text("Replace all") }
            },
            dismissButton = {
                TextButton(onClick = { showBulkRenameDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showCategoryDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCategoryDialog = false },
            title = { Text("Add category") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Category name") }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    val cleaned = name.trim()
                    if (cleaned.isNotEmpty()) scope.launch { dao.insertCategory(Category(cleaned)) }
                    showCategoryDialog = false
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { showCategoryDialog = false }) { Text("Cancel") } }
        )
    }

    if (showManageCategoryDialog) {
        CategoryManagementDialog(
            categories = categories,
            transactionCounts = transactions.groupingBy { it.category }.eachCount(),
            onRename = { source, target ->
                scope.launch {
                    dao.renameCategory(source, target)
                    dialogMessage = "Category renamed. Transactions and merchant rules were moved."
                }
            },
            onMoveDelete = { sources, target ->
                scope.launch {
                    dao.moveAndDeleteCategories(sources, target)
                    dialogMessage = "Deleted ${sources.size} category/categories. Transactions and merchant rules were reassigned to $target."
                }
            },
            onDismiss = { showManageCategoryDialog = false }
        )
    }

    if (showMonthlyBudgetDialog) {
        var budgetText by remember(monthlyBudgetMinor) { mutableStateOf((monthlyBudgetMinor / 100.0).toString()) }
        AlertDialog(
            onDismissRequest = { showMonthlyBudgetDialog = false },
            title = { Text("Monthly spending limit") },
            text = {
                OutlinedTextField(
                    value = budgetText,
                    onValueChange = { budgetText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                    label = { Text("Total monthly budget (CAD)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val amount = budgetText.toDoubleOrNull()
                    if (amount != null && amount >= 0.0) {
                        monthlyBudgetMinor = (amount * 100.0).toLong()
                        settingsPrefs.edit().putLong("monthly_budget_minor", monthlyBudgetMinor).apply()
                        showMonthlyBudgetDialog = false
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showMonthlyBudgetDialog = false }) { Text("Cancel") } }
        )
    }

    if (showExchangeRateDialog) {
        AlertDialog(
            onDismissRequest = { showExchangeRateDialog = false },
            title = { Text("USD to CAD exchange rate") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = usdToCadText,
                        onValueChange = { usdToCadText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                        label = { Text("1 USD = ? CAD") },
                        singleLine = true
                    )
                    Text("Enter the rate you want used for your USD balances and investments. This is a manual rate, not a live market quote.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val rate = usdToCadText.trim().replace(",", ".").toDoubleOrNull()
                    if (rate != null && rate > 0.0) {
                        settingsPrefs.edit().putString("usd_to_cad_rate", rate.toString()).apply()
                        usdToCadText = rate.toString()
                        showExchangeRateDialog = false
                    } else if (usdToCadText.isBlank()) {
                        settingsPrefs.edit().remove("usd_to_cad_rate").apply()
                        showExchangeRateDialog = false
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showExchangeRateDialog = false }) { Text("Cancel") } }
        )
    }

    budgetCategory?.let { selected ->
        var budgetText by remember(selected.name) {
            mutableStateOf(if (selected.monthlyBudgetMinor > 0) (selected.monthlyBudgetMinor / 100.0).toString() else "")
        }
        AlertDialog(
            onDismissRequest = { budgetCategory = null },
            title = { Text(selected.name + " budget") },
            text = {
                OutlinedTextField(
                    value = budgetText,
                    onValueChange = { budgetText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                    label = { Text("Monthly budget (CAD)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val amount = budgetText.toDoubleOrNull() ?: 0.0
                    scope.launch { dao.updateCategoryBudget(selected.name, (amount.coerceAtLeast(0.0) * 100).toLong()) }
                    budgetCategory = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { budgetCategory = null }) { Text("Cancel") } }
        )
    }
}



@Composable
private fun CategoryManagementDialog(
    categories: List<Category>,
    transactionCounts: Map<String, Int>,
    onRename: (String, String) -> Unit,
    onMoveDelete: (List<String>, String) -> Unit,
    onDismiss: () -> Unit
) {
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var target by remember { mutableStateOf("Uncategorized") }
    var targetMenu by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var confirmMove by remember { mutableStateOf(false) }
    val selectedNames = categories.map { it.name }.filter { it in selected && !it.equals("Uncategorized", ignoreCase = true) }
    val targetOptions = (listOf("Uncategorized") + categories.map { it.name }).distinct()
        .filterNot { candidate -> selectedNames.any { it.equals(candidate, ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Manage categories") },
        text = {
            Column(
                Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text("Select one or more categories. Moving/deleting reassigns their transactions and merchant rules, so history is preserved.", color = Color(0xFF92979D), fontSize = 11.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { selected = categories.map { it.name }.filterNot { it.equals("Uncategorized", ignoreCase = true) }.toSet() }) { Text("Select all") }
                    TextButton(onClick = { selected = emptySet() }) { Text("Clear") }
                }
                categories.forEach { category ->
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !category.name.equals("Uncategorized", ignoreCase = true)) {
                            selected = if (category.name in selected) selected - category.name else selected + category.name
                        }.padding(vertical = 3.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = category.name in selected || category.name.equals("Uncategorized", ignoreCase = true),
                            enabled = !category.name.equals("Uncategorized", ignoreCase = true),
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + category.name else selected - category.name
                            }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(category.name, color = Color(0xFFF2F4F3), fontSize = 13.sp)
                            Text("${transactionCounts[category.name] ?: 0} transactions", color = Color(0xFF92979D), fontSize = 10.sp)
                        }
                        if (category.monthlyBudgetMinor > 0L) {
                            Text(moneyForCurrency(category.monthlyBudgetMinor, "CAD") + "/mo", color = Color(0xFF5EEAD4), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                HorizontalDivider(color = Color.White.copy(alpha = .08f))
                if (selectedNames.size == 1) {
                    Text("RENAME CATEGORY", color = Color(0xFF5EEAD4), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("New category name") },
                        singleLine = true
                    )
                    TextButton(
                        onClick = {
                            val newName = renameText.trim()
                            if (newName.isNotBlank()) {
                                onRename(selectedNames.first(), newName)
                                onDismiss()
                            }
                        },
                        enabled = renameText.isNotBlank() && !renameText.trim().equals(selectedNames.first(), ignoreCase = true)
                    ) { Text("Rename selected category") }
                }
                Text("MERGE / DELETE SELECTED", color = Color(0xFF5EEAD4), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
                Box {
                    OutlinedButton(onClick = { targetMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Reassign to: $target", maxLines = 1)
                    }
                    DropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                        targetOptions.forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { target = option; targetMenu = false })
                        }
                    }
                }
                Text("This removes the selected category labels after moving their transactions and merchant rules to the destination. Uncategorized is kept as a safe destination. Select all to remove every other category.", color = Color(0xFF92979D), fontSize = 10.sp)
                Button(
                    onClick = { confirmMove = true },
                    enabled = selectedNames.isNotEmpty() && targetOptions.isNotEmpty() && selectedNames.none { it.equals(target, ignoreCase = true) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Move & delete ${selectedNames.size} selected") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
    if (confirmMove) {
        AlertDialog(
            onDismissRequest = { confirmMove = false },
            title = { Text("Confirm category deletion") },
            text = { Text("Delete ${selectedNames.size} selected category/categories and move all their transactions and merchant rules to $target? This cannot be undone except by restoring a backup.") },
            confirmButton = {
                TextButton(onClick = {
                    onMoveDelete(selectedNames, target)
                    confirmMove = false
                    onDismiss()
                }) { Text("Move & delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmMove = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SettingsGroupLabel(label: String) {
    Text(label, color = Color(0xFF5EEAD4), fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
}

@Composable
private fun SettingsActionRow(title: String, description: String, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick), color = Color(0xFF14161A), shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .06f))) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = Color(0xFFF2F4F3), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(description, color = Color(0xFF8B9490), fontSize = 10.sp)
            }
            Text("›", color = Color(0xFF8B9490), fontSize = 22.sp)
        }
    }
}

@Composable
private fun TransactionCategoryIcon(category: String, kind: String) {
    val key = category.lowercase(Locale.ROOT)
    val icon = when {
        kind == "INCOME" -> Icons.Filled.AccountBalanceWallet
        kind == "TRANSFER" || kind == "CARD_PAYMENT" || kind == "REFUND" -> Icons.Filled.PieChart
        listOf("home", "rent", "mortgage", "utilities").any { key.contains(it) } -> Icons.Filled.Home
        listOf("bill", "phone", "internet", "subscription", "grocer", "food", "restaurant", "dining", "shopping", "clothing", "personal").any { key.contains(it) } -> Icons.Filled.ReceiptLong
        else -> Icons.Filled.PieChart
    }
    Icon(icon, contentDescription = category, tint = if (kind == "INCOME") Color(0xFF5EEAD4) else Color(0xFFC7CDCA), modifier = Modifier.size(21.dp))
}

@Composable
private fun SpendingTrendLine(values: List<Long>) {
    val maxValue = (values.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
    Canvas(Modifier.fillMaxWidth().height(112.dp)) {
        val pts = values.mapIndexed { i, v -> androidx.compose.ui.geometry.Offset(if (values.size <= 1) size.width / 2 else size.width * i / (values.size - 1).toFloat(), size.height - (v.toFloat() / maxValue * size.height * .78f) - size.height * .08f) }
        for (i in 1..3) { val y = size.height * i / 4f; drawLine(Color.White.copy(alpha = .07f), androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx()) }
        if (pts.size > 1) {
            val area = Path().apply { moveTo(pts.first().x, size.height); lineTo(pts.first().x, pts.first().y); pts.drop(1).forEach { lineTo(it.x, it.y) }; lineTo(pts.last().x, size.height); close() }
            drawPath(area, Color(0xFFB6F09C).copy(alpha = .07f), style = Fill)
            val line = Path().apply { moveTo(pts.first().x, pts.first().y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
            drawPath(line, Color(0xFFB6F09C), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            pts.forEach { drawCircle(Color(0xFFB6F09C), 3.dp.toPx(), it) }
        }
    }
}

@Composable
private fun TransactionEditor(
    existing: Transaction?,
    categories: List<String>,
    accounts: List<FinancialAccount>,
    onDismiss: () -> Unit,
    onSave: (String, Long, String, String, Boolean, String?, String?, String, String, Long) -> Unit,
    onDelete: (() -> Unit)?
) {
    var merchant by remember(existing?.id) { mutableStateOf(existing?.merchant.orEmpty()) }
    var amount by remember(existing?.id) { mutableStateOf(existing?.let { "%.2f".format(Locale.CANADA, it.amountMinor / 100.0) } ?: "") }
    var category by remember(existing?.id) { mutableStateOf(existing?.category ?: "Other") }
    var kind by remember(existing?.id) { mutableStateOf(existing?.kind ?: "PURCHASE") }
    var rememberRule by remember(existing?.id) { mutableStateOf(false) }
    var direction by remember(existing?.id) { mutableStateOf(existing?.direction ?: "OUTFLOW") }
    var statusChoice by remember(existing?.id) { mutableStateOf(existing?.status ?: "Automatic") }
    var occurredAtText by remember(existing?.id) { mutableStateOf(existing?.occurredAt?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it)) } ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) }
    var statusMenu by remember { mutableStateOf(false) }
    var accountId by remember(existing?.id, accounts) { mutableStateOf(existing?.accountId ?: accounts.firstOrNull()?.id) }
    var targetAccountId by remember(existing?.id, accounts) { mutableStateOf<String?>(null) }
    var accountMenu by remember { mutableStateOf(false) }
    var targetMenu by remember { mutableStateOf(false) }
    var categoryMenu by remember { mutableStateOf(false) }
    val kinds = listOf("PURCHASE", "INCOME", "REFUND", "FEE", "TRANSFER", "CARD_PAYMENT", "HOLD", "UNKNOWN")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add transaction" else "Edit transaction") },
        text = {
            Column(modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = merchant, onValueChange = { merchant = it }, label = { Text("Merchant / description") }, singleLine = true)
                Box {
                    OutlinedButton(onClick = { accountMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Account: " + (accounts.firstOrNull { it.id == accountId }?.name ?: "Unassigned"))
                    }
                    DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                        accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { accountId = a.id; accountMenu = false }) }
                        DropdownMenuItem(text = { Text("Unassigned") }, onClick = { accountId = null; accountMenu = false })
                    }
                }
                if (kind in setOf("TRANSFER", "CARD_PAYMENT")) {
                    Box {
                        OutlinedButton(onClick = { targetMenu = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Other account: " + (accounts.firstOrNull { it.id == targetAccountId }?.name ?: "Select when known"))
                        }
                        DropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                            accounts.filter { it.id != accountId && it.currency == accounts.firstOrNull { source -> source.id == accountId }?.currency }.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { targetAccountId = a.id; targetMenu = false }) }
                        }
                    }
                    Text("Choose the destination to create both linked account entries. Leave it unselected to keep this side in Review.", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(value = amount, onValueChange = { amount = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Amount (CAD)") }, singleLine = true)
                OutlinedTextField(value = occurredAtText, onValueChange = { occurredAtText = it }, label = { Text("Date (YYYY-MM-DD)") }, singleLine = true)
                Text("Money direction", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = direction == "OUTFLOW", onClick = { direction = "OUTFLOW" }, label = { Text("Money out") })
                    FilterChip(selected = direction == "INFLOW", onClick = { direction = "INFLOW" }, label = { Text("Money in") })
                }
                Box {
                    OutlinedButton(onClick = { statusMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Status: " + statusChoice) }
                    DropdownMenu(expanded = statusMenu, onDismissRequest = { statusMenu = false }) {
                        listOf("Automatic", "POSTED", "PENDING", "REVIEW").forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { statusChoice = option; statusMenu = false })
                        }
                    }
                }
                Box {
                    OutlinedButton(onClick = { categoryMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Category: " + category)
                    }
                    DropdownMenu(expanded = categoryMenu, onDismissRequest = { categoryMenu = false }) {
                        (categories + category).distinct().forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { category = option; categoryMenu = false })
                        }
                    }
                }
                Text("Transaction type", style = MaterialTheme.typography.labelLarge)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    kinds.chunked(2).forEach { group ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            group.forEach { option ->
                                FilterChip(
                                    selected = kind == option,
                                    onClick = { kind = option },
                                    label = { Text(option.replace("_", " ")) }
                                )
                            }
                        }
                    }
                }
                Row {
                    Checkbox(checked = rememberRule, onCheckedChange = { rememberRule = it })
                    Text("Remember this merchant's category", modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val parsed = amount.toDoubleOrNull()
                val parsedDate = runCatching {
                    LocalDate.parse(occurredAtText).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.getOrNull()
                if (merchant.isNotBlank() && parsed != null && parsed > 0.0 && category.isNotBlank() && parsedDate != null) {
                    onSave(merchant, (parsed * 100.0).toLong(), category, kind, rememberRule, accountId, targetAccountId, direction, statusChoice, parsedDate)
                }
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

 
@Composable
private fun FilterDropdown(label: String, selected: String, options: List<String>, onSelected: (String) -> Unit) {
    var expanded by remember(label) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label: $selected")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.replace("_", " ")) },
                    onClick = { onSelected(option); expanded = false }
                )
            }
        }
    }
}

private fun parseFilterDate(value: String, endOfDay: Boolean): Long? {
    if (value.isBlank()) return null
    return try {
        val date = LocalDate.parse(value.trim())
        val zoned = if (endOfDay) date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).minusNanos(1)
            else date.atStartOfDay(ZoneId.systemDefault())
        zoned.toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}

@Composable
private fun AccountEditor(
    existing: FinancialAccount?,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, Long) -> Unit
) {
    val banks = listOf("Scotia", "TD", "CIBC", "RBC", "SBI", "HDFC", "Other")
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var institution by remember(existing?.id) { mutableStateOf(existing?.institution?.ifBlank { "Other" } ?: "Other") }
    var type by remember(existing?.id) { mutableStateOf(existing?.type ?: "CHEQUING") }
    var currency by remember(existing?.id) { mutableStateOf(existing?.currency ?: "CAD") }
    var balance by remember(existing?.id) { mutableStateOf(existing?.let { "%.2f".format(Locale.CANADA, it.balanceMinor / 100.0) } ?: "") }
    var bankMenu by remember { mutableStateOf(false) }
    var moreTypes by remember { mutableStateOf(false) }
    val parsed = balance.trim().replace(",", "").toDoubleOrNull()
    val brand = when (institution) {
        "Scotia" -> Color(0xFFE53935)
        "TD" -> Color(0xFF2E9B50)
        "CIBC" -> Color(0xFFC62828)
        "RBC", "SBI" -> Color(0xFF2874C8)
        "HDFC" -> Color(0xFF315A9B)
        else -> Color(0xFF56616B)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add account" else "Edit account") },
        text = {
            Column(Modifier.heightIn(max = 550.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("BANK OR FINANCIAL INSTITUTION", color = Color(0xFF92979D), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                Box {
                    Surface(Modifier.fillMaxWidth().clickable { bankMenu = true }, color = Color(0xFF171B20), shape = RoundedCornerShape(13.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .1f))) {
                        Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(color = brand, shape = RoundedCornerShape(9.dp)) {
                                Box(Modifier.size(36.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                    Text(institution.take(2).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(institution, color = Color(0xFFF2F4F3), fontWeight = FontWeight.SemiBold)
                                Text("Choose institution", color = Color(0xFF92979D), fontSize = 10.sp)
                            }
                            Text("⌄", color = Color(0xFF5EEAD4), fontSize = 20.sp)
                        }
                    }
                    DropdownMenu(expanded = bankMenu, onDismissRequest = { bankMenu = false }) {
                        banks.forEach { bank ->
                            DropdownMenuItem(text = { Text(bank) }, onClick = {
                                institution = bank
                                bankMenu = false
                                if (name.isBlank()) name = bank + " " + type.replace("_", " ").lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
                                if (bank == "SBI" || bank == "HDFC") currency = "INR"
                                else if (currency == "INR") currency = "CAD"
                            })
                        }
                    }
                }
                Text("ACCOUNT TYPE", color = Color(0xFF92979D), fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("CHEQUING", "SAVINGS", "CREDIT_CARD").forEach { option ->
                        val selected = type == option
                        Surface(Modifier.weight(1f).clickable { type = option }, color = if (selected) Color(0xFF17413B) else Color(0xFF171B20), shape = RoundedCornerShape(10.dp), border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) Color(0xFF5EEAD4) else Color.White.copy(alpha = .08f))) {
                            Box(Modifier.padding(vertical = 11.dp, horizontal = 2.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Text(option.replace("_", " "), color = if (selected) Color(0xFF5EEAD4) else Color(0xFFB6BFBB), fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                TextButton(onClick = { moreTypes = !moreTypes }, contentPadding = PaddingValues(0.dp)) { Text(if (moreTypes) "Hide other types" else "Other types: cash, investment, loan, mortgage") }
                if (moreTypes) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("CASH", "INVESTMENT", "LOAN", "MORTGAGE").forEach { option ->
                            Surface(Modifier.clickable { type = option }, color = if (type == option) Color(0xFF17413B) else Color(0xFF171B20), shape = RoundedCornerShape(9.dp)) {
                                Text(option, color = if (type == option) Color(0xFF5EEAD4) else Color(0xFFB6BFBB), fontSize = 9.sp, modifier = Modifier.padding(9.dp))
                            }
                        }
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Account name") }, singleLine = true)
                OutlinedTextField(value = currency, onValueChange = { currency = it.uppercase(Locale.ROOT).filter { ch -> ch.isLetter() }.take(3) }, modifier = Modifier.fillMaxWidth(), label = { Text("Currency code") }, singleLine = true)
                OutlinedTextField(value = balance, onValueChange = { balance = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, modifier = Modifier.fillMaxWidth(), label = { Text(if (type in setOf("CREDIT_CARD", "LOAN", "MORTGAGE")) "Amount owed" else "Current balance") }, singleLine = true)
                Text("Balances are entered manually. Enter liabilities as positive amounts owed.", color = Color(0xFF92979D), fontSize = 10.sp)
            }
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank() && currency.length == 3 && parsed != null && parsed >= 0.0) onSave(name.trim(), institution, type, currency, (parsed * 100.0).toLong()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun HoldingEditor(
    existing: AssetHolding?,
    accounts: List<FinancialAccount>,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String, String, Long, Long) -> Unit
) {
    var accountId by remember(existing?.id, accounts) { mutableStateOf(existing?.accountId ?: accounts.firstOrNull()?.id.orEmpty()) }
    var assetType by remember(existing?.id) { mutableStateOf(existing?.assetType ?: "ETF") }
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var symbol by remember(existing?.id) { mutableStateOf(existing?.symbol.orEmpty()) }
    var quantity by remember(existing?.id) { mutableStateOf(existing?.quantity ?: "1") }
    var currency by remember(existing?.id) { mutableStateOf(existing?.currency ?: "CAD") }
    var cost by remember(existing?.id) { mutableStateOf(existing?.let { "%.2f".format(Locale.CANADA, it.costBasisMinor / 100.0) } ?: "") }
    var value by remember(existing?.id) { mutableStateOf(existing?.let { "%.2f".format(Locale.CANADA, it.currentValueMinor / 100.0) } ?: "") }
    var accountMenu by remember { mutableStateOf(false) }
    var typeMenu by remember { mutableStateOf(false) }
    val costValue = cost.trim().replace(",", "").toDoubleOrNull()
    val currentValue = value.trim().replace(",", "").toDoubleOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add asset / investment" else "Edit asset / investment") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (accounts.isEmpty()) {
                    Text("Create an Investment account first. Its balance is the cash portion; holdings are recorded separately.", color = MaterialTheme.colorScheme.error)
                } else {
                    Box {
                        OutlinedButton(onClick = { accountMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Account: " + (accounts.firstOrNull { it.id == accountId }?.name ?: "Select")) }
                        DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { accountId = a.id; accountMenu = false }) }
                        }
                    }
                }
                Box {
                    OutlinedButton(onClick = { typeMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Asset type: " + assetType.replace("_", " ")) }
                    DropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
                        listOf("STOCK", "ETF", "MUTUAL_FUND", "GIC", "BOND", "GOLD", "OTHER").forEach {
                            DropdownMenuItem(text = { Text(it.replace("_", " ")) }, onClick = { assetType = it; typeMenu = false })
                        }
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(symbol, { symbol = it }, label = { Text("Ticker / identifier (optional)") }, singleLine = true)
                OutlinedTextField(quantity, { quantity = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Quantity") }, singleLine = true)
                OutlinedTextField(currency, { currency = it.uppercase(Locale.ROOT).filter { ch -> ch.isLetter() }.take(3) }, label = { Text("Currency code") }, singleLine = true)
                OutlinedTextField(cost, { cost = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, label = { Text("Total cost basis") }, singleLine = true)
                OutlinedTextField(value, { value = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, label = { Text("Current total value") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (accountId.isNotBlank() && name.isNotBlank() && quantity.toBigDecimalOrNull() != null &&
                    currency.length == 3 && costValue != null && currentValue != null && costValue >= 0 && currentValue >= 0) {
                    onSave(accountId, assetType, name.trim(), symbol.trim(), quantity, currency,
                        (costValue * 100).toLong(), (currentValue * 100).toLong())
                }
            }, enabled = accounts.isNotEmpty()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}


@Composable
private fun CsvColumnPicker(
    label: String,
    headers: List<String>,
    selectedIndex: Int?,
    onSelect: (Int?) -> Unit,
    allowNone: Boolean = false
) {
    var expanded by remember(headers, label) { mutableStateOf(false) }
    val selectedLabel = selectedIndex?.let { headers.getOrNull(it) } ?: if (allowNone) "Not mapped" else "Select a column"
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label: $selectedLabel", maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (allowNone) {
                DropdownMenuItem(text = { Text("Not mapped") }, onClick = { onSelect(null); expanded = false })
            }
            headers.forEachIndexed { index, header ->
                DropdownMenuItem(
                    text = { Text((index + 1).toString() + ". " + header) },
                    onClick = { onSelect(index); expanded = false }
                )
            }
        }
    }
}

private fun parseCsvPreviewAmount(value: String?): Double? {
    if (value.isNullOrBlank()) return null
    val cleaned = value.trim().replace("CAD", "", true).replace("USD", "", true)
        .replace("C$", "").replace("$", "").replace(",", "")
        .replace("(", "-").replace(")", "").trim()
    return cleaned.toDoubleOrNull()
}

private fun convertMinorToCad(amountMinor: Long, currency: String, usdToCadRate: Double?): Long? {
    return when (currency.uppercase(Locale.ROOT)) {
        "CAD" -> amountMinor
        "USD" -> usdToCadRate?.let { (amountMinor * it).toLong() }
        else -> null
    }
}

private fun moneyForCurrency(amountMinor: Long, currency: String): String {
    return try {
        NumberFormat.getCurrencyInstance(Locale.CANADA).apply {
            this.currency = java.util.Currency.getInstance(currency)
        }.format(amountMinor / 100.0)
    } catch (_: IllegalArgumentException) {
        currency + " " + "%.2f".format(Locale.CANADA, amountMinor / 100.0)
    }
}
