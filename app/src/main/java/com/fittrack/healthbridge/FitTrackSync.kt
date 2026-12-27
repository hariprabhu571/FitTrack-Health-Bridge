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
 internal val refreshInProgress:Boolean get()=mutex.isLocked
 private val types = listOf(
  StepsRecord::class, SleepSessionRecord::class, NutritionRecord::class,
  WeightRecord::class, BodyFatRecord::class, HydrationRecord::class,
  ExerciseSessionRecord::class, DistanceRecord::class, ActiveCaloriesBurnedRecord::class
 )
 val permissions: Set<String> = types.map { HealthPermission.getReadPermission(it) }.toSet()

 fun days(context: Context): JSONObject = runCatching {
  JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("days", "{}").orEmpty())
 }.getOrElse { JSONObject() }

 suspend fun refresh(context: Context, days: Int = 30): String = mutex.withLock {
  if (Demo.enabled(context)) return@withLock "Demo data only"
  if(Demo.enabled(context))return@withLock "Sample records only"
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
     if(label!="stepSources"){
      successful++
      if (count > 0) domainsWithData++
     }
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
    return result.distinctBy { it.metadata.dataOrigin.packageName to it.metadata.id }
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

   // Independently query each writer; raw records discover origins only and are
   // never summed. Commit the breakdown only after every origin read succeeds.
   // A failed breakdown read cannot invalidate the combined aggregate or prior cache.
   domain(StepsRecord::class, "stepSources") {
    val origins=records(StepsRecord::class).map{it.metadata.dataOrigin}.distinctBy{it.packageName}
    val byDate=mutableMapOf<LocalDate,JSONObject>()
    for(origin in origins){
     val result=client.aggregateGroupByPeriod(AggregateGroupByPeriodRequest(
      metrics=setOf(StepsRecord.COUNT_TOTAL),timeRangeFilter=localRange,
      timeRangeSlicer=Period.ofDays(1),dataOriginFilter=setOf(origin)))
     result.forEach{row->
      val d=row.startTime.toLocalDate()
      val value=row.result[StepsRecord.COUNT_TOTAL]
      if(value!=null&&value>=0&&included(d))byDate.getOrPut(d){JSONObject()}.put(origin.packageName,value)
     }
    }
    var d=first
    while(!d.isAfter(today)){
     val target=day(d)
     target.put(StepSources.BREAKDOWN,byDate[d]?:JSONObject()).put(StepSources.STAMP,now.toEpochMilli())
     d=d.plusDays(1)
    }
    byDate.size
   }

   // Distances and active energy are distinct from steps and dietary energy.
   // Health Connect arbitrates aggregate source priority. Missing permission or
   // unavailable data must never manufacture a calculated walking-only value.
   domain(DistanceRecord::class, "distanceKm") {
    val result = client.aggregateGroupByPeriod(
     AggregateGroupByPeriodRequest(setOf(DistanceRecord.DISTANCE_TOTAL), localRange, Period.ofDays(1))
    )
    clear(listOf("distanceKm"))
    var count = 0
    result.forEach { row ->
     val value = row.result[DistanceRecord.DISTANCE_TOTAL]?.inKilometers
     val d = row.startTime.toLocalDate()
     if (value != null && value.isFinite() && value >= 0 && included(d)) {
      put(day(d), "distanceKm", value, row.result.dataOrigins.map { it.packageName }.sorted().joinToString(", ").ifBlank { "Health Connect" })
      count++
     }
    }
    count
   }
   domain(ActiveCaloriesBurnedRecord::class, "activeCalories") {
    val result = client.aggregateGroupByPeriod(
     AggregateGroupByPeriodRequest(setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL), localRange, Period.ofDays(1))
    )
    clear(listOf("activeCalories"))
    var count = 0
    result.forEach { row ->
     val value = row.result[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
     val d = row.startTime.toLocalDate()
     if (value != null && value.isFinite() && value >= 0 && included(d)) {
      put(day(d), "activeCalories", value, row.result.dataOrigins.map { it.packageName }.sorted().joinToString(", ").ifBlank { "Health Connect" })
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
   // Keep raw origin, interval and optional nutrients. Never synthesize food names.
   var nutritionOrigins: Set<String>? = null
   domain(NutritionRecord::class, "nutrition") {
    val preference = prefs.getString("nutrition_source", null)
    val recordsByDay = records(NutritionRecord::class).filter { it.startTime <= now && included(date(it.startTime)) }
    val grouped = recordsByDay.groupBy { date(it.startTime) }
    val prepared = grouped.mapNotNull { (d, allRows) ->
     val byId = allRows.associateBy { it.metadata.dataOrigin.packageName to it.metadata.id }
     val rows = NutritionImport.select(allRows.map { row ->
      NutritionImport.Item(row.metadata.id, row.metadata.dataOrigin.packageName, mapOf(
       "calories" to row.energy?.inKilocalories, "protein" to row.protein?.inGrams,
       "carbs" to row.totalCarbohydrate?.inGrams, "fat" to row.totalFat?.inGrams
      ))
     }, preference)
     if (rows.isEmpty()) return@mapNotNull null
     val source = rows.first().origin
     val totals = NutritionImport.totals(rows)
     val meals = JSONArray()
     rows.map { byId.getValue(it.origin to it.id) }.sortedBy { it.startTime }.forEach { row ->
      meals.put(JSONObject().apply {
       put("id", row.metadata.id)
       put("name", row.name?.takeIf { it.isNotBlank() } ?: "Nutrition record")
       put("time", row.startTime.toEpochMilli())
       put("end", row.endTime.toEpochMilli())
       put("mealType",row.mealType)
       put("source", source)
       row.energy?.let { put("calories", it.inKilocalories) }
       row.protein?.let { put("protein", it.inGrams) }
       row.totalCarbohydrate?.let { put("carbs", it.inGrams) }
       row.totalFat?.let { put("fat", it.inGrams) }
       val extras=JSONObject()
       row.energyFromFat?.let { extras.put("Energy from fat (kcal)",it.inKilocalories) }
       row.dietaryFiber?.let { extras.put("Dietary fiber (g)",it.inGrams) }
       row.sugar?.let { extras.put("Sugar (g)",it.inGrams) }
       row.saturatedFat?.let { extras.put("Saturated fat (g)",it.inGrams) }
       row.unsaturatedFat?.let { extras.put("Unsaturated fat (g)",it.inGrams) }
       row.polyunsaturatedFat?.let { extras.put("Polyunsaturated fat (g)",it.inGrams) }
       row.monounsaturatedFat?.let { extras.put("Monounsaturated fat (g)",it.inGrams) }
       row.transFat?.let { extras.put("Trans fat (g)",it.inGrams) }
       row.sodium?.let { extras.put("Sodium (mg)",it.inGrams*1000.0) }
       row.potassium?.let { extras.put("Potassium (mg)",it.inGrams*1000.0) }
       row.calcium?.let { extras.put("Calcium (mg)",it.inGrams*1000.0) }
       row.iron?.let { extras.put("Iron (mg)",it.inGrams*1000.0) }
       row.magnesium?.let { extras.put("Magnesium (mg)",it.inGrams*1000.0) }
       row.cholesterol?.let { extras.put("Cholesterol (mg)",it.inGrams*1000.0) }
       row.caffeine?.let { extras.put("Caffeine (mg)",it.inGrams*1000.0) }
       row.vitaminA?.let { extras.put("Vitamin a (mg)",it.inGrams*1000.0) }
       row.vitaminB12?.let { extras.put("Vitamin b12 (mg)",it.inGrams*1000.0) }
       row.vitaminB6?.let { extras.put("Vitamin b6 (mg)",it.inGrams*1000.0) }
       row.vitaminC?.let { extras.put("Vitamin c (mg)",it.inGrams*1000.0) }
       row.vitaminD?.let { extras.put("Vitamin d (mg)",it.inGrams*1000.0) }
       row.vitaminE?.let { extras.put("Vitamin e (mg)",it.inGrams*1000.0) }
       row.vitaminK?.let { extras.put("Vitamin k (mg)",it.inGrams*1000.0) }
       row.zinc?.let { extras.put("Zinc (mg)",it.inGrams*1000.0) }
       row.biotin?.let { extras.put("Biotin (mg)",it.inGrams*1000.0) }
       row.chloride?.let { extras.put("Chloride (mg)",it.inGrams*1000.0) }
       row.chromium?.let { extras.put("Chromium (mg)",it.inGrams*1000.0) }
       row.copper?.let { extras.put("Copper (mg)",it.inGrams*1000.0) }
       row.folate?.let { extras.put("Folate (mg)",it.inGrams*1000.0) }
       row.folicAcid?.let { extras.put("Folic acid (mg)",it.inGrams*1000.0) }
       row.iodine?.let { extras.put("Iodine (mg)",it.inGrams*1000.0) }
       row.manganese?.let { extras.put("Manganese (mg)",it.inGrams*1000.0) }
       row.molybdenum?.let { extras.put("Molybdenum (mg)",it.inGrams*1000.0) }
       row.niacin?.let { extras.put("Niacin (mg)",it.inGrams*1000.0) }
       row.pantothenicAcid?.let { extras.put("Pantothenic acid (mg)",it.inGrams*1000.0) }
       row.phosphorus?.let { extras.put("Phosphorus (mg)",it.inGrams*1000.0) }
       row.riboflavin?.let { extras.put("Riboflavin (mg)",it.inGrams*1000.0) }
       row.selenium?.let { extras.put("Selenium (mg)",it.inGrams*1000.0) }
       row.thiamin?.let { extras.put("Thiamin (mg)",it.inGrams*1000.0) }
       if(extras.length()>0)put("extras",extras)
      })
     }
     d to JSONObject().apply {
      totals.forEach { (key, amount) -> put(key,amount);put(key+"Source",source);put(key+"UpdatedAt",now.toEpochMilli()) }
      put("meals",meals);put("mealsSource",source);put("mealsUpdatedAt",now.toEpochMilli())
     }
    }
    // Replace only after all pages have been decoded successfully.
    clear(NutritionImport.keys + "meals")
    prepared.forEach { (d,payload) -> val target=day(d);payload.keys().forEach { key -> target.put(key,payload.get(key)) } }
    nutritionOrigins=recordsByDay.map { it.metadata.dataOrigin.packageName }.toSet()
    prepared.size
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
     nutritionOrigins?.let { origins ->
      putStringSet("nutrition_origins",origins)
      putLong("nutrition_read",now.toEpochMilli())
     }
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


/** One writer per day. A strict source filter never silently selects another writer. */
object NutritionImport {
 val keys = listOf("calories","protein","carbs","fat")
 data class Item(val id:String,val origin:String,val fields:Map<String,Double?>)
 fun select(rows:List<Item>, preferred:String?):List<Item>{
  val writers=rows.distinctBy{it.origin to it.id}.groupBy{it.origin}
  val chosen=preferred?.takeIf { it.isNotBlank() } ?: "com.snapcalorie.alpha002".takeIf{writers.containsKey(it)} ?: FitTrackSyncMath.chooseSource(writers.mapValues { (_,items)->
   items.sumOf { item -> keys.count{item.fields[it]?.let { n -> n.isFinite() && n>=0 } == true} }
  },null)
  return if(chosen==null)emptyList() else writers[chosen].orEmpty()
 }
 /** A daily nutrient total is unknown unless every recorded meal supplied it. */
 fun completeTotal(values:List<Double?>):Double? {
  if(values.isEmpty() || values.any { it==null || !it.isFinite() || it<0 }) return null
  return values.filterNotNull().sum().takeIf { it.isFinite() }
 }
 fun totals(rows:List<Item>):Map<String,Double> = keys.mapNotNull { key ->
  completeTotal(rows.map { it.fields[key] })?.let { key to it }
 }.toMap()
 /** Imported records never borrow missing nutrients from manual entries. */
 fun displayedValue(imported:Double?,manualMealValues:List<Double?>,hasRecords:Boolean):Double?=
  if(hasRecords || imported!=null)imported?.takeIf { it.isFinite() && it>=0 } else completeTotal(manualMealValues)

 /** A goal is a user setting, not an inferred nutrient target. Unknown totals have no progress. */
 fun targetProgress(value:Double?,target:Double?):Int? {
  if(value==null || !value.isFinite() || value<0 || target==null || !target.isFinite() || target<=0)return null
  return (value/target*100).coerceIn(0.0,100.0).toInt()
 }

 /** Keep older cached records, but do not present a different origin as a selected writer. */
 fun matchesOrigin(preferred:String?,origin:String?):Boolean = preferred.isNullOrBlank() || preferred==origin
 fun cachedValue(day:JSONObject?,key:String,preferred:String?):Double? {
  if(day==null)return null
  val origin=day.optString(key+"Source").ifBlank { day.optString("mealsSource") }
  if(!matchesOrigin(preferred,origin))return null
  return day.optDouble(key,Double.NaN).takeIf { it.isFinite() && it>=0 }
 }
 fun cachedMeals(day:JSONObject?,preferred:String?):List<JSONObject> {
  val cachedDay=day?:return emptyList()
  val meals=cachedDay.optJSONArray("meals")?:return emptyList()
  return (0 until meals.length()).mapNotNull { meals.optJSONObject(it) }.filter {
   matchesOrigin(preferred,it.optString("source").ifBlank { cachedDay.optString("mealsSource") })
  }
 }
 // Older cache versions can have imported totals without individual meal details.
 fun hasCachedNutrition(day:JSONObject?,preferred:String?):Boolean =
  cachedMeals(day,preferred).isNotEmpty() || keys.any { cachedValue(day,it,preferred)!=null }
 fun statusLabel(status:String):String=when(status){
  "permission missing"->"Nutrition permission needed"
  "ok"->"Nutrition access granted"
  "no records"->"Access granted · No matching records"
  ""->"Nutrition access not checked"
  else->"Read failed · Showing cached values"
 }
 fun sourceLabel(origin:String):String=when(origin){
  "com.snapcalorie.alpha002"->"SnapCalorie"
  ""->"Health Connect"
  "Demo meals"->"Demo meals"
  else->"Health Connect"
 }
}

