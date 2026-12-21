// SPDX-License-Identifier: Apache-2.0
package gg.neighbor.musedive.cue

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import gg.neighbor.musedive.MainActivity
import gg.neighbor.musedive.core.ui.*
import gg.neighbor.musedive.link.MuseLinkService

object Notifications {
    const val ID_LINK = 1
    const val ID_PAIR_AGAIN = 2
    const val SUPPRESS_AUTO = "suppressAutoStart"
    // Resident foreground-service notice. The id is unchanged since v0.22 so
    // a silent/minimized choice the user already made in system settings
    // keeps applying; re-creating the channel never raises its importance.
    private const val CHANNEL = "direct_talk_connection"
    // One-shot notices the user may want to hear (pairing expiry). Split out
    // in v0.28 so silencing the resident notice does not silence these, and
    // vice versa. Created at LOW so the split itself introduces no sound;
    // the user can raise it to サウンド in system settings.
    private const val ALERT_CHANNEL = "direct_talk_alerts"
    fun create(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val resident = NotificationChannel(CHANNEL, "Direct Talk接続", NotificationManager.IMPORTANCE_LOW)
        resident.description = "接続・通話・PTTの常駐表示。サイレントでも表示は残ります"
        resident.setShowBadge(false)
        manager.createNotificationChannel(resident)
        val alerts = NotificationChannel(ALERT_CHANNEL, "Direct Talkお知らせ", NotificationManager.IMPORTANCE_LOW)
        alerts.description = "ペアリング失効など、対応が必要なお知らせ"
        manager.createNotificationChannel(alerts)
    }
    fun cancelPairAgain(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID_PAIR_AGAIN)
    }
    fun pairAgain(context: Context): Notification {
        val model = pairAgainNotificationModel()
        val publicVersion = Notification.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(model.publicTitle).setContentText(model.publicText)
            .setCategory(Notification.CATEGORY_STATUS).setLocalOnly(true)
            .setOngoing(model.ongoing).setAutoCancel(model.autoCancel).build()
        return Notification.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(model.title).setContentText(model.text)
            .setContentIntent(PendingIntent.getActivity(context, model.requestCode,
                Intent(context, MainActivity::class.java).setAction("direct.PAIR_AGAIN")
                    .putExtra(SUPPRESS_AUTO, model.suppressAuto).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setVisibility(if (model.privateContent) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setPublicVersion(publicVersion)
            .setOngoing(model.ongoing).setAutoCancel(model.autoCancel).build()
    }
    fun link(context: Context, model: NotificationUiState, beganAt: Long): Notification {
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(model.title).setContentText(model.text)
            .setContentIntent(PendingIntent.getActivity(context, 10,
                Intent(context, MainActivity::class.java).setAction("direct.NOTIFICATION")
                    .putExtra(SUPPRESS_AUTO, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE).setLocalOnly(true)
            .setUsesChronometer(model.chronometer).setShowWhen(model.chronometer)
        if (model.privateContent) {
            // PTT reply body: expandable when unlocked, never on the lock screen.
            builder.setStyle(Notification.BigTextStyle().bigText(model.bigText))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(Notification.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setContentTitle(model.title).setContentText(model.text)
                    .setCategory(Notification.CATEGORY_SERVICE).setLocalOnly(true)
                    .setOngoing(true).setOnlyAlertOnce(true).build())
        } else if (model.publicVisibility) builder.setVisibility(Notification.VISIBILITY_PUBLIC)
        // No sound/vibration defaults are set here: alerting is governed by
        // the channel, whose importance the app never raises after creation.
        if (model.chronometer) builder.setWhen(beganAt)
        for (action in model.actions) {
            val (label, pending) = when (action) {
                NotificationAction.EXTEND -> "+30秒 延長" to MuseLinkService.pendingVoiceExtend(context)
                NotificationAction.MUTE -> "ミュートする" to MuseLinkService.pendingVoiceMute(context)
                NotificationAction.UNMUTE -> "ミュート解除" to MuseLinkService.pendingVoiceMute(context)
                NotificationAction.STOP -> "通話終了" to MuseLinkService.pendingVoiceStop(context)
                NotificationAction.CANCEL -> "中止して終了" to MuseLinkService.pendingVoiceStop(context)
                NotificationAction.PTT_SPEAK_STOP -> "読み上げ停止" to MuseLinkService.pendingPttSpeakStop(context)
                NotificationAction.QUIT -> "終了" to MuseLinkService.pendingQuit(context)
            }
            val actionBuilder = Notification.Action.Builder(null, label, pending)
            if (Build.VERSION.SDK_INT >= 31 && action == NotificationAction.UNMUTE)
                actionBuilder.setAuthenticationRequired(true)
            builder.addAction(actionBuilder.build())
        }
        return builder.build()
    }
}
