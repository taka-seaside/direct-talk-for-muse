// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.TextView
import gg.neighbor.musedive.core.ui.*
import kotlin.math.*

class StateCapsule(context: Context, compact: Boolean = false) : TextView(context) {
    init {
        gravity = Gravity.CENTER_VERTICAL; textSize = 13f; maxLines = 2
        setPadding(UiTokens.dp(context, 14), UiTokens.dp(context, 6), UiTokens.dp(context, 14), UiTokens.dp(context, 6))
        minHeight = UiTokens.dp(context, 48); fontFeatureSettings = "tnum"
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        if (compact) {
            setPadding(UiTokens.dp(context, 14), UiTokens.dp(context, 2), UiTokens.dp(context, 14), UiTokens.dp(context, 2))
            ellipsize = TextUtils.TruncateAt.END
            setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, android.util.TypedValue.COMPLEX_UNIT_DIP)
        }
    }
    fun render(state: UiState) {
        if (text.toString() != state.capsuleText) text = state.capsuleText
        val light = state.surface == Surface.LIGHT
        setTextColor(if (light) UiTokens.secondary else UiTokens.subtleDark)
        background = UiTokens.pill(context, if (light) UiTokens.white else UiTokens.glass,
            if (light) UiTokens.border else UiTokens.glassBorder)
    }
}
class EndCallButton(context: Context) : Button(context) {
    init { isAllCaps = false; minHeight = UiTokens.dp(context, 56); textSize = 14f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    fun render(state: UiState) {
        text = state.endLabel; isEnabled = state.endEnabled
        val light = state.surface == Surface.LIGHT
        setTextColor(if (light) UiTokens.redInk else UiTokens.redText)
        background = UiTokens.pill(context, UiTokens.transparent, if (light) UiTokens.redLight else UiTokens.redDark)
        alpha = if (isEnabled) 1f else .45f
    }
}
/** Reusable capsule/orb/end trio; ring geometry scales to the actual free container size. */
class OrbRingView(context: Context, private val compact: Boolean = false) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var state: UiState? = null
    private var running = false
    private var animator: ValueAnimator? = null
    private var motionKey: Pair<RingStyle, Boolean>? = null
    private var cycle = 0f
    init {
        isClickable = true; isFocusable = true
        minimumHeight = UiTokens.dp(context, 96)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    fun render(value: UiState) {
        if (state == value) return
        state = value; isEnabled = value.orbEnabled
        contentDescription = "${value.orbLabel}、${value.orbSub}"
        updateMotion(); invalidate()
    }
    fun setRunning(value: Boolean) { if (running != value) { running = value; updateMotion() } }
    private fun updateMotion() {
        val s = state ?: return
        val key = if (running) s.ringStyle to s.breathing else RingStyle.NONE to false
        if (motionKey == key) return
        motionKey = key; animator?.cancel(); animator = null
        if (key.first != RingStyle.DASHED_SPIN && !key.second) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 6000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { cycle = it.animatedValue as Float; invalidate() }; start()
        }
    }
    override fun onDetachedFromWindow() { animator?.cancel(); animator = null; motionKey = null; super.onDetachedFromWindow() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = state ?: return
        val cx = width / 2f; val cy = height / 2f
        val geometry = orbGeometry(width.toFloat(), height.toFloat(), resources.displayMetrics.density, resources.displayMetrics.scaledDensity, compact)
        val radius = geometry.radius
        if (compact && radius <= 0f) return
        val accent = if (s.pttRecording) UiTokens.redInk else if (s.capsuleText.startsWith("接続中")) UiTokens.accentColor else UiTokens.accent(s.surface, s.breathing)
        paint.style = Paint.Style.STROKE
        // Match the compact clearance formula even at fractional pixel densities.
        paint.strokeWidth = if (compact) 3f * resources.displayMetrics.density else UiTokens.dp(context, 3).toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = if (s.surface == Surface.LIGHT) UiTokens.border else UiTokens.glassBorder
        paint.pathEffect = null; canvas.drawCircle(cx, cy, radius, paint)
        if (s.ringStyle != RingStyle.NONE) {
            paint.color = accent
            if (s.ringStyle == RingStyle.DASHED || s.ringStyle == RingStyle.DASHED_SPIN)
                paint.pathEffect = DashPathEffect(floatArrayOf(UiTokens.dp(context, 3).toFloat(), UiTokens.dp(context, 9).toFloat()), 0f)
            canvas.save(); if (s.ringStyle == RingStyle.DASHED_SPIN) canvas.rotate(cycle * 360, cx, cy)
            canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, -90f, 360f * s.ringProgress, false, paint)
            canvas.restore(); paint.pathEffect = null
        }
        paint.style = Paint.Style.FILL
        // The translucent ring color must not wash out the orb gradient.
        paint.alpha = 255
        val pulse = if (s.breathing) 1f + .035f * ((1 - cos(cycle * 4 * PI)) / 2).toFloat() else 1f
        val orbRadius = geometry.innerRadius * pulse
        val (orbTop, orbBottom) = when (s.surface) {
            Surface.LIGHT -> if (s.pttRecording) UiTokens.orbWarnTop to UiTokens.redInk else UiTokens.orbLightTop to UiTokens.ink
            Surface.AURORA_WARN -> UiTokens.orbWarnTop to UiTokens.warn
            Surface.AURORA_MUTED -> UiTokens.slate to UiTokens.dark
            else -> UiTokens.orbAuroraTop to UiTokens.orbAuroraBottom
        }
        paint.shader = if (orbRadius > 0f) RadialGradient(cx - orbRadius * .3f, cy - orbRadius * .35f,
            orbRadius * 1.25f, orbTop, orbBottom, Shader.TileMode.CLAMP) else null
        canvas.drawCircle(cx, cy, orbRadius, paint)
        paint.shader = null
        if (compact && geometry.innerRadius <= 0f) return
        paint.color = UiTokens.white
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = geometry.labelPx
        val labelWidth = paint.measureText(s.orbLabel)
        if (labelWidth > radius * 1.48f) paint.textSize *= radius * 1.48f / labelWidth
        canvas.drawText(s.orbLabel, cx, cy - (paint.ascent() + paint.descent()) / 2 - radius * .07f, paint)
        paint.textSize = geometry.subPx
        if (compact) paint.textSize *= orbTextWidthScale(paint.measureText(s.orbSub), radius * 1.30f)
        canvas.drawText(s.orbSub, cx, cy + radius * .28f, paint)
    }
}
