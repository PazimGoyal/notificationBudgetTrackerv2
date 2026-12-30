package ca.personalbudget.local.data

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/** Pure geometry-aware parser shared by screenshot and PDF preview. Never posts records. */
object ScreenshotRows {
    data class Line(val text:String,val top:Int,val left:Int,val right:Int,val bottom:Int=top+20)
    data class Row(val date:Long?,val description:String,val amountMinor:Long,val direction:String,val kind:String,val raw:String,
        val issues:List<String> = emptyList(),val currency:String?=null,val amountOptions:List<Long> = emptyList()) {
        val ready get()=date!=null&&description.isNotBlank()&&amountMinor>0&&issues.isEmpty()
    }
    private data class Visual(val text:String,val top:Int,val height:Int)
    private data class Amount(val minor:Long,val sign:Int,val code:String?,val direction:String?,val range:IntRange)
    private val months="(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)"
    private val datePrefix=Regex("""(?i)^\s*((?:(?:Mon(?:day)?|Tue(?:sday)?|Wed(?:nesday)?|Thu(?:rsday)?|Fri(?:day)?|Sat(?:urday)?|Sun(?:day)?)[, ]+)?(?:\d{4}-\d{2}-\d{2}|$months\s+\d{1,2}(?:,?\s+\d{4})?|\d{1,2}\s+$months(?:,?\s+\d{4})?|\d{1,2}[/\-]\d{1,2}(?:[/\-]\d{2,4})?))(?=\s|[,|·—]|$)""")
    private val dateWeekday=Regex("""(?i)^(?:Mon(?:day)?|Tue(?:sday)?|Wed(?:nesday)?|Thu(?:rsday)?|Fri(?:day)?|Sat(?:urday)?|Sun(?:day)?)[, ]+""")
    private val beforeMonth=Regex("""(?i)^(\d{1,2})\s+($months)(?:,?\s+(\d{4}))?$""")
    private val money=Regex("""(?i)(?<![\p{L}\d.,:/])(?:\(\s*)?([+\-−]?)\s*(CAD|USD|EUR|GBP|INR|C\$|US\$|\$|€|£|₹)?\s*([+\-−]?)\s*((?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\.\d{2})(?![\d.,:/]|\s*%)\s*(\))?\s*(CAD|USD|EUR|GBP|INR|CR|DR)?(?![\p{L}\d])""")
    private val summary=Regex("""(?i)^(?:total(?: balance| value| purchases?| payments?| credits?| debits?)?|(?:account|available|running|current|opening|closing|statement|previous|new|remaining) balance|balance(?: as of)?|minimum payment|payment due|credit limit|available credit|cash\s*back (?:summary|balance|earned|available|dollars)|rewards (?:balance|summary)|total rewards)(?:\b|:)""")
    private val chrome=Regex("""(?i)^(?:transactions?|recent transactions|search(?: transactions)?|sort by|filter|date\s+(?:description|transaction)|description\s+(?:amount|debit)|amount\s+(?:balance|credit)|posted transactions|account details|view all|show more|page \d+ of \d+|statement period)\s*(?:[:|].*)?$""")
    private val metadata=Regex("""(?i)^(?:deposit|withdrawal|bill payment|transfer|purchase|payment|e-?transfer|card purchase|debit(?: card)? purchase|refund|credit|debit|posted|pending|pre.authorization|authorized|processed|transaction details|online banking|card ending\s+\d{4})\s*$""")
    private fun code(mark:String)=when(mark.uppercase(Locale.ROOT)){
        "C\$","CAD"->"CAD";"US\$","USD"->"USD";"EUR","€"->"EUR";"GBP","£"->"GBP";"INR","₹"->"INR";else->null
    }
    private fun amounts(text:String):List<Amount> = money.findAll(text).mapNotNull{m->
        val suffix=m.groupValues[6].uppercase(Locale.ROOT)
        val sign=when{m.value.trimStart().startsWith("(")||m.groupValues[1] in listOf("-","−")||m.groupValues[3] in listOf("-","−")->-1
            m.groupValues[1]=="+"||m.groupValues[3]=="+"->1;else->0}
        val value=Money.parse(m.groupValues[4])?.takeIf{it>0}?:return@mapNotNull null
        Amount(value,sign,code(suffix)?:code(m.groupValues[2]),when(suffix){"CR"->"INFLOW";"DR"->"OUTFLOW";else->null},m.range)
    }.toList()
    private fun normalizeDate(token:String,year:Int):String {
        val t=token.trim().replace(dateWeekday,"")
        beforeMonth.matchEntire(t)?.let{m->return m.groupValues[2]+" "+m.groupValues[1]+", "+m.groupValues[3].ifBlank{year.toString()}}
        return when{
            t.matches(Regex("(?i)$months\\s+\\d{1,2}"))->"$t, $year"
            t.matches(Regex("""\d{1,2}[/\-]\d{1,2}"""))->t+(if('/' in t)"/" else "-")+year
            t.matches(Regex("""\d{1,2}[/\-]\d{1,2}[/\-]\d{2}"""))->t.dropLast(2)+"20"+t.takeLast(2)
            else->t
        }
    }
    private fun dateMillis(value:String,order:String):Long?=StatementDates.parse(value,order)?.let{at->
        // Use noon on the statement's local date, rather than a guessed transaction time.
        StatementDates.localDay(at).atTime(12,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
    /** Merge OCR fragments in the same visual line with a resolution-relative tolerance. */
    private fun visual(input:List<Line>):List<Visual> {
        val clean=input.filter{it.text.isNotBlank()}.distinctBy{listOf(it.text,it.top,it.left,it.right)}
        val median=clean.map{(it.bottom-it.top).coerceAtLeast(1)}.sorted().let{it.getOrNull(it.size/2)?:20}
        val tolerance=(median*.48).toInt().coerceAtLeast(4)
        val groups=mutableListOf<MutableList<Line>>()
        for(line in clean.sortedWith(compareBy<Line>{it.top}.thenBy{it.left})){
            val last=groups.lastOrNull()
            // Baselines can differ slightly for labels and right-aligned currency amounts.
            if(last!=null&&abs(line.top-last.first().top)<=tolerance&&last.none{other->line.left<other.right&&other.left<line.right})last.add(line)
            else groups.add(mutableListOf(line))
        }
        return groups.map{g->Visual(g.sortedBy{it.left}.joinToString(" "){it.text.trim()}.replace(Regex("""\s+""")," "),g.minOf{it.top},median)}
    }
    fun plainLines(raw:String):List<Line> = raw.lines().mapIndexedNotNull{i,line->
        line.trim().takeIf{it.isNotBlank()}?.let{Line(it,i*30,0,it.length*9,i*30+22)}
    }
    fun inferredOrder(pages:List<List<Line>>,year:Int):String? =
        StatementDates.infer(pages.flatMap{visual(it)}.mapNotNull{datePrefix.find(it.text)?.groupValues?.get(1)?.let{d->normalizeDate(d,year)}})

    fun parse(input:List<Line>,accountType:String,dateOrder:String,year:Int,pdf:Boolean=false):List<Row> {
        val visual=visual(input)
        val order=if(dateOrder=="AUTO")inferredOrder(listOf(input),year)?:"AUTO" else dateOrder
        val out=mutableListOf<Row>()
        var activeDate:Long?=null
        val current=mutableListOf<String>()
        var previousTop:Int?=null
        fun flush(){
            if(current.isEmpty())return
            val lines=current.toList();current.clear()
            val candidates=lines.flatMap(::amounts)
            if(candidates.isEmpty())return
            val description=lines.map{money.replace(it," ").trim(' ','|','·','-','—',':')}.filter{it.isNotBlank()&&!metadata.matches(it)}
                .joinToString(" ").replace(Regex("""\s+""")," ").trim()
            if(description.isBlank()||description.none(Char::isLetter))return
            val issues=mutableListOf<String>()
            if(activeDate==null)issues.add("Date missing or ambiguous")
            if(candidates.size>1)issues.add("Multiple amounts: confirm transaction amount (not balance)")
            // Multiple values remain explicitly unselected; no PDF debit/credit column guessing.
            val chosen=candidates.first()
            val context=lines.joinToString(" ").lowercase(Locale.ROOT)
            val card=accountType=="CREDIT_CARD"
            val inWords=Regex("""(?i)\b(?:refund(?:ed)?|reversal|reversed|payroll|salary|deposit(?:ed)?|(?:e-?transfer|transfer|payment) received|payment thank you|thank you for your payment|cash\s*back(?: credit)?|interest earned|credit received)\b""")
            val outWords=Regex("""(?i)\b(?:withdrawal|debit|purchase|(?:e-?transfer|transfer) sent|bill payment|fee|charge)\b""")
            val inflow=inWords.containsMatchIn(context)
            val outflow=outWords.containsMatchIn(context)
            val direction=chosen.direction?:when{
                chosen.sign!=0->if(card){if(chosen.sign<0)"INFLOW" else "OUTFLOW"}else if(chosen.sign<0)"OUTFLOW" else "INFLOW"
                inflow&&!outflow->"INFLOW"
                else->"OUTFLOW"
            }
            if(chosen.sign==0&&chosen.direction==null&&!card&&inflow==outflow)issues.add("Confirm deposit or withdrawal")
            if(chosen.sign!=0&&inflow&&!outflow&&direction!="INFLOW")issues.add("Sign and description disagree")
            if(Regex("""(?i)\b(?:pending|pre.authorization|authorization hold)\b""").containsMatchIn(context))issues.add("Pending or authorization: confirm settled transaction")
            val kind=when{
                Regex("""(?i)\b(?:refund|reversal|reversed)\b""").containsMatchIn(context)->"Refund"
                card&&direction=="INFLOW"&&context.contains("payment")->"Card payment"
                Regex("""(?i)\b(?:transfer|interac|e-?transfer)\b""").containsMatchIn(context)->"Transfer"
                Regex("""(?i)\b(?:fee|interest charged)\b""").containsMatchIn(context)->"Fee"
                direction=="INFLOW"->"Deposit"
                card->"Card purchase"
                else->"Withdrawal"
            }
            // Keep original OCR for audit, not the invented interpretation.
            out.add(Row(activeDate,CategoryEngine.cleanMerchant(description).take(160),chosen.minor,direction,kind,
                (if(pdf)"[PDF OCR] " else "[Screenshot OCR] ")+lines.joinToString(" | "),issues,chosen.code,candidates.map{it.minor}.distinct()))
        }
        for(line in visual){
            var text=line.text.trim()
            if(text.isBlank())continue
            val header=datePrefix.find(text)
            if(header!=null){
                flush()
                val normalized=normalizeDate(header.groupValues[1],year)
                activeDate=dateMillis(normalized,if(normalized.firstOrNull()?.isLetter()==true||normalized.matches(Regex("""\d{4}-\d{2}-\d{2}""")))"AUTO" else order)
                text=text.substring(header.range.last+1).trim(' ','|','·','—',',')
                previousTop=null
                if(text.isBlank())continue
                // Some PDF tables have a posting date directly after a transaction date.
                val second=datePrefix.find(text)
                if(second!=null)text=text.substring(second.range.last+1).trim(' ','|','·','—',',')
            }
            if(summary.containsMatchIn(text)||chrome.matches(text)){flush();continue}
            val found=amounts(text)
            val desc=money.replace(text," ").trim(' ','|','·','-','—',':')
            val hasMerchant=desc.any(Char::isLetter)&&!metadata.matches(desc)
            val alreadyAmount=current.any{amounts(it).isNotEmpty()}
            // New merchant following a completed row is a new transaction, even when
            // today's screenshot packs rows closely. Amount-only lines may be balances.
            if(alreadyAmount&&hasMerchant)flush()
            else if(alreadyAmount&&found.isNotEmpty()&&previousTop!=null&&line.top-previousTop!!>line.height*3){
                flush()
            }
            // Avoid accumulating large unrelated header text before the first monetary row.
            if(current.size>=8&&!alreadyAmount)current.clear()
            current.add(text)
            previousTop=line.top
        }
        flush()
        return out
    }
}
