package ca.personalbudget.local

import androidx.compose.foundation.layout.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ca.personalbudget.local.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.UUID

private val mint get() = UiPalette.accent
private val muted get() = UiPalette.muted
private val amber get() = UiPalette.warning
internal fun minorText(value: Long) = BigDecimal.valueOf(value,2).toPlainString()
internal fun planningCad(value: Long) = moneyForCurrency(value,"CAD")
internal fun iso(value: String) = runCatching { LocalDate.parse(value) }.getOrNull()
internal fun newId() = UUID.randomUUID().toString()

@Composable
internal fun FinanceCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape=RoundedCornerShape(16.dp), color=UiPalette.panel) {
        Column(Modifier.padding(UiPalette.space(16,10)),verticalArrangement=Arrangement.spacedBy(UiPalette.space(8,4))) {
            Text(title,color=mint,fontWeight=FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
internal fun Detail(label: String, value: String, warning: Boolean = false) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(label,Modifier.weight(1f),color=muted,fontSize=12.sp)
        Text(value,color=if(warning) amber else UiPalette.text,fontFamily=FontFamily.Monospace,fontSize=12.sp)
    }
}

@Composable
internal fun Field(label: String, value: String, change: (String)->Unit) {
    OutlinedTextField(value,change,label={Text(label)},modifier=Modifier.fillMaxWidth(),singleLine=true)
}

@Composable
internal fun Choice(label: String, value: String, items: List<Pair<String,String>>, change: (String)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick={expanded=true},modifier=Modifier.fillMaxWidth()) { Text(label+": "+(items.firstOrNull{it.first==value}?.second ?: "Unavailable")) }
        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
            items.forEach { (id,name) -> DropdownMenuItem(text={Text(name)},onClick={change(id);expanded=false}) }
        }
    }
}

@Composable
internal fun FinanceDialog(title: String, close: ()->Unit, save: ()->Unit, valid: Boolean = true, content: @Composable ColumnScope.()->Unit) {
    AlertDialog(onDismissRequest=close,title={Text(title)},text={
        Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(10,5)),content=content)
    }, confirmButton={TextButton(onClick=save,enabled=valid){Text("Save")}},dismissButton={TextButton(onClick=close){Text("Cancel")}})
}

@Composable
internal fun PlanningBudgetCard(vm: BudgetViewModel, data: BudgetData, month: YearMonth, summary: MonthlySummary,
                                cardSummary: MonthlySummary, legacyLimit: Long, previousSummary: MonthlySummary,
                                usd: Double?, inr: Double?) {
    val plan = data.planning.plans.firstOrNull { it.month == month.toString() }
    val previous = data.planning.plans.firstOrNull { it.month == month.minusMonths(1).toString() }
    val roll = if (plan?.rollover == true && previous != null && previous.householdLimit > 0 && previousSummary.unconverted == 0)
        (previous.householdLimit-previousSummary.expenses.coerceAtLeast(0)).coerceAtLeast(0) else 0L
    val limit = plan?.householdLimit ?: 0L
    val cardLimit = plan?.cardLimit ?: legacyLimit
    var edit by remember { mutableStateOf(false) }
    val today=LocalDate.now()
    val bills = data.planning.bills.flatMap { b ->
        FinancePlanning.dueDates(b,month.atEndOfMonth(),month.atDay(1)).map { b to it }
    }
    val plannedBills = bills.mapNotNull { (bill,_) -> Money.cad(bill.amount,bill.currency,usd,inr) }.sum()
    val remainingBills = bills.filter { (b,d) -> b.lastPaidDue.isBlank() || d > LocalDate.parse(b.lastPaidDue) }
        .mapNotNull { (b,_) -> Money.cad(b.amount,b.currency,usd,inr) }.sum()
    FinanceCard("Household plan · $month") {
        Detail("Expected income",plan?.incomeTarget?.takeIf{it>0}?.let(::planningCad) ?: "Not set")
        Detail("Actual income",planningCad(summary.income))
        Detail("Expenses",planningCad(summary.expenses))
        val fixedCategories=data.planning.limits.filter{it.month==month.toString()&&it.fixed}.map{it.category}.toSet()
        if(fixedCategories.isNotEmpty()){
            val fixedSpend=summary.categories.filterKeys{it in fixedCategories}.values.sum()
            Detail("Fixed category expenses",planningCad(fixedSpend))
            Detail("Other / flexible expenses",planningCad(summary.expenses-fixedSpend))
        }
        Detail("Net savings",planningCad(summary.savings),summary.savings<0)
        if(summary.unconverted>0)Text("${summary.unconverted} foreign-currency rows excluded until rates are set.",color=amber,fontSize=11.sp)
        if (summary.income>0) Detail("Savings rate","%.1f%%".format(java.util.Locale.CANADA,summary.savings.toDouble()/summary.income*100))
        Detail("Household limit",if(limit>0) planningCad(limit+roll) else "Not set")
        if (roll>0) Detail("Rollover from prior month",planningCad(roll))
        if (limit>0) {
            Detail("Remaining",planningCad(limit+roll-summary.expenses),summary.expenses>limit+roll)
            LinearProgressIndicator(progress={(summary.expenses.toDouble()/(limit+roll)).coerceIn(0.0,1.0).toFloat()},modifier=Modifier.fillMaxWidth())
        }
        Detail("Scheduled bills",planningCad(plannedBills)); Detail("Not confirmed paid",planningCad(remainingBills))
        if (bills.any { (b,_) -> Money.cad(b.amount,b.currency,usd,inr)==null }) Text("Some bill amounts excluded; set exchange rates.",color=amber,fontSize=11.sp)
        if (month==YearMonth.from(today)) {
            val projection = BudgetAnalytics.spendingProjection(summary.expenses,today)
            Detail("Projected expenses (daily pace)",planningCad(projection))
            if ((plan?.incomeTarget ?: 0L)>0) Detail("Projected savings",planningCad(requireNotNull(plan).incomeTarget-projection))
            val payday = plan?.nextPayday?.let(::iso)
            if (payday!=null && payday>=today && limit>0) {
                val days=ChronoUnit.DAYS.between(today,payday).coerceAtLeast(1)
                Detail("Daily allowance until payday",planningCad((limit+roll-summary.expenses-remainingBills).coerceAtLeast(0)/days))
                Text("Estimate reserves unconfirmed scheduled bills; not a bank balance.",color=muted,fontSize=11.sp)
            }
        }
        HorizontalDivider()
        Text("Credit-card budget",fontWeight=FontWeight.SemiBold)
        Detail("Posted net card spending",planningCad(cardSummary.expenses))
        Detail("Card limit",if(cardLimit>0) planningCad(cardLimit) else "Not set")
        if(cardLimit>0) {
            Detail("Remaining",planningCad(cardLimit-cardSummary.expenses),cardSummary.expenses>cardLimit)
            LinearProgressIndicator(progress={(cardSummary.expenses.toDouble()/cardLimit).coerceIn(0.0,1.0).toFloat()},modifier=Modifier.fillMaxWidth())
        }
        if(data.accounts.none{it.type=="CREDIT_CARD"}) Text("Add/assign credit-card accounts to track this budget.",color=amber,fontSize=11.sp)
        if(cardSummary.unconverted>0) Text("Card totals omit unconverted amounts.",color=amber,fontSize=11.sp)
        TextButton(onClick={edit=true}){Text("Edit monthly plan")}
    }
    if(edit) {
        var household by remember { mutableStateOf(minorText(limit)) }
        var income by remember { mutableStateOf(minorText(plan?.incomeTarget?:0)) }
        var card by remember { mutableStateOf(minorText(cardLimit)) }
        var payday by remember { mutableStateOf(plan?.nextPayday.orEmpty()) }
        var rollover by remember { mutableStateOf(plan?.rollover?:false) }
        val h=Money.parse(household); val i=Money.parse(income); val c=Money.parse(card)
        FinanceDialog("Plan for $month",{edit=false},{
            vm.savePlanning { vm.planningDao.saveMonthlyPlan(MonthlyPlan(month.toString(),h!!,i!!,c!!,payday,rollover)) };edit=false
        },h!=null&&h>=0&&i!=null&&i>=0&&c!=null&&c>=0&&(payday.isBlank()||iso(payday)!=null)) {
            Field("Household limit (CAD, 0 = unset)",household){household=it}
            Field("Expected income (CAD)",income){income=it}
            Field("Credit-card limit (CAD)",card){card=it}
            Field("Next payday (YYYY-MM-DD, optional)",payday){payday=it}
            Row { Checkbox(rollover,{rollover=it}); Text("Carry unused prior month's household budget",Modifier.padding(top=12.dp)) }
            Text("This plan applies only to $month. Prior month rollover is calculated from actual recorded spending.",color=muted,fontSize=11.sp)
        }
    }
}

@Composable
internal fun CategoryMonthEditor(vm: BudgetViewModel, month: YearMonth, category: Category, current: MonthlyCategoryLimit?, close: ()->Unit) {
    var amount by remember { mutableStateOf(minorText(current?.amount ?: category.monthlyBudgetMinor)) }
    var fixed by remember{mutableStateOf(current?.fixed?:false)}
    val parsed=Money.parse(amount)
    FinanceDialog("${category.name} · $month",close,{
        vm.savePlanning { vm.planningDao.saveMonthlyCategoryLimit(MonthlyCategoryLimit(month.toString(),category.name,parsed!!,fixed)) };close()
    },parsed!=null&&parsed>=0) {
        Field("Limit for this month (CAD)",amount){amount=it}
        Row{Checkbox(fixed,{fixed=it});Text("Fixed / essential category",Modifier.padding(top=12.dp))}
        Text("Default category limit: "+planningCad(category.monthlyBudgetMinor),color=muted)
        TextButton(onClick={vm.savePlanning{vm.planningDao.deleteLimit(month.toString(),category.name)};close()}){Text("Use default category limit")}
        TextButton(enabled=parsed!=null&&parsed>=0,onClick={vm.savePlanning{vm.dao.updateCategoryBudget(category.name,parsed!!)};close()}){Text("Save as default for all unplanned months")}
    }
}

@Composable
internal fun BudgetGroupPanel(vm: BudgetViewModel, data: BudgetData, month: YearMonth,
                             household: MonthlySummary, card: MonthlySummary, householdLimit: Long, cardLimit: Long, onlyGroup:BudgetGroup?=null) {
    var scope by remember { mutableStateOf(BudgetScope.HOUSEHOLD) }
    var expanded by remember { mutableStateOf<BudgetGroup?>(null) }
    var editing by remember { mutableStateOf<BudgetGroup?>(null) }
    var assigning by remember { mutableStateOf(false) }
    var managingGroup by remember { mutableStateOf<BudgetGroup?>(null) }
    var editingGroups by remember { mutableStateOf(false) }
    val definitions=data.planning.groupDefinitions
    val catalog=BudgetGroups.catalog(definitions)
    val active = if (scope == BudgetScope.HOUSEHOLD) household else card
    val master = if (scope == BudgetScope.HOUSEHOLD) householdLimit else cardLimit
    val groups = BudgetGroups.calculate(active,data.categories,data.planning.groupLimits,month.toString(),scope,definitions,data.planning.limits)
    val allocated = groups.mapNotNull { it.limit }.sum()
    FinanceCard((onlyGroup?.label?:"Budget groups")+" · $month") {
        if(onlyGroup==null)OutlinedButton(onClick={editingGroups=true},modifier=Modifier.fillMaxWidth()){Text("Edit category groups · add or rename")}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            BudgetScope.entries.forEach { option ->
                FilterChip(selected=scope==option,onClick={scope=option;expanded=null},label={Text(option.label)})
            }
        }
        if(onlyGroup==null){
            Detail("Net spending",planningCad(active.expenses))
            Detail("Group limits allocated",planningCad(allocated))
            if(scope==BudgetScope.HOUSEHOLD)Detail("Category budgets total",planningCad(groups.sumOf{it.categoryAllocated}))
            if (master > 0L) Detail(if(allocated>master)"Master budget overallocated" else "Master budget unallocated",
                planningCad(kotlin.math.abs(master-allocated)),allocated>master)
        }
        if (active.unconverted>0) Text("Some foreign-currency transactions are excluded until rates are set.",color=amber,fontSize=11.sp)
        Text(if(scope==BudgetScope.HOUSEHOLD)"Household group budgets total their category limits unless you set an independent cap. Group and category totals are not added together."
            else "Credit-card limits are independent. You may choose to use the household category allocation as a reference cap.",color=muted,fontSize=11.sp)
        TextButton(onClick={assigning=true}) { Text("Manage category groups") }
        groups.filter{onlyGroup==null||it.group.name==onlyGroup.name}.forEach { group ->
            val isExpanded=expanded==group.group
            val remaining=group.remaining
            Surface(color=UiPalette.raised,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth()){
                Column(Modifier.padding(horizontal=12.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Column(Modifier.weight(1f)){
                            Text(group.group.label,fontWeight=FontWeight.SemiBold,fontSize=13.sp)
                            Text("${group.children.size} categories · "+group.limitMode.label,color=muted,fontSize=10.sp)
                        }
                        Column(horizontalAlignment=Alignment.End){
                            Text(planningCad(group.spent),fontFamily=FontFamily.Monospace,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                            Text(if(group.limit==null)"No limit" else "of "+planningCad(group.limit),color=muted,fontSize=11.sp)
                        }
                    }
                    if(group.limit!=null&&group.limit>0L)LinearProgressIndicator(
                        progress={(group.spent.toDouble()/group.limit).coerceIn(0.0,1.0).toFloat()},
                        modifier=Modifier.fillMaxWidth().height(5.dp),
                        color=if(remaining!=null&&remaining<0)amber else MaterialTheme.colorScheme.primary)
                    if(remaining!=null)Text(if(remaining<0)planningCad(-remaining)+" over budget" else planningCad(remaining)+" remaining",
                        color=if(remaining<0)amber else muted,fontSize=11.sp)
                    if(scope==BudgetScope.HOUSEHOLD||group.limitMode==GroupLimitMode.AUTO){
                        Detail("Category allocations",planningCad(group.categoryAllocated))
                        val difference=group.allocationDifference
                        if(difference!=null&&difference!=0L)Detail(if(difference<0)"Category budgets overallocated" else "Unallocated budget",
                            planningCad(kotlin.math.abs(difference)),difference<0)
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        TextButton(onClick={expanded=if(isExpanded)null else group.group},contentPadding=PaddingValues(horizontal=5.dp,vertical=2.dp)){
                            Text(if(isExpanded)"Hide details" else "View details")
                        }
                        TextButton(onClick={editing=group.group},contentPadding=PaddingValues(horizontal=5.dp,vertical=2.dp)){
                            Text(if(group.limit==null)"Set limit" else "Edit limit")
                        }
                    }
                    if(isExpanded){
                        HorizontalDivider(color=UiPalette.outline.copy(alpha=.08f))
                        TextButton(onClick={managingGroup=group.group}){Text("Add / manage categories")}
                        if(group.children.isEmpty())Text("No categories assigned.",color=muted,fontSize=11.sp)
                        group.children.toList().sortedByDescending{it.second}.forEach{(name,spent)->
                            val limit=group.categoryLimits[name]
                            Detail(name,planningCad(spent)+(if(limit!=null)" / "+planningCad(limit) else ""),limit!=null&&spent>limit)
                        }
                    }
                }
            }
        }

    }
    editing?.let { group ->
        val calculated=groups.firstOrNull{it.group.name==group.name}
        val current=calculated?.limit
        val explicit=data.planning.groupLimits.firstOrNull{it.month==month.toString()&&it.scope==scope.name&&it.groupId==group.name}
        var mode by remember(group,scope,month){mutableStateOf(calculated?.limitMode?:BudgetGroups.defaultMode(scope))}
        var amount by remember(group,scope,month){mutableStateOf((explicit?.takeIf{it.mode=="MANUAL"}?.amount?:current)?.let(::minorText).orEmpty())}
        val parsed=Money.parse(amount)
        val categoryAllocated=calculated?.categoryAllocated?:0L
        FinanceDialog(group.label+" · "+scope.label,{editing=null},{
            vm.savePlanning{
                require(BudgetGroups.validAssignment(group.name,vm.planningDao.allGroupDefinitions())){"Group no longer exists."}
                vm.planningDao.saveGroupLimit(MonthlyGroupLimit(month.toString(),group.name,scope.name,
                    if(mode==GroupLimitMode.MANUAL)requireNotNull(parsed) else 0L,mode.name))
            };editing=null
        },mode!=GroupLimitMode.MANUAL||parsed!=null&&parsed>=0){
            Text("Budget limit for $month (CAD)",color=muted)
            Choice("Limit mode",mode.name,GroupLimitMode.entries.map{it.name to it.label}){mode=GroupLimitMode.valueOf(it)}
            Detail(if(scope==BudgetScope.CARD)"Household category allocations" else "Category allocations",planningCad(categoryAllocated))
            when(mode){
                GroupLimitMode.AUTO->{
                    Text(if(calculated?.categoryLimits?.isEmpty()!=false)"No category limits set yet. This group will follow them when added."
                        else "Effective group limit: "+planningCad(categoryAllocated),color=UiPalette.accent,fontSize=12.sp)
                    if(scope==BudgetScope.CARD)Text("This uses the household category budgets as a card-only cap; it does not create new spending allocations.",color=muted,fontSize=11.sp)
                }
                GroupLimitMode.MANUAL->{
                    Field("Independent group limit",amount){amount=it}
                    if(parsed!=null&&scope==BudgetScope.HOUSEHOLD){
                        val delta=parsed-categoryAllocated
                        Detail(if(delta<0)"Overallocated" else "Unallocated",planningCad(kotlin.math.abs(delta)),delta<0)
                    }
                    Text("Zero is a spending freeze.",color=muted,fontSize=11.sp)
                }
                GroupLimitMode.NONE->Text("No group-level cap. Category limits still apply.",color=muted,fontSize=11.sp)
            }
            if(explicit!=null)TextButton(onClick={
                vm.savePlanning{vm.planningDao.deleteGroupLimit(month.toString(),group.name,scope.name)};editing=null
            }){Text(if(scope==BudgetScope.HOUSEHOLD)"Restore automatic default" else "Restore no-limit default")}
        }
    }
    managingGroup?.let { group -> GroupCategoryEditor(vm,data.categories,group,definitions) { managingGroup=null } }
    if(editingGroups)EditBudgetGroupsDialog(vm,data){editingGroups=false}
    if (assigning) {
        val editable = data.categories.filter { BudgetGroups.expenseCategory(it.name) }
        val assignments = remember(editable) { mutableStateMapOf<String,String>().apply { editable.forEach { put(it.name,it.budgetGroup) } } }
        FinanceDialog("Manage budget groups",{assigning=false},{
            vm.savePlanning {
                editable.forEach { category ->
                    val id=assignments[category.name].orEmpty()
                    require(BudgetGroups.validAssignment(id,vm.planningDao.allGroupDefinitions())) { "Unknown budget group." }
                    if (id!=category.budgetGroup) vm.dao.updateCategoryGroup(category.name,id)
                }
            };assigning=false
        }) {
            Text("Reassign categories without changing transactions or their detailed labels. Assignments apply to all months.",color=muted,fontSize=12.sp)
            editable.forEach { category ->
                Choice(category.name,assignments[category.name].orEmpty(),
                    listOf("" to ("Automatic: "+catalog.first{it.name==BudgetGroups.automatic(category.name).name}.label))+catalog.map { it.name to it.label }) { assignments[category.name]=it }
            }
        }
    }
}

/** One category has one effective group. Reassignment never edits transaction amounts or labels. */
@Composable
private fun GroupCategoryEditor(vm: BudgetViewModel, categories: List<Category>, group: BudgetGroup, definitions:List<BudgetGroupDefinition>, close: ()->Unit) {
    val catalog=BudgetGroups.catalog(definitions)
    val eligible=categories.filter { BudgetGroups.expenseCategory(it.name) }.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }
    val members=eligible.filter { BudgetGroups.groupOf(it.name,categories,definitions).name==group.name }
    val others=eligible.filterNot { it in members }
    var search by remember(group) { mutableStateOf("") }
    var newName by remember(group) { mutableStateOf("") }
    val selected=remember(group) { mutableStateMapOf<String,Boolean>() }
    val moves=remember(group) { mutableStateMapOf<String,String>() }
    val cleaned=newName.trim()
    val nameError=if(cleaned.isBlank()) null else BudgetGroups.newCategoryError(cleaned,categories)
    FinanceDialog("Categories · "+group.label,close,{
        vm.savePlanning {
            // Reject a stale selection rather than creating or overwriting an unintended category.
            selected.filterValues { it }.keys.forEach { name ->
                val actual=requireNotNull(vm.dao.findCategory(name)) { "Category changed. Reopen the editor." }
                require(BudgetGroups.expenseCategory(actual.name))
                vm.dao.updateCategoryGroup(actual.name,group.name)
            }
            moves.forEach { (name,id) ->
                val actual=requireNotNull(vm.dao.findCategory(name)) { "Category changed. Reopen the editor." }
                require(BudgetGroups.expenseCategory(actual.name)&&BudgetGroups.validAssignment(id,vm.planningDao.allGroupDefinitions()))
                vm.dao.updateCategoryGroup(actual.name,id)
            }
            if(cleaned.isNotEmpty()) {
                require(BudgetGroups.newCategoryError(cleaned,vm.dao.allCategories())==null) { "Category already exists or is reserved." }
                require(vm.dao.resolveCategory(cleaned)==cleaned) { "This name was previously renamed or merged. Choose the existing category instead." }
                vm.dao.insertCategory(Category(name=cleaned,budgetGroup=group.name))
            }
        }; close()
    },nameError==null&&(cleaned.isNotEmpty()||selected.values.any { it }||moves.isNotEmpty())) {
        Text("Changes apply to both budget views and all months. Moving a category does not change any transaction.",color=muted,fontSize=12.sp)
        Text("Create a category",fontWeight=FontWeight.SemiBold)
        OutlinedTextField(newName,{newName=it},label={Text("New category name")},singleLine=true,modifier=Modifier.fillMaxWidth(),isError=nameError!=null)
        nameError?.let { Text(it,color=amber,fontSize=11.sp) }
        Text("Add existing categories",fontWeight=FontWeight.SemiBold)
        Field("Search categories",search){search=it}
        val visible=others.filter { it.name.contains(search.trim(),true) }
        if(visible.isEmpty()) Text("No other matching expense categories.",color=muted,fontSize=11.sp)
        visible.forEach { cat ->
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked=selected[cat.name]==true,onCheckedChange={selected[cat.name]=it})
                Column(Modifier.weight(1f)) {
                    Text(cat.name,fontSize=13.sp)
                    Text("Currently in "+BudgetGroups.groupOf(cat.name,categories,definitions).label,color=muted,fontSize=11.sp)
                }
            }
        }
        HorizontalDivider()
        Text("Current categories",fontWeight=FontWeight.SemiBold)
        if(members.isEmpty())Text("No categories assigned yet.",color=muted,fontSize=11.sp)
        members.filter { it.name.contains(search.trim(),true) }.forEach { cat ->
            Choice(cat.name,moves[cat.name]?:cat.budgetGroup,
                listOf("" to ("Automatic: "+catalog.first{it.name==BudgetGroups.automatic(cat.name).name}.label))+catalog.map { it.name to it.label }) {
                if(it==cat.budgetGroup)moves.remove(cat.name) else moves[cat.name]=it
            }
        }
    }
}

@Composable
internal fun BillsPanel(vm: BudgetViewModel, data: BudgetData) {
    var edit by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<PlannedBill?>(null) }
    val today=LocalDate.now()
    val scheduled = data.planning.bills.map { it to FinancePlanning.nextUnpaid(it,today) }
        .sortedBy { it.second ?: LocalDate.MAX }
    FinanceCard("Payment calendar") {
        Text("Confirm bills as paid only after the corresponding payment is recorded. Schedules never create transactions.",color=muted,fontSize=12.sp)
        if(scheduled.isEmpty()) Text("No scheduled payments yet.",color=muted)
        scheduled.forEach { (bill,due) ->
            HorizontalDivider()
            Text(bill.name,fontWeight=FontWeight.SemiBold)
            Detail(bill.cadence.lowercase().replaceFirstChar{it.uppercase()},moneyForCurrency(bill.amount,bill.currency))
            Detail("Next unpaid",due?.toString() ?: "None",due!=null&&due<today)
            val history = InvestmentTracking.householdRows(data.transactions,data.accounts).filter { it.status=="POSTED" && it.currency==bill.currency &&
                (bill.accountId==null||it.accountId==bill.accountId) && it.kind in setOf("PURCHASE","FEE","CARD_PAYMENT") &&
                CategoryEngine.normalize(it.merchant)==CategoryEngine.normalize(bill.merchant) }
                .sortedByDescending { it.occurredAt }
            history.firstOrNull()?.let { recent ->
                Detail("Latest matching payment",moneyForCurrency(recent.amountMinor,recent.currency)+" · "+StatementDates.localDay(recent.occurredAt))
                if(recent.amountMinor>bill.amount) Detail("Above planned amount",moneyForCurrency(recent.amountMinor-bill.amount,bill.currency),true)
                if(history.size>=2 && recent.amountMinor>history[1].amountMinor) Detail("Increase vs previous",moneyForCurrency(recent.amountMinor-history[1].amountMinor,bill.currency),true)
            }
            Row {
                TextButton(onClick={selected=bill;edit=true}){Text("Edit")}
                if(due!=null&&due<=today) TextButton(onClick={vm.savePlanning{vm.planningDao.savePlannedBill(bill.copy(lastPaidDue=due.toString()))}}){Text("Confirm paid")}
                if(bill.lastPaidDue.isNotBlank()) TextButton(onClick={vm.savePlanning{vm.planningDao.savePlannedBill(bill.copy(lastPaidDue=""))}}){Text("Reset paid")}
            }
        }
        TextButton(onClick={selected=null;edit=true}){Text("+ Schedule payment")}
    }
    if(edit) {
        val old=selected
        var name by remember { mutableStateOf(old?.name.orEmpty()) }
        var merchant by remember { mutableStateOf(old?.merchant.orEmpty()) }
        var amount by remember { mutableStateOf(old?.amount?.let(::minorText).orEmpty()) }
        var currency by remember { mutableStateOf(old?.currency?:"CAD") }
        var date by remember { mutableStateOf(old?.firstDue?:today.toString()) }
        var cadence by remember { mutableStateOf(old?.cadence?:"MONTHLY") }
        var account by remember { mutableStateOf(old?.accountId.orEmpty()) }
        val a=Money.parse(amount); val d=iso(date)
        FinanceDialog("Scheduled payment",{edit=false},{
            val preserve = old!=null && old.firstDue==date && old.cadence==cadence
            vm.savePlanning{vm.planningDao.savePlannedBill(PlannedBill(old?.id?:newId(),name.trim(),merchant.trim().ifBlank{name.trim()},a!!,currency,date,cadence,account.ifBlank{null},if(preserve)old!!.lastPaidDue else ""))}
            edit=false
        },name.isNotBlank()&&a!=null&&a>0&&d!=null) {
            Field("Name",name){name=it};Field("Merchant (for matching)",merchant){merchant=it}
            Field("Expected amount",amount){amount=it}
            Choice("Currency",currency,listOf("CAD","USD","INR").map{it to it}){currency=it}
            Field("First due (YYYY-MM-DD)",date){date=it}
            Choice("Frequency",cadence,listOf("WEEKLY","BIWEEKLY","MONTHLY","QUARTERLY","ANNUAL","ONCE").map{it to it}){cadence=it}
            Choice("Payment account",account,listOf("" to "Any account")+data.accounts.map{it.id to it.name}){account=it}
            old?.let { TextButton(onClick={vm.savePlanning{vm.planningDao.deletePlannedBill(it.id)};edit=false}){Text("Remove schedule",color=MaterialTheme.colorScheme.error)} }
        }
    }
}

@Composable
internal fun GoalsPanel(vm: BudgetViewModel,data: BudgetData,balances: Map<String,Long>,usd: Double?,inr: Double?) {
    var selected by remember { mutableStateOf<SavingsGoal?>(null) };var editing by remember { mutableStateOf(false) }
    FinanceCard("Savings targets") {
        Text("Assign a dedicated savings account for automatic progress, or record contributions manually. No extra ledger movement is created.",color=muted,fontSize=12.sp)
        data.planning.goals.forEach { goal ->
            HorizontalDivider()
            Text(goal.name,fontWeight=FontWeight.SemiBold)
            val saved=FinancePlanning.goalSaved(goal,data.accounts,balances,usd,inr)
            Detail("Target",planningCad(goal.target))
            if(saved!=null) {
                Detail("Saved",planningCad(saved));Detail("Remaining",planningCad((goal.target-saved).coerceAtLeast(0)))
                LinearProgressIndicator(progress={(saved.toDouble()/goal.target).coerceIn(0.0,1.0).toFloat()},modifier=Modifier.fillMaxWidth())
                iso(goal.targetDay)?.let { target ->
                    val months=ChronoUnit.MONTHS.between(YearMonth.now(),YearMonth.from(target)).coerceAtLeast(0)+1
                    if(target>=LocalDate.now()) Detail("Needed per month",planningCad((goal.target-saved).coerceAtLeast(0)/months))
                }
            } else Text("Assigned account or exchange rate unavailable.",color=amber)
            Detail("Target date",goal.targetDay.ifBlank{"No deadline"})
            TextButton(onClick={selected=goal;editing=true}){Text("Edit progress")}
        }
        TextButton(onClick={selected=null;editing=true}){Text("+ New goal")}
    }
    if(editing) {
        val old=selected
        var name by remember{mutableStateOf(old?.name.orEmpty())};var target by remember{mutableStateOf(old?.target?.let(::minorText).orEmpty())}
        var saved by remember{mutableStateOf(minorText(old?.saved?:0))};var date by remember{mutableStateOf(old?.targetDay.orEmpty())}
        var account by remember{mutableStateOf(old?.accountId.orEmpty())}
        val t=Money.parse(target);val s=Money.parse(saved)
        val accountChoices=data.accounts.filter{a->!a.isLiability&&data.planning.goals.none{g->g.id!=old?.id&&g.accountId==a.id}}
        FinanceDialog("Savings goal",{editing=false},{
            vm.savePlanning {
                require(account.isBlank()||vm.planningDao.allGoals().none{it.id!=old?.id&&it.accountId==account}){"Account is already assigned to another goal."}
                vm.planningDao.saveSavingsGoal(SavingsGoal(old?.id?:newId(),name.trim(),t!!,date,if(account.isBlank())s!! else 0L,account.ifBlank{null}))
            };editing=false
        },name.isNotBlank()&&t!=null&&t>0&&(account.isNotBlank()||s!=null&&s>=0)&&(date.isBlank()||iso(date)!=null)&&(account.isBlank()||accountChoices.any{it.id==account})) {
            Field("Goal name",name){name=it};Field("Target (CAD)",target){target=it};Field("Deadline (YYYY-MM-DD, optional)",date){date=it}
            Choice("Progress source",account,listOf("" to "Manual contributions")+accountChoices.map{it.id to it.name}){account=it}
            if(account.isBlank())Field("Total contributed (CAD)",saved){saved=it}
            old?.let{TextButton(onClick={vm.savePlanning{vm.planningDao.deleteSavingsGoal(it.id)};editing=false}){Text("Delete goal",color=MaterialTheme.colorScheme.error)}}
        }
    }
}

@Composable
internal fun AccountReconciliationDialog(vm:BudgetViewModel,account:FinancialAccount,balance:Long,previous:AccountCheck?,close:()->Unit) {
    var actual by remember(account.id){mutableStateOf("")}
    var update by remember(account.id){mutableStateOf(true)}
    var saving by remember(account.id){mutableStateOf(false)}
    var error by remember(account.id){mutableStateOf<String?>(null)}
    var result by remember(account.id){mutableStateOf<AccountReconciliation.Plan?>(null)}
    val scope=rememberCoroutineScope()
    val parsed=Money.parse(actual,account.currency)
    val difference=parsed?.let{AccountReconciliation.difference(it,balance)}
    val valid=parsed!=null&&difference!=null&&AccountReconciliation.validActual(account,parsed)
    val label=when {
        account.valueTracked -> "Actual total investment value"
        account.type=="INVESTMENT" -> "Actual investment cash balance"
        account.isLiability -> "Actual amount owed"
        else -> "Actual bank balance"
    }
    AlertDialog(onDismissRequest={if(!saving)close()},title={Text("Reconcile "+account.name)},text={
        Column(Modifier.heightIn(max=520.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(UiPalette.space(10,5))){
            val saved=result
            if(saved!=null){
                Text(if(update)"Account balance updated" else "Balance check saved",color=mint,fontWeight=FontWeight.SemiBold)
                Detail("Previous calculated balance",moneyForCurrency(saved.previousBalance,account.currency))
                Detail("Actual balance",moneyForCurrency(saved.check.bankBalance,account.currency))
                Detail("Saved app balance",moneyForCurrency(saved.check.appBalance,account.currency))
                Detail("Remaining difference",moneyForCurrency(saved.check.difference,account.currency),saved.check.difference!=0L)
                Text("No transactions, transfer links or budget totals were changed.",color=muted,fontSize=12.sp)
            }else{
                Detail("Calculated balance",moneyForCurrency(balance,account.currency))
                OutlinedTextField(actual,{actual=it;error=null},label={Text("$label (${account.currency})")},singleLine=true,
                    enabled=!saving,modifier=Modifier.fillMaxWidth(),isError=actual.isNotBlank()&&!valid)
                if(difference!=null)Detail("Difference",moneyForCurrency(difference,account.currency),difference!=0L)
                if(account.isLiability)Text("Enter positive debt; a negative balance means a credit on the account.",color=muted,fontSize=12.sp)
                if(account.valueTracked)Text("Include cash and investments. Contributions and holdings remain unchanged.",color=muted,fontSize=12.sp)
                else if(account.type=="INVESTMENT")Text("Enter cash only; separately tracked holdings are already counted.",color=muted,fontSize=12.sp)
                Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(checked=update,onCheckedChange={update=it;error=null},enabled=!saving)
                    Column(Modifier.weight(1f)){
                        Text("Update account balance",fontWeight=FontWeight.Medium)
                        Text(if(update)"Use the amount as a new current balance snapshot. Confirm it includes already posted transactions." else "Record the difference without changing the account.",color=muted,fontSize=12.sp)
                    }
                }
                if(update)Text("Use the bank’s posted balance, not available funds or pending authorizations. Later posted activity will continue to affect this account.",color=muted,fontSize=12.sp)
                error?.let{Text(it,color=MaterialTheme.colorScheme.error,fontSize=12.sp)}
                previous?.let {
                    HorizontalDivider();Text("Last recorded check · "+StatementDates.localDay(it.checkedAt))
                    Detail("Bank balance",moneyForCurrency(it.bankBalance,it.currency));Detail("App balance",moneyForCurrency(it.appBalance,it.currency))
                    Detail("Difference",moneyForCurrency(it.difference,it.currency),it.difference!=0L)
                }
            }
        }
    },confirmButton={
        TextButton(enabled=result!=null||valid&&!saving,onClick={
            if(result!=null)close() else {
                saving=true;error=null
                scope.launch{
                    try{result=vm.reconcileAccount(account,balance,requireNotNull(parsed),update)}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(e:Exception){error=e.message?:"Could not reconcile the balance. Try again."}
                    finally{saving=false}
                }
            }
        }){Text(if(result!=null)"Done" else if(saving)"Saving…" else if(update)"Reconcile & update" else "Save check")}
    },dismissButton={if(result==null)TextButton(onClick=close,enabled=!saving){Text("Cancel")}})
}

@Composable
internal fun TransactionDetailsDialog(vm:BudgetViewModel,tx:Transaction,data:BudgetData,manualDuplicate:()->Unit,close:()->Unit) {
    val prior = data.planning.splits.filter{it.transactionId==tx.id}
    val note=data.planning.notes.firstOrNull{it.transactionId==tx.id}
    val link=data.planning.refunds.firstOrNull{it.refundId==tx.id}
    var tags by remember {mutableStateOf(note?.tags.orEmpty())}; var text by remember {mutableStateOf(note?.note.orEmpty())}
    val context=LocalContext.current
    var receiptUri by remember{mutableStateOf(note?.receiptUri.orEmpty())}
    var receiptName by remember{mutableStateOf(note?.receiptName.orEmpty())}
    var receiptError by remember{mutableStateOf("")}
    var edits by remember{mutableStateOf<List<ManualEdit>>(emptyList())}
    LaunchedEffect(tx.id){edits=vm.dao.manualEdits(tx.id)}
    val receiptPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)runCatching{
            require(uri.scheme=="content"){"Select a document from Android's file picker."}
            context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            receiptName=context.contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{cursor->if(cursor.moveToFirst())cursor.getString(0)else null}?:"Receipt"
            receiptUri=uri.toString()
        }.onFailure{receiptError="Could not retain access to this receipt."}
    }
    var mode by remember {mutableStateOf(if(prior.isEmpty())"NONE" else "SPLIT")}
    val parts=remember {mutableStateListOf<Pair<String,String>>().apply{addAll(prior.map{it.category to minorText(it.amount)})}}
    val cat=data.categories.map{it.name}.filter{it !in setOf("Income","Transfers")}
    val eligible=tx.status=="POSTED"&&tx.kind in setOf("PURCHASE","FEE","REFUND")&&tx.transferGroupId==null
    val validParts=parts.mapNotNull{(category,amount)->Money.parse(amount)?.takeIf{it>0}?.let{TransactionSplit(newId(),tx.id,category,it,tx.currency,tx.kind)}}
    val refundCandidates=remember(tx,data.transactions,data.planning.refunds){ data.transactions.filter{FinancePlanning.refundEligible(tx,it)}.sortedByDescending{it.occurredAt} }
    var refund by remember{mutableStateOf(link?.purchaseId?.toString().orEmpty())}
    val splitOk=mode=="NONE"||eligible&&validParts.size==parts.size&&parts.all{it.first in cat}&&FinancePlanning.validSplits(tx,validParts)
    FinanceDialog("Transaction details",close,{
        // One transaction for all edits, including cumulative refund cap.
        vm.savePlanning {
            val current=requireNotNull(vm.dao.transactionById(tx.id)){"Transaction no longer exists."}
            require(current==tx){"Transaction changed. Reopen details."}
            val allocations=if(mode=="SPLIT")validParts else emptyList()
            require(allocations.isEmpty()||FinancePlanning.validSplits(current,allocations)){"Split allocations must total the original transaction."}
            require(allocations.all{vm.dao.findCategory(it.category)!=null}){"Category no longer exists."}
            if(tx.kind=="REFUND"){
                if(refund.isBlank())vm.planningDao.deleteRefundLink(tx.id) else {
                    val purchase=requireNotNull(vm.dao.transactionById(refund.toLong()))
                    require(FinancePlanning.refundEligible(tx,purchase)){"Not an eligible purchase."}
                    val already=vm.planningDao.allRefunds().filter{it.purchaseId==purchase.id&&it.refundId!=tx.id}.mapNotNull{vm.dao.transactionById(it.refundId)}.filter{FinancePlanning.refundEligible(it,purchase)}.sumOf{it.amountMinor}
                    require(already<=purchase.amountMinor-tx.amountMinor){"Refunds exceed purchase amount."}
                    vm.planningDao.saveRefundLink(RefundLink(tx.id,purchase.id))
                }
            } else vm.planningDao.deleteRefundLink(tx.id)
            vm.planningDao.clearTransactionSplits(tx.id);vm.planningDao.restoreSplits(allocations)
            if(tags.isBlank()&&text.isBlank()&&receiptUri.isBlank())vm.planningDao.deleteTransactionNote(tx.id)
            else vm.planningDao.saveTransactionNote(TransactionNote(tx.id,tags.split(",").map{it.trim()}.filter{it.isNotBlank()}.distinct().joinToString(", "),text.trim(),receiptUri,receiptName))
        };close()
    },splitOk&&(tx.kind!="REFUND"||refund.isBlank()||refundCandidates.any{it.id.toString()==refund})) {
        Text(tx.merchant,fontWeight=FontWeight.SemiBold);Detail("Original amount",moneyForCurrency(tx.amountMinor,tx.currency))
        Detail("Account",tx.sourceAccount)
        if(ca.personalbudget.local.reconcile.AutomaticDuplicates.manualEligible(tx))
            OutlinedButton(onClick=manualDuplicate,modifier=Modifier.fillMaxWidth()){Text("Mark as duplicate of…")}
        MergedSourcesSection(vm,tx,data)
        if (eligible) {
            Text("Expense classification",fontWeight=FontWeight.SemiBold)
            listOf("Essential","Discretionary","Unexpected","Recurring").forEach { classification ->
                val selected = tags.split(",").any { it.trim().equals(classification,true) }
                Row {
                    Checkbox(selected,{ checked ->
                        val updated = tags.split(",").map { it.trim() }.filter { it.isNotBlank() && !it.equals(classification,true) }.toMutableList()
                        if (checked) updated.add(classification)
                        tags = updated.joinToString(", ")
                    })
                    Text(classification,Modifier.padding(top=12.dp))
                }
            }
        }
        Field("Tags (comma-separated)",tags){tags=it}
        OutlinedTextField(text,{text=it},label={Text("Notes")},modifier=Modifier.fillMaxWidth(),maxLines=4)
        if(receiptUri.isNotBlank()){
            Text(receiptName,color=mint)
            TextButton(onClick={runCatching{
                val uri=Uri.parse(receiptUri);require(uri.scheme=="content")
                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,context.contentResolver.getType(uri)?:"application/octet-stream").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure{receiptError="Receipt file unavailable; attach again."}}){Text("Open receipt")}
            TextButton(onClick={receiptUri="";receiptName=""}){Text("Remove receipt link")}
        }
        TextButton(onClick={receiptPicker.launch(arrayOf("image/*","application/pdf"))}){Text("Attach receipt file")}
        Text("The original receipt stays in its chosen folder. Backups preserve the reference, not the file.",fontSize=11.sp,color=muted)
        if(receiptError.isNotBlank())Text(receiptError,color=amber,fontSize=11.sp)
        if(edits.isNotEmpty()){
            HorizontalDivider();Text("Manual edit history")
            edits.take(10).forEach{edit->
                Text(StatementDates.localDay(edit.changedAt).toString()+" · Previously "+edit.oldMerchant+" · "+moneyForCurrency(edit.oldAmount,edit.oldCurrency)+" · "+edit.oldCategory,fontSize=11.sp)
                if(edit.undoneAt==null&&tx.transferGroupId==null&&ImportAudit.transaction(tx)==edit.afterSignature)
                    TextButton(onClick={vm.savePlanning{vm.dao.undoManualEdit(edit.id)};close()}){Text("Undo this edit")}
                else if(edit.undoneAt!=null)Text("Undone",color=muted,fontSize=10.sp)
            }
        }
        if(eligible||prior.isNotEmpty()){
            Choice("Category allocation",mode,listOf("NONE" to "One category","SPLIT" to "Split categories")){mode=it;if(it=="SPLIT"&&parts.isEmpty())parts.add(tx.category to minorText(tx.amountMinor))}
            if(mode=="SPLIT"){
                if(!eligible)Text("The transaction changed; remove this stale split.",color=amber)
                parts.forEachIndexed { i,p ->
                    Choice("Category ${i+1}",p.first,cat.map{it to it}){parts[i]=it to p.second}
                    Field("Amount ${i+1}",p.second){parts[i]=p.first to it}
                    TextButton(onClick={parts.removeAt(i)}){Text("Remove part")}
                }
                if(cat.isNotEmpty())TextButton(onClick={parts.add(cat.first() to "")}){Text("+ Add split")}
                Detail("Allocated",moneyForCurrency(validParts.sumOf{it.amount},tx.currency),!splitOk)
                if(!splitOk)Text("Parts must add up exactly to the original amount.",color=amber,fontSize=11.sp)
            }
        }
        if(tx.kind=="REFUND"){
            Choice("Original purchase",refund,listOf("" to "Not linked")+refundCandidates.take(100).map{it.id.toString() to (it.merchant+" · "+moneyForCurrency(it.amountMinor,it.currency)+" · "+StatementDates.localDay(it.occurredAt))}){refund=it}
            Text("Linking preserves both ledger records. Select the refund category or split separately; this does not alter the purchase.",color=muted,fontSize=11.sp)
        }
        val linked=data.planning.refunds.filter{it.purchaseId==tx.id}.mapNotNull{r->data.transactions.firstOrNull{it.id==r.refundId}}
        linked.forEach{r->Detail("Linked refund · "+StatementDates.localDay(r.occurredAt),moneyForCurrency(r.amountMinor,r.currency),!FinancePlanning.refundEligible(r,tx))}
    }
}

@Composable
internal fun WealthHistoryPanel(vm:BudgetViewModel,data:BudgetData,assets:Long,liabilities:Long,investments:Long,
                                complete:Boolean,usd:Double?,inr:Double?) {
    var eventEdit by remember {mutableStateOf(false)};var maturityEdit by remember{mutableStateOf(false)}
    FinanceCard("Net worth history") {
        Detail("Current net worth",planningCad(assets-liabilities))
        if(!complete)Text("Set missing exchange rates before recording a complete snapshot.",color=amber)
        val history=data.planning.worth.sortedBy{it.day}
        if(history.size>=2) {
            SpendingTrendLine(history.map{it.netWorth})
            Detail("Change since first snapshot",planningCad(history.last().netWorth-history.first().netWorth))
        }
        history.takeLast(6).asReversed().forEach{Detail(it.day,planningCad(it.netWorth))}
        Text("Snapshots use recorded balances and holding values; no invented historical prices.",color=muted,fontSize=11.sp)
        TextButton(enabled=complete&&(data.accounts.isNotEmpty()||data.holdings.isNotEmpty()),onClick={
            vm.savePlanning{vm.planningDao.saveWorthSnapshot(WorthSnapshot(LocalDate.now().toString(),assets,liabilities,investments))}
        }){Text("Record today's net worth")}
    }
    FinanceCard("Investment income & realized results") {
        var income=0L;var realized=0L;var missing=0
        data.planning.events.forEach{e->val converted=Money.cad(e.amount,e.currency,usd,inr)
            if(converted==null)missing++ else if(e.kind in setOf("DIVIDEND","INTEREST"))income+=converted else realized+=if(e.kind=="REALIZED_LOSS")-converted else converted}
        Detail("Recorded dividends / interest",planningCad(income))
        Detail("Recorded realized gain / loss",planningCad(realized),realized<0)
        if(missing>0)Text("$missing events excluded from CAD totals.",color=amber,fontSize=11.sp)
        Text("Investment event journal is informational; record/import cash transactions separately to avoid double counting.",color=muted,fontSize=11.sp)
        data.planning.events.take(12).forEach{e->
            Detail(e.name+" · "+e.kind.lowercase()+" · "+e.day,moneyForCurrency(e.amount,e.currency))
            TextButton(onClick={vm.savePlanning{vm.planningDao.deleteInvestmentEvent(e.id)}}){Text("Remove event")}
        }
        TextButton(onClick={eventEdit=true}){Text("+ Record investment event")}
    }
    FinanceCard("GIC & asset maturity dates") {
        data.planning.maturities.forEach{m->val h=data.holdings.firstOrNull{it.id==m.holdingId}
            Detail(h?.name?:"Archived / removed asset",m.maturityDay,iso(m.maturityDay)?.let{it<=LocalDate.now().plusDays(30)}==true)}
        TextButton(enabled=data.holdings.isNotEmpty(),onClick={maturityEdit=true}){Text("Set maturity date")}
    }
    if(eventEdit) {
        var holding by remember{mutableStateOf(data.holdings.firstOrNull()?.id.orEmpty())}
        var name by remember{mutableStateOf("")};var date by remember{mutableStateOf(LocalDate.now().toString())}
        var amount by remember{mutableStateOf("")};var kind by remember{mutableStateOf("DIVIDEND")};var currency by remember{mutableStateOf("CAD")}
        val a=Money.parse(amount)
        FinanceDialog("Investment event",{eventEdit=false},{
            val label=name.trim().ifBlank{data.holdings.firstOrNull{it.id==holding}?.name.orEmpty()}
            vm.savePlanning{vm.planningDao.saveInvestmentEvent(InvestmentEvent(newId(),holding,label,date,kind,currency,a!!,""))};eventEdit=false
        },(name.isNotBlank()||holding.isNotBlank())&&iso(date)!=null&&a!=null&&a>0) {
            Choice("Holding",holding,listOf("" to "Other")+data.holdings.map{it.id to it.name}){holding=it;data.holdings.firstOrNull{h->h.id==it}?.let{currency=it.currency}}
            Field("Name / description",name){name=it};Field("Event date",date){date=it}
            Choice("Type",kind,listOf("DIVIDEND","INTEREST","REALIZED_GAIN","REALIZED_LOSS").map{it to it.replace("_"," ")}){kind=it}
            Choice("Currency",currency,listOf("CAD","USD","INR").map{it to it}){currency=it};Field("Amount (positive)",amount){amount=it}
        }
    }
    if(maturityEdit) {
        var holding by remember{mutableStateOf(data.holdings.first().id)};var date by remember{mutableStateOf(data.planning.maturities.firstOrNull{it.holdingId==holding}?.maturityDay.orEmpty())}
        FinanceDialog("Asset maturity",{maturityEdit=false},{
            vm.savePlanning{vm.planningDao.saveHoldingMaturity(HoldingMaturity(holding,date))};maturityEdit=false
        },iso(date)!=null){
            Choice("Holding",holding,data.holdings.map{it.id to it.name}){holding=it;date=data.planning.maturities.firstOrNull{m->m.holdingId==it}?.maturityDay.orEmpty()}
            Field("Maturity date (YYYY-MM-DD)",date){date=it}
            TextButton(onClick={vm.savePlanning{vm.planningDao.deleteHoldingMaturity(holding)};maturityEdit=false}){Text("Remove maturity date")}
        }
    }
}

@Composable
internal fun CategorySuggestionsDialog(vm:BudgetViewModel,data:BudgetData,close:()->Unit) {
    var rules by remember{mutableStateOf<List<MerchantRule>?>(null)}
    LaunchedEffect(Unit){rules=vm.dao.getMerchantRules()}
    val splitIds=data.planning.splits.map{it.transactionId}.toSet()
    val suggestions=remember(data.transactions,rules,data.categories,splitIds,data.accounts){
        rules?.let { learned ->
            InvestmentTracking.householdRows(data.transactions,data.accounts).filter{it.kind in setOf("PURCHASE","FEE","REFUND")&&it.status=="POSTED"&&it.category in setOf("Other","Uncategorized")&&it.id !in splitIds}
                .mapNotNull { tx -> CategoryEngine.categorize(tx.merchant,learned).takeIf{it!=tx.category&&it !in setOf("Other","Uncategorized","Income","Transfers")&&data.categories.any{c->c.name==it}}?.let{tx to it} }
        }.orEmpty()
    }
    val selected=remember{mutableStateMapOf<Long,Boolean>()}
    FinanceDialog("Category suggestions",close,{
        val accepted=suggestions.take(200).filter{selected[it.first.id]!=false}
        vm.savePlanning {
            for((old,category) in accepted) {
                val latest=vm.dao.transactionById(old.id)
                if(latest==old&&vm.dao.findCategory(category)!=null&&vm.planningDao.allSplits().none{it.transactionId==old.id})
                    vm.dao.updateClassification(old.id,old.status,old.kind,category)
            }
        };close()
    },rules!=null&&suggestions.any{selected[it.first.id]!=false}) {
        Text("Local merchant rules only. Existing custom categories, splits, and financial fields are preserved.",color=muted)
        if(rules==null)Text("Loading suggestions…") else if(suggestions.isEmpty())Text("No suggestions available.")
        Text("${suggestions.take(200).count{selected[it.first.id]!=false}} selected")
        suggestions.take(200).forEach{(tx,category) ->
            Row{Checkbox(selected[tx.id]!=false,{selected[tx.id]=it});Column(Modifier.padding(top=8.dp)){Text(tx.merchant);Text(tx.category+" → "+category,color=mint,fontSize=12.sp)}}
        }
        if(suggestions.size>200)Text("Showing the first 200. Only visible suggestions will be applied.",color=muted)
    }
}
