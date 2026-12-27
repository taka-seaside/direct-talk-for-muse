// SPDX-License-Identifier: Apache-2.0
// v0.28: settings button border back to the common 1dp weight; resident
// notification channel id is unchanged so the user's silent choice keeps
// applying, the resident notice is explicitly silent, one-shot alerts move
// to their own low channel, and standby copy drops internal diagnostics.
package directtest

import gg.neighbor.musedive.core.ui.*
import java.io.File

private var count28 = 0
private fun check28(name: String, block: () -> Unit) { block(); count28++; println("PASS v28 $name") }
private fun expect28(value: Boolean) { if (!value) error("expectation failed") }

fun main() {
    check28("standby label maps diagnostics to user copy") {
        expect28(NotificationUiState.standbyLabel("接続済み (GUIDE)", "Idle") == "接続済み・待機中")
        expect28(NotificationUiState.standbyLabel("未ペアリング / 待機", "Idle") == "未ペアリング・初期設定が必要です")
        expect28(NotificationUiState.standbyLabel("Noise XX / link.register中 (GUIDE)", "Idle") == "接続しています…")
        expect28(NotificationUiState.standbyLabel("/fetch_vms 確認中", "Idle") == "接続しています…")
        expect28(NotificationUiState.standbyLabel("再試行待機 5s: timeout (GUIDE)", "Idle") == "再接続を待っています")
        expect28(NotificationUiState.standbyLabel("ペアリング失効 / 自動破棄", "Idle") == "ペアリングが失効しました")
        expect28(NotificationUiState.standbyLabel("接続エラー / 再接続可能", "Idle") == "接続エラー・再接続できます")
        expect28(NotificationUiState.standbyLabel("停止", "Idle") == "停止中")
        expect28(NotificationUiState.standbyLabel("停止", "Advertising") == "ペアリングの待ち受け中")
        expect28(NotificationUiState.standbyLabel("停止", "Failed (bluetooth_permission_or_stack)") == "ペアリングできませんでした")
        expect28(NotificationUiState.standbyLabel("something new", "Idle") == "待機中")
    }
    check28("standby label never leaks internal terms") {
        for (link in listOf("接続済み (GUIDE)", "Noise XX / link.register中 (GUIDE)", "Refresh中", "再試行待機 5s: x (GUIDE)"))
            for (pairing in listOf("Idle", "Starting", "Failed (reason)")) {
                val label = NotificationUiState.standbyLabel(link, pairing)
                expect28("GUIDE" !in label && "Idle" !in label && "Noise" !in label && "Refresh" !in label && "/" !in label)
            }
    }
    check28("resident channel id unchanged and alert channel split at low") {
        val n = File("src/gg/neighbor/musedive/cue/Notifications.kt").readText()
        expect28("private const val CHANNEL = \"direct_talk_connection\"" in n)
        expect28("NotificationChannel(CHANNEL, \"Direct Talk接続\", NotificationManager.IMPORTANCE_LOW)" in n)
        expect28("private const val ALERT_CHANNEL = \"direct_talk_alerts\"" in n)
        expect28("NotificationChannel(ALERT_CHANNEL, \"Direct Talkお知らせ\", NotificationManager.IMPORTANCE_LOW)" in n)
        expect28("IMPORTANCE_DEFAULT" !in n && "IMPORTANCE_HIGH" !in n && "IMPORTANCE_MIN" !in n)
        val pair = n.substringAfter("fun pairAgain(context:").substringBefore("fun link(context:")
        expect28("Notification.Builder(context, ALERT_CHANNEL)" in pair && "Notification.Builder(context, CHANNEL)" !in pair)
        val link = n.substringAfter("fun link(context:")
        expect28("Notification.Builder(context, CHANNEL)" in link && "ALERT_CHANNEL" !in link)
    }
    check28("resident notice sets no alerting defaults and is service category local only") {
        val n = File("src/gg/neighbor/musedive/cue/Notifications.kt").readText()
        expect28("setSound" !in n && "setVibrate" !in n && "setDefaults" !in n && "setFullScreenIntent" !in n)
        expect28(".setCategory(Notification.CATEGORY_SERVICE).setLocalOnly(true)" in n)
        expect28(".setOngoing(true).setOnlyAlertOnce(true)" in n)
        expect28("resident.setShowBadge(false)" in n)
        expect28("NotificationAction.QUIT -> \"終了\"" in n && "\"Quit\"" !in n)
    }
    check28("service standby copy goes through the label mapper") {
        val s = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        expect28("NotificationUiState.standbyLabel(app.status.link.value, app.status.pairing.value)" in s)
        expect28("\${app.status.link.value} / \${app.status.pairing.value}" !in s)
    }
    check28("settings border is the common weight in both states") {
        val a = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
        expect28("strokeDp = 1)" in a && "strokeDp = if (state.settingsEnabled) 2" !in a)
        expect28("settingsLight -> UiTokens.ink" in a)
        expect28("settings.alpha = if (state.settingsEnabled) 1f else 0.55f" in a)
    }
    check28("version owners") {
        expect28("versionCode=\"43\"" in File("AndroidManifest.xml").readText())
        expect28("direct-talk-v0.43.apk" in File("build.sh").readText())
    }
    println("V28Checks: $count28 PASS")
}
