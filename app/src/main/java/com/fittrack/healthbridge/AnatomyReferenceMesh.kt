package com.fittrack.healthbridge

import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/** Static adult male anatomical illustration from pinned human-muscle-rig 1.1.1
 * (CC BY 4.0; adapted from BodyParts3D). Not a personalized muscle scan. */
internal object AnatomyReferenceMesh {
    private const val VERTICES=117972
    private val reference by lazy {
        DataInputStream(GZIPInputStream(requireNotNull(AnatomyReferenceMesh::class.java.getResourceAsStream("/fittrack/muscle-atlas.ftz"))).buffered()).use { input ->
            require(input.readInt()==0x46544d41&&input.readInt()==1)
            val count=input.readInt()
            require(count==VERTICES&&count%3==0)
            val vertices=FloatArray(count*7)
            val colors=FloatArray(count*3)
            repeat(count){i->
                val offset=i*7
                for(axis in 0..2)vertices[offset+axis]=input.readShort()/30000f
                for(axis in 0..2)vertices[offset+3+axis]=input.readByte()/127f
                val region=input.readUnsignedByte()
                require(region in HumanBodyMesh.Region.values().indices)
                vertices[offset+6]=region.toFloat()
                for(axis in 0..2)colors[i*3+axis]=input.readUnsignedByte()/255f
            }
            require(input.read()==-1)
            HumanBodyMesh.Mesh(vertices,FloatArray(count),colors)
        }
    }
    fun build():HumanBodyMesh.Mesh=reference
}
