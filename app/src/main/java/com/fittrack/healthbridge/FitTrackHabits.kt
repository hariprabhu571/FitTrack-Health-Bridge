package com.fittrack.healthbridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/** Habit history is independent of the legacy scale history: edits never overwrite measurements. */
object FitTrackHabits {
    const val PREFS = "fittrack_habits"
    private const val HABITS = "items"
    private const val LOGS = "logs"
    // Actual user-entered totals are separate from legacy checkbox markers.
    // Both live in the same Habits store and share the original habit ID.
    private const val AMOUNTS = "amounts"
    enum class Mode(val label: String, val unit: String) {
        MANUAL("Manual checkbox", "checks"), STEPS("Steps", "steps"),
        SLEEP("Sleep", "hours"), WEIGHT("Weight measurement", "readings"),
        PROTEIN("Protein", "g"), CALORIES("Nutrition calories", "kcal"),
        WATER("Hydration", "L"), EXERCISE("Exercise", "min")
    }
    enum class Status { COMPLETE, MISSED, NO_DATA, FUTURE, UNSCHEDULED, PENDING }
    data class Habit(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val description: String = "",
        val icon: String = "✓",
        val mode: Mode = Mode.MANUAL,
        val target: Double = 1.0,
        val weeklyTarget: Int = 0,
        val weekdays: Set<Int> = (1..7).toSet(),
        val created: LocalDate = LocalDate.now(),
        val archived: Boolean = false,
        val reminder: String = "",
        val customUnit: String = ""
    ) {
        val isQuantitative:Boolean get()=mode==Mode.MANUAL && customUnit.isNotBlank()
        val unitLabel:String get()=if(isQuantitative)customUnit else mode.unit
    }
    data class DailyItem(val id: String, val name: String, val status: Status, val mode: Mode)
    data class Summary(val complete: Int, val missed: Int, val unknown: Int, val current: Int, val best: Int) {
        val percentage: Int? get() = if (complete + missed == 0) null else (100.0 * complete / (complete + missed)).toInt()
    }
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun array(raw: String?) = runCatching { JSONArray(raw ?: "[]") }.getOrDefault(JSONArray())
    private fun obj(raw: String?) = runCatching { JSONObject(raw ?: "{}") }.getOrDefault(JSONObject())
    fun list(c: Context): List<Habit> {
        val a = array(prefs(c).getString(HABITS, null))
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val j = a.getJSONObject(i)
                val d = j.optJSONArray("weekdays")
                val days = if (d == null) (1..7).toSet() else (0 until d.length()).map { d.getInt(it) }.filter { it in 1..7 }.toSet()
                Habit(j.getString("id"), j.getString("name"), j.optString("description"),
                    j.optString("icon", "✓"), Mode.valueOf(j.optString("mode", "MANUAL")),
                    j.optDouble("target", 1.0), j.optInt("weeklyTarget", 0), days,
                    LocalDate.parse(j.getString("created")), j.optBoolean("archived"),
                    j.optString("reminder"), j.optString("customUnit").takeIf(::validCustomUnit).orEmpty())
            }.getOrNull()
        }
    }
    private fun write(c: Context, h: List<Habit>) {
        val a = JSONArray()
        h.forEach { item ->
            a.put(JSONObject().put("id", item.id).put("name", item.name)
                .put("description", item.description).put("icon", item.icon)
                .put("mode", item.mode.name).put("target", item.target)
                .put("weeklyTarget", item.weeklyTarget).put("weekdays", JSONArray(item.weekdays.sorted()))
                .put("created", item.created.toString()).put("archived", item.archived)
                .put("reminder", item.reminder).put("customUnit",item.customUnit))
        }
        prefs(c).edit().putString(HABITS, a.toString()).apply()
    }
    fun validCustomUnit(unit:String):Boolean=unit.isNotBlank()&&unit==unit.trim()&&unit.length<=24&&unit.none{it.isISOControl()}
    fun save(c: Context, h: Habit) {
        require(h.name.isNotBlank() && h.target.isFinite() && h.target > 0 && h.weekdays.isNotEmpty())
        require(h.customUnit.isEmpty() || (h.mode==Mode.MANUAL&&validCustomUnit(h.customUnit)))
        require(h.weeklyTarget in 0..h.weekdays.size)
        val all = list(c)
        write(c, if (all.any { it.id == h.id }) all.map { if (it.id == h.id) h else it } else all + h)
    }
    fun delete(c: Context, id: String) {
        write(c, list(c).filterNot { it.id == id })
        val log = obj(prefs(c).getString(LOGS, null))
        log.remove(id)
        val amounts=obj(prefs(c).getString(AMOUNTS,null))
        amounts.remove(id)
        prefs(c).edit().putString(LOGS, log.toString()).putString(AMOUNTS,amounts.toString()).apply()
    }
    /** Seeded demo goals model a manual logging check independently of numeric progress. */
    fun usesManualCheckIn(c:Context,h:Habit):Boolean = (h.mode==Mode.MANUAL&&!h.isQuantitative) ||
        (Demo.enabled(c) && NutritionHabitReferenceFixture.usesManualGoalCheckIn(h))
    fun setManual(c: Context, h: Habit, date: LocalDate, status: Status) {
        require(usesManualCheckIn(c,h) && !date.isAfter(Demo.today(c)) && !date.isBefore(h.created) && date.dayOfWeek.value in h.weekdays)
        val all = obj(prefs(c).getString(LOGS, null))
        val log = all.optJSONObject(h.id) ?: JSONObject()
        when (status) {
            Status.COMPLETE, Status.MISSED -> log.put(date.toString(), status.name)
            else -> log.remove(date.toString())
        }
        all.put(h.id, log)
        prefs(c).edit().putString(LOGS, all.toString()).apply()
    }
    /** Store a declared actual total for a scheduled date. Zero is a real
     * observation; null removes it. No status marker can substitute for a value. */
    fun setAmount(c:Context,h:Habit,date:LocalDate,amount:Double?){
        require(h.isQuantitative&&!h.archived&&validCustomUnit(h.customUnit))
        require(!date.isAfter(Demo.today(c))&&!date.isBefore(h.created)&&date.dayOfWeek.value in h.weekdays)
        require(amount==null||(amount.isFinite()&&amount>=0.0))
        val all=obj(prefs(c).getString(AMOUNTS,null))
        val habitAmounts=all.optJSONObject(h.id)?:JSONObject()
        if(amount==null)habitAmounts.remove(date.toString())
        else habitAmounts.put(date.toString(),JSONObject().put("value",amount).put("unit",h.customUnit))
        if(habitAmounts.length()==0)all.remove(h.id) else all.put(h.id,habitAmounts)
        prefs(c).edit().putString(AMOUNTS,all.toString()).apply()
    }
    /** Do not treat an earlier value in a changed unit as the current goal's
     * quantity. Older unit records remain stored until deliberately replaced. */
    internal fun readAmount(entry:JSONObject?,unit:String):Double?{
        if(entry==null||!validCustomUnit(unit)||entry.optString("unit")!=unit)return null
        return entry.optDouble("value",Double.NaN).takeIf{it.isFinite()&&it>=0.0}
    }
    /** Reads a snapshot once; calendar rendering never repeatedly parses preferences per day. */
    class Snapshot(c: Context) {
        private val sampleSession=Demo.enabled(c)
        private val logicalToday=Demo.today(c)
        private val logs = obj(prefs(c).getString(LOGS, null))
        private val amounts=obj(prefs(c).getString(AMOUNTS,null))
        private val syncPrefs = c.getSharedPreferences("fittrack_sync", Context.MODE_PRIVATE)
        private val synced = obj(syncPrefs.getString("days", null))
        private val nutritionPreference = syncPrefs.getString("nutrition_source",null)
        private val stepPreference = syncPrefs.getString(StepSources.PREF,StepSources.COMBINED).orEmpty()
        private val manualLogs = FitTrackData(c).logs().groupBy { it.date }
        private val localWeights = c.getSharedPreferences("hb411_history", Context.MODE_PRIVATE)
            .getString("records", "").orEmpty().lineSequence()
            .mapNotNull { line -> runCatching { LocalDate.parse(line.take(10)) }.getOrNull()
                ?.takeIf { Regex("""\|\s*[0-9.]+ kg""").containsMatchIn(line) } }
            .groupingBy { it }.eachCount()
        fun value(h: Habit, date: LocalDate): Double? {
            if(h.isQuantitative)return readAmount(amounts.optJSONObject(h.id)?.optJSONObject(date.toString()),h.customUnit)
            val day = synced.optJSONObject(date.toString())
            val key = when (h.mode) {
                Mode.STEPS -> "steps"
                Mode.SLEEP -> "sleepHours"
                Mode.PROTEIN -> "protein"
                Mode.CALORIES -> "calories"
                Mode.WATER -> "water"
                Mode.EXERCISE -> "exerciseMinutes"
                Mode.WEIGHT -> return if ((localWeights[date] ?: 0) > 0 || (day?.optDouble("weight", Double.NaN)?.takeIf { it.isFinite() && it > 0 } != null) || manualLogs[date.toString()].orEmpty().any { it.values["manualWeight"]?.let { v -> v.isFinite() && v > 0 } == true }) 1.0 else null
                Mode.MANUAL -> return if(sampleSession && NutritionHabitReferenceFixture.isMindfulness(h) && date==logicalToday)0.0 else null
            }
            if(key=="steps"&&stepPreference.isNotBlank())return StepSources.value(day,stepPreference)
            if(key in NutritionImport.keys) {
                val imported=NutritionImport.cachedValue(day,key,nutritionPreference)
                val manualMealValues=manualLogs[date.toString()].orEmpty().filter{it.kind=="food"}.map{it.values[key]}
                return NutritionImport.displayedValue(imported,manualMealValues,NutritionImport.hasCachedNutrition(day,nutritionPreference))
            }
            return day?.optDouble(key, Double.NaN)?.takeIf { it.isFinite() && it >= 0 }
                ?: manualLogs[date.toString()].orEmpty().mapNotNull { it.values[key]?.takeIf { v -> v.isFinite() && v >= 0 } }.takeIf { it.isNotEmpty() }?.sum()
        }
        /** Source of the available observation, not a claim of a successful fresh sync. */
        fun sourceOf(h:Habit,date:LocalDate):String? {
            if(h.isQuantitative)return if(value(h,date)==null)null else if(sampleSession)"Sample manual amount" else "Manual amount"
            val day=synced.optJSONObject(date.toString())
            if(sampleSession && NutritionHabitReferenceFixture.usesManualGoalCheckIn(h)){
                val marker=logs.optJSONObject(h.id)?.optString(date.toString())
                val marked=marker==Status.COMPLETE.name || marker==Status.MISSED.name
                return if(value(h,date)!=null && marked)"Sample records · Manual check-in" else if(value(h,date)!=null)"Sample records" else if(marked)"Sample check-in" else null
            }
            if(h.mode==Mode.MANUAL){
                val marker=logs.optJSONObject(h.id)?.optString(date.toString())
                val marked=marker==Status.COMPLETE.name || marker==Status.MISSED.name
                return if(marked)if(sampleSession)"Sample check-in" else "Manual check-in" else null
            }
            if(h.mode==Mode.WEIGHT){
                val sources=mutableListOf<String>()
                if((localWeights[date]?:0)>0)sources.add("HB-411")
                if(day?.optDouble("weight",Double.NaN)?.let{it.isFinite() && it>0}==true)sources.add("Health Connect")
                if(manualLogs[date.toString()].orEmpty().any{it.values["manualWeight"]?.let{v->v.isFinite() && v>0}==true})sources.add("Manual entry")
                return if(sources.isEmpty())null else if(sampleSession)"Sample records" else sources.joinToString(" · ")
            }
            val key=when(h.mode){
                Mode.STEPS->"steps";Mode.SLEEP->"sleepHours";Mode.PROTEIN->"protein";Mode.CALORIES->"calories"
                Mode.WATER->"water";Mode.EXERCISE->"exerciseMinutes";else->return null
            }
            if(key in NutritionImport.keys && NutritionImport.hasCachedNutrition(day,nutritionPreference)){
                if(sampleSession)return "Sample records"
                val origin=(if(NutritionImport.cachedValue(day,key,nutritionPreference)!=null)day?.optString(key+"Source").orEmpty() else "")
                    .ifBlank{NutritionImport.cachedMeals(day,nutritionPreference).firstOrNull()?.optString("source").orEmpty()}
                    .ifBlank{day?.optString("mealsSource")?.takeIf{NutritionImport.matchesOrigin(nutritionPreference,it)}.orEmpty()}
                    .ifBlank{NutritionImport.keys.firstOrNull{NutritionImport.cachedValue(day,it,nutritionPreference)!=null}
                        ?.let{day?.optString(it+"Source")}.orEmpty()}
                val known=NutritionImport.sourceLabel(origin)
                return if(known!="Health Connect" || origin.isBlank())known else "Health Connect · $origin"
            }
            if(value(h,date)==null)return null
            if(sampleSession)return "Sample records"
            if(key=="steps"&&stepPreference.isNotBlank())return StepSources.label(stepPreference)?:stepPreference
            if(key !in NutritionImport.keys && day?.optDouble(key,Double.NaN)?.let{it.isFinite() && it>=0}==true){
                val origin=day?.optString(key+"Source").orEmpty()
                return if(origin.isBlank())"Health Connect" else "Health Connect · $origin"
            }
            return "Manual entry"
        }
        fun status(h: Habit, date: LocalDate, today: LocalDate = logicalToday): Status {
            if(h.isQuantitative)return evaluateAmount(date,today,h.created,h.weekdays,h.target,value(h,date))
            if(sampleSession && NutritionHabitReferenceFixture.usesManualGoalCheckIn(h))
                return evaluate(date,today,h.created,h.weekdays,Mode.MANUAL,h.target,logs.optJSONObject(h.id)?.optString(date.toString()),null)
            var observed = value(h, date)
            // A partial historical day cached before midnight cannot establish failure.
            // Manual meal/exercise logs likewise may be incomplete, so only completed targets count.
            if (date < today && observed != null && observed < h.target && h.mode != Mode.MANUAL && h.mode != Mode.WEIGHT) {
                val key = when (h.mode) {
                    Mode.STEPS -> "steps"; Mode.SLEEP -> "sleepHours"; Mode.PROTEIN -> "protein"
                    Mode.CALORIES -> "calories"; Mode.WATER -> "water"; Mode.EXERCISE -> "exerciseMinutes"
                    else -> ""
                }
                val day = synced.optJSONObject(date.toString())
                val updated = if(key in NutritionImport.keys && NutritionImport.cachedValue(day,key,nutritionPreference)==null) 0L
                else if(key=="steps")StepSources.timestamp(day,stepPreference)
                else day?.optLong(key + "UpdatedAt", 0L) ?: 0L
                val endOfDay = date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (updated < endOfDay) observed = null
            }
            return evaluate(date, today, h.created, h.weekdays, h.mode, h.target,
                logs.optJSONObject(h.id)?.optString(date.toString()), observed)
        }
    }
    /** Manual amount is an explicit daily total. No entry stays pending/no-data;
     * only the user-entered quantity may satisfy or miss a quantitative goal. */
    fun evaluateAmount(date:LocalDate,today:LocalDate,created:LocalDate,weekdays:Set<Int>,target:Double,observed:Double?):Status{
        if(date.isAfter(today))return Status.FUTURE
        if(date.isBefore(created)||date.dayOfWeek.value !in weekdays)return Status.UNSCHEDULED
        if(!target.isFinite()||target<=0.0)return Status.NO_DATA
        if(observed==null||!observed.isFinite()||observed<0.0)return if(date==today)Status.PENDING else Status.NO_DATA
        if(observed>=target)return Status.COMPLETE
        return if(date==today)Status.PENDING else Status.MISSED
    }
    /** No-data is neither success nor failure; only a valid observation or explicit manual mark counts. */
    fun evaluate(date: LocalDate, today: LocalDate, created: LocalDate, weekdays: Set<Int>,
                 mode: Mode, target: Double, manual: String?, observed: Double?): Status {
        if (date.isAfter(today)) return Status.FUTURE
        if (date.isBefore(created) || date.dayOfWeek.value !in weekdays) return Status.UNSCHEDULED
        if (mode == Mode.MANUAL) return when (manual) {
            Status.COMPLETE.name -> Status.COMPLETE
            Status.MISSED.name -> Status.MISSED
            else -> if (date == today) Status.PENDING else Status.NO_DATA
        }
        if (observed == null || !observed.isFinite() || observed < 0) return Status.NO_DATA
        if (observed >= target) return Status.COMPLETE
        return if (date == today) Status.PENDING else Status.MISSED
    }
    fun summarize(states: List<Status>): Summary {
        var running = 0
        var best = 0
        for (s in states) {
            when (s) {
                Status.COMPLETE -> { running++; best = maxOf(best, running) }
                Status.UNSCHEDULED, Status.FUTURE -> Unit
                else -> running = 0
            }
        }
        // A still-open day cannot break a current streak before the end of that day.
        val current = states.dropLastWhile { it == Status.PENDING || it == Status.FUTURE || it == Status.UNSCHEDULED }
            .asReversed().takeWhile { it == Status.COMPLETE || it == Status.UNSCHEDULED }
            .count { it == Status.COMPLETE }
        return Summary(states.count { it == Status.COMPLETE }, states.count { it == Status.MISSED },
            states.count { it == Status.NO_DATA || it == Status.PENDING }, current, best)
    }
    /** Home is an actionable list, distinct from the recorded outcome/history. */
    fun pendingHomeItems(items:List<DailyItem>):List<DailyItem> =
        items.filter{it.status==Status.PENDING || it.status==Status.NO_DATA}
    fun homeResolvedMessage(items:List<DailyItem>):String =
        if(items.isNotEmpty()&&items.all{it.status==Status.COMPLETE})"All habits completed for today"
        else "No pending habits for today"

    private val homeIconPresets=setOf("shoe","water","moon","nutrition","workout","lotus","goal","report","sun","edit","pulse")
    /** A habit's icon describes the habit, not its completion. Match the editor's
     * saved vector presets and legacy emoji, with a non-checkmark category fallback. */
    fun homeHabitIcon(item:DailyItem,configured:String?):String{
        val stable=configured?.removePrefix("icon:")
        if(configured?.startsWith("icon:")==true&&stable!=null&&stable in homeIconPresets)return stable
        when(configured){
            "👟"->return "shoe";"💧"->return "water";"🌙"->return "moon";"🥗"->return "nutrition";"💪"->return "workout"
            "🧘"->return "lotus";"🎯"->return "goal";"📚"->return "report";"☀","☀️"->return "sun";"📝"->return "edit"
            "❤","❤️"->return "pulse"
        }
        val name=item.name
        return when(item.mode){
            Mode.STEPS->"shoe"
            Mode.PROTEIN,Mode.CALORIES->"nutrition"
            Mode.SLEEP->"sleepbed"
            Mode.WATER->"water"
            Mode.WEIGHT->"measure"
            Mode.EXERCISE->"workout"
            Mode.MANUAL->when{
                name.contains("wake",true)||name.contains("morning",true)->"sun"
                name.contains("water",true)||name.contains("hydration",true)->"water"
                name.contains("protein",true)||name.contains("nutrition",true)->"nutrition"
                name.contains("gym",true)||name.contains("workout",true)||name.contains("exercise",true)->"workout"
                name.contains("sleep",true)->"sleepbed"
                name.contains("mindfulness",true)||name.contains("meditat",true)->"lotus"
                name.contains("reading",true)||name.contains("book",true)->"report"
                name.contains("journal",true)->"edit"
                else->"goal"
            }
        }
    }
    fun todayItems(c: Context): List<DailyItem> {
        val today = Demo.today(c)
        val s = Snapshot(c)
        return list(c).filter { !it.archived && today.dayOfWeek.value in it.weekdays && !today.isBefore(it.created) }
            .map { DailyItem(it.id, it.name, s.status(it, today), it.mode) }
    }
    fun todaySummary(c: Context): String {
        val items = todayItems(c)
        return if (items.isEmpty()) "No habits scheduled today" else "${items.count { it.status == Status.COMPLETE }} / ${items.size} completed"
    }
    fun toggleToday(c: Context, id: String) {
        val h = list(c).firstOrNull { it.id == id && !it.archived && usesManualCheckIn(c,it) } ?: return
        val today = Demo.today(c)
        if (today.dayOfWeek.value !in h.weekdays || today.isBefore(h.created)) return
        val status = Snapshot(c).status(h, today)
        setManual(c, h, today, if (status == Status.COMPLETE) Status.PENDING else Status.COMPLETE)
    }
    fun weekRange(today: LocalDate): LocalDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
}
