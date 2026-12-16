package com.tuananh.quickpdf.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.core.graphics.drawable.DrawableCompat
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * REAL iOS 26 Floating Liquid Glass Capsule Tab Bar with TRUE Optical Droplet Refraction.
 *
 * 1. The floating dock itself refracts & frosts the live scrolling content behind it via AGSL.
 * 2. The sliding/draggable Liquid Glass Droplet pill captures the underlying tab bar + icons
 *    and renders a REAL 3D Convex Water-Droplet Snell's Law AGSL Lens directly over the icons:
 *    as you tap OR drag your finger across the tabs, you physically see the icons & scrolling
 *    background bend, magnify, and refract inside the crystal droplet with RGB rim dispersion!
 */
class LiquidTabBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    data class TabSpec(val label: String, @DrawableRes val iconRes: Int)

    private val tabs = mutableListOf<TabHolder>()
    private var selectedIndex = 0
    private var lensPos = 0f
    private var lensVel = 0f
    private var isDragging = false

    private val posSpring = Spring1D(0f, stiffness = 340f, dampingRatio = 0.68f)
    private val liftSpring = Spring1D(0f, stiffness = 420f, dampingRatio = 0.72f)
    private var dragLift = 0f

    private var onTabSelectedListener: ((Int) -> Unit)? = null

    private val dockRect = RectF()
    private val lensRect = RectF()
    private val locInRoot = IntArray(2)
    private val rootLoc = IntArray(2)

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 15, 23, 42)
    }
    private val dockPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
        color = Color.argb(240, 255, 255, 255)
    }

    // Offscreen snapshot of the dock + its icons so the sliding droplet refracts the REAL icons!
    private var compositeBmp: Bitmap? = null
    private var compositeCanvas: Canvas? = null
    private var compositeShader: BitmapShader? = null

    private var dockAgsl: Any? = null
    private var dropletAgsl: Any? = null

    private class TabHolder(
        val root: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setWillNotDraw(false)
        val pad = (6 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            dockAgsl = RuntimeShader(DOCK_REFRACT_AGSL)
            dropletAgsl = RuntimeShader(DROPLET_LENS_AGSL)
        }
    }

    fun setTabs(specs: List<TabSpec>, onSelected: (Int) -> Unit) {
        onTabSelectedListener = onSelected
        removeAllViews()
        tabs.clear()
        val d = resources.displayMetrics.density

        specs.forEach { spec ->
            val item = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            }
            val iv = ImageView(context).apply {
                layoutParams = LayoutParams((22 * d).toInt(), (22 * d).toInt())
                setImageResource(spec.iconRes)
            }
            val tv = TextView(context).apply {
                text = spec.label
                textSize = 10.5f
                gravity = Gravity.CENTER
                setPadding(0, (3 * d).toInt(), 0, 0)
            }
            item.addView(iv)
            item.addView(tv)
            addView(item)
            tabs.add(TabHolder(item, iv, tv))
        }
        selectedIndex = 0
        lensPos = 0f
        posSpring.snapTo(0f)
        updateVisualProximity()
        invalidate()
    }

    fun selectTab(index: Int, animate: Boolean = true) {
        if (index !in tabs.indices) return
        selectedIndex = index
        if (animate) {
            posSpring.animateTo(index.toFloat()) { pos, vel ->
                lensPos = pos
                lensVel = vel
                updateVisualProximity()
                invalidate()
            }
        } else {
            posSpring.snapTo(index.toFloat())
            lensPos = index.toFloat()
            lensVel = 0f
            updateVisualProximity()
            invalidate()
        }
        onTabSelectedListener?.invoke(index)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tabs.isEmpty()) return super.onTouchEvent(event)
        val pad = paddingLeft.toFloat()
        val usableW = (width - pad * 2f).coerceAtLeast(1f)
        val slotW = usableW / tabs.size
        val rawSlot = ((event.x - pad) / slotW - 0.5f).coerceIn(0f, (tabs.size - 1).toFloat())

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                liftSpring.animateTo(1f) { v, _ ->
                    dragLift = v
                    invalidate()
                }
                val tapped = ((event.x - pad) / slotW).toInt().coerceIn(0, tabs.size - 1)
                posSpring.animateTo(tapped.toFloat()) { pos, vel ->
                    lensPos = pos
                    lensVel = vel
                    updateVisualProximity()
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    posSpring.animateTo(rawSlot) { pos, vel ->
                        lensPos = pos
                        lensVel = vel
                        updateVisualProximity()
                        invalidate()
                    }
                    val nearest = rawSlot.roundToInt().coerceIn(0, tabs.size - 1)
                    if (nearest != selectedIndex) {
                        selectedIndex = nearest
                        onTabSelectedListener?.invoke(selectedIndex)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                liftSpring.animateTo(0f) { v, _ ->
                    dragLift = v
                    invalidate()
                }
                val finalIdx = ((event.x - pad) / slotW).toInt().coerceIn(0, tabs.size - 1)
                selectTab(finalIdx, animate = true)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateVisualProximity() {
        val activeColor = Color.parseColor("#0066FF")
        val inactiveColor = Color.parseColor("#2E3A4D")
        tabs.forEachIndexed { i, h ->
            val dist = abs(i - lensPos)
            val proximity = exp(-(dist * dist) / (2f * 0.42f * 0.42f))
            val scale = 1f + 0.08f * proximity
            h.icon.scaleX = scale
            h.icon.scaleY = scale

            val tint = blendArgb(inactiveColor, activeColor, proximity)
            val wrapped = DrawableCompat.wrap(h.icon.drawable.mutate())
            DrawableCompat.setTint(wrapped, tint)
            h.icon.setImageDrawable(wrapped)
            h.label.setTextColor(tint)
            h.label.paint.isFakeBoldText = proximity > 0.55f
            h.label.invalidate()
        }
    }

    private fun blendArgb(c1: Int, c2: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * f).toInt()
        val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * f).toInt()
        val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * f).toInt()
        val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * f).toInt()
        return Color.argb(a, r, g, b)
    }

    private fun findBackdropProvider(): Pair<BackdropShaderProvider, View>? {
        var p = parent
        while (p is View) {
            if (p is BackdropShaderProvider) return p to p
            p = p.parent
        }
        return null
    }

    override fun dispatchDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) {
            super.dispatchDraw(canvas)
            return
        }

        val dockR = h / 2f
        dockRect.set(0f, 0f, w, h)

        // Floating shadow beneath the glass dock
        canvas.drawRoundRect(5f, 10f, w - 5f, h + 5f, dockR, dockR, shadowPaint)

        val backdropPair = findBackdropProvider()
        val backdropShader = backdropPair?.first?.getBackdropShader()

        if (canvas.isHardwareAccelerated &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            dockAgsl != null && dropletAgsl != null && backdropShader != null
        ) {
            // 1. Hardware GPU pass: render the Snell-refracted frosted dock on the real GPU canvas
            drawAgslDock(canvas, w, h, dockR, backdropShader, backdropPair.second)

            // 2. Capture live backdrop slice + crisp icons into offscreen composite bitmap (software-safe)
            ensureCompositeBuffer(width, height)
            val cc = compositeCanvas!!
            compositeBmp!!.eraseColor(Color.TRANSPARENT)
            getLocationInWindow(locInRoot)
            backdropPair.second.getLocationInWindow(rootLoc)
            val ox = (locInRoot[0] - rootLoc[0]).toFloat()
            val oy = (locInRoot[1] - rootLoc[1]).toFloat()
            cc.save()
            cc.translate(-ox, -oy)
            dockPaint.shader = backdropShader
            cc.drawRect(ox, oy, ox + w, oy + h, dockPaint)
            cc.restore()
            dockPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(Color.argb(120, 255, 255, 255), Color.argb(85, 224, 238, 255)),
                null,
                Shader.TileMode.CLAMP
            )
            cc.drawRoundRect(dockRect, dockR, dockR, dockPaint)
            super.dispatchDraw(cc)

            // 3. Draw crisp icons to the real GPU canvas
            super.dispatchDraw(canvas)

            // 4. Hardware GPU pass: overlay the REAL 3D Convex Water-Droplet Snell Refraction Lens!
            // Physically bends, magnifies, and disperses RGB on the icons & glass right inside the droplet!
            if (tabs.isNotEmpty()) {
                computeDropletRect(w, h)
                val energy = (dragLift + (abs(lensVel) * 0.06f).coerceAtMost(0.6f)).coerceIn(0f, 1.2f)
                drawAgslDroplet(canvas, lensRect, lensRect.height() / 2f, energy)
            }
        } else {
            // Clean fallback for API 26-32
            dockPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(Color.argb(215, 255, 255, 255), Color.argb(175, 232, 240, 252)),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(dockRect, dockR, dockR, dockPaint)
            canvas.drawRoundRect(dockRect, dockR, dockR, fallbackRimPaint)
            if (tabs.isNotEmpty()) {
                computeDropletRect(w, h)
                lensPaint.shader = LinearGradient(
                    lensRect.left, lensRect.top, lensRect.left, lensRect.bottom,
                    intArrayOf(Color.argb(230, 255, 255, 255), Color.argb(145, 210, 230, 255)),
                    null,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(lensRect, lensRect.height() / 2f, lensRect.height() / 2f, lensPaint)
            }
            super.dispatchDraw(canvas)
        }
    }

    private fun ensureCompositeBuffer(w: Int, h: Int) {
        if (compositeBmp == null || compositeBmp!!.width != w || compositeBmp!!.height != h) {
            compositeBmp?.recycle()
            compositeBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            compositeCanvas = Canvas(compositeBmp!!)
            compositeShader = BitmapShader(compositeBmp!!, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
    }

    private fun computeDropletRect(w: Float, h: Float) {
        val pad = paddingLeft.toFloat()
        val usableW = w - pad * 2f
        val slotW = usableW / tabs.size
        val baseH = h - pad * 2f

        // Area-preserving incompressible fluid deformation coupled to physical velocity |v|
        val speed = abs(lensVel)
        val sx = (1f + (speed * 0.028f).coerceAtMost(0.28f)) * (1f + 0.09f * dragLift)
        val sy = (1f / (1f + (speed * 0.020f).coerceAtMost(0.18f))) * (1f + 0.10f * dragLift)

        val centerX = pad + (lensPos + 0.5f) * slotW
        val centerY = h * 0.5f
        val halfW = (slotW * 0.52f) * sx
        val halfH = (baseH * 0.52f) * sy

        val left = (centerX - halfW).coerceAtLeast(2f)
        val right = (centerX + halfW).coerceAtMost(w - 2f)
        val top = (centerY - halfH).coerceAtLeast(2f)
        val bottom = (centerY + halfH).coerceAtMost(h - 2f)
        lensRect.set(left, top, right, bottom)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawAgslDock(
        canvas: Canvas,
        w: Float,
        h: Float,
        r: Float,
        backdrop: BitmapShader,
        refView: View
    ) {
        val shader = dockAgsl as RuntimeShader
        getLocationInWindow(locInRoot)
        refView.getLocationInWindow(rootLoc)
        val ox = (locInRoot[0] - rootLoc[0]).toFloat()
        val oy = (locInRoot[1] - rootLoc[1]).toFloat()

        shader.setInputShader("uBackdrop", backdrop)
        shader.setFloatUniform("uSize", w, h)
        shader.setFloatUniform("uOffset", ox, oy)
        shader.setFloatUniform("uRadius", r)
        dockPaint.shader = shader
        canvas.drawRoundRect(dockRect, r, r, dockPaint)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawAgslDroplet(canvas: Canvas, rect: RectF, r: Float, energy: Float) {
        val shader = dropletAgsl as RuntimeShader
        val comp = compositeShader ?: return
        shader.setInputShader("uUnder", comp)
        shader.setFloatUniform("uOrigin", rect.left, rect.top)
        shader.setFloatUniform("uSize", rect.width(), rect.height())
        shader.setFloatUniform("uRadius", r)
        shader.setFloatUniform("uEnergy", energy)
        lensPaint.shader = shader
        canvas.drawRoundRect(rect, r, r, lensPaint)
    }

    override fun onDetachedFromWindow() {
        posSpring.stop()
        liftSpring.stop()
        compositeBmp?.recycle()
        compositeBmp = null
        compositeCanvas = null
        compositeShader = null
        super.onDetachedFromWindow()
    }

    companion object {
        // Floating Capsule Dock Shader: refracts & frosts live scrolling content behind the dock
        private const val DOCK_REFRACT_AGSL = """
            uniform shader uBackdrop;
            uniform float2 uSize;
            uniform float2 uOffset;
            uniform float uRadius;

            float sdPill(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            half3 blur9(float2 c, float b) {
                half3 s = uBackdrop.eval(c).rgb * 0.24;
                s += uBackdrop.eval(c + float2( b, 0.0)).rgb * 0.11;
                s += uBackdrop.eval(c + float2(-b, 0.0)).rgb * 0.11;
                s += uBackdrop.eval(c + float2(0.0,  b)).rgb * 0.11;
                s += uBackdrop.eval(c + float2(0.0, -b)).rgb * 0.11;
                float d = b * 0.72;
                s += uBackdrop.eval(c + float2( d,  d)).rgb * 0.08;
                s += uBackdrop.eval(c + float2(-d,  d)).rgb * 0.08;
                s += uBackdrop.eval(c + float2( d, -d)).rgb * 0.08;
                s += uBackdrop.eval(c + float2(-d, -d)).rgb * 0.08;
                return s;
            }

            half4 main(float2 fragCoord) {
                float2 halfSize = uSize * 0.5;
                float2 p = fragCoord - halfSize;
                float r = min(uRadius, min(halfSize.x, halfSize.y));
                float d = sdPill(p, halfSize, r);
                float aa = smoothstep(0.8, -0.8, d);
                if (aa <= 0.001) return half4(0.0);

                float eps = 1.4;
                float gx = sdPill(p + float2(eps, 0.0), halfSize, r) - sdPill(p - float2(eps, 0.0), halfSize, r);
                float gy = sdPill(p + float2(0.0, eps), halfSize, r) - sdPill(p - float2(0.0, eps), halfSize, r);
                float2 grad = normalize(float2(gx, gy) + float2(1e-5));

                float bevel = 20.0;
                float distInside = clamp(-d, 0.0, bevel);
                float t = 1.0 - (distInside / bevel);

                float2 screenPos = uOffset + fragCoord;
                float2 refr = -grad * (30.0 * pow(t, 1.6));

                half3 bg;
                if (t > 0.45) {
                    bg = half3(
                        uBackdrop.eval(screenPos + refr * 0.85).r,
                        uBackdrop.eval(screenPos + refr).g,
                        uBackdrop.eval(screenPos + refr * 1.15).b
                    );
                } else {
                    bg = blur9(screenPos + refr, 11.0);
                }

                // Clear translucent daylight crystal glass (lets live refracted content shine through!)
                half3 col = mix(bg, half3(1.0, 1.0, 1.0), half(0.36 - t * 0.16));

                // Specular top-rim highlight & crisp Fresnel edge
                float rim = smoothstep(3.2, 0.3, distInside);
                float vy = fragCoord.y / max(uSize.y, 1.0);
                col += half3(rim * mix(0.68, 0.25, vy));
                col += half3(smoothstep(0.35, 0.0, vy) * 0.12);

                return half4(clamp(col, half3(0.0), half3(1.0)), half(aa));
            }
        """

        // REAL 3D Convex Water-Droplet Snell Refraction Lens over the active Tab!
        // Physically bends, magnifies, and disperses RGB on the icons & dock right underneath!
        private const val DROPLET_LENS_AGSL = """
            uniform shader uUnder;
            uniform float2 uOrigin;
            uniform float2 uSize;
            uniform float uRadius;
            uniform float uEnergy;

            float sdPill(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r);
                return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
            }

            half4 main(float2 fragCoord) {
                float2 local = fragCoord - uOrigin;
                float2 halfSize = uSize * 0.5;
                float2 p = local - halfSize;
                float r = min(uRadius, min(halfSize.x, halfSize.y));
                float d = sdPill(p, halfSize, r);
                float aa = smoothstep(0.8, -0.8, d);
                if (aa <= 0.001) return half4(0.0);

                float eps = 1.2;
                float gx = sdPill(p + float2(eps, 0.0), halfSize, r) - sdPill(p - float2(eps, 0.0), halfSize, r);
                float gy = sdPill(p + float2(0.0, eps), halfSize, r) - sdPill(p - float2(0.0, eps), halfSize, r);
                float2 grad = normalize(float2(gx, gy) + float2(1e-5));

                float bevel = 16.0;
                float distInside = clamp(-d, 0.0, bevel);
                float t = 1.0 - (distInside / bevel); // 1 at droplet rim, 0 at dome center
                float nz = sqrt(max(0.04, 1.0 - t * t * 0.92));
                float3 N = normalize(float3(grad * t * 0.96, nz));
                float3 V = float3(0.0, 0.0, 1.0);

                // Optical Convex Lens Magnification + Edge Snell's Law Bending!
                float mag = 0.09 + uEnergy * 0.08;
                float2 centerUv = uOrigin + halfSize;
                float2 magnifiedPos = centerUv + p * (1.0 - mag);
                float2 edgeBend = -grad * ((18.0 + uEnergy * 12.0) * pow(t, 2.0));

                // Cauchy RGB Chromatic Prism Split around the curved droplet wall
                float disp = 0.16 + uEnergy * 0.14;
                half rChan = uUnder.eval(magnifiedPos + edgeBend * (1.0 - disp)).r;
                half gChan = uUnder.eval(magnifiedPos + edgeBend).g;
                half bChan = uUnder.eval(magnifiedPos + edgeBend * (1.0 + disp)).b;
                half3 refracted = half3(rChan, gChan, bChan);

                // Schlick Fresnel grazing specular reflection
                float cosTheta = clamp(dot(N, V), 0.0, 1.0);
                float fresnel = 0.05 + 0.95 * pow(1.0 - cosTheta, 3.6);

                // Bright curved specular reflection crescent at top of droplet
                float3 L1 = normalize(float3(-0.30, -0.88, 0.36));
                float specTop = pow(max(dot(N, normalize(L1 + V)), 0.0), 14.0);
                float3 L2 = normalize(float3(0.45, 0.80, 0.38));
                float specBot = pow(max(dot(N, normalize(L2 + V)), 0.0), 10.0) * 0.55;

                // Subtle crystalline white glass tint (ultra-transparent so magnified icon stays razor crisp!)
                half3 col = mix(refracted, half3(1.0, 1.0, 1.0), half(0.14 + uEnergy * 0.06));
                float rimLine = smoothstep(2.6, 0.3, distInside);
                col += half3(specTop * 0.85 + specBot * 0.45);
                col = mix(col, half3(1.0), half(clamp(fresnel * 0.42 + rimLine * 0.58, 0.0, 0.85)));

                // Subtle dark inner caustic contrast on outer 1.2px so the droplet pops off the dock!
                float outerEdge = smoothstep(1.4, 0.0, distInside);
                col = mix(col, half3(0.42, 0.52, 0.68), half(outerEdge * 0.25));

                return half4(clamp(col, half3(0.0), half3(1.0)), half(aa));
            }
        """
    }
}
