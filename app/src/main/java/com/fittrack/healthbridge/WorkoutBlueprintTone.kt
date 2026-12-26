package com.fittrack.healthbridge

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.widget.ImageView

/**
 * Reversible, coordinate-preserving dark exercise illustration rendering.
 * Original encoded bytes, WebP decoder, timing, pose, and alpha are untouched.
 * API 33+ hardware rendering applies the same per-pixel tone to static thumbs,
 * live frames and immutable paused frames. Older platforms retain original media.
 */
internal object WorkoutBlueprintTone {
    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Invoke on the actual ImageView only (not its stage/container or controls). */
    fun apply(view: ImageView, darkMode: Boolean, stageColor: Int) {
        if (supported()) Api33.apply(view, darkMode, stageColor)
    }

    /** Apply the same blueprint tonal mapping to a mutable, real decoded
     * paused snapshot only. Bitmap.getPixels/ setPixels operate on straight
     * ARGB color ints; alpha is unchanged and strongly saturated pixels are
     * preserved exactly. The encoded asset and live decoder are never edited. */
    fun applyToPausedFrame(bitmap:Bitmap,stageColor:Int){
        require(bitmap.isMutable&&bitmap.config==Bitmap.Config.ARGB_8888)
        val row=IntArray(bitmap.width)
        for(y in 0 until bitmap.height){
            bitmap.getPixels(row,0,row.size,0,y,row.size,1)
            for(x in row.indices)row[x]=tonePixel(row[x],stageColor)
            bitmap.setPixels(row,0,row.size,0,y,row.size,1)
        }
    }

    internal fun tonePixel(argb:Int,stageColor:Int):Int{
        val alpha=argb ushr 24
        if(alpha==0)return 0
        val red=(argb ushr 16) and 255;val green=(argb ushr 8) and 255;val blue=argb and 255
        val chroma=(maxOf(red,green,blue)-minOf(red,green,blue))/255f
        if(chroma>=.18f)return argb
        val luma=(.2126f*red+.7152f*green+.0722f*blue)/255f
        val contrast=((.98f-luma)/.82f).coerceIn(0f,1f)
        val u=((chroma-.06f)/.12f).coerceIn(0f,1f)
        val original=u*u*(3f-2f*u)
        fun channel(stage:Int,ink:Int,source:Int):Int{
            val neutral=stage+(ink-stage)*contrast
            return (neutral+(source-neutral)*original+.5f).toInt().coerceIn(0,255)
        }
        val r=channel((stageColor ushr 16) and 255,214,red)
        val g=channel((stageColor ushr 8) and 255,229,green)
        val b=channel(stageColor and 255,241,blue)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33 {
        // Effect is immutable after initialization; reuse for identical palette values.
        private val effects = LinkedHashMap<Int, RenderEffect>(4, .75f, true)
        private fun effect(stageColor: Int): RenderEffect = synchronized(effects) {
            effects[stageColor] ?: run {
                val shader = RuntimeShader(SOURCE)
                shader.setColorUniform("stageColor", stageColor)
                shader.setColorUniform("inkColor", Color.rgb(214, 229, 241))
                val created = RenderEffect.createRuntimeShaderEffect(shader, "content")
                if (effects.size >= 4) effects.remove(effects.entries.first().key)
                effects[stageColor] = created
                created
            }
        }

        fun apply(view: ImageView, darkMode: Boolean, stageColor: Int) {
            view.setRenderEffect(if (darkMode) effect(stageColor) else null)
        }

        // AGSL samples and returns premultiplied RGBA. Unpremultiply for
        // luminance/chroma calculation, then restore the original alpha.
        // Near-white neutral source pixels become the exact stage color.
        // Saturated muscle/gear colors bypass the tonal mapping unchanged.
        private const val SOURCE = """
            uniform shader content;
            layout(color) uniform half4 stageColor;
            layout(color) uniform half4 inkColor;
            half4 main(float2 p) {
                half4 source = content.eval(p);
                float a = float(source.a);
                if (a <= 0.0001) { return half4(0.0); }
                float3 c = clamp(float3(source.rgb) / a, 0.0, 1.0);
                float luma = dot(c, float3(0.2126, 0.7152, 0.0722));
                float chroma = max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b);
                float contrast = clamp((0.98 - luma) / 0.82, 0.0, 1.0);
                float3 neutral = mix(float3(stageColor.rgb), float3(inkColor.rgb), contrast);
                float original = smoothstep(0.06, 0.18, chroma);
                float3 rgb = mix(neutral, c, original);
                return half4(half3(rgb * a), source.a);
            }
        """
    }
}
