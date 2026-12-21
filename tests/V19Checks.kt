// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

private var count19 = 0
private fun v19(name: String, block: () -> Unit) {
    try { block() } catch (e: Throwable) { throw AssertionError("v19 $name", e) }
    count19++; println("PASS v19 $name")
}
private fun near19(actual: Float, expected: Float, tolerance: Float = .001f) {
    check(abs(actual - expected) <= tolerance) { "expected=$expected actual=$actual" }
}

fun main() {
    v19("fixed rows include all four margins and orb end gap") {
        check(CompactMainLayout.FIXED_HEIGHT_DP == 219)
        check(248 - CompactMainLayout.FIXED_HEIGHT_DP == 29)
        check(CompactMainLayout.HORIZONTAL_PADDING_DP == 12)
        check(CompactMainLayout.VERTICAL_PADDING_DP == 4)
        check(CompactMainLayout.HEADER_HEIGHT_DP == 48 && CompactMainLayout.MODE_HEIGHT_DP == 40)
        check(CompactMainLayout.AUTO_HEIGHT_DP == 48 && CompactMainLayout.AUTO_VERTICAL_PADDING_DP == 0)
        check(CompactMainLayout.SWITCH_HEIGHT_DP == 48 && CompactMainLayout.END_HEIGHT_DP == 56)
        check(CompactMainLayout.ROW_MARGIN_DP == 4 && CompactMainLayout.ORB_BOTTOM_MARGIN_DP == 3)
    }
    for ((height, slot) in listOf(399 to 180, 319 to 100, 520 to 301)) v19("slot $height") {
        check(CompactMainLayout.orbSlotHeightDp(height) == slot)
    }
    for (height in listOf(-1, 0, 1, 200, 218, 219)) v19("exhausted viewport $height") {
        val slot = CompactMainLayout.orbSlotHeightDp(height)
        check(slot == 0)
        check(orbGeometry(337f, slot.toFloat(), 1f, 2f, true) == OrbGeometry(0f, 0f, 0f, 0f))
    }
    // The first design draft's arithmetic was corrected to R87 during implementation
    // and is already reflected in section 10.2. R125 applies to 280x520 instead.
    data class Expected(val width: Int, val height: Int, val slot: Int, val radius: Float, val diameter: Float)
    val expected = listOf(Expected(361, 399, 180, 87f, 160.08f),
        Expected(361, 319, 100, 47f, 86.37681f), Expected(361, 520, 301, 135f, 248.4f),
        Expected(280, 399, 180, 87f, 160.08f), Expected(800, 360, 141, 67.5f, 124.2f),
        Expected(280, 520, 301, 125f, 230f))
    for (e in expected) v19("expected viewport ${e.width}x${e.height}") {
        val slot = CompactMainLayout.orbSlotHeightDp(e.height)
        check(slot == e.slot)
        val g = orbGeometry((e.width - 24).toFloat(), slot.toFloat(), 1f, 1f, true)
        near19(g.radius, e.radius); near19(g.innerRadius * 2, e.diameter)
    }
    for ((height, oldDiameter) in listOf(399 to 125.1f, 319 to 53.1f, 520 to 234f)) v19("enlarged not regressed $height") {
        val old = orbGeometry(337f, (height - 248).toFloat(), 1f, 1f)
        val current = orbGeometry(337f, CompactMainLayout.orbSlotHeightDp(height).toFloat(), 1f, 1f, true)
        near19(old.innerRadius * 2, oldDiameter)
        check(current.innerRadius > old.innerRadius)
    }
    val sizes = listOf(0f to 0f, 0f to 180f, 337f to 0f, 1f to 1f,
        337f to 6f, 337f to 7f, 337f to 10f, 337f to 100f, 337f to 180f,
        337f to 301f, 256f to 301f, 776f to 141f)
    for ((w, h) in sizes) for (density in listOf(1f, 1.25f, 2f, 2.625f, 3f))
        for (fontScale in listOf(1f, 1.3f, 2f)) v19("compact clearance ${w}x$h density=$density font=$fontScale") {
            val scaledDensity = density * fontScale
            val g = orbGeometry(w * density, h * density, density, scaledDensity, true)
            check(listOf(g.radius, g.innerRadius, g.labelPx, g.subPx).all { it.isFinite() && it >= 0f })
            check(g.radius <= 135f * density && g.innerRadius <= g.radius * .92f)
            check(g.labelPx <= g.radius * .24f && g.subPx <= g.radius * .17f)
            check(g.labelPx <= 27 * scaledDensity && g.subPx <= 17 * scaledDensity)
            if (g.radius > 0f) {
                // Renderer skips a collapsed ring, and uses exact 3*density stroke width.
                check(g.radius + 1.5f * density <= minOf(w, h) * density / 2)
                check(minOf(w, h) * density / 2 - g.radius - 1.5f * density >= 1.5f * density - .001f)
                if (g.innerRadius > 0f) {
                    val gap = g.radius - 1.5f * density - g.innerRadius * 1.035f
                    check(gap >= .8f * density - .001f)
                    check(g.innerRadius * 1.035f < g.radius - 1.5f * density)
                }
            } else check(g.innerRadius == 0f && g.labelPx == 0f && g.subPx == 0f)
        }
    for (height in listOf(11f, 102f, 103f)) for (density in listOf(1f, 2.625f))
        v19("inner radius boundary h=$height density=$density") {
            val g = orbGeometry(337 * density, height * density, density, density, true)
            val clearance = (g.radius - 2.3f * density) / 1.035f
            check(g.innerRadius > 0f)
            if (height <= 102f) {
                near19(g.innerRadius, clearance)
                check(g.innerRadius < g.radius * .92f)
            } else {
                near19(g.innerRadius, g.radius * .92f)
                check(g.innerRadius < clearance)
            }
            check(g.radius - 1.5f * density - g.innerRadius * 1.035f >= .8f * density - .001f)
        }
    for (font in listOf(.5f, 1f)) for (density in listOf(1f, 2.625f))
        v19("font upper clamps density=$density font=$font") {
            val scaledDensity = density * font
            val g = orbGeometry(500 * density, 500 * density, density, scaledDensity, true)
            near19(g.labelPx, 27 * scaledDensity); near19(g.subPx, 17 * scaledDensity)
            check(g.labelPx < g.radius * .24f && g.subPx < g.radius * .17f)
        }
    for (compact in listOf(false, true)) {
        for (field in 0..3) for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY))
            v19("invalid geometry field=$field value=$invalid compact=$compact") {
                val args = floatArrayOf(337f, 180f, 1f, 1f)
                args[field] = invalid
                check(orbGeometry(args[0], args[1], args[2], args[3], compact) == OrbGeometry(0f, 0f, 0f, 0f))
            }
        for (field in 2..3) for (invalid in listOf(0f, -1f))
            v19("nonpositive density field=$field value=$invalid compact=$compact") {
                val args = floatArrayOf(337f, 180f, 1f, 1f)
                args[field] = invalid
                check(orbGeometry(args[0], args[1], args[2], args[3], compact) == OrbGeometry(0f, 0f, 0f, 0f))
            }
        for ((w, h) in listOf(-1f to 180f, 337f to -1f)) v19("negative dimension ${w}x$h compact=$compact") {
            check(orbGeometry(w, h, 1f, 1f, compact) == OrbGeometry(0f, 0f, 0f, 0f))
        }
    }
    for (slot in listOf(100f, 141f, 180f, 301f)) for (font in listOf(1f, 1.3f, 2f)) v19("subtitle chord slot=$slot font=$font") {
        val g = orbGeometry(337f, slot, 1f, font, true)
        val bottom = g.radius * .32f
        val chord = 2 * sqrt(g.innerRadius * g.innerRadius - bottom * bottom)
        check(g.radius * 1.30f < chord)
        // Synthesized measured widths model short and long route names without real data.
        for (measured in listOf(0f, g.radius, 2 * g.radius, 1000f * font)) {
            val scale = orbTextWidthScale(measured, g.radius * 1.30f)
            check(scale.isFinite() && scale in 0f..1f)
            check(measured * scale <= g.radius * 1.30f + .001f)
            check(measured * scale <= chord)
        }
    }
    for ((measured, allowed, expectedScale) in listOf(Triple(0f, 0f, 1f), Triple(0f, 100f, 1f),
        Triple(100f, 0f, 0f), Triple(100f, 100f, 1f), Triple(80f, 100f, 1f),
        Triple(200f, 100f, .5f), Triple(100f, -1f, 0f), Triple(-1f, 100f, 1f),
        Triple(Float.NaN, 100f, 0f), Triple(Float.POSITIVE_INFINITY, 100f, 0f),
        Triple(Float.NEGATIVE_INFINITY, 100f, 0f), Triple(100f, Float.NaN, 0f),
        Triple(100f, Float.POSITIVE_INFINITY, 0f), Triple(100f, Float.NEGATIVE_INFINITY, 0f))) v19("text scale $measured allowance=$allowed") {
        near19(orbTextWidthScale(measured, allowed), expectedScale)
    }
    for (width in listOf(0, 280, 361, 800)) for (height in listOf(0, 1, 219, 319, 520, 521)) v19("boundary ${width}x$height") {
        check(isCompactMainLayout(width, height) == (height in 1..520))
    }
    for ((w, h) in sizes + listOf(360f to 521f, 360f to 750f, 600f to 900f))
        for (font in listOf(1f, 1.3f, 2f)) v19("normal unchanged ${w}x$h font=$font") {
            val r = (minOf(w * 2, h * 2) / 2 - 12).coerceIn(0f, 380f)
            val old = OrbGeometry(r, r * .90f, minOf(54 * font, r * .21f), minOf(34 * font, r * .15f))
            check(orbGeometry(w * 2, h * 2, 2f, 2 * font) == old)
            check(orbGeometry(w * 2, h * 2, 2f, 2 * font, false) == old)
        }
    for (font in listOf(1f, 1.3f, 2f)) v19("round trip and 520 521 restoration font=$font") {
        val heights = listOf(399, 750, 319, 521, 520, 521, 399)
        val reference = heights.distinct().associateWith { height ->
            val compact = isCompactMainLayout(361, height)
            val slot = if (compact) CompactMainLayout.orbSlotHeightDp(height).toFloat() else 340f
            orbGeometry(337f, slot, 1f, font, compact)
        }
        repeat(3) {
            for (height in heights) {
                val compact = isCompactMainLayout(361, height)
                val slot = if (compact) CompactMainLayout.orbSlotHeightDp(height).toFloat() else 340f
                check(orbGeometry(337f, slot, 1f, font, compact) == reference[height])
                check(CompactMainLayout.FIXED_HEIGHT_DP == 219)
            }
        }
    }

    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    val main = activity.substringAfter("private fun buildMain() {").substringBefore("private fun scrollPage")
    val views = File("src/gg/neighbor/musedive/views/CallViews.kt").readText()
    val orb = views.substringAfter("class OrbRingView")
    val capsule = views.substringAfter("class StateCapsule").substringBefore("class EndCallButton")
    v19("rebuild creates fresh compact flags and auto sized views") {
        check("val tier = currentLayoutTier(); builtTier = tier" in main)
        check("mainLayoutTier(windowHeightDp()" in activity)
        for (fresh in listOf("main = column()", "capsule = StateCapsule(this, compact)",
            "settings = button(\"設定\")", "autoCard = LinearLayout(this)",
            "autoLabel = label(\"自動開始・自動終了\", 14f)", "orb = OrbRingView(this, compact)")) check(fresh in main)
        check("private val compact: Boolean = false" in views)
        check("scaledDensity, compact)" in orb)
        check("compact: Boolean = false" in capsule)
    }
    v19("all compact budget constants wired once without literal duplicate budgets") {
        for (name in listOf("HORIZONTAL_PADDING_DP", "VERTICAL_PADDING_DP", "HEADER_HEIGHT_DP",
            "MODE_HEIGHT_DP", "AUTO_HEIGHT_DP", "SWITCH_HEIGHT_DP", "AUTO_VERTICAL_PADDING_DP",
            "ROW_MARGIN_DP", "ORB_BOTTOM_MARGIN_DP", "END_HEIGHT_DP")) check("CompactMainLayout.$name" in main)
        check("CompactMainLayout.SHORT_ROW_MARGIN_DP" in main)
        check(Regex("main\\.item\\([^\\n]*rowMarginDp\\)").findAll(main).count() == 3)
        check("SHORT_MODE_HEIGHT_DP" in main)
        check("if (compact) dp(CompactMainLayout.AUTO_HEIGHT_DP) else -2" in main)
        check("bottomMargin = dp(CompactMainLayout.ORB_BOTTOM_MARGIN_DP)" in main)
        check("if (compact) dp(CompactMainLayout.END_HEIGHT_DP) else twoLineSlot(14, 24, 56)" in main)
    }
    val capsuleCompact = capsule.substringAfter("if (compact) {").substringBefore("}")
    val settings = main.substringAfter("settings = button").substringBefore("val topSlot")
    val settingsCompact = settings.substringAfter("if (compact) {").substringBefore("}")
    val label = main.substringAfter("autoLabel = label").substringBefore("autoInfo = Button")
    val labelLayout = main.substringAfter("autoCard.addView(autoLabel,").substringBefore("autoCard.addView(autoInfo,")
    v19("capsule compact parent height specified independently") {
        val capsuleLayout = main.substringAfter("header.addView(capsule,").substringBefore("settings = button")
        check("LinearLayout.LayoutParams(0, if (compact) -1 else -2, 1f)" in capsuleLayout)
        check("main.item(header, if (compact) dp(headerHeightDp) else twoLineSlot(13, 16, 56), rowMarginDp)" in main)
    }
    v19("capsule compact padding two lines ellipsize and dp auto size") {
        check("textSize = 13f; maxLines = 2" in capsule)
        check("setPadding(UiTokens.dp(context, 14), UiTokens.dp(context, 2), UiTokens.dp(context, 14), UiTokens.dp(context, 2))" in capsuleCompact)
        check("ellipsize = TextUtils.TruncateAt.END" in capsuleCompact)
        check("setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, android.util.TypedValue.COMPLEX_UNIT_DIP)" in capsuleCompact)
        val normal = capsule.substringBefore("if (compact) {")
        check("setPadding(UiTokens.dp(context, 14), UiTokens.dp(context, 6), UiTokens.dp(context, 14), UiTokens.dp(context, 6))" in normal)
        check("ellipsize" !in normal && "setAutoSize" !in normal)
    }
    v19("settings compact width height padding single line and accessibility") {
        check("setPadding(dp(6), dp(4), dp(6), dp(4))" in settingsCompact)
        check("maxLines = 1; ellipsize = TextUtils.TruncateAt.END; contentDescription = text" in settingsCompact)
        check("setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)" in settingsCompact)
        check("LinearLayout.LayoutParams(dp(if (compact) 64 else 72), if (compact) dp(headerHeightDp) else -2)" in settings)
        val normalButton = activity.substringAfter("private fun button(").substringBefore("private fun LinearLayout.item")
        check("setPadding(dp(16), dp(8), dp(16), dp(8))" in normalButton)
        check("maxLines" !in normalButton && "ellipsize" !in normalButton && "setAutoSize" !in normalButton)
    }
    v19("auto label compact height specified independently") {
        check("LinearLayout.LayoutParams(0, if (compact) -1 else -2, 1f)" in labelLayout)
        check("main.item(autoCard, if (compact) dp(CompactMainLayout.AUTO_HEIGHT_DP) else -2, rowMarginDp)" in main)
    }
    v19("auto label compact padding single line ellipsize and accessibility") {
        check("setPadding(0, 0, 0, 0)" in label)
        check("if (compact) {" in label && "maxLines = 1; ellipsize = TextUtils.TruncateAt.END; contentDescription = text" in label)
        check("setAutoSizeTextTypeUniformWithConfiguration(11, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)" in label)
    }
    // Extract the configured sizes/paddings so arithmetic stays tied to the View wiring.
    val autoSizePattern = Regex("setAutoSizeTextTypeUniformWithConfiguration\\((\\d+), (\\d+), 1,")
    val capsuleMaxDp = autoSizePattern.find(capsuleCompact)!!.groupValues[2].toFloat()
    val capsuleVerticalDp = Regex("UiTokens.dp\\(context, (\\d+)\\)").findAll(capsuleCompact).map { it.groupValues[1].toFloat() }.toList()
    val settingsMinSp = autoSizePattern.find(settingsCompact)!!.groupValues[1].toFloat()
    val settingsPaddingDp = Regex("dp\\((\\d+)\\)").findAll(settingsCompact).map { it.groupValues[1].toFloat() }.toList()
    val settingsWidthDp = Regex("dp\\(if \\(compact\\) (\\d+) else").find(settings)!!.groupValues[1].toFloat()
    for (fontScale in listOf(1f, 1.3f, 1.5f, 2f)) {
        v19("capsule two line header fit font=$fontScale") {
            // DIP autoSize is independent of fontScale; even its maximum fits.
            val required = 2 * capsuleMaxDp * 1.3f + capsuleVerticalDp[1] + capsuleVerticalDp[3]
            near19(required, 40.4f)
            check(required <= CompactMainLayout.HEADER_HEIGHT_DP)
            if (fontScale >= 1.5f) check(2 * 10 * fontScale * 1.3f + 12 > CompactMainLayout.HEADER_HEIGHT_DP)
        }
        v19("settings single line header fit font=$fontScale") {
            val emDp = settingsMinSp * fontScale
            val availableWidth = settingsWidthDp - settingsPaddingDp[0] - settingsPaddingDp[2]
            val availableHeight = CompactMainLayout.HEADER_HEIGHT_DP - settingsPaddingDp[1] - settingsPaddingDp[3]
            near19(availableWidth, 52f); near19(availableHeight, 40f)
            check(2 * emDp <= availableWidth && 1.3f * emDp <= availableHeight)
            if (fontScale >= 1.5f) check(2 * emDp > settingsWidthDp - 32)
        }
    }
    v19("normal layout paddings margins slots and text preserved") {
        check("else setPadding(dp(20), dp(12), dp(20), dp(12))" in main)
        check("else twoLineSlot(13, 16, 56), rowMarginDp)" in main)
        check("compact -> CompactMainLayout.MODE_HEIGHT_DP" in main && "else -> 48" in main)
        check("CompactMainLayout.AUTO_VERTICAL_PADDING_DP) else dp(4)" in main)
        check("main.addView(orb, LinearLayout.LayoutParams(-1, 0, 1f))" in main)
        check("main.item(operationSlot, dp(48))" in main)
        check("if (!compact) main.item(aux, twoLineSlot(13, 4, 48))" in main)
        check("if (!compact) main.addView(strip, LinearLayout.LayoutParams(-1, diagnosticHeight + dp(52)))" in main)
        check("bottomMarginDp: Int = 8" in activity)
        check("minHeight = UiTokens.dp(context, 56); textSize = 14f; maxLines = 1" in views)
    }
    v19("compact fractional stroke zero radius and subtitle isolation") {
        check("if (compact && radius <= 0f) return" in orb)
        check("if (compact) 3f * resources.displayMetrics.density else UiTokens.dp(context, 3).toFloat()" in orb)
        check("if (compact) paint.textSize *= orbTextWidthScale(paint.measureText(s.orbSub), radius * 1.30f)" in orb)
        check("if (labelWidth > radius * 1.48f) paint.textSize *= radius * 1.48f / labelWidth" in orb)
        check("cy + radius * .28f" in orb && "geometry.innerRadius * pulse" in orb)
        check("contentDescription = \"\${value.orbLabel}、\${value.orbSub}\"" in orb)
    }
    v19("compact zero inner radius skips both text draws") {
        val afterInnerCircle = orb.substringAfter("canvas.drawCircle(cx, cy, geometry.innerRadius * pulse, paint)")
        check("if (compact && geometry.innerRadius <= 0f) return" in afterInnerCircle.substringBefore("canvas.drawText"))
        check(afterInnerCircle.indexOf("if (compact && geometry.innerRadius <= 0f) return") < afterInnerCircle.indexOf("paint.measureText"))
        check(Regex("canvas.drawText").findAll(afterInnerCircle).count() == 2)
        val degenerate = orbGeometry(337f, 10f, 1f, 1f, true)
        check(degenerate.radius > 0f && degenerate.innerRadius == 0f)
    }
    v19("state changes keep fixed slots and existing overlays") {
        check("orbSlot.addView(extend, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM)" in main)
        check("orbSlot.addView(pttControls, FrameLayout.LayoutParams(-1, dp(48), Gravity.BOTTOM)" in main)
        check(Regex("marginStart = dp\\(24\\); marginEnd = dp\\(24\\); bottomMargin = dp\\(4\\)").findAll(main).count() == 2)
        val render = activity.substringAfter("private fun render()").substringBefore("Screen.SETTINGS ->")
        check("layoutParams =" !in render && "setPadding(" !in render)
        val geometry = orb.substringAfter("val geometry = orbGeometry").substringBefore("val accent")
        check("state" !in geometry && !Regex("\\bs\\.").containsMatchIn(geometry))
    }
    println("V19 checks done: $count19")
}
