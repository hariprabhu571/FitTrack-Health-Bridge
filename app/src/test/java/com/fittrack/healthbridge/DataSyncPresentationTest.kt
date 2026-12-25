package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test

class DataSyncPresentationTest {
    @Test fun knownAndInstalledWriterLabelsNeverExposePackageIds(){
        assertEquals("Samsung Health",DataSyncPresentation.friendlyOrigin("com.sec.android.app.shealth"))
        assertEquals("SnapCalorie",DataSyncPresentation.friendlyOrigin("com.snapcalorie.alpha002"))
        assertEquals("Health Connect / phone",DataSyncPresentation.friendlyOrigin("com.android.healthconnect.phone.steps"))
        val unknown="com.pingwang.elink"
        assertEquals("Health Connect app",DataSyncPresentation.friendlyOrigin(unknown))
        assertEquals("Health Connect app",DataSyncPresentation.friendlyOrigin(unknown){unknown})
        assertEquals("Scale companion",DataSyncPresentation.friendlyOrigin(unknown){"Scale companion"})
        assertEquals("Health Connect app",DataSyncPresentation.friendlyOrigin(unknown){"Writer: "+unknown})
        val multiple=DataSyncPresentation.friendlyOrigins("com.sec.android.app.shealth, com.unknown.a, com.unknown.b")
        assertEquals("Samsung Health · 2 Health Connect apps",multiple)
        assertFalse(multiple.contains("com."))
    }
    @Test fun cachedRecordsDoNotTurnPermissionErrorsIntoConnectedStatus(){
        assertEquals("Access needed · cached",DataSyncPresentation.status("permission missing",true,true,false,false).text)
        assertEquals("Unavailable · cached",DataSyncPresentation.status("ok",true,false,false,false).text)
        assertEquals("No matching records · cached",DataSyncPresentation.status("no records",true,true,false,false).text)
        assertEquals("No records",DataSyncPresentation.status("no records",false,true,false,false).text)
        assertEquals("Cached records",DataSyncPresentation.status("",true,true,false,false).text)
        assertEquals("Not checked",DataSyncPresentation.status("",false,true,false,false).text)
        assertEquals("Read issue · cached",DataSyncPresentation.status("read failed (IOException)",true,true,false,false).text)
        assertEquals("Recorded",DataSyncPresentation.status("ok",true,true,false,false).text)
        assertEquals("Read · no cached value",DataSyncPresentation.status("ok",false,true,false,false).text)
        assertEquals("Sample records",DataSyncPresentation.status("permission missing",true,false,false,true).text)
    }
}
