package com.fittrack.healthbridge

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class PrivateArtistBodyTest {
    private fun fixture(invalidRegion:Boolean=false, trailing:Boolean=false,version:Int=1,invalidGroup:Boolean=false,invalidDisplay:Boolean=false,emptyGuide:Boolean=false):ByteArray {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(PrivateArtistBody.MAGIC);out.writeInt(version)
            out.writeInt(42);out.writeInt(if(version>=2)16 else 14);out.writeInt(3)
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
                out.writeByte(if(region==3)2 else if(region==9&&version>=2)if(invalidGroup)8 else 7 else 0)
            }
            if(version>=2){
                // Shared synthetic topology gives a same-region subgroup seam
                // and a region boundary at the same three vertices.
                repeat(3){out.writeInt(27+it)};out.writeByte(9);out.writeByte(6)
                repeat(3){out.writeInt(27+it)};out.writeByte(10);out.writeByte(1)
            }
            if(version>=3)repeat(42){vertex->out.writeByte(if(vertex==27)0 else if(vertex==28)128 else 255)}
            if(version>=4){
                repeat(42){vertex->out.writeByte(186);out.writeByte(117);out.writeByte(122);out.writeByte(if(emptyGuide)0 else if(vertex in 9..11)255 else 0)}
                repeat(14){out.writeByte(if(invalidDisplay&&it==0)2 else it)}
                out.writeByte(9);out.writeByte(10)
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

    @Test fun versionTwoContoursPreserveIdsAndSmoothBoundaries() {
        val old=read()
        assertEquals(1,old.formatVersion)
        assertNull(old.build(HumanBodyMesh.Inputs()).sculptTints)
        val model=read(fixture(version=2))
        assertEquals(2,model.formatVersion)
        assertEquals(7,model.subgroupLabels(HumanBodyMesh.Region.THIGH)?.size)
        val mesh=model.build(HumanBodyMesh.Inputs(178f))
        assertEquals(48,mesh.vertexCount)
        val tint=requireNotNull(mesh.sculptTints)
        assertEquals(mesh.vertexCount*4,tint.size)
        assertEquals(7f,mesh.subgroups!![27],0f)
        assertEquals(6f,mesh.subgroups!![42],0f)
        assertEquals(170,tint[27*4+3].toInt() and 255)
        assertEquals(85,tint[45*4+3].toInt() and 255)
        assertTrue(runCatching{read(fixture(version=2,invalidGroup=true))}.isFailure)
        val fitted=model.build(HumanBodyMesh.Inputs(165f,mapOf("waist" to 78f),referenceForm=true))
        assertArrayEquals(tint,fitted.sculptTints!!)
        assertTrue(fitted.vertices.all{it.isFinite()})
    }

    @Test fun versionThreeCoverageRetainsTopologyAndRespectsBoundaries(){
        val v2=read(fixture(version=2)).build(HumanBodyMesh.Inputs())
        val model=read(fixture(version=3))
        assertEquals(3,model.formatVersion)
        val v3=model.build(HumanBodyMesh.Inputs())
        assertArrayEquals(v2.vertices,v3.vertices,0f)
        assertArrayEquals(v2.subgroups!!,v3.subgroups!!,0f)
        val tint=requireNotNull(v3.sculptTints)
        assertEquals(0,tint[27*4+3].toInt() and 255)
        assertEquals(85,tint[28*4+3].toInt() and 255)
        assertEquals(43,tint[46*4+3].toInt() and 255)
        assertTrue(runCatching{read(fixture(version=3,trailing=true))}.isFailure)
        val fitted=model.build(HumanBodyMesh.Inputs(165f,mapOf("waist" to 78f)))
        assertArrayEquals(tint,fitted.sculptTints!!)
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
    @Test fun continuousWaistGuideFollowsSurfaceAndThreeColorLegend(){
        val neutralTop=PrivateWaistSurfaceStyle.rgba(.04f,.445f,.138f)
        val superiorRectus=PrivateWaistSurfaceStyle.rgba(.04f,.392f,.138f)
        val upper=PrivateWaistSurfaceStyle.rgba(.04f,.275f,.145f)
        val lower=PrivateWaistSurfaceStyle.rgba(.04f,.075f,.135f)
        val oblique=PrivateWaistSurfaceStyle.rgba(.14f,.245f,.07f)
        val back=PrivateWaistSurfaceStyle.rgba(.04f,.25f,-.1f)
        val serratus=PrivateWaistSurfaceStyle.rgba(.16f,.42f,.06f)
        val lowerSerratus=PrivateWaistSurfaceStyle.rgba(.15f,.34f,.08f)
        val sideOblique=PrivateWaistSurfaceStyle.rgba(.164f,.24f,.005f)
        assertTrue(neutralTop[3]<.02f&&back[3]<.02f&&serratus[3]<.02f&&lowerSerratus[3]<.02f)
        assertTrue(sideOblique[3]>.65f&&sideOblique[0]>sideOblique[1]&&sideOblique[1]>sideOblique[2])
        assertTrue(upper[3]>.65f&&upper[0]>upper[2])
        assertTrue(superiorRectus[3]>.65f&&superiorRectus[0]>superiorRectus[2])
        assertTrue(lower[3]>.65f&&lower[2]>lower[0])
        assertTrue(oblique[3]>.65f&&oblique[0]>oblique[1]&&oblique[1]>oblique[2])
        // Midline and observed transverse groove stay translucent, not a hard gap.
        assertTrue(PrivateWaistSurfaceStyle.rgba(0f,.27f,.145f)[3]>.5f)
        assertTrue(PrivateWaistSurfaceStyle.rgba(.04f,.291f,.145f)[3]>.5f)
        val points=floatArrayOf(.04f,.275f,.145f,.04f,.075f,.135f,.14f,.245f,.07f)
        val samples=PrivateWaistSurfaceStyle.indexed(points)
        val repeated=PrivateWaistSurfaceStyle.expanded(samples,intArrayOf(0,1,2,2,0,1))
        assertArrayEquals(repeated.copyOfRange(0,4),repeated.copyOfRange(16,20))
        val artist=read(fixture(version=3))
        val mesh=artist.build(HumanBodyMesh.Inputs())
        assertEquals(listOf("Upper abs (rectus)","Lower abs (rectus)","Obliques"),artist.subgroupLabels(HumanBodyMesh.Region.WAIST))
        assertEquals(mesh.vertexCount*4,requireNotNull(mesh.waistTints).size)
        assertArrayEquals(mesh.waistTints!!,artist.build(HumanBodyMesh.Inputs(165f,mapOf("waist" to 78f))).waistTints!!)
    }
    @Test fun versionFourPreservesGuideAndExplicitPickMapAndRejectsCorruption(){
        val v3=read(fixture(version=3)).build(HumanBodyMesh.Inputs())
        val model=read(fixture(version=4));assertEquals(4,model.formatVersion)
        val mesh=model.build(HumanBodyMesh.Inputs())
        assertArrayEquals(v3.vertices,mesh.vertices,0f)
        assertArrayEquals(v3.subgroups!!,mesh.subgroups!!,0f)
        val guide=requireNotNull(mesh.waistTints);assertEquals(186,guide[9*4].toInt() and 255)
        val gradient=requireNotNull(mesh.seamlessTints);assertEquals(mesh.vertexCount*4,gradient.size)
        assertArrayEquals(gradient,model.build(HumanBodyMesh.Inputs(165f,mapOf("waist" to 93f),referenceForm=true)).seamlessTints!!)
        assertTrue(runCatching{read(fixture(version=4,invalidDisplay=true))}.isFailure)
        assertTrue(runCatching{read(fixture(version=4,emptyGuide=true))}.isFailure)
        assertTrue(runCatching{read(fixture(version=4,trailing=true))}.isFailure)
        assertNull(read().build(HumanBodyMesh.Inputs()).seamlessTints)
    }

    @Test fun selectedSubgroupsBlendWithoutGrayGapAtSharedInteriorEdge(){
        // Closed neighborhood around a selected 4x4 grid; outer shared edge is
        // another region. The internal subgroup join is NOT a neutral boundary.
        val size=7; val points=FloatArray(size*size*3)
        for(y in 0 until size)for(x in 0 until size){val i=(y*size+x)*3;points[i]=x*.015f;points[i+1]=y*.015f}
        val indices=ArrayList<Int>();val regions=ArrayList<Int>();val groups=ArrayList<Int>()
        val chest=HumanBodyMesh.Region.CHEST.ordinal;val arm=HumanBodyMesh.Region.UPPER_ARM.ordinal
        for(y in 0 until size-1)for(x in 0 until size-1){
            val a=y*size+x;val b=a+1;val c=a+size;val d=c+1
            indices.addAll(listOf(a,b,d,a,d,c));val r=if(x in 1..4&&y in 1..4)chest else arm
            val g=if(r==chest&&x>=3)2 else 1;repeat(2){regions.add(r);groups.add(g)}
        }
        val t=PrivateMuscleGradientStyle.build(points,indices.toIntArray(),regions.toIntArray(),groups.toIntArray(),ByteArray(size*size*4))
        fun selectedCorner(x:Int,y:Int):Int=indices.indices.first{indices[it]==y*size+x&&regions[it/3]==chest}
        val seam=selectedCorner(3,3)*4;val edge=selectedCorner(1,3)*4;val inner=selectedCorner(2,3)*4
        assertEquals(255,t[seam+3].toInt() and 255);assertEquals(0,t[edge+3].toInt() and 255);assertEquals(255,t[inner+3].toInt() and 255)
        val red=t[seam].toInt() and 255;val blue=t[seam+2].toInt() and 255
        assertTrue(red in 105..175);assertTrue(blue in 100..185)
        assertArrayEquals(t,PrivateMuscleGradientStyle.build(points,indices.toIntArray(),regions.toIntArray(),groups.toIntArray(),ByteArray(size*size*4)))
    }

}

