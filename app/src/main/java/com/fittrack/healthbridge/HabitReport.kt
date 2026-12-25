package com.fittrack.healthbridge

import java.time.LocalDate

/** Report outcomes count scheduled and observed days separately. Missing data
 * cannot silently become missed, and unfinished days remain pending. */
internal object HabitReport {
    data class Day(val date:LocalDate,val state:FitTrackHabits.Status,val amount:Double?=null){
        val scheduled:Boolean get()=state!=FitTrackHabits.Status.UNSCHEDULED&&state!=FitTrackHabits.Status.FUTURE
        val recordedAmount:Double? get()=if(scheduled)amount?.takeIf{it.isFinite()&&it>=0} else null
    }
    data class Period(val days:List<Day>){
        val complete:Int get()=days.count{it.state==FitTrackHabits.Status.COMPLETE}
        val missed:Int get()=days.count{it.state==FitTrackHabits.Status.MISSED}
        val noData:Int get()=days.count{it.state==FitTrackHabits.Status.NO_DATA}
        val pending:Int get()=days.count{it.state==FitTrackHabits.Status.PENDING}
        val unscheduled:Int get()=days.count{it.state==FitTrackHabits.Status.UNSCHEDULED}
        val future:Int get()=days.count{it.state==FitTrackHabits.Status.FUTURE}
        val scheduled:Int get()=complete+missed+noData+pending
        val observed:Int get()=complete+missed
        val percentage:Int? get()=if(observed==0)null else 100*complete/observed
        val latestAmount:Day? get()=days.filter{it.recordedAmount!=null}.maxByOrNull{it.date}
        val amountDays:Int get()=days.count{it.recordedAmount!=null}
    }

    // Keep the original four-column report schema and numeric Value cells.
    // Each status is represented by one dated 1-day row; period summary rows
    // are explicitly labelled, and absent/other-unit amounts are not written.
    fun csvRows(habit:FitTrackHabits.Habit,period:Period,end:LocalDate):List<String>{
        val prefix="Habit [${habit.id}] ${habit.name}"
        val periodPrefix="$prefix · Period ending $end (${period.days.size} days)"
        val rows=mutableListOf<String>()
        fun row(date:LocalDate,metric:String,value:Number,unit:String){
            rows.add(listOf(date.toString(),csvCell(metric),value.toString(),csvCell(unit)).joinToString(","))
        }
        period.days.sortedBy{it.date}.forEach{day->
            val status=when(day.state){
                FitTrackHabits.Status.COMPLETE->"Complete"
                FitTrackHabits.Status.MISSED->"Missed"
                FitTrackHabits.Status.NO_DATA->"No data"
                FitTrackHabits.Status.PENDING->"Pending"
                FitTrackHabits.Status.UNSCHEDULED->"Not scheduled"
                FitTrackHabits.Status.FUTURE->"Future"
            }
            row(day.date,"$prefix · Status: $status",1,"day")
            if(habit.isQuantitative)day.recordedAmount?.let{row(day.date,"$prefix · Recorded amount",it,habit.customUnit)}
        }
        listOf(
            "Completed days" to period.complete, "Scheduled days" to period.scheduled,
            "Observed outcomes" to period.observed, "Missed days" to period.missed,
            "No-data days" to period.noData, "Pending days" to period.pending,
            "Not scheduled" to period.unscheduled, "Future days" to period.future
        ).forEach{(metric,value)->row(end,"$periodPrefix · $metric",value,"days")}
        period.percentage?.let{row(end,"$periodPrefix · Completion of observed outcomes",it,"%")}
        if(habit.isQuantitative&&habit.target.isFinite()&&habit.target>0){
            row(end,"$periodPrefix · Current daily target",habit.target,habit.customUnit)
            row(end,"$periodPrefix · Days with matching-unit amounts",period.amountDays,"days")
        }
        return rows
    }
    private fun csvCell(raw:String):String{
        // User-provided units can contain punctuation. Keep comma/quote/newline
        // escaping valid and prevent a leading spreadsheet formula from running.
        val safe=if(raw.firstOrNull()?.let{it in listOf('=','+','-','@','\t','\r','\n')}==true)"'$raw" else raw
        return if(safe.any{it==','||it=='"'||it=='\n'||it=='\r'})"\""+safe.replace("\"","\"\"")+"\"" else safe
    }
}
