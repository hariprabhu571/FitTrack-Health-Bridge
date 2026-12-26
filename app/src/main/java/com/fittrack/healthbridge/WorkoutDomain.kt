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
    /** Display real recorded minutes rounded to the nearest whole second;
     * the precise numeric source value remains unchanged in storage. */
    fun durationText(minutes:Double):String{
        require(minutes.isFinite()&&minutes>=0)
        val seconds=(minutes*60.0).coerceAtMost(Long.MAX_VALUE.toDouble()).let{kotlin.math.floor(it+0.5).toLong()}
        return if(seconds>=3600)String.format(Locale.US,"%d:%02d:%02d",seconds/3600,(seconds/60)%60,seconds%60)
            else String.format(Locale.US,"%d:%02d",seconds/60,seconds%60)
    }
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
        fun plan()=Move(id,name,measures,laterality,3,measures.associateWith{defaultTarget(it)},0)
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
        val estimatedMinutes get()=(moves.sumOf{it.sets.toLong()*(it.targets["duration"]?.toLong()?:45L)}/60.0).roundToInt().coerceAtLeast(1)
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
    /** Per-movement elapsed wall clock and user-controlled rest stopwatch.
     * Each movement position owns its elapsed time (including repeated exercise IDs).
     * A zero start without an explicit pause is the untracked legacy draft state.
     * Explicit pauses are per movement and survive switching and process restart.
     * Rest is a subset of elapsed time and stops at a pause/switch boundary. */
    data class ExerciseTiming(val activeIndex:Int=0,val startedMs:Long=0,val accumulatedMs:Map<Int,Long> = emptyMap(),val restStartedMs:Long=0,val restAccumulatedMs:Map<Int,Long> = emptyMap(),val pausedIndices:Set<Int> = emptySet(),val pauseStartedMs:Long=0,val excludedPauseMs:Long=0){
        init{
            require(activeIndex>=0&&startedMs>=0&&restStartedMs>=0&&(restStartedMs==0L||startedMs>0))
            require(pausedIndices.all{it>=0&&it in accumulatedMs}&&pauseStartedMs>=0&&excludedPauseMs>=0)
            require((pauseStartedMs>0)==(activeIndex in pausedIndices))
            require(!paused()||startedMs==0L)
            require(accumulatedMs.all{(index,ms)->index>=0&&ms>=0}&&restAccumulatedMs.all{(index,ms)->index>=0&&ms>=0})
        }
        private fun addDuration(saved:Long,since:Long,now:Long):Long{
            val current=if(since>0&&now>since)now-since else 0L
            // Clock corrections cannot produce negative elapsed or overflow saved time.
            return saved+current.coerceAtMost(Long.MAX_VALUE-saved)
        }
        fun paused()=activeIndex in pausedIndices
        fun initialized()=startedMs>0||paused()
        fun elapsed(index:Int,now:Long):Long=addDuration(accumulatedMs[index]?:0L,if(index==activeIndex)startedMs else 0L,now)
        fun resting()=restStartedMs>0L
        fun restElapsed(index:Int,now:Long):Long=addDuration(restAccumulatedMs[index]?:0L,if(index==activeIndex)restStartedMs else 0L,now).coerceAtMost(elapsed(index,now))
        fun totalExcludedPause(now:Long)=addDuration(excludedPauseMs,pauseStartedMs,now)
        fun toggleRest(now:Long):ExerciseTiming{
            require(startedMs>0&&now>0&&!paused())
            return if(resting())copy(restStartedMs=0,restAccumulatedMs=restAccumulatedMs+(activeIndex to restElapsed(activeIndex,now)))
            else copy(restStartedMs=now)
        }
        fun togglePause(now:Long):ExerciseTiming{
            require(initialized()&&now>0)
            return if(paused()){
                copy(startedMs=now,pausedIndices=pausedIndices-activeIndex,pauseStartedMs=0,excludedPauseMs=totalExcludedPause(now))
            }else{
                copy(startedMs=0,accumulatedMs=snapshot(now),restStartedMs=0,restAccumulatedMs=restSnapshot(now),
                    pausedIndices=pausedIndices+activeIndex,pauseStartedMs=now)
            }
        }
        fun activate(index:Int,now:Long):ExerciseTiming{
            require(index>=0&&now>0)
            if(index==activeIndex&&initialized())return this
            // Switching away banks time and stops rest. A previously explicitly
            // paused movement stays paused when revisited until the user resumes.
            val targetPaused=index in pausedIndices
            return ExerciseTiming(index,if(targetPaused)0 else now,snapshot(now),0,restSnapshot(now),pausedIndices,
                if(targetPaused)now else 0,totalExcludedPause(now))
        }
        fun snapshot(now:Long)=if(startedMs>0)accumulatedMs+(activeIndex to elapsed(activeIndex,now)) else accumulatedMs.toMap()
        fun restSnapshot(now:Long):Map<Int,Long>{
            val keys=if(resting())restAccumulatedMs.keys+activeIndex else restAccumulatedMs.keys
            return keys.associateWith{restElapsed(it,now)}
        }
        fun toJson()=JSONObject().put("activeIndex",activeIndex).put("startedMs",startedMs).put("accumulatedMs",timingsJson(accumulatedMs)).put("restStartedMs",restStartedMs).put("restAccumulatedMs",timingsJson(restAccumulatedMs))
            .put("pausedIndices",JSONArray(pausedIndices.sorted())).put("pauseStartedMs",pauseStartedMs).put("excludedPauseMs",excludedPauseMs)
        companion object{
            fun from(j:JSONObject?)=if(j==null)ExerciseTiming()else ExerciseTiming(j.optInt("activeIndex"),j.optLong("startedMs"),readTimings(j.optJSONObject("accumulatedMs")),j.optLong("restStartedMs"),readTimings(j.optJSONObject("restAccumulatedMs")),readIndices(j.optJSONArray("pausedIndices")),j.optLong("pauseStartedMs"),j.optLong("excludedPauseMs"))
        }
    }
    private fun readIndices(j:JSONArray?):Set<Int> = if(j==null)emptySet() else (0 until j.length()).map{j.getInt(it)}.toSet()
    private fun timingsJson(values:Map<Int,Long>)=JSONObject(values.mapKeys{it.key.toString()})
    private fun readTimings(j:JSONObject?):Map<Int,Long> = if(j==null)emptyMap()else j.keys().asSequence().associate{it.toInt() to j.getLong(it)}
    fun validateEntries(plan:Routine,entries:List<SetEntry>){
        require(entries.map{it.moveIndex to it.setIndex}.distinct().size==entries.size)
        entries.forEach{e->val move=plan.moves[e.moveIndex];require(e.setIndex in 0 until move.sets&&e.values.keys==move.measures.toSet())}
    }
    data class ExerciseNavigation(val previous:Int?,val next:Int?)
    data class Draft(val id:String,val plan:Routine,val startedMs:Long,val date:LocalDate,val entries:List<SetEntry> = emptyList(),val rest:Rest=Rest(),val exerciseTiming:ExerciseTiming=ExerciseTiming(startedMs=startedMs)){
        init{require(validUuid(id)&&startedMs>0);validateEntries(plan,entries);require(exerciseTiming.activeIndex in plan.moves.indices&&exerciseTiming.accumulatedMs.keys.all{it in plan.moves.indices}&&exerciseTiming.restAccumulatedMs.keys.all{it in plan.moves.indices}&&exerciseTiming.pausedIndices.all{it in plan.moves.indices})}
        fun navigation():ExerciseNavigation{
            val index=exerciseTiming.activeIndex
            return ExerciseNavigation((index-1).takeIf{it in plan.moves.indices},(index+1).takeIf{it in plan.moves.indices})
        }
        fun activateExercise(move:Int,now:Long):Draft{
            require(move in plan.moves.indices);return copy(exerciseTiming=exerciseTiming.activate(move,now))
        }
        fun toggleExerciseRest(now:Long)=copy(exerciseTiming=exerciseTiming.toggleRest(now))
        fun toggleExercisePause(now:Long)=copy(exerciseTiming=exerciseTiming.togglePause(now))
        fun reviewedDurationMs(now:Long):Long{
            val wall=(now-startedMs).coerceAtLeast(0)
            return wall-exerciseTiming.totalExcludedPause(now).coerceAtMost(wall)
        }
        fun record(move:Int,set:Int,values:Map<String,Double>,now:Long):Draft{
            require(now>0)
            val entry=SetEntry(move,set,values.toMap())
            // Logging a set never starts or stops the actual rest stopwatch.
            return copy(entries=(entries.filterNot{it.moveIndex==move&&it.setIndex==set}+entry).sortedWith(compareBy<SetEntry>{it.moveIndex}.thenBy{it.setIndex}))
        }
        fun unrecord(move:Int,set:Int)=copy(entries=entries.filterNot{it.moveIndex==move&&it.setIndex==set})
        fun extraSet(move:Int)=copy(plan=plan.copy(moves=plan.moves.mapIndexed{i,m->if(i==move)m.copy(sets=m.sets+1)else m}))
        /** Remove one draft set only; retain exact actual values of every other set.
         * Later ordinals shift together with the plan in the same draft snapshot. */
        fun deleteSet(move:Int,set:Int):Draft{
            require(move in plan.moves.indices)
            val prior=plan.moves[move];require(prior.sets>1&&set in 0 until prior.sets)
            val nextPlan=plan.copy(moves=plan.moves.mapIndexed{i,m->if(i==move)m.copy(sets=m.sets-1)else m})
            val nextEntries=entries.filterNot{it.moveIndex==move&&it.setIndex==set}.map{e->
                if(e.moveIndex==move&&e.setIndex>set)e.copy(setIndex=e.setIndex-1)else e
            }
            return copy(plan=nextPlan,entries=nextEntries)
        }
        fun finish(timestamp:Long,minutes:Double,now:Long=timestamp)=Session(id,plan,startedMs,timestamp,date,minutes,entries.toList(),exerciseTiming.snapshot(now),exerciseTiming.restSnapshot(now),exerciseTiming.pausedIndices.toSet(),exerciseTiming.totalExcludedPause(now))
        fun toJson()=JSONObject().put("id",id).put("plan",plan.toJson()).put("startedMs",startedMs).put("date",date.toString()).put("entries",JSONArray(entries.map{it.toJson()})).put("rest",rest.toJson()).put("exerciseTiming",exerciseTiming.toJson())
        companion object{fun from(j:JSONObject)=Draft(j.getString("id"),Routine.from(j.getJSONObject("plan")),j.getLong("startedMs"),LocalDate.parse(j.getString("date")),objects(j.getJSONArray("entries")).map(SetEntry::from),Rest.from(j.optJSONObject("rest")),ExerciseTiming.from(j.optJSONObject("exerciseTiming")))}
    }
    data class Session(val id:String,val plan:Routine,val startedMs:Long,val timestamp:Long,val date:LocalDate,val minutes:Double,val entries:List<SetEntry>,val exerciseElapsedMs:Map<Int,Long> = emptyMap(),val exerciseRestMs:Map<Int,Long> = emptyMap(),val exercisePausedIndices:Set<Int> = emptySet(),val excludedPauseMs:Long=0){
        init{require(validUuid(id)&&startedMs>0&&timestamp>0&&minutes.isFinite()&&minutes>0&&minutes<=1440&&entries.isNotEmpty());validateEntries(plan,entries);require(exerciseElapsedMs.all{(index,ms)->index in plan.moves.indices&&ms>=0});require(exerciseRestMs.all{(index,ms)->index in exerciseElapsedMs&&ms>=0&&ms<=exerciseElapsedMs.getValue(index)});require(exercisePausedIndices.all{it in plan.moves.indices&&it in exerciseElapsedMs}&&excludedPauseMs>=0)}
        fun toJson()=JSONObject().put("id",id).put("plan",plan.toJson()).put("startedMs",startedMs).put("timestamp",timestamp).put("date",date.toString()).put("minutes",minutes).put("entries",JSONArray(entries.map{it.toJson()})).put("exerciseElapsedMs",timingsJson(exerciseElapsedMs)).put("exerciseRestMs",timingsJson(exerciseRestMs)).apply{if(exercisePausedIndices.isNotEmpty())put("exercisePausedIndices",JSONArray(exercisePausedIndices.sorted()));if(excludedPauseMs>0)put("excludedPauseMs",excludedPauseMs)}
        companion object{fun from(j:JSONObject)=Session(j.getString("id"),Routine.from(j.getJSONObject("plan")),j.getLong("startedMs"),j.getLong("timestamp"),LocalDate.parse(j.getString("date")),j.getDouble("minutes"),objects(j.getJSONArray("entries")).map(SetEntry::from),readTimings(j.optJSONObject("exerciseElapsedMs")),readTimings(j.optJSONObject("exerciseRestMs")),readIndices(j.optJSONArray("exercisePausedIndices")),j.optLong("excludedPauseMs"))}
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
