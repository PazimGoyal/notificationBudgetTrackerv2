package ca.personalbudget.local

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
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
import ca.personalbudget.local.data.CategoryEngine
import ca.personalbudget.local.data.StatementDates
import ca.personalbudget.local.reconcile.ImportReconciler
import ca.personalbudget.local.reconcile.IngestOutcome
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
  window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
  val uri = if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM)
  val pdf = intent.type == "application/pdf" || uri?.let { contentResolver.getType(it) == "application/pdf" } == true
  setContent { MaterialTheme { ImportScreen(uri,pdf) } }
 }

 @Composable private fun ImportScreen(uri: Uri?, pdf: Boolean) {
  val dao = remember { BudgetDatabase.get(this).transactions() }
  var account by remember { mutableStateOf("") }
  var accountType by remember { mutableStateOf("CHEQUING") }
  var dateOrder by remember { mutableStateOf("AUTO") }
  var yearText by remember { mutableStateOf(Calendar.getInstance().get(Calendar.YEAR).toString()) }
  var ocrText by remember { mutableStateOf("") }
  var parsed by remember { mutableStateOf<List<ImportedBankRow>>(emptyList()) }
  var selectedRows by remember { mutableStateOf<Set<Int>>(emptySet()) }
  var status by remember { mutableStateOf("Reading shared screenshot…") }
  var busy by remember { mutableStateOf(true) }

  // Read locally and keep preview-only: PDF OCR is not a certified bank parser.
  LaunchedEffect(uri, accountType, dateOrder,yearText) {
   busy=true;parsed=emptyList();selectedRows=emptySet()
   val year=yearText.toIntOrNull()?.takeIf{it in 1900..2100}
   if (uri == null || year==null) { status = if(year==null)"Enter a valid statement year." else "No document was shared."; busy = false }
   else try {
    status=if(pdf)"Reading PDF pages locally…" else "Reading shared screenshot…"
    val pages=readOcr(uri,pdf)
    ocrText=pages.joinToString("\n\n"){it.text}
    val rows=pages.flatMapIndexed { page, result ->
      parseBankRows(result.textBlocks.flatMap { block -> block.lines }.map { line ->
       val bounds = line.boundingBox
       BankOcrLine(line.text,bounds?.top ?: 0,bounds?.left ?: 0,bounds?.right ?: 0)
      },accountType,dateOrder,year,pdf).map{row->if(pdf)row.copy(raw="PDF page ${page+1} · "+row.raw)else row}
    }
    parsed=rows
    selectedRows=if(pdf)emptySet()else rows.indices.toSet()
    status=if(rows.isEmpty())"Text was read, but transaction rows could not be matched confidently. Use CSV or manual entry if your statement layout is unsupported." else if(pdf)"Review and explicitly select each accurate candidate. Check date, amount and direction against the statement." else "Review the matched transactions before importing."
   } catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
   catch(error:Exception){status="Document reading failed: "+(error.localizedMessage?:"Unknown error")}
   finally{busy=false}
  }

  Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
   Text(if(pdf)"Import PDF statement" else "Import bank screenshot", style = MaterialTheme.typography.headlineSmall)
   Text(status, style = MaterialTheme.typography.bodyMedium)
   OutlinedTextField(account, { account = it }, Modifier.fillMaxWidth(), label = { Text("Account name (e.g. CIBC Chequing)") }, singleLine = true)
   OutlinedTextField(yearText,{yearText=it.filter{ch->ch.isDigit()}.take(4)},Modifier.fillMaxWidth(),label={Text("Year for dates without a year")},singleLine=true)
   Text("Numeric date format", style = MaterialTheme.typography.labelSmall)
   Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    listOf("AUTO","DD/MM/YYYY","MM/DD/YYYY").forEach { order -> FilterChip(selected = dateOrder == order, onClick = { dateOrder = order }, label = { Text(order) }) }
   }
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
     if(!pdf)TextButton(onClick = { selectedRows = parsed.indices.toSet() }) { Text("Select all") }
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
    val rowsToImport = parsed.toList()
    val approvedIndices=selectedRows.toSet()
    val accountName=account.trim()
    val expectedAccountType=accountType
    Thread {
     try {
      val summary = kotlinx.coroutines.runBlocking { BudgetDatabase.get(this@ScreenshotImportActivity).withTransaction {
       val linkedAccount = dao.findAccountByName(accountName)
       require(linkedAccount?.archived!=true){"Restore the archived account before importing."}
       require(linkedAccount==null||(linkedAccount.type=="CREDIT_CARD")== (expectedAccountType=="CREDIT_CARD")){"Selected statement type does not match the saved account."}
       val rules = dao.getMerchantRules()
       val batchIds = mutableListOf<Long>()
       val occurrences = mutableMapOf<String,Int>()
       var count = 0; var matched = 0; var review = 0
       rowsToImport.forEachIndexed { index,row ->
        val merchant = CategoryEngine.cleanMerchant(row.description)
        val type = ca.personalbudget.local.reconcile.TransactionClassifier.classify(merchant, row.amountMinor / 100.0).kind
        val kind = if (type in setOf("TRANSFER","CARD_PAYMENT","REFUND","FEE")) type else if (row.direction == "INFLOW") "INCOME" else "PURCHASE"
        val tx = Transaction(sourceAccount = linkedAccount?.name ?: accountName, accountId = linkedAccount?.id,
         merchant = merchant, amountMinor = row.amountMinor, currency = linkedAccount?.currency ?: "CAD",
         occurredAt = row.date, rawText = row.raw, status = "REVIEW", kind = kind,
         category = CategoryEngine.categorize(merchant, rules), externalFingerprint = "", userConfirmed = false, direction = row.direction)
        val identity = ImportReconciler.rowIdentity(tx)
        val ordinal = (occurrences[identity] ?: 0) + 1
        occurrences[identity] = ordinal
        if(index !in approvedIndices)return@forEachIndexed
        val key = (if(pdf)"pdf:" else "screenshot:") + ImportReconciler.hash(identity + "|" + ordinal)
        val legacy = hash(accountName.lowercase(Locale.ROOT) + "|" + row.date + "|" + row.description.lowercase(Locale.ROOT) + "|" + row.amountMinor)
        val outcome = dao.ingest(if (ordinal > 1) tx.copy(status = "DUPLICATE_REVIEW") else tx, key, if (pdf) "PDF" else "SCREENSHOT", batchIds, if (!pdf && ordinal == 1) legacy else null)
        outcome.id?.let { batchIds.add(it) }
        when(outcome.outcome) {
         IngestOutcome.INSERTED -> count++
         IngestOutcome.DUPLICATE_REVIEW -> review++
         else -> matched++
        }
       }
       val linked = ca.personalbudget.local.reconcile.TransactionMatcher.linkUnambiguous(dao)
       "Imported $count; matched/skipped $matched; possible duplicates $review; linked transfers $linked. Review remaining records in Transactions."
      }}
      runOnUiThread { status = summary; busy = false }
     } catch (e: Exception) {
      runOnUiThread { status = "Import rolled back: " + (e.message ?: "Unknown error"); busy = false }
     }
    }.start()
   }) { Text(if (busy) "Please wait…" else "Import ${selectedRows.size} selected rows") }
   OutlinedButton(onClick = { setResult(Activity.RESULT_CANCELED); finish() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Close") }
  }
 }

 private suspend fun readOcr(uri:Uri,pdf:Boolean):List<Text> = withContext(Dispatchers.IO) {
  val recognizer=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
  suspend fun recognize(image:InputImage):Text=suspendCancellableCoroutine { continuation ->
   recognizer.process(image).addOnSuccessListener{if(continuation.isActive)continuation.resume(it)}
    .addOnFailureListener{if(continuation.isActive)continuation.resumeWithException(it)}
  }
  try {
   if(!pdf)listOf(recognize(InputImage.fromFilePath(this@ScreenshotImportActivity,uri)))
   else {
    // SAF content may be streamed; make a bounded seekable app-cache copy for PdfRenderer.
    val file=java.io.File.createTempFile("statement-",".pdf",cacheDir)
    try {
     contentResolver.openInputStream(uri)?.use{ input -> file.outputStream().use{out->
      val buffer=ByteArray(65536); var size=0L
      while(true){val count=input.read(buffer);if(count<0)break;size+=count;require(size<=25_000_000L){"PDF exceeds 25 MB. Split it into smaller statements."};out.write(buffer,0,count)}
     }}?:error("Cannot open PDF.")
     PdfRenderer(android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
      require(renderer.pageCount in 1..30){"Use a PDF of at most 30 pages."}
      val results=mutableListOf<Text>()
      for(i in 0 until renderer.pageCount)renderer.openPage(i).use { page ->
       val scale=1800.0/maxOf(page.width,page.height)
       val bitmap=Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
       try{bitmap.eraseColor(android.graphics.Color.WHITE);page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);results.add(withContext(kotlinx.coroutines.NonCancellable){recognize(InputImage.fromBitmap(bitmap,0))})}
       finally{bitmap.recycle()}
      }
      results
     }
    }finally{file.delete()}
   }
  }finally{recognizer.close()}
 }

 private fun parseBankRows(input: List<BankOcrLine>, accountType: String, dateOrder: String, todayYear: Int, pdf: Boolean): List<ImportedBankRow> {
  if (input.isEmpty()) return emptyList()
  val inline=Regex("""(?i)^((?:JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)\s+\d{1,2}(?:,?\s+\d{4})?|\d{1,2}[/-]\d{1,2}(?:[/-]\d{4})?)\s+(\S.*)$""")
  val expanded=if(pdf)input.flatMap{line->val match=inline.matchEntire(line.text.trim());if(match==null)listOf(line)else listOf(line.copy(text=match.groupValues[1]),line.copy(text=match.groupValues[2],left=line.left+1))}else input
  val ordered = expanded.sortedWith(compareBy<BankOcrLine> { it.top }.thenBy { it.left })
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
  data class RowGroup(val date: Long, val lines: MutableList<BankOcrLine>)
  val groups = mutableListOf<RowGroup>()
  var activeDate = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
  var current: RowGroup? = null
  ordered.forEach { line ->
   val text = line.text.trim().replace(Regex("\\s+"), " ")
   if (dateRegex.matches(text)) {
    val normalized = text.replace(Regex("(?i)^(MON|TUE|WED|THU|FRI|SAT|SUN)[, ]+"), "")
    val dateText = when {
     normalized.matches(Regex("""[A-Za-z]{3}\s+\d{1,2}$""")) -> "$normalized, $todayYear"
     normalized.matches(Regex("""\d{1,2}[/-]\d{1,2}$""")) -> normalized + (if (normalized.contains('/')) "/" else "-") + todayYear
     normalized.matches(Regex("""\d{1,2}[/-]\d{1,2}[/-]\d{2}$""")) -> normalized.dropLast(2) + "20" + normalized.takeLast(2)
     else -> normalized
    }
    val format = if (dateText.firstOrNull()?.isLetter() == true) "AUTO" else dateOrder
    val parsedDate = StatementDates.parse(dateText,format)
    if (parsedDate == null) { current = null; return@forEach }
    activeDate = parsedDate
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
   // PDF statements with multiple amounts may have debit/credit/balance columns. Refuse to guess.
   if(pdf&&monetary.size!=1)return@forEach
   // Chequing rows can show transaction amount followed by running balance; use the first.
   // Credit-card rows have no running balance column; use the transaction value in that row.
   val selected = if (accountType == "CHEQUING") monetary.first() else monetary.last()
   val signedValue = selected.second
   val amountMinor = runCatching{signedValue.abs().movePointRight(2).longValueExact()}.getOrNull()?:return@forEach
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
  return results
 }
 private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}
