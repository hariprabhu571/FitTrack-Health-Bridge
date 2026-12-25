package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class BleScanLifetimeTest {
    @Test fun queuedSaveCannotRunAfterDestruction() {
        val state = BleScanLifetime()
        var saves = 0
        val queuedSave = { if (state.acceptsCallback(false, false)) saves++ }

        assertTrue(state.start())
        queuedSave()
        assertEquals(1, saves)
        assertTrue(state.destroy())
        queuedSave()
        assertEquals(1, saves)
        assertFalse(state.start())
        assertFalse(state.destroy())
    }

    @Test fun finishingActivityRejectsLateCallbackBeforeDestroy() {
        val state = BleScanLifetime()
        assertTrue(state.start())
        assertTrue(state.acceptsCallback(false, false))
        assertFalse(state.acceptsCallback(true, false))
        assertFalse(state.acceptsCallback(false, true))
        assertTrue(state.destroy())
    }

    @Test fun normalStopAllowsASeparateScanButDropsLateCallbacks() {
        val state = BleScanLifetime()
        assertFalse(state.acceptsCallback(false, false))
        assertTrue(state.start())
        assertFalse(state.start())
        assertTrue(state.stop())
        assertFalse(state.acceptsCallback(false, false))
        assertFalse(state.stop())
        assertTrue(state.start())
        assertTrue(state.acceptsCallback(false, false))
    }
}
