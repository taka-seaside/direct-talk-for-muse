// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.views

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.Switch
import gg.neighbor.musedive.core.ui.Surface

object UiTokens {
    val canvas = Color.parseColor("#F7F8FC")
    val white = Color.WHITE
    val ink = Color.parseColor("#0A2A5E")
    val secondary = Color.parseColor("#596273")
    val border = Color.parseColor("#330A2A5E")
    val track = Color.parseColor("#DFE3EA")
    val switchOffTrack = Color.parseColor("#98A2B3")
    val switchOffTrackDisabled = Color.parseColor("#C3CAD6")
    val switchOnTrackDisabled = Color.parseColor("#2A3F66")
    val accentColor = Color.parseColor("#2F5D62")
    val dark = Color.parseColor("#0B0E14")
    val cobalt = accentColor
    val violet = Color.parseColor("#7C7FE0")
    val cyan = Color.parseColor("#5FB8D6")
    val glass = Color.parseColor("#14FFFFFF")
    val glassBorder = Color.parseColor("#24FFFFFF")
    val live = accentColor
    val redLight = Color.parseColor("#D8A0A6")
    val redInk = Color.parseColor("#B4232C")
    val redDark = Color.parseColor("#55FCA5A5")
    val redText = Color.parseColor("#FCA5A5")
    val warn = Color.parseColor("#421727")
    val slate = Color.parseColor("#222E40")
    val aurora = Color.parseColor("#18204B")
    val subtleDark = Color.parseColor("#B8C0CC")
    val orbLightTop = Color.parseColor("#123A75")
    val orbAuroraTop = Color.parseColor("#2E4A8F")
    val orbAuroraBottom = Color.parseColor("#18204B")
    val orbWarnTop = Color.parseColor("#8F2E3A")
    val transparent = Color.TRANSPARENT
    /** ON must read as ON even while the switch is disabled (grace/pending/
     *  recording grey the whole control out): checked stays ink-dark in
     *  both enabled states, unchecked stays a distinguishable grey.
     *  v0.39: the stock Material track drawable carries its own state
     *  alpha (checked renders at roughly 30%), so tinting it ink still
     *  looked pale grey on device. Use opaque hand-drawn track/thumb
     *  drawables in the existing ink/grey/white palette instead; no new
     *  colour is introduced.
     *  v0.40: keep the opaque colours but restore the stock geometry.
     *  The platform switch_track_material is a 14dp-high pill (7dp
     *  radius) inset 4dp at both ends, with the round thumb overhanging
     *  it vertically. The v0.39 52x32dp track swallowed the 24dp thumb
     *  and read as a fat ellipse on device. */
    fun switchTrackDrawable(context: Context) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked, android.R.attr.state_enabled), SwitchTrackDrawable(context, ink))
        addState(intArrayOf(android.R.attr.state_checked), SwitchTrackDrawable(context, switchOnTrackDisabled))
        addState(intArrayOf(android.R.attr.state_enabled), SwitchTrackDrawable(context, switchOffTrack))
        addState(intArrayOf(), SwitchTrackDrawable(context, switchOffTrackDisabled))
    }
    fun switchThumbDrawable(context: Context) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_enabled), SwitchThumbDrawable(context, switchOffTrack))
        addState(intArrayOf(), SwitchThumbDrawable(context, switchOffTrackDisabled))
    }
    /** v0.41: Switch hands the track the full switch bounds (thumb-height
     *  tall), so a plain inset shape stretches vertically and its 7dp
     *  corners stop being semicircles -- the square-cut frame seen on
     *  device in v0.40. Draw the 14dp pill centred in whatever bounds
     *  arrive instead: height and end radius stay 7dp-radius semicircles
     *  regardless of bounds height. Padding stays zero so the thumb's
     *  scroll range lets it overhang the pill ends like the stock switch
     *  instead of ending flush (and looking clipped) at the track edge. */
    private class SwitchTrackDrawable(context: Context, color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; alpha = 255 }
        private val endInset = dp(context, 4).toFloat()
        private val pillHeight = dp(context, 14).toFloat()
        private val intrinsicW = dp(context, 52)
        private val intrinsicH = dp(context, 24)
        override fun draw(canvas: Canvas) {
            val b = bounds
            val height = minOf(pillHeight, b.height().toFloat())
            val top = b.exactCenterY() - height / 2f
            val rect = RectF(b.left + endInset, top, b.right - endInset, top + height)
            canvas.drawRoundRect(rect, height / 2f, height / 2f, paint)
        }
        override fun getIntrinsicWidth() = intrinsicW
        override fun getIntrinsicHeight() = intrinsicH
        override fun getPadding(padding: Rect): Boolean { padding.set(0, 0, 0, 0); return false }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    /** Thumb is always a 24dp circle centred in its bounds, never an
     *  ellipse stretched to a taller switch height. */
    private class SwitchThumbDrawable(context: Context, stroke: Int) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = white; alpha = 255 }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stroke; alpha = 255; style = Paint.Style.STROKE
            strokeWidth = dp(context, 1).toFloat()
        }
        private val diameter = dp(context, 24).toFloat()
        private val intrinsic = dp(context, 24)
        override fun draw(canvas: Canvas) {
            val b = bounds
            val d = minOf(diameter, b.width().toFloat(), b.height().toFloat())
            val cx = b.exactCenterX(); val cy = b.exactCenterY()
            canvas.drawCircle(cx, cy, d / 2f, fill)
            canvas.drawCircle(cx, cy, d / 2f - ring.strokeWidth / 2f, ring)
        }
        override fun getIntrinsicWidth() = intrinsic
        override fun getIntrinsicHeight() = intrinsic
        override fun setAlpha(alpha: Int) { fill.alpha = alpha; ring.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { fill.colorFilter = colorFilter; ring.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
    fun applySwitchStyle(switch: Switch) {
        switch.trackDrawable = switchTrackDrawable(switch.context)
        switch.thumbDrawable = switchThumbDrawable(switch.context)
        switch.alpha = 1f
    }
    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    fun pill(context: Context, color: Int, borderColor: Int = transparent, radius: Int = 999, strokeDp: Int = 1) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(context, radius).toFloat()
        setStroke(dp(context, strokeDp), borderColor)
    }
    fun background(surface: Surface) = GradientDrawable(GradientDrawable.Orientation.TL_BR,
        when (surface) { Surface.LIGHT -> intArrayOf(canvas, canvas); Surface.AURORA_WARN -> intArrayOf(dark, warn, dark); Surface.AURORA_MUTED -> intArrayOf(dark, slate, dark); Surface.AURORA -> intArrayOf(dark, aurora, dark) })
    fun accent(surface: Surface, thinking: Boolean = false) = when (surface) { Surface.LIGHT -> ink; Surface.AURORA_WARN -> redText; Surface.AURORA_MUTED -> subtleDark; else -> if (thinking) violet else cyan }
}
