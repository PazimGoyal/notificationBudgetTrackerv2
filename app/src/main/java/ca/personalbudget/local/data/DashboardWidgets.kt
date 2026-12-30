package ca.personalbudget.local.data

import java.time.LocalDate
import java.time.YearMonth
import java.util.Base64
import java.util.UUID

/** Instance IDs contain only presentation settings; the existing comma-separated layout format
 * and backup format remain valid. Multiple instances of a metric are expected. */
object DashboardWidgets {
    const val PREFIX = "widget:"
    enum class Metric(val label:String) {
        EXPENSES("Net expenses"), INCOME("Income"), SAVINGS("Net savings"), BALANCE("Current balance / net worth"),
        OUT("Money out"), REFUNDS("Refunds"), COUNT("Posted ledger entries")
    }
    enum class Scope(val label:String){ HOUSEHOLD("All accounts"), ACCOUNT("One account"), CATEGORY("One category") }
    enum class Size(val label:String){ SMALL("Small · half width"), MEDIUM("Medium · full width"), FULL("Large · full width") }
    enum class Style(val label:String){ NUMBER("Number"), BAR("Bar chart"), LINE("Line chart"), DONUT("Donut chart") }
    data class Spec(val instance:String=UUID.randomUUID().toString(),val metric:Metric=Metric.EXPENSES,
        val scope:Scope=Scope.HOUSEHOLD,val target:String="",val size:Size=Size.SMALL,val style:Style=Style.NUMBER,
        val title:String="") {
        fun label(accounts:List<FinancialAccount>):String=title.ifBlank {
            val label=when(scope){
                Scope.HOUSEHOLD->""
                Scope.ACCOUNT->accounts.firstOrNull{it.id==target}?.name?:"Missing account"
                Scope.CATEGORY->target
            }
            if(label.isBlank())metric.label else "$label · ${metric.label}"
        }
    }
    private val encoder=Base64.getUrlEncoder().withoutPadding()
    private val decoder=Base64.getUrlDecoder()
    private fun b64(s:String)=encoder.encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun plain(s:String)=String(decoder.decode(s),Charsets.UTF_8)
    fun valid(s:Spec):Boolean = s.instance.matches(Regex("[0-9a-fA-F-]{36}")) &&
        s.title.length<=80 && s.target.length<=160 &&
        (if(s.scope==Scope.HOUSEHOLD)s.target.isEmpty() else s.target.isNotBlank()) &&
        (s.metric!=Metric.BALANCE||s.scope!=Scope.CATEGORY&&s.style==Style.NUMBER) &&
        (s.style!=Style.DONUT||s.metric!=Metric.SAVINGS) &&
        (s.size!=Size.SMALL||s.style==Style.NUMBER)
    fun encode(s:Spec):String {
        require(valid(s))
        return PREFIX+listOf(s.instance,s.metric.name,s.scope.name,b64(s.target),s.size.name,s.style.name,b64(s.title)).joinToString(".")
    }
    fun decode(id:String):Spec? {
        if(!id.startsWith(PREFIX)||id.length>1000)return null
        return runCatching {
            val p=id.removePrefix(PREFIX).split(".")
            require(p.size==7)
            Spec(p[0],Metric.valueOf(p[1]),Scope.valueOf(p[2]),plain(p[3]),Size.valueOf(p[4]),Style.valueOf(p[5]),plain(p[6]))
                .takeIf{valid(it)&&encode(it)==id}
        }.getOrNull()
    }

    data class Point(val day:LocalDate,val value:Long,val count:Int)
    data class Result(val amount:Long?,val currency:String,val count:Boolean,val points:List<Point>,val rows:List<Transaction>,val excluded:Int,
        val unavailable:Boolean=false)
    fun calculate(spec:Spec,month:YearMonth,rows:List<Transaction>,accounts:List<FinancialAccount>,balances:Map<String,Long>,
        portfolio:PortfolioPresentation.Overview,splits:List<TransactionSplit>,usd:Double?,inr:Double?,categories:List<Category>):Result {
        if(spec.scope==Scope.ACCOUNT&&accounts.none{it.id==spec.target} ||
            spec.scope==Scope.CATEGORY&&categories.none{it.name==spec.target})return Result(null,"CAD",false,emptyList(),emptyList(),0,true)
        val account=accounts.firstOrNull{it.id==spec.target&&spec.scope==Scope.ACCOUNT}
        if(spec.metric==Metric.BALANCE){
            if(account!=null){
                val value=portfolio.accounts.firstOrNull{it.account.id==account.id}
                return Result(value?.value?:balances[account.id],value?.currency?:account.currency,false,emptyList(),emptyList(),
                    if(value?.partial==true)1 else 0)
            }
            return Result(portfolio.assets-portfolio.liabilities,"CAD",false,emptyList(),emptyList(),if(portfolio.missingRates)1 else 0)
        }
        // Maintain identical category-split, refund, status and FX behavior to the household ledger.
        val scoped=rows.filter{YearMonth.from(StatementDates.localDay(it.occurredAt))==month&&it.status=="POSTED"&&it.kind!="HOLD"&&
            (account==null||it.accountId==account.id)}
        val bySplit=splits.groupBy{it.transactionId}
        val candidates=if(spec.scope==Scope.CATEGORY)scoped.filter{tx->
            if(FinancePlanning.validSplits(tx,bySplit[tx.id].orEmpty()))bySplit[tx.id].orEmpty().any{it.category==spec.target}
            else tx.category==spec.target
        }else scoped
        val flowRows=if(spec.metric==Metric.OUT||spec.metric==Metric.COUNT)candidates else InvestmentTracking.householdRows(candidates,accounts)
        val relevant=flowRows.filter{tx->when(spec.metric){
            Metric.EXPENSES -> tx.kind in setOf("PURCHASE","FEE","REFUND")
            Metric.INCOME -> tx.kind=="INCOME"
            Metric.SAVINGS -> tx.kind in setOf("PURCHASE","FEE","REFUND","INCOME")
            Metric.OUT -> tx.direction=="OUTFLOW"
            Metric.REFUNDS -> tx.kind=="REFUND"
            Metric.COUNT -> true
            Metric.BALANCE -> false
        }}
        fun amount(group:List<Transaction>):Pair<Long,Int>{
            if(spec.metric==Metric.COUNT)return group.size.toLong() to 0
            val summary=BudgetAnalytics.summarize(group,usd,inr,splits,accounts)
            val category=spec.scope==Scope.CATEGORY
            return when(spec.metric){
                Metric.EXPENSES -> (if(category)summary.categories[spec.target]?:0L else summary.expenses) to summary.unconverted
                Metric.INCOME -> summary.income to summary.unconverted
                Metric.SAVINGS -> (if(category)summary.income-(summary.categories[spec.target]?:0L) else summary.savings) to summary.unconverted
                Metric.REFUNDS -> (if(category)-(summary.categories[spec.target]?:0L) else -summary.expenses) to summary.unconverted
                Metric.OUT -> {
                    // Gross money-out is intentionally distinct from net expenses; honor valid split weights.
                    val converted=group.map{tx->
                        val v=Money.cad(tx.amountMinor,tx.currency,usd,inr)
                        if(v==null) null else if(category&&FinancePlanning.validSplits(tx,bySplit[tx.id].orEmpty())){
                            val isolated=BudgetAnalytics.summarize(listOf(tx),usd,inr,splits,accounts)
                            (isolated.categories[spec.target]?:0L).let{ kotlin.math.abs(it) }
                        } else v
                    }
                    converted.filterNotNull().sum() to converted.count{it==null}
                }
                else -> 0L to 0
            }
        }
        val byDay=relevant.groupBy{StatementDates.localDay(it.occurredAt)}
        val points=(1..month.lengthOfMonth()).map{d->
            val day=month.atDay(d);val values=byDay[day].orEmpty()
            Point(day,amount(values).first,values.size)
        }
        val (total,missing)=amount(relevant)
        return Result(total,"CAD",spec.metric==Metric.COUNT,points,relevant.sortedByDescending{it.occurredAt},missing)
    }

    data class Preset(val name:String,val ids:List<String>,val compact:Boolean)
    fun presetKey(screen:String):String?=ScreenLayouts.preferenceKey(screen)?.let{"dashboard_presets_"+it}
    fun encodePresets(presets:List<Preset>):String = presets.take(10).joinToString("\n"){
        listOf(b64(it.name.take(60)),if(it.compact)"1" else "0",b64(it.ids.joinToString(","))).joinToString(".")
    }
    fun decodePresets(screen:String,raw:String?):List<Preset> =
        raw.orEmpty().take(160_000).lineSequence().take(10).mapNotNull{line->runCatching{
            val p=line.split(".");require(p.size==3&&p[1] in setOf("0","1"))
            val name=plain(p[0]);require(name.isNotBlank()&&name.length<=60)
            Preset(name,ScreenLayouts.load(screen,plain(p[2])),p[1]=="1")
        }.getOrNull()}.distinctBy{it.name.lowercase(java.util.Locale.ROOT)}.toList()
}
