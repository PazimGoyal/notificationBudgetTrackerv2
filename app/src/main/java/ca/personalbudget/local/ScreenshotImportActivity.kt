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

  LaunchedEffect(uri) {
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
  val dateRegex = Regex("(?i)^(MON|TUE|WED|THU|FRI|SAT|SUN)?\\s*(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)\\s+\\d{1,2}(?:,?\\s+\\d{4})?$")
  val typeRegex = Regex("(?i)^(deposit|withdrawal|bill payment|transfer|purchase|payment|e-?transfer|card purchase)$")
  val moneyRegex = Regex("(?<![A-Za-z])[-+]?\\$?\\s*\\d[\\d,]*\\.\\d{2}(?!\\d)")
  val excluded = listOf("balance", "total value", "total balance", "account balance", "running balance", "available balance", "search", "last 30 days", "benefits", "cancel", "available", "pending")
  val numericLines = ordered.mapNotNull { line ->
   val match = moneyRegex.find(line.text.replace("o", "0", ignoreCase = true)) ?: return@mapNotNull null
   val value = match.value.replace("$", "").replace(",", "").replace(" ", "").toBigDecimalOrNull() ?: return@mapNotNull null
   if (value.abs() < java.math.BigDecimal("0.01")) null else Triple(line, value, match.value)
  }
  if (numericLines.isEmpty()) return emptyList()

  // Bank screenshots commonly show transaction amounts in one right-aligned column
  // and running balances in a farther-right column. Cluster by horizontal position.
  val xGroups = numericLines.map { it.first.left }.sorted().fold(mutableListOf<MutableList<Int>>()) { groups, x ->
   if (groups.isEmpty() || x - groups.last().average().toInt() > 55) groups.add(mutableListOf(x)) else groups.last().add(x)
   groups
  }
  val amountColumnX = when {
   xGroups.size >= 2 -> xGroups[xGroups.size - 2].average().toInt()
   else -> xGroups.last().average().toInt()
  }
  val amounts = numericLines.filter { kotlin.math.abs(it.first.left - amountColumnX) <= 70 }
   .sortedBy { it.first.top }
   .map { (line, value, raw) -> Triple(line.top, value.abs().movePointRight(2).toLong(), raw) }

  val descriptions = mutableListOf<Triple<Long, String, String>>() // date, type, description
  var activeDate = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
  var activeType = ""
  var description = ""
  var rowTop = 0
  fun flush() {
   if (activeType.isNotBlank() && description.isNotBlank()) descriptions.add(Triple(activeDate, activeType, description.trim()))
   activeType = ""
   description = ""
  }
  ordered.forEach { line ->
   val text = line.text.trim().replace(Regex("\\s+"), " ")
   if (dateRegex.matches(text)) {
    flush()
    val normalized = text.replace(Regex("(?i)^(MON|TUE|WED|THU|FRI|SAT|SUN)\\s+"), "")
    val withYear = if (Regex("\\d{4}").containsMatchIn(normalized)) normalized else normalized + ", " + Calendar.getInstance().get(Calendar.YEAR)
    runCatching { activeDate = SimpleDateFormat("MMM d, yyyy", Locale.US).parse(withYear)?.time ?: activeDate }
   } else if (typeRegex.matches(text)) {
    flush()
    activeType = text
    rowTop = line.top
   } else if (activeType.isNotBlank() && line.left < amountColumnX - 25 && !moneyRegex.containsMatchIn(text) && excluded.none { text.contains(it, true) }) {
    if (description.isNotBlank()) description += " "
    description += text
   }
  }
  flush()

  if (descriptions.isEmpty()) return emptyList()
  // Align transaction labels with the amount column by vertical order. If OCR exposes
  // multiple balance columns, the farther-right column has already been discarded.
  return descriptions.zip(amounts).mapNotNull { (label, amount) ->
   val (date, type, desc) = label
   val (top, cents, rawAmount) = amount
   val inflow = type.equals("Deposit", true) || type.equals("Income", true)
   val signed = rawAmount.trim().startsWith("-")
   val isCreditCard = accountType == "CREDIT_CARD"
   val direction = when {
    rawAmount.trim().startsWith("-") && isCreditCard -> "INFLOW"
    rawAmount.trim().startsWith("-") -> "OUTFLOW"
    rawAmount.trim().startsWith("+") && isCreditCard -> "OUTFLOW"
    rawAmount.trim().startsWith("+") -> "INFLOW"
    isCreditCard && listOf("refund", "payment", "credit", "cashback", "reversal").any { desc.contains(it, true) || type.contains(it, true) } -> "INFLOW"
    isCreditCard -> "OUTFLOW"
    inflow || listOf("payroll", "salary", "etransfer received", "e-transfer received", "refund", "interest", "cashback").any { desc.contains(it, true) } -> "INFLOW"
    else -> "OUTFLOW"
   }
   ImportedBankRow(date, type, desc, cents, direction, "$type · $desc · $rawAmount")
  }
   .distinctBy { "${it.date}|${it.description.lowercase(Locale.ROOT)}|${it.amountMinor}" }
 }

 private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
