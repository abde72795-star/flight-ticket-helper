package eu.kanade.tachiyomi.ui.main

// KMK -->
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import eu.kanade.domain.ui.UiPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.max

/**
 * The startup artwork over the whole window. It stays frozen until [canStart] allows it (app lock),
 * then the icon itself comes apart into purple, turquoise and pink smoke and the picture fades.
 */
internal class SmokeSplashView(context: Context, private val canStart: () -> Boolean) : View(context) {

    private val options = BitmapFactory.Options().apply { inScaled = false }
    // KMK -->
    // Only the two pictures change: the next background in turn and the icon chosen in the settings.
    // The effect below is untouched, and both pictures keep the original size and position.
    private val uiPreferences = Injekt.get<UiPreferences>()
    private val backgroundRes = AppIcons.backgrounds.let { list ->
        val index = uiPreferences.splashBackgroundIndex().get().mod(list.size)
        uiPreferences.splashBackgroundIndex().set((index + 1) % list.size)
        list[index]
    }
    private val backdrop = BitmapFactory.decodeResource(resources, backgroundRes, options)
    private val icon = BitmapFactory.decodeResource(
        resources,
        AppIcons.byId(uiPreferences.appIcon().get()).splashRes,
        options,
    )
    // KMK <--

    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val iconPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val smoke = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) SmokeShader(icon) else null
    private val target = RectF()
    private var progress = 0f
    private var started = false

    init {
        isClickable = true
    }

    private val start = Runnable {
        if (started || !hasWindowFocus() || !canStart()) return@Runnable
        started = true
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DISSOLVE_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                // Once the icon has come apart, the whole picture fades with what is left of it.
                alpha = 1f - ((progress - FADE_FROM) / (1f - FADE_FROM)).coerceIn(0f, 1f)
                invalidate()
            }
            doOnEnd { (parent as? ViewGroup)?.removeView(this@SmokeSplashView) }
        }.start()
    }

    // The unlock screen takes the window focus; the hold begins only once it is given back.
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        removeCallbacks(start)
        if (hasWindowFocus && !started) postDelayed(start, HOLD_MS)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!started) postDelayed(start, HOLD_MS)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(start)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        // Same placement as a centre crop of the original artwork.
        val scale = max(width.toFloat() / backdrop.width, height.toFloat() / backdrop.height)
        val left = (width - backdrop.width * scale) / 2f
        val top = (height - backdrop.height * scale) / 2f
        target.set(left, top, left + backdrop.width * scale, top + backdrop.height * scale)
        canvas.drawBitmap(backdrop, null, target, backdropPaint)

        canvas.save()
        canvas.translate(left + ICON_LEFT * scale, top + ICON_TOP * scale)
        canvas.scale(scale, scale)
        if (progress > 0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && smoke != null) {
            smoke.draw(canvas, progress)
        } else {
            // Older systems have no runtime shaders: the icon only fades.
            iconPaint.alpha = ((1f - progress / FADE_FROM).coerceIn(0f, 1f) * 255).toInt()
            canvas.drawBitmap(icon, 0f, 0f, iconPaint)
        }
        canvas.restore()
    }

    /** The icon is pulled apart by moving noise into glowing, rising smoke. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class SmokeShader(private val icon: Bitmap) {
        private val shader = RuntimeShader(SMOKE_AGSL).apply {
            setInputShader("icon", BitmapShader(icon, Shader.TileMode.DECAL, Shader.TileMode.DECAL))
            setFloatUniform("size", icon.width.toFloat(), icon.height.toFloat())
        }
        private val paint = Paint().apply { this.shader = this@SmokeShader.shader }

        fun draw(canvas: Canvas, progress: Float) {
            shader.setFloatUniform("t", progress)
            val reach = icon.width * 1.3f
            canvas.drawRect(-reach, -reach, icon.width + reach, icon.height + reach, paint)
        }
    }

    private companion object {
        const val HOLD_MS = 2500L
        const val DISSOLVE_MS = 2800L
        const val FADE_FROM = 0.68f

        // Position of the icon cut-out inside the artwork, in artwork pixels.
        const val ICON_LEFT = 190
        const val ICON_TOP = 635

        const val SMOKE_AGSL = """
uniform shader icon;
uniform float2 size;
uniform float t;

float hash(float2 p) {
    float3 q = fract(float3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), u.x),
               mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x), u.y);
}

float fbm(float2 p) {
    float value = 0.0;
    float amplitude = 0.5;
    for (int i = 0; i < 5; i++) {
        value += amplitude * noise(p);
        p = p * 2.03 + float2(17.1, 9.2);
        amplitude *= 0.5;
    }
    return value;
}

half4 main(float2 p) {
    float2 n = p / size;
    float2 flow = float2(0.0, t * 2.6);
    float2 warp = float2(fbm(n * 3.0 + flow), fbm(n * 3.0 + flow + float2(5.2, 1.3))) - 0.5;
    warp += 0.5 * (float2(fbm(n * 6.0 + warp * 3.0 + flow), fbm(n * 6.0 + warp * 3.0 + flow + 8.4)) - 0.5);

    float pull = smoothstep(0.0, 0.75, t);
    half4 solid = icon.eval(p + warp * size * 0.9 * pull + float2(0.0, size.y * 0.45 * t * t));
    float grain = fbm(n * 5.0 + warp * 2.0 + flow);
    float cut = mix(0.12, 0.8, smoothstep(0.08, 0.85, t));
    float keep = smoothstep(cut - 0.1, cut + 0.1, grain);

    float3 purple = float3(0.64, 0.30, 1.0);
    float3 turquoise = float3(0.18, 0.92, 0.84);
    float3 pink = float3(1.0, 0.38, 0.76);
    float mixer = fbm(n * 2.2 - flow * 0.5);
    float3 tint = mix(turquoise, purple, smoothstep(0.35, 0.48, mixer));
    tint = mix(tint, pink, smoothstep(0.48, 0.62, mixer));

    float life = smoothstep(0.0, 0.2, t) * (1.0 - smoothstep(0.65, 1.0, t));
    float strand = fbm(n * 3.4 + warp * 4.0 + flow * 1.4);
    float ridge = pow(max(0.0, 1.0 - abs(strand - 0.5) * 7.0), 2.0);
    float2 away = (n - float2(0.5, 0.5 - 0.55 * t) + warp * 0.5) * float2(1.25, 0.8);
    float plume = 1.0 - smoothstep(0.1, 0.45 + 0.65 * t, length(away));
    float smoke = plume * (ridge * 1.1 + 0.22 * fbm(n * 7.0 + warp * 5.0 + flow)) * life;
    float edge = keep * (1.0 - keep) * 3.0 * solid.a * smoothstep(0.02, 0.2, t);

    float2 d = n - float2(0.5, 0.42);
    float flare = (exp(-abs(d.y) * 55.0) * exp(-abs(d.x) * 2.4) + exp(-length(d) * 16.0)) * life * 0.8;

    float light = smoke + edge + flare;
    float3 colour = solid.rgb * keep + tint * light + float3(1.0) * (pow(smoke, 3.0) * 0.5 + flare * 0.25);
    float opacity = clamp(solid.a * keep + light, 0.0, 1.0);
    return half4(half3(min(colour, float3(opacity))), half(opacity));
}
"""
    }
}
// KMK <--
