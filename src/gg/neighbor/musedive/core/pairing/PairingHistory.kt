// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.core.pairing

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RefreshCategory {
    SUCCESS, EXPIRED, HELD, NO_ANSWER;
    companion object {
        fun fromStoredName(name: String?): RefreshCategory? =
            if (name == "REFUSED") EXPIRED else entries.firstOrNull { it.name == name }
    }
}
enum class PairingClearReason { FORGET, DECRYPTION, EXPIRED }
data class PairingHistory(val pairedAtMs: Long? = null, val lastRefreshSuccessAtMs: Long? = null,
    val refreshSuccessCount: Long = 0, val lastRefreshResult: RefreshCategory? = null,
    val lastRefreshHttpStatus: Int = 0, val lastRefreshAtMs: Long? = null) {
    fun refreshed(now: Long) = copy(lastRefreshSuccessAtMs = now, refreshSuccessCount = refreshSuccessCount + 1,
        lastRefreshResult = RefreshCategory.SUCCESS, lastRefreshHttpStatus = 200, lastRefreshAtMs = now)
    fun failed(category: RefreshCategory, status: Int, now: Long): PairingHistory {
        require(category != RefreshCategory.SUCCESS)
        return copy(lastRefreshResult = category, lastRefreshHttpStatus = status, lastRefreshAtMs = now)
    }
    fun cleared(reason: PairingClearReason) = if (reason == PairingClearReason.EXPIRED &&
        lastRefreshResult != null && lastRefreshResult != RefreshCategory.SUCCESS)
        PairingHistory(lastRefreshResult = lastRefreshResult, lastRefreshHttpStatus = lastRefreshHttpStatus,
            lastRefreshAtMs = lastRefreshAtMs) else PairingHistory()
}
/** Ciphertext is deliberately excluded from toString and all published state. */
class PairingStored(val blob: String?, val history: PairingHistory)

/** Production and JVM tests use the same transaction lock and commit/publication rules.
 * The committed snapshot is authoritative even if a failing Android commit changed its memory cache. */
class PairingJournal(initial: PairingStored, private val write: (PairingStored) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis) {
    private var stored = initial
    private val historyState = MutableStateFlow(initial.history)
    val metadata = historyState.asStateFlow()
    private val pairedState = MutableStateFlow(initial.blob != null)
    val paired = pairedState.asStateFlow()
    @Synchronized fun <T> read(block: (String?) -> T): T = block(stored.blob)
    @Synchronized fun savePairing(seal: () -> String, rotated: Boolean, replaceExisting: Boolean): Boolean {
        if (!replaceExisting && stored.blob != null) return false
        val at = now()
        val history = PairingHistory(pairedAtMs = at).let { if (rotated) it.refreshed(at) else it }
        return commit(PairingStored(seal(), history))
    }
    @Synchronized fun saveRefreshed(seal: () -> String): Boolean {
        if (stored.blob == null) return false
        return commit(PairingStored(seal(), stored.history.refreshed(now())))
    }
    @Synchronized fun recordRefreshFailure(category: RefreshCategory, status: Int): Boolean {
        if (stored.blob == null) return false
        return commit(PairingStored(stored.blob, stored.history.failed(category, status, now())))
    }
    @Synchronized fun clear(reason: PairingClearReason): Boolean =
        commit(PairingStored(null, stored.history.cleared(reason)))
    private fun commit(next: PairingStored): Boolean {
        if (!write(next)) return false
        stored = next
        historyState.value = next.history; pairedState.value = next.blob != null
        return true
    }
}
fun pairingDate(at: Long?, zone: TimeZone = TimeZone.getDefault()): String = at?.let {
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = zone }.format(Date(it))
} ?: "記録なし"
fun pairingHistoryLines(paired: Boolean, h: PairingHistory, zone: TimeZone = TimeZone.getDefault()): List<String> {
    val result = when (h.lastRefreshResult) {
        RefreshCategory.SUCCESS -> "成功"
        RefreshCategory.EXPIRED -> "失効" + if (h.lastRefreshHttpStatus == 0) "" else " HTTP ${h.lastRefreshHttpStatus}"
        RefreshCategory.HELD -> "保持して再試行待ち HTTP ${h.lastRefreshHttpStatus}"
        RefreshCategory.NO_ANSWER -> "応答なし" + if (h.lastRefreshHttpStatus == 0) "" else " HTTP ${h.lastRefreshHttpStatus}"
        null -> null
    }
    return listOf("ペアリング: " + if (!paired) "未ペアリング" else h.pairedAtMs?.let { pairingDate(it, zone) } ?: "記録なし（v0.17以前のペアリング）",
        "最終refresh成功: ${pairingDate(h.lastRefreshSuccessAtMs, zone)}",
        "refresh成功回数（v0.17以降）: ${h.refreshSuccessCount}回",
        "最終refresh結果: " + (result?.let { "$it ${pairingDate(h.lastRefreshAtMs, zone)}" } ?: "記録なし"))
}
