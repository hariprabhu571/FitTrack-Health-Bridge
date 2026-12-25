package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class DemoIsolationTest {
    @Test fun previewStorageCannotAliasPersonalRecords() {
        val stores=listOf("fittrack_appearance","fittrack_local_v3","fittrack_goals","fittrack_body_measurements",
            "hb411_profile","hb411_history","fittrack_sync","fittrack_habits")
        val aliases=stores.map { Demo.file(it,true) }
        assertEquals(stores.size,aliases.toSet().size)
        stores.forEach { key->
            assertEquals(key,Demo.file(key,false))
            assertFalse(key in aliases)
        }
        assertFalse(null in aliases)
    }
    @Test fun systemPreferencesAndModeControlAreNotRedirected() {
        for(name in listOf(null,"android.app.Activity","fittrack_preview_mode")){
            assertEquals(name,Demo.file(name,true))
            assertEquals(name,Demo.file(name,false))
        }
    }
}
