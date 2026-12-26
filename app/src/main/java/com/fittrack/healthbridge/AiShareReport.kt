package com.fittrack.healthbridge

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.math.BigDecimal

/** Local report; no identifiers, free-text notes, profile data or network integration. */
internal object AiShareReport {
    enum class Range(val label:String) {
        WEEK("Last 7 days"), MONTH("Last 30 days"), HALF_YEAR("Last 6 months"), YEAR("Last 1 year");
        fun start(end:LocalDate)=when(this){
            WEEK->end.minusDays(6); MONTH->end.minusDays(29)
            HALF_YEAR->end.plusDays(1).minusMonths(6); YEAR->end.plusDays(1).minusYears(1)
        }
    }
    data class Series(val label:String,val unit:String,val points:List<Pair<LocalDate,Double>>,val additive:Boolean=false)
    data class HabitDay(val date:LocalDate,val state:String,val amount:Double?=null)
    data class HabitSummary(val label:String,val days:List<HabitDay>,val unit:String="")
    fun safeLabel(raw:String):String=raw
        .replace(Regex("[\\p{Cntrl}\\p{Cf}]")," ")
        .replace(Regex("[\\w.+-]+@[\\w.-]+\\.[A-Za-z]{2,}"),"[redacted]")
        .replace(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),"[redacted]")
        .replace(Regex("[+]?[0-9][0-9() .-]{7,}[0-9]"),"[redacted]")
        .replace(Regex("\\s+")," ").trim().take(72).ifBlank{"Unnamed"}
    private fun number(value:Double)=BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
    // UTF-16 parcel overhead remains well below shared Binder's transaction limit.
    const val MAX_CHARS=90_000
    fun build(range:Range,end:LocalDate,demo:Boolean,series:List<Series>,habits:List<HabitSummary>):String {
        val start=range.start(end)
        val days=ChronoUnit.DAYS.between(start,end)+1
        val data=series.map{it.copy(points=it.points.filter{(date,v)->date in start..end && v.isFinite() && v>=0}.sortedBy{it.first})}
        fun render(detail:Boolean):String=buildString{
            appendLine("FitTrack AI - "+if(demo)"DEMO / SAMPLE DATA ONLY (not real health records)" else "Saved personal health records")
            appendLine("Range: ${range.label}, $start through $end (inclusive, $days days).")
            appendLine("Please analyze trends and consistency, identify missing observations, and distinguish recorded changes from estimates. Do not infer diagnoses or unrecorded values.")
            appendLine("Scope: local saved scale, imported and manual daily values using FitTrack report source selection (overlapping totals not added), regional tape changes, active habit outcomes and manual workout titles. Manual workout breakdown is not additional exercise to add to daily totals. Scale composition is scale-reported; daily metric readings may come from different weigh-ins.")
            appendLine("Missing values are not zero. No entry for a date means not recorded. Recorded zero is shown as 0. Long ranges use consecutive seven-day summaries. Tape entries are recorded changes, not daily estimates. Profile data, identifiers, notes and photos excluded; habit/workout labels are included.")
            appendLine()
            appendLine("ACTIVE HABITS")
            if(habits.isEmpty())appendLine("No active habits recorded.")
            val shown=habits.take(200)
            shown.forEachIndexed{i,h->
                val included=h.days.filter{it.date in start..end}.sortedBy{it.date}
                fun counts(values:List<HabitDay>):String {
                    val counts=listOf("COMPLETE","MISSED","NO_DATA","PENDING","UNSCHEDULED","FUTURE").joinToString(", "){state->"${state.lowercase().replace('_',' ')}=${values.count{it.state==state}}"}
                    val amounts=values.mapNotNull{it.amount?.takeIf{n->n.isFinite()&&n>=0}}
                    return counts+if(amounts.isEmpty()||h.unit.isBlank()||!amounts.sum().isFinite())"" else ", recorded amount total=${number(amounts.sum())} ${safeLabel(h.unit)} (${amounts.size} observed days)"
                }
                appendLine("Habit ${i+1} (${safeLabel(h.label)}): ${counts(included)}")
                if(detail){
                    if(days<=30)included.forEach{
                        val amount=it.amount?.takeIf{n->n.isFinite()&&n>=0&&h.unit.isNotBlank()}
                        appendLine("${it.date}: ${it.state.lowercase().replace('_',' ')}"+(amount?.let{n->", recorded ${number(n)} ${safeLabel(h.unit)}"}?:""))
                    }
                    else included.groupBy{ChronoUnit.DAYS.between(start,it.date)/7}.forEach{(week,values)->
                        val from=start.plusDays(week*7)
                        appendLine("$from through ${from.plusDays(6).coerceAtMost(end)}: ${counts(values)}")
                    }
                }
            }
            if(habits.size>shown.size)appendLine("${habits.size-shown.size} additional active habits omitted to keep share size safe.")
            val shownSeries=data.take(250)
            for(s in shownSeries){
                appendLine()
                appendLine(safeLabel(s.label)+if(s.unit.isNotBlank())" (${safeLabel(s.unit)})" else "")
                if(s.points.isEmpty()){appendLine("No recorded values in range.");continue}
                val first=s.points.first();val last=s.points.last()
                appendLine("Recorded observations: ${s.points.size}; recorded days: ${s.points.map{it.first}.distinct().size}/$days; first ${first.first}: ${number(first.second)}; last ${last.first}: ${number(last.second)}")
                if(s.additive) s.points.sumOf{it.second}.takeIf{it.isFinite()}?.let{appendLine("Recorded total: ${number(it)}")}
                if(!detail)continue
                if(days<=30)s.points.forEach{(date,value)->appendLine("$date: ${number(value)}")}
                else s.points.groupBy{ChronoUnit.DAYS.between(start,it.first)/7}.forEach{(index,points)->
                    val from=start.plusDays(index*7);val to=from.plusDays(6).coerceAtMost(end)
                    val values=points.map{it.second}
                    appendLine("$from to $to: n=${values.size}, ${if(s.additive&&values.sum().isFinite())"sum=${number(values.sum())}, " else ""}first=${number(values.first())}, last=${number(values.last())}, min=${number(values.min())}, max=${number(values.max())}")
                }
            }
            if(data.size>shownSeries.size)appendLine("${data.size-shownSeries.size} additional series omitted to keep share size safe.")
        }
        // Limit precision for corrupt/outlier numeric representations without altering ordinary source values.
        val full=render(true)
        if(full.length<=MAX_CHARS)return full
        val compact=render(false)+"\nDetailed rows omitted to keep Android sharing safe; period-level summaries retained.\n"
        if(compact.length<=MAX_CHARS)return compact
        // Pathological data cannot be transmitted or silently truncated; choose shorter range.
        return "FitTrack AI - "+if(demo)"DEMO / SAMPLE DATA ONLY: report too large. Choose a shorter range." else "Report too large. Choose a shorter range."
    }
}
