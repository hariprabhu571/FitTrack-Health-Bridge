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
}
