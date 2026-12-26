package com.fittrack.healthbridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Same local_v3 store as the daily summaries. Complete a draft, its immutable
 * snapshot, and the corresponding ordinary exercise log in one atomic commit. */
internal class WorkoutStore(context:Context) {
    private val prefs=context.getSharedPreferences("fittrack_local_v3",Context.MODE_PRIVATE)
    private fun array(key:String)=JSONArray(prefs.getString(key,"[]").orEmpty())
    fun routines():List<WorkoutDomain.Routine> = WorkoutDomain.objects(array(ROUTINES)).map(WorkoutDomain.Routine::from)
    fun saveRoutine(r:WorkoutDomain.Routine):Boolean=runCatching{
        val raw=array(ROUTINES)
        val matches=(0 until raw.length()).filter{raw.getJSONObject(it).getString("id")==r.id}
        require(matches.size<=1)
        if(matches.isEmpty())raw.put(r.toJson()) else raw.put(matches.single(),r.toJson())
        prefs.edit().putString(ROUTINES,raw.toString()).commit()
    }.getOrDefault(false)
    fun deleteRoutine(id:String):Boolean=runCatching{
        val raw=array(ROUTINES);val i=(0 until raw.length()).filter{raw.getJSONObject(it).getString("id")==id}.single()
        raw.remove(i);prefs.edit().putString(ROUTINES,raw.toString()).commit()
    }.getOrDefault(false)
    fun sessions():List<WorkoutDomain.Session> = WorkoutDomain.objects(array(SESSIONS)).map(WorkoutDomain.Session::from).sortedByDescending{it.timestamp}
    fun session(id:String)=sessions().firstOrNull{it.id==id}
    fun draft():WorkoutDomain.Draft?=prefs.getString(DRAFT,null)?.let{WorkoutDomain.Draft.from(JSONObject(it))}
    fun saveDraft(d:WorkoutDomain.Draft):Boolean=runCatching{
        val existing=draft();require(existing==null||existing.id==d.id)
        prefs.edit().putString(DRAFT,d.toJson().toString()).commit()
    }.getOrDefault(false)
    fun discardDraft(id:String):Boolean=runCatching{
        require(draft()?.id==id);prefs.edit().remove(DRAFT).commit()
    }.getOrDefault(false)
    fun complete(d:WorkoutDomain.Draft,s:WorkoutDomain.Session):Boolean=runCatching{
        require(draft()==d&&s.id==d.id&&s.plan==d.plan&&s.entries==d.entries&&s.date==d.date)
        val records=array(SESSIONS);val logs=array("logs")
        require(WorkoutDomain.objects(records).none{it.getString("id")==s.id})
        require(WorkoutDomain.objects(logs).none{it.getString("id")==s.id})
        records.put(s.toJson())
        // Preserve unknown legacy fields by appending to the original JSONArray,
        // not reserializing all LocalLog data classes.
        logs.put(summary(s))
        prefs.edit().putString(SESSIONS,records.toString()).putString("logs",logs.toString()).remove(DRAFT).commit()
    }.getOrDefault(false)
    fun deleteSession(id:String):Boolean=runCatching{
        val records=array(SESSIONS);val logs=array("logs")
        val recordIndex=(0 until records.length()).filter{records.getJSONObject(it).getString("id")==id}.single()
        val logIndex=(0 until logs.length()).filter{logs.getJSONObject(it).getString("id")==id}.single()
        records.remove(recordIndex);logs.remove(logIndex)
        prefs.edit().putString(SESSIONS,records.toString()).putString("logs",logs.toString()).commit()
    }.getOrDefault(false)
    companion object{
        const val ROUTINES="workout_routines_v1"
        const val SESSIONS="workout_sessions_v1"
        const val DRAFT="workout_active_v1"
        fun summary(s:WorkoutDomain.Session)=JSONObject().put("id",s.id).put("date",s.date.toString()).put("timestamp",s.timestamp).put("kind","exercise").put("title",s.plan.name).put("values",JSONObject().put("exerciseMinutes",s.minutes))
    }
}
