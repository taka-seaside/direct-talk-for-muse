// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.ui.*
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

// Match comments and literals together so // inside a quoted URL is not a comment.
private fun literals22(source: String): List<String> = Regex(
    "//[^\\r\\n]*|/\\*[\\s\\S]*?\\*/|\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\[\\s\\S]|[^\"\\\\])*\"|'(?:\\\\[\\s\\S]|[^'\\\\])*'"
).findAll(source).map { it.value }.filter { it.startsWith('"') }.toList()

fun main() {
    var count = 0
    fun v22(name: String, test: () -> Unit) {
        test(); count++; println("PASS v22 $name")
    }
    val ns = "http://schemas.android.com/apk/res/android"
    fun xml(path: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File(path))
    val manifest = xml("AndroidManifest.xml")
    val root = manifest.documentElement
    val app = manifest.getElementsByTagName("application").item(0) as org.w3c.dom.Element
    val activity = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    val notifications = File("src/gg/neighbor/musedive/cue/Notifications.kt").readText()
    val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
    v22("separate application identity label icon and version") {
        check(root.getAttribute("package") == "jp.seaside.directtalk")
        check(!root.hasAttributeNS(ns, "sharedUserId"))
        check(root.getAttributeNS(ns, "versionCode") == "41" && root.getAttributeNS(ns, "versionName") == "0.41")
        check(app.getAttributeNS(ns, "label") == "Direct Talk for Muse")
        check(app.getAttributeNS(ns, "icon") == "@mipmap/ic_launcher")
    }
    v22("existing components and resize contract") {
        check(app.getAttributeNS(ns, "name") == "gg.neighbor.musedive.MuseDiveApp")
        check(manifest.getElementsByTagName("activity").length == 2 && manifest.getElementsByTagName("service").length == 4)
        val main = manifest.getElementsByTagName("activity").item(0) as org.w3c.dom.Element
        val link = manifest.getElementsByTagName("service").item(0) as org.w3c.dom.Element
        check(main.getAttributeNS(ns, "name") == "gg.neighbor.musedive.MainActivity")
        check(main.getAttributeNS(ns, "resizeableActivity") == "true" && !main.hasAttributeNS(ns, "configChanges"))
        check(link.getAttributeNS(ns, "name") == "gg.neighbor.musedive.link.MuseLinkService")
        check(link.getAttributeNS(ns, "exported") == "false")
    }
    v22("exact fourteen permissions with legacy Bluetooth limits") {
        val permissions = manifest.getElementsByTagName("uses-permission")
        val expected = setOf("INTERNET", "ACCESS_NETWORK_STATE", "POST_NOTIFICATIONS", "FOREGROUND_SERVICE",
            "FOREGROUND_SERVICE_SPECIAL_USE", "BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT", "BLUETOOTH",
            "BLUETOOTH_ADMIN", "RECORD_AUDIO", "FOREGROUND_SERVICE_MICROPHONE",
            "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "MODIFY_AUDIO_SETTINGS", "WAKE_LOCK")
        check(permissions.length == 14)
        val actual = (0 until permissions.length).map {
            val permission = permissions.item(it) as org.w3c.dom.Element
            val name = permission.getAttributeNS(ns, "name")
            if (name in setOf("android.permission.BLUETOOTH", "android.permission.BLUETOOTH_ADMIN"))
                check(permission.getAttributeNS(ns, "maxSdkVersion") == "30")
            name
        }.toSet()
        check(actual == expected.map { "android.permission.$it" }.toSet())
    }
    v22("runtime BuildConfig matches application identity and version") {
        check(BuildConfig.APPLICATION_ID == "jp.seaside.directtalk")
        check(BuildConfig.VERSION_CODE == 41 && BuildConfig.VERSION_NAME == "0.41")
    }
    v22("API26 adaptive launcher black background and safe white circle") {
        val sdk = manifest.getElementsByTagName("uses-sdk").item(0) as org.w3c.dom.Element
        check(sdk.getAttributeNS(ns, "minSdkVersion") == "26")
        val icon = xml("res/mipmap-anydpi-v26/ic_launcher.xml")
        check(icon.documentElement.tagName == "adaptive-icon")
        for (layer in listOf("background", "foreground")) {
            val element = icon.getElementsByTagName(layer).item(0) as org.w3c.dom.Element
            check(element.getAttributeNS(ns, "drawable") == "@drawable/ic_launcher_$layer")
        }
        val background = xml("res/drawable/ic_launcher_background.xml")
        check((background.getElementsByTagName("solid").item(0) as org.w3c.dom.Element).getAttributeNS(ns, "color") == "#000000")
        val foreground = xml("res/drawable/ic_launcher_foreground.xml")
        check(foreground.documentElement.tagName == "vector")
        for (size in listOf("width", "height")) check(foreground.documentElement.getAttributeNS(ns, size) == "108dp")
        for (size in listOf("viewportWidth", "viewportHeight")) check(foreground.documentElement.getAttributeNS(ns, size) == "108")
        val path = foreground.getElementsByTagName("path").item(0) as org.w3c.dom.Element
        check(path.getAttributeNS(ns, "fillColor") == "#FFFFFF")
        check(path.getAttributeNS(ns, "pathData") == "M54,27 A27,27 0,1 1,54,81 A27,27 0,1 1,54,27 Z")
    }
    v22("new low importance channel and existing notification small icon") {
        check("private const val CHANNEL = \"direct_talk_connection\"" in notifications)
        check("NotificationChannel(CHANNEL, \"Direct Talk接続\", NotificationManager.IMPORTANCE_LOW)" in notifications)
        check(".setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)" in notifications)
    }
    v22("three notification titles and active-only public visibility") {
        val standby = NotificationUiState.derive(VoiceSnapshot(), false, "待機")
        val voice = NotificationUiState.derive(VoiceSnapshot(phase = VoicePhase.CONNECTING), true, "")
        val ptt = NotificationUiState.link(PttProbeSnapshot(PttPhase.SPEAKING), true, true, 0, VoiceSnapshot(), false, "")
        check(standby.title == "Direct Talk for Muse" && !standby.publicVisibility && !standby.chronometer)
        check(voice.title == "Direct Talk 通話中" && voice.publicVisibility && voice.chronometer)
        check(ptt.title == "Direct Talk PTT" && ptt.publicVisibility && !ptt.chronometer)
        check(ptt.actions == listOf(NotificationAction.PTT_SPEAK_STOP, NotificationAction.QUIT))
        check("if (model.publicVisibility) builder.setVisibility(Notification.VISIBILITY_PUBLIC)" in notifications)
    }
    v22("unmute authentication and extension control preserved") {
        check("if (Build.VERSION.SDK_INT >= 31 && action == NotificationAction.UNMUTE)\n                actionBuilder.setAuthenticationRequired(true)" in notifications)
        check("NotificationAction.EXTEND -> \"+30秒 延長\" to MuseLinkService.pendingVoiceExtend(context)" in notifications)
    }
    v22("all PendingIntents explicitly target component or own package with unique codes") {
        val pending = Regex("PendingIntent\\.(getActivity|getService|getBroadcast)\\(context, (\\d+),\\s*([\\s\\S]*?)PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT\\)")
            .findAll(notifications.replace("model.requestCode", pairAgainNotificationModel().requestCode.toString()) + service).toList()
        check(pending.size == 7)
        check(pending.map { it.groupValues[2].toInt() }.toSet() == setOf(1, 2, 3, 4, 5, 10, 11))
        for (intent in pending) {
            val body = intent.groupValues[3]
            when (intent.groupValues[1]) {
                "getActivity" -> check("Intent(context, MainActivity::class.java)" in body)
                "getService" -> check("Intent(context, MuseLinkService::class.java)" in body)
                "getBroadcast" -> check(Regex("Intent\\((PTT_SPEAK_STOP|VOICE_EXTEND)\\)\\.setPackage\\(context.packageName\\)").containsMatchIn(body))
            }
        }
        check("IntentFilter(PTT_SPEAK_STOP).apply { addAction(VOICE_EXTEND) }" in service)
        check("if (Build.VERSION.SDK_INT >= 33) registerReceiver(controlReceiver, controlFilter, RECEIVER_NOT_EXPORTED)" in service)
        check("unregisterReceiver(controlReceiver)" in service)
    }
    v22("literal audit skips comments and preserves quoted URLs") {
        val sample = "// \"Pi Bridge\"\n/* \"jp.seaside.pibridge.directtest\" */\nval url = \"https://example.invalid/Pi Bridge\""
        check(literals22(sample) == listOf("\"https://example.invalid/Pi Bridge\""))
    }
    v22("no old product name or package in src string literals") {
        val hits = File("src").walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { file ->
            literals22(file.readText()).any { "Pi Bridge" in it || "jp.seaside.pibridge.directtest" in it }
        }.toList()
        check(hits.isEmpty()) { "Old identity literals in: ${hits.joinToString()}" }
    }
    v22("exact unofficial notice in Step1 developer page below version and README opening") {
        val notice = "Direct Talk for Museは非公式アプリであり、Metaとの提携やMetaによる承認・推奨を受けたものではありません。MuseはMetaの商標です。"
        val settings = activity.substringAfter("private fun buildDeveloper()").substringBefore("private fun buildOnboarding()")
        check("Direct Talk for Muse v\u0024{BuildConfig.VERSION_NAME} (\u0024{BuildConfig.VERSION_CODE})\", 12f))\n        body.item(label(\"$notice\", 12f))" in settings)
        val step1 = activity.substringAfter("private fun buildOnboarding()").substringAfter("1 -> {").substringBefore("2 -> {")
        check(notice in step1)
        check(notice in File("README.md").readText().substringBefore("## いちばん簡単な導入"))
    }
    v22("overlay removed while window tier and resize rebuild remain") {
        check(listOf("layoutDiag", "updateLayoutDiag", "windowWidthDp").none { it in activity })
        check("private fun windowHeightDp()" in activity && "mainLayoutTier(windowHeightDp(), resources.configuration.screenHeightDp)" in activity)
        check("addOnLayoutChangeListener" in activity && "currentLayoutTier() != builtTier" in activity)
        check("handler.post { rebuildingLayout = false; if (screen == Screen.MAIN) showScreen() }" in activity)
    }
    println("V22 checks done: $count")
}
