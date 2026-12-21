// SPDX-License-Identifier: Apache-2.0
// Synthetic credentials only. No device, service or network access; waits use VoiceTestClock.
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.pairing.*
import gg.neighbor.musedive.core.ui.*
import java.io.File
import java.util.TimeZone
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject

private val record24 = MusePairingRecord("SYNTHETIC_NODE", "SYNTHETIC_ACCESS", "SYNTHETIC_REFRESH")
private const val rotated24 = """{"access_token":"SYNTHETIC_NEW_ACCESS","refresh_token":"SYNTHETIC_NEW_REFRESH"}"""
private const val vms24 = """{"vm_list":[{"vm_id":"vm-test","vm_name":"Test VM","vm_ws_url":"wss://test.invalid/","vm_auth_token":"SYNTHETIC_VM","default":true}]}"""
private fun reply24(status: Int, body: String = "CANARY_BODY") = HttpReply(status, body.encodeToByteArray())

private class LinkHarness24(answers: List<HttpReply?>, force: Boolean = false) {
    val clock = VoiceTestClock()
    private val scope = CoroutineScope(SupervisorJob() + clock)
    private val script = ArrayDeque(answers)
    val requests = mutableListOf<Pair<String, Long>>()
    val retries = mutableListOf<Pair<LinkState.Retrying, Long>>()
    val failures = mutableListOf<Pair<RefreshCategory, Int>>()
    val events = mutableListOf<String>()
    val saved = mutableListOf<MusePairingRecord>()
    var maintenanceBlocked = false
    var socketsOpened = 0
    val connection = GadgetConnection(record24,
        MuseHttp { request ->
            requests += request.method to clock.now
            check(script.isNotEmpty()) { "Unexpected synthetic HTTP request" }
            script.removeFirst()
        }, LinkSocketFactory { _, _ ->
            socketsOpened++
            throw CancellationException("synthetic socket boundary")
        }, "0.24", { _, _ -> JsonObject(emptyMap()) },
        forceRefresh = force, onState = { if (it is LinkState.Retrying) retries += it to clock.now },
        onRefreshFailure = { category, status -> failures += category to status },
        onRecordChanged = saved::add, onEvent = events::add,
        awaitMaintenance = { while (maintenanceBlocked) delay(100) })
    val result = scope.async { connection.run() }
    fun advance(ms: Long = 0) = clock.advanceBy(ms)
    fun close() { scope.cancel(); advance() }
}

private inline fun link24(answers: List<HttpReply?>, force: Boolean = false, block: (LinkHarness24) -> Unit) {
    val h = LinkHarness24(answers, force)
    try { block(h) } finally { h.close() }
}

fun main() {
    var count = 0
    fun v24(name: String, check: () -> Unit) { check(); count++; println("PASS v24 $name") }

    v24("readable 200 rotates both credentials") {
        val verdict = RefreshVerdict.of(reply24(200, rotated24))
        check(verdict is RefreshVerdict.Rotated && verdict.accessToken == "SYNTHETIC_NEW_ACCESS" &&
            verdict.refreshToken == "SYNTHETIC_NEW_REFRESH")
    }
    for (body in listOf("", "CANARY_BODY", "{}")) v24("unreadable 200 held body length=${body.length}") {
        check(RefreshVerdict.of(reply24(200, body)) == RefreshVerdict.Held(200))
    }
    v24("only 401 expires") { check(RefreshVerdict.of(reply24(401)) == RefreshVerdict.Expired) }
    for (status in listOf(400, 403, 404, 408, 410, 422, 499)) v24("client error held $status") {
        check(RefreshVerdict.of(reply24(status)) == RefreshVerdict.Held(status))
    }
    for (status in listOf(null, 0, 201, 302, 399, 429, 500, 503, 599)) v24("no answer $status") {
        check(RefreshVerdict.of(status?.let { reply24(it) }) == RefreshVerdict.NoAnswer)
    }
    v24("held backoff doubles to thirty minutes and resets") {
        val backoff = Backoff(60_000, 1_800_000)
        check(List(7) { backoff.next() } == listOf(60_000L, 120_000L, 240_000L, 480_000L, 960_000L, 1_800_000L, 1_800_000L))
        backoff.reset(); check(backoff.next() == 60_000L)
    }
    v24("401 ends immediately without retry or record replacement") {
        link24(listOf(reply24(401), reply24(401))) { h ->
            h.advance()
            check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN && h.retries.isEmpty())
            check(h.failures.single() == (RefreshCategory.EXPIRED to 401))
            check(h.saved.isEmpty() && h.connection.record == record24)
        }
    }
    v24("held series survives reconnectNow and networkChanged without shortening or resetting") {
        val answers = List(7) { listOf(reply24(401), reply24(403)) }.flatten() + listOf(reply24(401), reply24(401))
        link24(answers) { h ->
            h.advance()
            for (ms in listOf(60_000L, 120_000L, 240_000L, 480_000L, 960_000L, 1_800_000L, 1_800_000L)) {
                check(h.retries.last().first.delayMs == ms)
                val requests = h.requests.size
                h.connection.reconnectNow(); h.connection.networkChanged()
                h.advance(ms - 1); check(h.requests.size == requests && h.result.isActive)
                h.advance(1)
            }
            check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN)
            check(h.requests.map { it.first } == List(8) { listOf("GET", "POST") }.flatten())
            check(h.saved.isEmpty() && h.connection.record == record24)
        }
    }
    v24("no answer keeps existing short backoff and retries refresh directly") {
        link24(List(6) { reply24(503) } + reply24(401), force = true) { h ->
            h.advance()
            for (ms in listOf(2_000L, 4_000L, 8_000L, 16_000L, 20_000L, 20_000L)) {
                check(h.retries.last().first.delayMs == ms)
                h.advance(ms)
            }
            check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN && h.requests.all { it.first == "POST" })
        }
    }
    v24("Held and NoAnswer keep independent backoff with no stale network wake") {
        link24(listOf(reply24(401), reply24(403), reply24(401), reply24(503), reply24(403), reply24(401), reply24(401))) { h ->
            h.advance(); h.connection.networkChanged(); h.advance(60_000)
            check(h.requests.map { it.first } == listOf("GET", "POST", "GET", "POST"))
            h.advance(1_999); check(h.requests.size == 4)
            h.advance(1); check(h.retries.last().first.delayMs == 120_000L)
            h.advance(120_000)
            check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN)
            check(h.retries.map { it.first.delayMs } == listOf(60_000L, 2_000L, 120_000L))
        }
    }
    v24("forceRefresh 403 returns to fetch and can connect with old access credential") {
        link24(listOf(reply24(403), reply24(200, vms24)), force = true) { h ->
            h.advance(); check(h.requests.single().first == "POST")
            h.advance(60_000)
            check(h.requests.map { it.first } == listOf("POST", "GET") && h.socketsOpened == 1)
            check(h.result.isCancelled && h.saved.isEmpty() && h.connection.record == record24)
        }
    }
    for (body in listOf("{}", "CANARY_BODY")) v24("fetch HTTP200 resets Held before VM selection body length=${body.length}") {
        link24(listOf(reply24(401), reply24(403), reply24(200, body), reply24(401), reply24(403), reply24(401), reply24(401))) { h ->
            h.advance(); h.advance(60_000)
            check(h.retries.last().first.delayMs == 2_000L)
            h.advance(2_000); check(h.retries.last().first.delayMs == 60_000L)
            h.advance(60_000); check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN)
        }
    }
    v24("rotation alone does not reset Held without fetch HTTP200") {
        link24(listOf(reply24(401), reply24(403), reply24(401), reply24(200, rotated24), reply24(401), reply24(403), reply24(401), reply24(401))) { h ->
            h.advance(); h.advance(60_000)
            // A freshly rotated credential rejected by fetch waits on the ordinary backoff first.
            check(h.retries.last().first.delayMs == 2_000L)
            h.advance(2_000); check(h.retries.last().first.delayMs == 120_000L)
            h.advance(120_000); check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN)
            check(h.saved.single().accessToken == "SYNTHETIC_NEW_ACCESS")
        }
    }
    v24("ordinary pause drains old wakes but a new wake interrupts it") {
        link24(listOf(reply24(503), reply24(401), reply24(401))) { h ->
            h.connection.reconnectNow() // Before run: stale signal.
            h.advance(); h.advance(1_999); check(h.requests.size == 1)
            h.connection.reconnectNow(); h.advance()
            check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN && h.requests.size == 3)
        }
    }
    v24("cancelling a held job cancels its wait for manual restart") {
        link24(listOf(reply24(403)), force = true) { h ->
            h.advance(); check(h.result.isActive)
            h.result.cancel(); h.advance(); h.advance(60_000)
            check(h.result.isCancelled && h.requests.size == 1)
        }
    }
    v24("held wait finishes independently while call maintenance defers the next fetch") {
        link24(listOf(reply24(403), reply24(401), reply24(401)), force = true) { h ->
            h.advance(); h.maintenanceBlocked = true; h.advance(60_000)
            check(h.requests.size == 1 && h.result.isActive)
            h.maintenanceBlocked = false; h.advance(100)
            check(h.result.getCompleted() == LinkEnd.PAIR_AGAIN)
        }
    }
    v24("held recovery saves rotation once before fetching and connecting") {
        link24(listOf(reply24(401), reply24(403), reply24(401), reply24(200, rotated24), reply24(200, vms24))) { h ->
            h.advance(); h.advance(60_000)
            check(h.saved.single().refreshToken == "SYNTHETIC_NEW_REFRESH" && h.socketsOpened == 1)
            check(h.result.isCancelled && h.requests.map { it.first } == listOf("GET", "POST", "GET", "POST", "GET"))
            check(h.events.none { "SYNTHETIC" in it || "CANARY" in it })
            check(h.retries.single().first.reason == "token refresh held (HTTP 403)")
        }
    }

    for (status in listOf(200, 400, 401, 403, 404, 429, 503, null)) v24("new pairing refresh classification $status leaves existing pairing alone") {
        val old = PairingStored("EXISTING_CIPHERTEXT", PairingHistory(pairedAtMs = 1))
        var writes = 0
        val journal = PairingJournal(old, { writes++; true })
        val answers = ArrayDeque(listOf(reply24(401), status?.let { reply24(it) }))
        val checked = runBlocking { PairingCheck.verify(record24, "0.24", MuseHttp { answers.removeFirst() }) }
        if (status == null || status == 429 || status == 503) check(checked is PairingCheck.Result.NoNetwork)
        else check(checked is PairingCheck.Result.AuthFailed)
        check(checked.rotated == null && answers.isEmpty())
        check(journal.paired.value && journal.read { it } == old.blob && writes == 0)
    }
    for (category in RefreshCategory.entries) v24("stored category round trip $category") {
        check(RefreshCategory.fromStoredName(category.name) == category)
    }
    v24("legacy REFUSED reads as EXPIRED") { check(RefreshCategory.fromStoredName("REFUSED") == RefreshCategory.EXPIRED) }
    for (name in listOf(null, "", "FUTURE_CATEGORY")) v24("unknown stored category $name is null") {
        check(RefreshCategory.fromStoredName(name) == null)
    }
    for (reason in listOf(PairingClearReason.FORGET, PairingClearReason.DECRYPTION)) v24("$reason clears expired guide history") {
        val history = PairingHistory().failed(RefreshCategory.EXPIRED, 401, 10)
        val cleared = history.cleared(reason)
        check(cleared == PairingHistory() && !shouldShowExpiredGuide(false, cleared))
    }
    for ((end, status) in listOf(LinkEnd.PAIR_AGAIN to 401, LinkEnd.UNPAIRED to 0)) v24("$end persists expiry before clearing record") {
        val writes = mutableListOf<PairingStored>()
        val journal = PairingJournal(PairingStored("SYNTHETIC_CIPHERTEXT", PairingHistory(pairedAtMs = 1)), { writes += it; true }, { 20 })
        check(journal.recordRefreshFailure(RefreshCategory.EXPIRED, status))
        check(journal.clear(PairingClearReason.EXPIRED))
        check(writes.first().blob != null && writes.first().history.lastRefreshResult == RefreshCategory.EXPIRED)
        check(journal.read { it } == null && !journal.paired.value)
        check(journal.metadata.value == PairingHistory(lastRefreshResult = RefreshCategory.EXPIRED, lastRefreshHttpStatus = status, lastRefreshAtMs = 20))
        check(shouldShowExpiredGuide(false, journal.metadata.value))
    }
    v24("new pairing clears old expiry and guide") {
        val journal = PairingJournal(PairingStored(null, PairingHistory().failed(RefreshCategory.EXPIRED, 401, 1)), { true }, { 30 })
        check(journal.savePairing({ "SYNTHETIC_CIPHERTEXT" }, false, true))
        check(journal.metadata.value == PairingHistory(pairedAtMs = 30) && !shouldShowExpiredGuide(true, journal.metadata.value))
    }
    for ((category, label, status) in listOf(Triple(RefreshCategory.SUCCESS, "成功", 200),
        Triple(RefreshCategory.EXPIRED, "失効 HTTP 401", 401), Triple(RefreshCategory.HELD, "保持して再試行待ち HTTP 403", 403),
        Triple(RefreshCategory.NO_ANSWER, "応答なし HTTP 503", 503))) v24("history label $category") {
        val history = PairingHistory(lastRefreshResult = category, lastRefreshHttpStatus = status, lastRefreshAtMs = 1)
        check(label in pairingHistoryLines(false, history, TimeZone.getTimeZone("UTC")).last())
    }
    for (category in listOf(null) + RefreshCategory.entries) v24("guide requires unpaired EXPIRED category=$category") {
        val history = PairingHistory(lastRefreshResult = category)
        check(!shouldShowExpiredGuide(true, history))
        check(shouldShowExpiredGuide(false, history) == (category == RefreshCategory.EXPIRED))
    }
    for (wizard in listOf(false, true)) for (active in listOf(false, true)) v24("guide transition wizard=$wizard active=$active") {
        val history = PairingHistory(lastRefreshResult = RefreshCategory.EXPIRED)
        check(shouldEnterExpiredGuide(false, history, wizard, active) == (!wizard && !active))
        check(!shouldEnterExpiredGuide(true, history, wizard, active))
    }
    v24("pair again notification model is separate private dismissible and suppresses auto") {
        val model = pairAgainNotificationModel()
        check(model.id == 2 && model.requestCode == 11 && model.suppressAuto)
        check(model.privateContent && !model.ongoing && model.autoCancel)
        check("再ペアリング" in model.text && model.publicTitle == model.title && model.publicText == "確認が必要です")
        check("失効" !in model.publicTitle + model.publicText && "解除" !in model.publicTitle + model.publicText)
    }
    val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    val notifications = File("src/gg/neighbor/musedive/cue/Notifications.kt").readText()
    v24("notification adapter applies model on existing low channel and safe explicit pending intent") {
        val builder = notifications.substringAfter("fun pairAgain(context:").substringBefore("fun link(context:")
        check("const val ID_PAIR_AGAIN = 2" in notifications && "NotificationManager.IMPORTANCE_LOW" in notifications)
        for (part in listOf("Notification.Builder(context, ALERT_CHANNEL)", "model.requestCode", ".putExtra(SUPPRESS_AUTO, model.suppressAuto)",
            "PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT", "Notification.VISIBILITY_PRIVATE",
            ".setPublicVersion(publicVersion)", ".setOngoing(model.ongoing).setAutoCancel(model.autoCancel)")) check(part in builder)
        val public = builder.substringBefore("return Notification.Builder")
        check("model.publicTitle" in public && "model.publicText" in public && "model.text" !in public)
    }
    v24("terminal service maps both ends and records before clear before guarded notification") {
        val terminal = service.substringAfter("val end = try { current.run() }").substringBefore("} catch (e: CancellationException)")
        check("LinkEnd.PAIR_AGAIN -> 401" in terminal && "LinkEnd.UNPAIRED -> 0" in terminal)
        val record = terminal.indexOf("app.pairing.recordRefreshFailure(")
        val clear = terminal.indexOf("app.pairing.clear(")
        val notify = terminal.indexOf(".notify(Notifications.ID_PAIR_AGAIN")
        check(record >= 0 && record < clear && clear < notify)
        check("if (!quitting && !destroyed && !stopping && generation == linkGeneration)" in terminal.substring(clear, notify))
        check("stopping = true" in service && "generation != linkGeneration" in terminal)
        check(service.countSubstring24("Notifications.cancelPairAgain(this@MuseLinkService)") == 2)
        check("if (state is BlePairingPeripheral.State.Paired) Notifications.cancelPairAgain" in service)
        val forget = service.substringAfter("FORGET -> {").substringBefore("QUIT ->")
        check("Notifications.cancelPairAgain" in forget)
        check(service.countSubstring24("LinkState.Retrying ->") == 2 && service.countSubstring24(": ${'$'}{state.reason} ($") == 2)
    }
    v24("create new intent and live render select guide including before locked-screen deferral") {
        check("shouldShowExpiredGuide(app.pairing.paired.value, app.pairing.metadata.value)" in activity.substringAfter("override fun onCreate").substringBefore("private fun label"))
        check("if (selectExpiredGuide()) showScreen()" in activity.substringAfter("override fun onNewIntent").substringBefore("override fun onSaveInstanceState"))
        val render = activity.substringAfter("private fun render()").substringBefore("val snapshot =")
        check(render.indexOf("selectExpiredGuide()") in 0 until render.indexOf("if (screenDeferredForUnlock) return"))
        check("render()" in activity.substringAfter("override fun onResume()").substringBefore("override fun onPause()"))
        check("app.pairing.metadata).forEach(::watch)" in activity)
    }
    v24("guide back preserves history and start opens onboarding step one") {
        check("Screen.EXPIRED_GUIDE -> finish()" in activity)
        val guide = activity.substringAfter("private fun buildExpiredGuide()").substringBefore("private fun selectExpiredGuide()")
        check("step = 1" in guide && "screen = Screen.ONBOARDING; showScreen()" in guide && ".clear(" !in guide)
        for (text in listOf("サーバー側で解除", "区別できません", "別端末のClaudeアプリ", "Developer mode", "Allow community devices", "再ペアリングをはじめる")) check(text in guide)
    }
    v24("guide cannot show or wake above keyguard and remains deferred until unlock") {
        check(assistLockPolicy(true, false, false, true) == AssistLockPolicy(false, false))
        check("screenDeferredForUnlock = screen != Screen.MAIN && keyguard.isKeyguardLocked" in activity)
        check("Screen.EXPIRED_GUIDE -> buildExpiredGuide()" in activity)
    }
    v24("stored migration and direct refresh ownership stay bounded") {
        val store = File("src/gg/neighbor/musedive/link/PairingStore.kt").readText()
        check("RefreshCategory.fromStoredName(prefs.getString(\"lastRefreshResult\", null))" in store)
        val voice = File("src/gg/neighbor/musedive/core/link/VoiceCallSession.kt").readText()
        check("refreshRequest" !in voice && "RefreshVerdict" !in voice)
        val ble = File("src/gg/neighbor/musedive/pairing/BlePairingPeripheral.kt").readText()
        check("} else send(responder.verified(false))" in ble && "pairing.clear(" !in ble)
        val connection = File("src/gg/neighbor/musedive/core/link/GadgetConnection.kt").readText()
        check("is GadgetSession.Outcome.Closed -> pause(\"link closed\")" in connection)
    }
    println("V24 checks done: $count")
}

private fun String.countSubstring24(needle: String): Int = windowed(needle.length).count { it == needle }
