package com.fittrack.healthbridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

/** Existing scale history is intentionally read in-place, without migration or truncation. */
data class ScaleEntry(val timestamp: String, val metrics: Map<String, Double>) {
    val date: LocalDate? get() = runCatching { LocalDate.parse(timestamp.take(10)) }.getOrNull()
}
object ScaleHistory {
    val units = linkedMapOf("Weight" to "kg", "BMI" to "", "Body fat" to "%", "Muscle" to "%", "Body water" to "%", "Protein" to "%", "Bone mass" to "kg", "BMR" to "kcal/day", "Visceral fat index" to "", "Subcutaneous fat" to "%", "Body age" to "yr")
    fun parse(raw: String): List<ScaleEntry> {
        val patterns = mapOf("Weight" to """^([0-9.]+) kg$""", "BMI" to """^BMI ([0-9.]+)$""", "Body fat" to """^Fat ([0-9.]+)%$""", "Muscle" to """^Muscle ([0-9.]+)%$""", "Body water" to """^Water ([0-9.]+)%$""", "Protein" to """^Protein ([0-9.]+)%$""", "Bone mass" to """^Bone ([0-9.]+) kg$""", "BMR" to """^BMR ([0-9.]+)$""", "Visceral fat index" to """^Visceral ([0-9.]+)$""", "Subcutaneous fat" to """^Subcutaneous ([0-9.]+)%$""", "Body age" to """^Body age ([0-9.]+)$""")
        return raw.lineSequence().mapNotNull { line ->
            val columns = line.split('|').map { it.trim() }
            val timestamp = columns.firstOrNull().orEmpty()
            if (runCatching { LocalDate.parse(timestamp.take(10)) }.getOrNull() == null) return@mapNotNull null
            val values = patterns.mapNotNull { (name, pattern) ->
                val n = columns.drop(1).firstNotNullOfOrNull { Regex(pattern).matchEntire(it)?.groupValues?.get(1)?.toDoubleOrNull() }
                n?.takeIf { it.isFinite() && it >= 0.0 }?.let { name to it }
            }.toMap()
            if (values["Weight"] == null) null else ScaleEntry(timestamp, values)
        }.distinct().sortedByDescending { it.timestamp }.toList()
    }

    fun read(context: Context) = parse(context.getSharedPreferences("hb411_history", Context.MODE_PRIVATE).getString("records", "").orEmpty())
}

data class LocalLog(val id: String, val date: String, val timestamp: Long, val kind: String, val title: String, val values: Map<String, Double>)
class FitTrackData(private val context: Context) {
    private val prefs = context.getSharedPreferences("fittrack_local_v3", Context.MODE_PRIVATE)
    private var cached:String?=null
    private var entries=listOf<LocalLog>()
    fun logs(): List<LocalLog> {
        val raw=prefs.getString("logs","[]").orEmpty()
        if(cached==raw)return entries
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        entries=(0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val values = item.optJSONObject("values") ?: JSONObject()
            LocalLog(item.optString("id"), item.optString("date"), item.optLong("timestamp"), item.optString("kind"), item.optString("title"), values.keys().asSequence().mapNotNull { k -> values.optDouble(k).takeIf { it.isFinite() }?.let { k to it } }.toMap())
        }.sortedByDescending { it.timestamp }
        cached=raw
        return entries
    }
    fun saveLog(kind: String, title: String, values: Map<String, Double>, date: LocalDate = Demo.today(context), timestamp:Long=Demo.timestampForDate(context,date)):String {
        require(title.isNotBlank() && values.isNotEmpty() && values.values.all { it.isFinite() && it >= 0 } && timestamp>0)
        val id=UUID.randomUUID().toString()
        write(logs() + LocalLog(id, date.toString(), timestamp, kind, title, values))
        return id
    }
    fun removeLog(id:String) = write(logs().filterNot { it.id == id })
    private fun write(logs:List<LocalLog>) {
        val array = JSONArray()
        logs.forEach { item -> array.put(JSONObject().put("id",item.id).put("date",item.date).put("timestamp",item.timestamp).put("kind",item.kind).put("title",item.title).put("values",JSONObject(item.values))) }
        prefs.edit().putString("logs",array.toString()).apply()
    }
    fun get(key:String, default:String="") = prefs.getString(key,default) ?: default
    fun set(key:String,value:String) { prefs.edit().putString(key,value).apply() }
    fun target(metric:String) = get("goal_"+metric).toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
}
