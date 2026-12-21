#!/usr/bin/env python3
import pathlib
import re
import zipfile
import os
import subprocess
import xml.etree.ElementTree as ET
root = pathlib.Path(__file__).resolve().parents[1]
out = root/'out'
apk = root/'direct-talk-v0.42.apk'
# Check the four version owners together; badging alone misses stale runtime metadata.
source_manifest = ET.parse(root/'AndroidManifest.xml').getroot()
android = '{http://schemas.android.com/apk/res/android}'
assert source_manifest.get('package') == 'jp.seaside.directtalk'
assert source_manifest.get(android+'sharedUserId') is None
application = source_manifest.find('application')
assert application.get(android+'label') == 'Direct Talk for Muse'
assert application.get(android+'icon') == '@mipmap/ic_launcher'
assert source_manifest.get(android+'versionCode') == '42'
assert source_manifest.get(android+'versionName') == '0.42'
config = (root/'src/gg/neighbor/musedive/BuildConfig.kt').read_text()
assert re.search(r'const val APPLICATION_ID\s*=\s*"jp\.seaside\.directtalk"', config)
assert re.search(r'const val VERSION_CODE\s*=\s*42\b', config)
assert re.search(r'const val VERSION_NAME\s*=\s*"0\.42"', config)
build = (root/'build.sh').read_text()
assert 'direct-talk-v0.42.apk' in build
assert '--version-code 42 --version-name 0.42' in build
badging = (out/'badging.txt').read_text()
assert "package: name='jp.seaside.directtalk' versionCode='42' versionName='0.42'" in badging
assert "application-label:'Direct Talk for Muse'" in badging
assert re.search(r"application-icon-\d+:'res/mipmap-anydpi-v26/ic_launcher.xml'", badging)
assert "minSdkVersion:'26'" in badging and "targetSdkVersion:'35'" in badging
permissions = (out/'permissions.txt').read_text()
actual = set(re.findall(r"uses-permission: name='([^']+)'", permissions))
expected = {'INTERNET', 'ACCESS_NETWORK_STATE', 'POST_NOTIFICATIONS', 'FOREGROUND_SERVICE', 'FOREGROUND_SERVICE_SPECIAL_USE', 'BLUETOOTH_ADVERTISE', 'BLUETOOTH_CONNECT', 'BLUETOOTH', 'BLUETOOTH_ADMIN', 'RECORD_AUDIO', 'FOREGROUND_SERVICE_MICROPHONE', 'FOREGROUND_SERVICE_MEDIA_PLAYBACK', 'MODIFY_AUDIO_SETTINGS', 'WAKE_LOCK'}
assert actual == {'android.permission.'+p for p in expected}, actual
assert len(re.findall(r"uses-permission: name='([^']+)'", permissions)) == 14
for line in permissions.splitlines():
    if "name='android.permission.BLUETOOTH'" in line or "name='android.permission.BLUETOOTH_ADMIN'" in line:
        assert "maxSdkVersion='30'" in line, line
classes = (out/'dexdump.txt').read_text()
for cls in ['pairing/BlePairingPeripheral', 'core/link/GadgetConnection', 'link/PairingStore', 'MainActivity', 'core/link/SideStreams', 'core/link/VoiceAdmissionProbe', 'core/link/VoiceCallSession', 'core/link/ReplyGate', 'core/link/BargeInDetector', 'core/link/IdleActivityDetector', 'core/link/VoiceCallDriver', 'core/link/VoiceUplink', 'core/link/VoiceAudioEngine', 'core/link/MuseTurn', 'core/link/ReplyReader', 'core/link/PttRecorder', 'core/link/PttResampler', 'core/ui/PttRecordingSession', 'link/AndroidPttRecorder', 'core/link/PttProtocol', 'core/link/PttProbe', 'core/link/SessionPttTransport', 'link/AndroidVoiceAudioEngine']:
    assert 'Lgg/neighbor/musedive/'+cls+';' in classes, cls
for cls in ['core/link/PttSilenceDetector', 'core/link/PttCueKind', 'core/link/PttCuePolicy', 'core/link/PttCuePcm', 'core/pairing/PairingJournal', 'core/pairing/PairingHistory', 'core/ui/PttRecordingConditions', 'core/ui/OrbGeometry', 'core/ui/AutoCloseResult', 'core/ui/UiState', 'core/ui/VoiceSnapshot', 'core/ui/NotificationUiState',
            'core/ui/OnboardingValidator', 'core/ui/AutoCallController', 'core/ui/PttProbeSnapshot', 'core/ui/PttStartConditions', 'core/ui/ForegroundState', 'core/tts/TtsSpeaker', 'core/tts/TtsText', 'core/tts/TtsPlaybackQueue', 'core/tts/PttSpeechSession', 'core/tts/EngineTtsSpeaker', 'core/tts/PttSpeechControl', 'link/SystemTtsSpeaker', 'link/AndroidSpeechResources', 'UiPreferences',
            'views/StateCapsule', 'views/OrbRingView', 'views/EndCallButton', 'views/UiTokens']:
    assert 'Lgg/neighbor/musedive/'+cls+';' in classes, cls
activity = source_manifest.find('application/activity')
service = source_manifest.find('application/service')
assert activity.get(android+'launchMode') == 'singleTop'
assert len(source_manifest.findall('application/activity')) == 2
assert activity.get(android+'resizeableActivity') == 'true'
assert activity.get(android+'configChanges') is None
assert service.get(android+'exported') == 'false'
voice_source = (root/'src/gg/neighbor/musedive/core/link/VoiceCallSession.kt').read_text()
assert 'startCueBlocked' not in voice_source
for cls in ['MuseVoice', 'VoiceTurn', 'GadgetTools', 'DeviceGuide', 'UploadForm', 'PairingImport', 'AppPrefs']:
    assert not re.search(r"Class descriptor\s*: 'Lgg/neighbor/musedive/[^']*/"+cls+r"[;$]", classes), cls
for cls in ['CallAudio', 'AudioCore', 'AudioCore$Gate', 'AudioCore$Jitter', 'AudioCore$PlaybackRms']:
    assert 'Ljp/seaside/pibridge/'+cls+';' in classes, cls
java_source = '\n'.join(p.read_text() for p in (root/'src-java').rglob('*.java'))
assert not re.search(r'\b(?:WsClient|CallClient|SecretStore|CallService)\b', java_source)
assert not re.search(r'\b(?:thinkingCue|stopThinkingCue|tickThinking|quietSince|lastThinking|cueThink\w*)\b', voice_source + java_source)
manifest = (out/'manifest.txt').read_text()
assert 'sharedUserId' not in manifest
assert re.search(r'resizeableActivity[^\n]*=true\s*$', manifest, re.M), 'compiled resizeableActivity=true'
assert 'configChanges' not in manifest
# specialUse=0x40000000, microphone=0x80, mediaPlayback=0x2.
assert re.search(r'foregroundServiceType[^\n]*0x40000082', manifest), 'FGS types'
assert not (out/'d8.log').read_text().strip(), 'D8 diagnostics'

assert 'PROPERTY_SPECIAL_USE_FGS_SUBTYPE' in manifest
assert 'android.intent.action.TTS_SERVICE' in manifest
assert source_manifest.find('queries/intent/action').get(android+'name') == 'android.intent.action.TTS_SERVICE'
bt = pathlib.Path(os.environ.get('ANDROID_SDK_ROOT', str(pathlib.Path.home()/'android-sdk')))/'build-tools/35.0.0'

def xmltree(text):
    """Read aapt2's indentation tree, preserving component/attribute ownership."""
    stack = []
    document = None
    for line in text.splitlines():
        indent = len(line) - len(line.lstrip())
        element = re.match(r'\s*E: ([\w-]+)(?:\s|$)', line)
        if element:
            node = ET.Element(element.group(1))
            while stack and stack[-1][0] >= indent:
                stack.pop()
            if stack:
                stack[-1][1].append(node)
            else:
                assert document is None, 'Multiple XML roots'
                document = node
            stack.append((indent, node))
        attribute = re.match(r'\s*A: (?:(http://schemas.android.com/apk/res/android):)?([\w-]+)(?:\(0x[0-9a-fA-F]+\))?=(.*)', line)
        if attribute:
            assert stack, line
            namespace, name, value = attribute.groups()
            value = value.split(' (Raw: ', 1)[0]
            if value.startswith('"'):
                assert value.endswith('"'), line
                value = value[1:-1]
            stack[-1][1].set((android if namespace else '')+name, value)
    assert document is not None, 'Missing compiled XML root'
    return document

prefix = 'gg.neighbor.musedive.'
component_types = {'MainActivity': 'activity', 'AssistActivity': 'activity',
                   'link.MuseLinkService': 'service', 'DirectVoiceInteractionService': 'service',
                   'DirectVoiceSessionService': 'service', 'DirectRecognitionService': 'service'}
exported_names = {prefix+n for n in component_types if n != 'link.MuseLinkService'}
bind_names = {prefix+'DirectVoiceInteractionService', prefix+'DirectVoiceSessionService'}

def verify_components(document, compiled=False, resource_ids=None):
    app = document.find('application')
    assert app is not None and app.get(android+'permission') is None
    assert app.get(android+'name') == prefix+'MuseDiveApp'
    components = [n for n in app if n.tag in {'activity', 'activity-alias', 'service', 'receiver', 'provider'}]
    names = [n.get(android+'name') for n in components]
    assert len(names) == 6 and set(names) == {prefix+n for n in component_types}, names
    assert {n.get(android+'name') for n in components if n.get(android+'exported') == 'true'} == exported_names
    for node in components:
        name = node.get(android+'name')
        assert name.startswith(prefix) and node.tag == component_types[name[len(prefix):]], name
        assert node.get(android+'exported') == ('true' if name in exported_names else 'false'), name
        assert node.get(android+'permission') == ('android.permission.BIND_VOICE_INTERACTION' if name in bind_names else None), name
        assert node.get(android+'label', app.get(android+'label')) == 'Direct Talk for Muse', name
    by_name = {n.get(android+'name'): n for n in components}
    main = by_name[prefix+'MainActivity']
    assert main.get(android+'launchMode') == ('1' if compiled else 'singleTop')
    assert main.get(android+'showWhenLocked') is None and main.get(android+'turnScreenOn') is None
    assert main.get(android+'resizeableActivity') == 'true' and main.get(android+'configChanges') is None
    assist = by_name[prefix+'AssistActivity']
    for attr in ['excludeFromRecents', 'noHistory', 'showWhenLocked']:
        assert assist.get(android+attr) == 'true', attr
    assert assist.get(android+'turnScreenOn') is None
    assert assist.get(android+'theme') == ('@0x01030055' if compiled else '@android:style/Theme.NoDisplay')
    filters = assist.findall('intent-filter')
    assert len(filters) == 2
    assert {tuple(a.get(android+'name') for a in f.findall('action')) for f in filters} == {
        ('android.intent.action.ASSIST',), ('android.intent.action.VOICE_COMMAND',)}
    for f in filters:
        assert [c.get(android+'name') for c in f.findall('category')] == ['android.intent.category.DEFAULT']
        assert f.find('data') is None
    for name, action in [('DirectVoiceInteractionService', 'android.service.voice.VoiceInteractionService'),
                         ('DirectVoiceSessionService', 'android.service.voice.VoiceInteractionSessionService'),
                         ('DirectRecognitionService', 'android.speech.RecognitionService')]:
        node = by_name[prefix+name]
        assert len(node.findall('intent-filter')) == 1
        assert [a.get(android+'name') for a in node.findall('intent-filter/action')] == [action]
    for name, metadata_name, resource in [('DirectVoiceInteractionService', 'android.voice_interaction', '@xml/voice_interaction'),
                                           ('DirectRecognitionService', 'android.speech', '@xml/recognition_service')]:
        metadata = by_name[prefix+name].findall('meta-data')
        assert len(metadata) == 1 and metadata[0].get(android+'name') == metadata_name
        assert metadata[0].get(android+'resource') == (resource_ids[resource] if compiled else resource)
    uses = document.findall('uses-permission')
    assert len(uses) == 14 and {n.get(android+'name') for n in uses} == {'android.permission.'+p for p in expected}

verify_components(source_manifest)
compiled_manifest = xmltree(manifest)
assert compiled_manifest.get(android+'versionCode') == '42'
assert compiled_manifest.get(android+'versionName') == '0.42'
resources = subprocess.check_output([str(bt/'aapt2'), 'dump', 'resources', str(apk)], text=True)
resource_ids = {}
for name in ['voice_interaction', 'recognition_service']:
    match = re.search(r'\bresource (0x[0-9a-fA-F]+) (?:[\w.]+:)?xml/'+name+r'\b', resources)
    assert match, name
    resource_ids['@xml/'+name] = '@'+match.group(1)
verify_components(compiled_manifest, compiled=True, resource_ids=resource_ids)
for name in ['voice_interaction', 'recognition_service']:
    source = ET.parse(root/f'res/xml/{name}.xml').getroot()
    dumped = subprocess.check_output([str(bt/'aapt2'), 'dump', 'xmltree', str(apk), '--file', f'res/xml/{name}.xml'], text=True)
    (out/f'{name}.txt').write_text(dumped)
    compiled = xmltree(dumped)
    assert compiled.tag == source.tag
    assert compiled.attrib == source.attrib, name
    assert source.get(android+'settingsActivity') is None
    if name == 'voice_interaction':
        assert source.get(android+'sessionService') == prefix+'DirectVoiceSessionService'
        assert source.get(android+'recognitionService') == prefix+'DirectRecognitionService'
        assert source.get(android+'supportsAssist') == 'true'
        assert source.get(android+'supportsLaunchVoiceAssistFromKeyguard') == 'true'
for cls in ['AssistActivity', 'DirectVoiceInteractionService', 'DirectVoiceSessionService', 'DirectVoiceSession', 'DirectRecognitionService']:
    assert 'Lgg/neighbor/musedive/'+cls+';' in classes, cls
certificates = {}
# Previous-version APK is optional: a clean clone builds with a fresh debug key,
# so signature continuity is only checked when the previous APK is present.
candidates = [('0.42', apk)]
previous = root/'direct-talk-v0.41.apk'
if previous.exists():
    candidates.insert(0, ('0.41', previous))
for version, signed_apk in candidates:
    signed = subprocess.check_output([str(bt/'apksigner'), 'verify', '--verbose', '--print-certs',
        str(signed_apk)], text=True)
    (out/f'signature-v{version}.txt').write_text(signed)
    assert 'Verified using v2 scheme (APK Signature Scheme v2): true' in signed
    assert 'Verified using v3 scheme (APK Signature Scheme v3): true' in signed
    assert 'Number of signers: 1' in signed
    certificates[version] = re.search(r'Signer #1 certificate SHA-256 digest: ([0-9a-f]+)', signed).group(1)
if '0.41' in certificates:
    assert certificates['0.41'] == certificates['0.42'], 'v0.41/v0.42 certificate mismatch'
    (out/'v42-certificate-comparison.txt').write_text('PASS: v0.41 and v0.42 v2/v3 single signer certificates match: '+certificates['0.42']+'\n')
else:
    (out/'v42-certificate-comparison.txt').write_text('SKIP: no previous APK; fresh-key build, certificate: '+certificates['0.42']+'\n')
with zipfile.ZipFile(apk) as z, zipfile.ZipFile(out/'base.apk') as base:
    names = z.namelist()
    for icon in ['res/mipmap-anydpi-v26/ic_launcher.xml',
                 'res/drawable/ic_launcher_background.xml', 'res/drawable/ic_launcher_foreground.xml']:
        assert icon in names, icon
        assert z.read(icon) == base.read(icon), icon
    expected_cues = {'call_start.pcm': 60000, 'call_end.pcm': 60000}
    assert {n for n in names if n.startswith('assets/cues/')} == {'assets/cues/'+n for n in expected_cues}
    for name, size in expected_cues.items():
        data = z.read('assets/cues/'+name)
        assert len(data) == size and len(data) % 2 == 0, name
        assert data == (root/'assets/cues'/name).read_bytes(), name
    dexes = sorted(n for n in names if re.fullmatch(r'classes\d*\.dex', n))
    assert dexes and len(dexes) == len(list((out/'dex').glob('classes*.dex')))
    assert z.getinfo('resources.arsc').compress_type == zipfile.ZIP_STORED
    assert 'okhttp3/internal/publicsuffix/PublicSuffixDatabase.list' in names
    for f in ['LICENSE', 'NOTICE', 'THIRD_PARTY_NOTICES.md', 'UPSTREAM.md']:
        assert 'assets/'+f in names
    assert not any(n.startswith('META-INF/versions/') for n in names)
    # APK's own v1 signature is allowed; original dependency signatures must be absent.
    assert not any(re.match(r'META-INF/(?:BC|BCKEY)', n, re.I) for n in names)
result = f'PASS: four-source version consistency, package/version/SDK, application label/adaptive icon, no sharedUserId, exact 14 permissions, legacy maxSdk, main/UI/assistant classes, source and compiled exported whitelist (activity2/service3; private MuseLinkService), FQCN/bind permissions/assist filters/metadata/NoDisplay, voice XML, singleTop, excluded classes, FGS types/property, audio isolation, no call thinking cue code/assets, v2/v3 certificate (previous-version match when present), resources.arsc STORE, dependency resources, notices, two unchanged PCM cues (60000/60000 bytes), all {len(dexes)} dex files. APK: {apk.stat().st_size:,} bytes.'
print(result)
(out/'verification.txt').write_text(result+'\n')
