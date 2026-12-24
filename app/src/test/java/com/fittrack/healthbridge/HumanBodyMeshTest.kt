package com.fittrack.healthbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class HumanBodyMeshTest {
    @Test fun missingAndInvalidCircumferencesLeaveReferenceShapeUnchanged() {
        val inputs=HumanBodyMesh.Inputs(circumferences=mapOf("waist" to Float.NaN,"wrist" to -4f))
        assertEquals(1f, inputs.factor(HumanBodyMesh.Region.WAIST),0f)
        assertEquals(1f, inputs.factor(HumanBodyMesh.Region.WRIST),0f)
        assertEquals(1f, inputs.factor(HumanBodyMesh.Region.CHEST),0f)
    }

    @Test fun circumferenceDeformationIsHeightAwareAndBounded() {
        val region=HumanBodyMesh.Region.WRIST
        assertEquals(1f,HumanBodyMesh.Inputs(173f,mapOf("wrist" to 17f)).factor(region),.001f)
        assertEquals(1.45f,HumanBodyMesh.Inputs(173f,mapOf("wrist" to 100f)).factor(region),.001f)
        assertEquals(.65f,HumanBodyMesh.Inputs(173f,mapOf("wrist" to 3f)).factor(region),.001f)
        assertTrue(HumanBodyMesh.Inputs(160f,mapOf("wrist" to 17f)).factor(region)>1f)
    }

    @Test fun generatedMeshHasRealDepthFinitePositionsAndNormalizedNormals() {
        val mesh=HumanBodyMesh.build(HumanBodyMesh.Inputs())
        assertTrue(mesh.vertexCount>1_500)
        assertEquals(0,mesh.vertexCount%3)
        var positiveDepth=false; var negativeDepth=false; var head=false; var foot=false
        val v=mesh.vertices
        for(i in v.indices step 7) {
            for(j in i..i+6) assertTrue(v[j].isFinite())
            if(v[i+2]>.08f) positiveDepth=true
            if(v[i+2]<-.08f) negativeDepth=true
            if(v[i+1]>.85f) head=true
            if(v[i+1]<-.85f) foot=true
            val norm=sqrt(v[i+3]*v[i+3]+v[i+4]*v[i+4]+v[i+5]*v[i+5])
            assertTrue(norm in .95f..1.05f)
            assertTrue(v[i+6].toInt() in HumanBodyMesh.Region.values().indices)
        }
        assertTrue(positiveDepth && negativeDepth && head && foot)
    }

    @Test fun largerWaistAndWristChangeActualMeshGeometry() {
        val base=HumanBodyMesh.build(HumanBodyMesh.Inputs())
        val changed=HumanBodyMesh.build(HumanBodyMesh.Inputs(circumferences=mapOf("waist" to 112f,"wrist" to 23f)))
        fun outer(mesh: HumanBodyMesh.Mesh, region: HumanBodyMesh.Region, low: Float, high: Float): Float {
            var maximum=0f
            val v=mesh.vertices
            for(i in v.indices step 7) {
                if(v[i+6].toInt()==region.ordinal && v[i+1] in low..high)
                    maximum=maxOf(maximum,abs(v[i]))
            }
            return maximum
        }
        val waist=HumanBodyMesh.Region.WAIST
        val wrist=HumanBodyMesh.Region.WRIST
        assertTrue(outer(changed,waist,.255f,.29f)>outer(base,waist,.255f,.29f)+.025f)
        assertTrue(outer(changed,wrist,-.125f,-.055f)>outer(base,wrist,-.125f,-.055f)+.004f)
    }
}
