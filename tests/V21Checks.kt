package directtest

import gg.neighbor.musedive.core.ui.CompactMainLayout
import gg.neighbor.musedive.core.ui.mainLayoutTier
import gg.neighbor.musedive.core.ui.orbGeometry
import java.io.File

// v0.21 quick cover-orb fix: window-height tier, short fixed rows, wiring.
fun main() {
    var n = 0
    fun check(name: String, cond: Boolean) {
        check(cond) { name }; n++; println("PASS v21 $name")
    }
    // Window height wins over a tall (main-display) configuration: the field case.
    check("window 320 config 915 is short tier", mainLayoutTier(320, 915) == 2)
    check("window 399 config 915 is short tier", mainLayoutTier(399, 915) == 2)
    check("window 400 boundary short", mainLayoutTier(400, 915) == 2)
    check("window 401 compact", mainLayoutTier(401, 915) == 1)
    check("window 520 boundary compact", mainLayoutTier(520, 915) == 1)
    check("window 521 normal", mainLayoutTier(521, 915) == 0)
    check("window 915 normal", mainLayoutTier(915, 915) == 0)
    check("unmeasured window falls back to config short", mainLayoutTier(0, 399) == 2)
    check("unmeasured window falls back to config normal", mainLayoutTier(0, 915) == 0)
    check("short fixed rows are 195dp", CompactMainLayout.SHORT_FIXED_HEIGHT_DP == 195)
    check("short slot at 320dp window", CompactMainLayout.shortOrbSlotHeightDp(320) == 125)
    check("short slot beats compact slot at 320dp",
        CompactMainLayout.shortOrbSlotHeightDp(320) > CompactMainLayout.orbSlotHeightDp(320))
    // Inner orb diameter at a 337dp-wide, 320dp-tall cover window, density 2.625.
    val slotPx = CompactMainLayout.shortOrbSlotHeightDp(320) * 2.625f
    val innerDp = orbGeometry(337f * 2.625f, slotPx, 2.625f, 2.625f, compact = true)
        .innerRadius * 2 / 2.625f
    check("short-tier inner orb about 110dp at 320dp window", innerDp in 105f..115f)
    val main = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    check("tier uses actual window height", "mainLayoutTier(windowHeightDp()" in main)
    check("resize rebuild listener present", "addOnLayoutChangeListener" in main)
    check("layout diag readout removed in v0.22", "layoutDiag" !in main && "updateLayoutDiag" !in main)
    println("V21 checks done: $n")
}
