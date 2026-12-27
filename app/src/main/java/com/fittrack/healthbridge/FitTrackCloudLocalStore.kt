package com.fittrack.healthbridge

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.os.Handler
import java.util.concurrent.FutureTask
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.LocalDate

/** Avoid Android's raw Java Map constructor; retain the same numeric Float values and
 * original key iteration order. The cloud projection canonicalizes its keys separately. */
internal fun cloudTapeSnapshotJson(snapshot:TapeSnapshot):JSONObject{
    val values=JSONObject()
    snapshot.values.forEach{(key,value)->values.put(key,value)}
    return JSONObject().put("time",snapshot.timestamp).put("values",values)
}

/** Additive adapter for actual SharedPreferences stores. No preview, active drafts,
 * raw preference exports, credentials, tokens, settings, images or HC cache sync.
 * Typed, explicitly allowlisted content only. Run reads/merges on main thread,
 * network separately; a conflict never replaces prior saved records. */
internal class FitTrackCloudLocalStore(context:Context):FitTrackCloudSync.LocalStore{
    private val app=context.applicationContext
    private val callerDemo=(context as? DemoSession)?.demoSession==true
    private fun guard(){check(!callerDemo&&!Demo.current(app));check(Looper.myLooper()==Looper.getMainLooper())}
    private fun <T> onMain(block:()->T):T{
        if(Looper.myLooper()==Looper.getMainLooper())return block()
        val task=FutureTask<T>{block()};check(Handler(Looper.getMainLooper()).post(task))
        // A cancelled job must not cause a queued UI write after its network worker returns.
        return try{task.get()}catch(e:InterruptedException){task.cancel(false);Thread.currentThread().interrupt();throw e}
    }
    private fun prefs(name:String)=app.getSharedPreferences(name,Context.MODE_PRIVATE)
    private fun array(p:SharedPreferences,key:String)=JSONArray(p.getString(key,"[]")?:"[]")
    private fun objectMap(p:SharedPreferences,key:String)=JSONObject(p.getString(key,"{}")?:"{}")
    private fun hash(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private fun arr(a:JSONArray)= (0 until a.length()).map{a.getJSONObject(it)}
    private fun fields(o:JSONObject,vararg keys:String)=JSONObject().apply{keys.forEach{if(o.has(it))put(it,o.get(it))}}
    private fun numeric(o:JSONObject)=JSONObject().apply{for(k in o.keys()){val n=o.get(k);require(n is Number&&n.toDouble().isFinite());put(k,n)}}
    private fun log(o:JSONObject):JSONObject{
        require(o.getString("id").isNotBlank()&&o.getLong("timestamp")>0)
        LocalDate.parse(o.getString("date"));o.getString("kind");o.getString("title")
        return fields(o,"id","date","timestamp","kind","title").put("values",numeric(o.getJSONObject("values")))
    }
    private fun habit(o:JSONObject):JSONObject{
        require(o.getString("id").isNotBlank()&&o.getString("name").isNotBlank())
        LocalDate.parse(o.getString("created"));require(o.getDouble("target").isFinite()&&o.getDouble("target")>0)
        FitTrackHabits.Mode.valueOf(o.optString("mode","MANUAL"))
        return fields(o,"id","name","description","icon","mode","target","weeklyTarget","weekdays","created","archived","customUnit")
    }
    private fun typedRoutine(o:JSONObject)=WorkoutDomain.Routine.from(o).toJson()
    private fun typedSession(o:JSONObject)=WorkoutDomain.Session.from(o).toJson()
    private fun validDate(s:String)=LocalDate.parse(s).toString().also{require(it==s)}
    private fun tape(o:JSONObject):JSONObject{
        val raw=numeric(o.getJSONObject("values"));val values=JSONObject().apply{raw.keys().asSequence().sorted().forEach{put(it,raw.getDouble(it))}}
        require(values.keys().asSequence().all{it in TapeHistory.keys&&values.getDouble(it)>0&&values.getDouble(it)<=300})
        require(o.getLong("time")>=0)
        return JSONObject().put("time",o.getLong("time")).put("values",values)
    }
    private fun validGoal(key:String,value:String):Boolean=when{
        value.isEmpty()->true
        key=="goal_sleepHours_max"->value.toDoubleOrNull()?.let{it.isFinite()&&it>0&&it<=24}==true
        key.startsWith("goal_due_")->runCatching{LocalDate.parse(value).toString()==value}.getOrDefault(false)
        else->value.toDoubleOrNull()?.let{it.isFinite()&&it>0}==true
    }
    private val goals=setOf("goal_steps","goal_calories","goal_protein","goal_sleepHours","goal_sleepHours_max","goal_water","goal_exerciseMinutes","goal_due_steps","goal_due_calories","goal_due_protein","goal_due_sleepHours","goal_due_water","goal_due_exerciseMinutes","goal_due_weight")
    override fun read():Map<FitTrackCloudSync.Key,FitTrackCloudSync.Record> = onMain{readMain()}
    private fun readMain():Map<FitTrackCloudSync.Key,FitTrackCloudSync.Record>{
        guard()
        val out=linkedMapOf<FitTrackCloudSync.Key,FitTrackCloudSync.Record>()
        fun add(c:String,id:String,o:JSONObject){
            val key=FitTrackCloudSync.Key(c,id);check(!out.containsKey(key)){"Duplicate local sync key"}
            out[key]=FitTrackCloudSync.Record(key,o.toString())
        }
        val local=prefs("fittrack_local_v3");val logs=arr(array(local,"logs"));val sessions=arr(array(local,WorkoutStore.SESSIONS))
        val sessionIds=sessions.map{it.getString("id")}.toSet()
        require(sessionIds.size==sessions.size)
        sessions.forEach{s->
            val id=s.getString("id")
            val summary=logs.filter{it.getString("id")==id}.single()
            add("workout_sessions",id,JSONObject().put("session",typedSession(s)).put("summary",log(summary)))
        }
        logs.filterNot{it.getString("id") in sessionIds}.forEach{add("local_logs",it.getString("id"),log(it))}
        arr(array(local,WorkoutStore.ROUTINES)).forEach{add("workout_routines",it.getString("id"),typedRoutine(it))}
        val hp=prefs("fittrack_habits")
        arr(array(hp,"items")).forEach{add("habits",it.getString("id"),habit(it))}
        for((collection,key) in listOf("habit_checks" to "logs","habit_amounts" to "amounts")){
            val all=objectMap(hp,key)
            all.keys().forEach{habitId->
                val records=all.getJSONObject(habitId)
                records.keys().forEach{date->
                    validDate(date);val j=JSONObject().put("habit_id",habitId).put("date",date)
                    if(collection=="habit_checks"){
                        val value=records.getString(date);require(value=="COMPLETE"||value=="MISSED");j.put("status",value)
                    }else{
                        val value=records.getJSONObject(date);require(value.getDouble("value").isFinite()&&value.getDouble("value")>=0)
                        require(FitTrackHabits.validCustomUnit(value.getString("unit")))
                        j.put("value",value.getDouble("value")).put("unit",value.getString("unit"))
                    }
                    add(collection,hash(habitId+"|"+date),j)
                }
            }
        }
        val scale=prefs("hb411_history").getString("records","").orEmpty()
        scale.lineSequence().filter{it.isNotBlank()}.mapNotNull(FitTrackCloudScaleCodec::canonical).distinct().forEach{line->
            // Unknown imported metadata remains local and never leaves the device.
            add("scale_records",hash(line),JSONObject().put("line",line))
        }
        TapeHistory.read(prefs("fittrack_body_measurements")).forEach{r->
            val item=tape(cloudTapeSnapshotJson(r))
            add("tape_records",hash(item.toString()),item)
        }
        goals.forEach{k->local.getString(k,null)?.takeIf{validGoal(k,it)}?.let{add("goals",k,JSONObject().put("value",it))}}
        val goal=prefs("fittrack_goals");listOf("target","start").forEach{k->
            if(goal.contains(k))add("goals","weight_"+k,JSONObject().put("value",goal.getFloat(k,0f)))
        }
        local.getString("name",null)?.let{add("profile","name",JSONObject().put("value",it))}
        FitTrackCloudDisplaySettings.allowed.keys.forEach{k->local.getString(k,null)?.takeIf{FitTrackCloudDisplaySettings.accepts(k,it)}?.let{add("profile",k,JSONObject().put("value",it))}}
        val profile=prefs("hb411_profile");listOf("age","height","sex").forEach{k->
            if(profile.contains(k))add("profile",k,JSONObject().put("value",profile.getInt(k,0)))
        }
        return out
    }
    /** Non-destructive restore and updates only when the exact local base is unchanged.
     * Deletions and divergent values require an explicit review flow;
     * the sync engine returns a conflict rather than risking overwriting local data.
     * All records for one preference file are committed together after validation.
     */
    override fun merge(expected:Map<FitTrackCloudSync.Key,FitTrackCloudSync.Record?>,incoming:List<FitTrackCloudSync.Record>):Boolean=onMain{mergeMain(expected,incoming)}
    private fun mergeMain(expected:Map<FitTrackCloudSync.Key,FitTrackCloudSync.Record?>,incoming:List<FitTrackCloudSync.Record>):Boolean=runCatching{
        guard()
        val now=read()
        if(expected.any{(k,v)->now[k]!=v}||incoming.any{it.deleted})return false
        val local=prefs("fittrack_local_v3");val lp=local.edit()
        val logs=array(local,"logs");val routines=array(local,WorkoutStore.ROUTINES);val sessions=array(local,WorkoutStore.SESSIONS)
        val hp=prefs("fittrack_habits");val he=hp.edit();val habits=array(hp,"items");val checks=objectMap(hp,"logs");val amounts=objectMap(hp,"amounts")
        val sp=prefs("hb411_history");val scale=sp.getString("records","").orEmpty().lineSequence().filter{it.isNotBlank()}.toMutableList()
        val tp=prefs("fittrack_body_measurements");val allTape=TapeHistory.read(tp).map(::cloudTapeSnapshotJson).toMutableList()
        val gp=prefs("fittrack_goals");val ge=gp.edit();val pp=prefs("hb411_profile");val pe=pp.edit()
        fun upsert(target:JSONArray,id:String,item:JSONObject){
            val matches=(0 until target.length()).filter{target.getJSONObject(it).getString("id")==id}
            require(matches.size<=1)
            if(matches.isEmpty())target.put(item)else{
                val old=target.getJSONObject(matches.single());item.keys().forEach{k->old.put(k,item.get(k))}
                target.put(matches.single(),old)
            }
        }
        val changed=mutableSetOf<String>()
        incoming.forEach{r->
            val j=JSONObject(requireNotNull(r.payload));val id=r.key.id;val c=r.key.collection
            when(c){
                "local_logs"->{val item=log(j);require(item.getString("id")==id);require(arr(sessions).none{it.getString("id")==id});upsert(logs,id,item)}
                "workout_routines"->{val item=typedRoutine(j);require(item.getString("id")==id);upsert(routines,id,item)}
                "workout_sessions"->{
                    val session=typedSession(j.getJSONObject("session"));val summary=log(j.getJSONObject("summary"))
                    require(session.getString("id")==id&&summary.getString("id")==id)
                    require(arr(logs).none{it.getString("id")==id}||arr(sessions).any{it.getString("id")==id})
                    upsert(sessions,id,session);upsert(logs,id,summary)
                }
                "habits"->{val item=habit(j);require(item.getString("id")==id);upsert(habits,id,item)}
                "habit_checks","habit_amounts"->{
                    val hid=j.getString("habit_id");val date=validDate(j.getString("date"));require(hash(hid+"|"+date)==id)
                    val target=if(c=="habit_checks")checks else amounts;val items=target.optJSONObject(hid)?:JSONObject()
                    if(c=="habit_checks"){val status=j.getString("status");require(status=="COMPLETE"||status=="MISSED");items.put(date,status)}
                    else{val v=j.getDouble("value");val unit=j.getString("unit");require(v.isFinite()&&v>=0&&FitTrackHabits.validCustomUnit(unit));items.put(date,JSONObject().put("value",v).put("unit",unit))}
                    target.put(hid,items)
                }
                "scale_records"->{val line=j.getString("line");require(hash(line)==id&&FitTrackCloudScaleCodec.canonical(line)==line);if(scale.none{FitTrackCloudScaleCodec.canonical(it)==line})scale.add(line)}
                "tape_records"->{val item=tape(j);require(hash(item.toString())==id);if(allTape.none{it.getLong("time")==item.getLong("time")&&tape(it).toString()==item.toString()})allTape.add(item)}
                "goals"->{
                    if(id=="weight_target"||id=="weight_start"){val v=j.getDouble("value").toFloat();require(v.isFinite()&&v>=0);ge.putFloat(id.removePrefix("weight_"),v)}
                    else{val v=j.getString("value");require(id in goals&&validGoal(id,v));lp.putString(id,v)}
                }
                "profile"->{
                    when(id){"name"->lp.putString(id,j.getString("value"));"date_display","time_display","weight_display"->{val v=j.getString("value");require(FitTrackCloudDisplaySettings.accepts(id,v));lp.putString(id,v)};"age","height","sex"->{val n=j.getInt("value");require(when(id){"age"->n in 0..120;"height"->n in 0..250;else->n in 0..1});pe.putInt(id,n)};else->error("Unsupported profile key")}
                }
                else->error("Unsupported cloud restore collection")
            }
            changed+=c
        }
        // Do not touch any original fields not explicitly selected. Commit related workout/summary records atomically.
        if("local_logs" in changed||"workout_sessions" in changed)lp.putString("logs",logs.toString())
        if("workout_sessions" in changed)lp.putString(WorkoutStore.SESSIONS,sessions.toString())
        if("workout_routines" in changed)lp.putString(WorkoutStore.ROUTINES,routines.toString())
        if(changed.any{it in setOf("local_logs","workout_sessions","workout_routines","goals","profile")})check(lp.commit())
        if("habits" in changed)he.putString("items",habits.toString())
        if("habit_checks" in changed)he.putString("logs",checks.toString())
        if("habit_amounts" in changed)he.putString("amounts",amounts.toString())
        if(changed.any{it in setOf("habits","habit_checks","habit_amounts")})check(he.commit())
        if("scale_records" in changed)check(sp.edit().putString("records",scale.distinct().sortedDescending().joinToString("\n")).commit())
        if("tape_records" in changed){
            val ordered=allTape.sortedByDescending{it.getLong("time")}
            val ed=tp.edit().putString("tape_history_v1",JSONArray(ordered).toString())
            // Preserve existing latest/previous when cloud timestamps are older.
            ordered.take(2).forEachIndexed{i,item->
                val prefix=if(i==0)"" else "previous_";val tkey=if(i==0)"updated_at" else "previous_time"
                if(item.getLong("time")>tp.getLong(tkey,0L)){
                    val v=item.getJSONObject("values")
                    TapeHistory.keys.forEach{k->if(v.has(k))ed.putFloat(prefix+k,v.getDouble(k).toFloat())else ed.remove(prefix+k)}
                    ed.putLong(tkey,item.getLong("time"))
                }
            };check(ed.commit())
        }
        if("goals" in changed)check(ge.commit())
        if("profile" in changed)check(pe.commit())
        true
    }.getOrDefault(false)
}
