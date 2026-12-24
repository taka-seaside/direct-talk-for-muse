// Modified 2026-12-19 for Pi Bridge Direct Test.
// Portions translated from the Muse Gadget SDK (linux/src/musegadget/muse_api.py and link_client.py, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.MusePairingRecord
import gg.neighbor.musedive.core.muse.MuseVmSelector
import gg.neighbor.musedive.core.muse.X25519KeySource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/** Where the link is, for the app's status line and notification. */
sealed class LinkState {
    data object CheckingVm : LinkState()
    data object RefreshingToken : LinkState()
    data class Connecting(val sessionId: String) : LinkState()
    data object Connected : LinkState()
    data class Retrying(val reason: String, val delayMs: Long) : LinkState()
}

/** Why [GadgetConnection.run] stopped: the owner has to pair again either way. */
enum class LinkEnd { UNPAIRED, PAIR_AGAIN }

/** What a `/device_token/refresh` reply means for the pairing. */
sealed class RefreshVerdict {
    data class Rotated(val accessToken: String, val refreshToken: String) : RefreshVerdict()
    /** Only HTTP 401 establishes expiry. */
    data object Expired : RefreshVerdict()
    /** Keep the record on other client errors or an unreadable success reply. */
    data class Held(val httpStatus: Int) : RefreshVerdict()
    /** No reply, a server error or rate limiting: try again later with the same tokens. */
    data object NoAnswer : RefreshVerdict()

    companion object {
        fun of(reply: HttpReply?): RefreshVerdict = when (reply?.status) {
            null -> NoAnswer
            200 -> MuseApi.parseRefresh(reply.body)?.let { Rotated(it.first, it.second) } ?: Held(200)
            401 -> Expired
            429 -> NoAnswer
            in 400..499 -> Held(reply!!.status)
            else -> NoAnswer
        }
    }
}

/** Waits between attempts: 2 s doubling to 20 s, back to 2 s after a success or when the network returns. */
class Backoff(private val startMs: Long = 2_000, private val maxMs: Long = 20_000) {
    @Volatile var currentMs = startMs
        private set

    fun next(): Long = currentMs.also { currentMs = minOf(it * 2, maxMs) }

    fun reset() {
        currentMs = startMs
    }
}

/**
 * Keeps this phone registered with the owner's Muse VM: `/fetch_vms` (refreshing the device token on 401), VM
 * selection, one [GadgetSession] at a time, and backoff between attempts. Rotated tokens go to [onRecordChanged]
 * at once, because the old refresh token stops working as soon as the new one is issued.
 */
class GadgetConnection(
    record: MusePairingRecord,
    private val http: MuseHttp,
    private val sockets: LinkSocketFactory,
    private val appVersion: String,
    private val onInvoke: suspend (command: String, params: JsonObject) -> JsonObject,
    private val onState: (LinkState) -> Unit = {},
    private val onRecordChanged: (MusePairingRecord) -> Unit = {},
    private val commands: JsonObject = RegistrationProfiles.minimal,
    private val guide: String = RegistrationProfiles.GUIDE,
    private val onEvent: (String) -> Unit = {},
    private val onVmSelected: (String) -> Unit = {},
    private val forceRefresh: Boolean = false,
    private val displayName: String = gg.neighbor.musedive.core.GadgetIdentity.DISPLAY_NAME,
    // PTT upload phases defer connection work so credentials cannot rotate
    // mid-upload. A voice call only defers token refresh (awaitRefresh):
    // fetch/re-register reconnect must proceed during a call, otherwise a
    // dropped normal link stays down until hangup and the server reports
    // the gadget offline for commands (v0.34 node_offline observation).
    private val awaitMaintenance: suspend () -> Unit = {},
    private val awaitRefresh: suspend () -> Unit = awaitMaintenance,
    private val keys: X25519KeySource = X25519KeySource.Random,
    private val onRefreshFailure: (gg.neighbor.musedive.core.pairing.RefreshCategory, Int) -> Unit = { _, _ -> },
    private val endpoints: (MusePairingRecord) -> MuseEndpoints = MuseEndpoints::of,
) {
    var record: MusePairingRecord = record
        private set

    /** The live session (for uploads and voice turns), or null between connections. */
    @Volatile var session: GadgetSession? = null
        private set

    @Volatile var selectedVmId: String? = null
        private set

    private val backoff = Backoff()
    private val heldBackoff = Backoff(60_000, 1_800_000)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var reopenNow = false

    /** Cuts the current wait short, e.g. when a network comes up. */
    fun reconnectNow() {
        backoff.reset()
        wake.trySend(Unit)
    }

    /**
     * The phone moved to another network ([DefaultNetwork]): the live link is closed and opened again at once,
     * without a backoff or a problem to show.
     */
    fun networkChanged() {
        reopenNow = true
        reconnectNow()
        session?.close()
    }

    suspend fun run(): LinkEnd {
        val userAgent = MuseApi.userAgent(appVersion)
        var rejectedInARow = 0
        var refreshedJustNow = false
        var mustRefresh = forceRefresh
        while (true) {
            awaitMaintenance()
            onState(LinkState.CheckingVm)
            val where = endpoints(record)
            val reply = if (mustRefresh) null else http.send(MuseApi.fetchVmsRequest(record, userAgent, where.apiRoot))
            // Reset on HTTP success, even if the VM list cannot be read or has no selectable VM.
            if (reply?.status == 200) heldBackoff.reset()
            if (!mustRefresh) onEvent("/fetch_vms: HTTP ${reply?.status ?: 0}")
            if (mustRefresh || reply?.status == 401) {
                mustRefresh = false
                // Refreshing again at once would spin, rotating the tokens on every turn.
                if (refreshedJustNow) pause("Muse refused the new token")
                awaitRefresh()
                onState(LinkState.RefreshingToken)
                val refresh = try { http.send(MuseApi.refreshRequest(record, userAgent, where.apiRoot)) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }
                refreshedJustNow = false
                onEvent("Refresh: HTTP ${refresh?.status ?: 0}")
                when (val verdict = RefreshVerdict.of(refresh)) {
                    is RefreshVerdict.Rotated -> {
                        record = record.copy(accessToken = verdict.accessToken, refreshToken = verdict.refreshToken)
                        onRecordChanged(record)
                        onEvent("Refresh: PASS (Keystore updated)")
                        refreshedJustNow = true
                    }
                    RefreshVerdict.Expired -> {
                        onRefreshFailure(gg.neighbor.musedive.core.pairing.RefreshCategory.EXPIRED, 401)
                        return LinkEnd.PAIR_AGAIN
                    }
                    is RefreshVerdict.Held -> {
                        onRefreshFailure(gg.neighbor.musedive.core.pairing.RefreshCategory.HELD, verdict.httpStatus)
                        mustRefresh = false
                        val ms = heldBackoff.next()
                        onState(LinkState.Retrying("token refresh held (HTTP ${verdict.httpStatus})", ms))
                        // Network flapping cannot interrupt this wait. Explicit restart cancels this coroutine.
                        delay(ms)
                        wake.tryReceive()
                    }
                    // The refresh token may still be good: losing the pairing over a dropped reply would force a re-pair.
                    RefreshVerdict.NoAnswer -> {
                        onRefreshFailure(gg.neighbor.musedive.core.pairing.RefreshCategory.NO_ANSWER, refresh?.status ?: 0)
                        mustRefresh = true; pause("token refresh no answer (HTTP ${refresh?.status ?: 0})") }
                }
                continue
            }
            refreshedJustNow = false
            val vms = reply?.takeIf { it.status == 200 }?.let { MuseApi.parseVms(it.body) }.orEmpty()
            val selected = MuseVmSelector.select(vms, record.preferredVmId)
            if (selected == null) {
                pause(if (reply == null) "network" else "no Muse VM (HTTP ${reply.status})")
                continue
            }
            val (vm, sessionId) = selected
            selectedVmId = sessionId
            onVmSelected(vm.vmName.ifEmpty { vm.vmId })
            onState(LinkState.Connecting(sessionId))
            // Wakes and switches from before this link are settled by opening it; they must not cut its next wait.
            wake.tryReceive()
            reopenNow = false
            awaitMaintenance()
            val socket = sockets.open(where.noiseUrl(sessionId), MuseApi.noiseHeaders(vm.vmAuthToken, userAgent))
            val current = GadgetSession(
                socket = socket,
                registerParams = MuseApi.registerParams(record.nodeId, appVersion, commands, displayName),
                guide = guide,
                onEvent = onEvent,
                onInvoke = onInvoke,
                onRegistered = {
                    backoff.reset()
                    onState(LinkState.Connected)
                },
                keys = keys,
            )
            session = current
            val outcome = try {
                current.run()
            } finally {
                session = null
            }
            if (reopenNow) {
                rejectedInARow = 0
                continue
            }
            when (outcome) {
                GadgetSession.Outcome.Unpaired -> return LinkEnd.UNPAIRED
                // A stale VM token: fetch a fresh one at once, but do not spin if the VM keeps refusing.
                GadgetSession.Outcome.AuthRejected -> if (++rejectedInARow > 1) pause("VM token refused")
                GadgetSession.Outcome.Forbidden -> pause("refused by Muse")
                // Exception/response text must not become a status line or diagnostic reason.
                is GadgetSession.Outcome.Closed -> pause("link closed")
            }
            if (outcome != GadgetSession.Outcome.AuthRejected) rejectedInARow = 0
        }
    }

    private suspend fun pause(reason: String) {
        wake.tryReceive()
        val ms = backoff.next()
        onState(LinkState.Retrying(reason, ms))
        withTimeoutOrNull(ms) { wake.receive() }
    }
}
