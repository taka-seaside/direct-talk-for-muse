// SPDX-License-Identifier: Apache-2.0
// v0.37: louder PTT start cue and reply-wait thinking tone.
package directtest

import gg.neighbor.musedive.core.link.*
import java.io.File
import kotlin.math.abs

private var count37 = 0
private fun check37(name: String, block: () -> Unit) { block(); count37++; println("PASS v37 $name") }
private fun expect37(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    check37("start cue amplitude raised without clipping") {
        expect37(PttCuePcm.START_AMPLITUDE == 16000)
        val pcm = PttCuePcm.generate(PttCueKind.START)
        expect37(pcm.maxOf { abs(it.toInt()) } in 15998..16000)
        expect37(pcm.all { abs(it.toInt()) <= 16000 })
    }
    check37("start cue pre-roll and shape unchanged") {
        val pcm = PttCuePcm.generate(PttCueKind.START)
        expect37(PttCueKind.START.durationMs == 260 && pcm.size == 260 * 16)
        expect37(pcm.copyOfRange(0, 160 * 16).all { it.toInt() == 0 })
        expect37(pcm.first().toInt() == 0 && pcm.last().toInt() == 0)
    }
    check37("thinking tone amplitude raised but stays below cues") {
        expect37(PttThinkingTonePcm.AMPLITUDE == 2600)
        val pcm = PttThinkingTonePcm.generate()
        expect37(pcm.maxOf { abs(it.toInt()) } in 2500..2600)
        expect37(PttThinkingTonePcm.AMPLITUDE < PttCuePcm.COMPLETE_AMPLITUDE)
        expect37(pcm.first().toInt() == 0 && pcm.last().toInt() == 0)
    }
    check37("record end and complete amplitudes unchanged") {
        expect37(PttCuePcm.RECORD_END_AMPLITUDE == 9000)
        expect37(PttCuePcm.COMPLETE_AMPLITUDE == 3000)
    }
    check37("manifest version 39 and 14 permissions") {
        val m = File("AndroidManifest.xml").readText()
        expect37("versionCode=\"44\"" in m && "versionName=\"0.44\"" in m)
        expect37(m.split("uses-permission").size - 1 == 14)
        expect37("direct-talk-v0.44.apk" in File("build.sh").readText())
    }
    println("V37 checks: $count37")
}
