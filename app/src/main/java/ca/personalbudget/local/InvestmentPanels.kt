package ca.personalbudget.local

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Locale

@Composable
internal fun InvestmentFundingSummary(account: FinancialAccount, transactions: List<Transaction>) {
    val summary = remember(account, transactions) { InvestmentTracking.summarize(account, transactions) }
    val muted = UiPalette.muted
    val accent = UiPalette.accent
    fun amount(value: Long) = moneyForCurrency(value, account.currency)
    HorizontalDivider(color = UiPalette.outline.copy(alpha = .08f))
    Text("TOTAL VALUE · FUNDING TRACKER", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = accent)
    Text("Last reported: ${amount(account.balanceMinor)} · ${StatementDates.localDay(account.updatedAt)}", color = muted, fontSize = 11.sp)
    listOf("Total deposited" to summary.deposits, "Total withdrawn" to summary.withdrawals, "Net contributed" to summary.netContributions,
        "Estimated gain / loss" to summary.gain).forEach { (label, value) ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = muted, fontSize = 12.sp)
            Text(amount(value), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                color = if (label == "Estimated gain / loss") if (value >= 0) accent else UiPalette.danger else UiPalette.text)
        }
    }
    summary.simpleReturn?.let { Text("Simple gain vs net contributions: " + "%.2f%%".format(Locale.CANADA, it), fontSize = 11.sp, color = muted) }
    Text("Estimated value adjusts only for confirmed funding since the saved value. Market changes require a new value update. Return is not annualized.", color = muted, fontSize = 10.sp)
    if (summary.reviewCount > 0) Text("${summary.reviewCount} funding entries need review before counting.", fontSize = 11.sp, color = UiPalette.warning)
}

@Composable
internal fun InvestmentTrackingDialog(account: FinancialAccount, onDismiss: () -> Unit, onSave: (FinancialAccount) -> Unit) {
    val today = LocalDate.now()
    fun format(value: Long) = BigDecimal.valueOf(value, 2).toPlainString()
    var aggregate by remember(account) { mutableStateOf(true) }
    var value by remember(account) { mutableStateOf(if (account.valueTracked) format(account.balanceMinor) else "") }
    var date by remember(account) { mutableStateOf(if (account.valueTracked) StatementDates.localDay(account.updatedAt).toString() else today.toString()) }
    var baseline by remember(account) { mutableStateOf(account.contributionsThrough) }
    var deposits by remember(account) { mutableStateOf(if (account.valueTracked) format(account.openingDepositsMinor) else "") }
    var withdrawals by remember(account) { mutableStateOf(if (account.valueTracked) format(account.openingWithdrawalsMinor) else "") }
    val valueMinor = Money.parse(value)?.takeIf { it >= 0 }
    val day = runCatching { LocalDate.parse(date.trim()) }.getOrNull()?.takeIf { it <= today }
    val dayMillis = day?.let { StatementDates.parse(it.toString(), "YYYY-MM-DD") }
    val baselineDay = runCatching { LocalDate.parse(baseline.trim()) }.getOrNull()
    val depositMinor = Money.parse(deposits)?.takeIf { it >= 0 }
    val withdrawalMinor = Money.parse(withdrawals)?.takeIf { it >= 0 }
    val ready = valueMinor != null && dayMillis != null && (!aggregate ||
        (baselineDay != null && day != null && baselineDay <= day && depositMinor != null && withdrawalMinor != null))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (aggregate) "Track total investment value" else "Switch to holdings mode") },
        text = {
            Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(UiPalette.space(10,5))) {
                Text(account.name + " · " + account.currency, fontWeight = FontWeight.SemiBold)
                if (account.valueTracked) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Switch(checked = aggregate, onCheckedChange = { checked ->
                        aggregate = checked
                        value = if (checked) format(account.balanceMinor) else ""
                        date = if (checked) StatementDates.localDay(account.updatedAt).toString() else today.toString()
                    })
                    Spacer(Modifier.width(8.dp))
                    Text("Track total value instead of holdings")
                }
                Text(if (aggregate) "Enter the combined cash and securities value shown in your brokerage account. Existing holdings stay saved but are not added a second time." else "Enter the cash-only balance. Separately recorded holdings will count toward net worth again.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value, { value = it }, label = { Text(if (aggregate) "Total market value" else "Cash-only balance") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(date, { date = it }, label = { Text("Value date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (aggregate) {
                    HorizontalDivider()
                    Text("Contribution baseline", fontWeight = FontWeight.SemiBold)
                    Text("Enter lifetime deposits and withdrawals through the date below, including that day. Only confirmed funding transactions after this date are added. If importing complete history, use a date before the first deposit and enter zero for both amounts.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(baseline, { baseline = it }, label = { Text("Funding counted through (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(deposits, { deposits = it }, label = { Text("Deposits through date") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(withdrawals, { withdrawals = it }, label = { Text("Withdrawals through date") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("Use cash funding only. Exclude trade proceeds, dividends, fees and internal securities transactions. Transfers between your own accounts remain transfers, not income or expenses.", style = MaterialTheme.typography.bodySmall)
                }
                if (!ready) Text("Enter non-negative amounts and valid dates. The funding cutoff cannot be later than the value date.", color = UiPalette.warning, fontSize = 11.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = ready, onClick = {
                val saved = account.copy(valueTracked = aggregate, balanceMinor = requireNotNull(valueMinor),
                    updatedAt = StatementDates.endOfDay(requireNotNull(dayMillis)), snapshotRecordedAt = System.currentTimeMillis(),
                    contributionsThrough = if (aggregate) requireNotNull(baselineDay).toString() else "",
                    openingDepositsMinor = if (aggregate) requireNotNull(depositMinor) else 0L,
                    openingWithdrawalsMinor = if (aggregate) requireNotNull(withdrawalMinor) else 0L)
                if (InvestmentTracking.validAccount(saved)) onSave(saved)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
