package com.fittrack.healthbridge

import android.annotation.TargetApi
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
