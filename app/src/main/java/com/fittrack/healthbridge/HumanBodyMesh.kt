package com.fittrack.healthbridge

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Posed CC0 MakeHuman surface. See docs/BODY_ASSET.md for provenance. */
object HumanBodyMesh {
    enum class Region(val label: String, val key: String?, val referenceCm: Float) {
        HEAD("Head", null, 0f),
        NECK("Neck", "neck", 37f),
        CHEST("Chest", "chest", 96f),
        WAIST("Waist", "waist", 82f),
        HIP("Hip", "hip", 96f),
        UPPER_ARM("Upper arm", "upper_arm", 31f),
        FOREARM("Forearm", null, 0f),
        WRIST("Wrist", "wrist", 17f),
        HAND("Hand", null, 0f),
        THIGH("Thigh", "thigh", 55f),
        LOWER_LEG("Calf", "calf", 37f),
        FOOT("Foot", null, 0f),
        // Private artist packs append IDs; the existing CC0 shapes/atlas retain
        // their original 0..11 mapping and all tape keys stay exactly the same.
        SHOULDERS("Shoulders", null, 0f),
        BACK("Back", null, 0f)
    }

    /** Interleaved x/y/z, smooth normal x/y/z, and anatomical region id. */
    data class Mesh(val vertices: FloatArray, val clothing: FloatArray,val atlasColors:FloatArray?=null,
                    val subgroups:FloatArray?=null, val sculptTints:ByteArray?=null, val waistTints:ByteArray?=null,
        val seamlessTints:ByteArray?=null) {
        init {
            require(vertices.size % 7 == 0 && clothing.size == vertices.size / 7 &&
                (atlasColors==null||atlasColors.size==vertices.size/7*3) &&
                (subgroups==null||subgroups.size==vertices.size/7) &&
                (sculptTints==null||sculptTints.size==vertices.size/7*4) &&
                (waistTints==null||waistTints.size==vertices.size/7*4) &&
                (seamlessTints==null||seamlessTints.size==vertices.size/7*4))
        }
        val vertexCount: Int get() = vertices.size / 7
    }

    data class Inputs(val heightCm: Float = 173f, val circumferences: Map<String, Float> = emptyMap(), val referenceForm:Boolean=false) {
        fun factor(region: Region): Float {
            val key = region.key ?: return 1f
            val entered = circumferences[key] ?: return 1f
            if (!entered.isFinite() || entered <= 0f) return 1f
            val height = heightCm.takeIf { it.isFinite() && it in 80f..250f } ?: 173f
            return (entered / (region.referenceCm * height / 173f)).coerceIn(.65f, 1.45f)
        }
    }


    private class Surface(val points:FloatArray,val triangles:IntArray)
    private val base by lazy {
        java.io.DataInputStream(requireNotNull(HumanBodyMesh::class.java.getResourceAsStream("/fittrack/body.ft")).buffered()).use { stream ->
            val count=stream.readInt()
            val faces=stream.readInt()
            require(count==13380 && faces==13378)
            val points=FloatArray(count*3){stream.readShort()/30000f}
            val triangles=IntArray(faces*6)
            for(i in triangles.indices step 6){
                val a=stream.readUnsignedShort()
                val b=stream.readUnsignedShort()
                val c=stream.readUnsignedShort()
                val d=stream.readUnsignedShort()
                triangles[i]=a;triangles[i+1]=b;triangles[i+2]=c
                triangles[i+3]=a;triangles[i+4]=c;triangles[i+5]=d
            }
            Surface(points,triangles)
        }
    }
    private fun smooth(lo:Float,hi:Float,x:Float):Float{
        val u=((x-lo)/(hi-lo)).coerceIn(0f,1f)
        return u*u*(3-2*u)
    }
    private fun region(x:Float,y:Float):Region=when{
        y>.71f->Region.HEAD
        y>.608f && abs(x)<.103f->Region.NECK
        abs(x)>.216f && y>.25f->Region.UPPER_ARM
        abs(x)>.241f && y>.045f->Region.FOREARM
        abs(x)>.25f && y>-.13f->Region.WRIST
        abs(x)>.25f && y>-.23f->Region.HAND
        y>.375f->Region.CHEST
        y>.129f->Region.WAIST
        y>-.055f->Region.HIP
        y>-.43f->Region.THIGH
        y>-.815f->Region.LOWER_LEG
        else->Region.FOOT
    }

    /** Reference-coordinate coverage, kept independent from deformation and selected region. */
    internal fun shortsMask(x:Float,y:Float):Float {
        // Cover pelvis/upper thigh fully, with a short soft edge above knees and waist.
        // Exclude the distal arms and hands that lie next to the upper legs.
        val core=smooth(-.335f,-.310f,y)*(1f-smooth(.158f,.183f,y))
        return core * (1f-smooth(.223f,.253f,abs(x)))
    }

    /**
     * Hit-tests the exact displayed orthographic mesh using its MVP snapshot.
     * The nearest visible triangle wins on overlapping front/back or limb surfaces.
     */
    internal fun pickRegion(vertices:FloatArray,matrix:FloatArray,x:Float,y:Float,width:Int,height:Int):Region? {
        if(width<=0 || height<=0 || matrix.size!=16 || vertices.size%21!=0)return null
        if(x !in 0f..width.toFloat() || y !in 0f..height.toFloat())return null
        val px=2f*x/width-1f; val py=1f-2f*y/height
        fun component(index:Int,row:Int)=matrix[row]*vertices[index]+matrix[row+4]*vertices[index+1]+
            matrix[row+8]*vertices[index+2]+matrix[row+12]
        var depth=Float.POSITIVE_INFINITY
        var hit=-1
        for(i in vertices.indices step 21) {
            val ax=component(i,0); val ay=component(i,1)
            val bx=component(i+7,0); val by=component(i+7,1)
            val cx=component(i+14,0); val cy=component(i+14,1)
            if(px<minOf(ax,bx,cx) || px>maxOf(ax,bx,cx) || py<minOf(ay,by,cy) || py>maxOf(ay,by,cy))continue
            val denom=(by-cy)*(ax-cx)+(cx-bx)*(ay-cy)
            if(abs(denom)<1e-10f)continue
            val u=((by-cy)*(px-cx)+(cx-bx)*(py-cy))/denom
            val v=((cy-ay)*(px-cx)+(ax-cx)*(py-cy))/denom
            val w=1f-u-v
            if(u<0f || v<0f || w<0f)continue
            val z=u*component(i,2)+v*component(i+7,2)+w*component(i+14,2)
            if(z in -1f..1f && z<depth){depth=z;hit=vertices[i+6].toInt()}
        }
        return Region.values().getOrNull(hit)
    }

    /** Landmark anchors derive from deformed reference mesh vertices, not
     * fabricated numerical composition readings or fixed screen coordinates. */
    internal fun hotspotAnchors(vertices:FloatArray,includeUnmeasured:Boolean=false):Map<Region,FloatArray>{
        if(vertices.size%7!=0)return emptyMap()
        val regions=Region.values()
        val sums=mutableMapOf<Region,FloatArray>()
        val bilateral=setOf(Region.UPPER_ARM,Region.WRIST,Region.THIGH,Region.LOWER_LEG,
            Region.SHOULDERS,Region.FOREARM,Region.HAND,Region.FOOT)
        for(i in vertices.indices step 7){
            val region=regions.getOrNull(vertices[i+6].toInt())?:continue
            if(region.key==null&&!includeUnmeasured)continue
            val x=vertices[i];val y=vertices[i+1];val z=vertices[i+2]
            if(!x.isFinite()||!y.isFinite()||!z.isFinite())continue
            // Bilateral limbs get one valid side, not an artificial central point.
            if(region in bilateral&&x<0f)continue
            val sum=sums.getOrPut(region){FloatArray(4)}
            sum[0]+=x;sum[1]+=y;sum[2]+=z;sum[3]+=1f
        }
        return sums.mapValues{(_,sum)->floatArrayOf(sum[0]/sum[3],sum[1]/sum[3],sum[2]/sum[3],1f)}
    }

    fun build(input:Inputs):Mesh {
        val surface=base
        val p=surface.points.copyOf()
        val tri=surface.triangles
        val normals=FloatArray(p.size)
        val factors=Region.values().associateWith{input.factor(it)-1f}
        for(i in p.indices step 3){
            val x=p[i];val u=abs(x);val y=p[i+1]
            val side=if(x<0)-1f else 1f
            fun band(r:Region,center:Float,width:Float)=factors.getValue(r)*(1-smooth(0f,width,abs(y-center)))
            val arm=smooth(.197f,.241f,u)*smooth(-.26f,-.18f,y)
            val leg=1-smooth(-.17f,.033f,y)
            val trunk=band(Region.CHEST,.476f,.195f)+band(Region.WAIST,.251f,.209f)+
                band(Region.HIP,.025f,.196f)+band(Region.NECK,.656f,.085f)
            val limb=band(Region.UPPER_ARM,.412f,.20f)+band(Region.WRIST,-.04f,.165f)
            val lower=band(Region.THIGH,-.196f,.226f)+band(Region.LOWER_LEG,-.566f,.207f)
            val axis=.315f-.15f*y
            val legAxis=.116f+.027f*abs(y)
            val torsoScale=(1-arm)*(1-leg)*trunk
            p[i]=x+side*(u*torsoScale*.78f+arm*(u-axis)*limb+
                (1-arm)*leg*(u-legAxis)*lower*.78f+arm*.06f*max(0f,trunk))
            p[i+2]+=(p[i+2]-.014f)*(torsoScale+arm*limb+(1-arm)*leg*lower)
        }
        // Recompute area-weighted normals on the shared topology after each deformation.
        for(i in tri.indices step 3){
            val a=tri[i]*3;val b=tri[i+1]*3;val c=tri[i+2]*3
            val bx=p[b]-p[a];val by=p[b+1]-p[a+1];val bz=p[b+2]-p[a+2]
            val cx=p[c]-p[a];val cy=p[c+1]-p[a+1];val cz=p[c+2]-p[a+2]
            for(k in i..i+2){
                val j=tri[k]*3
                normals[j]+=by*cz-bz*cy;normals[j+1]+=bz*cx-bx*cz;normals[j+2]+=bx*cy-by*cx
            }
        }
        for(i in normals.indices step 3){
            val x=normals[i];val y=normals[i+1];val z=normals[i+2]
            val length=sqrt(x*x+y*y+z*z)
            if(length<1e-10f){normals[i+2]=1f;continue}
            for(j in i..i+2)normals[j]/=length
        }
        val out=FloatArray(tri.size*7)
        val clothing=FloatArray(tri.size)
        val reference=surface.points
        for(i in tri.indices step 3){
            val a=tri[i]*3;val b=tri[i+1]*3;val c=tri[i+2]*3
            // A triangle belongs to the same anatomical region in every morph.
            // Classify on the immutable reference surface, not the shifted vertices.
            val id=region((reference[a]+reference[b]+reference[c])/3,
                (reference[a+1]+reference[b+1]+reference[c+1])/3).ordinal.toFloat()
            for(k in i..i+2){
                val j=tri[k]*3
                for(axis in 0..2){out[k*7+axis]=p[j+axis];out[k*7+3+axis]=normals[j+axis]}
                out[k*7+6]=id
                // Opaque fitted shorts follow the existing anatomical surface through every morph.
                clothing[k]=shortsMask(reference[j],reference[j+1])
            }
        }
        return Mesh(out,clothing)
    }
}
