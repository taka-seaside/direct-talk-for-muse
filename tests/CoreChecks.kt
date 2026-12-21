// SPDX-License-Identifier: Apache-2.0
// All credentials are synthetic test strings. No real service/network/device calls.
package directtest

import gg.neighbor.musedive.core.link.*
import gg.neighbor.musedive.core.muse.*
import gg.neighbor.musedive.core.pairing.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

private val record = MusePairingRecord("gadget-test01", "fake-access", "fake-refresh", sdkToken = "mgst_fake_test_token")
private val vmList = """{"vm_list":[{"vm_id":"vm-test","vm_name":"Test VM","vm_ws_url":"wss://test.invalid/","vm_auth_token":"fake-vm","default":true}]}"""
private fun reply(status: Int, body: String = "") = HttpReply(status, body.encodeToByteArray())
private fun json(vararg entries: Pair<String, String>) = buildJsonObject { entries.forEach { put(it.first, JsonPrimitive(it.second)) } }
private class ScriptedHttp(vararg answers: HttpReply?) : MuseHttp {
    val requests = mutableListOf<HttpRequest>()
    private val answers = ArrayDeque(answers.toList())
    override suspend fun send(request: HttpRequest): HttpReply? {
        requests += request
        check(answers.isNotEmpty()) { "Unexpected request" }
        return answers.removeFirst()
    }
}
private var total = 0
internal suspend fun test(name: String, block: suspend CoroutineScope.() -> Unit) {
    // Wall-clock watchdog only; protocol deadline assertions use VoiceTestClock.
    try {
        withTimeout(90_000) { coroutineScope { block() } }
    } catch (e: Exception) {
        throw AssertionError("Test failed: $name", e)
    }
    println("PASS $name")
    total++
}
private fun CoroutineScope.unpairingSockets(registered: MutableList<JsonObject>): LinkSocketFactory = LinkSocketFactory { _, _ ->
    val vm = FakeMuseVm(this)
    launch {
        val req = vm.control.receive()
        registered += req.obj("params")!!
        vm.sendControl(buildJsonObject { put("id", req["id"]!!); put("ok", JsonPrimitive(true)) })
        vm.sendControl(json("event" to "node.unpaired"))
    }
    vm.socket
}

fun main() = runBlocking {
    test("registration profiles preserve upstream schema and identity") {
        check(RegistrationProfiles.minimal.keys == setOf("device.guide", "directtalk.set_mode"))
        check(RegistrationProfiles.full.size == 13)
        check(RegistrationProfiles.empty.isEmpty())
        check(RegistrationProfiles.minimal["device.guide"] == buildJsonObject {
            put("description", JsonPrimitive("Return the Markdown guide explaining how to see and operate any app on this Android phone."))
            put("required", JsonObject(emptyMap())); put("optional", JsonObject(emptyMap())); put("timeout_ms", JsonPrimitive(15000))
        })
        val p = MuseApi.registerParams(record.nodeId, "0.1")
        check(p.string("display_name") == "MuseDive Android")
        check(p.string("platform") == "linux")
        check(p.string("model_id") == "musedive-android")
    }
    test("permission recheck and token input validation") {
        val token = "mgst_fake_test_token"
        check(PairingStart.decide(token, false) == PairingStart.REQUEST)
        check(PairingStart.decide(token, false, true) == PairingStart.DENIED)
        check(PairingStart.decide(token, true, true) == PairingStart.START)
        check(PairingStart.decide("", true, true) == PairingStart.INVALID)
        check(PairingStart.pasted("mgst_fake\nsecret") == null)
    }
    for (mode in RegistrationProfiles.Mode.entries) test("Noise XX, link.register, guide, unsupported, side streams, unpair: $mode") {
        val vm = FakeMuseVm(this)
        val events = mutableListOf<String>()
        var registered = false
        val session = GadgetSession(vm.socket, MuseApi.registerParams(record.nodeId, "0.1", RegistrationProfiles.commands(mode)),
            { _, _ -> LinkResult.error("unsupported") }, onRegistered = { registered = true }, onEvent = events::add)
        val job = async { session.run() }
        val request = vm.control.receive()
        check(request.obj("params")!!.obj("commands_v2") == RegistrationProfiles.commands(mode))
        vm.sendControl(buildJsonObject { put("id", request["id"]!!); put("ok", JsonPrimitive(true)) })
        val guide = vm.invoke("device.guide")!!
        check(registered)
        check(guide.boolean("ok") == true)
        check(guide.obj("payload")!!.string("guide") == RegistrationProfiles.GUIDE)
        check(vm.invoke("phone.tap")!!.boolean("ok") == false)
        val requestJob = async { session.request("GET", "/check") }
        val side = vm.requests.receive()
        check(side.request.path == "/check")
        vm.sendFrame(MuseServiceFrame(side.streamId, MuseServiceFrame.Payload.Response(MuseApplicationResponse(200, body = "ok".encodeToByteArray(), endBody = true))))
        check(requestJob.await()!!.body.decodeToString() == "ok")
        val seen = CompletableDeferred<String>()
        val sid = session.openStream("POST", "/stream", ByteArray(0)) {
            (it.payload as? MuseServiceFrame.Payload.Response)?.let { p -> seen.complete(p.response.body.decodeToString()) }
        }!!
        check(vm.requests.receive().request.path == "/stream")
        vm.sendFrame(MuseServiceFrame(sid, MuseServiceFrame.Payload.Response(MuseApplicationResponse(200, body = "event".encodeToByteArray()))))
        check(seen.await() == "event")
        session.closeStream(sid, "done")
        check(vm.resets.receive() == sid)
        vm.sendControl(json("event" to "link.unpaired"))
        check(job.await() == GadgetSession.Outcome.Unpaired)
        check(events.contains("Noise XX: PASS") && events.contains("link.register: sending"))
    }
    test("registration rejection is visible without remote error text") {
        val vm = FakeMuseVm(this)
        val events = mutableListOf<String>()
        val job = async { GadgetSession(vm.socket, MuseApi.registerParams(record.nodeId,"0.1"), { _, _ -> JsonObject(emptyMap()) }, onEvent = events::add).run() }
        val req = vm.control.receive()
        vm.sendControl(buildJsonObject { put("id", req["id"]!!); put("error", JsonPrimitive("fake-secret-do-not-log")) })
        check(job.await() == GadgetSession.Outcome.Forbidden)
        check(events.any { "REJECTED" in it })
        check(events.none { "fake-secret" in it })
    }
    test("normal reconnect does not refresh valid access token") {
        val http = ScriptedHttp(reply(200, vmList))
        val params = mutableListOf<JsonObject>()
        val end = GadgetConnection(record, http, unpairingSockets(params), "0.1", { _, _ -> JsonObject(emptyMap()) }).run()
        check(end == LinkEnd.UNPAIRED)
        check(http.requests.map { it.method } == listOf("GET"))
    }
    for (forced in listOf(false, true)) test("refresh rotates, saves before PASS, fetches and connects: forced=$forced") {
        val answers = mutableListOf<HttpReply?>()
        if (!forced) answers += reply(401)
        answers += reply(200, """{"payload":{"access_token":"fake-new-access","refresh_token":"fake-new-refresh"}}""")
        answers += reply(200, vmList)
        val http = ScriptedHttp(*answers.toTypedArray())
        var saved: MusePairingRecord? = null
        val events = mutableListOf<String>()
        val registered = mutableListOf<JsonObject>()
        val end = GadgetConnection(record, http, unpairingSockets(registered), "0.1", { _, _ -> JsonObject(emptyMap()) },
            forceRefresh = forced, onRecordChanged = { saved = it }, onEvent = {
                if (it == "Refresh: PASS (Keystore updated)") check(saved?.refreshToken == "fake-new-refresh")
                events += it
            }).run()
        check(end == LinkEnd.UNPAIRED)
        check(saved!!.accessToken == "fake-new-access")
        check(http.requests.last().header("Authorization") == "Bearer fake-new-access")
        check(http.requests.first().method == if (forced) "POST" else "GET")
        check(events.count { it == "Refresh: PASS (Keystore updated)" } == 1)
    }
    for (status in listOf(400, 401, 403, 200)) test("refresh expiry or held retention: $status") {
        val http = ScriptedHttp(reply(status, "malformed"))
        var retry: LinkState.Retrying? = null
        val connection = GadgetConnection(record, http, LinkSocketFactory { _, _ -> error("must not connect") }, "0.1",
            { _, _ -> JsonObject(emptyMap()) }, forceRefresh = true,
            onState = { if (it is LinkState.Retrying) { retry = it; throw CancellationException() } })
        if (status == 401) check(connection.run() == LinkEnd.PAIR_AGAIN)
        else {
            try { connection.run(); error("Held must retry") } catch (_: CancellationException) {}
            check(retry?.delayMs == 60_000L && connection.record == record)
        }
    }
    test("forced refresh 503 backs off and retries refresh before fetch") {
        val http = ScriptedHttp(reply(503), reply(200, """{"access_token":"new","refresh_token":"new-r"}"""), reply(200, vmList))
        val states = mutableListOf<LinkState>()
        check(GadgetConnection(record, http, unpairingSockets(mutableListOf()), "0.1", { _, _ -> JsonObject(emptyMap()) },
            forceRefresh = true, onState = states::add).run() == LinkEnd.UNPAIRED)
        check(http.requests.map { it.method } == listOf("POST", "POST", "GET"))
        check(states.filterIsInstance<LinkState.Retrying>().single().delayMs == 2000L)
    }
    test("storage callback failure never emits refresh PASS or opens socket") {
        val events = mutableListOf<String>()
        var failed = false
        try {
            GadgetConnection(record, ScriptedHttp(reply(200, """{"access_token":"new","refresh_token":"new-r"}""")),
                LinkSocketFactory { _, _ -> error("must not connect") }, "0.1", { _, _ -> JsonObject(emptyMap()) },
                forceRefresh = true, onRecordChanged = { throw java.io.IOException("fake disk failure") }, onEvent = events::add).run()
        } catch (e: java.io.IOException) { failed = true }
        check(failed && events.none { it.startsWith("Refresh: PASS") })
    }
    test("pairing validation checks fetch_vms and rotated tokens") {
        val http = ScriptedHttp(reply(401), reply(200, """{"access_token":"new","refresh_token":"new-r"}"""), reply(200, vmList))
        val checked = PairingCheck.verify(record, "0.1", http)
        check(checked is PairingCheck.Result.Ok && checked.vmName == "Test VM" && checked.rotated?.accessToken == "new")
        check(PairingCheck.verify(record,"0.1", ScriptedHttp(null)) is PairingCheck.Result.NoNetwork)
    }
    test("retryReads only retries GET; refresh never silently replays") {
        val http = ScriptedHttp(reply(503))
        check(PairingCheck.retryReads(http).send(MuseApi.refreshRequest(record, "test"))!!.status == 503)
        check(http.requests.size == 1)
    }
    voiceChecks()
    println("PASS: $total core integration checks (in-memory fake peer; no real tokens/device/network).")
}
