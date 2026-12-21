// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.core.pairing.*
import gg.neighbor.musedive.core.tts.*
import gg.neighbor.musedive.core.muse.MusePairingRecord
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.math.abs

private var count17 = 0
private fun v17(name: String, block: () -> Unit) {
    try { block() } catch (e: Throwable) { throw AssertionError("v17 $name", e) }
    count17++; println("PASS v17 $name")
}
private fun voiced17(automatic: Boolean = false): PttSilenceDetector = PttSilenceDetector(automatic).also {
    it.frame(0.0); repeat(5) { _ -> it.frame(900.0) }; check(it.voiceSeen)
}
private class Journal17(blob: String? = null, history: PairingHistory = PairingHistory()) {
    var disk = PairingStored(blob, history)
    var accept = true; var writes = 0; var now = 1000L
    val journal = PairingJournal(disk, { next -> writes++; if (accept) disk = next; accept }, { now })
    fun pair(rotated: Boolean = false, replace: Boolean = true) = journal.savePairing({ "CANARY_CIPHERTEXT" }, rotated, replace)
}
private fun completed17(result: PttResult = PttResult.OK_REPLY, notice: SpeechNotice = SpeechNotice.NONE) =
    PttProbeSnapshot(phase = PttPhase.COMPLETED, sessionId = 7, result = result,
        automatic = true, completedInForeground = true, speechNotice = notice)

fun main() = runBlocking {
    for (mode in UiMode.entries) for (phase in PttPhase.entries) v17("automatic readiness $mode $phase") {
        val p = PttProbeSnapshot(phase)
        val ready = if (mode == UiMode.PTT) phase in setOf(PttPhase.IDLE, PttPhase.COMPLETED)
            else !p.active && phase != PttPhase.RETRY_PENDING
        check(pttAllowsAutomaticStart(mode, p) == ready)
    }
    for ((value, mode) in listOf(null to UiMode.CALL, "CALL" to UiMode.CALL, "PTT" to UiMode.PTT,
        "bad" to UiMode.CALL, "ptt" to UiMode.CALL)) v17("mode restore $value") { check(restoredMode(value) == mode) }
    for (mode in UiMode.entries) v17("mode grace start and one winner $mode") {
        val a = AutoCallController(); val c = AutoCallController.Conditions(true, true, true, false, VoicePhase.IDLE, false)
        check(a.launch(true, false, false, c, 0)); check(!a.takeStart(c, 1499)); check(a.takeStart(c, 1500)); check(!a.takeStart(c, 1501))
        check(mode == restoredMode(mode.name))
    }
    for (mode in UiMode.entries) v17("cleanup pending preserves UI mode $mode") {
        val a = AutoCallController(); val c = AutoCallController.Conditions(true, true, true, true, VoicePhase.IDLE, false)
        check(!a.launch(true, false, false, c, 0) && a.pending)
        val ui = UiState.derive(UiInput(paired = true, mode = mode, autoPending = true))
        check(!ui.modeSwitchEnabled && !ui.autoSwitchEnabled && ui.settingsEnabled)
        check(normalLinkAutoBlocked(mode, a.gracePending, a.pending, false))
        check(a.retry(c.copy(active = false), 200)); check(a.takeStart(c.copy(active = false), 1700))
    }
    for (mode in UiMode.entries) for (notification in listOf(false, true)) v17("recreate notification suppression $mode $notification") {
        val c = AutoCallController.Conditions(true, true, true, false, VoicePhase.IDLE, false)
        val a = AutoCallController(); check(!a.launch(false, false, notification, c, 0)); check(!a.pending)
    }
    for (field in 0..3) v17("automatic unavailable prerequisite $field") {
        val c = AutoCallController.Conditions(true, field != 0, field != 1, false, VoicePhase.IDLE, field == 2, field != 3)
        check(!AutoCallController().launch(true, false, false, c, 0))
    }
    for (phase in listOf(PttPhase.IDLE, PttPhase.COMPLETED, PttPhase.RETRY_PENDING, PttPhase.RECORDING)) v17("record-only eligibility $phase") {
        val c = PttRecordingConditions(true, true, true, false, false, false, false, phase)
        check(c.allowed == (phase in setOf(PttPhase.IDLE, PttPhase.COMPLETED)))
        if (c.allowed) check(!PttStartConditions(true, false, false, false, false, false, false, false).allowed)
        check(!c.copy(permissions = false).allowed && !c.copy(paired = false).allowed && !c.copy(visible = false).allowed)
        check(!c.copy(voiceBusy = true).allowed && !c.copy(pairing = true).allowed && !c.copy(pttBusy = true).allowed && !c.copy(coolingDown = true).allowed)
    }
    for (mode in UiMode.entries) for (grace in listOf(false, true)) for (pending in listOf(false, true)) v17("normal link suppression $mode $grace $pending") {
        check(normalLinkAutoBlocked(mode, grace, pending, false) == (pending || grace && mode == UiMode.CALL))
        check(normalLinkAutoBlocked(mode, grace, pending, true))
    }
    for (mode in UiMode.entries) for (guard in 0..4) v17("independent normal guards $mode $guard") {
        var starts = 0
        val c = AutoLinkConditions(true, true, autoCall = normalLinkAutoBlocked(mode, true, false, false),
            cleanup = guard == 0, finishing = guard == 1, recreated = guard == 2, allowedEntry = guard != 3, pairing = guard == 4)
        val result = connectNormalLink(c) { starts++; true }
        check(starts == 0)
        check(result == listOf(AutoLinkResult.SKIP_CLEANUP, AutoLinkResult.SKIP_FINISHING,
            AutoLinkResult.SKIP_RECREATE, AutoLinkResult.SKIP_ENTRY, AutoLinkResult.SKIP_PAIRING)[guard])
    }
    for (phase in PttPhase.entries) v17("maintenance and foreground phase $phase") {
        check(normalLinkMaintenanceBlocked(phase) == (phase in setOf(PttPhase.SUBSCRIBING, PttPhase.SENDING,
            PttPhase.WAITING, PttPhase.WAITING_REPLY, PttPhase.SPEAKING, PttPhase.CANCELLING)))
        if (phase in setOf(PttPhase.PREPARING_BT, PttPhase.RECORDING)) {
            val f = ForegroundState { true }; f.capture(true); check(f.refresh()); f.media(pttForegroundMedia(phase))
            check(f.types.microphone && f.types.playback)
        }
    }
    for (result in PttResult.entries) v17("close reply classification $result") {
        check(autoPttClose(7, completed17(result), true) == if (result in PttRecordingSession.SPEAKABLE) AutoCloseResult.CLOSED else AutoCloseResult.NO_REPLY)
    }
    for (notice in SpeechNotice.entries) v17("close speech classification $notice") {
        val expected = when (notice) {
            SpeechNotice.NONE, SpeechNotice.EMPTY -> AutoCloseResult.CLOSED
            SpeechNotice.STOPPED -> AutoCloseResult.USER_STOPPED_TTS
            SpeechNotice.UNAVAILABLE, SpeechNotice.FAILED -> AutoCloseResult.TTS_UNAVAILABLE
        }
        check(autoPttClose(7, completed17(notice = notice), true) == expected)
    }
    v17("auto close requires same turn; pocket completion still closes") {
        val p = completed17()
        check(autoPttClose(null, p, true) == AutoCloseResult.NOT_AUTO_TURN)
        check(autoPttClose(7, p.copy(automatic = false), true) == AutoCloseResult.NOT_AUTO_TURN)
        check(autoPttClose(6, p, true) == AutoCloseResult.NOT_AUTO_TURN)
        check(autoPttClose(7, p, false) == AutoCloseResult.BACKGROUND)
        check(autoPttClose(7, p.copy(completedInForeground = false), true) == AutoCloseResult.CLOSED)
        check(autoPttClose(7, p.copy(phase = PttPhase.RETRY_PENDING), true) == AutoCloseResult.RETRY_PENDING)
        check(autoPttClose(7, p.copy(phase = PttPhase.IDLE), true) == AutoCloseResult.CANCELED)
        check(autoPttClose(7, p.copy(phase = PttPhase.SPEAKING), true) == null)
    }
    v17("cancel then manual turn cannot inherit close") {
        val s = PttRecordingSession { 0 }
        val autoId = s.begin(false, true)!!; check(s.snapshot.automatic)
        s.discard(autoId); val manual = s.begin(false)!!
        check(manual > autoId && !s.snapshot.automatic)
        check(autoPttClose(autoId, s.snapshot, true) == AutoCloseResult.NOT_AUTO_TURN)
    }
    for (result in listOf(PttResult.SUBSCRIBE_REJECTED, PttResult.SUBSCRIBE_TIMEOUT, PttResult.LINK_LOST)) v17("unconnected subscribe retains WAV $result") {
        val s = PttRecordingSession { 0 }; val id = s.begin(false, true)!!
        val wav = ByteArray(64) { 1 }; s.captured(id, PttRecording(wav, RecordingDiagnostics()))
        s.probe(id, PttProbeSnapshot(phase = PttPhase.FINISHED, result = result))
        check(s.snapshot.phase == PttPhase.RETRY_PENDING && s.wav(id) === wav && wav.all { it == 1.toByte() })
        check(!pttAllowsAutomaticStart(UiMode.PTT, s.snapshot) && !normalLinkMaintenanceBlocked(s.snapshot.phase))
    }
    v17("completed begin resets previous result and speech") {
        val s = PttRecordingSession { 0 }; val id = s.begin(false)!!
        s.captured(id, PttRecording(ByteArray(44), RecordingDiagnostics())); s.acknowledge(id)
        s.probe(id, PttProbeSnapshot(phase = PttPhase.FINISHED, result = PttResult.OK_REPLY))
        check(s.snapshot.phase == PttPhase.COMPLETED)
        val next = s.begin(false, true)!!
        check(next > id && s.snapshot.result == null && s.snapshot.speechNotice == SpeechNotice.NONE && s.snapshot.automatic)
    }
    v17("silence boundary 3.9 then 4.0 seconds") {
        val d = voiced17(); repeat(39) { check(d.frame(0.0) == null) }
        check(d.trailingSilenceMs == 3900L); check(d.frame(0.0) == StopReason.SILENCE_AUTO)
        check(d.trailingSilenceMs == 4000L)
    }
    v17("three second thought then continuing speech") {
        val d = voiced17(); repeat(30) { check(d.frame(0.0) == null) }
        repeat(6) { check(d.frame(900.0) == null) }; check(d.trailingSilenceMs == 0L)
    }
    v17("continued voice updates every frame and freezes floor only from third") {
        val d = PttSilenceDetector(); d.frame(0.0); d.frame(900.0)
        check(d.aboveRun == 1 && d.noiseFloorRms == 54.0)
        d.frame(900.0); check(d.aboveRun == 2 && abs(d.noiseFloorRms!! - 104.76) < .00001)
        d.frame(900.0); check(d.voiceSeen && d.lastVoiceSample == 400L && abs(d.noiseFloorRms!! - 104.76) < .00001)
        repeat(60) { check(d.frame(900.0) == null); check(d.lastVoiceSample == d.sampleMs) }
        check(d.noiseFloorRms == 104.75999999999999 || abs(d.noiseFloorRms!! - 104.76) < .00001)
    }
    v17("isolated one or two peaks cannot extend voice clock") {
        for (peaks in 1..2) {
            val d = voiced17(); val last = d.lastVoiceSample
            repeat(20) { check(d.frame(0.0) == null) }; repeat(peaks) { check(d.frame(900.0) == null) }
            check(d.lastVoiceSample == last)
            repeat(39 - 20 - peaks) { check(d.frame(0.0) == null) }
            check(d.frame(0.0) == StopReason.SILENCE_AUTO)
        }
    }
    for (rms in listOf(0.0, 100.0, 200.0, 299.0, 350.0, 400.0, 450.0, 500.0)) v17("stationary floor no voice $rms") {
        val d = PttSilenceDetector(true)
        repeat(99) { check(d.frame(rms) == null) }; check(!d.voiceSeen)
        check(d.frame(rms) == StopReason.NO_SPEECH_AUTO_CANCEL)
        check(d.noiseFloorRms == rms && d.voiceBarRms == (3 * rms).coerceIn(300.0, 1500.0))
    }
    for (rms in listOf(350.0, 400.0, 500.0)) v17("quiet to stationary floor catches up $rms") {
        val d = PttSilenceDetector(true); repeat(10) { d.frame(150.0) }
        repeat(89) { check(d.frame(rms) == null) }; check(!d.voiceSeen)
        check(d.noiseFloorRms!! > 150 && d.voiceBarRms > 300)
        check(d.frame(rms) == StopReason.NO_SPEECH_AUTO_CANCEL)
    }
    for (rms in listOf(350.0, 400.0, 500.0)) v17("specified formula limitation zero floor to stationary step $rms") {
        val d = PttSilenceDetector(true); repeat(10) { d.frame(0.0) }
        repeat(120) { check(d.frame(rms) == null) }
        check(d.voiceSeen && d.aboveRun == 120 && d.trailingSilenceMs == 0L)
        check(abs(d.noiseFloorRms!! - rms * .1164) < .00001)
        // Section 9.2 mandates this exact recurrence. Its step-noise narrative is not universally true.
    }
    v17("manual no-speech keeps capturing past ten seconds") {
        val d = PttSilenceDetector(); repeat(550) { check(d.frame(0.0) == null) }; check(!d.voiceSeen)
    }
    v17("automatic voice disables no-speech cancel") {
        val d = voiced17(true); repeat(120) { check(d.frame(900.0) == null) }; check(d.voiceSeen)
    }
    v17("floor falls immediately and bar uses preceding floor") {
        val d = PttSilenceDetector(); d.frame(500.0); check(d.noiseFloorRms == 500.0 && d.voiceBarRms == 300.0)
        d.frame(10.0); check(d.noiseFloorRms == 10.0 && d.voiceBarRms == 1500.0)
        d.frame(20.0); check(abs(d.noiseFloorRms!! - 10.6) < .00001 && d.voiceBarRms == 300.0)
    }
    for (reason in StopReason.entries) v17("single stop winner $reason") {
        val gate = PttStopGate(); check(gate.request(reason))
        StopReason.entries.forEach { check(!gate.request(it)) }; check(gate.reason() == reason)
    }
    v17("concurrent silence cancel manual stop has one winner") {
        val gate = PttStopGate(); val ready = CountDownLatch(1)
        val won = java.util.concurrent.atomic.AtomicInteger()
        val threads = StopReason.entries.map { reason -> thread { ready.await(); if (gate.request(reason)) won.incrementAndGet() } }
        ready.countDown(); threads.forEach { it.join() }; check(won.get() == 1)
    }
    v17("recorder 0.5 second voice plus four seconds silence sends untrimmed") {
        val gate = PttStopGate(); val r = PttRecorder(stop = gate)
        r.append(ShortArray(1600)); repeat(5) { r.append(ShortArray(1600) { 900 }) }
        repeat(39) { r.append(ShortArray(1600)) }; check(gate.reason() == null)
        r.append(ShortArray(1600)); check(gate.reason() == StopReason.SILENCE_AUTO)
        val out = r.finish(gate.reason()!!)
        check(out.wav!!.size == 44 + 4600 * 32 && out.diagnostics.durationMs == 4600L)
        check(out.diagnostics.recordOutcome == RecordOutcome.OK && out.diagnostics.voiceSeen && out.diagnostics.trailingSilenceMs == 4000L)
        check(out.diagnostics.stopReason == StopReason.SILENCE_AUTO)
        out.wav!!.fill(0)
    }
    v17("recorder ten-second cancel excludes partial frame and erases WAV") {
        val gate = PttStopGate(); val r = PttRecorder(automatic = true, stop = gate)
        r.append(ShortArray(158400)); check(gate.reason() == null && r.durationMs == 9900L)
        r.append(ShortArray(1599)); check(gate.reason() == null)
        r.append(shortArrayOf(0)); check(gate.reason() == StopReason.NO_SPEECH_AUTO_CANCEL)
        val out = r.finish(gate.reason()!!); check(out.wav == null && out.diagnostics.recordOutcome == RecordOutcome.CANCELED && out.diagnostics.durationMs == 10000L)
        val ui = UiState.derive(UiInput(paired = true, linkConnected = true, mode = UiMode.PTT,
            pttProbe = PttProbeSnapshot(recording = out.diagnostics)))
        check("自動録音を取り消しました" in ui.auxText)
    }
    for ((samples, rms, expected) in listOf(16000 to 900 to RecordOutcome.TOO_SHORT,
        32000 to 0 to RecordOutcome.SILENT).map { Triple(it.first.first, it.first.second, it.second) }) v17("manual recording safety $expected") {
        val r = PttRecorder(); r.append(ShortArray(samples) { rms.toShort() })
        check(r.finish(StopReason.USER_STOP).diagnostics.recordOutcome == expected)
    }
    for (start in listOf(true, false)) v17("cue PCM exact amplitude fade and length $start") {
        val pcm = PttCuePcm.generate(if (start) PttCueKind.START else PttCueKind.COMPLETE)
        check(pcm.size == if (start) 4160 else 2560)
        check(pcm.maxOf { abs(it.toInt()) } in if (start) 15998..16000 else 2998..3000)
        check(pcm.first() == 0.toShort() && pcm.last() == 0.toShort())
    }
    for (size in listOf(0f to 0f, 1f to 1f, 80f to 96f, 360f to 250f, 360f to 360f,
        360f to 521f, 360f to 600f, 360f to 750f, 600f to 900f)) for (scale in listOf(1f, 1.5f, 2f)) v17("orb geometry $size scale $scale") {
        val g = orbGeometry(size.first * 2, size.second * 2, 2f, 2 * scale)
        val radius = (minOf(size.first, size.second) / 2 - 6).coerceIn(0f, 190f) * 2
        check(g.radius == radius && g.innerRadius == radius * .90f)
        check(g.radius >= 0 && g.labelPx >= 0 && g.subPx >= 0)
        check(g.labelPx <= radius * .21f && g.subPx <= radius * .15f)
        if (g.radius > 0) check(g.innerRadius * 1.035f < g.radius)
    }
    for (height in listOf(1, 300, 520, 521, 530, 600, 750)) v17("compact boundary $height") {
        check(isCompactMainLayout(360, height) == (height <= 520))
    }
    for (mode in UiMode.entries) v17("mode-aware grace labels and locks $mode") {
        val u = UiState.derive(UiInput(paired = true, mode = mode, autoMode = true, autoGrace = true))
        check(u.capsuleText == if (mode == UiMode.CALL) "自動接続中…" else "自動録音を開始します…")
        check(u.auxText == "タップで待機へ" && u.orbEnabled && !u.modeSwitchEnabled)
    }
    v17("recording helper and PTT running auto lock") {
        val u = UiState.derive(UiInput(mode = UiMode.PTT, pttProbe = PttProbeSnapshot(PttPhase.RECORDING)))
        check(u.auxText == "話し終わると自動で送信します" && !u.autoSwitchEnabled && !u.modeSwitchEnabled)
    }
    for (rotated in listOf(false, true)) v17("new pairing history and rotation counted once $rotated") {
        val h = Journal17(); check(h.pair(rotated)); val m = h.journal.metadata.value
        check(m.pairedAtMs == 1000L && m.refreshSuccessCount == if (rotated) 1L else 0L)
        check(m.lastRefreshSuccessAtMs == if (rotated) 1000L else null)
        check(m.lastRefreshResult == if (rotated) RefreshCategory.SUCCESS else null)
        check(m.lastRefreshHttpStatus == if (rotated) 200 else 0)
        check(h.writes == 1 && h.journal.paired.value)
    }
    v17("legacy refresh preserves unknown paired date") {
        val h = Journal17("OLD_CIPHERTEXT"); check(h.journal.saveRefreshed { "NEW_CIPHERTEXT" })
        check(h.journal.metadata.value.pairedAtMs == null && h.journal.metadata.value.refreshSuccessCount == 1L)
    }
    v17("replacement pairing resets refresh history") {
        val h = Journal17(); h.pair(true); h.now = 2000; h.journal.recordRefreshFailure(RefreshCategory.EXPIRED, 401)
        h.now = 3000; h.pair(); check(h.journal.metadata.value == PairingHistory(pairedAtMs = 3000))
        check(!h.pair(replace = false)); check(h.journal.metadata.value.pairedAtMs == 3000L)
    }
    for (reason in PairingClearReason.entries) v17("clear reason preserves only expired result $reason") {
        val h = Journal17(); h.pair(true); h.now = 2000; h.journal.recordRefreshFailure(RefreshCategory.EXPIRED, 401)
        check(h.journal.clear(reason)); check(!h.journal.paired.value && h.disk.blob == null)
        val m = h.journal.metadata.value
        check(m.pairedAtMs == null && m.lastRefreshSuccessAtMs == null && m.refreshSuccessCount == 0L)
        if (reason == PairingClearReason.EXPIRED) {
            check(m.lastRefreshResult == RefreshCategory.EXPIRED && m.lastRefreshHttpStatus == 401 && m.lastRefreshAtMs == 2000L)
            check("失効 HTTP 401" in pairingHistoryLines(false, m).last())
        } else check(m == PairingHistory())
        val writes = h.writes
        check(!h.journal.saveRefreshed { error("must not seal") })
        check(!h.journal.recordRefreshFailure(RefreshCategory.NO_ANSWER, 503)); check(h.writes == writes && h.journal.metadata.value == m)
    }
    for (action in 0..3) v17("commit failure publishes nothing $action") {
        val h = Journal17(); h.pair(true); val before = h.journal.metadata.value; val blob = h.disk.blob
        h.accept = false
        val ok = when (action) {
            0 -> h.pair()
            1 -> h.journal.saveRefreshed { "NEW_CIPHERTEXT" }
            2 -> h.journal.recordRefreshFailure(RefreshCategory.NO_ANSWER, 503)
            else -> h.journal.clear(PairingClearReason.FORGET)
        }
        check(!ok && h.journal.metadata.value == before && h.journal.paired.value && h.journal.read { it } == blob)
    }
    v17("failing backend memory cache cannot publish or become authoritative") {
        var cache = PairingStored("OLD_CIPHERTEXT", PairingHistory())
        val journal = PairingJournal(cache, { cache = it; false }, { 1000 })
        check(!journal.saveRefreshed { "UNCOMMITTED_CIPHERTEXT" })
        check(cache.blob == "UNCOMMITTED_CIPHERTEXT")
        check(journal.read { it } == "OLD_CIPHERTEXT" && journal.metadata.value == PairingHistory())
        check(!journal.clear(PairingClearReason.FORGET) && journal.paired.value)
    }
    v17("concurrent refresh increments serialized without losses") {
        val h = Journal17(); h.pair(); val ready = CountDownLatch(1)
        val workers = (1..20).map { thread { ready.await(); check(h.journal.saveRefreshed { "REFRESHED_CIPHERTEXT" }) } }
        ready.countDown(); workers.forEach { it.join() }; check(h.journal.metadata.value.refreshSuccessCount == 20L)
    }
    v17("forget waits for in-flight commit then rejects late refresh") {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val h = PairingJournal(PairingStored("OLD_CIPHERTEXT", PairingHistory()), { if (it.blob != null) { entered.countDown(); release.await() }; true }, { 1000 })
        val refreshed = thread { check(h.saveRefreshed { "REFRESHED_CIPHERTEXT" }) }
        entered.await(); val forgotten = thread { check(h.clear(PairingClearReason.FORGET)) }
        release.countDown(); refreshed.join(); forgotten.join()
        check(!h.paired.value && h.metadata.value == PairingHistory())
        check(!h.saveRefreshed { "LATE_CIPHERTEXT" })
    }
    for (status in listOf(200, 400, 401, 403, 429, 500, 503, 0)) v17("refresh HTTP callback category $status") {
        val observed = mutableListOf<Pair<RefreshCategory, Int>>()
        val logs = mutableListOf<String>(); var calls = 0
        val c = GadgetConnection(MusePairingRecord("CANARY_NODE", "CANARY_ACCESS", "CANARY_REFRESH"),
            MuseHttp { calls++; if (status == 0) throw java.io.IOException("CANARY_EXCEPTION")
                else HttpReply(status, "CANARY_BODY".toByteArray()) },
            LinkSocketFactory { _, _ -> error("must not connect") }, "0.17", { _, _ -> JsonObject(emptyMap()) },
            forceRefresh = true, onRefreshFailure = { category, http -> observed.add(category to http)
                throw CancellationException() }, onEvent = logs::add)
        runBlocking { try { c.run() } catch (_: CancellationException) {} }
        check(calls == 1)
        check(observed.single() == ((when (status) { 401 -> RefreshCategory.EXPIRED; 200, 400, 403 -> RefreshCategory.HELD; else -> RefreshCategory.NO_ANSWER }) to status))
        check(logs.none { "CANARY" in it })
    }
    v17("forced refresh success callback commits once before PASS event") {
        val h = Journal17("OLD_CIPHERTEXT"); var calls = 0; var failureCalls = 0; var saves = 0
        val c = GadgetConnection(MusePairingRecord("CANARY_NODE", "CANARY_ACCESS", "CANARY_REFRESH"),
            MuseHttp { if (++calls == 1) HttpReply(200, "{\"access_token\":\"CANARY_NEW_ACCESS\",\"refresh_token\":\"CANARY_NEW_REFRESH\"}".toByteArray())
                else throw CancellationException() }, LinkSocketFactory { _, _ -> error("must not connect") }, "0.17",
            { _, _ -> JsonObject(emptyMap()) }, forceRefresh = true,
            onRecordChanged = { saves++; check(it.accessToken == "CANARY_NEW_ACCESS"); check(h.journal.saveRefreshed { "REFRESHED_CIPHERTEXT" }) },
            onRefreshFailure = { _, _ -> failureCalls++ }, onEvent = { if (it.startsWith("Refresh: PASS")) check(h.journal.metadata.value.refreshSuccessCount == 1L) })
        runBlocking { try { c.run() } catch (_: CancellationException) {} }
        check(saves == 1 && failureCalls == 0 && h.journal.metadata.value.lastRefreshHttpStatus == 200)
    }
    v17("date rendering local zone deterministic four lines no ciphertext or IDs") {
        val utc = TimeZone.getTimeZone("UTC"); val jst = TimeZone.getTimeZone("Asia/Tokyo")
        check(pairingDate(0, utc) == "1970-01-01 00:00:00" && pairingDate(0, jst) == "1970-01-01 09:00:00")
        val h = Journal17("CANARY_PRIVATE_RECORD"); val legacy = pairingHistoryLines(true, h.journal.metadata.value, utc)
        check(legacy.size == 4 && "v0.17以前" in legacy.first() && "v0.17以降" in legacy[2])
        h.journal.recordRefreshFailure(RefreshCategory.NO_ANSWER, 0)
        val lines = pairingHistoryLines(false, h.journal.metadata.value, utc).joinToString("\n")
        check("HTTP 0" !in lines && "応答なし" in lines && "CANARY" !in lines && "未ペアリング" in lines)
    }
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
    v17("mode preference only no auto trigger during change or settings") {
        val change = activity.substringAfter("private fun changeMode(").substringBefore("private fun beginAutomaticPtt")
        check("app.ui.lastMode = selected" in change && "auto.gracePending || auto.pending" in change)
        check("auto.launch" !in change && "auto.toggleOn" !in change && "postDelayed" !in change)
        val settings = activity.substringAfter("private fun buildSettings()").substringBefore("private fun buildOnboarding")
        check("app.ui.autoCallAndClose = checked; render()" in settings && "toggleOn" !in settings)
        val conditions = activity.substringAfter("private fun conditions()").substringBefore("private fun autoDiag")
        check("pttAllowsAutomaticStart" in conditions)
        val launch = activity.substringAfter("private fun considerAuto(").substringBefore("private fun validateToken")
        check("mode = UiMode.CALL" !in launch)
    }
    v17("auto close saved binding production completion foreground stamp") {
        check("outState.putLong(\"autoCloseSessionId\"" in activity && "getLong(\"autoCloseSessionId\"" in activity)
        check("autoPtt.observe(" in activity && "autoPtt.clear()" in activity)
        check("completionStamp.publish(pttSession.snapshot, app.activityVisible)" in service)
        check("Auto: close result=CLOSED" in activity && "Auto: close skipped reason=$" in activity)
    }
    v17("mode left call right PTT fixed height accessibility") {
        check(activity.indexOf("modeRow.addView(call,") < activity.indexOf("modeRow.addView(ptt,"))
        check("button(\"通話モード\")" in activity && "button(\"PTTモード\")" in activity)
        check("it.maxLines = 1; it.contentDescription = it.text" in activity && "UniformWithConfiguration(11, 14, 1" in activity)
        check("ptt.isSelected = mode == UiMode.PTT; call.isSelected = mode == UiMode.CALL" in activity)
    }
    v17("aux below end fixed 48dp and controls separated compact unchanged") {
        check(activity.indexOf("main.item(end,") < activity.indexOf("main.item(aux, twoLineSlot(13, 4, 48))"))
        check("main.item(operationSlot, dp(48))" in activity && "auxSlot.addView(aux" !in activity)
        check("if (!compact) main.item(aux, twoLineSlot(13, 4, 48))" in activity && "orbSlot.addView(pttControls" in activity)
        check("maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setOnClickListener" in activity)
    }
    v17("settings fixed ripple back above scroll white onboarding unaffected") {
        val settings = activity.substringAfter("private fun buildSettings()").substringBefore("private fun buildOnboarding")
        check(settings.indexOf("page.addView(back,") < settings.indexOf("page.addView(scroll,"))
        check("＜ メイン画面へ戻る" in settings && "Gravity.START" in settings && "selectableItemBackground" in settings && "Surface.LIGHT" in settings)
        check("if (step > 1 || rePair) body.item(textLink(" in activity)
    }
    v17("device name validation never renders actual device name") {
        check("on && OnboardingValidator.deviceName(deviceName())" in activity)
        check("現在の名前：$" !in activity && "OnboardingValidator.deviceNameGuidance(permissions, on, valid)" in activity)
    }
    v17("production record and refresh callbacks no legacy saves") {
        val store = File("src/gg/neighbor/musedive/link/PairingStore.kt").readText()
        val ble = File("src/gg/neighbor/musedive/pairing/BlePairingPeripheral.kt").readText()
        check("fun save(" !in store && "fun saveNew(" !in store && "PairingJournal(" in store)
        check("savePairing(checked.record, checked.rotated != null, replaceExisting)" in ble && "saveRefreshed" !in ble)
        check("onRecordChanged = app.pairing::saveRefreshed" in service && "onRefreshFailure = app.pairing::recordRefreshFailure" in service)
        check("PairingClearReason.EXPIRED" in service && "app.pairing.metadata" in activity)
    }
    v17("actual recorder drain includes cue-off stabilization and per-frame stop gate") {
        val android = File("src/gg/neighbor/musedive/link/AndroidPttRecorder.kt").readText()
        check("if (cues) PttTones.play(PttCueKind.START" in android && "else 0L" in android && "+ PttCaptureTiming.STABILIZE_MS" in android)
        check(android.indexOf("if (SystemClock.elapsedRealtime() < warmup) continue") < android.indexOf("pcm.append(chunk, n)"))
        check("PttRecorder(rate, automatic, stop)" in android && "PttCuePcm.generate(kind)" in android)
        check("StopReason.NO_SPEECH_AUTO_CANCEL && app.ui.cueEnabled" in service)
    }
    // Implementation-review regressions execute the same state machine and publication stamp as Android.
    v17("pocket completion closes without resume or visibility on main screen") {
        val saved = AutoPttObserver(7)
        val a = AutoPttObserver(saved.sessionId, saved.awaiting, saved.baseline, saved.rejectionBaseline)
        val p = completed17().copy(completedInForeground = false)
        check(a.observe(p, 0, false, false, true, true) == AutoCloseResult.CLOSED)
        check(a.sessionId == null && !a.awaiting)
        check(a.observe(p, 0, true, true, true, true) == null)
    }
    v17("completion on another screen defers until return to main") {
        val a = AutoPttObserver(7); val stamp = PttCompletionStamp()
        val p = stamp.publish(completed17(), false)
        check(a.observe(p, 0, true, true, false, true) == null && a.sessionId == 7L)
        val republished = stamp.publish(p.copy(retryAfterMs = 0), true)
        check(!republished.completedInForeground)
        check(a.observe(republished, 0, true, true, true, true) == AutoCloseResult.CLOSED)
    }
    for (visible in listOf(false, true)) v17("completion foreground stamped only once per session $visible") {
        val stamp = PttCompletionStamp()
        check(!stamp.publish(completed17().copy(phase = PttPhase.SPEAKING), !visible).completedInForeground)
        val first = stamp.publish(completed17(), visible)
        check(first.completedInForeground == visible)
        repeat(3) {
            check(stamp.publish(first.copy(retryAfterMs = it.toLong()), !visible).completedInForeground == visible)
        }
        stamp.publish(first.copy(phase = PttPhase.SPEAKING), !visible)
        check(stamp.publish(first, !visible).completedInForeground == visible)
        check(stamp.publish(first.copy(sessionId = 8), !visible).completedInForeground == !visible)
    }
    v17("awaiting automatic turn binds after recreation and closes only once") {
        val a = AutoPttObserver(); a.begin(PttProbeSnapshot(sessionId = 6), 3)
        check(a.awaiting && a.sessionId == null)
        check(a.observe(PttProbeSnapshot(sessionId = 6), 3, true, true, true, true) == null && a.awaiting)
        val restored = AutoPttObserver(a.sessionId, a.awaiting, a.baseline, a.rejectionBaseline)
        check(restored.observe(completed17().copy(phase = PttPhase.SPEAKING), 3, true, true, true, true) == null)
        check(restored.sessionId == 7L && !restored.awaiting)
        check(restored.observe(completed17(), 3, true, true, true, true) == AutoCloseResult.CLOSED)
    }
    v17("async rejection survives flow conflation recreation and never binds later turns") {
        val a = AutoPttObserver(); a.begin(PttProbeSnapshot(sessionId = 6), 3)
        val restored = AutoPttObserver(a.sessionId, a.awaiting, a.baseline, a.rejectionBaseline)
        check(restored.observe(PttProbeSnapshot(sessionId = 6), 5, false, false, true, true) == null)
        check(!restored.awaiting && restored.sessionId == null)
        check(restored.observe(completed17(), 5, true, true, true, true) == null)
        restored.begin(PttProbeSnapshot(sessionId = 7), 5)
        check(restored.observe(completed17().copy(sessionId = 8), 5, true, true, true, true) == AutoCloseResult.CLOSED)
    }
    for (action in listOf("manual tap", "grace cancel", "sync refusal")) v17("explicit clear $action") {
        val a = AutoPttObserver(); a.begin(PttProbeSnapshot(sessionId = 6), 0); a.clear()
        check(!a.awaiting && a.sessionId == null)
        check(a.observe(completed17(), 0, true, true, true, true) == null)
    }
    v17("manual stop-send keeps automatic binding while clearing awaiting") {
        val a = AutoPttObserver(); a.begin(PttProbeSnapshot(sessionId = 6), 0)
        check(a.observe(completed17().copy(phase = PttPhase.RECORDING), 0, true, true, true, true) == null)
        a.awaiting = false
        check(a.sessionId == 7L)
        check(a.observe(completed17(), 0, true, true, true, true) == AutoCloseResult.CLOSED)
        val orbTap = activity.substringAfter("private fun pttOrb()").substringBefore("private fun retryPtt()")
        check(orbTap.trimStart().startsWith("{\n        deferredClose.clear()"))
        check("PttPrimaryAction.RECORD -> {\n                autoPtt.clear()" in orbTap)
    }
    v17("different or manual session consumes awaiting binding without automatic close") {
        val a = AutoPttObserver(); a.begin(PttProbeSnapshot(sessionId = 6), 0)
        check(a.observe(completed17().copy(automatic = false), 0, true, true, true, true) == null)
        check(!a.awaiting && a.sessionId == null)
        check(a.observe(completed17().copy(sessionId = 8), 0, true, true, true, true) == null)
    }
    v17("auto disabled has its own terminal diagnostic") {
        check(autoPttClose(7, completed17(), true, false) == AutoCloseResult.AUTO_DISABLED)
        val a = AutoPttObserver(7)
        check(a.observe(completed17(), 0, true, true, true, false) == AutoCloseResult.AUTO_DISABLED)
        check(a.sessionId == null)
        check(autoPttClose(7, completed17().copy(result = null), true) == AutoCloseResult.FAILED)
    }
    for (outcome in listOf(RecordOutcome.TOO_SHORT, RecordOutcome.SILENT, RecordOutcome.ABORTED)) v17("recording failure close classification $outcome") {
        check(autoPttClose(7, completed17().copy(phase = PttPhase.IDLE,
            recording = RecordingDiagnostics(recordOutcome = outcome)), true) == AutoCloseResult.FAILED)
    }
    for (phase in PttPhase.entries) for (voice in listOf(false, true)) v17("network return reconnect matches maintenance guard $phase voice=$voice") {
        // v0.34: reconnect proceeds during a call too; only PTT upload
        // phases block it. `voice` no longer gates reconnect.
        val reconnect = !normalLinkMaintenanceBlocked(phase)
        check(reconnect == (phase !in setOf(PttPhase.SUBSCRIBING, PttPhase.SENDING,
            PttPhase.WAITING, PttPhase.WAITING_REPLY, PttPhase.SPEAKING, PttPhase.CANCELLING)))
    }
    v17("production network return uses the same phase gate as maintenance") {
        val available = service.substringAfter("override fun onAvailable(").substringBefore("override fun onLost(")
        check("!normalLinkMaintenanceBlocked(pttSession.snapshot.phase)) connection?.reconnectNow()" in available)
        check("!probeActive" !in available)
    }
    for (density in listOf(1f, 2f, 3f)) for (scale in listOf(1f, 1.3f, 1.5f, 2f, 3f)) v17("aux two lines fit reserved height density=$density scale=$scale") {
        val padding = (4 * density).toInt()
        val height = twoLineSlotHeight(13, padding, (48 * density).toInt(), density * scale)
        val twoLines = kotlin.math.ceil(2 * 13 * density * scale * 1.3f).toInt()
        check(height - padding >= twoLines)
        if (scale == 1f) check(height == (48 * density).toInt())
        check(height == twoLineSlotHeight(13, padding, (48 * density).toInt(), density * scale))
    }
    v17("production aux resets inherited padding and uses tested height") {
        check("aux = label(\"\", 13f).apply { setPadding(0, dp(2), 0, dp(2))" in activity)
        check("twoLineSlotHeight(sp, dp(paddingDp), dp(minimumDp), resources.displayMetrics.scaledDensity)" in activity)
    }
    for (permissions in listOf(false, true)) for (on in listOf(false, true)) for (valid in listOf(false, true)) v17("onboarding private classification permission=$permissions on=$on valid=$valid") {
        val text = OnboardingValidator.deviceNameGuidance(permissions, on, valid)
        check(text == when {
            !permissions -> "Bluetooth権限が必要です"
            !on -> "BluetoothがOFFです。ONにして確認してください"
            valid -> "端末名の命名規則に適合しています"
            else -> "端末名の命名規則を確認してください"
        })
        check("CANARY" !in text)
    }
    v17("specified formula realistic quiet floor fifty to stationary four hundred freezes") {
        val d = PttSilenceDetector(true); repeat(10) { d.frame(50.0) }
        d.frame(400.0); check(abs(d.noiseFloorRms!! - 71.0) < .00001)
        d.frame(400.0); check(abs(d.noiseFloorRms!! - 90.74) < .00001)
        d.frame(400.0); check(d.voiceSeen && abs(d.noiseFloorRms!! - 90.74) < .00001)
        repeat(120) { check(d.frame(400.0) == null) }; check(d.trailingSilenceMs == 0L)
    }
    for (status in listOf(401, 503, 0)) v17("failed history commit cannot stop refused or no-answer connection status=$status") {
        val h = Journal17("CANARY_CIPHERTEXT"); h.accept = false
        val observed = mutableListOf<RefreshCategory>(); var requests = 0; var retries = 0
        lateinit var c: GadgetConnection
        c = GadgetConnection(MusePairingRecord("CANARY_NODE", "CANARY_ACCESS", "CANARY_REFRESH"),
            MuseHttp { requests++
                if (requests == 1 && status == 0) throw java.io.IOException("CANARY_EXCEPTION")
                HttpReply(if (requests == 1) status else 401, "CANARY_BODY".toByteArray()) },
            LinkSocketFactory { _, _ -> error("must not connect") }, "0.17", { _, _ -> JsonObject(emptyMap()) },
            forceRefresh = true,
            onRefreshFailure = { category, http ->
                observed.add(category); check(!h.journal.recordRefreshFailure(category, http))
                check(h.journal.metadata.value == PairingHistory() && h.journal.paired.value)
            },
            onState = { if (it is LinkState.Retrying) { retries++; c.reconnectNow() } })
        check(runBlocking { withTimeout(2000) { c.run() } } == LinkEnd.PAIR_AGAIN)
        check(requests == if (status == 401) 1 else 2)
        check(retries == if (status == 401) 0 else 1)
        check(observed == if (status == 401) listOf(RefreshCategory.EXPIRED)
            else listOf(RefreshCategory.NO_ANSWER, RefreshCategory.EXPIRED))
        h.accept = true; check(h.journal.clear(PairingClearReason.EXPIRED) && !h.journal.paired.value)
    }
    v17("PairingStore failure wrapper returns journal boolean without throwing") {
        val store = File("src/gg/neighbor/musedive/link/PairingStore.kt").readText()
        val wrapper = store.substringAfter("fun recordRefreshFailure(").substringBefore("private fun seal(")
        check("): Boolean =" in wrapper && "journal.recordRefreshFailure(category, httpStatus)" in wrapper)
        check("throw" !in wrapper)
    }
    for (category in listOf(null, RefreshCategory.SUCCESS, RefreshCategory.EXPIRED, RefreshCategory.NO_ANSWER)) v17("expired keeps only failure category=$category") {
        val h = PairingHistory(1000, 2000, 3, category, 503, 3000).cleared(PairingClearReason.EXPIRED)
        if (category in setOf(RefreshCategory.EXPIRED, RefreshCategory.NO_ANSWER)) {
            check(h == PairingHistory(lastRefreshResult = category, lastRefreshHttpStatus = 503, lastRefreshAtMs = 3000))
        } else check(h == PairingHistory())
    }
    for (rate in listOf(48000, 44100, 24000)) {
        v17("resampled recorder silence 3.9 then exact 4.0 seconds rate=$rate") {
            val gate = PttStopGate(); val r = PttRecorder(rate, stop = gate)
            r.append(ShortArray(rate / 10)); r.append(ShortArray(rate / 2) { 900 })
            r.append(ShortArray(rate * 39 / 10)); check(gate.reason() == null)
            check(r.diagnostics().trailingSilenceMs == 3900L)
            r.append(ShortArray(rate / 10 - 1)); check(gate.reason() == null)
            r.append(shortArrayOf(0)); check(gate.reason() == StopReason.SILENCE_AUTO)
            val result = r.finish(gate.reason()!!)
            check(result.diagnostics.durationMs == 4600L && result.diagnostics.trailingSilenceMs == 4000L)
            check(result.diagnostics.recordOutcome == RecordOutcome.OK && result.wav!!.size == 44 + 4600 * 32)
            result.wav!!.fill(0)
        }
        v17("resampled recorder no-speech 9.9 then exact 10.0 seconds rate=$rate") {
            val gate = PttStopGate(); val r = PttRecorder(rate, true, gate)
            r.append(ShortArray(rate * 99 / 10)); check(gate.reason() == null && r.durationMs == 9900L)
            r.append(ShortArray(rate / 10 - 1)); check(gate.reason() == null)
            r.append(shortArrayOf(0)); check(gate.reason() == StopReason.NO_SPEECH_AUTO_CANCEL)
            val result = r.finish(gate.reason()!!)
            check(result.wav == null && result.diagnostics.durationMs == 10000L && result.diagnostics.recordOutcome == RecordOutcome.CANCELED)
        }
        v17("resampled silence and max duration same sample has one winner rate=$rate") {
            val gate = PttStopGate(); val r = PttRecorder(rate, stop = gate)
            r.append(ShortArray(rate / 10)); r.append(ShortArray(rate * 509 / 10) { 900 })
            r.append(ShortArray(rate * 39 / 10)); check(r.durationMs == 54900L && gate.reason() == null)
            r.append(ShortArray(rate / 10)); check(r.full && r.durationMs == 55000L)
            check(gate.reason() == StopReason.SILENCE_AUTO && !gate.request(StopReason.MAX_DURATION))
            val result = r.finish(gate.reason()!!)
            check(result.diagnostics.recordOutcome == RecordOutcome.OK && result.diagnostics.stopReason == StopReason.SILENCE_AUTO)
            result.wav!!.fill(0)
        }
        v17("resampled continuous voice hits max duration without silence rate=$rate") {
            val gate = PttStopGate(); val r = PttRecorder(rate, stop = gate)
            r.append(ShortArray(rate / 10)); r.append(ShortArray(rate * 549 / 10) { 900 })
            check(r.full && gate.reason() == null); check(gate.request(StopReason.MAX_DURATION))
            check(!gate.request(StopReason.SILENCE_AUTO))
            val result = r.finish(gate.reason()!!)
            check(result.diagnostics.durationMs == 55000L && result.diagnostics.stopReason == StopReason.MAX_DURATION)
            result.wav!!.fill(0)
        }
    }
    v17("diagnostics and no-speech UI exclude all input canaries") {
        val canaries = listOf("CANARY_SECRET", "CANARY_REPLY", "CANARY_ID", "CANARY_DEVICE", "CANARY_MAC", "CANARY_EXCEPTION")
        val canaryPcm = canaries.joinToString().map { it.code.toShort() }.toShortArray()
        val gate = PttStopGate(); val recorder = PttRecorder(automatic = true, stop = gate)
        recorder.append(ShortArray(160000) { canaryPcm[it % canaryPcm.size] })
        check(gate.reason() == StopReason.NO_SPEECH_AUTO_CANCEL)
        val recording = recorder.finish(gate.reason()!!)
        check(recording.wav == null)
        val session = PttRecordingSession { 0 }; val id = session.begin(false, true)!!
        check(!session.captured(id, recording))
        val ui = UiState.derive(UiInput(mode = UiMode.PTT, pttProbe = session.snapshot))
        check("自動録音を取り消しました" in ui.auxText)
        val rendered = recording.diagnostics.toString() + session.snapshot.toString() + ui.toString()
        check(canaries.none { it in rendered })
        check(listOf("stopReason=NO_SPEECH_AUTO_CANCEL", "voiceSeen=false", "noiseFloorRms=",
            "voiceBarRms=300.0", "trailingSilenceMs=0").all { it in recording.diagnostics.toString() })
    }
    v17("lifecycle and asynchronous refusal production wiring") {
        val app = File("src/gg/neighbor/musedive/MuseDiveApp.kt").readText()
        check("@Volatile var activityVisible = false" in app)
        check("resumed = true; app.activityVisible = true" in activity && "resumed = false; app.activityVisible = false" in activity)
        check("app.status.automaticPttRejections" in activity && "app.status.rejectAutomaticPtt()" in service)
        check("mode=$" in activity && "started=$" in activity && "beginPtt=$" !in activity)
        val start = File("src/gg/neighbor/musedive/core/ui/PttProbeSnapshot.kt").readText().substringBefore("data class PttProbeSnapshot")
        check("val automatic" !in start && "completedInForeground" !in start)
    }
    println("v17 checks: $count17")
}
