package com.fittrack.healthbridge

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StepSourcesTest {
    private val day=JSONObject().put("steps",5000).put("stepsUpdatedAt",10L)
        .put(StepSources.BREAKDOWN,JSONObject().put("com.sec.android.app.shealth",3100).put("android",4000).put("com.xiaomi.wearable",2500))
        .put(StepSources.STAMP,20L)
    @Test fun combinedIsNeverSumAndSelectedIsExact(){
        assertEquals(5000.0,StepSources.value(day,null)!!,0.0)
        assertEquals(3100.0,StepSources.value(day,"com.sec.android.app.shealth")!!,0.0)
        assertEquals(2500.0,StepSources.value(day,"com.xiaomi.wearable")!!,0.0)
        assertNull(StepSources.value(day,"other"));assertEquals(10L,StepSources.timestamp(day,null))
        assertEquals(20L,StepSources.timestamp(day,"android"))
    }
    @Test fun missingSourceCannotSilentlyUseCombinedAndOldHistoryPreserved(){
        val old=JSONObject().put("steps",1500)
        assertEquals(1500.0,StepSources.value(old,null)!!,0.0)
        assertNull(StepSources.value(old,"android"))
        assertNull(StepSources.value(null,null))
        assertEquals(setOf("android","com.sec.android.app.shealth","com.xiaomi.wearable"),StepSources.origins(JSONObject().put("2026-01-01",old).put("2026-01-02",day)))
    }
    @Test fun invalidCountsIgnoredButGenuineZeroPreserved(){
        val row=JSONObject().put(StepSources.BREAKDOWN,JSONObject().put("negative",-1).put("fractional",3.1).put("zero",0).put("invalid","oops"))
        assertEquals(mapOf("zero" to 0.0),StepSources.breakdown(row))
        assertEquals("Samsung Health",StepSources.label("com.sec.android.app.shealth"))
        assertEquals("Mi Fitness",StepSources.label("com.xiaomi.wearable"))
        assertEquals("Phone step counter",StepSources.label("com.android.healthconnect.phone.synthetic"))
        assertEquals("Phone step counter",StepSources.label("com.android.healthconnect.phone"))
        assertNull(StepSources.label("com.android.healthconnect.phonewriter"))
    }
}
