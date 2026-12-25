package ca.personalbudget.local

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.Transaction
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.security.MessageDigest
import java.util.Locale

class ScreenshotImportActivity : ComponentActivity() {
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  val uri = if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM)
  setContent { MaterialTheme { ImportScreen(uri) } }
 }
 @Composable private fun ImportScreen(uri: Uri?) {
  val dao = remember { BudgetDatabase.get(this).transactions() }
  var account by remember { mutableStateOf("") }
  var ocrText by remember { mutableStateOf("") }
  var status by remember { mutableStateOf("Reading shared screenshot…") }
  var busy by remember { mutableStateOf(true) }
  LaunchedEffect(uri) {
   if (uri == null) { status = "No image was shared."; busy = false }
   else try {
    val image = InputImage.fromFilePath(this@ScreenshotImportActivity, uri)
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image)
     .addOnSuccessListener { result -> ocrText = result.text; status = "Review extracted text and identify the account."; busy = false }
     .addOnFailureListener { error -> status = "Image reading failed: " + (error.localizedMessage ?: "unknown error"); busy = false }
   } catch (error: Exception) { status = "Could not open image: " + (error.localizedMessage ?: "unknown error"); busy = false }
  }
  Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
   Text("Import bank screenshot", style = MaterialTheme.typography.headlineSmall)
   Text(status)
   OutlinedTextField(account, { account = it }, Modifier.fillMaxWidth(), label = { Text("Account name (e.g. Scotia Chequing)") }, singleLine = true)
   Text("Extracted text — edit if needed", style = MaterialTheme.typography.titleMedium)
   OutlinedTextField(ocrText, { ocrText = it }, Modifier.weight(1f).fillMaxWidth(), minLines = 8)
   Button(enabled = !busy && account.isNotBlank() && ocrText.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
    busy = true
    Thread {
     val rows = parseRows(ocrText)
     var count = 0
     rows.forEach { row ->
      val fp = hash(account.trim().lowercase(Locale.ROOT) + "|" + row.first.lowercase(Locale.ROOT) + "|" + row.second)
      val exists = kotlinx.coroutines.runBlocking { dao.findFingerprint(fp) }
      if (exists == null) {
       kotlinx.coroutines.runBlocking { dao.insert(Transaction(sourceAccount=account.trim(), merchant=row.first, amountMinor=row.second, occurredAt=System.currentTimeMillis(), rawText=row.third, status="REVIEW", kind="UNKNOWN", category="Uncategorized", externalFingerprint=fp, userConfirmed=false, direction="OUTFLOW")) }
       count++
      }
     }
     runOnUiThread { status = "Added " + count + " rows as REVIEW. Verify transaction dates, amounts and direction in Transactions."; busy = false }
    }.start()
   }) { Text(if (busy) "Please wait…" else "Add extracted rows to Review") }
   OutlinedButton(onClick = { setResult(Activity.RESULT_CANCELED); finish() }, modifier = Modifier.fillMaxWidth()) { Text("Close") }
  }
 }
 private fun parseRows(source: String): List<Triple<String, Long, String>> {
  val amountPattern = Regex("(?<![\\w])(-?\\$?\\s?\\d{1,3}(?:,\\d{3})*\\.\\d{2})(?!\\d)")
  val excluded = listOf("available balance", "current balance", "statement balance", "opening balance", "closing balance", "credit limit", "minimum payment")
  return source.lines().mapNotNull { line ->
   val clean = line.trim()
   if (clean.length < 4 || excluded.any { clean.contains(it, true) }) return@mapNotNull null
   val match = amountPattern.find(clean) ?: return@mapNotNull null
   val amount = match.value.replace("$", "").replace(",", "").replace(" ", "").toBigDecimalOrNull() ?: return@mapNotNull null
   val cents = amount.abs().movePointRight(2).toLong()
   val merchant = clean.replace(match.value, "").trim().take(90)
   if (cents <= 0L || merchant.isBlank()) null else Triple(merchant, cents, clean)
  }.distinctBy { it.first.lowercase(Locale.ROOT) + "|" + it.second }
 }
 private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}