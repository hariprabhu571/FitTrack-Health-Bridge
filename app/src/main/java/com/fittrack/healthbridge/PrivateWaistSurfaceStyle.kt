package com.fittrack.healthbridge

import kotlin.math.abs
import kotlin.math.max

/**
 * Smooth mesh-space educational waist tint for the normalized artist surface.
 * The existing imported sculpt remains the geometry. Curved boundaries follow
 * its observed rectus midline, tendinous grooves and inferior abdominal margin.
 * The field is sampled on source vertices and interpolated by the renderer, so
 * it stays attached during fit/rotate/zoom and cannot form triangle-sized gaps.
 * It is not a clinical muscle segmentation or a measured body scan.
 */
internal object PrivateWaistSurfaceStyle {
    private val levels=floatArrayOf(.006f,.04f,.075f,.11f,.15f,.20f,.26f,.31f,.365f,.40f,.435f)
    private val widths=floatArrayOf(.010f,.034f,.057f,.073f,.084f,.092f,.100f,.110f,.116f,.120f,.112f)
    // Source-sculpt depth minima measured on bilateral strips, in normalized
    // coordinates. Interpolate a gently bowed tendinous border across each row.
    private val grooveX=floatArrayOf(0f,.02f,.04f,.06f,.08f,.115f)
    private val upperTop=floatArrayOf(.435f,.414f,.410f,.405f,.405f,.412f)
    private val upperGroove=floatArrayOf(.362f,.360f,.357f,.354f,.360f,.365f)
    private val upperMid=floatArrayOf(.296f,.294f,.291f,.288f,.303f,.307f)
    private val upperBottom=floatArrayOf(.222f,.222f,.219f,.222f,.228f,.235f)
    private val lateralLevels=floatArrayOf(.02f,.075f,.12f,.17f,.24f,.30f,.365f)
    private val lateralWidths=floatArrayOf(.035f,.100f,.143f,.160f,.172f,.178f,.172f)
    private val rose=floatArrayOf(.73f,.46f,.48f)
    private val blue=floatArrayOf(.38f,.54f,.76f)
    private val gold=floatArrayOf(.90f,.69f,.34f)
    private fun smooth(lo:Float,hi:Float,value:Float):Float{
        val t=((value-lo)/(hi-lo)).coerceIn(0f,1f);return t*t*(3f-2f*t)
    }
    private fun interp(x:Float,knots:FloatArray,values:FloatArray):Float{
        if(x<=knots.first())return values.first()
        for(i in 1 until knots.size)if(x<=knots[i]){
            val t=smooth(knots[i-1],knots[i],x);return values[i-1]+(values[i]-values[i-1])*t
        }
        return values.last()
    }
    private fun byte(value:Float)= (value.coerceIn(0f,1f)*255f+.5f).toInt().toByte()

    /** Samples at a real source vertex; RGB tint plus smooth coverage. */
    fun rgba(x:Float,y:Float,z:Float):FloatArray{
        val u=abs(x)
        val top=interp(u,grooveX,upperTop)
        val upperRow=interp(u,grooveX,upperGroove)
        val middle=interp(u,grooveX,upperMid)
        val lower=interp(u,grooveX,upperBottom)
        val contourInset=max(
            .009f*(1f-smooth(.002f,.035f,abs(y-top))),
            max(.008f*(1f-smooth(.002f,.032f,abs(y-upperRow))),
            max(.008f*(1f-smooth(.002f,.032f,abs(y-middle))),
                .007f*(1f-smooth(.002f,.031f,abs(y-lower))))))
        val width=(interp(y,levels,widths)-contourInset).coerceAtLeast(.010f)
        // The superior rectus follows the curved pectoral-inferior crease. The inferior border
        // tapers continuously toward the pubic direction instead of a cut box.
        val rectusFront=smooth(.080f,.112f,z)
        val rectusSide=1f-smooth(width-.004f,width+.012f,u)
        val upperFade=1f-smooth(top-.010f,top+.008f,y)
        val lowerFade=smooth(.006f,.048f,y)
        val midlineFloor=.85f-.19f*smooth(.12f,.20f,y)
        val midline=midlineFloor+(1f-midlineFloor)*smooth(.001f,.008f,u)
        // Color follows the actual groove with subtle translucent shading, not
        // a zero-alpha stripe through each upper/lower muscle.
        val groove=.79f+.21f*smooth(.001f,.010f,minOf(abs(y-middle),abs(y-upperRow),abs(y-lower)))
        val rectus=rectusFront*rectusSide*upperFade*lowerFade*midline*groove
        val redAmount=smooth(lower-.006f,lower+.006f,y)
        val red=rose[0]*redAmount+blue[0]*(1f-redAmount)
        val green=rose[1]*redAmount+blue[1]*(1f-redAmount)
        val blueValue=rose[2]*redAmount+blue[2]*(1f-redAmount)
        // External obliques form curved bilateral ribbons from the lower ribs
        // toward the iliac direction, with a soft lateral fade. Serratus above
        // the abdominal guide remains neutral; no fourth teal group.
        // Artist-source oblique/serratus transition curves down toward the side ribs.
        // At the rib edge serratus is a separate region; leave it neutral.
        val upperOblique=.341f-.060f*smooth(.102f,.162f,u)
        val lateralWidth=interp(y,lateralLevels,lateralWidths)
        val lowerOblique=.032f+.112f*smooth(.041f,.177f,u)
        val nearRectus=smooth(width-.010f,width+.012f,u)
        // Oblique wraps onto the lateral torso, unlike the strictly anterior rectus.
        val oblique=smooth(-.045f,-.010f,z)*nearRectus*
            (1f-smooth(lateralWidth-.001f,lateralWidth+.021f,u))*
            smooth(lowerOblique-.007f,lowerOblique+.016f,y)*
            (1f-smooth(upperOblique-.009f,upperOblique+.010f,y))
        val total=rectus+oblique
        val a=max(rectus,oblique)
        if(total<.0001f){
            val c=if(u>width)gold else floatArrayOf(red,green,blueValue)
            return floatArrayOf(c[0],c[1],c[2],0f)
        }
        return floatArrayOf((red*rectus+gold[0]*oblique)/total,
            (green*rectus+gold[1]*oblique)/total,
            (blueValue*rectus+gold[2]*oblique)/total,a)
    }
    fun indexed(points:FloatArray):ByteArray{
        require(points.size%3==0)
        return ByteArray(points.size/3*4).also{out->
            for(i in 0 until points.size/3){
                val p=i*3;val c=rgba(points[p],points[p+1],points[p+2])
                for(j in 0..3)out[i*4+j]=byte(c[j])
            }
        }
    }
    fun expanded(indexed:ByteArray,triangles:IntArray)=ByteArray(triangles.size*4).also{out->
        for(i in triangles.indices)indexed.copyInto(out,i*4,triangles[i]*4,triangles[i]*4+4)
    }
}

