package com.fittrack.healthbridge

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Period
import java.time.ZoneId
import kotlin.reflect.KClass

/**
 * On-device read-only Health Connect cache. Never writes into the HB-411 history
 * or Health Connect. Missing or inaccessible records are not represented as zero.
 */
object FitTrackSync {
 const val PREFS = "fittrack_sync"
 private val mutex = Mutex()
 private val types = listOf(
  StepsRecord::class, SleepSessionRecord::class, NutritionRecord::class,
  WeightRecord::class, BodyFatRecord::class, HydrationRecord::class,
  ExerciseSessionRecord::class
 )
 val permissions: Set<String> = types.map { HealthPermission.getReadPermission(it) }.toSet()

 fun days(context: Context): JSONObject = runCatching {
  JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("days", "{}").orEmpty())
 }.getOrElse { JSONObject() }

 suspend fun refresh(context: Context, days: Int = 30): String = mutex.withLock {
  val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
  val status = JSONObject()
  fun fail(message: String): String {
   prefs.edit().putString("status", message).putString("availability", "{}")
    .putLong("last_attempt", System.currentTimeMillis()).apply()
   return message
  }
  if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) {
   return@withLock fail("Health Connect unavailable; retained prior cached data")
  }
  try {
   val client = HealthConnectClient.getOrCreate(context)
   val granted = client.permissionController.getGrantedPermissions()
   val zone = ZoneId.systemDefault()
   val now = Instant.now()
   val today = now.atZone(zone).toLocalDate()
   // Standard Health Connect read permission may not grant access to older history.
   // Keep prior synchronized days indefinitely, outside this bounded refresh window.
   val first = today.minusDays(days.coerceIn(1, 30).toLong() - 1L)
   val range = TimeRangeFilter.between(first.atStartOfDay(zone).toInstant(), now)
   val localRange = TimeRangeFilter.between(first.atStartOfDay(), LocalDateTime.ofInstant(now, zone))
   val cache = FitTrackSync.days(context)
   var successful = 0
   var domainsWithData = 0
   fun day(date: LocalDate): JSONObject {
    val key = date.toString()
    return cache.optJSONObject(key) ?: JSONObject().also { cache.put(key, it) }
   }
   fun date(time: Instant): LocalDate = time.atZone(zone).toLocalDate()
   fun included(d: LocalDate): Boolean = !d.isBefore(first) && !d.isAfter(today)
   fun put(target: JSONObject, key: String, value: Double, source: String, timestamp: Long = now.toEpochMilli()) {
    if (!value.isFinite() || value < 0) return
    target.put(key, value)
    target.put(key + "Source", source)
    target.put(key + "UpdatedAt", timestamp)
   }
   fun clear(keys: List<String>) {
    var d = first
    while (!d.isAfter(today)) {
     cache.optJSONObject(d.toString())?.let { obj ->
      keys.forEach { key ->
       obj.remove(key); obj.remove(key + "Source"); obj.remove(key + "UpdatedAt")
      }
     }
     d = d.plusDays(1)
    }
   }
   // Recalculate successful domains in-place; failures never erase previously cached data.
   suspend fun domain(type: KClass<out Record>, label: String, action: suspend () -> Int) {
    if (HealthPermission.getReadPermission(type) !in granted) {
     status.put(label, "permission missing")
     return
    }
    try {
     val count = action()
     successful++
     if (count > 0) domainsWithData++
     status.put(label, if (count > 0) "ok" else "no records")
    } catch (e: CancellationException) {
     throw e
    } catch (e: Exception) {
     status.put(label, "read failed (${e.javaClass.simpleName})")
    }
   }
   suspend fun <T : Record> records(type: KClass<T>): List<T> {
    val result = mutableListOf<T>()
    var token: String? = null
    do {
     val page = client.readRecords(ReadRecordsRequest(recordType = type, timeRangeFilter = range, pageSize = 1000, pageToken = token))
     result.addAll(page.records)
     token = page.pageToken
    } while (token != null)
    return result.distinctBy { it.metadata.id }
   }

   // Use Health Connect aggregation and its system read priority/deduplication, not raw step summation.
   domain(StepsRecord::class, "steps") {
    val result = client.aggregateGroupByPeriod(
     AggregateGroupByPeriodRequest(setOf(StepsRecord.COUNT_TOTAL), localRange, Period.ofDays(1))
    )
    clear(listOf("steps"))
    var count = 0
    result.forEach { row ->
     val value = row.result[StepsRecord.COUNT_TOTAL]
     val d = row.startTime.toLocalDate()
     if (value != null && included(d)) {
      put(day(d), "steps", value.toDouble(), row.result.dataOrigins.map { it.packageName }.sorted().joinToString(", ").ifBlank { "Health Connect" })
      count++
     }
    }
    count
   }

   // Sleep is assigned to wake date. Union overlapping sessions (e.g. phone/watch copies).
   domain(SleepSessionRecord::class, "sleepHours") {
    val grouped = records(SleepSessionRecord::class)
     .filter { it.endTime <= now && it.endTime > it.startTime }.groupBy { date(it.endTime) }
    clear(listOf("sleepHours"))
    grouped.filterKeys(::included).forEach { (d, rows) ->
     val seconds = FitTrackSyncMath.unionSeconds(rows.map { it.startTime.epochSecond to it.endTime.epochSecond })
     put(day(d), "sleepHours", seconds / 3600.0, rows.map { it.metadata.dataOrigin.packageName }.distinct().sorted().joinToString(", "))
    }
    grouped.keys.count(::included)
   }

   // Nutrition does not have universal cross-app duplicate IDs. Use one origin per
   // day, chosen by configured preference or completeness, rather than summing imports.
   domain(NutritionRecord::class, "nutrition") {
    val grouped = records(NutritionRecord::class).filter { it.startTime <= now }.groupBy { date(it.startTime) }
    clear(listOf("calories", "protein", "carbs", "fat", "meals"))
    grouped.filterKeys(::included).forEach { (d, allRows) ->
     val origins = allRows.groupBy { it.metadata.dataOrigin.packageName }
     val source = FitTrackSyncMath.chooseSource(
      origins.mapValues { (_, rows) -> rows.sumOf {
       listOf(it.energy, it.protein, it.totalCarbohydrate, it.totalFat).count { value -> value != null }
      } }, prefs.getString("nutrition_source", null)
     ) ?: return@forEach
     val rows = origins.getValue(source)
     val target = day(d)
     fun total(key: String, values: List<Double?>) {
      // If any meal omits a nutrient, that nutrient is unknown for the day.
      if (values.isNotEmpty() && values.all { it != null }) put(target, key, values.filterNotNull().sum(), source)
     }
     total("calories", rows.map { it.energy?.inKilocalories })
     total("protein", rows.map { it.protein?.inGrams })
     total("carbs", rows.map { it.totalCarbohydrate?.inGrams })
     total("fat", rows.map { it.totalFat?.inGrams })
     val meals = JSONArray()
     rows.sortedBy { it.startTime }.forEach { row ->
      meals.put(JSONObject().apply {
       put("id", row.metadata.id)
       put("name", row.name ?: "Imported meal")
       put("time", row.startTime.toEpochMilli())
       put("source", source)
       row.energy?.let { put("calories", it.inKilocalories) }
       row.protein?.let { put("protein", it.inGrams) }
       row.totalCarbohydrate?.let { put("carbs", it.inGrams) }
       row.totalFat?.let { put("fat", it.inGrams) }
      })
     }
     target.put("meals", meals).put("mealsSource", source).put("mealsUpdatedAt", now.toEpochMilli())
    }
    grouped.keys.count(::included)
   }

   domain(HydrationRecord::class, "water") {
    val grouped = records(HydrationRecord::class).filter { it.startTime <= now }.groupBy { date(it.startTime) }
    clear(listOf("water"))
    grouped.filterKeys(::included).forEach { (d, allRows) ->
     val origins = allRows.groupBy { it.metadata.dataOrigin.packageName }
     val source = FitTrackSyncMath.chooseSource(origins.mapValues { it.value.size }, prefs.getString("hydration_source", null)) ?: return@forEach
     put(day(d), "water", origins.getValue(source).sumOf { it.volume.inLiters }, source)
    }
    grouped.keys.count(::included)
   }

   domain(ExerciseSessionRecord::class, "exerciseMinutes") {
    val grouped = records(ExerciseSessionRecord::class)
     .filter { it.endTime <= now && it.endTime > it.startTime }.groupBy { date(it.endTime) }
    clear(listOf("exerciseMinutes"))
    grouped.filterKeys(::included).forEach { (d, rows) ->
     val seconds = FitTrackSyncMath.unionSeconds(rows.map { it.startTime.epochSecond to it.endTime.epochSecond })
     put(day(d), "exerciseMinutes", seconds / 60.0, rows.map { it.metadata.dataOrigin.packageName }.distinct().sorted().joinToString(", "))
    }
    grouped.keys.count(::included)
   }

   domain(WeightRecord::class, "weight") {
    val grouped = records(WeightRecord::class).filter { it.time <= now }.groupBy { date(it.time) }
    clear(listOf("weight"))
    grouped.filterKeys(::included).forEach { (d, rows) ->
     rows.maxByOrNull { it.time }?.let { put(day(d), "weight", it.weight.inKilograms, it.metadata.dataOrigin.packageName, it.time.toEpochMilli()) }
    }
    grouped.keys.count(::included)
   }
   domain(BodyFatRecord::class, "bodyFat") {
    val grouped = records(BodyFatRecord::class).filter { it.time <= now }.groupBy { date(it.time) }
    clear(listOf("bodyFat"))
    grouped.filterKeys(::included).forEach { (d, rows) ->
     rows.maxByOrNull { it.time }?.let { put(day(d), "bodyFat", it.percentage.value, it.metadata.dataOrigin.packageName, it.time.toEpochMilli()) }
    }
    grouped.keys.count(::included)
   }

   val summary = when {
    successful == 0 -> "No Health Connect data refreshed; check permissions or sync errors."
    domainsWithData == 0 -> "No records returned from ${successful} accessible data types; other data may be unavailable."
    else -> "Read ${successful}/${types.size} Health Connect data types; ${domainsWithData} contained records."
   }
   prefs.edit().putString("days", cache.toString()).putString("status", summary)
    .putString("availability", status.toString()).putLong("last_attempt", now.toEpochMilli()).apply {
     if (successful > 0) putLong("last_sync", now.toEpochMilli())
    }.apply()
   summary
  } catch (e: CancellationException) {
   throw e
  } catch (e: Exception) {
   fail("Health Connect read failed (${e.javaClass.simpleName}); retained prior cached data")
  }
 }
}

/** Pure, deterministic functions separated for JVM tests. */
object FitTrackSyncMath {
 fun unionSeconds(intervals: List<Pair<Long, Long>>): Long {
  val sorted = intervals.filter { it.second > it.first }.sortedBy { it.first }
  if (sorted.isEmpty()) return 0
  var start = sorted.first().first
  var end = sorted.first().second
  var total = 0L
  for ((a, b) in sorted.drop(1)) {
   if (a <= end) end = maxOf(end, b)
   else { total += end - start; start = a; end = b }
  }
  return total + end - start
 }
 fun chooseSource(completeness: Map<String, Int>, preferred: String?): String? {
  if (preferred != null && completeness.containsKey(preferred)) return preferred
  return completeness.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key
 }
}
