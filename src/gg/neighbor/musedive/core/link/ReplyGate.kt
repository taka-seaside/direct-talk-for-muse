// Port of Muse Gadget SDK voice_gate.py, commit e924c05.
// Copyright (c) Meta Platforms, Inc. and affiliates. Apache-2.0; see NOTICE.
// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.muse.*
import kotlinx.serialization.json.JsonObject

/** Provider identities stay private: only verdicts and flush flags leave the gate. */
internal class ReplyGate {
    enum class Verdict { DROP, HOLD, PLAY }
    private enum class State { STALE, WAITING, PLAYING, CONTINUING }
    private val ids = linkedMapOf<String, State>()
    private val items = mutableSetOf<String>()
    private var fenced = false
    private var item: String? = null
    var confirmed = false; private set
    private var blocked = false
    private var turnFresh = false
    private var flushPlaying = false
    private var flushWaiting = false
    var openResponse: String? = null; private set
    private var wordsFenced = false
    private var wordsIds = mutableListOf<String>()
    private var inputGeneration = 0L
    private val inputGenerations = linkedMapOf<String, Long>()
    private val responseGenerations = linkedMapOf<String, Long>()
    private val completedResponses = mutableSetOf<String>()
    private val cancelledGenerations = mutableSetOf<Long>()
    private val cancelQueue = ArrayDeque<String>()
    private var endedGeneration: Long? = null
    /** Keep new PCM private until this input's late response can be cancelled. */
    val awaitingCancel get() = inputGeneration in cancelledGenerations
    /** Reserve only this input's response. A later input must never inherit its cancel. */
    fun localInterrupt() {
        val response = openResponse
        if (response != null) {
            cancelQueue.addLast(response)
            rememberStale(response)
        } else if (endedGeneration != inputGeneration) cancelledGenerations.add(inputGeneration)
        interrupt()
    }
    fun takeCancel(): String? = cancelQueue.removeFirstOrNull()
    private fun rememberStale(response: String) {
        if (response !in ids && ids.size == MAX_IDS) invalid()
        ids[response] = State.STALE
    }
    private fun has(vararg states: State) = ids.values.any { it in states }
    val waiting get() = has(State.WAITING)
    val playing get() = has(State.PLAYING, State.CONTINUING)
    val holding get() = fenced && item != null && !blocked && !confirmed
    fun interrupt(nextItem: String? = null) {
        fenced = true; wordsFenced = true
        replace(State.entries.toSet(), State.STALE)
        item = nextItem; confirmed = false; blocked = false; turnFresh = false
        openResponse = null; flushPlaying = true; flushWaiting = true
    }
    private fun replace(states: Set<State>, target: State) {
        ids.entries.forEach { if (it.value in states) it.setValue(target) }
    }
    fun takeFlush(): Pair<Boolean, Boolean> = (flushPlaying to flushWaiting).also {
        flushPlaying = false; flushWaiting = false
    }
    fun event(event: JsonObject) {
        when (event.string("type")) {
            "input_audio_buffer.speech_started" -> {
                val value = identifier(event.string("item_id"))
                if (value != null) {
                    if (value in items) return
                    if (items.size == MAX_IDS) invalid()
                    items.add(value)
                    inputGenerations[value] = ++inputGeneration
                }
                interrupt(value)
            }
            "hatch.voice.turn_started" -> {
                val value = identifier(event.string("item_id"))
                if (item == null || value == null || identifier(event.string("submission_message_id")) == null) return
                if (value != item) {
                    flushWaiting = flushWaiting || waiting
                    flushPlaying = flushPlaying || has(State.CONTINUING)
                    replace(setOf(State.WAITING, State.CONTINUING), State.STALE)
                    blocked = true; turnFresh = false
                    return
                }
                val hadReply = waiting || playing
                replace(setOf(State.WAITING, State.CONTINUING), State.PLAYING)
                confirmed = true; blocked = false; turnFresh = !hadReply
            }
            "hatch.voice.input_suppressed" -> if (item != null && identifier(event.string("item_id")) == item) interrupt()
            "response.created", "response.done", "response.completed" -> {
                val created = event.string("type") == "response.created"
                val response = identifier(event.obj("response")?.string("id"))
                if (response != null) {
                    if (created && response in completedResponses) return
                    val responseObject = event.obj("response")
                    val input = identifier(event.string("item_id") ?: responseObject?.string("item_id"))
                    // Untagged created events are attributable only before the next speech boundary.
                    val generation = responseGenerations[response] ?: if (input != null) inputGenerations[input]
                        else if (created) inputGeneration else null
                    if (response !in responseGenerations && responseGenerations.size == MAX_IDS) invalid()
                    if (generation != null) responseGenerations[response] = generation
                    if (created) {
                        if (generation in cancelledGenerations) {
                            cancelledGenerations.remove(generation)
                            cancelQueue.addLast(response); rememberStale(response)
                        }
                        if (ids[response] != State.STALE && generation == inputGeneration) {
                            openResponse = response; wordsFenced = false; wordsIds = mutableListOf()
                        } else rememberStale(response)
                    } else {
                        if (response !in completedResponses && completedResponses.size == MAX_IDS) invalid()
                        completedResponses.add(response)
                        if (generation != null) { cancelledGenerations.remove(generation); endedGeneration = generation }
                        if (response == openResponse) openResponse = null
                    }
                }
            }
        }
    }
    fun words(): Verdict {
        if (wordsFenced) return Verdict.DROP
        if (wordsIds.isNotEmpty()) {
            val states = wordsIds.map { ids[it] }
            return if (State.PLAYING in states || State.CONTINUING in states) Verdict.PLAY
                else if (State.WAITING in states) Verdict.HOLD else Verdict.DROP
        }
        if (fenced && (item == null || blocked)) return Verdict.DROP
        return if (holding) Verdict.HOLD else Verdict.PLAY
    }
    fun audio(event: JsonObject): Verdict {
        val response = if (event.string("type") == "continuous_audio_video.delta") identifier(event.string("response_id")) else null
        if (response == null) return if (fenced) Verdict.DROP else Verdict.PLAY
        ids[response]?.let { return verdict(it) }
        if (ids.size == MAX_IDS) invalid()
        val state = when {
            !fenced -> State.PLAYING
            item == null || blocked -> State.STALE
            confirmed -> {
                flushPlaying = flushPlaying || playing
                replace(setOf(State.PLAYING, State.CONTINUING), State.STALE)
                (if (turnFresh) State.PLAYING else State.CONTINUING).also { turnFresh = false }
            }
            else -> {
                flushWaiting = flushWaiting || waiting
                replace(setOf(State.WAITING), State.STALE)
                State.WAITING
            }
        }
        ids[response] = state; wordsIds.add(response)
        return verdict(state)
    }
    private fun verdict(state: State) = when (state) {
        State.WAITING -> Verdict.HOLD
        State.STALE -> Verdict.DROP
        else -> Verdict.PLAY
    }
    companion object {
        const val MAX_IDS = 128
        fun identifier(value: String?): String? = value?.takeIf {
            it.isNotEmpty() && '\u0000' !in it && it.encodeToByteArray().size <= 128 &&
                // Python rejects unpaired surrogate code points while Java replaces them.
                Charsets.UTF_8.newEncoder().canEncode(it)
        }
        private fun invalid(): Nothing = throw VoiceProtocolException(VoiceFailure.INVALID_EVENT)
    }
}
