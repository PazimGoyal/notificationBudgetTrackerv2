package ca.personalbudget.local

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ca.personalbudget.local.data.BudgetDatabase
import ca.personalbudget.local.data.Transaction
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dao = BudgetDatabase.get(this).transactions()
        setContent {
            val scope = rememberCoroutineScope()
            var rows by remember { mutableStateOf<List<Transaction>>(emptyList()) }
            LaunchedEffect(Unit) { dao.observeAll().collectLatest { rows = it } }
            val money = NumberFormat.getCurrencyInstance(Locale.CANADA)
            val spent = rows.filter { it.status == "POSTED" && it.kind == "PURCHASE" }.sumOf { it.amountMinor } / 100.0
            MaterialTheme {
                Scaffold { padding ->
                    LazyColumn(Modifier.fillMaxSize().padding(padding).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Text("My Budget", style = MaterialTheme.typography.headlineLarge)
                            Text("Local-only expense tracker", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(12.dp))
                            Card {
                                Column(Modifier.padding(18.dp)) {
                                    Text("Monthly card spending")
                                    Text(money.format(spent), style = MaterialTheme.typography.headlineMedium)
                                    Text("${money.format(2500.0 - spent)} remaining of $2,500")
                                }
                            }
                        }
                        item { Button(onClick = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }, modifier = Modifier.fillMaxWidth()) { Text("Enable bank notification access") } }
                        item { Text("Accounts to configure", style = MaterialTheme.typography.titleLarge) }
                        items(listOf("Scotia Momentum Visa", "CIBC Credit Card", "TD Bank", "Scotia Chequing", "Wealthsimple")) { Text("• $it") }
                        item { Text("Recent transactions", style = MaterialTheme.typography.titleLarge) }
                        items(rows.take(50)) { tx ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(tx.merchant, style = MaterialTheme.typography.titleMedium)
                                    Text("${tx.sourceAccount} • ${tx.category} • ${tx.status} / ${tx.kind}")
                                    Text(money.format(tx.amountMinor / 100.0), style = MaterialTheme.typography.titleLarge)
                                    if (tx.status == "REVIEW" || tx.kind == "HOLD" || tx.kind == "TRANSFER") Text("Review before including in budget", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        item { Text("Important: notification parsing is a starter implementation. Confirm every transaction against your bank statement; pending holds and transfers are deliberately excluded or flagged for review until matched.", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
}
