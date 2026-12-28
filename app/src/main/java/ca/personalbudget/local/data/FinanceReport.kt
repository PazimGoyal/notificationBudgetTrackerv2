package ca.personalbudget.local.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.YearMonth

object FinanceReport {
    suspend fun export(context:Context,uri:Uri,month:YearMonth,total:MonthlySummary,card:MonthlySummary,plan:MonthlyPlan?,defaultCardLimit:Long,limits:Map<String,Long>)=withContext(Dispatchers.IO){
        fun csv(value:String):String {
            val safe=if(value.firstOrNull() in listOf('=','+','-','@','\t','\r')) "'"+value else value
            return "\""+safe.replace("\"","\"\"")+"\""
        }
        fun amount(value:Long)=BigDecimal.valueOf(value,2).toPlainString()
        val lines=mutableListOf(
            "Period,Metric,CAD amount",
            "$month,Income,${amount(total.income)}",
            "$month,Expenses,${amount(total.expenses)}",
            "$month,Net savings,${amount(total.savings)}",
            "$month,Credit-card spending,${amount(card.expenses)}",
            "$month,Credit-card limit,${amount(plan?.cardLimit?:defaultCardLimit)}",
            "$month,Unconverted transaction count,${total.unconverted}"
        )
        plan?.let{lines.add("$month,Expected income,${amount(it.incomeTarget)}");lines.add("$month,Household limit,${amount(it.householdLimit)}")}
        lines.add("");lines.add("Category,Budget CAD,Actual CAD,Remaining CAD")
        (limits.keys+total.categories.keys).distinct().sorted().forEach{category->
            val budget=limits[category];val actual=total.categories[category]?:0
            lines.add(listOf(csv(category),budget?.let(::amount).orEmpty(),amount(actual),budget?.let{amount(it-actual)}.orEmpty()).joinToString(","))
        }
        context.contentResolver.openOutputStream(uri,"wt")?.bufferedWriter()?.use{it.write(lines.joinToString("\r\n"))}?:error("Could not open report file.")
    }
}

data class HoldingPriceChange(val old:AssetHolding,val newValue:Long,val price:String)
object HoldingPrices {
    fun total(quantity:String,price:String):Long?=runCatching{
        val q=BigDecimal(quantity);val p=BigDecimal(price)
        require(q.signum()>0&&p.signum()>=0)
        q.multiply(p).movePointRight(2).setScale(0,java.math.RoundingMode.HALF_EVEN).longValueExact()
    }.getOrNull()

    fun preview(rows:CsvManager.CsvPreview,holdings:List<AssetHolding>):List<HoldingPriceChange>{
        val symbol=rows.headers.indexOfFirst{it.trim().equals("symbol",true)||it.trim().equals("ticker",true)}
        val price=rows.headers.indexOfFirst{it.trim().equals("price",true)}
        val currency=rows.headers.indexOfFirst{it.trim().equals("currency",true)}
        require(symbol>=0&&price>=0&&currency>=0){"Use CSV headers symbol, price, currency."}
        val seen=mutableSetOf<Pair<String,String>>()
        val changes=mutableListOf<HoldingPriceChange>()
        rows.transactionRows.forEachIndexed{i,row->
            val ticker=row.getOrNull(symbol)?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
            val code=row.getOrNull(currency)?.trim()?.uppercase(java.util.Locale.ROOT).orEmpty()
            val unit=row.getOrNull(price)?.trim().orEmpty()
            require(ticker.isNotBlank()&&Money.validCurrency(code)&&unit.matches(Regex("""\d+(?:\.\d+)?"""))){"Price row ${i+2} is invalid."}
            require(seen.add(ticker to code)){"Duplicate price for $ticker $code."}
            holdings.filter{it.symbol.equals(ticker,true)&&it.currency.equals(code,true)}.forEach{h->
                val value=total(h.quantity,unit)?:error("Invalid quantity or price for $ticker.")
                changes.add(HoldingPriceChange(h,value,unit))
            }
        }
        require(changes.isNotEmpty()){"No ticker and currency pairs matched your holdings."}
        return changes
    }
}
