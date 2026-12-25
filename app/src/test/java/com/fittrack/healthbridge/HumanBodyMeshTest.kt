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
        assertEquals(mesh.vertexCount,mesh.clothing.size)
        assertTrue(mesh.clothing.all { it.isFinite() && it in 0f..1f })
        assertTrue(mesh.clothing.any { it>=.99f })
        assertTrue(mesh.clothing.any { it==0f })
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

    @Test fun extremeMorphsRetainEveryAnatomicalRegionId() {
        val base=HumanBodyMesh.build(HumanBodyMesh.Inputs())
        val regions=HumanBodyMesh.Region.values().filter { it.key!=null }
        for(factor in listOf(.65f,1.45f)) {
            val inputs=regions.associate { requireNotNull(it.key) to it.referenceCm*factor }
            val changed=HumanBodyMesh.build(HumanBodyMesh.Inputs(circumferences=inputs))
            assertEquals(base.vertexCount,changed.vertexCount)
            assertTrue(base.clothing.contentEquals(changed.clothing))
            var changedPosition=false
            for(i in base.vertices.indices step 7) {
                assertEquals(base.vertices[i+6],changed.vertices[i+6],0f)
                if(base.vertices[i]!=changed.vertices[i] || base.vertices[i+2]!=changed.vertices[i+2])
                    changedPosition=true
            }
            assertTrue(changedPosition)
        }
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

    @Test fun fittedTrunksCoverPelvisAndDoNotExtendToHandsOrTorso() {
        assertEquals(1f,HumanBodyMesh.shortsMask(0f,0f),0f)
        assertEquals(1f,HumanBodyMesh.shortsMask(.18f,-.22f),0f)
        assertEquals(1f,HumanBodyMesh.shortsMask(-.18f,-.22f),0f)
        assertEquals(0f,HumanBodyMesh.shortsMask(.31f,-.13f),0f)
        assertEquals(0f,HumanBodyMesh.shortsMask(.1f,.48f),0f)
        assertEquals(0f,HumanBodyMesh.shortsMask(0f,-.56f),0f)
    }

    @Test fun hotspotAnchorsUseSameDeformedMeshAndOneLimbSide(){
        val initial=HumanBodyMesh.build(HumanBodyMesh.Inputs())
        val changed=HumanBodyMesh.build(HumanBodyMesh.Inputs(circumferences=mapOf("waist" to 115f)))
        val a=HumanBodyMesh.hotspotAnchors(initial.vertices)
        val b=HumanBodyMesh.hotspotAnchors(changed.vertices)
        val expected=HumanBodyMesh.Region.values().filter{it.key!=null}.toSet()
        assertEquals(expected,a.keys)
        assertEquals(expected,b.keys)
        assertTrue(a.values.all{it.size==4&&it.all(Float::isFinite)&&it[3]==1f})
        assertTrue(a.getValue(HumanBodyMesh.Region.UPPER_ARM)[0]>0f)
        assertTrue(a.getValue(HumanBodyMesh.Region.THIGH)[0]>0f)
        assertTrue(a.getValue(HumanBodyMesh.Region.CHEST)[1]>a.getValue(HumanBodyMesh.Region.WAIST)[1])
        assertTrue(a.getValue(HumanBodyMesh.Region.WAIST)[1]>a.getValue(HumanBodyMesh.Region.HIP)[1])
    }

    private fun identity()=FloatArray(16).apply { this[0]=1f;this[5]=1f;this[10]=1f;this[15]=1f }

    @Test fun frontmostTriangleWinsAndEmptySpaceDoesNotSelect() {
        fun triangle(z:Float,r:HumanBodyMesh.Region)=floatArrayOf(
            -.6f,-.4f,z,0f,0f,1f,r.ordinal.toFloat(),
            .6f,-.4f,z,0f,0f,1f,r.ordinal.toFloat(),
            0f,.6f,z,0f,0f,1f,r.ordinal.toFloat()
        )
        val vertices=triangle(.3f,HumanBodyMesh.Region.HIP)+triangle(-.2f,HumanBodyMesh.Region.WAIST)
        assertEquals(HumanBodyMesh.Region.WAIST,HumanBodyMesh.pickRegion(vertices,identity(),200f,200f,400,400))
        assertEquals(null,HumanBodyMesh.pickRegion(vertices,identity(),0f,0f,400,400))
        // Zoom and rotation follow the exact rendered matrix rather than an unprojected tap.
        val reverse=identity().apply{this[0]=-1.25f;this[5]=1.25f;this[10]=-1f}
        assertEquals(HumanBodyMesh.Region.HIP,HumanBodyMesh.pickRegion(vertices,reverse,200f,200f,400,400))
    }

    @Test fun renderedReferenceWaistCanBePickedAtCenterAfterRotationAndDeformation() {
        for(input in listOf(HumanBodyMesh.Inputs(),HumanBodyMesh.Inputs(circumferences=mapOf("waist" to 108f)))) {
            val mesh=HumanBodyMesh.build(input)
            val front=identity()
            val back=identity().apply{this[0]=-1f;this[10]=-1f}
            for(matrix in listOf(front,back))
                assertEquals(HumanBodyMesh.Region.WAIST,HumanBodyMesh.pickRegion(mesh.vertices,matrix,200f,150f,400,400))
        }
    }
}
