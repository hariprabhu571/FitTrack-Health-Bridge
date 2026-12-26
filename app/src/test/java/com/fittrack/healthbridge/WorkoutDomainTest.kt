package com.fittrack.healthbridge

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class WorkoutDomainTest {
    private val plan=WorkoutDomain.Routine(WorkoutDomain.uuid(),"Push",listOf(
        WorkoutDomain.Move("barbell-bench-press","Barbell Bench Press",listOf("weight","reps"),"bilateral",3,mapOf("weight" to 45.0,"reps" to 10.0),90),
        WorkoutDomain.Move("treadmill-running","Treadmill Running",listOf("distance","duration"),"alternating",1,mapOf("distance" to 1.0,"duration" to 600.0),0)
    ))
    private val date=LocalDate.of(2025,1,23)
    private fun draft()=WorkoutDomain.Draft(WorkoutDomain.uuid(),plan,100000,date)
    @Test fun immutableSessionSnapshotUnrecordedSetsAreNotInvented(){
        val active=draft().record(0,0,mapOf("weight" to 47.5,"reps" to 8.0),150000)
        val finished=active.finish(180000,2.5)
        val edited=plan.copy(name="Updated",moves=plan.moves.map{it.copy(sets=2)})
        assertEquals("Updated",edited.name)
        assertEquals("Push",finished.plan.name)
        assertEquals(4,finished.plan.totalSets)
        assertEquals(1,finished.entries.size)
        assertEquals(380.0,WorkoutDomain.volume(finished),0.0)
        assertEquals(finished,WorkoutDomain.Session.from(JSONObject(finished.toJson().toString())))
    }
    @Test fun draftRoundTripAndSingleSetUpdate(){
        val active=draft().record(0,0,mapOf("weight" to 45.0,"reps" to 10.0),120000)
        val updated=active.record(0,0,mapOf("weight" to 45.0,"reps" to 9.0),130000)
        assertEquals(1,updated.entries.size)
        assertEquals(9.0,updated.entries.single().values.getValue("reps"),0.0)
        assertEquals(active.rest,updated.rest)
        assertEquals(updated,WorkoutDomain.Draft.from(JSONObject(updated.toJson().toString())))
        assertTrue(updated.unrecord(0,0).entries.isEmpty())
    }
    @Test fun restPauseResumeAdjustAndExpiry(){
        val rest=WorkoutDomain.Rest.start(90,10000)
        assertEquals(75,rest.remaining(25000));assertEquals(0,rest.remaining(111000))
        val paused=rest.pause(25000)
        assertFalse(paused.running(90000));assertEquals(75,paused.remaining(90000))
        val resumed=paused.adjust(90000,-15).resume(90000)
        assertEquals(60,resumed.remaining(90000));assertEquals(0,resumed.remaining(150000))
    }
    @Test fun cardioAndWeightValidation(){
        assertTrue(WorkoutDomain.validValue("weight",0.0))
        assertFalse(WorkoutDomain.validValue("weight",-1.0))
        assertFalse(WorkoutDomain.validValue("reps",1.5))
        assertFalse(WorkoutDomain.validValue("distance",0.0))
        assertFalse(WorkoutDomain.validValue("duration",Double.NaN))
        val active=draft().record(1,0,mapOf("distance" to 1.25,"duration" to 700.0),120000)
        assertEquals("1.25 km · 700 s",WorkoutDomain.setText(active.entries.single(),plan.moves[1]))
        assertTrue(runCatching{draft().record(0,1,mapOf("weight" to 10.0),120000)}.isFailure)
        assertTrue(runCatching{draft().record(0,3,mapOf("weight" to 10.0,"reps" to 5.0),120000)}.isFailure)
        assertTrue(runCatching{draft().finish(150000,3.0)}.isFailure)
    }
    @Test fun previousSetMatchesStableExerciseAndOrdinal(){
        val older=draft().record(0,0,mapOf("weight" to 40.0,"reps" to 10.0),110000).finish(130000,2.0)
        val newer=draft().record(0,1,mapOf("weight" to 45.0,"reps" to 8.0),140000).finish(160000,2.0)
        assertEquals(40.0,WorkoutDomain.previous(listOf(older,newer),"barbell-bench-press",0)!!.values.getValue("weight"),0.0)
        assertEquals(45.0,WorkoutDomain.previous(listOf(older,newer),"barbell-bench-press",1)!!.values.getValue("weight"),0.0)
        assertNull(WorkoutDomain.previous(listOf(older,newer),"treadmill-running",0))
    }
    @Test fun exerciseSearchAndExtraSet(){
        val e=WorkoutDomain.Exercise("barbell-bench-press","Barbell Bench Press","strength",listOf("barbell","bench"),listOf("chest"),listOf("triceps"),listOf("weight","reps"),"bilateral","compound",listOf("Bench Press"),listOf("Press"),emptyList())
        assertTrue(e.search("bench press","triceps","barbell"));assertFalse(e.search("bench","quads",null));assertFalse(e.search("bench",null,"bodyweight"))
        val active=draft().extraSet(0)
        assertEquals(4,active.plan.moves[0].sets);assertEquals(3,plan.moves[0].sets)
        assertEquals("workout/media/barbell-bench-press.webp",e.webp)
    }
    @Test fun catalogIdsAndMetricsAreStable(){
        val identifier="barbell-bench-press"
        assertTrue(WorkoutDomain.validId(identifier));assertFalse(WorkoutDomain.validId("../private"))
        assertFalse(WorkoutDomain.validName(""));assertFalse(WorkoutDomain.validName("A\nB"))
        assertEquals(plan,WorkoutDomain.Routine.from(JSONObject(plan.toJson().toString())))
    }
    @Test fun exerciseElapsedAndRestAreIndependentManualStopwatches(){
        val started=draft()
        val recorded=started.record(0,0,mapOf("weight" to 45.0,"reps" to 10.0),105000)
        assertFalse(recorded.exerciseTiming.resting())
        assertEquals(10000L,recorded.exerciseTiming.elapsed(0,110000))
        assertEquals(0L,recorded.exerciseTiming.restElapsed(0,110000))
        val resting=recorded.toggleExerciseRest(110000)
        val edit=resting.record(0,0,mapOf("weight" to 45.0,"reps" to 9.0),115000)
        assertTrue(edit.exerciseTiming.resting())
        assertEquals(16000L,edit.exerciseTiming.elapsed(0,116000))
        assertEquals(6000L,edit.exerciseTiming.restElapsed(0,116000))
        val stopped=edit.toggleExerciseRest(120000)
        assertFalse(stopped.exerciseTiming.resting())
        assertEquals(25000L,stopped.exerciseTiming.elapsed(0,125000))
        assertEquals(10000L,stopped.exerciseTiming.restElapsed(0,125000))
        assertEquals(stopped.exerciseTiming,stopped.unrecord(0,0).exerciseTiming)
        assertEquals(stopped.exerciseTiming,stopped.extraSet(0).exerciseTiming)
    }
    @Test fun exerciseSwitchBanksTimeStopsRestAndResumesPriorMove(){
        val first=draft().toggleExerciseRest(110000)
        val second=first.activateExercise(1,130000)
        assertEquals(1,second.exerciseTiming.activeIndex)
        assertFalse(second.exerciseTiming.resting())
        assertEquals(30000L,second.exerciseTiming.elapsed(0,135000))
        assertEquals(20000L,second.exerciseTiming.restElapsed(0,135000))
        assertEquals(5000L,second.exerciseTiming.elapsed(1,135000))
        assertEquals(0L,second.exerciseTiming.restElapsed(1,135000))
        val secondRest=second.toggleExerciseRest(135000)
        assertEquals(secondRest,secondRest.activateExercise(1,138000))
        val restored=WorkoutDomain.Draft.from(JSONObject(secondRest.toJson().toString()))
        assertTrue(restored.exerciseTiming.resting())
        assertEquals(5000L,restored.exerciseTiming.restElapsed(1,140000))
        val back=restored.activateExercise(0,140000)
        assertFalse(back.exerciseTiming.resting())
        assertEquals(10000L,back.exerciseTiming.elapsed(1,145000))
        assertEquals(5000L,back.exerciseTiming.restElapsed(1,145000))
        assertEquals(35000L,back.exerciseTiming.elapsed(0,145000))
        assertEquals(20000L,back.exerciseTiming.restElapsed(0,145000))
        assertEquals(back,WorkoutDomain.Draft.from(JSONObject(back.toJson().toString())))
    }
    @Test fun workoutTimingSurvivesDemoTimestampAndFinishStopsRest(){
        val active=draft().record(0,0,mapOf("weight" to 45.0,"reps" to 10.0),105000).toggleExerciseRest(110000)
        // A Demo session timestamp is a logical date, separate from the actual wall-clock now.
        val completed=active.finish(10,2.5,125000)
        assertEquals(100000L,completed.startedMs);assertEquals(2.5,completed.minutes,0.0)
        assertEquals(25000L,completed.exerciseElapsedMs.getValue(0))
        assertEquals(15000L,completed.exerciseRestMs.getValue(0))
        assertEquals(completed,WorkoutDomain.Session.from(JSONObject(completed.toJson().toString())))
        assertTrue(runCatching{completed.copy(exerciseRestMs=mapOf(0 to 25001L))}.isFailure)
        val adjusted=active.exerciseTiming
        assertEquals(0L,adjusted.elapsed(0,90000))
        assertEquals(0L,adjusted.restElapsed(0,90000))
    }
    @Test fun oldDraftAndSessionJsonDoNotInventElapsedOrRest(){
        val active=draft().record(0,0,mapOf("weight" to 45.0,"reps" to 10.0),105000)
        val old=active.toJson().apply{remove("exerciseTiming");put("rest",WorkoutDomain.Rest.start(90,105000).toJson())}
        val legacy=WorkoutDomain.Draft.from(old)
        assertEquals(active.entries,legacy.entries)
        assertEquals(100000L,legacy.startedMs)
        assertFalse(legacy.exerciseTiming.resting())
        assertEquals(0L,legacy.exerciseTiming.elapsed(0,190000))
        assertEquals(0L,legacy.exerciseTiming.restElapsed(0,190000))
        val migrated=legacy.activateExercise(1,200000)
        assertEquals(0L,migrated.exerciseTiming.elapsed(0,205000))
        assertEquals(5000L,migrated.exerciseTiming.elapsed(1,205000))
        assertEquals(0L,migrated.exerciseTiming.restElapsed(1,205000))
        val previous=active.finish(120000,1.0)
        val oldSession=previous.toJson().apply{remove("exerciseElapsedMs");remove("exerciseRestMs")}
        val restored=WorkoutDomain.Session.from(oldSession)
        assertEquals(previous.entries,restored.entries);assertEquals(previous.minutes,restored.minutes,0.0)
        assertTrue(restored.exerciseElapsedMs.isEmpty());assertTrue(restored.exerciseRestMs.isEmpty())
    }
    @Test fun activeEstimateExcludesLegacyRestPresetAndNewPlansHaveNone(){
        val noPreset=plan.copy(moves=plan.moves.map{it.copy(restSeconds=0)})
        val longPreset=plan.copy(moves=plan.moves.map{it.copy(restSeconds=3600)})
        assertEquals(12,noPreset.estimatedMinutes)
        assertEquals(noPreset.estimatedMinutes,longPreset.estimatedMinutes)
        val e=WorkoutDomain.Exercise("barbell-bench-press","Barbell Bench Press","strength",listOf("barbell"),listOf("chest"),emptyList(),listOf("weight","reps"),"bilateral","compound",emptyList(),emptyList(),emptyList())
        assertEquals(0,e.plan().restSeconds)
    }
    @Test fun deletingDraftSetReindexesOnlyFollowingSetsAndPreservesSnapshots(){
        val active=draft().record(0,0,mapOf("weight" to 40.0,"reps" to 10.0),105000)
            .record(0,1,mapOf("weight" to 45.0,"reps" to 8.0),110000)
            .record(0,2,mapOf("weight" to 50.0,"reps" to 6.0),115000)
            .record(1,0,mapOf("distance" to 1.0,"duration" to 600.0),120000)
            .toggleExerciseRest(125000)
        val immutable=active.finish(130000,2.0)
        val updated=active.deleteSet(0,1)
        assertEquals(3,updated.plan.totalSets);assertEquals(3,updated.entries.size)
        assertEquals(40.0,updated.entries.single{it.moveIndex==0&&it.setIndex==0}.values.getValue("weight"),0.0)
        assertEquals(50.0,updated.entries.single{it.moveIndex==0&&it.setIndex==1}.values.getValue("weight"),0.0)
        assertEquals(600.0,updated.entries.single{it.moveIndex==1&&it.setIndex==0}.values.getValue("duration"),0.0)
        assertEquals(active.exerciseTiming,updated.exerciseTiming)
        assertEquals(4,immutable.entries.size);assertEquals(4,immutable.plan.totalSets)
        assertEquals(45.0,immutable.entries.single{it.moveIndex==0&&it.setIndex==1}.values.getValue("weight"),0.0)
        assertEquals(updated,WorkoutDomain.Draft.from(JSONObject(updated.toJson().toString())))
        assertTrue(runCatching{updated.deleteSet(1,0)}.isFailure)
        assertTrue(runCatching{updated.deleteSet(0,2)}.isFailure)
    }
    @Test fun deleteUnloggedSetShiftsLaterActualSetWithoutCreatingOrRemovingActualValues(){
        val active=draft().record(0,2,mapOf("weight" to 45.0,"reps" to 8.0),105000)
        val first=active.deleteSet(0,0)
        assertEquals(2,first.plan.moves[0].sets);assertEquals(1,first.entries.size)
        assertEquals(1,first.entries.single().setIndex)
        assertEquals(active.entries.single().values,first.entries.single().values)
        val last=first.deleteSet(0,0)
        assertEquals(1,last.plan.moves[0].sets);assertEquals(0,last.entries.single().setIndex)
        assertTrue(runCatching{last.deleteSet(0,0)}.isFailure)
    }
    @Test fun exercisePauseStopsRestAtExactBoundaryAndResumesWithoutRestartingRest(){
        val started=draft().toggleExerciseRest(110000)
        val paused=started.toggleExercisePause(120000)
        assertTrue(paused.exerciseTiming.paused());assertTrue(paused.exerciseTiming.initialized())
        assertFalse(paused.exerciseTiming.resting())
        assertEquals(20000L,paused.exerciseTiming.elapsed(0,150000))
        assertEquals(10000L,paused.exerciseTiming.restElapsed(0,150000))
        assertEquals(20000L,paused.reviewedDurationMs(150000))
        assertTrue(runCatching{paused.toggleExerciseRest(150000)}.isFailure)
        val recorded=paused.record(0,0,mapOf("weight" to 45.0,"reps" to 10.0),145000)
        assertEquals(paused.exerciseTiming,recorded.exerciseTiming)
        assertEquals(recorded.exerciseTiming,recorded.unrecord(0,0).exerciseTiming)
        assertEquals(recorded.exerciseTiming,recorded.extraSet(0).exerciseTiming)
        assertEquals(recorded.exerciseTiming,recorded.deleteSet(0,1).exerciseTiming)
        val resumed=recorded.toggleExercisePause(150000)
        assertFalse(resumed.exerciseTiming.paused());assertFalse(resumed.exerciseTiming.resting())
        assertEquals(25000L,resumed.exerciseTiming.elapsed(0,155000))
        assertEquals(10000L,resumed.exerciseTiming.restElapsed(0,155000))
        val restAgain=resumed.toggleExerciseRest(155000)
        assertEquals(30000L,restAgain.exerciseTiming.elapsed(0,160000))
        assertEquals(15000L,restAgain.exerciseTiming.restElapsed(0,160000))
    }
    @Test fun pausedMovementSwitchReturnRestartAndTotalExclusionAreIndependent(){
        val first=draft().toggleExercisePause(110000)
        val second=first.activateExercise(1,130000)
        assertEquals(setOf(0),second.exerciseTiming.pausedIndices)
        assertFalse(second.exerciseTiming.paused())
        assertEquals(10000L,second.exerciseTiming.elapsed(0,135000))
        assertEquals(5000L,second.exerciseTiming.elapsed(1,135000))
        val returned=second.activateExercise(0,140000)
        assertTrue(returned.exerciseTiming.paused());assertFalse(returned.exerciseTiming.resting())
        assertEquals(returned,returned.activateExercise(0,145000))
        val restored=WorkoutDomain.Draft.from(JSONObject(returned.toJson().toString()))
        assertEquals(returned,restored);assertTrue(restored.exerciseTiming.paused())
        assertEquals(10000L,restored.exerciseTiming.elapsed(0,150000))
        assertEquals(10000L,restored.exerciseTiming.elapsed(1,150000))
        assertEquals(30000L,restored.exerciseTiming.totalExcludedPause(150000))
        val resumed=restored.toggleExercisePause(150000)
        assertEquals(15000L,resumed.exerciseTiming.elapsed(0,155000))
        assertEquals(10000L,resumed.exerciseTiming.elapsed(1,155000))
        assertEquals(25000L,resumed.reviewedDurationMs(155000))
    }
    @Test fun finishingWhilePausedPreservesActualTimingAndReviewedDuration(){
        val paused=draft().record(0,0,mapOf("weight" to 45.0,"reps" to 10.0),105000)
            .toggleExerciseRest(110000).toggleExercisePause(120000)
        val complete=paused.finish(10,0.5,150000)
        assertEquals(20000L,complete.exerciseElapsedMs.getValue(0))
        assertEquals(10000L,complete.exerciseRestMs.getValue(0))
        assertEquals(setOf(0),complete.exercisePausedIndices)
        assertEquals(30000L,complete.excludedPauseMs)
        assertEquals(0.5,complete.minutes,0.0)
        assertEquals(complete,WorkoutDomain.Session.from(JSONObject(complete.toJson().toString())))
        val old=complete.toJson().apply{remove("exercisePausedIndices");remove("excludedPauseMs")}
        val oldSession=WorkoutDomain.Session.from(old)
        assertTrue(oldSession.exercisePausedIndices.isEmpty());assertEquals(0L,oldSession.excludedPauseMs)
        assertFalse(oldSession.toJson().has("exercisePausedIndices"));assertFalse(oldSession.toJson().has("excludedPauseMs"))
        assertEquals(complete.exerciseElapsedMs,oldSession.exerciseElapsedMs)
    }
    @Test fun prePauseDraftMigrationDoesNotFabricateOrDiscardElapsed(){
        val old=draft().toggleExerciseRest(110000).toJson()
        old.getJSONObject("exerciseTiming").apply{remove("pausedIndices");remove("pauseStartedMs");remove("excludedPauseMs")}
        val restored=WorkoutDomain.Draft.from(old)
        assertFalse(restored.exerciseTiming.paused());assertTrue(restored.exerciseTiming.resting())
        assertEquals(30000L,restored.exerciseTiming.elapsed(0,130000))
        assertEquals(20000L,restored.exerciseTiming.restElapsed(0,130000))
        assertEquals(30000L,restored.reviewedDurationMs(130000))
        val legacy=WorkoutDomain.Draft.from(old.apply{remove("exerciseTiming")})
        assertFalse(legacy.exerciseTiming.initialized())
        val migrated=legacy.activateExercise(0,130000)
        assertEquals(5000L,migrated.exerciseTiming.elapsed(0,135000))
        assertEquals(35000L,migrated.reviewedDurationMs(135000))
        val paused=migrated.toggleExercisePause(135000)
        assertEquals(35000L,paused.reviewedDurationMs(145000))
        assertEquals(0L,paused.exerciseTiming.totalExcludedPause(134000))
    }
    @Test fun navigationOnlyOffersExistingNeighborsForFirstMiddleLastAndSingle(){
        val three=plan.copy(moves=plan.moves+plan.moves.first())
        val first=WorkoutDomain.Draft(WorkoutDomain.uuid(),three,100000,date)
        assertEquals(WorkoutDomain.ExerciseNavigation(null,1),first.navigation())
        val middle=first.activateExercise(1,110000)
        assertEquals(WorkoutDomain.ExerciseNavigation(0,2),middle.navigation())
        val last=middle.activateExercise(2,120000)
        assertEquals(WorkoutDomain.ExerciseNavigation(1,null),last.navigation())
        val single=WorkoutDomain.Draft(WorkoutDomain.uuid(),plan.copy(moves=listOf(plan.moves.first())),100000,date)
        assertEquals(WorkoutDomain.ExerciseNavigation(null,null),single.navigation())
    }
    @Test fun historyDurationShowsActualRoundedSecondsWithoutChangingStoredMinutes(){
        assertEquals("1:03",WorkoutDomain.durationText(1.043))
        assertEquals("17:00",WorkoutDomain.durationText(17.0))
        assertEquals("1:01:03",WorkoutDomain.durationText(61.05))
        assertEquals("0:02",WorkoutDomain.durationText(0.025))
        assertEquals("1:00:00",WorkoutDomain.durationText(59.9996))
        assertTrue(runCatching{WorkoutDomain.durationText(Double.NaN)}.isFailure)
        val saved=draft().record(0,0,mapOf("weight" to 45.0,"reps" to 10.0),110000).finish(120000,1.043)
        assertEquals(1.043,saved.minutes,0.0)
    }
}
