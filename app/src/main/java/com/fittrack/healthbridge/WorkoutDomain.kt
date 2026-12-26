package com.fittrack.healthbridge

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/** Local planner records are independent of routine edits; every session owns its exercise snapshots. */
internal object WorkoutDomain {
    val metrics = setOf("weight","reps","duration","distance")
    fun validId(id:String) = id.matches(Regex("[a-z0-9][a-z0-9-]{0,100}"))
    fun uuid() = UUID.randomUUID().toString()
    fun validUuid(id:String)=runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)
    fun validName(name:String)=name.isNotBlank()&&name==name.trim()&&name.length<=80&&name.none{it.isISOControl()}
    fun label(s:String)=s.replace('-',' ').replaceFirstChar{it.titlecase(Locale.US)}
    fun metricLabel(s:String)=when(s){"weight"->"Weight (kg)";"reps"->"Reps";"duration"->"Duration (s)";"distance"->"Distance (km)";else->s}
    fun metricUnit(s:String)=when(s){"weight"->"kg";"reps"->"reps";"duration"->"s";"distance"->"km";else->""}
    fun defaultTarget(s:String)=when(s){"weight"->0.0;"reps"->10.0;"duration"->60.0;"distance"->1.0;else->0.0}
    fun fmt(n:Double)=if(n%1==0.0)n.toLong().toString() else String.format(Locale.US,"%.3f",n).trimEnd('0').trimEnd('.')
    fun validValue(key:String,n:Double):Boolean=n.isFinite()&&when(key){
        "weight"->n in 0.0..1000.0
        "reps"->n in 1.0..1000.0&&n%1==0.0
        "duration"->n in 1.0..86400.0
        "distance"->n>0&&n<=1000.0
        else->false
    }
    data class Exercise(val id:String,val name:String,val category:String,val equipment:List<String>,val primary:List<String>,val secondary:List<String>,val measures:List<String>,val laterality:String,val mechanic:String,val aliases:List<String>,val steps:List<String>,val tips:List<String>){
        init{require(validId(id)&&validName(name)&&measures.isNotEmpty()&&measures.distinct()==measures&&measures.all{it in metrics})}
        val muscles get()=(primary+secondary).distinct()
        val webp get()="workout/media/$id.webp"
        fun search(text:String,muscle:String?,gear:String?):Boolean{
            if(muscle!=null&&muscle !in muscles)return false
            if(gear!=null&&if(gear=="bodyweight")equipment.isNotEmpty() else gear !in equipment)return false
            val haystack=(listOf(name,id,category,mechanic)+aliases+muscles+equipment).joinToString(" ").lowercase(Locale.ROOT)
            return text.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).all{it in haystack}
        }
        fun plan()=Move(id,name,measures,laterality,3,measures.associateWith{defaultTarget(it)},if(category=="cardio")30 else 90)
        companion object{
            fun from(j:JSONObject):Exercise{
                val muscles=j.getJSONObject("muscles")
                return Exercise(j.getString("id"),j.getString("name"),j.getString("category"),strings(j.getJSONArray("equipment")),strings(muscles.getJSONArray("primary")),strings(muscles.getJSONArray("secondary")),strings(j.getJSONArray("metrics")),j.optString("laterality","bilateral"),j.optString("mechanic"),strings(j.optJSONArray("aliases")),strings(j.optJSONArray("steps")),strings(j.optJSONArray("tips")))
            }
        }
    }
    data class Move(val exerciseId:String,val name:String,val measures:List<String>,val laterality:String,val sets:Int,val targets:Map<String,Double>,val restSeconds:Int){
        init{require(validId(exerciseId)&&validName(name)&&sets in 1..30&&restSeconds in 0..3600&&measures.isNotEmpty()&&measures.distinct()==measures&&measures.all{it in metrics}&&targets.keys==measures.toSet()&&targets.all{validValue(it.key,it.value)})}
        fun targetsText()=measures.joinToString(" · "){fmt(targets.getValue(it))+" "+metricUnit(it)}
        fun toJson()=JSONObject().put("exerciseId",exerciseId).put("name",name).put("metrics",JSONArray(measures)).put("laterality",laterality).put("sets",sets).put("targets",JSONObject(targets)).put("restSeconds",restSeconds)
        companion object{fun from(j:JSONObject)=Move(j.getString("exerciseId"),j.getString("name"),strings(j.getJSONArray("metrics")),j.optString("laterality","bilateral"),j.getInt("sets"),values(j.getJSONObject("targets")),j.getInt("restSeconds"))}
    }
    data class Routine(val id:String,val name:String,val moves:List<Move>){
        init{require(validUuid(id)&&validName(name)&&moves.isNotEmpty()&&moves.size<=100&&moves.sumOf{it.sets}<=500)}
        val totalSets get()=moves.sumOf{it.sets}
        val estimatedMinutes get()=(moves.sumOf{it.sets.toLong()*(it.targets["duration"]?.toLong()?:45L)+it.restSeconds.toLong()*(it.sets-1)}/60.0).roundToInt().coerceAtLeast(1)
        fun toJson()=JSONObject().put("id",id).put("name",name).put("moves",JSONArray(moves.map{it.toJson()}))
        companion object{fun from(j:JSONObject)=Routine(j.getString("id"),j.getString("name"),objects(j.getJSONArray("moves")).map(Move::from))}
    }
    data class SetEntry(val moveIndex:Int,val setIndex:Int,val values:Map<String,Double>){
        init{require(moveIndex>=0&&setIndex>=0&&values.isNotEmpty()&&values.all{validValue(it.key,it.value)})}
        fun toJson()=JSONObject().put("moveIndex",moveIndex).put("setIndex",setIndex).put("values",JSONObject(values))
        companion object{fun from(j:JSONObject)=SetEntry(j.getInt("moveIndex"),j.getInt("setIndex"),values(j.getJSONObject("values")))}
    }
    /** Rest holds either a running deadline or a paused duration. Wall-clock timer
     * state survives process restart; session durations are reviewed by the user. */
    data class Rest(val endMs:Long=0,val pausedSeconds:Int=0){
        init{require(endMs>=0&&pausedSeconds in 0..3600&&(endMs==0L||pausedSeconds==0))}
        fun remaining(now:Long):Int=if(endMs>0)((endMs-now).coerceAtLeast(0)/1000.0).let{kotlin.math.ceil(it).toInt().coerceIn(0,3600)} else pausedSeconds
        fun running(now:Long)=endMs>now
        fun pause(now:Long)=Rest(pausedSeconds=remaining(now))
        fun resume(now:Long)=start(pausedSeconds,now)
        fun adjust(now:Long,delta:Int):Rest{val n=(remaining(now)+delta).coerceIn(0,3600);return if(running(now))start(n,now) else Rest(pausedSeconds=n)}
        fun toJson()=JSONObject().put("endMs",endMs).put("pausedSeconds",pausedSeconds)
        companion object{
            fun start(seconds:Int,now:Long)=if(seconds==0) Rest() else Rest(now+seconds*1000L)
            fun from(j:JSONObject?)=if(j==null)Rest() else Rest(j.optLong("endMs"),j.optInt("pausedSeconds"))
        }
    }
    fun validateEntries(plan:Routine,entries:List<SetEntry>){
        require(entries.map{it.moveIndex to it.setIndex}.distinct().size==entries.size)
        entries.forEach{e->val move=plan.moves[e.moveIndex];require(e.setIndex in 0 until move.sets&&e.values.keys==move.measures.toSet())}
    }
    data class Draft(val id:String,val plan:Routine,val startedMs:Long,val date:LocalDate,val entries:List<SetEntry> = emptyList(),val rest:Rest=Rest()){
        init{require(validUuid(id)&&startedMs>0);validateEntries(plan,entries)}
        fun record(move:Int,set:Int,values:Map<String,Double>,now:Long):Draft{
            val entry=SetEntry(move,set,values.toMap());val old=entries.firstOrNull{it.moveIndex==move&&it.setIndex==set}
            return copy(entries=(entries.filterNot{it.moveIndex==move&&it.setIndex==set}+entry).sortedWith(compareBy<SetEntry>{it.moveIndex}.thenBy{it.setIndex}),rest=if(old==null)Rest.start(plan.moves[move].restSeconds,now)else rest)
        }
        fun unrecord(move:Int,set:Int)=copy(entries=entries.filterNot{it.moveIndex==move&&it.setIndex==set})
        fun extraSet(move:Int)=copy(plan=plan.copy(moves=plan.moves.mapIndexed{i,m->if(i==move)m.copy(sets=m.sets+1)else m}))
        fun finish(timestamp:Long,minutes:Double)=Session(id,plan,startedMs,timestamp,date,minutes,entries.toList())
        fun toJson()=JSONObject().put("id",id).put("plan",plan.toJson()).put("startedMs",startedMs).put("date",date.toString()).put("entries",JSONArray(entries.map{it.toJson()})).put("rest",rest.toJson())
        companion object{fun from(j:JSONObject)=Draft(j.getString("id"),Routine.from(j.getJSONObject("plan")),j.getLong("startedMs"),LocalDate.parse(j.getString("date")),objects(j.getJSONArray("entries")).map(SetEntry::from),Rest.from(j.optJSONObject("rest")))}
    }
    data class Session(val id:String,val plan:Routine,val startedMs:Long,val timestamp:Long,val date:LocalDate,val minutes:Double,val entries:List<SetEntry>){
        init{require(validUuid(id)&&startedMs>0&&timestamp>0&&minutes.isFinite()&&minutes>0&&minutes<=1440&&entries.isNotEmpty());validateEntries(plan,entries)}
        fun toJson()=JSONObject().put("id",id).put("plan",plan.toJson()).put("startedMs",startedMs).put("timestamp",timestamp).put("date",date.toString()).put("minutes",minutes).put("entries",JSONArray(entries.map{it.toJson()}))
        companion object{fun from(j:JSONObject)=Session(j.getString("id"),Routine.from(j.getJSONObject("plan")),j.getLong("startedMs"),j.getLong("timestamp"),LocalDate.parse(j.getString("date")),j.getDouble("minutes"),objects(j.getJSONArray("entries")).map(SetEntry::from))}
    }
    fun previous(sessions:List<Session>,exerciseId:String,setIndex:Int):SetEntry?{
        for(session in sessions.sortedByDescending{it.timestamp}){
            for((index,move) in session.plan.moves.withIndex())if(move.exerciseId==exerciseId){
                session.entries.firstOrNull{it.moveIndex==index&&it.setIndex==setIndex}?.let{return it}
            }
        }
        return null
    }
    fun setText(entry:SetEntry,move:Move)=move.measures.joinToString(" · "){fmt(entry.values.getValue(it))+" "+metricUnit(it)}
    fun volume(session:Session)=session.entries.sumOf{e->(e.values["weight"]?:0.0)*(e.values["reps"]?:0.0)}
    fun strings(a:JSONArray?):List<String> = if(a==null)emptyList() else (0 until a.length()).map{a.getString(it)}
    fun objects(a:JSONArray):List<JSONObject> = (0 until a.length()).map{a.getJSONObject(it)}
    fun values(o:JSONObject):Map<String,Double> = o.keys().asSequence().associateWith{o.getDouble(it)}
}
