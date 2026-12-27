package com.spizganed.mtty.ui.kit

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Half
import androidx.annotation.RequiresApi
import com.spizganed.mtty.platform.Logs
import java.nio.ShortBuffer

/**
 * The inside of the voice wave as light on the graphics chip (AGSL, Android 13): folds of silk that flow in each ribbon. The height of the
 * ribbons is worked out in [VoiceWave], as for older phones, and comes in as a small picture of numbers.
 */
@RequiresApi(33)
internal class LiquidWave private constructor(private val shader: RuntimeShader) {
    private val paint = Paint()
    // Three, in turn: the render thread can still read the one of the last frame.
    private val pictures = List(3) { Bitmap.createBitmap(WIDTH, 2, Bitmap.Config.RGBA_F16) }
    private val numbers = ShortArray(WIDTH * 2 * 4)
    private val buffer = ShortBuffer.wrap(numbers)
    private var turn = 0

    /** Draws the wave. [height] gives the top edge of ribbon 0 to 4 at x (0 to 1), from -1 to 1. [line]: the width of the bright edge in px. */
    fun draw(
        canvas: android.graphics.Canvas, width: Float, tall: Float, light: Int, deep: Int, run: Float, loud: Float, hit: Float, rest: Float, line: Float,
        blend: android.graphics.BlendMode, height: (ribbon: Int, x: Float) -> Float,
    ) {
        for (i in 0 until WIDTH) {
            val x = (i / POINTS.toFloat()).coerceAtMost(1f)
            for (r in 0..4) numbers[(i + if (r == 4) WIDTH else 0) * 4 + r % 4] = Half.toHalf(height(r, x))
        }
        val picture = pictures[turn]
        turn = (turn + 1) % pictures.size
        buffer.rewind()
        picture.copyPixelsFromBuffer(buffer)
        shader.setInputBuffer("shape", BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
        shader.setFloatUniform("size", width, tall)
        shader.setFloatUniform("run", run)
        shader.setFloatUniform("loud", loud)
        shader.setFloatUniform("hit", hit)
        shader.setFloatUniform("rest", rest)
        shader.setFloatUniform("edge", line)
        shader.setColorUniform("light", light)
        shader.setColorUniform("deep", deep)
        paint.shader = shader
        paint.blendMode = blend
        canvas.drawRect(0f, 0f, width, tall, paint)
    }

    companion object {
        private const val POINTS = 128
        private const val WIDTH = POINTS + 2

        /** Null when the graphics driver does not take the program: the older wave shows then. */
        fun make(): LiquidWave? = Logs.tryLog("Voice", "the shader of the wave") { LiquidWave(RuntimeShader(CODE)) }

        private const val CODE = """
uniform shader shape;
uniform float2 size;
uniform float run;
uniform float loud;
uniform float hit;
uniform float rest;
uniform float edge;
layout(color) uniform half4 light;
layout(color) uniform half4 deep;

float hash(float2 p) {
    float3 q = fract(float3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1, 0)), f.x), mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
}

// One ribbon: from its top edge h to a flatter mirror of it. The light lies in folds that the noise n bends.
float3 ribbon(float h, float y, float u, float px, float n, float seed, float power, float3 low, float3 high) {
    float a = min(h, -0.45 * h);
    float b = max(h, -0.45 * h);
    float inside = smoothstep(a - px, a + px, y) * (1.0 - smoothstep(b - px, b + px, y));
    float q = clamp((y - a) / max(b - a, px), 0.0, 1.0);
    float fold = 0.5 + 0.5 * sin(q * 8.0 + n * 9.0 + u * 7.0 + seed);
    fold = fold * fold * fold;
    float rim = abs(2.0 * q - 1.0);
    rim = rim * rim * rim * rim * rim * rim;
    return mix(low, high, clamp(q * 0.6 + fold * 0.6, 0.0, 1.0)) * (inside * power * (0.22 + 1.15 * fold + 0.5 * rim));
}

half4 main(float2 p) {
    float u = p.x / size.x;
    float f = u * $POINTS.0;
    float i = floor(f);
    float k = f - i;
    float4 four = mix(float4(shape.eval(float2(i + 0.5, 0.5))), float4(shape.eval(float2(i + 1.5, 0.5))), k);
    float s0 = float(shape.eval(float2(i + 0.5, 1.5)).r);
    float s1 = float(shape.eval(float2(i + 1.5, 1.5)).r);
    float front = mix(s0, s1, k);
    float mid = size.y * 0.5;
    float y = (mid - p.y) / mid;
    float px = 1.0 / mid;

    float n = 0.65 * noise(float2(u * 6.0 - run * 0.45, y * 1.8 + run * 0.15)) + 0.35 * noise(float2(u * 13.0 + run * 0.6, y * 4.0 - run * 0.25));
    float3 hi = float3(light.rgb);
    float3 lo = float3(deep.rgb);
    float power = 0.75 + 0.5 * loud + 0.35 * hit;
    float3 c = ribbon(four.x, y, u, px, n, 0.0, 0.55 * power, lo * 0.7, lo)
             + ribbon(four.y, y, u, px, n, 2.1, 0.60 * power, lo, hi)
             + ribbon(four.z, y, u, px, n, 4.4, 0.60 * power, lo * 0.8, mix(lo, hi, 0.5))
             + ribbon(four.w, y, u, px, n, 1.2, 0.65 * power, lo, hi)
             + ribbon(front, y, u, px, n, 3.3, 0.85 * power, mix(lo, hi, 0.4), hi);

    // The bright edge of the front ribbon, as wide on a slope as on the flat.
    float slope = (s1 - s0) * $POINTS.0 / size.x * mid;
    // On a very steep part the slope says little about the distance: without the limit it drew streaks up and down.
    float d = abs(y - front) * mid * max(1.0 / sqrt(1.0 + slope * slope), 0.32);
    float core = 1.0 - smoothstep(edge * 0.5 - 0.7, edge * 0.5 + 0.7, d);
    float halo = exp(-d * d / (edge * edge * 5.0)) * (0.25 + 0.45 * hit);
    c = c * (1.0 - 0.6 * core) + mix(hi, float3(1.0), 0.45 + 0.4 * hit) * core * (2.2 - 1.3 * rest) + hi * halo * (1.0 - 0.6 * rest);

    // Bright parts bend toward full light and keep their colour. Both ends fade out.
    c = 1.0 - exp(-1.12 * c);
    c *= smoothstep(0.0, 0.16, u) * smoothstep(0.0, 0.16, 1.0 - u);
    c += (hash(p) - 0.5) / 255.0 * step(0.004, max(c.r, max(c.g, c.b)));
    c = clamp(c, 0.0, 1.0);
    return half4(half3(c), half(max(c.r, max(c.g, c.b))));
}
"""
    }
}
