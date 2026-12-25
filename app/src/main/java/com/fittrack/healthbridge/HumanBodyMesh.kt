package com.fittrack.healthbridge

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Original procedural human-form mesh created for FitTrack.
 * Uses a blended implicit surface, marching tetrahedra and gradient normals.
 * No external assets or runtime network access. A generic adult reference form,
 * not a scan, clinical anatomical atlas, or prediction of regional fat.
 */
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
        FOOT("Foot", null, 0f)
    }

    /** Interleaved x/y/z, smooth normal x/y/z, and anatomical region id. */
    data class Mesh(val vertices: FloatArray) {
        val vertexCount: Int get() = vertices.size / 7
    }

    data class Inputs(val heightCm: Float = 173f, val circumferences: Map<String, Float> = emptyMap()) {
        fun factor(region: Region): Float {
            val key = region.key ?: return 1f
            val entered = circumferences[key] ?: return 1f
            if (!entered.isFinite() || entered <= 0f) return 1f
            val height = heightCm.takeIf { it.isFinite() && it in 80f..250f } ?: 173f
            return (entered / (region.referenceCm * height / 173f)).coerceIn(.65f, 1.45f)
        }
    }

    private data class Ring(
        val y: Float, val x: Float, val z: Float, val rx: Float, val rz: Float
    )
    private data class Section(
        val x: Float, val z: Float, val rx: Float, val rz: Float, val limit: Float
    )
    private class Profile(private val rings: List<Ring>, val symmetric: Boolean = false) {
        fun section(y: Float): Section {
            val first = rings.first()
            val last = rings.last()
            val limit = max(first.y - y, y - last.y)
            if (y <= first.y) return Section(first.x, first.z, first.rx, first.rz, limit)
            if (y >= last.y) return Section(last.x, last.z, last.rx, last.rz, limit)
            val i = rings.indexOfFirst { it.y >= y }.coerceAtLeast(1)
            val a = rings[i - 1]; val b = rings[i]
            val t = ((y - a.y) / (b.y - a.y)).coerceIn(0f, 1f)
            val s = t
            fun mix(v: Float, w: Float) = v + (w - v) * s
            return Section(mix(a.x,b.x),mix(a.z,b.z),mix(a.rx,b.rx),mix(a.rz,b.rz),limit)
        }
    }

    private fun profiles(input: Inputs): List<Profile> {
        fun factor(region: Region) = input.factor(region)
        fun ring(y: Float, x: Float, z: Float, rx: Float, rz: Float, f: Float = 1f) =
            Ring(y, x, z, rx * f, rz * f)
        val hip = factor(Region.HIP); val waist = factor(Region.WAIST)
        val chest = factor(Region.CHEST); val neck = factor(Region.NECK)
        val arm = factor(Region.UPPER_ARM); val wrist = factor(Region.WRIST)
        val thigh = factor(Region.THIGH)
        return listOf(
            // Pelvis, abdomen, rib cage and shoulders. Radii follow entered circumferences.
            Profile(listOf(
                ring(-.085f,0f,-.008f,.025f,.035f),
                ring(-.035f,0f,-.018f,.135f,.102f,hip),
                ring(.065f,0f,-.023f,.182f,.115f,hip),
                ring(.145f,0f,-.010f,.168f,.107f,(hip+waist)/2f),
                ring(.25f,0f,.004f,.145f,.098f,waist),
                ring(.34f,0f,.005f,.157f,.103f,(waist*2+chest)/3),
                ring(.435f,0f,.003f,.186f,.116f,chest),
                ring(.53f,0f,0f,.205f,.118f,chest),
                ring(.595f,0f,-.008f,.218f,.102f,(chest+1f)/2f),
                ring(.63f,0f,-.006f,.165f,.085f),
                ring(.674f,0f,0f,.066f,.061f,neck)
            )),
            // Neck and skull, with jaw, cheeks and rounded occiput.
            Profile(listOf(
                ring(.61f,0f,-.012f,.060f,.060f,neck),
                ring(.675f,0f,-.010f,.054f,.052f,neck),
                ring(.715f,0f,-.008f,.052f,.052f,neck),
                ring(.743f,0f,.016f,.049f,.061f),
                ring(.78f,0f,.003f,.075f,.084f),
                ring(.826f,0f,-.004f,.088f,.091f),
                ring(.878f,0f,-.013f,.085f,.085f),
                ring(.917f,0f,-.015f,.061f,.060f),
                ring(.947f,0f,-.015f,.008f,.010f)
            )),
            // Subtle forward nose and paired ears, integrated into the head surface.
            Profile(listOf(
                ring(.790f,0f,.077f,.010f,.010f),
                ring(.807f,0f,.084f,.018f,.014f),
                ring(.827f,0f,.078f,.013f,.017f),
                ring(.843f,0f,.065f,.006f,.006f)
            )),
            Profile(listOf(
                ring(.789f,.071f,-.001f,.009f,.011f),
                ring(.815f,.079f,-.005f,.012f,.018f),
                ring(.844f,.072f,-.006f,.006f,.009f)
            ),true),
            // Shoulder, biceps, elbow, forearm, wrist and rounded palm; both arms.
            Profile(listOf(
                ring(-.251f,.361f,.012f,.009f,.009f),
                ring(-.229f,.364f,.010f,.030f,.017f),
                ring(-.173f,.359f,.007f,.035f,.020f),
                ring(-.117f,.353f,.001f,.027f,.024f,wrist),
                ring(-.055f,.349f,-.005f,.028f,.026f,wrist),
                ring(.025f,.339f,-.008f,.039f,.033f,(wrist+1f)/2f),
                ring(.108f,.326f,-.008f,.047f,.041f),
                ring(.185f,.311f,-.011f,.042f,.042f),
                ring(.236f,.302f,-.010f,.041f,.043f),
                ring(.34f,.280f,-.009f,.055f,.050f,arm),
                ring(.435f,.260f,-.008f,.060f,.057f,arm),
                ring(.520f,.230f,-.011f,.066f,.072f,(arm+1f)/2f),
                ring(.595f,.201f,-.010f,.061f,.058f,(arm+1f)/2f),
                ring(.626f,.174f,-.005f,.023f,.028f)
            ),true),
            // Thumb ridge on each hand.
            Profile(listOf(
                ring(-.199f,.327f,.025f,.005f,.006f),
                ring(-.174f,.328f,.023f,.014f,.016f),
                ring(-.142f,.339f,.015f,.017f,.020f)
            ),true),
            // Hip, thigh, patella, calf, ankle, heel and foot.
            Profile(listOf(
                ring(-.938f,.130f,.053f,.016f,.025f),
                ring(-.920f,.130f,.058f,.047f,.092f),
                ring(-.887f,.130f,.047f,.048f,.100f),
                ring(-.853f,.132f,.021f,.040f,.064f),
                ring(-.813f,.134f,-.006f,.032f,.036f),
                ring(-.720f,.135f,-.018f,.039f,.044f,(factor(Region.LOWER_LEG)+1f)/2f),
                ring(-.618f,.137f,-.024f,.054f,.064f,factor(Region.LOWER_LEG)),
                ring(-.540f,.135f,-.023f,.064f,.075f),
                ring(-.465f,.130f,-.004f,.052f,.060f),
                ring(-.392f,.126f,.013f,.049f,.059f),
                ring(-.325f,.122f,.009f,.062f,.066f,(thigh+1f)/2f),
                ring(-.225f,.114f,-.005f,.079f,.086f,thigh),
                ring(-.115f,.110f,-.015f,.092f,.106f,thigh),
                ring(-.005f,.097f,-.018f,.095f,.107f,(thigh+hip)/2f),
                ring(.085f,.085f,-.018f,.087f,.094f,hip),
                ring(.155f,.073f,-.018f,.048f,.065f,hip)
            ),true)
        )
    }

    private fun smoothMin(a: Float, b: Float, k: Float = .020f): Float {
        val h = max(k - abs(a - b), 0f) / k
        return min(a, b) - h*h*k*.25f
    }

    private fun field(x: Float, y:Float, z: Float, sections: List<Pair<Boolean,Section>>): Float {
        var distance = 10f
        for ((symmetric, section) in sections) {
            if (section.limit > .065f) continue
            val px = (if (symmetric) abs(x) else x) - section.x
            if (abs(px) > section.rx + .065f || abs(z-section.z) > section.rz + .065f) continue
            val qx = px / section.rx
            val qz = (z-section.z) / section.rz
            val radial = (sqrt(qx*qx + qz*qz) - 1f) * min(section.rx,section.rz)
            val d = max(radial, section.limit)
            distance = smoothMin(distance,d)
        }
        if(abs(distance)>.045f) return distance.coerceAtMost(.07f)
        // Smooth compact surface landmarks in the same space as the implicit body.
        val u=abs(x)
        fun relief(cx:Float,cy:Float,w:Float,h:Float,depth:Float){
            val a=(u-cx)/w;val b=(y-cy)/h
            val t=1f-a*a-b*b
            if(t>0f)distance-=depth*t*t
        }
        if(z>.025f){
            relief(.033f,.819f,.028f,.017f,-.010f)
            relief(.035f,.841f,.039f,.014f,.006f)
            relief(.030f,.794f,.032f,.022f,.006f)
            relief(0f,.768f,.024f,.012f,.006f)
            relief(0f,.748f,.035f,.022f,.009f)
            relief(.096f,.585f,.102f,.026f,.009f)
            relief(.090f,.503f,.106f,.083f,.026f)
            relief(0f,.495f,.020f,.118f,-.008f)
            relief(.054f,.381f,.064f,.059f,.010f)
            relief(.052f,.303f,.063f,.058f,.008f)
            relief(.045f,.225f,.068f,.062f,.007f)
            relief(0f,.196f,.015f,.016f,-.008f)
            relief(.235f,.545f,.076f,.104f,.016f)
            relief(.266f,.387f,.059f,.114f,.011f)
            relief(.118f,-.205f,.070f,.190f,.016f)
            relief(.126f,-.398f,.047f,.049f,.009f)
            relief(.122f,-.565f,.023f,.155f,.005f)
        }else if(z<-.025f){
            relief(0f,.365f,.024f,.296f,-.011f)
            relief(.112f,.488f,.082f,.108f,.015f)
            relief(.089f,.032f,.106f,.111f,.028f)
            relief(0f,.042f,.018f,.096f,-.016f)
            relief(.133f,-.574f,.054f,.124f,.012f)
        }
        return distance
    }

    private fun region(x: Float, y: Float): Region {
        val ax = abs(x)
        return when {
            y > .735f -> Region.HEAD
            y > .64f -> Region.NECK
            ax > .235f && y > .24f -> Region.UPPER_ARM
            ax > .285f && y > -.045f -> Region.FOREARM
            ax > .29f && y > -.14f -> Region.WRIST
            ax > .29f && y > -.27f -> Region.HAND
            y > .39f -> Region.CHEST
            y > .19f -> Region.WAIST
            y > -.065f -> Region.HIP
            y > -.40f -> Region.THIGH
            y > -.84f -> Region.LOWER_LEG
            else -> Region.FOOT
        }
    }

    private data class Vertex(val x: Float,val y: Float,val z: Float,val nx: Float,val ny: Float,val nz: Float)
    private class Output {
        private var data = FloatArray(300_000)
        private var size = 0
        fun triangle(a: Vertex,b: Vertex,c: Vertex) {
            if (size + 21 > data.size) data = data.copyOf(data.size * 2)
            val r = region((a.x+b.x+c.x)/3f,(a.y+b.y+c.y)/3f).ordinal.toFloat()
            for (v in arrayOf(a,b,c)) {
                data[size++] = v.x; data[size++] = v.y; data[size++] = v.z
                data[size++] = v.nx; data[size++] = v.ny; data[size++] = v.nz
                data[size++] = r
            }
        }
        fun mesh() = Mesh(data.copyOf(size))
    }

    /** Fixed-resolution mesh; sampling and polygonization operate off the UI thread. */
    fun build(input: Inputs): Mesh {
        val body = profiles(input)
        val step = .011f
        val xmin = -.544f; val ymin = -1.002f; val zmin = -.264f
        val nx = 100; val ny = 183; val nz = 49
        val stride = nx*nz
        fun idx(x: Int,y: Int,z: Int) = y*stride+z*nx+x
        val data = FloatArray(nx*ny*nz)
        for (y in 0 until ny) {
            val sections = body.map { it.symmetric to it.section(ymin+y*step) }
            for (z in 0 until nz) for (x in 0 until nx)
                data[idx(x,y,z)] = field(xmin+x*step,ymin+y*step,zmin+z*step,sections)
        }
        // Separable low-pass filter smooths the interpolated section boundaries.
        val scratch=data.copyOf()
        for(axis in intArrayOf(1,nx,stride)){
            for(i in stride+nx+1 until data.size-stride-nx-1)
                scratch[i]=(data[i-axis]+2f*data[i]+data[i+axis])*.25f
            scratch.copyInto(data)
        }
        fun gradient(i: Int): FloatArray {
            val x = i % nx; val y = i / stride; val z = (i % stride) / nx
            val dx = data[idx(min(nx-1,x+1),y,z)]-data[idx(max(0,x-1),y,z)]
            val dy = data[idx(x,min(ny-1,y+1),z)]-data[idx(x,max(0,y-1),z)]
            val dz = data[idx(x,y,min(nz-1,z+1))]-data[idx(x,y,max(0,z-1))]
            return floatArrayOf(dx,dy,dz)
        }
        fun crossing(i: Int,j: Int): Vertex {
            val vi = data[i]; val vj = data[j]
            val t = (vi/(vi-vj)).coerceIn(0f,1f)
            val x = (i % nx) + ((j % nx)-(i % nx))*t
            val y = (i / stride) + ((j / stride)-(i / stride))*t
            val z = ((i % stride)/nx) + (((j % stride)/nx)-((i % stride)/nx))*t
            val a = gradient(i); val b = gradient(j)
            val dx = a[0]+(b[0]-a[0])*t; val dy = a[1]+(b[1]-a[1])*t; val dz = a[2]+(b[2]-a[2])*t
            val len = sqrt(dx*dx+dy*dy+dz*dz)
            return if (len > 1e-8f) Vertex(xmin+x*step,ymin+y*step,zmin+z*step,dx/len,dy/len,dz/len)
            else Vertex(xmin+x*step,ymin+y*step,zmin+z*step,0f,1f,0f)
        }
        val tetrahedra = arrayOf(intArrayOf(0,5,1,6),intArrayOf(0,1,2,6),intArrayOf(0,2,3,6),
            intArrayOf(0,3,7,6),intArrayOf(0,7,4,6),intArrayOf(0,4,5,6))
        val cube = IntArray(8)
        val inside = IntArray(4); val outside = IntArray(4)
        val output = Output()
        for (y in 0 until ny-1) for (z in 0 until nz-1) for (x in 0 until nx-1) {
            val i = idx(x,y,z)
            cube[0]=i; cube[1]=i+1; cube[2]=i+1+nx; cube[3]=i+nx
            cube[4]=i+stride; cube[5]=i+stride+1; cube[6]=i+stride+1+nx; cube[7]=i+stride+nx
            var count = 0
            for (corner in cube) if (data[corner] < 0f) count++
            if (count == 0 || count == 8) continue
            for (tet in tetrahedra) {
                var ni=0; var no=0
                for (corner in tet) {
                    val v=cube[corner]
                    if (data[v]<0f) inside[ni++]=v else outside[no++]=v
                }
                when (ni) {
                    1 -> output.triangle(crossing(inside[0],outside[0]),crossing(inside[0],outside[1]),crossing(inside[0],outside[2]))
                    3 -> output.triangle(crossing(outside[0],inside[0]),crossing(outside[0],inside[1]),crossing(outside[0],inside[2]))
                    2 -> {
                        val a=crossing(inside[0],outside[0]); val b=crossing(inside[0],outside[1])
                        val c=crossing(inside[1],outside[0]); val d=crossing(inside[1],outside[1])
                        output.triangle(a,b,c); output.triangle(b,d,c)
                    }
                }
            }
        }
        return output.mesh()
    }
}
