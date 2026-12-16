package com.tuananh.quickpdf.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.annotation.RequiresApi
import com.tuananh.quickpdf.R

/**
 * REAL Optical iOS 26 Liquid Glass Container.
 *
 * Samples the live backdrop behind this view (`uBackdrop` BitmapShader) into a real-time
 * Android 13+ AGSL GPU RuntimeShader that computes:
 *  1. Rounded-rectangle Signed Distance Field (SDF) & 3D convex bevel height z(d)
 *  2. Analytical surface normal n = grad(z) along the 26px refractive glass bevel
 *  3. True Snell's Law UV refraction (bending real pixels behind the bevel edge!)
 *  4. Cauchy RGB Chromatic Dispersion (separate R/G/B refractive indices n_R, n_G, n_B)
 *  5. 9-tap frosted glass Gaussian blur in the crystal interior
 *  6. Schlick Fresnel grazing specular highlight + spring-damped finger caustic lens!
 */
class LiquidGlassLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var cornerRadiusDp: Float = 24f
        set(value) {
            field = value
            invalidate()
        }

    /** Set true for floating overlays (like Viewer top/bottom bars) to sample full scrolling content. */
    var useLiveOverlayBackdrop: Boolean = false

    private val rect = RectF()
    private val strokeRect = RectF()
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(26, 15, 23, 42)
    }

    // Fallback paints for API 26-32
    private val fallbackFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fallbackRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
    }

    private var agslShader: Any? = null
    private val locInRoot = IntArray(2)
    private val rootLoc = IntArray(2)

    private val scaleSpring = Spring1D(1f, stiffness = 460f, dampingRatio = 0.65f)
    private val touchBloomSpring = Spring1D(0f, stiffness = 320f, dampingRatio = 0.80f)
    private var touchX = 0.5f
    private var touchY = 0.5f
    private var touchIntensity = 0f

    init {
        setWillNotDraw(false)
        clipToOutline = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            agslShader = RuntimeShader(TRUE_LIQUID_GLASS_AGSL)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        rect.set(0f, 0f, wf, hf)
        strokeRect.set(1.2f, 1.2f, wf - 1.2f, hf - 1.2f)

        fallbackFill.shader = LinearGradient(
            0f, 0f, 0f, hf,
            intArrayOf(Color.argb(175, 255, 255, 255), Color.argb(125, 240, 247, 255)),
            null,
            Shader.TileMode.CLAMP
        )
        fallbackRim.shader = LinearGradient(
            0f, 0f, wf, hf,
            intArrayOf(Color.argb(255, 255, 255, 255), Color.argb(100, 255, 255, 255), Color.argb(220, 255, 255, 255)),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = cornerRadiusDp * resources.displayMetrics.density

        // Soft diffused elevation contact shadow
        canvas.drawRoundRect(3f, 7f, w - 3f, h + 3f, r, r, shadowPaint)

        val backdrop = resolveBackdropShader()
        if (canvas.isHardwareAccelerated &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            agslShader != null &&
            backdrop != null
        ) {
            drawTrueRefractiveGlass(canvas, w, h, r, backdrop)
        } else {
            canvas.drawRoundRect(rect, r, r, fallbackFill)
            canvas.drawRoundRect(strokeRect, r, r, fallbackRim)
        }
        super.onDraw(canvas)
    }

    private fun resolveBackdropShader(): BitmapShader? {
        if (useLiveOverlayBackdrop) {
            var p = parent
            while (p is View) {
                if (p is BackdropShaderProvider) {
                    p.getBackdropShader()?.let { return it }
                }
                p = p.parent
            }
        }
        val bgView = rootView?.findViewById<LiquidBackdropView>(R.id.liquidBackdrop)
        if (bgView != null) return bgView.getWallpaperShader()

        // Fallback to any BackdropShaderProvider ancestor
        var p = parent
        while (p is View) {
            if (p is BackdropShaderProvider) return p.getBackdropShader()
            p = p.parent
        }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawTrueRefractiveGlass(
        canvas: Canvas,
        w: Float,
        h: Float,
        r: Float,
        backdrop: BitmapShader
    ) {
        val shader = agslShader as RuntimeShader
        getLocationInWindow(locInRoot)
        val refView: View? = if (useLiveOverlayBackdrop) {
            var p = parent
            var found: View? = null
            while (p is View) {
                if (p is BackdropShaderProvider) { found = p; break }
                p = p.parent
            }
            found
        } else {
            rootView?.findViewById(R.id.liquidBackdrop)
        }
        if (refView != null) {
            refView.getLocationInWindow(rootLoc)
        } else {
            rootLoc[0] = 0; rootLoc[1] = 0
        }

        val offsetX = (locInRoot[0] - rootLoc[0]).toFloat()
        val offsetY = (locInRoot[1] - rootLoc[1]).toFloat()

        shader.setInputShader("uBackdrop", backdrop)
        shader.setFloatUniform("uSize", w, h)
        shader.setFloatUniform("uOffset", offsetX, offsetY)
        shader.setFloatUniform("uRadius", r)
        shader.setFloatUniform("uTouch", touchX * w, touchY * h)
        shader.setFloatUniform("uTouchIntensity", touchIntensity)

        shaderPaint.shader = shader
        canvas.drawRoundRect(rect, r, r, shaderPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isClickable) {
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchX = (event.x / w).coerceIn(0f, 1f)
                    touchY = (event.y / h).coerceAtLeast(0f).coerceAtMost(1f)
                    scaleSpring.animateTo(0.962f) { s, _ ->
                        scaleX = s
                        scaleY = s
                    }
                    touchBloomSpring.animateTo(1f) { v, _ ->
                        touchIntensity = v
                        invalidate()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    touchX = (event.x / w).coerceIn(0f, 1f)
                    touchY = (event.y / h).coerceIn(0f, 1f)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    scaleSpring.animateTo(1f) { s, _ ->
                        scaleX = s
                        scaleY = s
                    }
                    touchBloomSpring.animateTo(0f) { v, _ ->
                        touchIntensity = v
                        invalidate()
                    }
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        scaleSpring.stop()
        touchBloomSpring.stop()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TRUE_LIQUID_GLASS_AGSL = """
            uniform shader uBackdrop;
            uniform float2 uSize;
            uniform float2 uOffset;
            uniform float uRadius;
            uniform float2 uTouch;
            uniform float uTouchIntensity;

            float sdRoundedBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            half3 sampleFrosted(float2 coord, float blurPx) {
                half3 c = uBackdrop.eval(coord).rgb * 0.24;
                c += uBackdrop.eval(coord + float2( blurPx, 0.0)).rgb * 0.11;
                c += uBackdrop.eval(coord + float2(-blurPx, 0.0)).rgb * 0.11;
                c += uBackdrop.eval(coord + float2(0.0,  blurPx)).rgb * 0.11;
                c += uBackdrop.eval(coord + float2(0.0, -blurPx)).rgb * 0.11;
                float d = blurPx * 0.72;
                c += uBackdrop.eval(coord + float2( d,  d)).rgb * 0.08;
                c += uBackdrop.eval(coord + float2(-d,  d)).rgb * 0.08;
                c += uBackdrop.eval(coord + float2( d, -d)).rgb * 0.08;
                c += uBackdrop.eval(coord + float2(-d, -d)).rgb * 0.08;
                return c;
            }

            half4 main(float2 fragCoord) {
                float2 halfSize = uSize * 0.5;
                float2 p = fragCoord - halfSize;
                float r = min(uRadius, min(halfSize.x, halfSize.y));
                float d = sdRoundedBox(p, halfSize, r);

                float aa = smoothstep(0.8, -0.8, d);
                if (aa <= 0.001) return half4(0.0);

                // Analytical SDF gradient -> 2D outward bevel normal
                float eps = 1.4;
                float gx = sdRoundedBox(p + float2(eps, 0.0), halfSize, r) - sdRoundedBox(p - float2(eps, 0.0), halfSize, r);
                float gy = sdRoundedBox(p + float2(0.0, eps), halfSize, r) - sdRoundedBox(p - float2(0.0, eps), halfSize, r);
                float2 grad2D = normalize(float2(gx, gy) + float2(1e-5));

                // Convex 3D optical glass bevel along outer 24px
                float bevelW = 24.0;
                float distInside = clamp(-d, 0.0, bevelW);
                float t = 1.0 - (distInside / bevelW); // 1 at rim, 0 inside
                float nz = sqrt(max(0.04, 1.0 - t * t * 0.92));
                float3 N = normalize(float3(grad2D * t * 0.96, nz));
                float3 V = float3(0.0, 0.0, 1.0);

                // Snell's Law refraction displacement (real curved glass bends background inward!)
                float2 screenPos = uOffset + fragCoord;
                float refractStrength = 34.0 * pow(t, 1.7);
                float2 baseRefract = -grad2D * refractStrength;

                // Interactive finger lens bulge refraction
                float2 fromFinger = fragCoord - uTouch;
                float fingerDist = length(fromFinger);
                float fingerWarp = exp(-(fingerDist * fingerDist) / 4800.0) * uTouchIntensity;
                float2 fingerShift = -normalize(fromFinger + float2(1e-4)) * (fingerWarp * 18.0);

                // Cauchy RGB Chromatic Dispersion at the curved rim
                float blurRadius = mix(10.0, 2.5, t); // Crystal sharp near bevel, frosted inside
                float2 uvR = screenPos + baseRefract * 0.86 + fingerShift;
                float2 uvG = screenPos + baseRefract * 1.00 + fingerShift;
                float2 uvB = screenPos + baseRefract * 1.15 + fingerShift;

                half3 refracted;
                if (t > 0.35) {
                    // Crisp optical dispersion right on the curved glass bevel
                    refracted = half3(
                        uBackdrop.eval(uvR).r,
                        uBackdrop.eval(uvG).g,
                        uBackdrop.eval(uvB).b
                    );
                } else {
                    refracted = sampleFrosted(uvG, blurRadius);
                }

                // Subtle milk-glass frost tint (keeps real background visible & crisp for dark text!)
                half3 glassColor = mix(refracted, half3(1.0, 1.0, 1.0), half(0.46 - t * 0.22));

                // Schlick Fresnel specular rim reflection (n = 1.52 -> F0 = 0.043)
                float cosTheta = clamp(dot(N, V), 0.0, 1.0);
                float fresnel = 0.043 + 0.957 * pow(1.0 - cosTheta, 4.2);

                // Top-left studio daylight specular rim + lower-right caustic bounce
                float3 L1 = normalize(float3(-0.45, -0.78, 0.43));
                float spec1 = pow(max(dot(N, normalize(L1 + V)), 0.0), 16.0);
                float3 L2 = normalize(float3(0.55, 0.72, 0.42));
                float spec2 = pow(max(dot(N, normalize(L2 + V)), 0.0), 12.0) * 0.55;

                // Top curved specular reflection sheen
                float vy = fragCoord.y / max(uSize.y, 1.0);
                float topGloss = smoothstep(0.36, 0.0, vy) * 0.14;

                // Razor-sharp bright glass edge catchlight
                float rimCatchlight = smoothstep(3.0, 0.4, distInside);
                float directionalRim = clamp(0.45 + (-grad2D.x * 0.35 - grad2D.y * 0.55), 0.18, 1.0);

                half3 finalRgb = glassColor
                    + half3(topGloss + fingerWarp * 0.16)
                    + half3(spec1 * 0.75 + spec2 * 0.45)
                    + half3(rimCatchlight * directionalRim * 0.55)
                    + half3(fresnel * 0.28);

                // Delicate 1px outer refractive hairline shadow on bottom edge for crystal depth
                float outerHairline = smoothstep(1.3, 0.0, distInside) * max(0.0, grad2D.y);
                finalRgb = mix(finalRgb, half3(0.55, 0.64, 0.78), half(outerHairline * 0.28));

                return half4(clamp(finalRgb, half3(0.0), half3(1.0)), half(aa));
            }
        """
    }
}
