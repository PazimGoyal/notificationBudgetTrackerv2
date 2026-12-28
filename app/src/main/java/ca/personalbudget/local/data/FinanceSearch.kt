package ca.personalbudget.local.data

import java.time.LocalDate
import java.time.YearMonth

data class InterpretedSearch(val merchant:String,val minimum:String,val maximum:String,val from:String,val to:String,val kind:String)

/** Offline, deterministic parsing of a deliberately limited plain-language filter grammar. */
object FinanceSearch {
    fun interpret(query:String,today:LocalDate=LocalDate.now()):InterpretedSearch {
        var text=query.trim()
        var min="";var max="";var from="";var to="";var kind="All types"
        val range=Regex("""(?i)\b(last month|this month|last 30 days|this year)\b""").find(text)
        if(range!=null){
            val period=when(range.value.lowercase(java.util.Locale.ROOT)){
                "last month"->YearMonth.from(today).minusMonths(1).let{it.atDay(1) to it.atEndOfMonth()}
                "this month"->YearMonth.from(today).let{it.atDay(1) to today}
                "last 30 days"->today.minusDays(29) to today
                else->today.withDayOfYear(1) to today
            }
            from=period.first.toString();to=period.second.toString();text=text.removeRange(range.range)
        }
        val amount=Regex("""(?i)\b(over|above|at least|under|below|at most)\s+\$?\s*(\d[\d,]*(?:\.\d{1,2})?)""")
        text=amount.replace(text){m->
            val parsed=Money.parse(m.groupValues[2])
            if(parsed!=null&&parsed>=0){
                val op=m.groupValues[1].lowercase(java.util.Locale.ROOT)
                when(op){
                    "over","above"->if(parsed<Long.MAX_VALUE)min=java.math.BigDecimal.valueOf(parsed+1,2).toPlainString()
                    "at least"->min=java.math.BigDecimal.valueOf(parsed,2).toPlainString()
                    "under","below"->max=java.math.BigDecimal.valueOf((parsed-1).coerceAtLeast(0),2).toPlainString()
                    else->max=java.math.BigDecimal.valueOf(parsed,2).toPlainString()
                }; ""
            }else m.value
        }
        val type=Regex("""(?i)\b(income|refunds|purchases|transfers|fees)\b""").find(text)
        if(type!=null){
            kind=when(type.value.lowercase(java.util.Locale.ROOT)){"income"->"INCOME";"refunds"->"REFUND";"purchases"->"PURCHASE";"transfers"->"TRANSFER";else->"FEE"}
            text=text.removeRange(type.range)
        }
        text=text.replace(Regex("""(?i)^\s*(show me|find|show)\s+"""),"").replace(Regex("""\s+""")," ").trim()
        return InterpretedSearch(text,min,max,from,to,kind)
    }
}
