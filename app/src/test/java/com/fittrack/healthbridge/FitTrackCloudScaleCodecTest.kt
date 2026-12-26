package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
class FitTrackCloudScaleCodecTest{
    @Test fun recognizedMeasurementProjectionPreservesEveryTypedMetric(){
        val raw="2025-12-25 06:31:00 | 89.60 kg | BMI 27.8 | Fat 27.1% | Muscle 41.1% | Water 53.9% | Protein 16.9% | Bone 3.1 kg | BMR 1720 | Visceral 11 | Subcutaneous 23.4% | Body age 28"
        val normalized=requireNotNull(FitTrackCloudScaleCodec.canonical(raw))
        assertEquals(ScaleHistory.parse(raw),ScaleHistory.parse(normalized))
        assertEquals(normalized,FitTrackCloudScaleCodec.canonical(normalized))
        assertTrue(normalized.contains("89.6 kg"));assertEquals(11,ScaleHistory.parse(normalized).single().metrics.size)
    }
    @Test fun importedUnexpectedFieldsNeverLeaveDevice(){
        val raw="2025-12-25 06:31:00 | 89.60 kg | unknown imported note SECRET123 | Fat 27.1%"
        val normalized=requireNotNull(FitTrackCloudScaleCodec.canonical(raw))
        assertFalse(normalized.contains("SECRET123"));assertEquals("2025-12-25 06:31:00 | 89.6 kg | Fat 27.1%",normalized)
        assertNull(FitTrackCloudScaleCodec.canonical("2025-12-25 tokenABC | 89.60 kg"))
        assertNull(FitTrackCloudScaleCodec.canonical("2025-12-25 06:31:00 | unknown"))
    }
    @Test fun displaySettingsAcceptOnlyKnownPortableEnums(){
        assertTrue(FitTrackCloudDisplaySettings.accepts("date_display","dmy"))
        assertTrue(FitTrackCloudDisplaySettings.accepts("time_display","24"))
        assertTrue(FitTrackCloudDisplaySettings.accepts("weight_display","lb"))
        assertFalse(FitTrackCloudDisplaySettings.accepts("date_display","secret"))
        assertFalse(FitTrackCloudDisplaySettings.accepts("theme_mode","dark"))
        assertFalse(FitTrackCloudDisplaySettings.accepts("reminder_Workout","18:30"))
        assertFalse(FitTrackCloudDisplaySettings.accepts("access_token","anything"))
    }
    @Test fun legacyNumericFormattingProjectsSameIdentity(){
        assertEquals(FitTrackCloudScaleCodec.canonical("2025-12-25 06:31 | 89.600 kg | BMR 1720.0"),
            FitTrackCloudScaleCodec.canonical("2025-12-25 06:31 | BMR 1720 | 89.6 kg"))
    }
}
