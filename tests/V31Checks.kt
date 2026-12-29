// SPDX-License-Identifier: Apache-2.0
// v0.31: audio-route stabilization. Longer Bluetooth acquisition with
// retries and classified diagnostics, start-cue pre-roll, reply-stall
// detection, and sustained-input barge-in (a cough must not fire).
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.ui.*
import java.io.File
import kotlin.math.abs

private var count31 = 0
private fun check31(name: String, block: () -> Unit) { block(); count31++; println("PASS v31 $name") }
private fun expect31(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    check31("bluetooth acquisition budget and retry cadence") {
        expect31(PttCaptureTiming.BT_TOTAL_MS == 6_000L)
        expect31(PttCaptureTiming.BT_RETRY_MS in 100L..500L)
        expect31(PttCaptureTiming.routeDeadline(0, 0) == 6_000L)
        expect31(PttCaptureTiming.routeDeadline(0, 5_900) == 6_900L)
        expect31(PttCaptureTiming.CUE_SETTLE_MS in 100L..300L)
    }
    check31("adapter retries acquisition instead of instant fallback") {
        val adapter = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
        expect31("availableCommunicationDevices" in adapter && "BT_TOTAL_MS" in adapter)
        expect31("BtRouteOutcome.NO_DEVICE" in adapter && "BtRouteOutcome.SET_REJECTED" in adapter)
        expect31("BtRouteOutcome.SELECT_TIMEOUT" in adapter && "BtRouteOutcome.INPUT_MISSING" in adapter)
        expect31("BtRouteOutcome.ROUTED_TIMEOUT" in adapter && "BtRouteOutcome.READ_ERROR" in adapter)
        expect31("onPreparing" in adapter && "awaitInput" in adapter)
    }
    check31("diagnostics carry attempts and fixed outcome label only") {
        val d = RecordingDiagnostics(requestedRoute = PttRoute.BLUETOOTH, actualRoute = PttRoute.BODY,
            btAcquireMs = 6_000, btAttempts = 4, btOutcome = BtRouteOutcome.NO_DEVICE)
        val text = d.toString()
        expect31("btAttempts=4" in text && "btOutcome=NO_DEVICE" in text && "btAcquireMs=6000" in text)
    }
    check31("preparing progress keeps phase and shows elapsed seconds") {
        val s = PttRecordingSession { 0 }
        val id = s.begin(true)!!
        s.preparing(id, RecordingDiagnostics(requestedRoute = PttRoute.BLUETOOTH, btAcquireMs = 2_400, btAttempts = 2))
        expect31(s.snapshot.phase == PttPhase.PREPARING_BT)
        val ui = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT, pttProbe = s.snapshot))
        expect31(ui.capsuleText == "BT接続中…（2秒）")
    }
    check31("start cue has silent pre-roll before the audible burst") {
        val pcm = PttCuePcm.generate(PttCueKind.START)
        expect31(PttCueKind.START.durationMs == 260 && pcm.size == 260 * 16)
        expect31(pcm.copyOfRange(0, 160 * 16).all { it == 0.toShort() })
        val burst = pcm.copyOfRange(160 * 16, pcm.size)
        expect31(burst.size == 1600 && burst.maxOf { abs(it.toInt()) } in 15998..16000)
        expect31(burst.first() == 0.toShort() && burst.last() == 0.toShort())
    }
    check31("cough-length burst does not fire barge-in") {
        val d = BargeInDetector()
        // About 200ms of loud input, then quiet: a cough, not speech.
        repeat(5) { expect31(!d.frame(4000.0, 0.0, true, true, it * 40L).fire) }
        repeat(3) { expect31(!d.frame(100.0, 0.0, true, true, 200 + it * 40L).fire) }
        // A second cough shortly after must not accumulate into a fire.
        repeat(5) { expect31(!d.frame(4000.0, 0.0, true, true, 400 + it * 40L).fire) }
    }
    check31("sustained speech fires at about 240ms with one dip tolerated") {
        val d = BargeInDetector()
        var firedAt = -1
        for (i in 0 until 12) {
            val rms = if (i == 4) 100.0 else 2000.0
            if (d.frame(rms, 0.0, true, true, i * 40L).fire) { firedAt = i; break }
        }
        expect31(firedAt == 9)
        expect31(BargeInDetector.REQUIRED_FRAMES * BargeInDetector.FRAME_MS == 240L)
    }
    check31("reply stall surfaces in UI only while listening") {
        val stalled = UiState.derive(UiInput(paired = true, voiceActive = true,
            snapshot = VoiceSnapshot(phase = VoicePhase.LISTENING, audioReady = true, replyStalled = true)))
        expect31("応答が返ってきていません" in stalled.capsuleText)
        expect31("かけ直してください" in stalled.auxText)
        val normal = UiState.derive(UiInput(paired = true, voiceActive = true,
            snapshot = VoiceSnapshot(phase = VoicePhase.LISTENING, audioReady = true)))
        expect31("聞き取り中" in normal.capsuleText)
    }
    check31("stall detection is wired with fixed-label diagnostics") {
        val session = File("src/gg/neighbor/musedive/core/link/VoiceCallSession.kt").readText()
        expect31("STALL_MS = 10_000L" in session && "Voice stall:" in session)
        expect31("lastUserVoiceAt" in session && "lastServerSignalAt" in session)
        val callAudio = File("src-java/jp/seaside/pibridge/CallAudio.java").readText()
        expect31("routeAttempts=" in callAudio && "routeOutcome=" in callAudio && "began+4000" in callAudio)
    }
    check31("version is 0.43 everywhere") {
        expect31("versionCode=\"43\"" in File("AndroidManifest.xml").readText())
        expect31("direct-talk-v0.43.apk" in File("build.sh").readText())
    }
    println("PASS: $count31 v0.31 checks.")
}
