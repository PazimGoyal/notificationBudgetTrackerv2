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
        OUT("Money out"), REFUNDS("Refunds"), COUNT("Posted ledger entries"),
        GROSS_PURCHASES("Gross purchases"), FEES("Fees and interest"), MONEY_IN("Money in"),
        NET_FLOW("Net account cash flow"), TRANSFER_IN("Transfers received"), TRANSFER_OUT("Transfers sent"),
        CARD_PAYMENTS("Credit card payments sent"), PURCHASE_COUNT("Purchase count"), AVG_PURCHASE("Average purchase"),
        LARGEST_PURCHASE("Largest purchase"), REVIEW_COUNT("Needs review"), DUPLICATE_COUNT("Possible duplicates"),
        PENDING_COUNT("Pending records"), UNASSIGNED_COUNT("Unassigned records"), UNCONFIRMED_COUNT("Unconfirmed posted")

    }
    enum class Scope(val label:String){ HOUSEHOLD("All accounts"), ACCOUNT("One account"), CATEGORY("One category") }
    enum class Size(val label:String){ SMALL("Small · half width"), MEDIUM("Medium · full width"), FULL("Large · full width") }
    enum class Style(val label:String){
        NUMBER("Number"), BAR("Daily bars"), LINE("Daily line"), DONUT("Daily donut"),
        AREA("Filled area"), CUMULATIVE("Cumulative month"), WEEKLY("Weekly bars"), HISTORY("Six-month trend"),
        HEATMAP("Calendar heatmap"), CATEGORY_RANK("Category ranking"), ACCOUNT_RANK("Account ranking"),
        MERCHANT_RANK("Merchant ranking"), CATEGORY_DONUT("Category donut")
    }
    val countMetrics=setOf(Metric.COUNT,Metric.PURCHASE_COUNT,Metric.REVIEW_COUNT,Metric.DUPLICATE_COUNT,Metric.PENDING_COUNT,Metric.UNASSIGNED_COUNT,Metric.UNCONFIRMED_COUNT)
    private val signedMetrics=setOf(Metric.SAVINGS,Metric.NET_FLOW)
    private val nonAdditive=setOf(Metric.AVG_PURCHASE,Metric.LARGEST_PURCHASE)
    val rankingStyles=setOf(Style.CATEGORY_RANK,Style.ACCOUNT_RANK,Style.MERCHANT_RANK,Style.CATEGORY_DONUT)
    fun styleAllowed(metric:Metric,scope:Scope,size:Size,style:Style):Boolean =
        (size!=Size.SMALL||style==Style.NUMBER)&&(metric!=Metric.BALANCE||style==Style.NUMBER)&&
        (style !in setOf(Style.DONUT,Style.CATEGORY_DONUT)||metric !in signedMetrics+nonAdditive)&&
        (style!=Style.CUMULATIVE||metric !in nonAdditive)&&
        (style !in setOf(Style.CATEGORY_RANK,Style.CATEGORY_DONUT)||scope!=Scope.CATEGORY&&metric !in countMetrics+nonAdditive)&&
        (style!=Style.ACCOUNT_RANK||scope!=Scope.ACCOUNT)
    fun templates():List<Spec> = Metric.entries.map{Spec(metric=it)}+listOf(
        Spec(metric=Metric.EXPENSES,size=Size.FULL,style=Style.CATEGORY_DONUT,title="Spending by category"),
        Spec(metric=Metric.EXPENSES,size=Size.FULL,style=Style.ACCOUNT_RANK,title="Expenses by account"),
        Spec(metric=Metric.OUT,size=Size.FULL,style=Style.ACCOUNT_RANK,title="Money out by account"),
        Spec(metric=Metric.EXPENSES,size=Size.FULL,style=Style.MERCHANT_RANK,title="Top merchants"),
        Spec(metric=Metric.EXPENSES,size=Size.FULL,style=Style.HEATMAP,title="Spending calendar"),
        Spec(metric=Metric.GROSS_PURCHASES,size=Size.MEDIUM,style=Style.CUMULATIVE,title="Cumulative purchasing"),
        Spec(metric=Metric.EXPENSES,size=Size.MEDIUM,style=Style.WEEKLY,title="Weekly expenses"),
        Spec(metric=Metric.SAVINGS,size=Size.FULL,style=Style.HISTORY,title="Six-month savings"),
        Spec(metric=Metric.INCOME,size=Size.FULL,style=Style.AREA,title="Daily income area"),
        Spec(metric=Metric.REVIEW_COUNT,size=Size.MEDIUM,style=Style.ACCOUNT_RANK,title="Review by account")
    )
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
        (s.metric!=Metric.BALANCE||s.scope!=Scope.CATEGORY) &&
        styleAllowed(s.metric,s.scope,s.size,s.style)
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
    data class Segment(val label:String,val value:Long)
    data class Result(val amount:Long?,val currency:String,val count:Boolean,val points:List<Point>,val rows:List<Transaction>,val excluded:Int,
        val unavailable:Boolean=false,val chartPoints:List<Point> = points,val segments:List<Segment> = emptyList(),val historyExcluded:Int=0)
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
        val bySplit=splits.groupBy{it.transactionId}
        val isCount=spec.metric in countMetrics
        fun includes(tx:Transaction,cat:String)=if(FinancePlanning.validSplits(tx,bySplit[tx.id].orEmpty()))
            bySplit[tx.id].orEmpty().any{it.category==cat}else tx.category==cat
        val statusMetrics=setOf(Metric.REVIEW_COUNT,Metric.DUPLICATE_COUNT,Metric.PENDING_COUNT,Metric.UNASSIGNED_COUNT)
        val scoped=rows.filter{tx->
            (account==null||tx.accountId==account.id)&&
                (spec.scope!=Scope.CATEGORY||includes(tx,spec.target))&&
                (spec.metric in statusMetrics||tx.status=="POSTED"&&tx.kind!="HOLD")
        }
        val householdMetrics=setOf(Metric.EXPENSES,Metric.INCOME,Metric.SAVINGS,Metric.REFUNDS,Metric.GROSS_PURCHASES,Metric.FEES,Metric.PURCHASE_COUNT,Metric.AVG_PURCHASE,Metric.LARGEST_PURCHASE)
        val flowRows=if(spec.metric in householdMetrics)InvestmentTracking.householdRows(scoped,accounts)else scoped
        val allRelevant=flowRows.filter{tx->when(spec.metric){
            Metric.EXPENSES -> tx.kind in setOf("PURCHASE","FEE","REFUND")
            Metric.INCOME -> tx.kind=="INCOME"
            Metric.SAVINGS -> tx.kind in setOf("PURCHASE","FEE","REFUND","INCOME")
            Metric.OUT -> tx.direction=="OUTFLOW"
            Metric.MONEY_IN -> tx.direction=="INFLOW"
            Metric.NET_FLOW -> true
            Metric.REFUNDS -> tx.kind=="REFUND"
            Metric.GROSS_PURCHASES,Metric.PURCHASE_COUNT,Metric.AVG_PURCHASE,Metric.LARGEST_PURCHASE -> tx.kind=="PURCHASE"
            Metric.FEES -> tx.kind=="FEE"
            Metric.TRANSFER_IN -> tx.kind=="TRANSFER"&&tx.direction=="INFLOW"
            Metric.TRANSFER_OUT -> tx.kind=="TRANSFER"&&tx.direction=="OUTFLOW"
            Metric.CARD_PAYMENTS -> tx.kind=="CARD_PAYMENT"&&tx.direction=="OUTFLOW"
            Metric.REVIEW_COUNT -> tx.status=="REVIEW"
            Metric.DUPLICATE_COUNT -> tx.status=="DUPLICATE_REVIEW"
            Metric.PENDING_COUNT -> tx.status=="PENDING"
            Metric.UNASSIGNED_COUNT -> tx.accountId==null
            Metric.UNCONFIRMED_COUNT -> !tx.userConfirmed
            Metric.COUNT -> true
            Metric.BALANCE -> false
        }}
        val relevant=allRelevant.filter{YearMonth.from(StatementDates.localDay(it.occurredAt))==month}
        val scopedCategory=spec.target.takeIf{spec.scope==Scope.CATEGORY}
        fun converted(tx:Transaction,cat:String?):Long? {
            val value=Money.cad(tx.amountMinor,tx.currency,usd,inr)?:return null
            if(cat==null)return value
            val parts=bySplit[tx.id].orEmpty()
            if(!FinancePlanning.validSplits(tx,parts))return if(tx.category==cat)value else 0
            // Convert cumulative split amounts to preserve the exact converted total.
            var native=0L;var previous=0L;var selected=0L
            for(part in parts){
                native+=part.amount
                val cumulative=if(native==tx.amountMinor)value else Money.cad(native,tx.currency,usd,inr)?:0L
                if(part.category==cat)selected+=cumulative-previous
                previous=cumulative
            }
            return selected
        }
        fun amount(group:List<Transaction>,cat:String?=scopedCategory):Pair<Long,Int>{
            if(isCount)return group.size.toLong() to 0
            val values=group.map{tx->converted(tx,cat)?.let{v->
                when(spec.metric){
                    Metric.EXPENSES -> if(tx.kind=="REFUND")-v else v
                    Metric.SAVINGS -> if(tx.kind in setOf("INCOME","REFUND"))v else -v
                    Metric.NET_FLOW -> if(tx.direction=="INFLOW")v else -v
                    else -> v
                }
            }}
            val known=values.filterNotNull()
            val total=when(spec.metric){
                Metric.AVG_PURCHASE->if(known.isEmpty())0L else known.sum()/known.size
                Metric.LARGEST_PURCHASE->known.maxOrNull()?:0L
                else->known.sum()
            }
            return total to values.count{it==null}
        }
        val byDay=relevant.groupBy{StatementDates.localDay(it.occurredAt)}
        val points=(1..month.lengthOfMonth()).map{d->
            val day=month.atDay(d);val values=byDay[day].orEmpty()
            Point(day,amount(values).first,values.size)
        }
        val monthly=(5 downTo 0).map{month.minusMonths(it.toLong())}
        val historyRows=if(spec.style==Style.HISTORY)allRelevant.filter{YearMonth.from(StatementDates.localDay(it.occurredAt)) in monthly}else emptyList()
        val byMonth=historyRows.groupBy{YearMonth.from(StatementDates.localDay(it.occurredAt))}
        var running=0L
        val chartPoints=when(spec.style){
            Style.CUMULATIVE -> points.map{p->running+=p.value;p.copy(value=running)}
            Style.WEEKLY -> points.chunked(7).map{period->val entries=period.flatMap{byDay[it.day].orEmpty()};Point(period.first().day,amount(entries).first,entries.size)}
            Style.HISTORY -> monthly.map{m->val entries=byMonth[m].orEmpty();Point(m.atDay(1),amount(entries).first,entries.size)}
            else->points
        }
        val segments=when(spec.style){
            Style.CATEGORY_RANK,Style.CATEGORY_DONUT -> relevant.flatMap{tx->
                val p=bySplit[tx.id].orEmpty()
                if(FinancePlanning.validSplits(tx,p))p.map{it.category}else listOf(tx.category)
            }.distinct().map{cat->Segment(cat,amount(relevant.filter{includes(it,cat)},cat).first)}
            Style.ACCOUNT_RANK->relevant.groupBy{it.accountId}.map{(id,group)->Segment(accounts.firstOrNull{it.id==id}?.name?:"Unassigned",amount(group).first)}
            Style.MERCHANT_RANK->relevant.groupBy{it.merchant}.map{(name,group)->Segment(name,amount(group).first)}
            else->emptyList()
        }.filter{it.value!=0L}.sortedByDescending{kotlin.math.abs(it.value.toDouble())}
        val (total,missing)=amount(relevant)
        return Result(total,"CAD",isCount,points,relevant.sortedByDescending{it.occurredAt},missing,false,chartPoints,segments,
            if(spec.style==Style.HISTORY)amount(historyRows).second else 0)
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
