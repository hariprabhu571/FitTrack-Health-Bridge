package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class AnatomyReferenceMeshTest {
    @Test fun packedReferenceContainsActualColoredTriangleGeometry(){
        val mesh=AnatomyReferenceMesh.build()
        val color=mesh.atlasColors!!
        assertEquals(117972,mesh.vertexCount)
        assertEquals(mesh.vertexCount*3,color.size)
        assertTrue(color.all{it.isFinite()&&it in 0f..1f})
        assertTrue((0 until mesh.vertexCount).map{Triple(color[it*3],color[it*3+1],color[it*3+2])}.toSet().size>100)
        val points=mesh.vertices
        val regions=mutableSetOf<Int>()
        for(i in points.indices step 7){
            assertTrue((i..i+6).all{points[it].isFinite()})
            val length=sqrt(points[i+3]*points[i+3]+points[i+4]*points[i+4]+points[i+5]*points[i+5])
            assertTrue(length in .97f..1.03f)
            regions.add(points[i+6].toInt())
        }
        assertEquals(HumanBodyMesh.Region.values().indices.toSet(),regions)
        assertTrue(mesh.clothing.all{it==0f})
        val anchors=HumanBodyMesh.hotspotAnchors(points)
        assertTrue(anchors.keys.containsAll(HumanBodyMesh.Region.values().filter{it.key!=null}))
    }
}
