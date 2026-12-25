package com.fittrack.healthbridge
import org.junit.Assert.*
import org.junit.Test
class InlineScaleCompletionGateTest {
    private val wait=InlineScaleCompletionGate.Decision.WAIT
    private val full=InlineScaleCompletionGate.Decision.FULL
    private val weightOnly=InlineScaleCompletionGate.Decision.WEIGHT_ONLY
    @Test fun syntheticStable72Point5WithoutAdcSavesWeightOnlyAfterGrace(){
        val gate=InlineScaleCompletionGate()
        for(i in 0..19){assertEquals(wait,gate.observe(72.5,1,0,i*500L));assertTrue(gate.canDisplay)}
        assertEquals(weightOnly,gate.observe(72.5,1,0,10000L))
        gate.markSaved();assertEquals(wait,gate.observe(72.5,255,450,10500L));assertFalse(gate.canDisplay)
    }
    @Test fun syntheticCompletedCompositionWinsBeforeWeightGrace(){
        val gate=InlineScaleCompletionGate()
        assertEquals(wait,gate.observe(72.5,0,0,0L))
        assertEquals(wait,gate.observe(72.5,1,0,1000L))
        assertEquals(wait,gate.observe(72.5,255,450,2000L))
        assertEquals(full,gate.observe(72.5,255,450,2500L))
        gate.markSaved();assertEquals(wait,gate.observe(72.5,255,450,3000L))
    }
    @Test fun completionBroadcastOnlyCannotDisplayOrSave(){
        val gate=InlineScaleCompletionGate()
        repeat(30){assertEquals(wait,gate.observe(72.5,255,450,it*600L));assertFalse(gate.canDisplay)}
    }
    @Test fun noStableCandidateCannotSave(){
        val gate=InlineScaleCompletionGate()
        repeat(40){assertEquals(wait,gate.observe(if(it%2==0)72.0 else 72.5,1,0,it*500L))}
    }
    @Test fun changingOrEmptyLoadResetsGrace(){
        val gate=InlineScaleCompletionGate()
        repeat(20){assertEquals(wait,gate.observe(72.5,1,0,it*500L))}
        gate.resetLoad();assertFalse(gate.canDisplay)
        assertEquals(wait,gate.observe(72.5,255,450,10000L))
        assertEquals(wait,gate.observe(72.5,1,0,10500L))
        assertEquals(wait,gate.observe(0.0,1,0,11000L))
        assertFalse(gate.canDisplay)
    }
    @Test fun droppedPacketsAndRestartCannotReusePreviousActivePhase(){
        val gate=InlineScaleCompletionGate()
        gate.observe(72.5,1,0,0L);gate.observe(72.5,1,0,500L)
        repeat(25){assertEquals(wait,gate.observe(72.5,255,450,5000L+it*500L))}
        val restarted=InlineScaleCompletionGate()
        repeat(25){assertEquals(wait,restarted.observe(72.5,255,450,it*500L))}
    }
    @Test fun duplicateAndBackdatedPacketsDoNotCount(){
        val gate=InlineScaleCompletionGate()
        gate.observe(72.5,1,0,0L)
        repeat(20){assertEquals(wait,gate.observe(72.5,1,0,0L))}
        assertEquals(wait,gate.observe(72.5,1,0,2000L));assertEquals(wait,gate.observe(72.5,1,0,1999L))
    }
    @Test fun silenceFinalizesOnlyHardwareStableRepeatedFreshEvidence(){
        val gate=InlineScaleCompletionGate()
        gate.observe(72.5,1,0,0L);gate.observe(72.5,1,0,1000L);gate.observe(72.5,1,0,2000L,true)
        assertFalse(gate.mayFinalizeSilent(2500L));assertTrue(gate.mayFinalizeSilent(6000L));assertFalse(gate.mayFinalizeSilent(8000L))
        gate.resetLoad();assertFalse(gate.mayFinalizeSilent(6000L))
        val noStable=InlineScaleCompletionGate()
        noStable.observe(72.5,1,0,0L);noStable.observe(72.5,1,0,1000L);noStable.observe(72.5,1,0,2000L)
        assertFalse(noStable.mayFinalizeSilent(6000L))
    }
    @Test fun adjacentFinalWeightAdjustmentNeedsFreshSettledRepeats(){
        val gate=InlineScaleCompletionGate()
        assertEquals(wait,gate.observe(72.3,0,0,0L))
        assertEquals(wait,gate.observe(72.3,1,0,500L))
        assertEquals(wait,gate.observe(72.5,255,450,1000L))
        assertTrue(gate.canDisplay)
        assertEquals(wait,gate.observe(72.5,255,450,1500L))
        assertEquals(wait,gate.observe(72.5,255,450,2000L))
        assertEquals(full,gate.observe(72.5,255,450,3000L))
    }
    @Test fun unrelatedOrDiscontinuousFinalValuesCannotReuseActiveEvidence(){
        val unrelated=InlineScaleCompletionGate()
        unrelated.observe(72.3,1,0,0L)
        repeat(20){assertEquals(wait,unrelated.observe(72.9,255,450,500L+it*500L));assertFalse(unrelated.canDisplay)}
        val gap=InlineScaleCompletionGate()
        gap.observe(72.3,1,0,0L)
        repeat(20){assertEquals(wait,gap.observe(72.5,255,450,3001L+it*500L));assertFalse(gap.canDisplay)}
        val unloaded=InlineScaleCompletionGate()
        unloaded.observe(72.3,1,0,0L);unloaded.resetLoad()
        repeat(20){assertEquals(wait,unloaded.observe(72.5,255,450,500L+it*500L));assertFalse(unloaded.canDisplay)}
        val chained=InlineScaleCompletionGate()
        chained.observe(72.3,1,0,0L)
        assertEquals(wait,chained.observe(72.5,255,450,500L));assertTrue(chained.canDisplay)
        repeat(20){assertEquals(wait,chained.observe(72.7,255,450,1000L+it*500L));assertFalse(chained.canDisplay)}
    }
    @Test fun staleQueuedDecodedPacketCannotReachGate(){
        val start=1_000_000_000L
        val packet=2_000_000_000L
        assertTrue(isFreshInlineScalePacket(packet,start,0L,packet+3_000_000_000L))
        assertFalse(isFreshInlineScalePacket(packet,start,0L,packet+3_000_000_001L))
        assertFalse(isFreshInlineScalePacket(start-1L,start,0L,packet))
        assertFalse(isFreshInlineScalePacket(packet,start,packet,packet))
        assertFalse(isFreshInlineScalePacket(packet,start,0L,packet-1L))
        assertFalse(isFreshInlineScalePacket(packet,0L,0L,packet))
    }
    @Test fun syntheticWeightOnlyLineRoundTripsWithoutInventedComposition(){
        val entry=ScaleHistory.parse("2025-01-23 08:00:00 | 72.50 kg").single()
        assertEquals(setOf("Weight"),entry.metrics.keys);assertEquals(72.5,entry.metrics.getValue("Weight"),0.0)
    }
}
