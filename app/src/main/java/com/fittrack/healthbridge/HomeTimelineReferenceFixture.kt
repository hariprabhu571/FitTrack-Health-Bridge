package com.fittrack.healthbridge

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Explicit, isolated design-review scenarios 01/04/07. Never use these fixtures
 * outside DemoSession. The original boards depict inconsistent sleep clocks
 * and an illustrative 82% score alongside four of five manual checkmarks.
 * These are example scenarios, not measurements or a health calculation.
 */
internal object HomeTimelineReferenceFixture {
    val day: LocalDate = LocalDate.of(2025, 1, 23)
    val baselineHabitNames = listOf(
        "Move 8,000+ steps", "Hit protein goal (130 g)", "Drink 2.0 L water",
        "Sleep 7+ hours", "5 min mindfulness"
    )
    val weeklyCompletion = listOf(56, 66, 59, 70, 85, 92, 84)
    const val illustratedConsistency = 82

    private fun id(key: String): String =
        UUID.nameUUIDFromBytes("fittrack-reference-timeline-01-04:${key}".toByteArray(Charsets.UTF_8)).toString()

    fun recordKind(id: String): String? = listOf("weight", "breakfast", "sleep").firstOrNull { this.id(it) == id }
            ?: listOf("water", "water-other-1", "water-other-2", "workout", "previous-weight").firstOrNull { key ->
                val kind = when { key.startsWith("water")->"water"; key=="workout"->"exercise"; else->"weight" }
                val slot = if(key.startsWith("water-other-"))key.last().digitToInt() else 0
                val date = if(key=="previous-weight")day.minusDays(1) else day
                UUID.nameUUIDFromBytes("reference-${date}-$kind-$slot".toByteArray(Charsets.UTF_8)).toString()==id
            }

    /** Stored in the preview-only manual store, so editing/deleting works normally. */
    fun appendTimelineRecords(target: JSONArray, zone: ZoneId) {
        fun entry(key: String, date: LocalDate, hour: Int, minute: Int, kind: String, title: String, values: Map<String, Number>) {
            target.put(JSONObject().put("id", id(key)).put("date", date.toString())
                .put("timestamp", date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli())
                .put("kind", kind).put("title", title).put("values", JSONObject(values)))
        }
        entry("weight", day, 7, 30, "weight", "Weight", mapOf("manualWeight" to 89.6))
        entry("breakfast", day, 8, 0, "food", "Breakfast", mapOf("calories" to 420, "protein" to 28, "carbs" to 52, "fat" to 11))
        entry("sleep", day, 22, 45, "sleep", "Sleep", mapOf("sleepHours" to (7.0 + 20.0 / 60.0)))
    }

    // Scale and meal boards depict different sample scenarios on this same day.
    // Exclude only the exact preseeded today records from the Timeline scenario;
    // never suppress user-entered rows or any real session records.
    fun isAlternativeScale(timestamp: String): Boolean = timestamp == "${day} 06:30:00"
    /** Scenario 04 projects the baseline editable Water and Workout store rows onto the approved sample event clocks. */
    fun timelineTime(kind: String?, date: LocalDate, zone: ZoneId, timestamp: Long): TimelineClock {
        val clock = when(kind) { "water"->date.atTime(10,15); "workout"->date.atTime(18,30); else->null }
        return TimelineClock.manual(clock?.atZone(zone)?.toInstant()?.toEpochMilli() ?: timestamp, date, zone)
    }

    fun isAlternativeMeal(id: String): Boolean =
        id in (1..4).map { "sample-${day}-${it}" }

    fun habitStamp(items: String, logs: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest((items + "\n" + logs).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun isOriginalHome(items: List<FitTrackHabits.DailyItem>): Boolean =
        items.map { it.name } == baselineHabitNames &&
            items.map { it.status } == List(4) { FitTrackHabits.Status.COMPLETE } + FitTrackHabits.Status.PENDING
}
