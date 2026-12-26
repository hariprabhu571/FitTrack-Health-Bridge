package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class PrivateArtistBodyTest {
    private fun fixture(invalidRegion:Boolean=false, trailing:Boolean=false):ByteArray {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(PrivateArtistBody.MAGIC);out.writeInt(1)
            out.writeInt(42);out.writeInt(14);out.writeInt(3)
            repeat(3){ template ->
                floatArrayOf(40f,100f,80f+template*10f,105f,35f,17f,60f,40f).forEach(out::writeFloat)
                repeat(14){region->
                    repeat(3){vertex->
                        out.writeShort(3000+vertex*500)
                        out.writeShort(if(region==0)24000 else if(region==3)6600 else -15000+region*600)
                        out.writeShort(if(vertex==1)3600+template*100 else 3000+template*100)
                        out.writeByte(0);out.writeByte(0);out.writeByte(127)
                    }
                }
            }
            repeat(14){region->
                repeat(3){out.writeInt(region*3+it)}
                out.writeByte(if(invalidRegion&&region==0)99 else region)
                out.writeByte(if(region==3)2 else 0)
            }
            if(trailing)out.writeByte(7)
        }
        return bytes.toByteArray()
    }
    private fun read(bytes:ByteArray=fixture())=PrivateArtistBody.read(ByteArrayInputStream(bytes))

    @Test fun referenceGeometryAndPerimetersOnly() {
        val model=read()
        val mesh=model.build(HumanBodyMesh.Inputs(165f))
        assertEquals(42,mesh.vertexCount)
        assertTrue(mesh.clothing.all{it==0f})
        assertEquals((0..13).toSet(),mesh.vertices.asList().filterIndexed{i,_->i%7==6}.map{it.toInt()}.toSet())
        assertEquals(2f,mesh.subgroups!![9],0f)
        assertEquals(.1f,mesh.vertices[0],.000001f)
        val reference=requireNotNull(AdultBodyReference.from(22,165f))
        assertEquals(80f*165f/178f,model.referencePerimeters(reference).getValue("waist"),.001f)
        assertEquals(PrivateArtistBody.tapeKeys.toSet(),model.referencePerimeters(reference).keys)
        assertEquals(59.895,reference.comparisonKg,.01)
        assertEquals(50.36625,reference.healthyLowerKg,.01)
        assertEquals(68.0625,reference.healthyUpperExclusiveKg,.01)
        assertNull(AdultBodyReference.from(19,165f))
        assertNull(AdultBodyReference.from(22,0f))
        assertNull(AdultBodyReference.from(22,Float.NaN))
    }

    @Test fun localFitMovesWaistNotHead() {
        val model=read()
        val base=model.build(HumanBodyMesh.Inputs(178f))
        val changed=model.build(HumanBodyMesh.Inputs(178f,mapOf("waist" to 96f)))
        assertEquals(base.vertices[0],changed.vertices[0],.000001f)
        assertEquals(base.vertices[1],changed.vertices[1],.000001f)
        assertTrue(changed.vertices[9*7]>base.vertices[9*7])
        assertArrayEquals(base.subgroups!!,changed.subgroups!!,0f)
        assertTrue(changed.vertices.all{it.isFinite()})
        assertEquals(HumanBodyMesh.Region.values().toSet(),HumanBodyMesh.hotspotAnchors(changed.vertices,true).keys)
    }

    @Test fun invalidPackNeverReplacesGoodPack() {
        val dir=Files.createTempDirectory("private-body-test").toFile()
        try {
            val dest=dir.resolve("model.gz")
            val store=PrivateBodyModelStore(dest)
            store.install(ByteArrayInputStream(fixture()))
            val installed=dest.readBytes()
            assertNotNull(PrivateBodyModelStore(dest).load())
            listOf(fixture(invalidRegion=true),fixture(trailing=true),byteArrayOf(1,2,3)).forEach{bad->
                assertTrue(runCatching{store.install(ByteArrayInputStream(bad))}.isFailure)
                assertArrayEquals(installed,dest.readBytes())
                assertNotNull(store.load())
            }
        }finally{dir.deleteRecursively()}
    }
}
