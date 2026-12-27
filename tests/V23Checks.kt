// SPDX-License-Identifier: Apache-2.0
package directtest

import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.ui.*
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

private const val ns23 = "http://schemas.android.com/apk/res/android"
private const val prefix23 = "gg.neighbor.musedive."
private fun Element.attr23(name: String) = getAttributeNS(ns23, name)
private fun Element.children23(tag: String) = (0 until childNodes.length)
    .mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == tag }
private fun xml23(path: String): Element = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    .newDocumentBuilder().parse(File(path)).documentElement
private fun idle23() = AutoCallController.Conditions(true, true, true, false, VoicePhase.IDLE, false)

fun main() {
    var count = 0
    fun v23(name: String, test: () -> Unit) { test(); count++; println("PASS v23 $name") }
    val manifest = xml23("AndroidManifest.xml")
    val app = manifest.children23("application").single()
    val activities = app.children23("activity")
    val services = app.children23("service")
    val components = activities + services + app.children23("receiver")
    fun component(name: String) = components.single { it.attr23("name") == prefix23+name }
    val main = component("MainActivity")
    val assist = component("AssistActivity")
    val voice = component("DirectVoiceInteractionService")
    val recognition = component("DirectRecognitionService")
    val activitySource = File("src/gg/neighbor/musedive/MainActivity.kt").readText()
    val assistSource = File("src/gg/neighbor/musedive/AssistActivity.kt").readText()
    val sessionSource = File("src/gg/neighbor/musedive/DirectVoiceSession.kt").readText()

    v23("exact component and exported whitelists including private link") {
        val expected = setOf("MainActivity", "AssistActivity", "link.MuseLinkService",
            "DirectVoiceInteractionService", "DirectVoiceSessionService", "DirectRecognitionService", "link.NotificationControlReceiver")
        check(activities.size == 2 && services.size == 4)
        check(components.map { it.attr23("name") }.toSet() == expected.map { prefix23+it }.toSet())
        check(components.filter { it.attr23("exported") == "true" }.map { it.attr23("name") }.toSet() ==
            (expected - setOf("link.MuseLinkService", "link.NotificationControlReceiver")).map { prefix23+it }.toSet())
        check(component("link.MuseLinkService").attr23("exported") == "false")
        check(component("link.NotificationControlReceiver").attr23("exported") == "false")
        for (tag in listOf("provider", "activity-alias")) check(app.children23(tag).isEmpty())
    }
    v23("FQCN and consistent inherited label on every component") {
        check(app.attr23("name") == prefix23+"MuseDiveApp" && app.attr23("label") == "Direct Talk for Muse")
        for (node in components) {
            check(node.attr23("name").startsWith(prefix23))
            check(node.attr23("label").ifEmpty { app.attr23("label") } == "Direct Talk for Muse")
        }
    }
    v23("assist has separate ASSIST and VOICE_COMMAND default filters") {
        val filters = assist.children23("intent-filter")
        check(filters.size == 2)
        check(filters.map { it.children23("action").single().attr23("name") }.toSet() ==
            setOf("android.intent.action.ASSIST", "android.intent.action.VOICE_COMMAND"))
        for (filter in filters) {
            check(filter.children23("category").single().attr23("name") == "android.intent.category.DEFAULT")
            check(filter.children23("data").isEmpty())
        }
    }
    v23("NoDisplay trampoline excludes recents and has no fixed screen wake") {
        for (attr in listOf("excludeFromRecents", "noHistory", "showWhenLocked")) check(assist.attr23(attr) == "true")
        check(assist.attr23("theme") == "@android:style/Theme.NoDisplay")
        check(!assist.hasAttributeNS(ns23, "turnScreenOn"))
        check(!main.hasAttributeNS(ns23, "showWhenLocked") && !main.hasAttributeNS(ns23, "turnScreenOn"))
        check(main.attr23("launchMode") == "singleTop")
    }
    v23("only voice interaction and session services require system bind permission") {
        check(!app.hasAttributeNS(ns23, "permission"))
        for (node in components) {
            val systemBound = node.attr23("name") in setOf(prefix23+"DirectVoiceInteractionService", prefix23+"DirectVoiceSessionService")
            check(node.attr23("permission") == if (systemBound) "android.permission.BIND_VOICE_INTERACTION" else "")
        }
    }
    v23("three system service actions and both XML metadata references") {
        for ((name, action) in listOf("DirectVoiceInteractionService" to "android.service.voice.VoiceInteractionService",
            "DirectVoiceSessionService" to "android.service.voice.VoiceInteractionSessionService",
            "DirectRecognitionService" to "android.speech.RecognitionService")) {
            val filter = component(name).children23("intent-filter").single()
            check(filter.children23("action").single().attr23("name") == action)
        }
        val metadata = voice.children23("meta-data").single()
        check(metadata.attr23("name") == "android.voice_interaction" && metadata.attr23("resource") == "@xml/voice_interaction")
        val speech = recognition.children23("meta-data").single()
        check(speech.attr23("name") == "android.speech" && speech.attr23("resource") == "@xml/recognition_service")
    }
    v23("voice XML names real FQCN classes and enables assist from keyguard") {
        val xml = xml23("res/xml/voice_interaction.xml")
        check(xml.tagName == "voice-interaction-service")
        check(xml.attr23("sessionService") == prefix23+"DirectVoiceSessionService")
        check(xml.attr23("recognitionService") == prefix23+"DirectRecognitionService")
        check(xml.attr23("supportsAssist") == "true" && xml.attr23("supportsLaunchVoiceAssistFromKeyguard") == "true")
    }
    v23("recognition XML has no settings entry that could launch an automatic call") {
        val xml = xml23("res/xml/recognition_service.xml")
        check(xml.tagName == "recognition-service" && !xml.hasAttributeNS(ns23, "settingsActivity"))
    }
    v23("four version owners agree on 43 and 0.43") {
        check(manifest.attr23("versionCode") == "43" && manifest.attr23("versionName") == "0.43")
        check(BuildConfig.VERSION_CODE == 43 && BuildConfig.VERSION_NAME == "0.43")
        val build = File("build.sh").readText()
        check("direct-talk-v0.43.apk" in build && "--version-code 43 --version-name 0.43" in build)
        val verify = File("scripts/verify_apk.py").readText()
        check("direct-talk-v0.42.apk" in verify && "direct-talk-v0.43.apk" in verify)
    }
    v23("exact fourteen existing permissions and no uses BIND permission") {
        val expected = setOf("INTERNET", "ACCESS_NETWORK_STATE", "POST_NOTIFICATIONS", "FOREGROUND_SERVICE",
            "FOREGROUND_SERVICE_SPECIAL_USE", "BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT", "BLUETOOTH",
            "BLUETOOTH_ADMIN", "RECORD_AUDIO", "FOREGROUND_SERVICE_MICROPHONE",
            "FOREGROUND_SERVICE_MEDIA_PLAYBACK", "MODIFY_AUDIO_SETTINGS", "WAKE_LOCK")
        val permissions = manifest.children23("uses-permission")
        check(permissions.size == 14 && permissions.map { it.attr23("name") }.toSet() == expected.map { "android.permission.$it" }.toSet())
    }
    v23("allowed forwarding actions preserve action with exactly three safe flags") {
        for (action in listOf("android.intent.action.ASSIST", "android.intent.action.VOICE_COMMAND")) {
            val launch = checkNotNull(assistLaunch(action))
            check(launch.action == action && launch.flags == 0x34000000)
        }
    }
    v23("trampoline rejects null main history search and arbitrary actions") {
        for (action in listOf(null, "", "android.intent.action.MAIN", "android.intent.action.SEARCH_LONG_PRESS", "custom.action"))
            check(assistLaunch(action) == null)
    }
    v23("forwarding model cannot retain source extras including SUPPRESS_AUTO") {
        val source = mapOf("action" to "android.intent.action.ASSIST", "SUPPRESS_AUTO" to true, "token" to "SYNTHETIC")
        val forwarded = checkNotNull(assistLaunch(source["action"] as String))
        check(forwarded == assistLaunch("android.intent.action.ASSIST"))
        check(AssistLaunch::class.java.declaredFields.filterNot { it.isSynthetic }.map { it.name }.toSet() == setOf("action", "flags"))
    }
    v23("Android adapter constructs a new explicit intent with no copied extras") {
        check("Intent(context, MainActivity::class.java).setAction(action).setFlags(flags)" in assistSource)
        check("assistLaunch(intent.action)" in assistSource)
        check(!Regex("(?:putExtra|putExtras|fillIn|cloneFilter|setData|addCategory|setSelector)\\(").containsMatchIn(assistSource + sessionSource))
    }
    v23("NoDisplay activity always finishes even if activity launch fails") {
        check("try {" in assistSource && "finally {" in assistSource && "finish()" in assistSource)
        check(assistSource.indexOf("finally {") < assistSource.lastIndexOf("finish()"))
    }
    v23("voice session launches assistant first falls back and always hides and finishes") {
        check("assistLaunch(Intent.ACTION_ASSIST)" in sessionSource)
        check(sessionSource.indexOf("startAssistantActivity(") < sessionSource.indexOf("context.startActivity("))
        check(".onFailure" in sessionSource && "try { hide() } finally { finish() }" in sessionSource)
        check("MuseLinkService" !in sessionSource && "putExtras" !in sessionSource && "args?." !in sessionSource)
    }
    v23("recognition callback failure is contained and cancel stop are no ops") {
        val source = File("src/gg/neighbor/musedive/DirectRecognitionService.kt").readText()
        check("runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }" in source)
        check("override fun onCancel(listener: Callback) {}" in source && "override fun onStopListening(listener: Callback) {}" in source)
    }
    v23("API27 methods are guarded with both API26 flag fallbacks") {
        val helper = activitySource.substringAfter("private fun applyAssistLockPolicy()").substringBefore("private fun clearAssistLockSession()")
        check("if (Build.VERSION.SDK_INT >= 27)" in helper)
        check(helper.indexOf("SDK_INT >= 27") < helper.indexOf("setShowWhenLocked("))
        check(helper.indexOf("SDK_INT >= 27") < helper.indexOf("setTurnScreenOn("))
        for (flag in listOf("FLAG_SHOW_WHEN_LOCKED", "FLAG_TURN_SCREEN_ON")) {
            check("window.addFlags(WindowManager.LayoutParams.$flag)" in helper)
            check("window.clearFlags(WindowManager.LayoutParams.$flag)" in helper)
        }
    }
    v23("normal launches cannot show above keyguard or wake screen") {
        check(assistLockPolicy(false, true, true, true) == AssistLockPolicy(false, false))
    }
    v23("fresh paired main assist may show and wake") {
        check(assistLockPolicy(true, true, true, true) == AssistLockPolicy(true, true))
    }
    v23("unpaired assist cannot show or wake") {
        check(assistLockPolicy(true, true, false, true) == AssistLockPolicy(false, false))
    }
    v23("settings developer onboarding cannot show or wake") {
        for (paired in listOf(false, true)) for (wake in listOf(false, true))
            check(assistLockPolicy(true, false, paired, wake) == AssistLockPolicy(false, false))
    }
    v23("restored assist may remain above lock but never wakes again") {
        check(assistLockPolicy(true, true, true, false) == AssistLockPolicy(true, false))
        check("assistWakeRequested = savedInstanceState == null && launchKind(intent) == \"assist\"" in activitySource)
        check("outState.putBoolean(\"assistSession\", assistSession)" in activitySource)
    }
    v23("unlock normal return and non assist intents reset lock policy") {
        check("Intent.ACTION_USER_PRESENT" in activitySource && "clearAssistLockSession()" in activitySource)
        check("if (!keyguard.isKeyguardLocked) clearAssistLockSession()" in activitySource)
        val newIntent = activitySource.substringAfter("override fun onNewIntent(intent: Intent)").substringBefore("override fun onSaveInstanceState")
        check("assistSession = launchKind(intent) == \"assist\"" in newIntent)
        check("assistWakeRequested = assistSession" in newIntent)
    }
    v23("locked settings require successful keyguard dismissal before building views") {
        val open = activitySource.substringAfter("private fun openSettings()").substringBefore("private fun buildSettings()")
        check("keyguard.requestDismissKeyguard(this" in open && "override fun onDismissSucceeded()" in open)
        check(open.indexOf("if (keyguard.isKeyguardLocked)") < open.indexOf("screen = Screen.SETTINGS"))
        check("if (!keyguard.isKeyguardLocked) openSettings()" in open)
        check("screenDeferredForUnlock = screen != Screen.MAIN && keyguard.isKeyguardLocked" in activitySource)
        check("if (screenDeferredForUnlock) return" in activitySource)
    }
    v23("rePair interruption clears editable and pending tokens and stops pairing before main") {
        val entry = activitySource.substringAfter("override fun onNewIntent(intent: Intent)").substringBefore("override fun onSaveInstanceState")
        val cleanup = entry.substringAfter("if (screen == Screen.ONBOARDING)").substringBefore("screen = Screen.MAIN")
        check("token?.text?.clear(); app.draftToken = \"\"; app.pendingToken = \"\"" in cleanup)
        check("if (app.status.pairingActive.value) action(MuseLinkService.STOP_PAIR)" in cleanup)
        check("rePair = false; pairAttempt = false" in cleanup)
    }
    v23("active call phases ignore relaunch without pending redial or suppressing auto close") {
        for (phase in listOf(VoicePhase.CONNECTING, VoicePhase.LISTENING, VoicePhase.THINKING, VoicePhase.SPEAKING)) {
            val a = AutoCallController()
            a.observe(VoiceSnapshot(phase = phase, audioReady = true), true, true)
            check(!a.launch(false, true, false, idle23().copy(active = true, phase = phase), 0))
            check(!a.pending && !a.gracePending)
            a.observe(VoiceSnapshot(phase = VoicePhase.ENDING, audioReady = true), true, true)
            check(a.observe(VoiceSnapshot(), true, true))
            check(!a.retry(idle23(), 2000))
        }
    }
    v23("PTT and voice busy bit prevents pending even if snapshot still idle") {
        for (active in listOf(false, true)) {
            val a = AutoCallController()
            check(!a.launch(false, true, false, idle23().copy(busy = true, active = active), 0))
            check(!a.pending && !a.gracePending && !a.retry(idle23(), 2000))
        }
        check("busy = app.status.voiceActive.value || app.status.pttProbe.value.active" in activitySource)
    }
    v23("fresh busy launch also cannot reserve a later automatic start") {
        val a = AutoCallController()
        check(!a.launch(true, false, false, idle23().copy(busy = true), 0))
        check(!a.pending && !a.retry(idle23(), 2000))
    }
    v23("retrigger during grace preserves original deadline and starts exactly once") {
        val a = AutoCallController()
        check(a.launch(true, false, false, idle23(), 0))
        for (now in listOf(100L, 900L, 1499L)) check(!a.launch(false, true, false, idle23(), now))
        check(a.gracePending && !a.pending && !a.takeStart(idle23(), 1499))
        check(a.takeStart(idle23(), 1500) && !a.takeStart(idle23(), 3000))
    }
    v23("retrigger cannot replace deferred grace while pause resume retains existing behavior") {
        val a = AutoCallController()
        check(a.launch(true, false, false, idle23(), 0))
        a.deferGrace(100)
        check(!a.launch(false, true, false, idle23(), 200) && a.graceDeferred)
        check(!a.takeStart(idle23(), 2000))
        check(a.resumeGrace(2500) && !a.takeStart(idle23(), 3999) && a.takeStart(idle23(), 4000))
    }
    v23("busy at fire time cannot become pending") {
        for (blocked in listOf(idle23().copy(busy = true), idle23().copy(phase = VoicePhase.CONNECTING))) {
            val a = AutoCallController()
            check(a.launch(true, false, false, idle23(), 0))
            check(!a.takeStart(blocked, 1500) && !a.pending && !a.gracePending)
            check(!a.retry(idle23(), 2000))
        }
    }
    v23("ending and audio cleanup tails retain one pending retry and full grace") {
        for (cleanup in listOf(idle23().copy(active = true), idle23().copy(phase = VoicePhase.ENDING))) {
            val a = AutoCallController()
            check(!a.launch(false, true, false, cleanup, 0) && a.pending)
            check(a.retry(idle23(), 200) && !a.pending)
            check(!a.takeStart(idle23(), 1699) && a.takeStart(idle23(), 1700))
        }
    }
    v23("pending cleanup is dropped if a manual session becomes busy") {
        val a = AutoCallController()
        a.launch(true, false, false, idle23().copy(active = true), 0)
        check(a.pending && !a.retry(idle23().copy(busy = true), 100) && !a.pending)
        check(!a.retry(idle23(), 2000))
    }
    v23("auto off notification unpaired and non main never schedule") {
        for (blocked in listOf(idle23().copy(auto = false), idle23().copy(paired = false), idle23().copy(main = false))) {
            val a = AutoCallController()
            check(!a.launch(true, false, false, blocked, 0) && !a.pending && !a.gracePending)
        }
        val a = AutoCallController()
        check(a.launch(true, false, false, idle23(), 0))
        check(!a.launch(false, true, true, idle23(), 100) && !a.gracePending && !a.pending)
    }
    v23("implemented B onboarding cards back link and live permission colors remain") {
        val onboarding = activitySource.substringAfter("private fun buildOnboarding()").substringBefore("private fun permissions()")
        check("if (step > 1 || rePair) body.item(textLink(" in onboarding)
        check("＜ 前へ" in onboarding && "＜ 設定へ戻る" in onboarding)
        check("val prepare = card()" in onboarding && "val flow = card()" in onboarding)
        check("if (permissions[index]) UiTokens.live else UiTokens.ink" in activitySource)
    }
    v23("implemented B developer separation and settings diagnostic log remain") {
        val settings = activitySource.substringAfter("private fun buildSettings()").substringBefore("private fun buildDeveloper()")
        val developer = activitySource.substringAfter("private fun buildDeveloper()").substringBefore("private fun buildOnboarding()")
        check("診断ログ（直近100行・秘密値と本文なし）" in settings && "Screen.DEVELOPER" in settings)
        check("commands（次回通常link）" !in settings && "commands（次回通常link）" in developer)
        check("BuildConfig.VERSION_NAME" in developer && "＜ 設定へ戻る" in developer)
    }
    v23("ptt reply body is private big text with status-only public version") {
        for (phase in listOf(PttPhase.WAITING_REPLY, PttPhase.SPEAKING, PttPhase.COMPLETED)) {
            val n = NotificationUiState.link(PttProbeSnapshot(phase, sessionId = 7), true, true, 0,
                VoiceSnapshot(), false, "待機", "返信本文テスト")
            check(n.bigText == "返信本文テスト" && n.privateContent && n.publicVisibility)
            check("返信本文テスト" !in n.text && "返信本文テスト" !in n.title)
        }
        val none = NotificationUiState.link(PttProbeSnapshot(PttPhase.SPEAKING), true, true, 0,
            VoiceSnapshot(), false, "待機")
        check(none.bigText == null && !none.privateContent)
        val notifications = File("src/gg/neighbor/musedive/cue/Notifications.kt").readText()
        check("Notification.BigTextStyle().bigText(model.bigText)" in notifications)
        check("Notification.VISIBILITY_PRIVATE" in notifications && "setPublicVersion" in notifications)
        val service = File("src/gg/neighbor/musedive/link/MuseLinkService.kt").readText()
        check("pttReplyNotice = null" in service && "take(4000)" in service)
        check("途中までの返信" in service)
    }
    println("V23 checks done: $count")
}
