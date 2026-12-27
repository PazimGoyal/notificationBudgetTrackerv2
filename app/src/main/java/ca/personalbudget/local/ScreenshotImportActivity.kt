package ca.personalbudget.local

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.Transaction
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class BankOcrLine(val text: String, val top: Int, val left: Int, val right: Int)
private data class ImportedBankRow(
    val date: Long,
    val type: String,
    val description: String,
    val amountMinor: Long,
    val direction: String,
    val raw: String
)

class ScreenshotImportActivity : ComponentActivity() {
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  val uri = if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM)
  setContent { MaterialTheme { ImportScreen(uri) } }
 }

 @Composable private fun ImportScreen(uri: Uri?) {
  val dao = remember { BudgetDatabase.get(this).transactions() }
  var account by remember { mutableStateOf("") }
  var accountType by remember { mutableStateOf("CHEQUING") }
  var ocrText by remember { mutableStateOf("") }
  var parsed by remember { mutableStateOf<List<ImportedBankRow>>(emptyList()) }
  var selectedRows by remember { mutableStateOf<Set<Int>>(emptySet()) }
  var status by remember { mutableStateOf("Reading shared screenshot…") }
  var busy by remember { mutableStateOf(true) }

  LaunchedEffect(uri, accountType) {
   if (uri == null) { status = "No image was shared."; busy = false }
   else try {
    val image = InputImage.fromFilePath(this@ScreenshotImportActivity, uri)
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image)
     .addOnSuccessListener { result ->
      ocrText = result.text
      val rows = parseBankRows(result.textBlocks.flatMap { block -> block.lines }.map { line ->
       val bounds = line.boundingBox
       BankOcrLine(line.text, bounds?.top ?: 0, bounds?.left ?: 0, bounds?.right ?: 0)
      }, accountType)
      parsed = rows
      selectedRows = rows.indices.toSet()
      status = if (rows.isEmpty()) "Text was read, but transaction rows could not be matched confidently. Review the extracted text below." else "Review the matched transactions before importing."
      busy = false
     }
     .addOnFailureListener { error -> status = "Image reading failed: " + (error.localizedMessage ?: "unknown error"); busy = false }
   } catch (error: Exception) { status = "Could not open image: " + (error.localizedMessage ?: "unknown error"); busy = false }
  }

  Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
   Text("Import bank screenshot", style = MaterialTheme.typography.headlineSmall)
   Text(status, style = MaterialTheme.typography.bodyMedium)
   OutlinedTextField(account, { account = it }, Modifier.fillMaxWidth(), label = { Text("Account name (e.g. CIBC Chequing)") }, singleLine = true)
   Text("ACCOUNT TYPE", style = MaterialTheme.typography.labelSmall)
   Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    FilterChip(selected = accountType == "CHEQUING", onClick = { accountType = "CHEQUING" }, label = { Text("Chequing / Savings") })
    FilterChip(selected = accountType == "CREDIT_CARD", onClick = { accountType = "CREDIT_CARD" }, label = { Text("Credit card") })
   }
   Text(if (accountType == "CHEQUING") "Chequing screenshots may include a running or total balance; those figures are not transactions." else "Credit-card purchases are charges. Negative credits, refunds and payments are money received by the card.", style = MaterialTheme.typography.bodySmall)
   if (parsed.isNotEmpty()) {
    Text("Matched transactions · ${parsed.size}", style = MaterialTheme.typography.titleMedium)
    Text("Select only the rows you want to import. Uncheck any incorrect OCR matches. Running balances should not be imported as transactions.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
     TextButton(onClick = { selectedRows = parsed.indices.toSet() }) { Text("Select all") }
     TextButton(onClick = { selectedRows = emptySet() }) { Text("Deselect all") }
     Text("${selectedRows.size} selected", style = MaterialTheme.typography.labelLarge)
    }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
     itemsIndexed(parsed) { index, row ->
      Card(Modifier.fillMaxWidth()) {
       Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(checked = index in selectedRows, onCheckedChange = { checked ->
         selectedRows = if (checked) selectedRows + index else selectedRows - index
        })
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
         Text(SimpleDateFormat("EEE, MMM d, yyyy", Locale.CANADA).format(Date(row.date)), style = MaterialTheme.typography.labelMedium)
         Text(row.description, style = MaterialTheme.typography.titleSmall)
         Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
          Text(row.type + " · " + if (row.direction == "INFLOW") "Deposit" else "Withdrawal", style = MaterialTheme.typography.bodySmall)
          Text((if (row.direction == "INFLOW") "+" else "−") + "$" + "%.2f".format(Locale.CANADA, row.amountMinor / 100.0), style = MaterialTheme.typography.titleMedium)
         }
        }
       }
      }
     }
    }
   } else {
    Text("Extracted text — edit if needed", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(ocrText, { ocrText = it }, Modifier.weight(1f).fillMaxWidth(), minLines = 8)
   }
   Button(enabled = !busy && account.isNotBlank() && selectedRows.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), onClick = {
    busy = true
    val rowsToImport = parsed.filterIndexed { index, _ -> index in selectedRows }
    Thread {
     var count = 0
     rowsToImport.forEach { row ->
      val fingerprint = hash(account.trim().lowercase(Locale.ROOT) + "|" + row.date + "|" + row.description.lowercase(Locale.ROOT) + "|" + row.amountMinor)
      val exists = kotlinx.coroutines.runBlocking { dao.findFingerprint(fingerprint) }
      if (exists == null) {
       kotlinx.coroutines.runBlocking {
        dao.insert(Transaction(
         sourceAccount = account.trim(), merchant = row.description, amountMinor = row.amountMinor,
         occurredAt = row.date, rawText = row.raw, status = "REVIEW",
         kind = if (row.direction == "INFLOW") "INCOME" else if (row.type.equals("Bill Payment", true)) "CARD_PAYMENT" else "PURCHASE",
         category = "Uncategorized", externalFingerprint = fingerprint,
         userConfirmed = false, direction = row.direction
        ))
       }
       count++
      }
     }
     runOnUiThread { status = "Imported ${count} transactions as REVIEW. Confirm categories and details in Transactions."; busy = false }
    }.start()
   }) { Text(if (busy) "Please wait…" else "Import ${selectedRows.size} selected rows") }
   OutlinedButton(onClick = { setResult(Activity.RESULT_CANCELED); finish() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Close") }
  }
 }

 private fun parseBankRows(input: List<BankOcrLine>, accountType: String): List<ImportedBankRow> {
  if (input.isEmpty()) return emptyList()
  val ordered = input.sortedWith(compareBy<BankOcrLine> { it.top }.thenBy { it.left })
  val dateRegex = Regex("(?i)^(?:(?:MON|TUE|WED|THU|FRI|SAT|SUN)[, ]+)?(?:JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)\\s+\\d{1,2}(?:,?\\s+\\d{4})?$|^\\d{1,2}[/-]\\d{1,2}(?:[/-]\\d{2,4})?$")
  val moneyRegex = Regex("(?<![A-Za-z])[-+]?\\$?\\s*\\d[\\d,]*\\.\\d{2}(?!\\d)")
  val excluded = listOf(
   "total balance", "account balance", "available balance", "running balance", "current balance",
   "total value", "minimum payment", "payment due", "credit limit", "available credit",
   "opening balance", "closing balance", "balance",
   "cashback summary", "cash back summary", "cashback balance", "cash back balance",
   "cashback earned", "cash back earned", "cashback available", "cash back available",
   "rewards balance", "total rewards", "rewards summary", "cashback dollars"
  )
  val todayYear = Calendar.getInstance().get(Calendar.YEAR)
  data class RowGroup(val date: Long, val lines: MutableList<BankOcrLine>)
  val groups = mutableListOf<RowGroup>()
  var activeDate = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
  var current: RowGroup? = null
  ordered.forEach { line ->
   val text = line.text.trim().replace(Regex("\\s+"), " ")
   if (dateRegex.matches(text)) {
    val normalized = text.replace(Regex("(?i)^(MON|TUE|WED|THU|FRI|SAT|SUN)[, ]+"), "")
    val patterns = listOf("MMM d, yyyy", "MMM d", "M/d/yyyy", "M-d-yyyy", "M/d/yy", "M-d-yy")
    val parsedDate = patterns.firstNotNullOfOrNull { pattern ->
     val dateText = if (pattern == "MMM d" && !normalized.contains(Regex("\\d{4}"))) normalized else if (pattern == "MMM d, yyyy" && !normalized.contains(Regex("\\d{4}"))) "$normalized, $todayYear" else normalized
     runCatching { SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }.parse(dateText)?.time }.getOrNull()
    }
    if (parsedDate != null) activeDate = parsedDate
    current = RowGroup(activeDate, mutableListOf())
    groups.add(current!!)
   } else {
    if (current == null) {
     // Do not treat preamble, account totals or card summary figures as transactions.
     return@forEach
    }
    val target = current!!
    val last = target.lines.lastOrNull()
    if (last != null && line.top - last.top > 82 && target.lines.any { moneyRegex.containsMatchIn(it.text) }) {
     current = RowGroup(activeDate, mutableListOf())
     groups.add(current!!)
    }
    current!!.lines.add(line)
   }
  }
  val results = mutableListOf<ImportedBankRow>()
  groups.forEach { group ->
   val lines = group.lines.filter { line ->
    val lower = line.text.lowercase(Locale.ROOT)
    lower.isNotBlank() && excluded.none { lower.contains(it) } &&
     !lower.contains("transactions") && !lower.contains("sort by") &&
     !lower.contains("search") && !lower.contains("filter") &&
     !lower.contains("statement balance")
   }
   if (lines.isEmpty()) return@forEach
   val monetary = lines.flatMap { line ->
    moneyRegex.findAll(line.text).map { match ->
     val raw = match.value
     val value = raw.replace("$", "").replace(",", "").replace(" ", "").toBigDecimalOrNull()
     if (value == null) null else Triple(line, value, raw)
    }.filterNotNull().toList()
   }
   if (monetary.isEmpty()) return@forEach
   // Chequing rows can show transaction amount followed by running balance; use the first.
   // Credit-card rows have no running balance column; use the transaction value in that row.
   val selected = if (accountType == "CHEQUING") monetary.first() else monetary.last()
   val signedValue = selected.second
   val amountMinor = signedValue.abs().movePointRight(2).toLong()
   if (amountMinor <= 0L) return@forEach
   val textParts = lines.map { line ->
    // Keep the merchant text even when OCR puts its amount on the same line.
    moneyRegex.replace(line.text, " ").trim()
   }.filter { text ->
    text.isNotBlank() && !dateRegex.matches(text) &&
     !text.matches(Regex("(?i)^(deposit|withdrawal|bill payment|transfer|purchase|payment|e-?transfer|card purchase|refund|credit|debit|posted|pending)$"))
   }
   val description = textParts.joinToString(" ").replace(Regex("\\s+"), " ").trim().trim('-', '•', '|', ':')
   if (description.isBlank()) return@forEach
   val rowText = (description + " " + lines.joinToString(" ") { it.text }).lowercase(Locale.ROOT)
   val explicitSign = selected.third.trim().startsWith("-") || selected.third.trim().startsWith("+")
   val negative = selected.third.trim().startsWith("-")
   val isCard = accountType == "CREDIT_CARD"
   val direction = when {
    explicitSign && isCard -> if (negative) "INFLOW" else "OUTFLOW"
    explicitSign -> if (negative) "OUTFLOW" else "INFLOW"
    isCard && listOf("refund", "payment", "credit", "cashback", "reversal").any { rowText.contains(it) } -> "INFLOW"
    isCard -> "OUTFLOW"
    listOf("deposit", "payroll", "salary", "etransfer received", "e-transfer received", "refund", "interest", "cashback", "credit").any { rowText.contains(it) } -> "INFLOW"
    else -> "OUTFLOW"
   }
   val kind = when {
    rowText.contains("refund") || rowText.contains("reversal") -> "Refund"
    rowText.contains("payment") -> "Bill Payment"
    rowText.contains("transfer") -> "Transfer"
    rowText.contains("deposit") || rowText.contains("payroll") || rowText.contains("salary") -> "Deposit"
    rowText.contains("fee") || rowText.contains("interest") -> "Fee"
    isCard -> "Card Purchase"
    direction == "INFLOW" -> "Deposit"
    else -> "Withdrawal"
   }
   val date = Calendar.getInstance().apply { timeInMillis = group.date; set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
   results.add(ImportedBankRow(date, kind, description, amountMinor, direction, "Account type=$accountType · " + lines.joinToString(" | ") { it.text } + " · selected=" + selected.third))
  }
  return results.distinctBy { "${it.date}|${it.description.lowercase(Locale.ROOT)}|${it.amountMinor}|${it.direction}" }
 }
 private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
