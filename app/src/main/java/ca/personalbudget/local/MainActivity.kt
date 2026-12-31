package ca.personalbudget.local

import android.content.Intent
import android.content.ComponentName
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.saveable.rememberSaveable
import ca.personalbudget.local.data.*
import java.time.YearMonth
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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
import ca.personalbudget.local.capture.CaptureSources
import ca.personalbudget.local.data.BackupStore
import ca.personalbudget.local.data.Category
import ca.personalbudget.local.data.CategoryEngine
import ca.personalbudget.local.data.CsvManager
import ca.personalbudget.local.data.Money
import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.data.StatementReconciliation
import ca.personalbudget.local.data.AccountLedger
import ca.personalbudget.local.data.BalanceEffect
import ca.personalbudget.local.data.ActivityEntries
import ca.personalbudget.local.data.TransferDismissal
import ca.personalbudget.local.data.BudgetAnalytics
import ca.personalbudget.local.reconcile.TransactionMatcher
import ca.personalbudget.local.reconcile.ImportReconciler
import ca.personalbudget.local.data.MerchantRule
import ca.personalbudget.local.data.Transaction
import ca.personalbudget.local.data.TransactionDao
import ca.personalbudget.local.reconcile.DuplicateDetector
import ca.personalbudget.local.data.FinancialAccount
import ca.personalbudget.local.data.AssetHolding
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
    private var requiresUnlock by mutableStateOf(false)
    private val securityPrefs by lazy { getSharedPreferences("wealth_settings", MODE_PRIVATE) }
    override fun onStop() {
        super.onStop()
        if (securityPrefs.getBoolean("app_lock",false)) requiresUnlock = true
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val viewModel = ViewModelProvider(this)[BudgetViewModel::class.java]
        requiresUnlock = securityPrefs.getBoolean("app_lock",false)
        if (requiresUnlock || securityPrefs.getBoolean("protect_screen",false)) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        UiPalette.select(securityPrefs.getString("ui_theme","MINT")?:"MINT")
        UiPalette.dense=securityPrefs.getBoolean("ui_dense",false)
        setContent {
            DisposableEffect(securityPrefs){
                val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener{prefs,key->
                    if(key=="ui_theme")UiPalette.select(prefs.getString(key,"MINT")?:"MINT")
                    if(key=="ui_dense")UiPalette.dense=prefs.getBoolean(key,false)
                }
                securityPrefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose{securityPrefs.unregisterOnSharedPreferenceChangeListener(listener)}
            }
            MaterialTheme(
                colorScheme = UiPalette.colors()
            ) {
                val credentialLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                    if (it.resultCode == android.app.Activity.RESULT_OK) requiresUnlock = false
                }
                var unlockMessage by remember { mutableStateOf("") }
                BudgetScreen(
                    viewModel = viewModel,
                    onNotificationAccess = {
                        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                )
                if (requiresUnlock) {
                    androidx.compose.ui.window.Dialog(onDismissRequest = {},
                        properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,usePlatformDefaultWidth=false,
                            securePolicy=androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
                        Surface(Modifier.fillMaxSize(), color=UiPalette.background) {
                            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement=Arrangement.Center,
                                horizontalAlignment=androidx.compose.ui.Alignment.CenterHorizontally) {
                                Text("Personal Budget locked",style=MaterialTheme.typography.headlineSmall)
                                Text(unlockMessage, color=MaterialTheme.colorScheme.error)
                                Button(onClick = {
                                    val manager = getSystemService(android.app.KeyguardManager::class.java)
                                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                                        runCatching {
                                            val prompt = android.hardware.biometrics.BiometricPrompt.Builder(this@MainActivity)
                                                .setTitle("Unlock Personal Budget")
                                                .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                                                    android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                                            prompt.authenticate(android.os.CancellationSignal(), mainExecutor,
                                                object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                                                    override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult) { requiresUnlock = false }
                                                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { unlockMessage = errString.toString() }
                                                })
                                        }.onFailure { unlockMessage = "Use your device screen lock to unlock."
                                            manager?.createConfirmDeviceCredentialIntent("Unlock Personal Budget","Confirm screen lock")?.let { credentialLauncher.launch(it) } }
                                    } else {
                                        val intent = manager?.createConfirmDeviceCredentialIntent("Unlock Personal Budget","Confirm screen lock")
                                        if (intent != null) credentialLauncher.launch(intent) else unlockMessage = "Device screen lock is unavailable."
                                    }
                                }) { Text("Unlock") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BudgetScreen(viewModel: BudgetViewModel, onNotificationAccess: () -> Unit) {
    val dao = viewModel.dao
    val data by viewModel.data.collectAsStateWithLifecycle()
    val operationBusy by viewModel.busy.collectAsStateWithLifecycle()
    var captureActionBusy by remember { mutableStateOf(false) }
    val operationMessage by viewModel.message.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable { mutableStateOf("Home") }
    var parentTab by rememberSaveable { mutableStateOf("Home") }
    val transactions = data.transactions
    val categories = data.categories
    val accounts = data.accounts
    val activeAccounts=accounts.filterNot{it.archived}
    val holdings = data.holdings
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
    var layouts by remember{mutableStateOf(ScreenLayouts.screens.associateWith{screen->
        ScreenLayouts.load(screen,ScreenLayouts.preferenceKey(screen)?.let{settingsPrefs.getString(it,null)})
    })}
    var compactLayouts by remember{mutableStateOf(ScreenLayouts.screens.filter(ScreenLayouts::supportsCompact).associateWith{screen->
        settingsPrefs.getBoolean(requireNotNull(ScreenLayouts.compactKey(screen)),true)
    })}
    fun compactFor(screen:String)=compactLayouts[screen]?:false
    var editingLayout by rememberSaveable{mutableStateOf<String?>(null)}
    var compactDetail by remember{mutableStateOf<Pair<String,String>?>(null)}
    fun layoutFor(screen:String)=ScreenLayouts.normalize(screen,layouts[screen]?:ScreenLayouts.defaults(screen),categories,data.planning.groupDefinitions)
    val homeCards=layoutFor("Home")
    DisposableEffect(settingsPrefs){
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs,prefKey ->
            ScreenLayouts.screens.firstOrNull{ScreenLayouts.preferenceKey(it)==prefKey}?.let{screen->
                layouts=layouts+(screen to ScreenLayouts.load(screen,prefs.getString(requireNotNull(prefKey),null)))
            }
            if(prefKey!=null)ScreenLayouts.screens.firstOrNull{ScreenLayouts.compactKey(it)==prefKey}?.let{screen->
                compactLayouts=compactLayouts+(screen to prefs.getBoolean(prefKey,true))
            }
        }
        settingsPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose{settingsPrefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }

    var showPortfolioHoldings by rememberSaveable { mutableStateOf(false) }
    var showPortfolioHistory by rememberSaveable { mutableStateOf(false) }

    var monthlyBudgetMinor by remember { mutableLongStateOf(settingsPrefs.getLong("monthly_budget_minor", 250000L)) }
    var usdToCadText by remember { mutableStateOf(settingsPrefs.getString("usd_to_cad_rate", "").orEmpty()) }
    var inrToCadText by remember { mutableStateOf(settingsPrefs.getString("inr_to_cad_rate", "").orEmpty()) }
    var showMonthlyBudgetDialog by remember { mutableStateOf(false) }
    var showExchangeRateDialog by remember { mutableStateOf(false) }
    var showHoldingDialog by remember { mutableStateOf(false) }
    var editingHolding by remember { mutableStateOf<AssetHolding?>(null) }
    var monthOffset by remember { mutableIntStateOf(0) }
    var dialogMessage by remember { mutableStateOf<String?>(null) }
    var restoreBackupUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var showBackupPassword by remember { mutableStateOf(false) }
    var backupPassword by remember { mutableStateOf("") }
    var restorePassword by remember { mutableStateOf("") }
    var hideWidget by remember { mutableStateOf(settingsPrefs.getBoolean("hide_widget_amounts",false)) }
    var appLock by remember { mutableStateOf(settingsPrefs.getBoolean("app_lock",false)) }
    var protectScreen by remember { mutableStateOf(settingsPrefs.getBoolean("protect_screen",false)) }
    var editingTransaction by remember { mutableStateOf<Transaction?>(null) }
    var newTransactionKind by remember { mutableStateOf("PURCHASE") }
    var showReconcilePicker by remember { mutableStateOf(false) }
    var showTransactionDialog by remember { mutableStateOf(false) }
    var detailsId by remember { mutableStateOf<Long?>(null) }
    var quickReviewId by remember { mutableStateOf<Long?>(null) }
    var reviewFromInbox by remember { mutableStateOf(false) }
    var showReviewInbox by remember { mutableStateOf(false) }
    var showGlobalSearch by remember { mutableStateOf(false) }
    var showCalendar by remember { mutableStateOf(false) }
    var showThemePicker by remember { mutableStateOf(false) }
    fun openReview(tx:Transaction,fromInbox:Boolean=false){reviewFromInbox=fromInbox;quickReviewId=tx.id;showReviewInbox=false}
    fun closeReview(){quickReviewId=null;if(reviewFromInbox)showReviewInbox=true;reviewFromInbox=false}

    var investmentTrackingId by remember { mutableStateOf<String?>(null) }
    var reconcileId by remember { mutableStateOf<String?>(null) }
    var deleteAccountId by remember{mutableStateOf<String?>(null)}
    var showSaveSearch by remember { mutableStateOf(false) }
    var showIntegrity by remember { mutableStateOf(false) }
    var showCaptureInbox by remember { mutableStateOf(false) }
    var showCaptureRules by remember { mutableStateOf(false) }
    var showGmailImport by remember { mutableStateOf(false) }
    var autoRecovery by remember { mutableStateOf(settingsPrefs.getBoolean("automatic_recovery",false)) }
    var budgetAlerts by remember { mutableStateOf(settingsPrefs.getBoolean("budget_limit_alerts",false)) }
    val budgetAlertsPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        budgetAlerts=granted;settingsPrefs.edit().putBoolean("budget_limit_alerts",granted).apply()
        ca.personalbudget.local.data.BudgetLimitAlerts.refresh(context,ca.personalbudget.local.data.BudgetDatabase.get(context))
    }
    var confirmRecovery by remember { mutableStateOf(false) }
    var usePreRestore by remember{mutableStateOf(false)}
    var recoveryStamp by remember {mutableLongStateOf(DeviceBackup.file(context).lastModified())}
    var showCategorySuggestions by remember { mutableStateOf(false) }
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
    var portfolioAccountId by remember { mutableStateOf<String?>(null) }
    var sortOrder by remember { mutableStateOf("Newest first") }
    var showBulkCategoryDialog by remember { mutableStateOf(false) }
    var bulkSelection by remember { mutableStateOf<Set<Long>?>(null) }
    var selectActivity by remember { mutableStateOf(false) }
    var selectedActivityIds by remember { mutableStateOf(setOf<Long>()) }
    var deletionRequest by remember { mutableStateOf<DeleteRequest?>(null) }
    var bulkApplyAccount by remember { mutableStateOf(false) }
    var bulkAccountId by remember { mutableStateOf<String?>(null) }
    var bulkDirection by remember { mutableStateOf("Keep existing") }
    var bulkStatus by remember { mutableStateOf("Automatic from type") }
    var showBulkRenameDialog by remember { mutableStateOf(false) }
    var showTransferMatchDialog by remember { mutableStateOf(false) }
    var transferDetailId by remember { mutableStateOf<Long?>(null) }
    var foreignLinkId by remember { mutableStateOf<Long?>(null) }
    var unlinkConfirmId by remember { mutableStateOf<Long?>(null) }
    var standaloneId by remember { mutableStateOf<Long?>(null) }
    var showDismissedMatches by remember { mutableStateOf(false) }
    var showDuplicateDialog by remember { mutableStateOf(false) }
    var showManualDuplicate by remember { mutableStateOf(false) }
    var manualDuplicateFrom by remember { mutableStateOf<Long?>(null) }
    var manualDuplicateTarget by remember { mutableStateOf<Long?>(null) }
    fun openManualDuplicate(from:Long?=null,target:Long?=null){
        manualDuplicateFrom=from;manualDuplicateTarget=target
        showManualDuplicate=true;showDuplicateDialog=false;showTransactionDialog=false
        detailsId=null;quickReviewId=null;reviewFromInbox=false;showReviewInbox=false
    }
    val capturePrefs = remember { context.getSharedPreferences("capture", android.content.Context.MODE_PRIVATE) }
    var selectedCapturePackages by remember { mutableStateOf(capturePrefs.getStringSet("allowed_packages", emptySet())?.toSet() ?: emptySet()) }
    var captureDiagnosticsVersion by remember { mutableIntStateOf(0) }
    DisposableEffect(capturePrefs) {
        val observer=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
            if(key=="last_event"||key=="last_event_at"||key=="listener_connected")captureDiagnosticsVersion++
        }
        capturePrefs.registerOnSharedPreferenceChangeListener(observer)
        onDispose{capturePrefs.unregisterOnSharedPreferenceChangeListener(observer)}
    }
    var showScreenPreview by remember { mutableStateOf(false) }
    var screenPreviewText by remember { mutableStateOf("") }
    val bankingApps = ca.personalbudget.local.capture.CaptureSources.options
    val listenerAccessGranted = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
        ?.split(":")
        ?.any { it == ComponentName(context, BankNotificationListener::class.java).flattenToString() } == true
    val lastCaptureEvent = remember(captureDiagnosticsVersion) { capturePrefs.getString("last_event", "No notification activity recorded yet") ?: "No notification activity recorded yet" }
    val lastCapturePackage = remember(captureDiagnosticsVersion) { capturePrefs.getString("last_package", "").orEmpty() }
    val lastCaptureAt = remember(captureDiagnosticsVersion) { capturePrefs.getLong("last_event_at", 0L) }
    val listenerConnected = remember(captureDiagnosticsVersion) { capturePrefs.getBoolean("listener_connected", false) }

    var showImportHistory by rememberSaveable { mutableStateOf(false) }
    var undoBatchId by remember { mutableStateOf<Long?>(null) }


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
    val usdToCadRate = usdToCadText.trim().replace(",", ".").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    val inrToCadRate = inrToCadText.trim().replace(",", ".").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    fun txCad(tx: Transaction): Long = Money.cad(tx.amountMinor, tx.currency, usdToCadRate, inrToCadRate) ?: 0L
    val selectedMonth=YearMonth.from(StatementDates.localDay(start))
    val splitParts=data.planning.splits
    val splitsById=remember(splitParts){splitParts.groupBy{it.transactionId}}
    val notesById=remember(data.planning.notes){data.planning.notes.associateBy{it.transactionId}}
    fun includesCategory(tx: Transaction, category: String): Boolean {
        val parts=splitsById[tx.id].orEmpty()
        return if(FinancePlanning.validSplits(tx,parts)) parts.any{it.category.equals(category,true)} else tx.category.equals(category,true)
    }
    val summary = remember(monthRows,usdToCadRate,inrToCadRate,splitParts,accounts) { BudgetAnalytics.summarize(monthRows,usdToCadRate,inrToCadRate,splitParts,accounts) }
    val cardSummary = remember(monthRows,accounts,usdToCadRate,inrToCadRate,splitParts) {
        BudgetAnalytics.summarize(FinancePlanning.cardRows(monthRows,accounts),usdToCadRate,inrToCadRate,splitParts)
    }
    val priorRows=remember(transactions,selectedMonth) { transactions.filter{YearMonth.from(StatementDates.localDay(it.occurredAt))==selectedMonth.minusMonths(1)} }
    val priorSummary=remember(priorRows,usdToCadRate,inrToCadRate,splitParts,accounts){BudgetAnalytics.summarize(priorRows,usdToCadRate,inrToCadRate,splitParts,accounts)}
    val chosenCardLimit=data.planning.plans.firstOrNull{it.month==selectedMonth.toString()}?.cardLimit?:monthlyBudgetMinor
    val unconvertedTransactions = summary.unconverted
    val householdMonthRows = remember(monthRows,accounts) { InvestmentTracking.householdRows(monthRows,accounts) }
    val weeklySpend = (0 until ((month.getActualMaximum(Calendar.DAY_OF_MONTH) + 6) / 7)).map { weekIndex ->
        val weekStart = Calendar.getInstance().apply { timeInMillis = start; add(Calendar.DAY_OF_MONTH, weekIndex * 7) }.timeInMillis
        val weekEnd = Calendar.getInstance().apply { timeInMillis = start; add(Calendar.DAY_OF_MONTH, (weekIndex + 1) * 7) }.timeInMillis
        householdMonthRows.filter { it.occurredAt >= weekStart && it.occurredAt < weekEnd && it.status == "POSTED" && (it.kind == "PURCHASE" || it.kind == "FEE") }.sumOf { txCad(it) }
    }
    val maxWeeklySpend = (weeklySpend.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val netSpentMinor = summary.expenses
    val incomeMinor = summary.income
    val netIncomeMinor = summary.savings
    val transactionById = remember(transactions) { transactions.associateBy { it.id } }
    val currentBalances = remember(accounts, transactions) {
        val byAccount = transactions.groupBy { it.accountId }
        accounts.associate { it.id to AccountLedger.balance(it, byAccount[it.id].orEmpty()) }
    }
    fun openTransaction(tx: Transaction) {
        if (ActivityEntries.counterpart(tx, transactionById) != null) transferDetailId = tx.id
        else { editingTransaction = tx; showTransactionDialog = true }
    }
    val convertedAccountAssets = accounts.filter { !it.isLiability }.sumOf { Money.cad(currentBalances.getValue(it.id), it.currency, usdToCadRate, inrToCadRate) ?: 0L }
    val convertedAccountLiabilities = accounts.filter { it.isLiability }.sumOf { Money.cad(currentBalances.getValue(it.id), it.currency, usdToCadRate, inrToCadRate) ?: 0L }
    val countedHoldings = remember(holdings,accounts) { InvestmentTracking.countedHoldings(holdings,accounts) }
    val aggregateInvestmentValue = accounts.filter { it.valueTracked }.sumOf { Money.cad(currentBalances.getValue(it.id),it.currency,usdToCadRate,inrToCadRate) ?: 0L }
    val convertedHoldingValue = countedHoldings.sumOf { Money.cad(it.currentValueMinor, it.currency, usdToCadRate,inrToCadRate) ?: 0L }
    val convertedHoldingCost = countedHoldings.sumOf { Money.cad(it.costBasisMinor, it.currency, usdToCadRate,inrToCadRate) ?: 0L }
    val portfolioGain = convertedHoldingValue - convertedHoldingCost
    val portfolioReturnPercent = if (convertedHoldingCost > 0L) portfolioGain.toDouble() / convertedHoldingCost * 100.0 else 0.0
    val allocationByType = countedHoldings.groupBy { it.assetType.replace("_", " ") }
        .mapValues { (_, rows) -> rows.sumOf { Money.cad(it.currentValueMinor, it.currency, usdToCadRate,inrToCadRate) ?: 0L } }
        .filterValues { it > 0L }.toList().sortedByDescending { it.second }
    val hasUnconvertedBalances = (accounts.map { it.currency } + countedHoldings.map { it.currency })
        .any { Money.cad(1,it,usdToCadRate,inrToCadRate) == null }
    val cadAssets = convertedAccountAssets + convertedHoldingValue
    val cadLiabilities = convertedAccountLiabilities
    val cadNetWorth = cadAssets - cadLiabilities
    val portfolioOverview = remember(accounts,holdings,currentBalances,transactions,usdToCadRate,inrToCadRate) {
        PortfolioPresentation.overview(accounts,holdings,currentBalances,transactions,usdToCadRate,inrToCadRate)
    }
    val spendingByAccount = remember(monthRows,accounts,usdToCadRate,inrToCadRate) {
        SpendingByAccount.summarize(monthRows,accounts,usdToCadRate,inrToCadRate)
    }
    val homeData = HomeCardData(selectedMonth,monthRows,householdMonthRows,data,summary,priorSummary,cardSummary,
        portfolioOverview,currentBalances,spendingByAccount,usdToCadRate,inrToCadRate,monthlyBudgetMinor)

    val budgetCategories = categories.filterNot { it.name == "Income" || it.name == "Transfers" }
    val minAmountMinor = Money.parse(minAmountText)
    val maxAmountMinor = Money.parse(maxAmountText)
    val fromMillis = parseFilterDate(dateFromText, false)
    val toMillis = parseFilterDate(dateToText, true)
    val hasSearchFilters = searchText.isNotBlank() || selectedCategory != null ||
        minAmountText.isNotBlank() || maxAmountText.isNotBlank() ||
        dateFromText.isNotBlank() || dateToText.isNotBlank() ||
        filterKind != "All types" || filterStatus != "All statuses" ||
        portfolioAccountId != null || filterAccount != "All accounts" || sortOrder != "Newest first"
    val matchingTransactions = transactions.filter { tx ->
        (searchText.isBlank() || tx.merchant.contains(searchText.trim(), ignoreCase = true) ||
            tx.rawText.contains(searchText.trim(), ignoreCase = true) ||
            tx.sourceAccount.contains(searchText.trim(), ignoreCase = true) ||
            notesById[tx.id]?.let { it.tags.contains(searchText.trim(),true) || it.note.contains(searchText.trim(),true) } == true) &&
            (selectedCategory == null || includesCategory(tx,selectedCategory!!)) &&
            (minAmountText.isBlank() || (minAmountMinor != null && tx.amountMinor >= minAmountMinor)) &&
            (maxAmountText.isBlank() || (maxAmountMinor != null && tx.amountMinor <= maxAmountMinor)) &&
            (dateFromText.isBlank() || (fromMillis != null && tx.occurredAt >= fromMillis)) &&
            (dateToText.isBlank() || (toMillis != null && tx.occurredAt <= toMillis)) &&
            (minAmountMinor == null || maxAmountMinor == null || minAmountMinor <= maxAmountMinor) &&
            (filterKind == "All types" || tx.kind == filterKind) &&
            (filterStatus == "All statuses" || tx.status == filterStatus) &&
            (if (portfolioAccountId != null) tx.accountId == portfolioAccountId else filterAccount == "All accounts" || tx.sourceAccount.equals(filterAccount, ignoreCase = true))
    }.let { rows ->
        when (sortOrder) {
            "Oldest first" -> rows.sortedBy { it.occurredAt }
            "Highest amount" -> rows.sortedByDescending { it.amountMinor }
            "Lowest amount" -> rows.sortedBy { it.amountMinor }
            else -> rows.sortedByDescending { it.occurredAt }
        }
    }
    val displayedTransactions = if (hasSearchFilters) matchingTransactions else monthRows
    val displayedActivity = remember(displayedTransactions, transactions) { ActivityEntries.group(displayedTransactions, transactions) }
    val selectableActivityIds=displayedActivity.filter{it.counterpart==null&&it.primary.transferGroupId==null&&it.primary.matchedTransactionId==null}.map{it.primary.id}.toSet()
    val selectedVisibleIds=selectedActivityIds.intersect(selectableActivityIds)
    LaunchedEffect(selectedTab,portfolioAccountId,selectedMonth){selectActivity=false;selectedActivityIds=emptySet()}
    LaunchedEffect(selectableActivityIds){selectedActivityIds=selectedActivityIds.intersect(selectableActivityIds)}
    fun toggleActivity(id:Long){if(id in selectableActivityIds)selectedActivityIds=if(id in selectedActivityIds)selectedActivityIds-id else selectedActivityIds+id}

    fun openAccountActivity(account: FinancialAccount) {
        searchText = ""; selectedCategory = null; minAmountText = ""; maxAmountText = ""; dateFromText = ""; dateToText = ""
        filterKind = "All types"; filterStatus = "All statuses"; sortOrder = "Newest first"
        portfolioAccountId = account.id; filterAccount = account.name; selectedTab = "Transactions"
    }
    val money = remember { NumberFormat.getCurrencyInstance(Locale.CANADA) }
    val monthName = remember(monthOffset) { SimpleDateFormat("MMMM yyyy", Locale.CANADA).format(month.time) }

    fun applyCsvProfile(profile: CsvManager.ImportMapping) {
        csvDateColumn=profile.dateColumn;csvDescriptionColumn=profile.descriptionColumn.takeIf { it >= 0 };csvAmountColumn=profile.amountColumn
        csvDebitColumn=profile.debitColumn;csvCreditColumn=profile.creditColumn;csvBalanceColumn=profile.balanceColumn
        csvCurrencyColumn=profile.currencyColumn;csvCategoryColumn=profile.categoryColumn;csvTypeColumn=profile.typeColumn
        csvPositiveDirection=profile.positiveAmountDirection;csvDateFormat=profile.dateFormat
    }
    var priceChanges by remember{mutableStateOf<List<HoldingPriceChange>>(emptyList())}
    val pricesLauncher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)scope.launch{runCatching{HoldingPrices.preview(CsvManager.readPreview(context,uri),holdings)}.onSuccess{priceChanges=it}.onFailure{dialogMessage=it.message}}
    }
    val reportLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        if(uri!=null)scope.launch{
            val limits=categories.associate{c->c.name to (data.planning.limits.firstOrNull{it.month==selectedMonth.toString()&&it.category==c.name}?.amount?:c.monthlyBudgetMinor)}
            runCatching{FinanceReport.export(context,uri,selectedMonth,summary,cardSummary,data.planning.plans.firstOrNull{it.month==selectedMonth.toString()},monthlyBudgetMinor,limits)}.onSuccess{dialogMessage="Monthly report exported."}.onFailure{dialogMessage=it.message}
        }
    }
    val pdfLauncher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->uri?.let{context.startActivity(Intent(context,ScreenshotImportActivity::class.java).setAction(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM,it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))}}
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingCsvUri = uri
            importAccountId = activeAccounts.firstOrNull()?.id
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
                        if (headers.any { it.equals("Account",true) } && headers.any { it.equals("Direction",true) }) importAccountId = null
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
                        csvTypeColumn = guess("type", "kind", "transaction type", "activity", "activity type", "action")
                        csvDateFormat = importAccountId?.let { settingsPrefs.getString("csv_date_"+it,"AUTO") } ?: "AUTO"
                        csvPositiveDirection = importAccountId?.let { settingsPrefs.getString("csv_direction_"+it,null) } ?: if (accounts.firstOrNull { it.id == importAccountId }?.type == "CREDIT_CARD") "OUTFLOW" else "INFLOW"
                        importAccountId?.let { CsvProfiles.load(settingsPrefs,it,headers)?.let(::applyCsvProfile) }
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
        val mapping = if (csvDateColumn != null && (csvDescriptionColumn != null || selectedImportAccount?.valueTracked == true) &&
            (csvAmountColumn != null || csvDebitColumn != null || csvCreditColumn != null))
            CsvManager.ImportMapping(csvDateColumn!!, csvDescriptionColumn ?: -1, csvAmountColumn,
                csvDebitColumn, csvCreditColumn, csvBalanceColumn, csvCurrencyColumn, csvCategoryColumn,
                csvTypeColumn, csvPositiveDirection, csvDateFormat)
            else null
        val validation = remember(preview, mapping, selectedImportAccount, accounts) {
            if (preview != null && mapping != null) CsvManager.validate(preview, mapping, selectedImportAccount, accounts) else null
        }
        val issues = validation?.invalidRows.orEmpty()
        val validRows = validation?.validRows.orEmpty()
        val validTransactions = validRows.mapNotNull { it.transaction }
        val invalidRows = issues.size
        var showProblemRows by remember(preview, mapping, selectedImportAccount?.id) { mutableStateOf(false) }
        var showStatementAudit by remember(preview,mapping,selectedImportAccount?.id){mutableStateOf(false)}
        val statementAudit=remember(validation,selectedImportAccount,transactions){
            if(selectedImportAccount!=null&&validation!=null)StatementReconciliation.compare(selectedImportAccount,validation.validRows,transactions)else null
        }
        var skipConfirmed by remember(preview, mapping, selectedImportAccount?.id, issues) { mutableStateOf(false) }
        val problemExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
            if (uri != null && preview != null) scope.launch {
                runCatching { CsvManager.exportProblemRows(context, uri, preview, issues) }
                    .onSuccess { dialogMessage = "Problem rows exported. Correct them in the CSV and import again." }
                    .onFailure { dialogMessage = "Export failed: " + (it.message ?: "Unknown error") }
            }
        }
        val previewDates = validTransactions.map { it.occurredAt }.sorted()
        val previewDateRange = if (previewDates.isNotEmpty()) StatementDates.localDay(previewDates.first()).toString() + " → " +
            StatementDates.localDay(previewDates.last()).toString() else "Date range unavailable"
        val potentialDuplicates = remember(validation, transactions) {
            val indexed = transactions.groupBy { Triple(it.currency.uppercase(Locale.ROOT), it.amountMinor, it.direction) }
            validTransactions.count { candidate ->
                indexed[Triple(candidate.currency.uppercase(Locale.ROOT), candidate.amountMinor, candidate.direction)].orEmpty()
                    .any { existing -> ImportReconciler.possible(existing, candidate) }
            }
        }
        val runningBalanceCurrencyMatches = selectedImportAccount != null && !selectedImportAccount.valueTracked && invalidRows == 0 &&
            validTransactions.all { it.currency.equals(selectedImportAccount.currency, ignoreCase = true) }
        val datedBalances = validRows.mapNotNull { row -> row.transaction?.occurredAt?.let { date ->
            Money.parse(cell(row.cells,csvBalanceColumn))?.let { date to it }
        } }
        val chronological = datedBalances.zipWithNext().all { (a,b) -> a.first <= b.first }
        val reverseChronological = datedBalances.zipWithNext().all { (a,b) -> a.first >= b.first }
        val balanceSnapshot = if (invalidRows == 0 && datedBalances.isNotEmpty() && (chronological || reverseChronological) &&
            !(chronological && reverseChronological && datedBalances.map { it.second }.distinct().size > 1))
            if (reverseChronological && !chronological) datedBalances.first() else datedBalances.last() else null
        val proposedRunningBalance = if (selectedImportAccount != null && !selectedImportAccount.isLiability &&
            runningBalanceCurrencyMatches) balanceSnapshot?.second else null
        val closingBalance = Money.parse(csvClosingBalanceText)
        val statementBalance=if(selectedImportAccount?.type=="CREDIT_CARD")closingBalance else proposedRunningBalance
        val statementAsOf=if(previewDates.isNotEmpty())StatementDates.endOfDay(
            if(selectedImportAccount?.type=="CREDIT_CARD")previewDates.last() else balanceSnapshot?.first?:previewDates.last()) else null
        val ledgerAtStatement=if(selectedImportAccount!=null&&statementAsOf!=null)
            StatementReconciliation.balanceAt(selectedImportAccount,transactions,statementAsOf)else null

        val canImport = preview != null && mapping != null && validRows.isNotEmpty() &&
            (invalidRows == 0 || skipConfirmed) && (importAccountId == null || selectedImportAccount != null) &&
            (invalidRows > 0 || selectedImportAccount?.type != "CREDIT_CARD" || csvClosingBalanceText.isBlank() || (closingBalance != null && closingBalance >= 0L))
        AlertDialog(
            onDismissRequest = { showImportAccountDialog = false; pendingCsvUri = null; csvPreview = null },
            title = { Text("Review CSV import") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 590.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(UiPalette.space(8,4))
                ) {
                    if (csvPreviewLoading) {
                        CircularProgressIndicator()
                        Text("Reading CSV file…")
                    } else if (preview == null) {
                        Text("Could not load the CSV preview.", color = MaterialTheme.colorScheme.error)
                    } else {
                        if (validation == null) {
                            Text("Choose the date, description and amount columns to validate the rows.", color = UiPalette.warning)
                        } else {
                            Card(colors = CardDefaults.cardColors(containerColor = UiPalette.raised)) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("${validRows.size} ready · $invalidRows need attention",
                                        color = if (invalidRows > 0) UiPalette.warning else UiPalette.accent,
                                        fontWeight = FontWeight.SemiBold)
                                    if (invalidRows > 0) {
                                        Text("Check the exact rows below, adjust the mappings, or explicitly skip them. Nothing is silently discarded.",
                                            style = MaterialTheme.typography.bodySmall)
                                        OutlinedButton(onClick = { showProblemRows = true }, modifier = Modifier.fillMaxWidth()) {
                                            Text("View $invalidRows problem rows")
                                        }
                                        if (validRows.isNotEmpty()) {
                                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                Checkbox(checked = skipConfirmed, onCheckedChange = { skipConfirmed = it })
                                                Text("Import ${validRows.size} valid rows and skip $invalidRows problem rows",
                                                    modifier = Modifier.clickable { skipConfirmed = !skipConfirmed })
                                            }
                                        } else Text("No valid rows yet. Correct the mappings or the CSV file.", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                        if (importAccountId != null && selectedImportAccount == null) {
                            Text("The selected account is unavailable. Choose another account.", color = MaterialTheme.colorScheme.error)
                        }
                        Text("1 · DESTINATION ACCOUNT", color = UiPalette.accent, fontWeight = FontWeight.SemiBold)
                        Text("Choose a destination account, or use the CSV Account column when present.")
                        Box {
                            OutlinedButton(onClick = { importAccountMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Account: " + (selectedImportAccount?.name ?: "From CSV / Unassigned"))
                            }
                            DropdownMenu(expanded = importAccountMenu, onDismissRequest = { importAccountMenu = false }) {
                                activeAccounts.forEach { account -> DropdownMenuItem(text = { Text(account.name) }, onClick = {
                                    importAccountId = account.id
                                    csvDateFormat=settingsPrefs.getString("csv_date_" + account.id,"AUTO") ?: "AUTO"
                                    csvPositiveDirection=settingsPrefs.getString("csv_direction_" + account.id, if(account.type=="CREDIT_CARD") "OUTFLOW" else "INFLOW") ?: "OUTFLOW"
                                    CsvProfiles.load(settingsPrefs,account.id,preview.headers)?.let(::applyCsvProfile)
                                    importAccountMenu = false
                                }) }
                                DropdownMenuItem(text = { Text("Use CSV account / Unassigned") }, onClick = { importAccountId = null; importAccountMenu = false })
                            }
                        }
                        Divider(color = UiPalette.outline.copy(alpha = .08f))
                        Text("2 · MAP CSV COLUMNS", color = UiPalette.accent, fontWeight = FontWeight.SemiBold)
                        selectedImportAccount?.let { selected ->
                            CsvProfiles.load(settingsPrefs,selected.id,preview.headers)?.let{profile->
                                TextButton(onClick={applyCsvProfile(profile)}){Text("Use saved mapping for this account")}
                            }
                            Text("Confirmed mappings are remembered for this account and matching CSV headers.",fontSize=11.sp,color=UiPalette.muted)
                        }
                        Text("Choose which columns contain each value. The import will not guess after you confirm these mappings.")
                        CsvColumnPicker("Date *", preview.headers, csvDateColumn, { csvDateColumn = it })
                        Box {
                            OutlinedButton(onClick = { csvDateFormatMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Date format: " + if (csvDateFormat == "AUTO") "Auto (detect statement format)" else csvDateFormat)
                            }
                            DropdownMenu(expanded = csvDateFormatMenu, onDismissRequest = { csvDateFormatMenu = false }) {
                                listOf("AUTO", "DD/MM/YYYY", "MM/DD/YYYY", "YYYY-MM-DD", "YYYYMMDD").forEach { option ->
                                    DropdownMenuItem(text = { Text(if (option == "AUTO") "Auto (detect statement format)" else option) }, onClick = { csvDateFormat = option; csvDateFormatMenu = false })
                                }
                            }
                        }
                        CsvColumnPicker(if (selectedImportAccount?.valueTracked == true) "Description / merchant (optional)" else "Description / merchant *", preview.headers, csvDescriptionColumn, { csvDescriptionColumn = it }, allowNone = selectedImportAccount?.valueTracked == true)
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
                        Divider(color = UiPalette.outline.copy(alpha = .08f))
                        Text("3 · IMPORT PREVIEW", color = UiPalette.accent, fontWeight = FontWeight.SemiBold)
                        Text("Rows found: " + rows.size + " · Valid: " + validRows.size + " · Needs attention: " + invalidRows)
                        if (validation != null) {
                            if (validation.ignoredRows.isNotEmpty()) {
                                Text("Excluded investment activity: ${validation.ignoredRows.size} rows (trades, dividends, fees and other internal activity).", color = UiPalette.accent)
                                validation.ignoredRows.take(3).forEach { row -> Text("Row ${row.number}: ${row.ignoredReason}", style = MaterialTheme.typography.bodySmall) }
                            }
                            Text("Potential duplicates: " + potentialDuplicates, style = MaterialTheme.typography.bodySmall)
                            Text("Date range of valid rows: " + previewDateRange, style = MaterialTheme.typography.bodySmall)
                            if (validation.effectiveFormat == null && csvDateFormat == "AUTO") {
                                Text("Numeric dates have an ambiguous or mixed order. Select DD/MM/YYYY or MM/DD/YYYY above.",
                                    color = UiPalette.warning, style = MaterialTheme.typography.bodySmall)
                            }
                            validTransactions.groupBy { it.currency }.forEach { (currency, entries) ->
                                Text("Money in: " + moneyForCurrency(entries.filter { it.direction == "INFLOW" }.sumOf { it.amountMinor }, currency) +
                                    " · Money out: " + moneyForCurrency(entries.filter { it.direction == "OUTFLOW" }.sumOf { it.amountMinor }, currency) + " $currency")
                            }
                            if (validRows.isNotEmpty()) {
                                Text("Sample valid rows", fontWeight = FontWeight.SemiBold)
                                validRows.take(5).forEach { row ->
                                    val tx = requireNotNull(row.transaction)
                                    Text("Row ${row.number} · ${cell(row.cells, csvDateColumn)} → ${StatementDates.localDay(tx.occurredAt)} · ${tx.merchant} · ${moneyForCurrency(tx.amountMinor, tx.currency)}",
                                        style = MaterialTheme.typography.bodySmall, color = UiPalette.secondary)
                                }
                            }
                            if (invalidRows > 0) TextButton(onClick = { showProblemRows = true }) { Text("Review all $invalidRows problem rows") }
                            if(statementAudit!=null){
                                val a=statementAudit
                                Text("Statement check: ${a.matched.size} matched · ${a.missing.size} not found · ${a.ambiguous.size} ambiguous",style=MaterialTheme.typography.bodySmall)
                                TextButton(onClick={showStatementAudit=true}){Text("Compare statement to account ledger")}
                            }
                        }
                        if (selectedImportAccount?.valueTracked == true) {
                            Text("Funding only: confirm cash deposits and withdrawals in Review. Stock trades are excluded. CSV cash balances cannot replace your total market value; update it under Portfolio.", color = UiPalette.accent, style = MaterialTheme.typography.bodySmall)
                        } else if (invalidRows > 0) {
                            Text("The account balance snapshot will not change when any rows are skipped.",
                                color = UiPalette.warning, style = MaterialTheme.typography.bodySmall)
                        } else if (selectedImportAccount != null && !selectedImportAccount.isLiability) {
                            if (csvBalanceColumn != null && runningBalanceCurrencyMatches) {
                                Text(
                                    if (proposedRunningBalance != null) "Proposed account balance: " + moneyForCurrency(proposedRunningBalance, selectedImportAccount.currency)
                                    else "No valid running balance found in the selected column.",
                                    color = UiPalette.accent
                                )
                                Text("The latest dated running balance can update your account snapshot, only if newer than the saved balance.", style = MaterialTheme.typography.bodySmall)
                            } else if (csvBalanceColumn != null && !runningBalanceCurrencyMatches) {
                                Text("CSV currency does not match this account. Its Portfolio balance will be left unchanged.", color = UiPalette.warning, style = MaterialTheme.typography.bodySmall)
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
                        if(statementBalance!=null&&selectedImportAccount!=null&&invalidRows==0){
                            if(ledgerAtStatement!=null){
                                Text("Statement vs calculated as-of balance: "+moneyForCurrency(statementBalance,selectedImportAccount.currency)+" / "+moneyForCurrency(ledgerAtStatement,selectedImportAccount.currency),style=MaterialTheme.typography.bodySmall)
                                Text("Difference: "+moneyForCurrency(statementBalance-ledgerAtStatement,selectedImportAccount.currency),color=if(statementBalance==ledgerAtStatement)UiPalette.accent else UiPalette.warning)
                            }else Text("Saved balance is newer than the statement, or account is value-tracked. Historical as-of balance cannot be verified.",style=MaterialTheme.typography.bodySmall)
                        }
                        Text("New rows go to Review; unambiguous internal transfers may be linked. Nothing is saved until you confirm.", color = UiPalette.warning, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canImport && !csvPreviewLoading && !operationBusy,
                    onClick = {
                        val approvedPreview = preview ?: return@TextButton
                        val account = selectedImportAccount
                        val approvedMapping = mapping ?: return@TextButton
                        val approvedSkipped = if (skipConfirmed) validation?.skippedNumbers.orEmpty() else emptySet()
                        if (account != null) { settingsPrefs.edit().putString("csv_date_"+account.id,csvDateFormat).putString("csv_direction_"+account.id,csvPositiveDirection).apply(); CsvProfiles.save(settingsPrefs,account.id,approvedPreview.headers,approvedMapping) }
                        showImportAccountDialog = false
                        pendingCsvUri = null
                        val snapshot = if (invalidRows > 0) null
                        else if (account != null && !account.isLiability && runningBalanceCurrencyMatches && balanceSnapshot != null)
                            StatementSnapshot(balanceSnapshot.second, StatementDates.endOfDay(balanceSnapshot.first))
                        else if (account?.type == "CREDIT_CARD" && closingBalance != null && previewDates.isNotEmpty())
                            StatementSnapshot(closingBalance, StatementDates.endOfDay(previewDates.last()))
                        else null
                        viewModel.importCsv(approvedPreview, account, approvedMapping, snapshot, approvedSkipped)
                        csvPreview = null
                    }
                ) { Text(if (invalidRows > 0) "Import ${validRows.size} valid rows" else "Import to Review") }
            },
            dismissButton = {
                TextButton(onClick = { showImportAccountDialog = false; pendingCsvUri = null; csvPreview = null }) { Text("Cancel") }
            }
        )
        if(showStatementAudit&&statementAudit!=null)StatementAuditDialog(statementAudit){showStatementAudit=false}
        if (showProblemRows && issues.isNotEmpty() && preview != null) {
            AlertDialog(
                onDismissRequest = { showProblemRows = false },
                title = { Text("$invalidRows rows need attention") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(UiPalette.space(10,6))) {
                        item {
                            Text("Record numbers include the header as row 1. Fix the mappings or correct the original file. You can also export just these rows.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        items(issues, key = { it.number }) { row ->
                            Card(colors = CardDefaults.cardColors(containerColor = UiPalette.raised)) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("CSV row ${row.number}", fontWeight = FontWeight.Bold, color = UiPalette.warning)
                                    row.issues.forEach { issue -> Text("• $issue", color = UiPalette.warning) }
                                    row.cells.forEachIndexed { index, value ->
                                        if (value.isNotBlank()) Text("${preview.headers.getOrNull(index) ?: "Column ${index + 1}"}: $value",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showProblemRows = false }) { Text("Back to import") } },
                dismissButton = { TextButton(onClick = { problemExport.launch("CSV-problem-rows.csv") }) { Text("Export rows") } }
            )
        }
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
        val secret = if (backupPassword.isBlank()) charArrayOf() else backupPassword.toCharArray()
        backupPassword = ""
        if (uri != null) scope.launch {
            try {
                BackupStore.export(context,uri,dao,secret)
                dialogMessage = "Backup exported. Keep it and its password somewhere safe."
            } catch (e: Exception) { dialogMessage = "Backup export failed: " + (e.message ?: "Unknown error") }
            finally { secret.fill('\u0000') }
        } else secret.fill('\u0000')
    }
    val backupImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { restorePassword = ""; restoreBackupUri = uri } }

    val detailScreen=selectedTab in listOf("Insights","Accounts","Category Detail","Bills & Subscriptions","Goals","Search & Filters")
    val activeLayout=if(selectedTab=="Transactions"&&portfolioAccountId!=null)ScreenLayouts.ACCOUNT_ACTIVITY else selectedTab
    val toolbarTitle=when {
        activeLayout==ScreenLayouts.ACCOUNT_ACTIVITY->accounts.firstOrNull{it.id==portfolioAccountId}?.name?:"Account activity"
        selectedTab=="Category Detail"->selectedCategory?:"Category detail"
        else->ScreenLayouts.label(selectedTab)
    }
    val reviewCount=transactions.count{it.status=="REVIEW"}
    val duplicateCount=transactions.count{it.status=="DUPLICATE_REVIEW"}
    val mergeCounts=remember(data.duplicateMerges){data.duplicateMerges.groupingBy{it.keeperId}.eachCount()}
    val autoMergeCount=data.duplicateMerges.count{it.automatic}
    fun openDuplicateScan(){
        scope.launch{
            runCatching{dao.recoverNotificationSources(viewModel.advancedDao.allCaptureAudit());dao.reconcileExistingExact()+dao.reconcileAutomaticDuplicates()}
                .onFailure{dialogMessage=it.message?:"Could not scan duplicates."}
            showDuplicateDialog=true
        }
    }
    val listState=key(selectedTab,portfolioAccountId,selectedCategory.takeIf{selectedTab=="Category Detail"}){rememberLazyListState()}
    val quickActions=listOf(
        ChromeAction("Add transaction"){editingTransaction=null;newTransactionKind="PURCHASE";showTransactionDialog=true},
        ChromeAction("Import bank CSV"){if(!operationBusy)importLauncher.launch(arrayOf("text/*","application/csv","application/vnd.ms-excel")) else dialogMessage="An import operation is in progress."},
        ChromeAction("Import bank PDF"){pdfLauncher.launch(arrayOf("application/pdf"))},
        ChromeAction("Import Gmail label"){showGmailImport=true},
        ChromeAction("Capture inbox"){showCaptureInbox=true},
        ChromeAction("Review inbox (${reviewCount+duplicateCount})"){showReviewInbox=true},
        ChromeAction("Calendar"){showCalendar=true},
        ChromeAction("Appearance & theme"){showThemePicker=true},
        ChromeAction(if(UiPalette.dense)"Comfortable display" else "Compact display"){UiPalette.dense=!UiPalette.dense;settingsPrefs.edit().putBoolean("ui_dense",UiPalette.dense).apply()},
        ChromeAction("Hide financial information"){UiPalette.privateView=true},
        ChromeAction("Add transfer"){editingTransaction=null;newTransactionKind="TRANSFER";showTransactionDialog=true},
        ChromeAction("Reconcile account"){showReconcilePicker=true},
        ChromeAction("Review transactions · filtered list"){
            portfolioAccountId=null;filterAccount="All accounts";selectedCategory=null;searchText=""
            minAmountText="";maxAmountText="";dateFromText="";dateToText="";filterKind="All types"
            filterStatus="REVIEW";sortOrder="Newest first";showAdvancedFilters=true;selectedTab="Transactions"
        },
        ChromeAction("Duplicates ($duplicateCount review · $autoMergeCount merged)"){selectedTab="Transactions";openDuplicateScan()},
        ChromeAction("Settings & backup"){selectedTab="Settings"}
    )
    Scaffold(
        topBar = {
            val back:(()->Unit)?=when {
                activeLayout==ScreenLayouts.ACCOUNT_ACTIVITY->{ {portfolioAccountId=null;filterAccount="All accounts";selectedTab="Portfolio"} }
                detailScreen->{ {selectedTab=parentTab} }
                else->null
            }
            FinanceToolbar(toolbarTitle,if(activeLayout==ScreenLayouts.ACCOUNT_ACTIVITY)"Account activity" else null,
                monthName.takeIf{selectedTab!="Settings"},monthOffset,selectedTab=="Budget",
                {monthOffset--},{if(selectedTab=="Budget"||monthOffset<0)monthOffset++},{monthOffset=0},
                {editingLayout=activeLayout},back,quickActions,{showGlobalSearch=true},{UiPalette.privateView=true},{showReviewInbox=true},reviewCount+duplicateCount)
        },
        bottomBar = {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 5.dp).windowInsetsPadding(WindowInsets.navigationBars),
                color = UiPalette.panel,
                shape = RoundedCornerShape(22.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f)),
                tonalElevation = 0.dp
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal=3.dp,vertical=4.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    FinanceDockItem("Home",selectedTab=="Home",Icons.Filled.Home){selectedTab="Home"}
                    FinanceDockItem("Activity",selectedTab=="Transactions"&&portfolioAccountId==null,Icons.Filled.ReceiptLong,reviewCount+duplicateCount){
                        if(portfolioAccountId!=null){portfolioAccountId=null;filterAccount="All accounts"};selectedTab="Transactions"
                    }
                    FinanceAddAction{editingTransaction=null;newTransactionKind="PURCHASE";showTransactionDialog=true}
                    FinanceDockItem("Budget",selectedTab=="Budget"||selectedTab=="Category Detail",Icons.Filled.PieChart){selectedTab="Budget"}
                    FinanceDockItem("Portfolio",selectedTab=="Portfolio"||activeLayout==ScreenLayouts.ACCOUNT_ACTIVITY,Icons.Filled.AccountBalanceWallet){selectedTab="Portfolio"}
                    FinanceDockItem("Settings",selectedTab=="Settings",Icons.Filled.Settings){selectedTab="Settings"}
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().background(UiPalette.background).padding(padding),contentAlignment=Alignment.TopCenter){
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max=920.dp).fillMaxWidth().fillMaxHeight().padding(horizontal = UiPalette.space(14,9)),
            verticalArrangement = Arrangement.spacedBy(UiPalette.space(12,6)),
            contentPadding = PaddingValues(top = UiPalette.space(10,5), bottom = 24.dp)
        ) {

            if (selectedTab == "Home") {
                ScreenLayouts.rows("Home",homeCards,compactFor("Home")).forEach { row ->
                    if(ScreenLayouts.isCompactRow("Home",row,compactFor("Home"))){
                        item(key="home-compact-"+row.joinToString("|")){CompactMetricPair("Home",row,homeData,onOpen={compactDetail="Home" to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key="Home"+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail="Home" to cardId}}
                        return@forEach
                    }
                    when(cardId) {
                        "net_worth" -> {
                item(key="home-net-worth") {
                    Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                        Column(Modifier.padding(UiPalette.space(20,14)), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("NET WORTH", color = UiPalette.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.7.sp)
                            Text(money.format(cadNetWorth / 100.0), color = UiPalette.text, fontSize = 40.sp, fontWeight = FontWeight.Light, fontFamily = FontFamily.Monospace, maxLines = 1)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("ASSETS", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(cadAssets / 100.0), color = UiPalette.secondary, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("LIABILITIES", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(cadLiabilities / 100.0), color = UiPalette.danger, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                            HorizontalDivider(color = UiPalette.outline.copy(alpha = .07f))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(if (usdToCadRate != null) "USD → CAD  ·  %.4f".format(Locale.CANADA, usdToCadRate) else "CAD balances only", color = UiPalette.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                TextButton(onClick = { showExchangeRateDialog = true }, contentPadding = PaddingValues(0.dp)) { Text("EXCHANGE RATE  ↗", color = UiPalette.accent, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = .8.sp) }
                            }
                            if (hasUnconvertedBalances) Text("Some currencies are excluded from this total.", color = UiPalette.warning, fontSize = 11.sp)
                        }
                    }
                }
                        }
                        "card_budget" -> {
                item(key="home-card-budget") {
                    val fraction = if (chosenCardLimit > 0) (cardSummary.expenses.toFloat() / chosenCardLimit).coerceIn(0f, 1f) else 0f
                    val sweep by androidx.compose.animation.core.animateFloatAsState(fraction, androidx.compose.animation.core.tween(250), label = "budget-ring")
                    Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                        Column(Modifier.padding(UiPalette.space(18,12)), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text("CREDIT-CARD SPENDING", color = UiPalette.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
                                Text(if (cardSummary.unconverted > 0) "$cardSummary.unconverted UNCONVERTED" else "POSTED", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
                            }
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                Box(Modifier.size(132.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                    Canvas(Modifier.fillMaxSize()) {
                                        drawArc(UiPalette.outline.copy(alpha = .08f), -90f, 360f, false, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
                                        drawArc(UiPalette.accent, -90f, 360f * sweep, false, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
                                    }
                                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text((if (chosenCardLimit > 0) (cardSummary.expenses.toDouble() / chosenCardLimit * 100).toInt() else 0).toString() + "%", color = UiPalette.text, fontSize = 24.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light)
                                        Text("USED", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    }
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiPalette.space(8,4))) {
                                    Text(money.format(cardSummary.expenses / 100.0), color = UiPalette.accent, fontSize = 25.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light, maxLines = 1)
                                    Text("OF  " + money.format(chosenCardLimit / 100.0) + "  LIMIT", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = .7.sp)
                                    val left = chosenCardLimit - cardSummary.expenses
                                    Text(if (left >= 0) money.format(left / 100.0) + " LEFT" else money.format(kotlin.math.abs(left) / 100.0) + " OVER", color = if (left >= 0) UiPalette.secondary else UiPalette.danger, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    TextButton(onClick = { selectedTab = "Budget" }, contentPadding = PaddingValues(0.dp)) { Text("EDIT LIMIT  ↗", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace) }
                                }
                            }
                            HorizontalDivider(color = UiPalette.outline.copy(alpha = .07f))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("INCOME", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(incomeMinor / 100.0), color = UiPalette.secondary, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("EXPENSES", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                    Text(money.format(netSpentMinor / 100.0), color = UiPalette.secondary, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("NET SAVINGS", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
                                    Text(money.format(netIncomeMinor / 100.0), color = if (netIncomeMinor >= 0) UiPalette.accent else UiPalette.danger, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
                        }
                        "weekly_trend" -> {
                item(key="home-weekly-trend") {
                    Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                        Column(Modifier.padding(UiPalette.space(18,12)), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text("SPENDING TREND", color = UiPalette.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp)
                                Text("WEEKLY", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
                            }
                            Text(money.format(weeklySpend.sum() / 100.0), color = UiPalette.text, fontSize = 22.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Light)
                            if (weeklySpend.any { it > 0L }) SpendingTrendLine(weeklySpend) else Text("Your trend appears when posted purchases are recorded.", color = UiPalette.muted, fontSize = 12.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { weeklySpend.indices.forEach { Text("W" + (it + 1), color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace) } }
                        }
                    }
                }
                        }
                        else -> item(key="home-"+cardId) {
                            ExtraHomeCard(cardId,homeData,::openTransaction,::openAccountActivity,
                                {selectedTab="Budget"},{selectedTab="Portfolio"})
                        }
                    }
                }
                if(homeCards.isEmpty())item { FinanceCard("Your dashboard is empty") {
                    Text("Choose the cards you want to see.",color=UiPalette.muted)
                    TextButton(onClick={editingLayout="Home"}){Text("Choose cards")}
                } }
                item {
                    Button(onClick = { editingTransaction = null; newTransactionKind="PURCHASE"; showTransactionDialog = true }, modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = UiPalette.accent, contentColor = UiPalette.onAccent)) {
                        Text("+  ADD TRANSACTION", fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (selectedTab == "Insights" || selectedTab == "Accounts" || selectedTab == "Category Detail" || selectedTab == "Bills & Subscriptions" || selectedTab == "Goals" || selectedTab == "Search & Filters") {
                when(selectedTab){
                "Insights" -> {
                val cards=layoutFor("Insights")
                ScreenLayouts.rows("Insights",cards,compactFor("Insights")).forEach{row->
                    if(ScreenLayouts.isCompactRow("Insights",row,compactFor("Insights"))){
                        item(key="Insights-compact-"+row.joinToString("|")){CompactMetricPair("Insights",row,homeData,onOpen={compactDetail="Insights" to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key="Insights"+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail="Insights" to cardId}}
                        return@forEach
                    }
                    when(cardId){
                    "spending" -> {
                    item(key="insights-spending-1") {
                        val grouped = summary.categories.filterValues { it > 0 }.toList().sortedByDescending { it.second }
                        Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(18.dp)) { Column(Modifier.padding(UiPalette.space(18,12)), verticalArrangement = Arrangement.spacedBy(UiPalette.space(10,6))) { Text("SPENDING BY CATEGORY", color = UiPalette.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace); if (grouped.isEmpty()) Text("No posted spending to analyze yet.", color = UiPalette.muted); grouped.take(8).forEach { Text(it.first + "     " + money.format(it.second / 100.0), color = UiPalette.secondary, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }; Text("Income  " + money.format(incomeMinor / 100.0), color = UiPalette.accent); Text("Net cash flow  " + money.format(netIncomeMinor / 100.0), color = UiPalette.text) } }
                    }
                    }
                    "comparison" -> {
                    item(key="insights-comparison-1") {
                        FinanceCard("Month-over-month comparison") {
                            Text("Income change: " + money.format((summary.income-priorSummary.income)/100.0))
                            Text("Expense change: " + money.format((summary.expenses-priorSummary.expenses)/100.0))
                            Text("Savings change: " + money.format((summary.savings-priorSummary.savings)/100.0))
                            if(summary.unconverted+priorSummary.unconverted>0)Text("Some foreign-currency rows excluded.",color=UiPalette.warning)
                        }
                    }
                    }
                    "anomalies" -> {
                    item(key="insights-anomaly-1") {
                        FinanceCard("Unusual spending") {
                            val unusual=remember(transactions,monthRows){FinancePlanning.spendingAnomalies(transactions).filter{it.occurredAt in start until end}}
                            Text("Flagged when at least 3 earlier merchant charges exist and a purchase is 50% and $10 higher than its prior median. Review only.",color=UiPalette.muted,fontSize=11.sp)
                            if(unusual.isEmpty())Text("No unusual amounts detected in this month.")
                            unusual.take(15).forEach{tx->TextButton(onClick={openTransaction(tx)}){Text(tx.merchant+" · "+moneyForCurrency(tx.amountMinor,tx.currency))}}
                        }
                    }
                    }
                    else -> if(cardId.startsWith(ScreenLayouts.METRIC))item(key="Insights"+"-"+cardId){
                        ExtraHomeCard(cardId.removePrefix(ScreenLayouts.METRIC),homeData,::openTransaction,::openAccountActivity,
                            {selectedTab="Budget"},{selectedTab="Portfolio"},householdLabel=false,showBudgetLink=true,showPortfolioLink=true)
                    }else Unit
                }}
                if(cards.isEmpty())item(key="Insights"+"-empty"){EmptyScreenLayout{editingLayout="Insights"}}
                }
                "Accounts" -> {
                    item(key="accounts-add-1") { TextButton(onClick = { editingAccount = null; showAccountDialog = true }) { Text("+ ADD ACCOUNT", color = UiPalette.accent) }; Text("Balances are snapshots plus subsequent posted activity. No bank aggregator is connected.", color = UiPalette.muted, fontSize = 11.sp) }
                val cards=layoutFor("Accounts")
                ScreenLayouts.rows("Accounts",cards,compactFor("Accounts")).forEach{row->
                    if(ScreenLayouts.isCompactRow("Accounts",row,compactFor("Accounts"))){
                        item(key="Accounts-compact-"+row.joinToString("|")){CompactMetricPair("Accounts",row,homeData,onOpen={compactDetail="Accounts" to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key="Accounts"+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail="Accounts" to cardId}}
                        return@forEach
                    }
                    when(cardId){
                    "accounts" -> {
                    items(accounts, key = { "account-feature-" + it.id }) { account -> Surface(Modifier.fillMaxWidth().clickable { openAccountActivity(account) }, color = UiPalette.panel, shape = RoundedCornerShape(16.dp)) { Row(Modifier.padding(UiPalette.space(16,10)), horizontalArrangement = Arrangement.SpaceBetween) { Column(Modifier.weight(1f)) { Text(account.name, color = UiPalette.text); Text(account.institution + " · " + account.type + " · " + account.currency, color = UiPalette.muted, fontSize = 10.sp) }; Text(moneyForCurrency(currentBalances[account.id] ?: account.balanceMinor, account.currency), color = UiPalette.secondary, fontFamily = FontFamily.Monospace) } } }
                    }
                    else -> if(cardId.startsWith(ScreenLayouts.METRIC))item(key="Accounts"+"-"+cardId){
                        ExtraHomeCard(cardId.removePrefix(ScreenLayouts.METRIC),homeData,::openTransaction,::openAccountActivity,
                            {selectedTab="Budget"},{selectedTab="Portfolio"},householdLabel=false,showBudgetLink=true,showPortfolioLink=true)
                    }else Unit
                }}
                if(cards.isEmpty())item(key="Accounts"+"-empty"){EmptyScreenLayout{editingLayout="Accounts"}}
                }
                "Category Detail" -> {
                val cards=layoutFor("Category Detail")
                cards.forEach{cardId->when(cardId){
                    "records" -> {
                    if (selectedCategory == null) item(key="category-detail-1") { Text("Choose a category from Budget to see its monthly activity.", color = UiPalette.muted) }
                    else { val rows = monthRows.filter { includesCategory(it,selectedCategory!!) }; item(key="category-detail-2") { Text(rows.size.toString() + " records this month", color = UiPalette.muted) }; items(rows, key = { "category-feature-" + it.id }) { tx -> Surface(Modifier.fillMaxWidth().combinedClickable(onClick={openTransaction(tx)},onLongClick={openReview(tx)},onLongClickLabel="Quick review"), color = UiPalette.panel, shape = RoundedCornerShape(14.dp)) { Row(Modifier.padding(UiPalette.space(14,8)), horizontalArrangement = Arrangement.SpaceBetween) { Text(tx.merchant, color = UiPalette.text); Text(moneyForCurrency(tx.amountMinor, tx.currency), color = UiPalette.secondary, fontFamily = FontFamily.Monospace) } } } }
                    }
                    "category_summary" -> {
                    item(key="category-detail-summary"){
                        val category=categories.firstOrNull{it.name==selectedCategory}
                        if(category==null)FinanceCard("Category summary"){Text("Choose a category from Budget.")}
                        else{
                            val current=data.planning.limits.firstOrNull{it.month==selectedMonth.toString()&&it.category==category.name}
                            BudgetCategoryTile(category,summary.categories[category.name]?:0L,current,false,null, {budgetCategory=category})
                        }
                    }
                    }
                    else -> Unit
                }}
                }
                "Bills & Subscriptions" -> {
                val cards=layoutFor("Bills & Subscriptions")
                ScreenLayouts.rows("Bills & Subscriptions",cards,compactFor("Bills & Subscriptions")).forEach{row->
                    if(ScreenLayouts.isCompactRow("Bills & Subscriptions",row,compactFor("Bills & Subscriptions"))){
                        item(key="Bills & Subscriptions-compact-"+row.joinToString("|")){CompactMetricPair("Bills & Subscriptions",row,homeData,onOpen={compactDetail="Bills & Subscriptions" to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key="Bills & Subscriptions"+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail="Bills & Subscriptions" to cardId}}
                        return@forEach
                    }
                    when(cardId){
                    "bills" -> {
                    item(key="bills-plan-1") { BillsPanel(viewModel,data) }
                    }
                    "recurring" -> {
                    val recurring = BudgetAnalytics.recurring(InvestmentTracking.householdRows(transactions,accounts))
                    item(key="bills-recurring-1") { Text("Recurring merchant candidates · based on posted purchases in at least two calendar months. Verify which are actual bills or subscriptions.", color=UiPalette.muted,fontSize=12.sp) }
                    if (recurring.isEmpty()) item(key="bills-recurring-2") { Text("Not enough recurring history yet.",color=UiPalette.muted) }
                    items(recurring, key={ it.merchant + "|" + it.currency }) { candidate ->
                        Surface(Modifier.fillMaxWidth(),color=UiPalette.panel,shape=RoundedCornerShape(16.dp)) {
                            Column(Modifier.padding(UiPalette.space(14,8)),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                Text(candidate.merchant,color=UiPalette.text,fontWeight=FontWeight.SemiBold)
                                Text(candidate.count.toString()+" purchases across "+candidate.months+" months · average "+moneyForCurrency(candidate.averageMinor,candidate.currency),color=UiPalette.muted,fontSize=11.sp)
                            }
                        }
                    }
                    }
                    else -> if(cardId.startsWith(ScreenLayouts.METRIC))item(key="Bills & Subscriptions"+"-"+cardId){
                        ExtraHomeCard(cardId.removePrefix(ScreenLayouts.METRIC),homeData,::openTransaction,::openAccountActivity,
                            {selectedTab="Budget"},{selectedTab="Portfolio"},householdLabel=false,showBudgetLink=true,showPortfolioLink=true)
                    }else Unit
                }}
                if(cards.isEmpty())item(key="Bills & Subscriptions"+"-empty"){EmptyScreenLayout{editingLayout="Bills & Subscriptions"}}
                }
                "Goals" -> {
                val cards=layoutFor("Goals")
                ScreenLayouts.rows("Goals",cards,compactFor("Goals")).forEach{row->
                    if(ScreenLayouts.isCompactRow("Goals",row,compactFor("Goals"))){
                        item(key="Goals-compact-"+row.joinToString("|")){CompactMetricPair("Goals",row,homeData,onOpen={compactDetail="Goals" to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key="Goals"+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail="Goals" to cardId}}
                        return@forEach
                    }
                    when(cardId){
                    "goals" -> {
                    item(key="goals-targets-1") { GoalsPanel(viewModel,data,currentBalances,usdToCadRate,inrToCadRate) }
                    }
                    else -> if(cardId.startsWith(ScreenLayouts.METRIC))item(key="Goals"+"-"+cardId){
                        ExtraHomeCard(cardId.removePrefix(ScreenLayouts.METRIC),homeData,::openTransaction,::openAccountActivity,
                            {selectedTab="Budget"},{selectedTab="Portfolio"},householdLabel=false,showBudgetLink=true,showPortfolioLink=true)
                    }else Unit
                }}
                if(cards.isEmpty())item(key="Goals"+"-empty"){EmptyScreenLayout{editingLayout="Goals"}}
                }
                "Search & Filters" -> {
                val cards=layoutFor("Search & Filters")
                cards.forEach{cardId->when(cardId){
                    "search" -> {
                    item(key="search-controls-1") { OutlinedTextField(value = searchText, onValueChange = { searchText = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Merchant, account or raw text") }, singleLine = true); TextButton(onClick = { selectedTab = "Transactions"; showAdvancedFilters = true }) { Text("OPEN FILTERS & RESULTS", color = UiPalette.accent) }; Text(matchingTransactions.size.toString() + " matching records", color = UiPalette.muted) }
                    }
                    "results" -> {
                    items(matchingTransactions.take(30), key = { "search-feature-" + it.id }) { tx -> Surface(Modifier.fillMaxWidth().combinedClickable(onClick={openTransaction(tx)},onLongClick={openReview(tx)},onLongClickLabel="Quick review"), color = UiPalette.panel, shape = RoundedCornerShape(14.dp)) { Row(Modifier.padding(UiPalette.space(14,8)), horizontalArrangement = Arrangement.SpaceBetween) { Text(tx.merchant, color = UiPalette.text); Text(moneyForCurrency(tx.amountMinor, tx.currency), color = UiPalette.secondary, fontFamily = FontFamily.Monospace) } } }
                    }
                    else -> Unit
                }}
                }
                else -> Unit
                }
            }
            if (selectedTab == "Portfolio") {
                item(key="portfolio-header"){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.End){
                        OutlinedButton(onClick={editingAccount=null;showAccountDialog=true}){Text("+ Account")}
                    }
                }
                val cards=layoutFor("Portfolio")
                ScreenLayouts.rows("Portfolio",cards,compactFor("Portfolio")).forEach{row->
                    if(ScreenLayouts.isCompactRow("Portfolio",row,compactFor("Portfolio"))){
                        item(key="Portfolio-compact-"+row.joinToString("|")){CompactMetricPair("Portfolio",row,homeData,onOpen={compactDetail="Portfolio" to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key="Portfolio"+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail="Portfolio" to cardId}}
                        return@forEach
                    }
                    when(cardId){
                    "allocation","accounts" -> {
                item(key="portfolio-"+cardId) {
                    PortfolioOverviewPanel(portfolioOverview,
                        onAdd={editingAccount=null;showAccountDialog=true},
                        onOpen=::openAccountActivity,
                        onAction={account,action->
                            when(action){
                                PortfolioAction.DETAILS->context.startActivity(Intent(context,AccountVaultActivity::class.java).putExtra("accountId",account.id))
                                PortfolioAction.CHECK->reconcileId=account.id
                                PortfolioAction.EDIT->{editingAccount=if(account.valueTracked)account else account.copy(balanceMinor=currentBalances[account.id]?:account.balanceMinor);showAccountDialog=true}
                                PortfolioAction.DELETE->deleteAccountId=account.id
                                PortfolioAction.INVESTMENT->investmentTrackingId=account.id
                                PortfolioAction.ARCHIVE->viewModel.savePlanning{dao.archiveAccount(account.id,!account.archived)}
                            }
                        },showOverview=cardId=="allocation",showAccounts=cardId=="accounts",showHeader=false)
                }
                    }
                    "holdings" -> {
                item(key="portfolio-holdings-toggle"){
                    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(16.dp),color=UiPalette.panel) {
                        Row(Modifier.padding(horizontal=12.dp,vertical=5.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Column(Modifier.weight(1f).clickable{showPortfolioHoldings=!showPortfolioHoldings}.padding(vertical=8.dp)){
                                Text("Holdings & performance",fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                                Text("${holdings.size} assets · "+money.format(convertedHoldingValue/100.0)+" detailed value",color=UiPalette.muted,fontSize=11.sp)
                            }
                            TextButton(onClick={editingHolding=null;showHoldingDialog=true}){Text("+ Asset",fontSize=11.sp)}
                            TextButton(onClick={showPortfolioHoldings=!showPortfolioHoldings}){Text(if(showPortfolioHoldings)"Hide" else "Show",fontSize=11.sp)}
                        }
                    }
                }
                if(showPortfolioHoldings){
                    item(key="portfolio-holdings-detail"){
                        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                        Surface(Modifier.fillMaxWidth(), color = UiPalette.raised, shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .07f))) {
                            Column(Modifier.padding(UiPalette.space(16,10)), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("DETAILED HOLDINGS VALUE", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        Text(money.format(convertedHoldingValue / 100.0), color = UiPalette.text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("HOLDINGS RETURN", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        Text((if (portfolioGain >= 0) "+" else "−") + money.format(kotlin.math.abs(portfolioGain) / 100.0), color = if (portfolioGain >= 0) UiPalette.accent else UiPalette.danger, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                        Text("%.2f".format(Locale.CANADA, portfolioReturnPercent) + "%", color = if (portfolioGain >= 0) UiPalette.accent else UiPalette.danger, fontSize = 10.sp)
                                    }
                                }
                                HorizontalDivider(color = UiPalette.outline.copy(alpha = .08f))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Cost basis", color = UiPalette.muted, fontSize = 11.sp)
                                    Text(money.format(convertedHoldingCost / 100.0), color = UiPalette.secondary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                        if (holdings.isEmpty()) {
                            Text("No investment holdings yet. Track stocks, ETFs, GICs, bonds, gold and other assets.", color = UiPalette.muted, fontSize = 12.sp)
                        } else {
                            holdings.forEach { holding ->
                                val gain = holding.currentValueMinor - holding.costBasisMinor
                                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = UiPalette.raised)) {
                                    Row(Modifier.padding(UiPalette.space(14,8)), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Surface(color = UiPalette.raised, shape = RoundedCornerShape(12.dp)) {
                                            Box(Modifier.size(40.dp), contentAlignment = androidx.compose.ui.Alignment.Center) { Text(holding.assetType.take(2).uppercase(), color = UiPalette.accent, fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(holding.name + if (holding.symbol.isNotBlank()) " (" + holding.symbol + ")" else "", color = UiPalette.text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            Text(holding.assetType.replace("_", " ") + " · Qty " + holding.quantity + " · " + holding.currency, color = UiPalette.muted, fontSize = 10.sp)
                                            if (accounts.any { it.id == holding.accountId && it.valueTracked }) Text("Included in account total; not added again", color = UiPalette.accent, fontSize = 10.sp)
                                            Text("Cost " + moneyForCurrency(holding.costBasisMinor, holding.currency), color = UiPalette.muted, fontSize = 10.sp)
                                        }
                                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(moneyForCurrency(holding.currentValueMinor, holding.currency), color = UiPalette.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text((if (gain >= 0) "+" else "−") + moneyForCurrency(kotlin.math.abs(gain), holding.currency), color = if (gain >= 0) UiPalette.accent else UiPalette.danger, fontSize = 10.sp)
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
                            Text("ASSET ALLOCATION", color = UiPalette.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.3.sp)
                            Surface(Modifier.fillMaxWidth(), color = UiPalette.raised, shape = RoundedCornerShape(18.dp)) {
                                Column(Modifier.padding(UiPalette.space(16,10)), verticalArrangement = Arrangement.spacedBy(UiPalette.space(10,6))) {
                                    allocationByType.forEach { (assetType, value) ->
                                        val share = if (convertedHoldingValue > 0L) value.toDouble() / convertedHoldingValue else 0.0
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(assetType, color = UiPalette.secondary, fontSize = 11.sp)
                                            Text(money.format(value / 100.0) + " · " + "%.1f".format(Locale.CANADA, share * 100) + "%", color = UiPalette.secondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        }
                                        LinearProgressIndicator(progress = share.toFloat().coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth(), color = UiPalette.accent, trackColor = UiPalette.track)
                                    }
                                }
                            }
                        }
                        Text("Balances and investment values are entered manually. Returns use the saved cost basis and current value; dividends, fees and currency movements may not be included.", color = UiPalette.muted, fontSize = 10.sp)

                        }
                    }
                item(key="portfolio-holdings-1") {
                    FinanceCard("Bulk price update") {
                        Text("Import a price list with symbol, price and currency. Review calculated holding values before updating. No online quote service is connected.",fontSize=11.sp,color=UiPalette.muted)
                        TextButton(onClick={pricesLauncher.launch(arrayOf("text/*","application/csv","application/octet-stream"))}){Text("Import price CSV")}
                    }
                }

                }
                    }
                    "planning" -> {
                item(key="advanced-wealth"){AdvancedWealthPanel(viewModel,data,currentBalances,usdToCadRate,inrToCadRate)}
                    }
                    "history" -> {
                item(key="portfolio-history-toggle"){
                    Surface(Modifier.fillMaxWidth().clickable{showPortfolioHistory=!showPortfolioHistory},shape=RoundedCornerShape(16.dp),color=UiPalette.panel){
                        Row(Modifier.padding(UiPalette.space(14,8)),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text("History & investment journal",fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                                Text("${data.planning.worth.size} saved net worth snapshots",color=UiPalette.muted,fontSize=11.sp)
                            }
                            Text(if(showPortfolioHistory)"Hide" else "Show",color=UiPalette.accent,fontSize=12.sp)
                        }
                    }
                }
                if(showPortfolioHistory){ item(key="portfolio-history-1") { WealthHistoryPanel(viewModel,data,cadAssets,cadLiabilities,convertedHoldingValue + aggregateInvestmentValue,!hasUnconvertedBalances,usdToCadRate,inrToCadRate) } }
                    }
                    else -> if(cardId.startsWith(ScreenLayouts.METRIC))item(key="Portfolio"+"-"+cardId){
                        ExtraHomeCard(cardId.removePrefix(ScreenLayouts.METRIC),homeData,::openTransaction,::openAccountActivity,
                            {selectedTab="Budget"},{selectedTab="Portfolio"},householdLabel=false,showBudgetLink=true,showPortfolioLink=false)
                    }else Unit
                }}
                if(cards.isEmpty())item(key="Portfolio"+"-empty"){EmptyScreenLayout{editingLayout="Portfolio"}}
            }
            if (selectedTab == "Settings") {
                item(key="settings-appearance"){FinanceCard("Appearance"){
                    Detail("Theme",UiPalette.choices.firstOrNull{it.first==UiPalette.theme}?.second?:"Mint dark")
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("Compact display",Modifier.weight(1f),fontSize=13.sp)
                        Switch(checked=UiPalette.dense,onCheckedChange={UiPalette.dense=it;settingsPrefs.edit().putBoolean("ui_dense",it).apply()})
                    }
                    TextButton(onClick={showThemePicker=true}){Text("Choose theme")}
                    TextButton(onClick={UiPalette.privateView=true}){Text("Hide financial information")}
                }}

            item(key="settings-header") {
                var screensMenu by remember{mutableStateOf(false)}
                Box{
                    OutlinedButton(onClick={screensMenu=true},modifier=Modifier.fillMaxWidth()){Text("Customize another screen")}
                    DropdownMenu(expanded=screensMenu,onDismissRequest={screensMenu=false}){
                        ScreenLayouts.screens.filter{it!="Settings"}.forEach{screen->
                            DropdownMenuItem(text={Text(ScreenLayouts.label(screen))},onClick={screensMenu=false;editingLayout=screen})
                        }
                    }
                }
                var toolsMenu by remember{mutableStateOf(false)}
                Box{
                    TextButton(onClick={toolsMenu=true}){Text("More screens")}
                    DropdownMenu(expanded=toolsMenu,onDismissRequest={toolsMenu=false}){
                        listOf("Insights","Accounts","Bills & Subscriptions","Goals","Search & Filters").forEach{screen->
                            DropdownMenuItem(text={Text(screen)},onClick={toolsMenu=false;parentTab="Settings";selectedTab=screen})
                        }
                    }
                }
            }
                val cards=layoutFor("Settings")
                cards.forEach{cardId->when(cardId){
                    "capture_status" -> {
            item(key="settings-capture_status-1") {
                Surface(Modifier.fillMaxWidth(), color=UiPalette.raised, shape=RoundedCornerShape(18.dp), border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.accent.copy(alpha=.2f))) {
                    Row(Modifier.padding(UiPalette.space(16,10)), verticalAlignment=androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Surface(color=UiPalette.accent.copy(alpha=.13f), shape=RoundedCornerShape(13.dp)) { Box(Modifier.size(44.dp),contentAlignment=androidx.compose.ui.Alignment.Center) { Icon(Icons.Filled.Settings,contentDescription=null,tint=UiPalette.accent,modifier=Modifier.size(23.dp)) } }
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                            Text("Capture status",color=UiPalette.text,fontWeight=FontWeight.SemiBold)
                            Text((if(listenerAccessGranted) "Notification access enabled" else "Notification access needs setup")+" · "+(if(listenerConnected) "Listener connected" else "Listener inactive"),color=UiPalette.secondary,fontSize=11.sp)
                        }
                        Text(if(listenerAccessGranted&&listenerConnected) "READY" else "CHECK",color=if(listenerAccessGranted&&listenerConnected) UiPalette.accent else UiPalette.warning,fontSize=9.sp,fontFamily=FontFamily.Monospace,fontWeight=FontWeight.Bold)
                    }
                }
            }
                    }
                    "backup" -> {
            item(key="settings-backup-1") {
                SettingsGroupLabel("DATA & BACKUP")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=UiPalette.panel),border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.07f))) {
                    Column(Modifier.padding(UiPalette.space(16,10)),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            Surface(color=UiPalette.accent.copy(alpha=.12f),shape=RoundedCornerShape(11.dp)) { Box(Modifier.size(38.dp),contentAlignment=androidx.compose.ui.Alignment.Center) { Icon(Icons.Filled.AccountBalanceWallet,contentDescription=null,tint=UiPalette.accent) } }
                            Column { Text("Full backup",color=UiPalette.text,fontWeight=FontWeight.SemiBold); Text("Save or restore your complete finance setup",color=UiPalette.muted,fontSize=11.sp) }
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            Button(onClick={backupPassword = ""; showBackupPassword = true},modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=RoundedCornerShape(12.dp)){Text("Export backup")}
                            OutlinedButton(onClick={backupImportLauncher.launch(arrayOf("application/json","text/*","*/*"))},modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=RoundedCornerShape(12.dp)){Text("Restore")}
                        }
                        Text("Includes transactions, categories, budgets, accounts, holdings, merchant rules and preferences. Restoring replaces current app data.",color=UiPalette.muted,fontSize=10.sp)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){Text("Automatic encrypted recovery");Text("Daily when opening the app · device-only",color=UiPalette.muted,fontSize=11.sp)}
                            Switch(checked=autoRecovery,onCheckedChange={enabled->
                                autoRecovery=enabled;settingsPrefs.edit().putBoolean("automatic_recovery",enabled).apply()
                                if(enabled)scope.launch{runCatching{BackupStore.automaticRecovery(context,dao,true)}.onSuccess{recoveryStamp=DeviceBackup.file(context).lastModified()}.onFailure{dialogMessage=it.message ?: "Recovery backup failed."}}
                            })
                        }
                        Text(if(recoveryStamp>0) "Last device recovery: "+Date(recoveryStamp) else "No device recovery copy yet.",fontSize=11.sp,color=UiPalette.muted)
                        TextButton(onClick={scope.launch{runCatching{BackupStore.automaticRecovery(context,dao,true)}.onSuccess{recoveryStamp=DeviceBackup.file(context).lastModified();dialogMessage="Encrypted recovery created."}.onFailure{dialogMessage=it.message}}}){Text("Create recovery now")}
                        TextButton(enabled=recoveryStamp>0,onClick={usePreRestore=false;confirmRecovery=true}){Text("Restore device recovery")}
                        if(java.io.File(context.noBackupFilesDir,"pre-restore-recovery.enc").exists())TextButton(onClick={usePreRestore=true;confirmRecovery=true}){Text("Restore pre-restore safety copy")}
                        Text("Device recovery is not portable and cannot survive app uninstall. Continue exporting password-encrypted backups.",color=UiPalette.warning,fontSize=10.sp)

                    }
                }
            }
                    }
                    "privacy" -> {
            item(key="settings-privacy-1") {
                SettingsGroupLabel("PRIVACY & SECURITY")
                Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked=appLock,onCheckedChange={ enabled ->
                            val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
                            if (enabled && keyguard?.isDeviceSecure != true) dialogMessage = "Set a device screen lock before enabling app lock."
                            else {
                                appLock=enabled; settingsPrefs.edit().putBoolean("app_lock",enabled).apply()
                                (context as? android.app.Activity)?.window?.let { if (enabled || protectScreen) it.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
                            }
                        })
                        Text("Require device authentication when reopening")
                    }
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked=protectScreen,onCheckedChange={ enabled ->
                            protectScreen=enabled; settingsPrefs.edit().putBoolean("protect_screen",enabled).apply()
                            (context as? android.app.Activity)?.window?.let { if (enabled || appLock) it.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
                        })
                        Text("Block screenshots of budget screens")
                    }
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked=hideWidget,onCheckedChange={ hideWidget=it; settingsPrefs.edit().putBoolean("hide_widget_amounts",it).apply() })
                        Text("Hide financial amounts in home-screen widget")
                    }
                    TextButton(onClick = {
                        context.getSharedPreferences("screen_reader",android.content.Context.MODE_PRIVATE).edit().clear().apply()
                        screenPreviewText = ""; dialogMessage = "Stored screen-reader text cleared."
                    }) { Text("CLEAR CAPTURED SCREEN TEXT") }
                }
            }
                    }
                    "imports" -> {
            item(key="settings-imports-1") {
                SettingsGroupLabel("IMPORT & EXPORT")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=UiPalette.panel),border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.07f))) {
                    Column(Modifier.padding(UiPalette.space(14,8)),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        SettingsActionRow("Import transactions",if (operationBusy) "An operation is in progress" else "Bring in a bank CSV file",{if (!operationBusy) importLauncher.launch(arrayOf("text/*","application/csv","application/vnd.ms-excel"))})
                        SettingsActionRow("Import history","Review or safely undo recent CSV imports",{showImportHistory=true})
                        SettingsActionRow("Import PDF statement","Local OCR, review and select recognized rows",{pdfLauncher.launch(arrayOf("application/pdf"))})
                        SettingsActionRow("Export transactions","Create a spreadsheet-compatible CSV",{exportLauncher.launch("MyBudget-transactions.csv")})
                        SettingsActionRow("Default card budget","Set the default for months without a custom plan",{showMonthlyBudgetDialog=true})
                        SettingsActionRow("Data integrity check","Check account assignments, splits, links and review entries",{showIntegrity=true})
                        SettingsActionRow("Review category suggestions","Apply learned merchant rules to uncategorized transactions",{showCategorySuggestions=true})
                        SettingsActionRow("Bulk rename transactions","Find and replace merchant or description text",{showBulkRenameDialog=true})
                    }
                }
            }
                    }
                    "quick_actions" -> {
            item(key="settings-quick_actions-1") {
                SettingsGroupLabel("BUDGET ALERTS")
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){Text("Overspending reminders");Text("Private reminder when a monthly limit is crossed.",style=MaterialTheme.typography.bodySmall)}
                    Checkbox(checked=budgetAlerts,onCheckedChange={enabled->
                        if(enabled&&android.os.Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                            budgetAlertsPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        else {budgetAlerts=enabled;settingsPrefs.edit().putBoolean("budget_limit_alerts",enabled).apply();ca.personalbudget.local.data.BudgetLimitAlerts.refresh(context,ca.personalbudget.local.data.BudgetDatabase.get(context))}
                    })
                }
                SettingsGroupLabel("QUICK ACTIONS")
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick={editingTransaction=null;newTransactionKind="PURCHASE";showTransactionDialog=true},modifier=Modifier.weight(1f).heightIn(min=50.dp),shape=RoundedCornerShape(12.dp)){Text("+ Transaction")}
                    OutlinedButton(onClick={showCategoryDialog=true},modifier=Modifier.weight(1f).heightIn(min=50.dp),shape=RoundedCornerShape(12.dp)){Text("+ Category")}
                }
            }
                    }
                    "categories" -> {
            item(key="settings-categories-1") {
                SettingsActionRow("Manage categories", "Rename, merge, reassign or delete categories", { showManageCategoryDialog = true })
            }
                    }
                    "capture" -> {
            item(key="settings-capture-1") {
                SettingsGroupLabel("BANK CONNECTIONS & CAPTURE")
                SettingsActionRow("Capture inbox","See new, merged, duplicate, replayed and failed alerts; open the retained transaction",{showCaptureInbox=true})
                SettingsActionRow("Read last 5 active alerts","Recheck up to five newest alerts across enabled banks and Wallet",{
                    if(!operationBusy&&!captureActionBusy){captureActionBusy=true;scope.launch{
                        try{
                            val result=BankNotificationListener.replayActive(limit=5)
                            dialogMessage=result?.description?:"Notification listener is not connected. Check notification access."
                            captureDiagnosticsVersion++
                        }catch(e:Exception){dialogMessage=e.message?:"Unable to recheck alerts."}
                        finally{captureActionBusy=false}
                    }}
                })
                SettingsActionRow("Repair existing unassigned notifications","Match existing Review entries using account rules; never auto-post old entries",{
                    if(!operationBusy&&!captureActionBusy){captureActionBusy=true;scope.launch{
                        try{
                            val defaults=CaptureSources.options.mapNotNull{(_,pkg)->capturePrefs.getString("account_id_"+pkg,null)?.let{pkg to it}}.toMap()
                            val result=ca.personalbudget.local.capture.CaptureProcessor.repairExisting(BudgetDatabase.get(context),defaults)
                            dialogMessage="Repaired ${result.first} notification entries; ${result.second} still need an account. Repaired entries remain in Review (or Duplicate Review)."
                        }catch(e:Exception){dialogMessage=e.message?:"Repair failed."}
                        finally{captureActionBusy=false}
                    }}
                })
                SettingsActionRow("Capture automation rules","Route masked card/account numbers, categorize and rename alerts",{showCaptureRules=true})
                SettingsActionRow("Gmail label import","Direct Google read-only import to Review",{showGmailImport=true})
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=UiPalette.panel),border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.07f))) {
                    Column(Modifier.padding(UiPalette.space(14,8)),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Notification access",color=UiPalette.text,fontWeight=FontWeight.SemiBold)
                        Text("Select the banking apps to capture. Unfamiliar monetary alerts are saved to Review; clear summaries and security notices are skipped.",color=UiPalette.muted,fontSize=11.sp)
                        SettingsActionRow("Android notification access",if(listenerAccessGranted) "Permission granted" else "Tap to grant permission",onNotificationAccess)
                        HorizontalDivider(color=UiPalette.outline.copy(alpha=.07f))
                        bankingApps.forEach { (appName,packageName) ->
                            Row(Modifier.fillMaxWidth().clickable {
                                val updated=selectedCapturePackages.toMutableSet().apply { if(packageName in this) remove(packageName) else add(packageName) }
                                selectedCapturePackages=updated;capturePrefs.edit().putStringSet("allowed_packages",updated).apply();captureDiagnosticsVersion++
                            }.padding(vertical=4.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                    Text(appName,color=UiPalette.text,fontSize=13.sp,fontWeight=FontWeight.Medium)
                                    Text(when(packageName){
                                        ca.personalbudget.local.capture.CaptureSources.TD_MYSPEND->"MySpend monetary alerts"
                                        ca.personalbudget.local.capture.CaptureSources.WALLET->"Monetary alerts"
                                        else->"All monetary alerts"
                                    },color=UiPalette.muted,fontSize=10.sp)
                                }
                                Checkbox(checked=packageName in selectedCapturePackages,onCheckedChange={checked->
                                    val updated=selectedCapturePackages.toMutableSet().apply { if(checked) add(packageName) else remove(packageName) }
                                    selectedCapturePackages=updated;capturePrefs.edit().putStringSet("allowed_packages",updated).apply();captureDiagnosticsVersion++
                                })
                            }
                            if (packageName in selectedCapturePackages) {
                                var accountMenu by remember(packageName) { mutableStateOf(false) }
                                var mappedId by remember(packageName) { mutableStateOf(capturePrefs.getString("account_id_" + packageName,null)) }
                                Box {
                                    OutlinedButton(onClick = { accountMenu = true }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Capture account: " + (accounts.firstOrNull { it.id == mappedId }?.name ?: "Unassigned / Review"), fontSize = 11.sp)
                                    }
                                    DropdownMenu(expanded = accountMenu,onDismissRequest = { accountMenu = false }) {
                                        accounts.filter{!it.archived&&(packageName!=ca.personalbudget.local.capture.CaptureSources.TD_MYSPEND||it.currency.equals("CAD",true))}.forEach { account -> DropdownMenuItem(text = { Text(account.name + " · " + account.currency) }, onClick = {
                                            mappedId = account.id; capturePrefs.edit().putString("account_id_" + packageName,account.id).apply(); accountMenu = false
                                        }) }
                                        DropdownMenuItem(text = { Text("Unassigned / Review") }, onClick = {
                                            mappedId = null; capturePrefs.edit().remove("account_id_" + packageName).remove("account_" + packageName).apply(); accountMenu = false
                                        })
                                    }
                                }
                                run {
                                    Text("Automatic matching uses bank and account type. Add masked-number rules for multiple accounts; choose a fallback only if every alert belongs to it.",color=UiPalette.muted,fontSize=10.sp)
                                    TextButton(enabled=!operationBusy&&!captureActionBusy,onClick={
                                        captureActionBusy=true;scope.launch{
                                            try{
                                                val result=BankNotificationListener.replayActive(packageName)
                                                dialogMessage=result?.description?:"Notification listener not connected. Check Android notification access."
                                                captureDiagnosticsVersion++
                                            }catch(e:Exception){dialogMessage=e.message?:"Could not read alerts."}
                                            finally{captureActionBusy=false}
                                        }
                                    }){Text("Recheck active $appName alerts")}
                                }
                                val sourceEvent=remember(captureDiagnosticsVersion,packageName){capturePrefs.getString("source_event_"+packageName,null)}
                                val sourceAt=remember(captureDiagnosticsVersion,packageName){capturePrefs.getLong("source_at_"+packageName,0L)}
                                Text(sourceEvent?:"No alerts seen from this source yet",color=UiPalette.muted,fontSize=10.sp)
                                if(sourceAt>0L)Text(SimpleDateFormat("MMM d, h:mm a",Locale.CANADA).format(Date(sourceAt)),color=UiPalette.muted,fontSize=10.sp)
                            }
                        }
                    }
                }
            }
                    }
                    "reader" -> {
            item(key="settings-reader-1") {
                SettingsGroupLabel("ON-SCREEN READER")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=UiPalette.panel),border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.07f))) {
                    Column(Modifier.padding(UiPalette.space(14,8)),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("Read transactions from your banking app",color=UiPalette.text,fontWeight=FontWeight.SemiBold)
                        Text("Open Scotia, TD or Wealthsimple, use the floating Read transactions control, then return here to review the extracted text.",color=UiPalette.muted,fontSize=11.sp)
                        SettingsActionRow("Accessibility permission","Enable the manual on-screen reader",{context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))})
                        SettingsActionRow("Review captured screen","View the latest extracted banking text",{
                            screenPreviewText=context.getSharedPreferences("screen_reader",android.content.Context.MODE_PRIVATE).getString("last_screen_text","No screen has been captured yet.") ?: ""
                            showScreenPreview=true
                        })
                    }
                }
            }
                    }
                    "diagnostics" -> {
            item(key="settings-diagnostics-1") {
                SettingsGroupLabel("DIAGNOSTICS")
                Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),colors=CardDefaults.cardColors(containerColor=UiPalette.panel),border=androidx.compose.foundation.BorderStroke(1.dp,UiPalette.outline.copy(alpha=.07f))) {
                    Column(Modifier.padding(UiPalette.space(14,8)),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Text("LATEST CAPTURE",color=UiPalette.muted,fontSize=9.sp,fontFamily=FontFamily.Monospace,letterSpacing=1.1.sp)
                        Text(lastCaptureEvent,color=UiPalette.text,fontSize=12.sp)
                        if(lastCapturePackage.isNotBlank()) Text("Source: "+lastCapturePackage,color=UiPalette.muted,fontSize=10.sp)
                        if(lastCaptureAt>0L) Text("Received: "+SimpleDateFormat("MMM d, h:mm a",Locale.CANADA).format(Date(lastCaptureAt)),color=UiPalette.muted,fontSize=10.sp)
                        Text("Android access: "+(if(listenerAccessGranted) "Granted" else "Not granted")+" · Listener: "+(if(listenerConnected) "Connected" else "Not connected"),color=UiPalette.muted,fontSize=10.sp)
                        SettingsActionRow("Refresh capture status","Recheck notification listener connection",{captureDiagnosticsVersion++})
                    }
                }
            }
                    }
                    else -> Unit
                }}
            }
            if (selectedTab == "Budget") {
            item(key="budget-header") {
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.End){
                    OutlinedButton(onClick={reportLauncher.launch("Budget-$selectedMonth.csv")}){Text("Export monthly report")}
                }
            }
            val p=data.planning.plans.firstOrNull{it.month==selectedMonth.toString()}
            val prior=data.planning.plans.firstOrNull{it.month==selectedMonth.minusMonths(1).toString()}
            val base=p?.householdLimit?:0L
            val rollover=if(p?.rollover==true&&prior!=null&&prior.householdLimit>0&&priorSummary.unconverted==0)
                (prior.householdLimit-priorSummary.expenses.coerceAtLeast(0)).coerceAtLeast(0) else 0L
                val cards=layoutFor("Budget")
                ScreenLayouts.rows("Budget",cards,compactFor("Budget")).forEach{row->
                    if(ScreenLayouts.isCompactRow("Budget",row,compactFor("Budget"))){
                        item(key="Budget-compact-"+row.joinToString("|")){CompactMetricPair("Budget",row,homeData,onOpen={compactDetail="Budget" to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key="Budget"+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail="Budget" to cardId}}
                        return@forEach
                    }
                    when(cardId){
                    "calendar" -> item(key="budget-calendar"){MonthCalendarPanel(selectedMonth,data,usdToCadRate,inrToCadRate,onTransaction=::openTransaction)}
                    "plan" -> {
            item(key="budget-plan-1") { PlanningBudgetCard(viewModel,data,selectedMonth,summary,cardSummary,monthlyBudgetMinor,priorSummary,usdToCadRate,inrToCadRate) }
                    }
                    "forecast" -> {
            item(key="advanced-cash-flow"){AdvancedCashFlowPanel(viewModel,data,selectedMonth,usdToCadRate,inrToCadRate,currentBalances)}
                    }
                    "account_spending" -> {
            item(key="budget-account-spending"){ AccountSpendingPanel(spendingByAccount,monthName,::openTransaction) }
                    }
                    "groups" -> {
                item(key="budget-groups"){BudgetGroupPanel(viewModel,data,selectedMonth,summary,cardSummary,base+rollover,chosenCardLimit)}
                    }
                    "subcategories" -> {
            item(key="budget-subcategories-1") {
                val groups=budgetCategories.filter{it.name.contains(" / ")}.groupBy{it.name.substringBefore(" / ")}
                if(groups.isNotEmpty())FinanceCard("Category groups"){
                    groups.forEach{(group,children)->
                        val names=(children.map{it.name}+group).toSet()
                        Text(group+" · "+money.format(summary.categories.filterKeys{it in names}.values.sum()/100.0))
                    }
                    Text("Subcategories use Parent / Child names, for example Bills / Insurance.",fontSize=11.sp,color=UiPalette.muted)
                }else Text("Create subcategories using Parent / Child names, e.g. Bills / Insurance.",fontSize=11.sp,color=UiPalette.muted)
            }
                    }
                    "categories" -> {
                if(compactFor("Budget")||UiPalette.dense){
                    items(budgetCategories.chunked(2),key={group->"budget-category-pair-"+group.joinToString("|"){it.name}}){group->
                        BudgetCategoryRow(group,summary,data.planning.limits,selectedMonth,selectedCategory,
                            {category->selectedCategory=category.name;parentTab="Budget";selectedTab="Category Detail"},{budgetCategory=it})
                    }
                }else items(budgetCategories,key={"budget-category-list-"+it.name}){category->
                    val categoryPlan=data.planning.limits.firstOrNull{it.month==selectedMonth.toString()&&it.category==category.name}
                    BudgetCategoryTile(category,summary.categories[category.name]?:0L,categoryPlan,selectedCategory==category.name,
                        {selectedCategory=category.name;parentTab="Budget";selectedTab="Category Detail"},{budgetCategory=category})
                }
                    }
                    "bill_manager" -> {
                item(key="budget-bill-manager"){BillsPanel(viewModel,data)}
                    }
                    "goal_manager" -> {
                item(key="budget-goal-manager"){GoalsPanel(viewModel,data,currentBalances,usdToCadRate,inrToCadRate)}
                    }
                    else -> when {
                        cardId.startsWith(ScreenLayouts.GROUP)->ScreenLayouts.group(cardId,data.planning.groupDefinitions)?.let{group->
                            item(key="budget-"+cardId){BudgetGroupPanel(viewModel,data,selectedMonth,summary,cardSummary,base+rollover,chosenCardLimit,onlyGroup=group)}
                        }
                        cardId.startsWith(ScreenLayouts.CATEGORY)->budgetCategories.firstOrNull{it.name==ScreenLayouts.categoryName(cardId)}?.let{category->
                            item(key="budget-"+cardId){
                                val current=data.planning.limits.firstOrNull{it.month==selectedMonth.toString()&&it.category==category.name}
                                BudgetCategoryTile(category,summary.categories[category.name]?:0L,current,selectedCategory==category.name,
                                    {selectedCategory=category.name;parentTab="Budget";selectedTab="Category Detail"},{budgetCategory=category})
                            }
                        }
                        cardId.startsWith(ScreenLayouts.METRIC)->item(key="budget-"+cardId){
                            ExtraHomeCard(cardId.removePrefix(ScreenLayouts.METRIC),homeData,::openTransaction,::openAccountActivity,
                                {selectedTab="Budget"},{selectedTab="Portfolio"},showBudgetLink=false)
                        }
                        else -> Unit
                    }
                }}
                if(cards.isEmpty())item(key="Budget"+"-empty"){EmptyScreenLayout{editingLayout="Budget"}}
            }
            if (selectedTab == "Transactions") {
                val activityScreen=if(portfolioAccountId!=null)ScreenLayouts.ACCOUNT_ACTIVITY else ScreenLayouts.ACTIVITY
                if(portfolioAccountId!=null)item(key="activity-header") {
                    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                        if (portfolioAccountId != null) {
                            Text("Account: " + (accounts.firstOrNull { it.id == portfolioAccountId }?.name ?: filterAccount), color = UiPalette.accent)
                            val active=accounts.firstOrNull{it.id==portfolioAccountId}
                            if(active!=null)TextButton(onClick={viewModel.savePlanning{dao.archiveAccount(active.id,!active.archived)}}){Text(if(active.archived)"Restore archived account" else "Archive closed account")}

                            if(active!=null)AccountActivityHeader(active,currentBalances[active.id]?:active.balanceMinor,
                                portfolioOverview.accounts.firstOrNull{it.account.id==active.id},monthRows,selectedMonth,
                                {reconcileId=active.id},{editingAccount=if(active.valueTracked)active else active.copy(balanceMinor=currentBalances[active.id]?:active.balanceMinor);showAccountDialog=true},
                                {context.startActivity(Intent(context,AccountVaultActivity::class.java).putExtra("accountId",active.id))})
                            if(active?.type=="INVESTMENT"){
                                if(active.valueTracked&&InvestmentTracking.validAccount(active))FinanceCard("Investment funding"){InvestmentFundingSummary(active,transactions)}
                                TextButton(onClick={investmentTrackingId=active.id}){Text(if(active.valueTracked)"Update value / contributions" else "Track deposits + total value")}
                            }

                        }
                    }
                }
                item(key="activity-quick-review"){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilledTonalButton(onClick={showReviewInbox=true},modifier=Modifier.weight(1f)){Text("Review inbox · ${reviewCount+duplicateCount}")}
                    OutlinedButton(onClick={showCalendar=true}){Text("Calendar")}
                }}
                item(key="activity-capture-log"){LatestCaptureResult(viewModel){showCaptureInbox=true}}
                item(key="activity-selection"){
                    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            if(selectActivity){
                                Text("${selectedVisibleIds.size} selected",Modifier.weight(1f),fontSize=12.sp,color=UiPalette.accent)
                                TextButton(onClick={selectedActivityIds=selectableActivityIds}){Text("Select all")}
                                TextButton(onClick={selectActivity=false;selectedActivityIds=emptySet()}){Text("Cancel")}
                            }else{
                                Text("Hold or swipe right to review",Modifier.weight(1f),fontSize=11.sp,color=UiPalette.muted)
                                TextButton(enabled=selectableActivityIds.isNotEmpty(),onClick={selectActivity=true}){Text("Select")}
                            }
                        }
                        if(selectActivity){
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                OutlinedButton(enabled=selectedVisibleIds.isNotEmpty(),modifier=Modifier.weight(1f),onClick={bulkSelection=selectedVisibleIds;showBulkCategoryDialog=true}){Text("Edit selected")}
                                OutlinedButton(enabled=selectedVisibleIds.isNotEmpty(),modifier=Modifier.weight(1f),onClick={deletionRequest=DeleteRequest(selectedVisibleIds.toList(),"Delete selected transactions?")}){Text("Delete selected")}
                            }
                            if(selectedVisibleIds.size==2){
                                val pair=selectedVisibleIds.sorted()
                                OutlinedButton(onClick={openManualDuplicate(pair[0],pair[1]);selectActivity=false;selectedActivityIds=emptySet()},
                                    modifier=Modifier.fillMaxWidth()){Text("Merge these as duplicates")}
                            }
                            Text("Linked transfers must be edited or deleted together.",fontSize=11.sp,color=UiPalette.muted)
                        }
                    }
                }
                val cards=layoutFor(activityScreen)
                ScreenLayouts.rows(activityScreen,cards,compactFor(activityScreen)).forEach{row->
                    if(ScreenLayouts.isCompactRow(activityScreen,row,compactFor(activityScreen))){
                        item(key=activityScreen+"-compact-"+row.joinToString("|")){CompactMetricPair(activityScreen,row,homeData,householdLabel=true,onOpen={compactDetail=activityScreen to it})}
                        return@forEach
                    }
                    val cardId=row.single()
                    val customWidget=DashboardWidgets.decode(cardId)
                    if(customWidget!=null){
                        item(key=activityScreen+"-widget-"+customWidget.instance){CustomWidgetTile(customWidget,homeData){compactDetail=activityScreen to cardId}}
                        return@forEach
                    }
                    when(cardId){
                    "summary" -> {
                item(key="activity-summary-1") {
                    val activityRows = if (portfolioAccountId != null) monthRows.filter { it.accountId == portfolioAccountId } else monthRows
                    val activityAccount = accounts.firstOrNull { it.id == portfolioAccountId }
                    val activityIncome = if (activityAccount != null)
                        activityRows.filter { (!activityAccount.valueTracked || InvestmentTracking.isFunding(it)) && it.status == "POSTED" && it.kind != "HOLD" && it.direction == "INFLOW" && it.currency.equals(activityAccount.currency,true) }.sumOf { it.amountMinor }
                        else InvestmentTracking.householdRows(activityRows,accounts).filter { it.status == "POSTED" && it.kind == "INCOME" }.sumOf { txCad(it) }
                    val activitySpend = if (activityAccount != null)
                        activityRows.filter { (!activityAccount.valueTracked || InvestmentTracking.isFunding(it)) && it.status == "POSTED" && it.kind != "HOLD" && it.direction == "OUTFLOW" && it.currency.equals(activityAccount.currency,true) }.sumOf { it.amountMinor }
                        else InvestmentTracking.householdRows(activityRows,accounts).filter { it.status == "POSTED" && (it.kind == "PURCHASE" || it.kind == "FEE") }.sumOf { txCad(it) } -
                            InvestmentTracking.householdRows(activityRows,accounts).filter { it.status == "POSTED" && it.kind == "REFUND" }.sumOf { txCad(it) }
                    Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                        Column(Modifier.padding(UiPalette.space(16,10)), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(monthName.uppercase(Locale.CANADA),color=UiPalette.muted,fontSize=10.sp,fontFamily=FontFamily.Monospace)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(if (activityAccount != null) "MONEY IN" else "INCOME", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                    Text(if (activityAccount != null) moneyForCurrency(activityIncome,activityAccount.currency) else money.format(activityIncome / 100.0), color = UiPalette.accent, fontSize = 17.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(if (activityAccount != null) "MONEY OUT" else "EXPENSES", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                    Text(if (activityAccount != null) moneyForCurrency(activitySpend,activityAccount.currency) else money.format(activitySpend / 100.0), color = UiPalette.text, fontSize = 17.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("ACTIVITY", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                    Text(ActivityEntries.group(activityRows, transactions).size.toString(), color = UiPalette.text, fontSize = 17.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
                    }
                    "transfers" -> {
                item(key="activity-transfers-1") {
                    OutlinedButton(onClick = { showTransferMatchDialog = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text("FIND TRANSFER MATCHES", fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = .5.sp)
                    }
                }
                    }
                    "duplicates" -> {
                item(key="activity-duplicates-1") {
                    OutlinedButton(onClick = {openDuplicateScan()}, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text("DUPLICATES · $duplicateCount REVIEW · $autoMergeCount AUTO MERGED", fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = .5.sp)
                    }
                }
                    }
                    "filters" -> {
                item(key="activity-filters-1") {
                    Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                        OutlinedTextField(
                            value = searchText, onValueChange = { searchText = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("Search merchant, account, tag or note") }, singleLine = true,
                            leadingIcon = { Text("⌕", color = UiPalette.muted, fontSize = 22.sp) },
                            trailingIcon = { if (searchText.isNotEmpty()) TextButton(onClick = { searchText = "" }) { Text("CLEAR", color = UiPalette.accent, fontSize = 9.sp) } },
                            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent,
                                focusedLabelColor = UiPalette.accent, unfocusedLabelColor = UiPalette.muted,
                                focusedTextColor = UiPalette.text, unfocusedTextColor = UiPalette.text
                            )
                        )
                    }
                }
                item(key="activity-filters-2") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(displayedActivity.size.toString() + if (hasSearchFilters) " MATCHES" else " ITEMS", color = UiPalette.secondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                            Text(if (hasSearchFilters) "Filtered results" else "For " + monthName, color = UiPalette.muted, fontSize = 10.sp)
                        }
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            TextButton(onClick = { showAdvancedFilters = !showAdvancedFilters }, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)) {
                                Text(if (showAdvancedFilters) "FILTERS −" else "FILTERS +", color = UiPalette.accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            }
                            TextButton(onClick = {
                                searchText = ""; selectedCategory = null; minAmountText = ""; maxAmountText = ""; dateFromText = ""; dateToText = ""
                                filterKind = "All types"; filterStatus = "All statuses"; filterAccount = "All accounts"; portfolioAccountId = null; sortOrder = "Newest first"
                            }, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)) { Text("RESET", color = UiPalette.muted, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                        }
                    }
                }
                if (showAdvancedFilters) {
                    item(key="activity-filters-3") {
                        Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                            Column(Modifier.padding(UiPalette.space(14,8)), verticalArrangement = Arrangement.spacedBy(UiPalette.space(10,6))) {
                                Text("REFINE RESULTS", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.4.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(value = minAmountText, onValueChange = { minAmountText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, modifier = Modifier.weight(1f), label = { Text("Min amount ($)") }, singleLine = true)
                                    OutlinedTextField(value = maxAmountText, onValueChange = { maxAmountText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, modifier = Modifier.weight(1f), label = { Text("Max amount ($)") }, singleLine = true)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(value = dateFromText, onValueChange = { dateFromText = it }, modifier = Modifier.weight(1f), label = { Text("From (YYYY-MM-DD)") }, singleLine = true)
                                    OutlinedTextField(value = dateToText, onValueChange = { dateToText = it }, modifier = Modifier.weight(1f), label = { Text("To (YYYY-MM-DD)") }, singleLine = true)
                                }
                                if ((dateFromText.isNotBlank() && fromMillis == null) || (dateToText.isNotBlank() && toMillis == null)) Text("Enter dates as YYYY-MM-DD.", color = UiPalette.danger, fontSize = 11.sp)
                                if ((minAmountText.isNotBlank() && minAmountMinor == null) || (maxAmountText.isNotBlank() && maxAmountMinor == null)) Text("Enter valid amounts, for example 25.50.", color = UiPalette.danger, fontSize = 11.sp)
                                if (minAmountMinor != null && maxAmountMinor != null && minAmountMinor > maxAmountMinor) Text("Minimum cannot exceed maximum.", color = UiPalette.danger, fontSize = 11.sp)
                                FilterDropdown("Category", selectedCategory ?: "All categories", listOf("All categories") + categories.map { it.name }) { selectedCategory = if (it == "All categories") null else it }
                                FilterDropdown("Transaction type", filterKind, listOf("All types", "PURCHASE", "INCOME", "REFUND", "FEE", "TRANSFER", "CARD_PAYMENT", "HOLD", "UNKNOWN")) { filterKind = it }
                                FilterDropdown("Status", filterStatus, listOf("All statuses", "POSTED", "PENDING", "REVIEW", "DUPLICATE_REVIEW")) { filterStatus = it }
                                FilterDropdown("Account / source", filterAccount, listOf("All accounts") + transactions.map { it.sourceAccount }.distinct().sorted()) { filterAccount = it; portfolioAccountId = null }
                                FilterDropdown("Sort results", sortOrder, listOf("Newest first", "Oldest first", "Highest amount", "Lowest amount")) { sortOrder = it }
                                TextButton(enabled=searchText.isNotBlank(),onClick={
                                    val q=FinanceSearch.interpret(searchText);searchText=q.merchant;minAmountText=q.minimum;maxAmountText=q.maximum;dateFromText=q.from;dateToText=q.to;filterKind=q.kind
                                }){Text("Interpret plain-language search")}
                                Text("Example: Costco over 100 last month. Recognized words are turned into editable filters.",fontSize=11.sp,color=UiPalette.muted)
                                TextButton(onClick={showSaveSearch=true}){Text("Save these filters")}
                                data.planning.searches.forEach{saved->
                                    Row(Modifier.fillMaxWidth()){
                                        TextButton(modifier=Modifier.weight(1f),onClick={
                                            searchText=saved.query; selectedCategory=saved.category.ifBlank{null};filterKind=saved.kind;filterStatus=saved.status;filterAccount=saved.account
                                            portfolioAccountId=null;minAmountText=saved.min;maxAmountText=saved.max;dateFromText=saved.fromDay;dateToText=saved.toDay;sortOrder=saved.order
                                        }){Text(saved.name)}
                                        TextButton(onClick={viewModel.savePlanning{viewModel.planningDao.deleteSavedSearch(saved.name)}}){Text("Remove")}
                                    }
                                }
                            }
                        }
                    }
                }
                if (hasSearchFilters && matchingTransactions.isNotEmpty()) {
                    item(key="activity-filters-4") { OutlinedButton(onClick = { bulkSelection=null; showBulkCategoryDialog = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                        Text("BULK EDIT CATEGORY / TYPE  ·  " + matchingTransactions.size, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = .6.sp)
                    } }
                }
                    }
                    "calendar" -> item(key="activity-calendar"){MonthCalendarPanel(selectedMonth,data,usdToCadRate,inrToCadRate,portfolioAccountId,::openTransaction)}
                    "ledger" -> {
                if (displayedActivity.isEmpty()) {
                    item(key="activity-ledger-1") {
                        Surface(Modifier.fillMaxWidth(), color = UiPalette.panel, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                            Column(Modifier.fillMaxWidth().padding(22.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(UiPalette.space(8,4))) {
                                Text("NO ACTIVITY FOUND", color = UiPalette.secondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                                Text("Try changing your search or filters, or import a bank CSV.", color = UiPalette.muted, fontSize = 12.sp)
                            }
                        }
                    }
                } else {
                    val chronological=sortOrder=="Newest first"||sortOrder=="Oldest first"
                    val activityGroups=if(chronological)displayedActivity.groupBy{StatementDates.localDay(it.primary.occurredAt).toString()}.entries.map{it.key to it.value}
                        else listOf("" to displayedActivity)
                    activityGroups.forEach{(day,entries)->
                    if(day.isNotBlank())stickyHeader(key="activity-day-"+day){
                        Surface(color=UiPalette.background,modifier=Modifier.fillMaxWidth()){
                            Text(day,Modifier.padding(horizontal=3.dp,vertical=UiPalette.space(7,3)),fontSize=11.sp,fontWeight=FontWeight.SemiBold,color=UiPalette.muted)
                        }
                    }
                    items(entries, key = { it.key }) { entry ->
                        val tx = entry.primary
                        if (entry.counterpart != null) {
                            val from = entry.from
                            val to = entry.to
                            Surface(Modifier.fillMaxWidth().combinedClickable(onClick={transferDetailId=tx.id},onLongClick={openReview(tx)},onLongClickLabel="Review transfer"),
                                color = UiPalette.panel, shape = RoundedCornerShape(15.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.accent.copy(alpha = .22f))) {
                                Row(Modifier.fillMaxWidth().padding(horizontal=UiPalette.space(12,8),vertical=UiPalette.space(9,5)),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                                        Text(if(tx.kind=="CARD_PAYMENT")"LINKED CARD PAYMENT" else "LINKED TRANSFER",fontSize=9.sp,color=UiPalette.accent,fontFamily=FontFamily.Monospace)
                                        Text(from.sourceAccount+" → "+to.sourceAccount,fontSize=13.sp,fontWeight=FontWeight.SemiBold,color=UiPalette.text,maxLines=2)
                                        Text("− "+(if(from.currency!=to.currency)moneyForCurrency(from.amountMinor,from.currency)+" · " else "")+from.merchant+" · "+StatementDates.localDay(from.occurredAt),
                                            color=UiPalette.secondary,fontSize=10.sp)
                                        Text("+ "+(if(from.currency!=to.currency)moneyForCurrency(to.amountMinor,to.currency)+" · " else "")+to.merchant+" · "+StatementDates.localDay(to.occurredAt),
                                            color=UiPalette.secondary,fontSize=10.sp)
                                    }
                                    Column(horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(1.dp)){
                                        Text(if(from.currency==to.currency)moneyForCurrency(tx.amountMinor,tx.currency) else "FX transfer",color=UiPalette.accent,fontSize=13.sp,fontWeight=FontWeight.SemiBold,fontFamily=FontFamily.Monospace)
                                        IconButton(onClick={openReview(tx)},modifier=Modifier.size(36.dp)){Icon(Icons.Filled.RateReview,"Review linked transfer",tint=UiPalette.accent,modifier=Modifier.size(19.dp))}
                                    }
                                }
                            }
                        } else Surface(Modifier.fillMaxWidth().combinedClickable(onClick={if(selectActivity)toggleActivity(tx.id) else openTransaction(tx)},onLongClick={openReview(tx)},onLongClickLabel="Quick review")
                            .reviewSwipe(!selectActivity,{openReview(tx)},{openTransaction(tx)}),
                            color = if(tx.id in selectedVisibleIds&&selectActivity)UiPalette.selected else UiPalette.panel, shape = RoundedCornerShape(15.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, if(tx.id in selectedVisibleIds&&selectActivity)UiPalette.accent else UiPalette.outline.copy(alpha = .06f))) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = UiPalette.space(10,7), vertical = UiPalette.space(13,4)), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                if(selectActivity)Checkbox(checked=tx.id in selectedVisibleIds,enabled=tx.id in selectableActivityIds,onCheckedChange={toggleActivity(tx.id)},modifier=Modifier.size(36.dp))
                                Surface(color = UiPalette.inset, shape = RoundedCornerShape(12.dp)) {
                                    Box(Modifier.size(UiPalette.space(42,32)), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                        TransactionCategoryIcon(tx.category, tx.kind)
                                    }
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiPalette.space(4,1))) {
                                    Text(tx.merchant, color = UiPalette.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text((if(FinancePlanning.validSplits(tx,splitsById[tx.id].orEmpty())) "Split categories" else tx.category) + "  ·  " + tx.sourceAccount, color = UiPalette.muted, fontSize = 10.sp, maxLines = 1)
                                    Text(sourceLabel(tx,data.notificationChannels[tx.id].orEmpty()),fontSize=10.sp,color=UiPalette.muted,maxLines=1)
                                    mergeCounts[tx.id]?.let{count->
                                        Text("$count merged "+(if(count==1)"source" else "sources"),color=UiPalette.accent,fontSize=10.sp,
                                            modifier=Modifier.clickable{if(!selectActivity)detailsId=tx.id else toggleActivity(tx.id)})
                                    }
                                    notesById[tx.id]?.tags?.takeIf{it.isNotBlank()}?.let{Text(it,color=UiPalette.accent,fontSize=10.sp,maxLines=1)}
                                    val purchase=data.planning.refunds.firstOrNull{it.refundId==tx.id}?.let{transactionById[it.purchaseId]}
                                    if(purchase!=null)Text("Refund of "+purchase.merchant,color=if(FinancePlanning.refundEligible(tx,purchase))UiPalette.accent else UiPalette.warning,fontSize=10.sp,maxLines=1)
                                    if(splitsById[tx.id].orEmpty().isNotEmpty()&&!FinancePlanning.validSplits(tx,splitsById[tx.id].orEmpty()))Text("Split needs review",color=UiPalette.warning,fontSize=10.sp)
                                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Text(SimpleDateFormat("MMM d, yyyy", Locale.CANADA).format(Date(tx.occurredAt)), color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                        if (tx.linkIgnored) Text("NO LINK NEEDED", color = UiPalette.accent, fontSize = 8.sp, fontFamily = FontFamily.Monospace, letterSpacing = .8.sp)
                                        else if (tx.kind in setOf("TRANSFER","CARD_PAYMENT")) Text("UNLINKED", color = UiPalette.warning, fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                                        if (tx.status != "POSTED") Text(if (tx.status == "DUPLICATE_REVIEW") "POSSIBLE DUPLICATE" else "REVIEW", color = UiPalette.danger, fontSize = 8.sp, fontFamily = FontFamily.Monospace, letterSpacing = .8.sp)
                                    }
                                }
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text((if (tx.direction == "INFLOW") "+" else "−") + moneyForCurrency(tx.amountMinor, tx.currency), color = if (tx.direction == "INFLOW") UiPalette.accent else UiPalette.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text(if(tx.status=="POSTED"&&tx.userConfirmed)"REVIEWED" else tx.status, color=UiPalette.muted,fontSize=8.sp,fontFamily=FontFamily.Monospace)
                                    IconButton(onClick={openReview(tx)},modifier=Modifier.size(38.dp)){
                                        Icon(if(tx.status=="POSTED"&&tx.userConfirmed)Icons.Filled.CheckCircle else Icons.Filled.RateReview,
                                            "Review ${tx.merchant}",tint=if(tx.userConfirmed&&tx.status=="POSTED")UiPalette.accent else UiPalette.warning,modifier=Modifier.size(20.dp))
                                    }
                                }
                            }
                        }
                    }
                    }
                }
                    }
                    "notice" -> {
                item(key="activity-notice-1") { Text("Captured records may need review. Transfers, card payments and pending holds are excluded from purchase totals.", color = UiPalette.muted, fontSize = 10.sp) }
                    }
                    else -> if(cardId.startsWith(ScreenLayouts.METRIC))item(key=activityScreen+"-"+cardId){
                        ExtraHomeCard(cardId.removePrefix(ScreenLayouts.METRIC),homeData,::openTransaction,::openAccountActivity,
                            {selectedTab="Budget"},{selectedTab="Portfolio"},householdLabel=true,showBudgetLink=true,showPortfolioLink=true)
                    }else Unit
                }}
            }
        }
        }
    }

    if (showTransferMatchDialog) {
        val rejected = data.transferDismissals.toSet()
        val suggestions = remember(transactions, rejected, showDismissedMatches) {
            if (showDismissedMatches) TransactionMatcher.suggestions(transactions).filter { (left,right) -> TransferDismissal.of(left.id,right.id) in rejected }
            else TransactionMatcher.suggestions(transactions, rejected)
        }
        AlertDialog(
            onDismissRequest = { showTransferMatchDialog = false },
            title = { Text(if (showDismissedMatches) "Dismissed transfer pairs" else "Possible transfer matches") },
            text = {
                LazyColumn(Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(UiPalette.space(10,6))) {
                    item {
                        Text("Link two existing transactions to show one transfer in Activity. Rejecting a pair keeps both records; no link needed confirms just that transaction.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { showDismissedMatches = !showDismissedMatches }) {
                            Text(if (showDismissedMatches) "Show possible matches" else "Show dismissed pairs (${rejected.size})")
                        }
                        if (suggestions.isEmpty()) Text(if (showDismissedMatches) "No dismissed pairs to restore." else "No likely cross-account pairs found.")
                    }
                    items(suggestions, key = { (a,b) -> "pair-${a.id}-${b.id}" }) { (left, right) ->
                        val from = if (left.direction == "OUTFLOW") left else right
                        val to = if (left.direction == "INFLOW") left else right
                        Surface(color = UiPalette.panel, shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))) {
                            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(moneyForCurrency(from.amountMinor, from.currency) + " · " + from.currency, color = UiPalette.accent, fontWeight = FontWeight.SemiBold)
                                Text(from.sourceAccount + " → " + to.sourceAccount, fontWeight = FontWeight.SemiBold)
                                Text("− " + from.merchant + " · " + StatementDates.localDay(from.occurredAt), fontSize = 12.sp)
                                Text("+ " + to.merchant + " · " + StatementDates.localDay(to.occurredAt), fontSize = 12.sp)
                                if (showDismissedMatches) {
                                    TextButton(onClick = { scope.launch {
                                        val pair = TransferDismissal.of(left.id,right.id)
                                        dao.deleteTransferDismissal(pair.leftId,pair.rightId)
                                    } }) { Text("Restore suggestion") }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { scope.launch {
                                            runCatching { dao.linkTransferPair(left.id, right.id) }
                                                .onSuccess { linked ->
                                                    if (linked) { showTransferMatchDialog = false; transferDetailId = left.id }
                                                    else dialogMessage = "This pair is no longer eligible. Refresh suggestions."
                                                }.onFailure { dialogMessage = it.message ?: "Could not link transactions." }
                                        } }) { Text("Link these two") }
                                        TextButton(onClick = { scope.launch {
                                            runCatching { dao.dismissTransferPair(left.id,right.id) }
                                                .onFailure { dialogMessage = it.message ?: "Could not dismiss pair." }
                                        } }) { Text("Not a match") }
                                    }
                                    TextButton(onClick = { showTransferMatchDialog = false; standaloneId = from.id }) { Text("No link needed: " + from.sourceAccount) }
                                    TextButton(onClick = { showTransferMatchDialog = false; standaloneId = to.id }) { Text("No link needed: " + to.sourceAccount) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTransferMatchDialog = false }) { Text("Done") } }
        )
    }

    transferDetailId?.let { id ->
        val row = transactionById[id]
        val other = row?.let { ActivityEntries.counterpart(it, transactionById) }
        AlertDialog(
            onDismissRequest = { transferDetailId = null },
            title = { Text(if (row?.kind == "CARD_PAYMENT") "Linked card payment" else "Linked transfer") },
            text = {
                Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(UiPalette.space(10,6))) {
                    if (row == null || other == null) Text("The linked records are unavailable or still updating. Close and reopen if needed.")
                    else {
                        val from = if (row.direction == "OUTFLOW") row else other
                        val to = if (row.direction == "INFLOW") row else other
                        Text(if(from.currency==to.currency)moneyForCurrency(row.amountMinor,row.currency) else moneyForCurrency(from.amountMinor,from.currency)+" → "+moneyForCurrency(to.amountMinor,to.currency), style = MaterialTheme.typography.headlineSmall, color = UiPalette.accent)
                        Text(from.sourceAccount + " → " + to.sourceAccount, fontWeight = FontWeight.SemiBold)
                        Text("One transfer in Activity; two posted account entries. Excluded from income and expense totals.", style = MaterialTheme.typography.bodySmall)
                        for (leg in listOf(from,to)) {
                            val account = accounts.firstOrNull { it.id == leg.accountId }
                            Card(colors = CardDefaults.cardColors(containerColor = UiPalette.raised)) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(if (leg.direction == "OUTFLOW") "FROM · ${leg.sourceAccount}" else "TO · ${leg.sourceAccount}", color = UiPalette.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                    Text(leg.merchant, fontWeight = FontWeight.SemiBold)
                                    Text("Transaction #" + leg.id + " · " + StatementDates.localDay(leg.occurredAt), style = MaterialTheme.typography.bodySmall)
                                    if (account != null) {
                                        val effect = AccountLedger.effect(account, leg)
                                        val impact = AccountLedger.signedMovement(account, leg)
                                        val treatment = if (leg.balanceTreatmentSnapshotAt == account.snapshotRecordedAt) leg.balanceTreatment else "AUTO"
                                        Text("Saved balance: " + moneyForCurrency(account.balanceMinor,account.currency) + " as of " + StatementDates.localDay(account.updatedAt), style = MaterialTheme.typography.bodySmall)
                                        Text("Current balance: " + moneyForCurrency(currentBalances[account.id] ?: account.balanceMinor, account.currency), fontWeight = FontWeight.SemiBold)
                                        Text(when (effect) {
                                            BalanceEffect.APPLIED -> "This entry changes the balance by " + (if (impact >= 0L) "+" else "−") + moneyForCurrency(kotlin.math.abs(impact),account.currency)
                                            BalanceEffect.COVERED_BY_SNAPSHOT -> "Not added again: treated as already included in the saved balance."
                                            else -> "This entry is not applied to the balance."
                                        }, color = if (effect == BalanceEffect.APPLIED) UiPalette.accent else UiPalette.warning, style = MaterialTheme.typography.bodySmall)
                                        FilterDropdown("Balance treatment", treatment, listOf("AUTO","APPLY","INCLUDED")) { selected ->
                                            scope.launch {
                                                runCatching { dao.reconcileLinkedSide(leg.id, requireNotNull(leg.transferGroupId), account.snapshotRecordedAt, selected) }
                                                    .onFailure { dialogMessage = it.message ?: "Could not update balance treatment." }
                                            }
                                        }
                                        Text("APPLY = not in your saved balance. INCLUDED = already counted. AUTO = use statement date. A new balance snapshot resets this choice.", style = MaterialTheme.typography.bodySmall)
                                    } else Text("Account unavailable.", color = MaterialTheme.colorScheme.error)
                                    TextButton(onClick = { transferDetailId = null; editingTransaction = leg; showTransactionDialog = true }) { Text("Edit this transaction") }
                                }
                            }
                        }
                        TextButton(onClick = { unlinkConfirmId = row.id; transferDetailId = null }) { Text("Unlink these transactions", color = MaterialTheme.colorScheme.error) }
                        TextButton(onClick = {
                            deletionRequest=DeleteRequest(listOf(row.id,other.id),"Delete linked transfer?")
                            transferDetailId=null
                        }) { Text("Delete both transactions",color=MaterialTheme.colorScheme.error) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { transferDetailId = null }) { Text("Done") } }
        )
    }

    unlinkConfirmId?.let { id ->
        AlertDialog(onDismissRequest = { unlinkConfirmId = null }, title = { Text("Unlink this pair?") },
            text = { Text("Both entries return to Review. Their automatic balance effects are removed until they are posted again, and this same pair will not be suggested automatically.") },
            confirmButton = { TextButton(onClick = { unlinkConfirmId = null; scope.launch {
                runCatching { dao.unlinkAndDismiss(id) }
                    .onFailure { dialogMessage = it.message ?: "Could not unlink." }
            } }) { Text("Unlink", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { unlinkConfirmId = null }) { Text("Cancel") } })
    }

    standaloneId?.let { id ->
        val tx = transactionById[id]
        if (tx != null) {
            val options = (if (tx.direction == "INFLOW") listOf("INCOME","REFUND") else listOf("PURCHASE","FEE")) + listOf("TRANSFER","CARD_PAYMENT")
            var kind by remember(id) { mutableStateOf(tx.kind.takeIf { it in options } ?: options.first()) }
            AlertDialog(onDismissRequest = { standaloneId = null }, title = { Text("No link needed") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(UiPalette.space(8,4))) {
                        Text(tx.sourceAccount + " · " + tx.merchant + " · " + moneyForCurrency(tx.amountMinor,tx.currency))
                        Text("Confirm this as a standalone transaction. Choose how it should count in your budget. Transfers/card payments remain excluded from income and expenses.", style = MaterialTheme.typography.bodySmall)
                        FilterDropdown("Count as", kind, options) { kind = it }
                        Text("It will not be matched automatically in the future. You can allow linking again in Edit transaction.", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = { TextButton(onClick = { standaloneId = null; scope.launch {
                    runCatching { dao.confirmNoLink(id,kind) }.onFailure { dialogMessage = it.message ?: "Could not confirm standalone transaction." }
                } }) { Text("Confirm no link") } },
                dismissButton = { TextButton(onClick = { standaloneId = null }) { Text("Cancel") } })
        }
    }

    if (showDuplicateDialog) {
        var mergeTab by remember { mutableStateOf(true) }
        var learningTab by remember { mutableStateOf(false) }
        var mergeLimit by remember { mutableStateOf(50) }
        val learnedRules=remember(data.duplicateMerges){data.duplicateMerges.filterNot{it.automatic}.mapNotNull{it.learnedRule()}.distinct()}
        val groups = remember(transactions,data.duplicateDismissals,data.notificationChannels,learnedRules) {
            DuplicateDetector.findCandidates(transactions,data.duplicateDismissals.toSet(),data.notificationChannels,learnedRules)
        }
        AlertDialog(
            onDismissRequest = { showDuplicateDialog = false },
            title = { Text("Duplicate center") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())
                ) {
                    OutlinedButton(onClick={openManualDuplicate()},modifier=Modifier.fillMaxWidth()){Text("Select two transactions manually")}
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                        if(mergeTab&&!learningTab)FilledTonalButton(onClick={mergeTab=true;learningTab=false},modifier=Modifier.weight(1f)){Text("Merged",fontSize=11.sp)}
                        else OutlinedButton(onClick={mergeTab=true;learningTab=false},modifier=Modifier.weight(1f)){Text("Merged",fontSize=11.sp)}
                        if(!mergeTab&&!learningTab)FilledTonalButton(onClick={mergeTab=false;learningTab=false},modifier=Modifier.weight(1f)){Text("Review",fontSize=11.sp)}
                        else OutlinedButton(onClick={mergeTab=false;learningTab=false},modifier=Modifier.weight(1f)){Text("Review",fontSize=11.sp)}
                        if(learningTab)FilledTonalButton(onClick={learningTab=true},modifier=Modifier.weight(1f)){Text("Rules",fontSize=11.sp)}
                        else OutlinedButton(onClick={learningTab=true},modifier=Modifier.weight(1f)){Text("Rules",fontSize=11.sp)}
                    }
                    if(learningTab){
                        DuplicateLearningPanel(data,dao)
                    }else if(mergeTab){
                        Text("Recently auto merged",fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                        Text("Open the originals or separate an incorrect match. A separated pair stays distinct. Exact source replays do not create extra records.",color=UiPalette.muted,fontSize=11.sp)
                        val automatic=data.duplicateMerges.filter{it.automatic}
                        val manual=data.duplicateMerges.filterNot{it.automatic}
                        if(automatic.isEmpty())Text("No automatic merges yet.",color=UiPalette.muted,fontSize=12.sp)
                        automatic.take(mergeLimit).forEach{merge->key(merge.id){
                            DuplicateMergeCard(viewModel,merge,transactionById[merge.keeperId]){showDuplicateDialog=false;detailsId=merge.keeperId}
                        }}
                        if(manual.isNotEmpty()){
                            Text("Manual merges",fontWeight=FontWeight.SemiBold,fontSize=13.sp)
                            manual.take(mergeLimit).forEach{merge->key(merge.id){
                                DuplicateMergeCard(viewModel,merge,transactionById[merge.keeperId]){showDuplicateDialog=false;detailsId=merge.keeperId}
                            }}
                        }
                        if(maxOf(automatic.size,manual.size)>mergeLimit)TextButton(onClick={mergeLimit+=50}){Text("Show more")}
                    }else{
                    Text("Uncertain matches remain visible in Activity and do not count toward posted totals until resolved. Linked transfers are not duplicates.",color=UiPalette.muted,fontSize=11.sp)
                    if (groups.isEmpty()) {
                        Text("No likely duplicates found.", color = UiPalette.accent, fontSize = 13.sp)
                    }
                    groups.forEach { group ->
                        Surface(
                            Modifier.fillMaxWidth(),
                            color = UiPalette.panel,
                            shape = RoundedCornerShape(14.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .08f))
                        ) {
                            Column(Modifier.padding(UiPalette.space(12,8)), verticalArrangement = Arrangement.spacedBy(UiPalette.space(8,4))) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text(if (group.confidence >= 78) "HIGH CONFIDENCE" else "REVIEW MATCH", color = if (group.confidence >= 78) UiPalette.accent else UiPalette.warning, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                    Text("${group.confidence}/100 score", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                                }
                                Text(group.reason, color = UiPalette.muted, fontSize = 10.sp)
                                group.transactions.forEachIndexed { index, tx ->
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text((if (index == 0) "KEEP CANDIDATE · " else "POSSIBLE COPY · ") + tx.merchant, color = UiPalette.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            tx.sourceAccount + " · " + SimpleDateFormat("MMM d, yyyy HH:mm", Locale.CANADA).format(Date(tx.occurredAt)) +
                                                " · " + moneyForCurrency(tx.amountMinor, tx.currency),
                                            color = UiPalette.muted, fontSize = 10.sp
                                        )
                                        val sourceApps=ca.personalbudget.local.reconcile.NotificationDuplicates.sources(tx,data.notificationChannels[tx.id].orEmpty())
                                        val sourceLabels=ca.personalbudget.local.capture.CaptureSources.options.filter{it.second in sourceApps}.map{it.first}
                                        if(sourceLabels.isNotEmpty())Text(sourceLabels.joinToString(" + "),color=UiPalette.accent,fontSize=10.sp)
                                        Text(tx.rawText.take(150), color = UiPalette.muted, fontSize = 9.sp, maxLines = 2)
                                        TextButton(
                                            enabled = tx.transferGroupId == null && tx.matchedTransactionId == null,
                                            onClick = { deletionRequest=DeleteRequest(listOf(tx.id),"Delete possible duplicate?",reverseCoveredDefault=false); showDuplicateDialog = false },
                                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                                        ) { Text("DELETE THIS RECORD", color = UiPalette.danger, fontSize = 9.sp) }
                                    }
                                    if (index < group.transactions.lastIndex) HorizontalDivider(color = UiPalette.outline.copy(alpha = .07f))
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
                                            runCatching { dao.mergeDuplicateRecords(keeper.id, mergedRaw, copies.map { it.id });dao.reconcileAutomaticDuplicates() }
                                                .onFailure { dialogMessage = it.message ?: "Could not merge" }
                                        }
                                    }, enabled = group.transactions.size > 1) { Text("MERGE", color = UiPalette.accent, fontSize = 10.sp) }
                                    TextButton(onClick = {
                                        scope.launch { runCatching { dao.keepDistinct(group.transactions.map { it.id }) }
                                            .onFailure { dialogMessage=it.message?:"Could not save duplicate decision." } }
                                    }) { Text(if (group.transactions.size == 1) "KEEP RECORD" else "KEEP DISTINCT", color = UiPalette.muted, fontSize = 10.sp) }
                                }
                            }
                        }
                    }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDuplicateDialog = false }) { Text("DONE") } }
        )
    }

    if(showManualDuplicate)ManualDuplicateDialog(data,dao,manualDuplicateFrom,manualDuplicateTarget,
        close={showManualDuplicate=false},
        onMerged={id,count->
            showManualDuplicate=false
            dialogMessage="Duplicate merged and archived."+(if(count>0)" Applied matching rules to $count additional existing records." else "")+
                " Open Activity → Duplicates → Merged to review or separate."
            showDuplicateDialog=true
        })

    deletionRequest?.let { request ->
        TransactionDeletionDialog(request,transactions,accounts,onDismiss={deletionRequest=null},onConfirm={reverseCovered,includeLinked,plan->
            deletionRequest=null
            scope.launch {
                runCatching { dao.deleteTransactions(request.ids,reverseCovered,includeLinked,plan) }
                    .onSuccess { count -> dialogMessage="Deleted $count transaction(s). Account balances recalculated." }
                    .onFailure { dialogMessage=it.message?:"Could not delete transactions." }
            }
        })
    }

    if (showBackupPassword) {
        AlertDialog(onDismissRequest = { showBackupPassword = false; backupPassword = "" },
            title = { Text("Export backup") },
            text = { Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Use a password of at least 10 characters for authenticated encryption. Leave blank only if you want an unencrypted JSON file.")
                OutlinedTextField(backupPassword,{backupPassword=it}, label={Text("Backup password (optional)")},
                    visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation(),singleLine=true)
            } },
            confirmButton = { TextButton(enabled=backupPassword.isBlank() || backupPassword.length>=10,onClick={
                showBackupPassword=false
                backupExportLauncher.launch(if (backupPassword.isBlank()) "PersonalBudget-backup.json" else "PersonalBudget-encrypted-backup.json")
            }) { Text("Choose destination") } },
            dismissButton={ TextButton(onClick={showBackupPassword=false;backupPassword=""}) { Text("Cancel") } })
    }
    restoreBackupUri?.let { uri ->
        AlertDialog(onDismissRequest = { restoreBackupUri = null }, title = { Text("Replace app data?") },
            text = { Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("This will replace current data only after the backup is validated. A recovery copy is saved first.")
                OutlinedTextField(restorePassword,{restorePassword=it},label={Text("Password (if encrypted)")},
                    visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation(),singleLine=true)
            } },
            confirmButton = { TextButton(onClick = { val selected=uri; val secret=restorePassword.toCharArray(); restorePassword=""; restoreBackupUri=null; scope.launch { runCatching { try { BackupStore.restore(context,selected,dao,secret) } finally { secret.fill('\u0000') } }.onSuccess {
                monthlyBudgetMinor = settingsPrefs.getLong("monthly_budget_minor",250000L)
                usdToCadText = settingsPrefs.getString("usd_to_cad_rate","").orEmpty()
                inrToCadText = settingsPrefs.getString("inr_to_cad_rate","").orEmpty()
                selectedCapturePackages = capturePrefs.getStringSet("allowed_packages",emptySet())?.toSet() ?: emptySet()
                dialogMessage=it
            }.onFailure { dialogMessage="Restore failed: ${it.message ?: "Unknown error"}" } } }) { Text("Replace and restore") } },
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
    if(showReviewInbox)ReviewInboxDialog(data,{showReviewInbox=false},{openReview(it,true)},
        {showReviewInbox=false;openDuplicateScan()},{showReviewInbox=false;showTransferMatchDialog=true},{showReviewInbox=false;showCaptureInbox=true})
    quickReviewId?.let{id->transactionById[id]?.let{tx->
        QuickReviewDialog(tx,data,dao,::closeReview,
            {quickReviewId=null;reviewFromInbox=false;openTransaction(tx)},
            {quickReviewId=null;reviewFromInbox=false;openDuplicateScan()},
            {quickReviewId=null;reviewFromInbox=false;if(tx.transferGroupId!=null)transferDetailId=tx.id else showTransferMatchDialog=true},
            tx.takeIf{it.transferGroupId==null&&it.matchedTransactionId==null&&!it.linkIgnored&&it.status !in setOf("DUPLICATE_REVIEW","PENDING")&&it.kind!="HOLD"}?.let{row->{quickReviewId=null;reviewFromInbox=false;standaloneId=row.id}},
            {openManualDuplicate(tx.id)},::closeReview,{rule->viewModel.advancedDao.saveCaptureRule(rule)})
    }}
    if(showGlobalSearch)GlobalSearchDialog(data,quickActions+
        listOf(ChromeAction("Budget"){selectedTab="Budget"},ChromeAction("Portfolio"){selectedTab="Portfolio"},ChromeAction("Accounts"){parentTab=selectedTab;selectedTab="Accounts"},
            ChromeAction("Bills and subscriptions"){parentTab=selectedTab;selectedTab="Bills & Subscriptions"},ChromeAction("Savings goals"){parentTab=selectedTab;selectedTab="Goals"},
            ChromeAction("Insights"){parentTab=selectedTab;selectedTab="Insights"}),
        {showGlobalSearch=false},{a->showGlobalSearch=false;openAccountActivity(a)},
        {cat->showGlobalSearch=false;selectedCategory=cat.name;parentTab=selectedTab;selectedTab="Category Detail"},
        {tx->showGlobalSearch=false;openReview(tx)})
    if(showCalendar)CalendarDialog(selectedMonth,data,usdToCadRate,inrToCadRate,{showCalendar=false}){tx->showCalendar=false;openReview(tx)}
    if(showReconcilePicker)AlertDialog(onDismissRequest={showReconcilePicker=false},title={Text("Reconcile account")},text={
        Column(Modifier.heightIn(max=350.dp).verticalScroll(rememberScrollState())){
            activeAccounts.forEach{a->TextButton(onClick={showReconcilePicker=false;reconcileId=a.id}){Text(a.name)}}
            if(activeAccounts.isEmpty())Text("No active accounts.")
        }
    },confirmButton={TextButton(onClick={showReconcilePicker=false}){Text("Cancel")}})
    if(showThemePicker)AlertDialog(onDismissRequest={showThemePicker=false},title={Text("App appearance")},text={
        Column(Modifier.heightIn(max=500.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text("Compact display",fontWeight=FontWeight.SemiBold);Text("Smaller cards, less spacing, same information",fontSize=11.sp,color=UiPalette.muted)}
                Switch(checked=UiPalette.dense,onCheckedChange={UiPalette.dense=it;settingsPrefs.edit().putBoolean("ui_dense",it).apply()})
            }
            HorizontalDivider()
            UiPalette.choices.forEach{(id,label)->
                Row(Modifier.fillMaxWidth().clickable{UiPalette.select(id);settingsPrefs.edit().putString("ui_theme",id).apply()}.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                    RadioButton(selected=UiPalette.theme==id,onClick={UiPalette.select(id);settingsPrefs.edit().putString("ui_theme",id).apply()});Text(label)
                }
            }
        }
    },confirmButton={TextButton(onClick={showThemePicker=false}){Text("Done")}})
    if(UiPalette.privateView)androidx.compose.ui.window.Dialog(onDismissRequest={UiPalette.privateView=false},
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false,dismissOnClickOutside=false,
            securePolicy=androidx.compose.ui.window.SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize(),color=UiPalette.background){
            Column(Modifier.fillMaxSize().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                Icon(Icons.Filled.VisibilityOff,"Privacy mode",Modifier.size(48.dp),tint=UiPalette.accent)
                Spacer(Modifier.height(16.dp));Text("Financial information hidden",fontSize=20.sp,fontWeight=FontWeight.Medium)
                Text("Nothing is changed or deleted.",color=UiPalette.muted,modifier=Modifier.padding(vertical=10.dp))
                Button(onClick={UiPalette.privateView=false}){Text("Reveal")}
            }
        }
    }
    editingLayout?.let{screen->
        if(screen in ScreenLayouts.screens)ScreenLayoutEditor(screen,layoutFor(screen),categories,accounts,settingsPrefs,compactFor(screen),data.planning.groupDefinitions,{editingLayout=null}){selection,compact->
            val normalized=ScreenLayouts.normalize(screen,selection,categories,data.planning.groupDefinitions)
            layouts=layouts+(screen to normalized)
            val edit=settingsPrefs.edit()
            ScreenLayouts.preferenceKey(screen)?.let{edit.putString(it,normalized.joinToString(","))}
            ScreenLayouts.compactKey(screen)?.let{compactLayouts=compactLayouts+(screen to compact);edit.putBoolean(it,compact)}
            edit.apply()
            editingLayout=null
        }
    }
    compactDetail?.let { (screen,metric) ->
        val custom=DashboardWidgets.decode(metric)
        if(custom!=null)CustomWidgetDetails(custom,homeData,{compactDetail=null},{tx->compactDetail=null;openTransaction(tx)},
            {account->compactDetail=null;openAccountActivity(account)})
        else AlertDialog(onDismissRequest={compactDetail=null},title={Text(HomeDashboard.options.first{it.id==metric}.title)},text={
            Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                ExtraHomeCard(metric,homeData,{tx->compactDetail=null;openTransaction(tx)},{account->compactDetail=null;openAccountActivity(account)},
                    {compactDetail=null;selectedTab="Budget"},{compactDetail=null;selectedTab="Portfolio"},
                    householdLabel=screen==ScreenLayouts.ACCOUNT_ACTIVITY,showBudgetLink=screen!="Budget",showPortfolioLink=screen!="Portfolio")
                if(screen=="Home"&&metric=="net_worth")TextButton(onClick={compactDetail=null;showExchangeRateDialog=true}){Text("Exchange rates")}
            }
        },confirmButton={TextButton(onClick={compactDetail=null}){Text("Close")}})
    }
    investmentTrackingId?.let { id -> accounts.firstOrNull { it.id == id }?.let { account ->
        InvestmentTrackingDialog(account, onDismiss = { investmentTrackingId = null }, onSave = { saved ->
            viewModel.savePlanning {
                require(dao.accountById(id) == account) { "Account changed; reopen the tracking editor." }
                dao.saveAccount(saved)
            }
            investmentTrackingId = null
        })
    } }
    if (showAccountDialog) {
        AccountEditor(
            existing = editingAccount,
            onDismiss = { showAccountDialog = false },
            onSave = { name, institution, type, currency, balanceMinor ->
                val old = editingAccount
                scope.launch {
                    if (old != null && !old.currency.equals(currency,true) && transactions.any { it.accountId == old.id }) {
                        dialogMessage = "Cannot change currency of an account with transactions. Create a new account instead."
                        return@launch
                    }
                    val stored = old?.let { previous -> dao.accountById(previous.id) }
                    if (stored?.valueTracked == true && (type != stored.type || currency != stored.currency || balanceMinor != stored.balanceMinor)) {
                        dialogMessage = "Use Update value / contributions to change tracking mode or the saved value."
                        return@launch
                    }
                    val saved = if (stored != null && old != null && balanceMinor == old.balanceMinor &&
                        stored.currency.equals(currency,true) && stored.type == type)
                        stored.copy(name = name, institution = institution)
                    else FinancialAccount(id = old?.id ?: java.util.UUID.randomUUID().toString(),
                        name = name, institution = institution, type = type, currency = currency, balanceMinor = balanceMinor,
                        notes = stored?.notes.orEmpty(),archived=stored?.archived?:false)
                    dao.saveAccount(saved)
                    if (old != null) dao.renameAccountTransactions(old.id,name)
                }
                showAccountDialog = false
            }
        )
    }

    if (showHoldingDialog) {
        HoldingEditor(
            existing = editingHolding,
            accounts = activeAccounts.filter { it.type == "INVESTMENT" },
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

    if (showImportHistory) {
        AlertDialog(
            onDismissRequest = { showImportHistory = false },
            title = { Text("Import history") },
            text = {
                Column(Modifier.heightIn(max = 490.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Undo removes only untouched new review records and reverses the unchanged balance snapshot. Existing matches remain.",
                        style = MaterialTheme.typography.bodySmall)
                    if (data.importBatches.isEmpty()) Text("No CSV imports recorded yet.")
                    data.importBatches.forEach { batch ->
                        Card(colors = CardDefaults.cardColors(containerColor = UiPalette.raised)) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(batch.accountName, fontWeight = FontWeight.SemiBold)
                                Text(SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.CANADA).format(Date(batch.importedAt)),
                                    style = MaterialTheme.typography.bodySmall)
                                Text("${batch.added} added · ${batch.matched} already known · ${batch.duplicateReview} possible duplicates")
                                if (batch.skipped > 0) Text("${batch.skipped} problem rows skipped", color = UiPalette.warning)
                                Text("${batch.linked} pairs linked · Balance " +
                                    if (batch.appliedSnapshotSignature != null) "updated" else "unchanged",
                                    style = MaterialTheme.typography.bodySmall)
                                if (batch.undoneAt != null) Text("Undone", color = UiPalette.accent)
                                else if (batch.added > 0 || batch.appliedSnapshotSignature != null) {
                                    TextButton(onClick = { undoBatchId = batch.id; showImportHistory = false },
                                        enabled = !operationBusy) { Text("Undo if safe") }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showImportHistory = false }) { Text("Close") } }
        )
    }
    undoBatchId?.let { id ->
        AlertDialog(onDismissRequest = { undoBatchId = null }, title = { Text("Undo CSV import?") },
            text = { Text("Only untouched review records can be removed. The app will refuse the entire undo if any record or balance changed. You can import the file again afterward.") },
            confirmButton = { TextButton(enabled = !operationBusy, onClick = { undoBatchId = null; viewModel.undoImport(id) }) { Text("Undo") } },
            dismissButton = { TextButton(onClick = { undoBatchId = null }) { Text("Cancel") } })
    }
    if (operationMessage != null) {
        AlertDialog(onDismissRequest = viewModel::clearMessage, title = { Text("Import & data integrity") },
            text = { Text(operationMessage.orEmpty()) },
            confirmButton = { TextButton(onClick = viewModel::clearMessage) { Text("OK") } })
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
            initialKind = newTransactionKind,
            categories = categories.map { it.name },
            accounts = activeAccounts + accounts.filter{it.archived&&it.id==editingTransaction?.accountId},
            onForeignLink = editingTransaction?.takeIf{row->row.kind in setOf("TRANSFER","CARD_PAYMENT")&&row.transferGroupId==null&&!row.linkIgnored&&row.status in setOf("POSTED","REVIEW")}?.let{row->{showTransactionDialog=false;foreignLinkId=row.id}},
            onDetails = editingTransaction?.let { row -> { showTransactionDialog=false; detailsId=row.id } },
            onManualDuplicate = editingTransaction?.takeIf{ca.personalbudget.local.reconcile.AutomaticDuplicates.manualEligible(it)}?.let{row->{openManualDuplicate(row.id)}},
            onViewLink = editingTransaction?.takeIf { it.transferGroupId != null }?.let { row -> {
                showTransactionDialog = false; transferDetailId = row.id
            } },
            onNoLink = editingTransaction?.takeIf { it.transferGroupId == null && it.matchedTransactionId == null &&
                it.status !in setOf("DUPLICATE_REVIEW","PENDING") && it.kind != "HOLD" && !it.linkIgnored }?.let { row -> {
                showTransactionDialog = false; standaloneId = row.id
            } },
            onAllowLink = editingTransaction?.takeIf { it.linkIgnored }?.let { row -> {
                showTransactionDialog = false
                scope.launch { runCatching { dao.allowTransferMatching(row.id) }.onFailure { dialogMessage = it.message ?: "Could not enable matching." } }
            } },
            onDismiss = { showTransactionDialog = false; newTransactionKind="PURCHASE" },
            onSave = { merchant, amountMinor, category, kind, remember, sourceAccountId, targetAccountId, direction, statusChoice, occurredAt ->
                scope.launch {
                    dao.insertCategory(Category(category))
                    val status = if (statusChoice == "Automatic") when (kind) { "TRANSFER", "CARD_PAYMENT", "UNKNOWN" -> "REVIEW"; "HOLD" -> "PENDING"; else -> "POSTED" } else statusChoice
                    val normalizedMerchant = merchant.trim()
                    val current = editingTransaction
                    newTransactionKind="PURCHASE"
                    val sourceAccount = accounts.firstOrNull { it.id == sourceAccountId }
                    val targetAccount = accounts.firstOrNull { it.id == targetAccountId }
                    runCatching {
                        if (current == null) {
                            val tx = Transaction(sourceAccount = sourceAccount?.name ?: "Unassigned",
                                accountId = sourceAccount?.id, merchant = CategoryEngine.cleanMerchant(normalizedMerchant),
                                amountMinor = amountMinor, currency = sourceAccount?.currency ?: "CAD", occurredAt = occurredAt,
                                rawText = "Manually added", status = status, kind = kind, category = category,
                                externalFingerprint = "manual:" + java.util.UUID.randomUUID(), userConfirmed = true, direction = direction)
                            if (kind in setOf("TRANSFER","CARD_PAYMENT") && sourceAccount != null && targetAccount != null) {
                                require(sourceAccount.id != targetAccount.id && sourceAccount.currency == targetAccount.currency) { "Choose two different accounts with the same currency." }
                                val counterpart = tx.copy(sourceAccount = targetAccount.name, accountId = targetAccount.id,
                                    currency = targetAccount.currency, direction = if (direction == "INFLOW") "OUTFLOW" else "INFLOW",
                                    externalFingerprint = "manual:" + java.util.UUID.randomUUID(), rawText = "Manual transfer counterpart")
                                dao.createManualTransfer(tx, counterpart)
                            } else {
                                val outcome = dao.ingest(tx, tx.externalFingerprint, "MANUAL", emptyList())
                                if (outcome.outcome == ca.personalbudget.local.reconcile.IngestOutcome.DUPLICATE_REVIEW)
                                    dialogMessage = "Possible duplicate. Review it using Find Duplicates before posting."
                                else if (outcome.outcome == ca.personalbudget.local.reconcile.IngestOutcome.MATCHED)
                                    dialogMessage = "Matched an existing transaction. No duplicate created."
                            }
                        } else {
                            require(sourceAccount == null || sourceAccount.currency.equals(current.currency,true)) { "Choose an account matching the transaction currency." }
                            dao.updateTransactionDetails(current.id, CategoryEngine.cleanMerchant(normalizedMerchant), amountMinor, kind, status, category, direction, occurredAt, sourceAccount?.id, sourceAccount?.name ?: "Unassigned", targetAccountId)
                            if(targetAccountId==null&&dao.transactionById(current.id)?.status in setOf("REVIEW","DUPLICATE_REVIEW","POSTED")){
                                dao.reconcileAutomaticDuplicates()
                                if(dao.transactionById(current.id)?.status=="DUPLICATE_REVIEW")dialogMessage="An uncertain duplicate remains visible in Activity. Review it in Duplicate center."
                            }
                            if (targetAccountId != null) transferDetailId = current.id
                        }
                    }.onSuccess { if (remember) dao.saveMerchantRule(MerchantRule(CategoryEngine.normalize(normalizedMerchant), category)) }.onFailure { dialogMessage = it.message ?: "Could not save transaction" }
                }
                showTransactionDialog = false
            },
            onDelete = editingTransaction?.let { tx ->
                {
                    deletionRequest=DeleteRequest(listOf(tx.id))
                    showTransactionDialog = false
                }
            }
        )
    }

    if (showBulkCategoryDialog) {
        val bulkRows=bulkSelection?.let{ids->transactions.filter{it.id in ids&&it.transferGroupId==null&&it.matchedTransactionId==null}}?:matchingTransactions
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
            title = { Text(if(bulkSelection==null)"Update chosen transactions" else "Update selected transactions") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text("Select only the fields you want to change. Every unchecked field stays exactly as it is for each transaction.")
                    Text(bulkRows.size.toString() + " chosen transactions", color = UiPalette.accent, fontWeight = FontWeight.SemiBold)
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
                    Divider(color = UiPalette.outline.copy(alpha = .08f))
                    TextButton(
                        onClick = {
                            deletionRequest=DeleteRequest(bulkRows.map { it.id },"Delete chosen transactions?")
                            showBulkCategoryDialog = false
                        },
                        enabled = bulkRows.isNotEmpty(),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("DELETE ALL " + bulkRows.size + " CHOSEN TRANSACTIONS") }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = hasBulkChanges && (!applyDate || parsedBulkDate != null) && bulkRows.isNotEmpty(),
                    onClick = {
                        val ids = bulkRows.map { it.id }
                        val targetAccount = accounts.firstOrNull { it.id == selectedAccountId }
                        val newAccountName = targetAccount?.name ?: "Unassigned"
                        scope.launch {
                            if (applyAccount && targetAccount != null && bulkRows.any { !it.currency.equals(targetAccount.currency,true) }) {
                                dialogMessage = "Some selected transactions have a different currency. Filter them first."
                                return@launch
                            }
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
                Column(verticalArrangement = Arrangement.spacedBy(UiPalette.space(8,4))) {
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
                    runCatching { dao.renameCategory(source, target) }
                        .onSuccess { dialogMessage = "Category renamed. Transactions and merchant rules were moved." }
                        .onFailure { dialogMessage = it.message ?: "Could not rename category" }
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
                    label = { Text("Default card budget (CAD)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val amount = Money.parse(budgetText)
                    if (amount != null && amount >= 0L) {
                        monthlyBudgetMinor = amount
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
            title = { Text("CAD exchange rates") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = usdToCadText,
                        onValueChange = { usdToCadText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } },
                        label = { Text("1 USD = ? CAD") },
                        singleLine = true
                    )
                    OutlinedTextField(value = inrToCadText, onValueChange = { inrToCadText = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' } }, label = { Text("1 INR = ? CAD") }, singleLine = true)
                    Text("Manual rates apply to foreign balances, investments and transactions. Missing rates are excluded from CAD totals.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val usd = usdToCadText.trim().replace(",", ".").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
                    val inr = inrToCadText.trim().replace(",", ".").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
                    if ((usd != null || usdToCadText.isBlank()) && (inr != null || inrToCadText.isBlank())) {
                        settingsPrefs.edit().apply {
                            if (usd == null) remove("usd_to_cad_rate") else putString("usd_to_cad_rate", usd.toString())
                            if (inr == null) remove("inr_to_cad_rate") else putString("inr_to_cad_rate", inr.toString())
                        }.apply()
                        showExchangeRateDialog = false
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showExchangeRateDialog = false }) { Text("Cancel") } }
        )
    }

    budgetCategory?.let { selected ->
        CategoryMonthEditor(viewModel,selectedMonth,selected,data.planning.limits.firstOrNull{it.month==selectedMonth.toString()&&it.category==selected.name}){budgetCategory=null}
    }
    foreignLinkId?.let{id->transactionById[id]?.let{row->
        val candidates=transactions.filter{TransactionMatcher.canLinkForeign(row,it)&&TransferDismissal.of(row.id,it.id) !in data.transferDismissals}
        AlertDialog(onDismissRequest={foreignLinkId=null},title={Text("Confirm FX transfer")},text={
            Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(row.sourceAccount+" · "+moneyForCurrency(row.amountMinor,row.currency))
                Text("Select the opposite, already imported transfer entry. Only confirm if both are the same movement; fees must be recorded separately. No estimated currency amount will be created.",fontSize=12.sp)
                if(candidates.isEmpty())Text("No eligible different-currency transfer entries within five days. Import or add the other leg first, with transfer type.")
                candidates.forEach{other->OutlinedButton(onClick={
                    scope.launch{runCatching{dao.linkTransferPair(row.id,other.id,true)}.onSuccess{ok->if(ok){foreignLinkId=null;transferDetailId=row.id}else dialogMessage="This pair is no longer eligible."}.onFailure{dialogMessage=it.message}}
                },modifier=Modifier.fillMaxWidth()){Text(other.sourceAccount+" · "+moneyForCurrency(other.amountMinor,other.currency)+" · "+StatementDates.localDay(other.occurredAt))}}
            }
        },confirmButton={TextButton(onClick={foreignLinkId=null}){Text("Cancel")}})
    }}
    reconcileId?.let{id->accounts.firstOrNull{it.id==id}?.let { account ->
        AccountReconciliationDialog(viewModel,account,currentBalances[id]?:account.balanceMinor,data.planning.checks.firstOrNull{it.accountId==id}){reconcileId=null}
    }}
    detailsId?.let{id->transactionById[id]?.let { tx -> TransactionDetailsDialog(viewModel,tx,data,{openManualDuplicate(tx.id)}){detailsId=null} }}
    deleteAccountId?.let{id->
        AlertDialog(onDismissRequest={deleteAccountId=null},title={Text("Delete account?")},text={Text("This disconnects its transactions, removes associated holdings and permanently erases its private vault details. Prefer archiving a closed account.")},confirmButton={TextButton(onClick={
            deleteAccountId=null;scope.launch{runCatching{dao.removeAccount(id);AccountVault.delete(context,id)}.onFailure{dialogMessage=it.message}}
        }){Text("Delete permanently",color=MaterialTheme.colorScheme.error)}},dismissButton={TextButton(onClick={deleteAccountId=null}){Text("Cancel")}})
    }
    if(priceChanges.isNotEmpty()){
        AlertDialog(onDismissRequest={priceChanges=emptyList()},title={Text("Review holding price updates")},text={
            Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("${priceChanges.size} matched holdings. These are supplied prices, not live quotes.")
                priceChanges.forEach{change->Text(change.old.name+" · "+change.old.currency+" "+change.price+" per unit");Text(moneyForCurrency(change.old.currentValueMinor,change.old.currency)+" → "+moneyForCurrency(change.newValue,change.old.currency))}
            }
        },confirmButton={TextButton(onClick={
            val approved=priceChanges;priceChanges=emptyList()
            viewModel.savePlanning{
                val latest=dao.observeHoldings().first().associateBy{it.id}
                require(approved.all{latest[it.old.id]==it.old}){"A holding changed; review the price file again."}
                approved.forEach{dao.saveHolding(it.old.copy(currentValueMinor=it.newValue,updatedAt=System.currentTimeMillis()))}
            }
        }){Text("Apply prices")}},dismissButton={TextButton(onClick={priceChanges=emptyList()}){Text("Cancel")}})
    }
    if(confirmRecovery){
        AlertDialog(onDismissRequest={confirmRecovery=false},title={Text("Replace data from device recovery?")},text={Text("All current app data will be replaced by the recorded recovery copy. A protected pre-restore recovery is saved first.")},confirmButton={TextButton(onClick={
            confirmRecovery=false;scope.launch{runCatching{BackupStore.restoreDeviceRecovery(context,dao,usePreRestore)}.onSuccess{
                monthlyBudgetMinor=settingsPrefs.getLong("monthly_budget_minor",250000L);usdToCadText=settingsPrefs.getString("usd_to_cad_rate","").orEmpty();inrToCadText=settingsPrefs.getString("inr_to_cad_rate","").orEmpty();dialogMessage=it
            }.onFailure{dialogMessage=it.message}}
        }){Text("Restore")}},dismissButton={TextButton(onClick={confirmRecovery=false}){Text("Cancel")}})
    }
    if(showSaveSearch){
        var name by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={showSaveSearch=false},title={Text("Save filter preset")},text={OutlinedTextField(name,{name=it},label={Text("Preset name")})},
            confirmButton={TextButton(enabled=name.isNotBlank(),onClick={
                val value=SavedSearch(name.trim(),searchText,selectedCategory.orEmpty(),filterKind,filterStatus,filterAccount,minAmountText,maxAmountText,dateFromText,dateToText,sortOrder)
                viewModel.savePlanning{viewModel.planningDao.saveSavedSearch(value)};showSaveSearch=false
            }){Text("Save / replace")}},dismissButton={TextButton(onClick={showSaveSearch=false}){Text("Cancel")}})
    }
    if(showCaptureInbox)CaptureInboxDialog(viewModel,{showCaptureInbox=false},{showCaptureInbox=false;selectedTab="Transactions"},{id->transactionById[id]?.let{openReview(it)}})
    if(showCaptureRules)CaptureRulesDialog(viewModel,data){showCaptureRules=false}
    if(showGmailImport)GmailLabelDialog(viewModel,data){showGmailImport=false}
    if(showIntegrity){
        val accountIds=accounts.map{it.id}.toSet()
        val issues=listOf(
            "Transactions without a valid account" to transactions.count{it.accountId !in accountIds},
            "Possible duplicates" to transactions.count{it.status=="DUPLICATE_REVIEW"},
            "Unreviewed records" to transactions.count{it.status=="REVIEW"},
            "Broken linked transfer entries" to transactions.count{it.transferGroupId!=null&&ActivityEntries.counterpart(it,transactionById)==null},
            "Stale category splits" to splitsById.count{(id,parts)->transactionById[id]?.let{!FinancePlanning.validSplits(it,parts)}?:true},
            "Stale refund references" to data.planning.refunds.count{link->val refund=transactionById[link.refundId];val purchase=transactionById[link.purchaseId];refund==null||purchase==null||!FinancePlanning.refundEligible(refund,purchase)},
            "Unreconciled account checks" to data.planning.checks.count{it.difference!=0L}
        )
        AlertDialog(onDismissRequest={showIntegrity=false},title={Text("Data integrity check")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Read-only review. No transactions or balances are changed.")
            issues.forEach{(label,count)->Text("$label: $count",color=if(count>0)UiPalette.warning else UiPalette.accent)}
        }},confirmButton={TextButton(onClick={showIntegrity=false;selectedTab="Transactions"}){Text("Open Activity")}},dismissButton={TextButton(onClick={showIntegrity=false}){Text("Close")}})
    }
    if(showCategorySuggestions) {
        CategorySuggestionsDialog(viewModel,data){showCategorySuggestions=false}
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
                Text("Select one or more categories. Moving/deleting reassigns their transactions and merchant rules, so history is preserved.", color = UiPalette.muted, fontSize = 11.sp)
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
                            Text(category.name, color = UiPalette.text, fontSize = 13.sp)
                            Text("${transactionCounts[category.name] ?: 0} transactions", color = UiPalette.muted, fontSize = 10.sp)
                        }
                        if (category.monthlyBudgetMinor > 0L) {
                            Text(moneyForCurrency(category.monthlyBudgetMinor, "CAD") + "/mo", color = UiPalette.accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                HorizontalDivider(color = UiPalette.outline.copy(alpha = .08f))
                if (selectedNames.size == 1) {
                    Text("RENAME CATEGORY", color = UiPalette.accent, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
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
                Text("MERGE / DELETE SELECTED", color = UiPalette.accent, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp)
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
                Text("This removes the selected category labels after moving their transactions and merchant rules to the destination. Uncategorized is kept as a safe destination. Select all to remove every other category.", color = UiPalette.muted, fontSize = 10.sp)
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
    Text(label, color = UiPalette.accent, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
}

@Composable
private fun SettingsActionRow(title: String, description: String, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick), color = UiPalette.panel, shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .06f))) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = UiPalette.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(description, color = UiPalette.muted, fontSize = 10.sp)
            }
            Text("›", color = UiPalette.muted, fontSize = 22.sp)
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
    Icon(icon, contentDescription = category, tint = if (kind == "INCOME") UiPalette.accent else UiPalette.secondary, modifier = Modifier.size(21.dp))
}

@Composable
internal fun SpendingTrendLine(values: List<Long>) {
    val minValue = minOf(values.minOrNull() ?: 0L,0L).toDouble()
    val maxValue = maxOf(values.maxOrNull() ?: 1L,1L).toDouble()
    Canvas(Modifier.fillMaxWidth().height(112.dp)) {
        val pts = values.mapIndexed { i, v -> androidx.compose.ui.geometry.Offset(if (values.size <= 1) size.width / 2 else size.width * i / (values.size - 1).toFloat(), size.height - (((v-minValue)/(maxValue-minValue)).toFloat() * size.height * .78f) - size.height * .08f) }
        for (i in 1..3) { val y = size.height * i / 4f; drawLine(UiPalette.outline.copy(alpha = .07f), androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx()) }
        if (pts.size > 1) {
            val area = Path().apply { moveTo(pts.first().x, size.height); lineTo(pts.first().x, pts.first().y); pts.drop(1).forEach { lineTo(it.x, it.y) }; lineTo(pts.last().x, size.height); close() }
            drawPath(area, UiPalette.accent.copy(alpha = .07f), style = Fill)
            val line = Path().apply { moveTo(pts.first().x, pts.first().y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
            drawPath(line, UiPalette.accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            pts.forEach { drawCircle(UiPalette.accent, 3.dp.toPx(), it) }
        }
    }
}

@Composable
private fun TransactionEditor(
    initialKind: String = "PURCHASE",
    existing: Transaction?,
    categories: List<String>,
    accounts: List<FinancialAccount>,
    onDetails: (() -> Unit)?,
    onManualDuplicate: (() -> Unit)?,
    onForeignLink: (() -> Unit)?,
    onViewLink: (() -> Unit)?,
    onNoLink: (() -> Unit)?,
    onAllowLink: (() -> Unit)?,
    onDismiss: () -> Unit,
    onSave: (String, Long, String, String, Boolean, String?, String?, String, String, Long) -> Unit,
    onDelete: (() -> Unit)?
) {
    var merchant by remember(existing?.id) { mutableStateOf(existing?.merchant.orEmpty()) }
    var amount by remember(existing?.id) { mutableStateOf(existing?.let { "%.2f".format(Locale.CANADA, it.amountMinor / 100.0) } ?: "") }
    var category by remember(existing?.id) { mutableStateOf(existing?.category ?: "Other") }
    var kind by remember(existing?.id) { mutableStateOf(existing?.kind ?: initialKind) }
    var rememberRule by remember(existing?.id) { mutableStateOf(false) }
    var direction by remember(existing?.id) { mutableStateOf(existing?.direction ?: "OUTFLOW") }
    var statusChoice by remember(existing?.id) { mutableStateOf(existing?.status ?: "Automatic") }
    var occurredAtText by remember(existing?.id) { mutableStateOf(existing?.occurredAt?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it)) } ?: SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())) }
    var statusMenu by remember { mutableStateOf(false) }
    var accountId by remember(existing?.id) { mutableStateOf(if (existing != null) existing.accountId else accounts.firstOrNull()?.id) }
    var targetAccountId by remember(existing?.id, accounts) { mutableStateOf<String?>(null) }
    var accountMenu by remember { mutableStateOf(false) }
    var targetMenu by remember { mutableStateOf(false) }
    var categoryMenu by remember { mutableStateOf(false) }
    var categorySearch by remember { mutableStateOf("") }
    val kinds = listOf("PURCHASE", "INCOME", "REFUND", "FEE", "TRANSFER", "CARD_PAYMENT", "HOLD", "UNKNOWN")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add transaction" else "Edit transaction") },
        text = {
            Column(modifier = Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(UiPalette.space(8,4))) {
                if(onForeignLink!=null)OutlinedButton(onClick=onForeignLink,modifier=Modifier.fillMaxWidth()){Text("Link different-currency transfer")}
                if (onDetails != null) OutlinedButton(onClick=onDetails,modifier=Modifier.fillMaxWidth()){Text("Details · merged sources, splits & notes")}
                if(onManualDuplicate!=null)OutlinedButton(onClick=onManualDuplicate,modifier=Modifier.fillMaxWidth()){Text("Mark as duplicate of…")}
                if (onViewLink != null) {
                    Text("This transaction is linked. Unlink before changing its financial fields.", color = UiPalette.warning, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = onViewLink, modifier = Modifier.fillMaxWidth()) { Text("View linked transaction & balance") }
                }
                if (onNoLink != null) OutlinedButton(onClick = onNoLink, modifier = Modifier.fillMaxWidth()) { Text("No link needed") }
                if (onAllowLink != null) OutlinedButton(onClick = onAllowLink, modifier = Modifier.fillMaxWidth()) { Text("Allow linking again") }
                if(existing!=null&&(existing.rawText.startsWith("[Notification]")||existing.rawText.startsWith("[Gmail]"))) {
                    Text("Original alert",style=MaterialTheme.typography.labelLarge)
                    Text(existing.rawText.take(1800),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(existing.status in setOf("REVIEW","DUPLICATE_REVIEW"))Text("Verify the amount, direction, account and type before posting.",style=MaterialTheme.typography.bodySmall,color=UiPalette.warning)
                }
                OutlinedTextField(value = merchant, onValueChange = { merchant = it }, label = { Text("Merchant / description") }, singleLine = true)
                val suggestedCategory = remember(merchant) { CategoryEngine.categorize(merchant) }
                if (suggestedCategory != "Other" && suggestedCategory != category && suggestedCategory in categories) {
                    TextButton(onClick = { category = suggestedCategory }) { Text("Suggested category: $suggestedCategory") }
                }
                Box {
                    OutlinedButton(onClick = { accountMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Account: " + (accounts.firstOrNull { it.id == accountId }?.name ?: "Unassigned"))
                    }
                    DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                        accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { accountId = a.id; accountMenu = false }) }
                        DropdownMenuItem(text = { Text("Unassigned") }, onClick = { accountId = null; accountMenu = false })
                    }
                }
                if (kind in setOf("TRANSFER", "CARD_PAYMENT") && existing?.transferGroupId == null && existing?.linkIgnored != true) {
                    Box {
                        OutlinedButton(onClick = { targetMenu = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Other account: " + (accounts.firstOrNull { it.id == targetAccountId }?.name ?: "Select when known"))
                        }
                        DropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                            DropdownMenuItem(text = { Text("No other account selected") }, onClick = { targetAccountId = null; targetMenu = false })
                            accounts.filter { it.id != accountId && it.currency == accounts.firstOrNull { source -> source.id == accountId }?.currency }.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { targetAccountId = a.id; targetMenu = false }) }
                        }
                    }
                    Text(if (existing == null) "Choose the other account to create two linked entries. Leave unselected to review later."
                        else "Choose the other account only if its entry is missing. Saving will create the opposite entry; if a matching entry exists, use Find Transfer Matches.",
                        style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(value = amount, onValueChange = { amount = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text("Amount (" + (accounts.firstOrNull { it.id == accountId }?.currency ?: existing?.currency ?: "CAD") + ")") }, singleLine = true)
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
                        OutlinedTextField(value = categorySearch, onValueChange = { categorySearch = it }, label = { Text("Search categories") }, singleLine = true, modifier = Modifier.padding(8.dp))
                        (categories + category).distinctBy { it.lowercase(Locale.ROOT) }.filter { it.contains(categorySearch,true) }.sorted().forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { category = option; categoryMenu = false; categorySearch = "" })
                        }
                        if (categorySearch.isNotBlank() && categories.none { it.equals(categorySearch.trim(),true) })
                            DropdownMenuItem(text = { Text("Create: " + categorySearch.trim()) }, onClick = { category = categorySearch.trim(); categorySearch = ""; categoryMenu = false })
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
                val parsed = Money.parse(amount)
                val parsedDate = runCatching {
                    val chosen = LocalDate.parse(occurredAtText)
                    if (existing != null && chosen == StatementDates.localDay(existing.occurredAt)) existing.occurredAt
                    else if (chosen == LocalDate.now()) System.currentTimeMillis()
                    else chosen.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.getOrNull()
                if (merchant.isNotBlank() && parsed != null && parsed > 0L && category.isNotBlank() && parsedDate != null) {
                    onSave(merchant, parsed, category, kind, rememberRule, accountId,
                        targetAccountId.takeIf { kind in setOf("TRANSFER","CARD_PAYMENT") && existing?.transferGroupId == null && existing?.linkIgnored != true },
                        direction, statusChoice, parsedDate)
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
    val banks = listOf("Scotia", "TD", "CIBC", "RBC", "Wealthsimple", "SBI", "HDFC", "Other")
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var institution by remember(existing?.id) { mutableStateOf(existing?.institution?.ifBlank { "Other" } ?: "Other") }
    var type by remember(existing?.id) { mutableStateOf(existing?.type ?: "CHEQUING") }
    var currency by remember(existing?.id) { mutableStateOf(existing?.currency ?: "CAD") }
    var balance by remember(existing?.id) { mutableStateOf(existing?.let { "%.2f".format(Locale.CANADA, it.balanceMinor / 100.0) } ?: "") }
    var bankMenu by remember { mutableStateOf(false) }
    var moreTypes by remember { mutableStateOf(false) }
    val parsed = Money.parse(balance)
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
            Column(Modifier.heightIn(max = 550.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(UiPalette.space(10,6))) {
                Text("BANK OR FINANCIAL INSTITUTION", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                Box {
                    Surface(Modifier.fillMaxWidth().clickable { bankMenu = true }, color = UiPalette.raised, shape = RoundedCornerShape(13.dp), border = androidx.compose.foundation.BorderStroke(1.dp, UiPalette.outline.copy(alpha = .1f))) {
                        Row(Modifier.padding(UiPalette.space(12,8)), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(color = brand, shape = RoundedCornerShape(9.dp)) {
                                Box(Modifier.size(36.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                    Text(institution.take(2).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(institution, color = UiPalette.text, fontWeight = FontWeight.SemiBold)
                                Text("Choose institution", color = UiPalette.muted, fontSize = 10.sp)
                            }
                            Text("⌄", color = UiPalette.accent, fontSize = 20.sp)
                        }
                    }
                    DropdownMenu(expanded = bankMenu, onDismissRequest = { bankMenu = false }) {
                        banks.forEach { bank ->
                            DropdownMenuItem(text = { Text(bank) }, onClick = {
                                institution = bank
                                bankMenu = false
                                if (name.isBlank()) name = bank + " " + type.replace("_", " ").lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
                                if (existing?.valueTracked != true) {
                                    if (bank == "SBI" || bank == "HDFC") currency = "INR"
                                    else if (currency == "INR") currency = "CAD"
                                }
                            })
                        }
                    }
                }
                Text("ACCOUNT TYPE", color = UiPalette.muted, fontSize = 9.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.1.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("CHEQUING", "SAVINGS", "CREDIT_CARD").forEach { option ->
                        val selected = type == option
                        Surface(Modifier.weight(1f).clickable(enabled = existing?.valueTracked != true) { type = option }, color = if (selected) UiPalette.selected else UiPalette.raised, shape = RoundedCornerShape(10.dp), border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) UiPalette.accent else UiPalette.outline.copy(alpha = .08f))) {
                            Box(Modifier.padding(vertical = 11.dp, horizontal = 2.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Text(option.replace("_", " "), color = if (selected) UiPalette.accent else UiPalette.secondary, fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                TextButton(onClick = { moreTypes = !moreTypes }, contentPadding = PaddingValues(0.dp)) { Text(if (moreTypes) "Hide other types" else "Other types: cash, investment, loan, mortgage, property") }
                if (moreTypes) {
                    listOf("CASH", "INVESTMENT", "LOAN", "MORTGAGE", "PROPERTY").chunked(3).forEach { options ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        options.forEach { option ->
                            Surface(Modifier.clickable(enabled = existing?.valueTracked != true) { type = option }, color = if (type == option) UiPalette.selected else UiPalette.raised, shape = RoundedCornerShape(9.dp)) {
                                Text(option, color = if (type == option) UiPalette.accent else UiPalette.secondary, fontSize = 9.sp, modifier = Modifier.padding(9.dp))
                            }
                        }
                    }
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Account name") }, singleLine = true)
                OutlinedTextField(value = currency, onValueChange = { currency = it.uppercase(Locale.ROOT).filter { ch -> ch.isLetter() }.take(3) }, modifier = Modifier.fillMaxWidth(), label = { Text("Currency code") }, enabled = existing?.valueTracked != true, singleLine = true)
                OutlinedTextField(value = balance, onValueChange = { balance = it.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' || ch == '-' } }, modifier = Modifier.fillMaxWidth(), label = { Text(if (existing?.valueTracked == true) "Saved total market value" else if (type in setOf("CREDIT_CARD", "LOAN", "MORTGAGE")) "Amount owed" else "Current balance") }, enabled = existing?.valueTracked != true, singleLine = true)
                Text(if (existing?.valueTracked == true) "Update total value and contributions from the Portfolio account card." else "Enter the current balance as a snapshot; subsequent posted movements adjust it. Enter liabilities as positive amounts owed; investment balances exclude separately tracked holdings.", color = UiPalette.muted, fontSize = 10.sp)
            }
        },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank() && Money.validCurrency(currency) && parsed != null) onSave(name.trim(), institution, type, currency, parsed) }) { Text("Save") } },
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
    val costValue = Money.parse(cost)
    val currentValue = Money.parse(value)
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
                        listOf("STOCK", "ETF", "MUTUAL_FUND", "GIC", "BOND", "GOLD", "PROPERTY", "OTHER").forEach {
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
                    Money.validCurrency(currency) && costValue != null && currentValue != null && costValue >= 0 && currentValue >= 0) {
                    onSave(accountId, assetType, name.trim(), symbol.trim(), quantity, currency,
                        costValue, currentValue)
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

internal fun moneyForCurrency(amountMinor: Long, currency: String): String {
    return try {
        NumberFormat.getCurrencyInstance(Locale.CANADA).apply {
            this.currency = java.util.Currency.getInstance(currency)
        }.format(java.math.BigDecimal.valueOf(amountMinor,2))
    } catch (_: IllegalArgumentException) {
        currency + " " + java.math.BigDecimal.valueOf(amountMinor,2).toPlainString()
    }
}
