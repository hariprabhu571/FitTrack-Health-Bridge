package com.fittrack.healthbridge

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Offline user-imported FTAB sculpt (v1–v4; no bundled proprietary geometry). The application does not ship or fetch
 * the proprietary geometry. 3 templates (reference, sample-current, sample-previous)
 * share topology and source-face region/subgroup IDs. Measurements remain solely
 * in TapeHistory; these perimeters describe illustrative geometry, not body scans.
 */
internal class PrivateArtistBody private constructor(
    private val templates:Array<Template>,private val triangles:IntArray,
    private val regionIds:IntArray,private val groups:IntArray,internal val formatVersion:Int,
    private val contourCoverage:ByteArray?,
    private val suppliedWaistGuide:ByteArray?=null,
    private val suppliedDisplayRegions:IntArray?=null
) {
    private data class Template(val baseline:FloatArray,val points:FloatArray,val normals:FloatArray)

    companion object {
        const val MAGIC=0x46544142
        const val FORMAT_VERSION=4
        const val COVERAGE_FORMAT_VERSION=3
        const val CONTOUR_FORMAT_VERSION=2
        const val LEGACY_FORMAT_VERSION=1
        const val BASE_HEIGHT_CM=178f
        const val MAX_COMPRESSED_BYTES=20L*1024*1024
        private const val MAX_VERTICES=200000
        private const val MAX_TRIANGLES=350000
        val tapeKeys=listOf("neck","chest","waist","hip","upper_arm","wrist","thigh","calf")
        val subgroupNames=mapOf(
            HumanBodyMesh.Region.CHEST to listOf("Upper chest","Lower chest","Middle chest"),
            HumanBodyMesh.Region.WAIST to listOf("Upper abs","Lower abs","Obliques"),
            HumanBodyMesh.Region.SHOULDERS to listOf("Front shoulder","Side shoulder","Rear shoulder"),
            HumanBodyMesh.Region.BACK to listOf("Traps","Lats","Lower back"),
            HumanBodyMesh.Region.UPPER_ARM to listOf("Biceps","Triceps"),
            HumanBodyMesh.Region.FOREARM to listOf("Flexors","Extensors"),
            HumanBodyMesh.Region.HIP to listOf("Front hip","Glutes"),
            HumanBodyMesh.Region.THIGH to listOf("Quadriceps","Hamstrings","Adductors"),
            HumanBodyMesh.Region.LOWER_LEG to listOf("Calf","Shin"),
            HumanBodyMesh.Region.HAND to listOf("Palm","Dorsal hand","Fingers"),
            HumanBodyMesh.Region.FOOT to listOf("Forefoot and toes","Heel","Arch and dorsal foot")
        )


        val subgroupPaletteNames=listOf("rose","blue","ochre","teal","violet","sage","copper")
        private val subgroupPalette=arrayOf(
            floatArrayOf(.40f,.57f,.59f), floatArrayOf(.69f,.41f,.38f), floatArrayOf(.40f,.55f,.73f),
            floatArrayOf(.70f,.58f,.32f), floatArrayOf(.32f,.67f,.64f), floatArrayOf(.60f,.46f,.75f),
            floatArrayOf(.50f,.66f,.37f), floatArrayOf(.76f,.47f,.28f)
        )
        private val contourLabels=subgroupNames+mapOf(
            HumanBodyMesh.Region.CHEST to listOf("Upper chest (clavicular)","Lower chest (sternal)","Middle chest (sternal)"),
            HumanBodyMesh.Region.WAIST to listOf("Upper abs","Lower abs","Obliques","Serratus anterior"),
            HumanBodyMesh.Region.SHOULDERS to listOf("Anterior deltoid","Lateral deltoid","Posterior deltoid"),
            HumanBodyMesh.Region.BACK to listOf("Trapezius","Latissimus","Lower back","Scapular / infraspinatus"),
            HumanBodyMesh.Region.UPPER_ARM to listOf("Biceps","Triceps"),
            HumanBodyMesh.Region.FOREARM to listOf("Flexors","Extensors"),
            HumanBodyMesh.Region.HIP to listOf("Anterior hip","Glutes"),
            HumanBodyMesh.Region.THIGH to listOf("Rectus femoris","Biceps femoris / lateral hamstrings","Adductors","Vastus lateralis","Vastus medialis","Medial hamstrings","Sartorius"),
            HumanBodyMesh.Region.LOWER_LEG to listOf("Lateral gastrocnemius","Tibialis anterior","Medial gastrocnemius","Soleus surface","Lateral fibularis"),
            HumanBodyMesh.Region.HAND to listOf("Palm","Dorsal hand","Fingers"),
            HumanBodyMesh.Region.FOOT to listOf("Forefoot and toes","Heel","Arch and dorsal foot")
        )
        private fun labelsFor(version:Int)=if(version==LEGACY_FORMAT_VERSION)subgroupNames else contourLabels

        /** Gzip big-endian signed positions/normals, indexed triangle topology. */
        fun read(stream:InputStream):PrivateArtistBody {
            DataInputStream(GZIPInputStream(stream).buffered()).use{input->
                require(input.readInt()==MAGIC){"Unsupported body model"}
                val version=input.readInt()
                require(version in LEGACY_FORMAT_VERSION..FORMAT_VERSION){"Unsupported body model"}
                val count=input.readInt()
                val faces=input.readInt()
                require(count in 3..MAX_VERTICES && faces in 1..MAX_TRIANGLES && input.readInt()==3){"Invalid mesh counts"}
                val templates=Array(3){
                    val baseline=FloatArray(tapeKeys.size){input.readFloat().also{v->
                        require(v.isFinite()&&v in 5f..300f){"Invalid model perimeter"}
                    }}
                    val points=FloatArray(count*3)
                    val normals=FloatArray(count*3)
                    for(i in 0 until count){
                        val p=i*3
                        for(k in 0..2)points[p+k]=input.readShort()/30000f
                        require(abs(points[p])<=1.05f&&abs(points[p+1])<=1.05f&&abs(points[p+2])<=1.05f){"Invalid model position"}
                        for(k in 0..2)normals[p+k]=input.readByte()/127f
                        val len=length(normals[p],normals[p+1],normals[p+2])
                        require(len in .8f..1.2f){"Invalid model normal"}
                        for(k in 0..2)normals[p+k]/=len
                    }
                    Template(baseline,points,normals)
                }
                val tris=IntArray(faces*3)
                val regionIds=IntArray(faces)
                val groups=IntArray(faces)
                for(i in 0 until faces){
                    val offset=i*3
                    for(j in 0..2)tris[offset+j]=input.readInt().also{require(it in 0 until count){"Invalid mesh index"}}
                    require(tris[offset]!=tris[offset+1]&&tris[offset]!=tris[offset+2]&&tris[offset+1]!=tris[offset+2]){"Degenerate mesh face"}
                    val region=HumanBodyMesh.Region.values().getOrNull(input.readUnsignedByte())
                        ?:throw IllegalArgumentException("Unknown mesh region")
                    regionIds[i]=region.ordinal
                    groups[i]=input.readUnsignedByte().also{
                        require(it in 0..(labelsFor(version)[region]?.size?:0)){"Unknown muscle subgroup"}
                    }
                }
                // v3 appends authored mesh-space contour coverage. Preserve the
                // original positions, indexed topology, region and muscle IDs;
                // one unsigned byte per source vertex cannot expand the mesh.
                val coverage=if(version>=COVERAGE_FORMAT_VERSION)ByteArray(count).also{
                    input.readFully(it);require(it.any{value->value.toInt()!=0}){"Empty contour coverage"}
                }else null
                // v4 retains the original indexed waist guide and existing display-region pick map
                // across privately sculpted template geometry. Source topology/groups remain intact.
                val guide=if(version>=FORMAT_VERSION)ByteArray(count*4).also{input.readFully(it);require(it.indices.any{i->i%4==3&&(it[i].toInt() and 255)>0}){"Empty waist guide"}}else null
                val display=if(version>=FORMAT_VERSION)IntArray(faces){face->
                    input.readUnsignedByte().also{r->
                        val original=regionIds[face]; val hip=HumanBodyMesh.Region.HIP.ordinal;val waist=HumanBodyMesh.Region.WAIST.ordinal
                        require(r==original||(original==hip&&groups[face]==1&&r==waist&&guide!=null&&
                            (0..2).sumOf{k->guide[tris[face*3+k]*4+3].toInt() and 255}>=3*135)){"Invalid display region"}
                    }
                }else null
                require(display==null||display.toSet()==HumanBodyMesh.Region.values().indices.toSet()){"Incomplete display regions"}
                require(input.read()==-1){"Unexpected model contents"}
                require(regionIds.toSet()==HumanBodyMesh.Region.values().indices.toSet()){"Incomplete mesh regions"}
                return PrivateArtistBody(templates,tris,regionIds,groups,version,coverage,guide,display)
            }
        }
        private fun length(x:Float,y:Float,z:Float)=sqrt(x*x+y*y+z*z)
        private fun smooth(lo:Float,hi:Float,v:Float):Float{
            val t=((v-lo)/(hi-lo)).coerceIn(0f,1f)
            return t*t*(3f-2f*t)
        }
        private fun mix(a:Float,b:Float,t:Float)=a+(b-a)*t
    }

    fun subgroupLabels(region:HumanBodyMesh.Region)=if(region==HumanBodyMesh.Region.WAIST)
        listOf("Upper abs (rectus)","Lower abs (rectus)","Obliques") else labelsFor(formatVersion)[region]

    // Keep the existing user-owned sculpt and all its vertex/triangle data.
    // Continuous tint depends on the immutable reference coordinates, not
    // screen position or the currently fitted body shape.
    private val waistGuide by lazy { suppliedWaistGuide ?: PrivateWaistSurfaceStyle.indexed(templates[0].points) }
    private val waistTints by lazy { PrivateWaistSurfaceStyle.expanded(waistGuide,triangles) }
    private val displayRegions by lazy {
        // The inferior rectus guide extends across a small anterior-hip edge
        // of the old region partition. Align picking and other region tint
        // with the visible educational waist surface without touching geometry.
        suppliedDisplayRegions ?: regionIds.copyOf().apply {
            val hip=HumanBodyMesh.Region.HIP.ordinal
            val waist=HumanBodyMesh.Region.WAIST.ordinal
            for(face in indices){
                if(this[face]!=hip||groups[face]!=1)continue
                var a=0;var z=0f
                for(k in 0..2){val v=triangles[face*3+k];a+=waistGuide[v*4+3].toInt() and 255;z+=templates[0].points[v*3+2]}
                if(a>=3*135&&z>3*.075f)this[face]=waist
            }
        }
    }

    /**
     * One-ring contour smoothing on the immutable indexed artist topology.
     * The RGBA8 tint contains nearest same-region subgroup colors at each
     * expanded face vertex and the fraction of incident faces in that region.
     * The shader still gates tint by exact face region; no color leaks outside
     * a selected muscle region. Cache across measurement morphs.
     */
    private val seamlessTints:ByteArray? by lazy {
        if(formatVersion<CONTOUR_FORMAT_VERSION)null else PrivateMuscleGradientStyle.build(templates[0].points,triangles,displayRegions,groups,waistGuide)
    }

    private val contourTints:ByteArray? by lazy {
        if(formatVersion<CONTOUR_FORMAT_VERSION)null else {
            val count=templates[0].points.size/3
            val offsets=IntArray(count+1)
            for(vertex in triangles)offsets[vertex+1]++
            for(i in 1..count)offsets[i]+=offsets[i-1]
            val next=offsets.copyOf()
            val incident=IntArray(triangles.size)
            for(i in triangles.indices)incident[next[triangles[i]]++]=i/3
            val rgba=ByteArray(triangles.size*4)
            for(i in triangles.indices){
                val v=triangles[i]
                val region=regionIds[i/3]
                var same=0;var red=0f;var green=0f;var blue=0f
                for(j in offsets[v] until offsets[v+1]){
                    val face=incident[j]
                    if(regionIds[face]!=region)continue
                    val color=subgroupPalette[groups[face]]
                    red+=color[0];green+=color[1];blue+=color[2];same++
                }
                val dst=i*4
                val n=same.coerceAtLeast(1)
                rgba[dst]=(red*255f/n+.5f).toInt().coerceIn(0,255).toByte()
                rgba[dst+1]=(green*255f/n+.5f).toInt().coerceIn(0,255).toByte()
                rgba[dst+2]=(blue*255f/n+.5f).toInt().coerceIn(0,255).toByte()
                val coverage=contourCoverage?.get(v)?.toInt()?.and(255)?:255
                rgba[dst+3]=(coverage.toFloat()*same/(offsets[v+1]-offsets[v])+.5f).toInt().coerceIn(0,255).toByte()
            }
            rgba
        }
    }

    /** The original sculpt's actual reference contour, scaled linearly in height. */
    fun referencePerimeters(profile:AdultBodyReference):Map<String,Float> =
        tapeKeys.mapIndexed{i,key->key to templates[0].baseline[i]*profile.heightCm/BASE_HEIGHT_CM}.toMap()

    /** Select an illustrative shape by recorded waist/chest ratio, interpolate
     * equivalent source vertices, then locally fit only entered tape regions.
     * No tape input selects the untouched athletic artist reference. */
    private fun blend(input:HumanBodyMesh.Inputs):Template{
        val waist=input.circumferences["waist"]?.takeIf{it.isFinite()&&it>0f}
        val chest=input.circumferences["chest"]?.takeIf{it.isFinite()&&it>0f}
        if(waist==null||chest==null)return templates[0]
        val targetRatio=waist/chest
        fun ratio(t:Template)=t.baseline[2]/t.baseline[1]
        val ordered=templates.sortedBy{ratio(it)}
        if(targetRatio<=ratio(ordered.first()))return ordered.first()
        if(targetRatio>=ratio(ordered.last()))return ordered.last()
        val hi=ordered.indexOfFirst{targetRatio<=ratio(it)}
        val a=ordered[hi-1];val b=ordered[hi]
        val fraction=((targetRatio-ratio(a))/(ratio(b)-ratio(a))).coerceIn(0f,1f)
        if(fraction<1e-5f)return a
        if(fraction>1f-1e-5f)return b
        return Template(FloatArray(tapeKeys.size){mix(a.baseline[it],b.baseline[it],fraction)},
            FloatArray(a.points.size){mix(a.points[it],b.points[it],fraction)},
            FloatArray(a.normals.size){mix(a.normals[it],b.normals[it],fraction)})
    }

    fun build(input:HumanBodyMesh.Inputs):HumanBodyMesh.Mesh{
        val selected=if(input.referenceForm)templates[0] else blend(input)
        val height=input.heightCm.takeIf{it.isFinite()&&it in 80f..250f}?:BASE_HEIGHT_CM
        val factors=FloatArray(tapeKeys.size){i->
            val target=input.circumferences[tapeKeys[i]]
            if(target!=null&&target.isFinite()&&target>0f)
                (target/(selected.baseline[i]*height/BASE_HEIGHT_CM)).coerceIn(.65f,1.45f)-1f else 0f
        }
        val needsFit=factors.any{abs(it)>1e-5f}
        val points=if(needsFit)fitLocal(selected.points,factors)else selected.points
        // Preserve artist normals on exact templates. On interpolated/fitted geometry
        // recalculate smooth world-space normals from the actual changed surface.
        val normals=if(!needsFit&&templates.any{it===selected})selected.normals
            else recomputeNormals(points,selected.normals)
        val out=FloatArray(triangles.size*7)
        val subgroup=FloatArray(triangles.size)
        for(i in triangles.indices){
            val src=triangles[i]*3;val dst=i*7;val face=i/3
            for(j in 0..2){out[dst+j]=points[src+j];out[dst+3+j]=normals[src+j]}
            out[dst+6]=displayRegions[face].toFloat()
            subgroup[i]=groups[face].toFloat()
        }
        // The approved educational sculpt uses its original simplified groin
        // surface; the built-in fallback keeps its own existing trunks.
        return HumanBodyMesh.Mesh(out,FloatArray(triangles.size),subgroups=subgroup,sculptTints=contourTints,waistTints=waistTints,seamlessTints=seamlessTints)
    }

    private fun fitLocal(base:FloatArray,factors:FloatArray):FloatArray{
        val out=base.copyOf()
        val upperArmAxisNorm=length(.37f,.93f,.10f)
        val wristAxisNorm=length(.32f,.90f,.29f)
        for(i in base.indices step 3){
            val x=base[i];val y=base[i+1];val z=base[i+2]
            val u=abs(x);val sign=if(x<0f)-1f else 1f
            // Blend independently around the calibrated source sculpt cross-section
            // planes and centers. Taper each band to zero before neighboring
            // tape planes; keep head, joints and opposite limbs continuous.
            val armMask=smooth(.185f,.237f,u)*smooth(-.10f,.02f,y)
            val trunkMask=1f-armMask
            var dx=0f;var dy=0f;var dz=0f
            fun trunkBand(index:Int,cy:Float,cz:Float,width:Float,mask:Float){
                val w=factors[index]*(1f-smooth(0f,width,abs(y-cy)))*mask
                dx+=x*w;dz+=(z-cz)*w
            }
            trunkBand(0,.690f,-.007f,.065f,1f-smooth(.085f,.120f,u))
            trunkBand(1,.385f,-.017f,.163f,trunkMask)
            trunkBand(2,.220f,.020f,.163f,trunkMask)
            trunkBand(3,-.040f,.012f,.138f,trunkMask)
            fun legBand(index:Int,cy:Float,cx:Float,cz:Float,widthAbove:Float,widthBelow:Float){
                val width=if(y>cy)widthAbove else widthBelow
                val w=factors[index]*(1f-smooth(0f,width,abs(y-cy)))*
                    (1f-armMask)*smooth(.005f,.045f,u)
                dx+=(x-sign*cx)*w;dz+=(z-cz)*w
            }
            legBand(6,-.180f,.100f,.017f,.138f,.220f)
            legBand(7,-.550f,.124f,-.074f,.200f,.200f)
            fun armBand(index:Int,cx:Float,cy:Float,cz:Float,ax:Float,ay:Float,az:Float,width:Float){
                val px=x-sign*cx;val py=y-cy;val pz=z-cz
                val vx=sign*ax;val along=px*vx+py*ay+pz*az
                val w=factors[index]*(1f-smooth(0f,width,abs(along)))*armMask
                // Only scale the radial component normal to the arm axis.
                dx+=(px-along*vx)*w;dy+=(py-along*ay)*w;dz+=(pz-along*az)*w
            }
            armBand(4,.270f,.320f,-.060f,.37f/upperArmAxisNorm,-.93f/upperArmAxisNorm,.10f/upperArmAxisNorm,.16f)
            armBand(5,.374f,.062f,-.003f,.32f/wristAxisNorm,-.90f/wristAxisNorm,.29f/wristAxisNorm,.075f)
            out[i]=x+dx;out[i+1]=y+dy;out[i+2]=z+dz
        }
        return out
    }

    private fun recomputeNormals(points:FloatArray,fallback:FloatArray):FloatArray{
        val normals=FloatArray(points.size)
        for(i in triangles.indices step 3){
            val a=triangles[i]*3;val b=triangles[i+1]*3;val c=triangles[i+2]*3
            val bx=points[b]-points[a];val by=points[b+1]-points[a+1];val bz=points[b+2]-points[a+2]
            val cx=points[c]-points[a];val cy=points[c+1]-points[a+1];val cz=points[c+2]-points[a+2]
            val nx=by*cz-bz*cy;val ny=bz*cx-bx*cz;val nz=bx*cy-by*cx
            for(k in i..i+2){
                val p=triangles[k]*3
                normals[p]+=nx;normals[p+1]+=ny;normals[p+2]+=nz
            }
        }
        for(i in normals.indices step 3){
            var len=length(normals[i],normals[i+1],normals[i+2])
            if(len<1e-10f){
                for(k in 0..2)normals[i+k]=fallback[i+k]
                len=length(normals[i],normals[i+1],normals[i+2])
            }
            if(len<1e-10f){normals[i]=0f;normals[i+1]=0f;normals[i+2]=1f}
            else for(k in 0..2)normals[i+k]/=len
        }
        return normals
    }
}

