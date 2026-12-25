package com.fittrack.healthbridge

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** A complete, local tape entry. Never mixes scale estimates with regional tape values. */
data class TapeSnapshot(val timestamp: Long, val values: Map<String, Float>)

object TapeHistory {
    val keys = HumanBodyMesh.Region.values().mapNotNull { it.key }
    private const val HISTORY = "tape_history_v1"

    private fun valid(value:Float) = value.isFinite() && value > 0f && value <= 300f

    fun current(prefs: SharedPreferences, previous: Boolean = false): TapeSnapshot {
        val prefix = if (previous) "previous_" else ""
        val values = keys.mapNotNull { key ->
            prefs.getFloat(prefix + key, 0f).takeIf(::valid)?.let { key to it }
        }.toMap()
        return TapeSnapshot(prefs.getLong(if(previous) "previous_time" else "updated_at", 0L), values)
    }

    /** Includes unchanged legacy installations and their existing previous snapshot. */
    fun read(prefs: SharedPreferences): List<TapeSnapshot> {
        val stored = runCatching { JSONArray(prefs.getString(HISTORY, "[]") ?: "[]") }.getOrDefault(JSONArray())
        val snapshots = (0 until stored.length()).mapNotNull { index ->
            val obj = stored.optJSONObject(index) ?: return@mapNotNull null
            val raw = obj.optJSONObject("values") ?: return@mapNotNull null
            val values = keys.mapNotNull { key ->
                raw.optDouble(key).toFloat().takeIf(::valid)?.let { key to it }
            }.toMap()
            TapeSnapshot(obj.optLong("time",0L).coerceAtLeast(0L), values)
        }.toMutableList()

        return mergeSnapshots(snapshots,listOf(current(prefs,true),current(prefs)))
    }

    internal fun mergeSnapshots(stored:List<TapeSnapshot>,legacy:List<TapeSnapshot>):List<TapeSnapshot> =
        (stored+legacy.filter { it.timestamp>0L || it.values.isNotEmpty() }).distinct().sortedByDescending { it.timestamp }

    /** Values carried across unrelated edits do not acquire a false new measurement timestamp. */
    fun regionReadings(snapshots:List<TapeSnapshot>,key:String):List<TapeSnapshot> {
        var previous:Float?=null
        val readings=mutableListOf<TapeSnapshot>()
        snapshots.sortedBy { it.timestamp }.forEach { snapshot ->
            val value=snapshot.values[key]
            if(value!=null && value!=previous)readings.add(snapshot)
            previous=value
        }
        return readings.asReversed()
    }

    internal fun changedSnapshot(existing:List<TapeSnapshot>,current:TapeSnapshot,next:Map<String,Float>,now:Long):TapeSnapshot? {
        if(current.values==next)return null
        val latestTime=maxOf(current.timestamp,existing.maxOfOrNull{it.timestamp}?:0L)
        return TapeSnapshot(maxOf(now,latestTime+1L),next)
    }

    /**
     * Save a full snapshot atomically in the same (demo-aware) preference store.
     * Zero or omitted known keys clear that field; invalid nonzero values are rejected.
     * A no-change save never fabricates a new history record.
     */
    fun save(prefs: SharedPreferences, values: Map<String, Float>, now: Long = System.currentTimeMillis()): Boolean {
        require(values.keys.all { it in keys })
        require(values.values.all { it == 0f || valid(it) })
        val next = keys.mapNotNull { key -> values[key]?.takeIf(::valid)?.let { key to it } }.toMap()
        val current = current(prefs)
        val existing = read(prefs)
        val entry = changedSnapshot(existing,current,next,now) ?: return false
        val array = JSONArray()
        (listOf(entry) + existing).distinct().forEach { item ->
            array.put(JSONObject().put("time",item.timestamp).put("values",JSONObject(item.values)))
        }
        prefs.edit().apply {
            if (current.values.isNotEmpty() || current.timestamp > 0L) {
                keys.forEach { key -> putFloat("previous_"+key, current.values[key] ?: 0f) }
                putLong("previous_time",current.timestamp)
            }
            keys.forEach { key -> next[key]?.let { putFloat(key,it) } ?: remove(key) }
            putLong("updated_at",entry.timestamp)
            putString(HISTORY,array.toString())
        }.apply()
        return true
    }
}
