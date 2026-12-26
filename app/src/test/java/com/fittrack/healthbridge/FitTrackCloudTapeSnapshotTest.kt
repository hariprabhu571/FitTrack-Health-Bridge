package com.fittrack.healthbridge

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FitTrackCloudTapeSnapshotTest {
    @Test fun snapshotKeepsTypedMeasurementsAndExactTimestamp(){
        val snapshot=TapeSnapshot(1766650860123L,linkedMapOf("waist" to 78.3f,"chest" to 104.25f))
        val json=cloudTapeSnapshotJson(snapshot)
        assertEquals(snapshot.timestamp,json.getLong("time"))
        val values=json.getJSONObject("values")
        assertEquals(snapshot.values.keys,values.keys().asSequence().toSet())
        snapshot.values.forEach{(key,value)->
            assertTrue(values.get(key) is Number)
            assertEquals(value.toDouble(),values.getDouble(key),0.0)
        }
        // The existing preference format rounds back to exactly the original Float.
        val roundTrip=JSONObject(json.toString()).getJSONObject("values")
        snapshot.values.forEach{(key,value)->assertEquals(value,roundTrip.getDouble(key).toFloat(),0f)}
        assertFalse(values.has("hip"))
    }
    @Test fun emptyLegacySnapshotKeepsTimestampWithoutInventingMeasurements(){
        val json=cloudTapeSnapshotJson(TapeSnapshot(42L,emptyMap()))
        assertEquals(42L,json.getLong("time"))
        assertEquals(0,json.getJSONObject("values").length())
    }
}
