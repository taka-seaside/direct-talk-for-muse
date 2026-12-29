#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-/home/hatch/jdk-17.0.21+9}"
export PATH="$JAVA_HOME/bin:$PATH"
test -f out/classes.jar || { echo 'Run ./build.sh first'; exit 1; }
CP="$PWD/out/classes.jar:$PWD/out/audio-java.jar"
for dep in libs/*.jar; do CP="$CP:$PWD/$dep"; done
tools/kotlinc/bin/kotlinc -jvm-target 17 -Xfriend-paths="$PWD/out/classes.jar" -no-stdlib -no-reflect -classpath "$CP" -d out/checks.jar tests/*.kt
java -cp "out/checks.jar:$CP" directtest.V44ChecksKt | tee out/v44-checks.txt
java -cp "out/checks.jar:$CP" directtest.V43ChecksKt | tee out/v43-checks.txt
java -cp "out/checks.jar:$CP" directtest.V42ChecksKt | tee out/v42-checks.txt
java -cp "out/checks.jar:$CP" directtest.V41ChecksKt | tee out/v41-checks.txt
java -cp "out/checks.jar:$CP" directtest.V40ChecksKt | tee out/v40-checks.txt
java -cp "out/checks.jar:$CP" directtest.V39ChecksKt | tee out/v39-checks.txt
java -cp "out/checks.jar:$CP" directtest.V38ChecksKt | tee out/v38-checks.txt
java -cp "out/checks.jar:$CP" directtest.V37ChecksKt | tee out/v37-checks.txt
java -cp "out/checks.jar:$CP" directtest.V36ChecksKt | tee out/v36-checks.txt
java -cp "out/checks.jar:$CP" directtest.V35ChecksKt | tee out/v35-checks.txt
java -cp "out/checks.jar:$CP" directtest.V34ChecksKt | tee out/v34-checks.txt
java -cp "out/checks.jar:$CP" directtest.V33ChecksKt | tee out/v33-checks.txt
java -cp "out/checks.jar:$CP" directtest.V32ChecksKt | tee out/v32-checks.txt
java -cp "out/checks.jar:$CP" directtest.V31ChecksKt | tee out/v31-checks.txt
java -cp "out/checks.jar:$CP" directtest.V30ChecksKt | tee out/v30-checks.txt
java -cp "out/checks.jar:$CP" directtest.V29ChecksKt | tee out/v29-checks.txt
java -cp "out/checks.jar:$CP" directtest.V28ChecksKt | tee out/v28-checks.txt
java -cp "out/checks.jar:$CP" directtest.V27ChecksKt | tee out/v27-checks.txt
java -cp "out/checks.jar:$CP" directtest.V26ChecksKt | tee out/v26-checks.txt
java -cp "out/checks.jar:$CP" directtest.V25ChecksKt | tee out/v25-checks.txt
java -cp "out/checks.jar:$CP" directtest.V24ChecksKt | tee out/v24-checks.txt
java -cp "out/checks.jar:$CP" directtest.V23ChecksKt | tee out/v23-checks.txt
java -cp "out/checks.jar:$CP" directtest.V22ChecksKt | tee out/v22-checks.txt
java -cp "out/checks.jar:$CP" directtest.V21ChecksKt | tee out/v21-checks.txt
java -cp "out/checks.jar:$CP" directtest.V20ChecksKt | tee out/v20-checks.txt
java -cp "out/checks.jar:$CP" directtest.V19ChecksKt | tee out/v19-checks.txt
java -cp "out/checks.jar:$CP" directtest.V18ChecksKt | tee out/v18-checks.txt
java -cp "out/checks.jar:$CP" directtest.V17ChecksKt | tee out/v17-checks.txt
java -cp "out/checks.jar:$CP" directtest.CoreChecksKt | tee out/core-checks.txt
java -cp "out/checks.jar:$CP" directtest.V06ChecksKt | tee out/v06-checks.txt
java -cp "out/checks.jar:$CP" directtest.V07ChecksKt | tee out/v07-checks.txt
java -cp "out/checks.jar:$CP" directtest.V08ChecksKt | tee out/v08-checks.txt
java -cp "out/checks.jar:$CP" directtest.V10ChecksKt | tee out/v10-checks.txt
java -cp "out/checks.jar:$CP" directtest.V11ChecksKt | tee out/v11-checks.txt
java -cp "out/checks.jar:$CP" directtest.V12ChecksKt | tee out/v12-checks.txt
java -cp "out/checks.jar:$CP" directtest.V13ChecksKt | tee out/v13-checks.txt
java -cp "out/checks.jar:$CP" directtest.V14ChecksKt | tee out/v14-checks.txt
java -cp "out/checks.jar:$CP" directtest.V15ChecksKt | tee out/v15-checks.txt
java -cp "out/checks.jar:$CP" directtest.V15ReviewChecksKt | tee out/v15-review-checks.txt
java -cp "out/checks.jar:$CP" directtest.V16ChecksKt | tee out/v16-checks.txt


printf '== Java audio pure checks ==\n'
mkdir -p out/java-checks
AJAR="${ANDROID_SDK_ROOT:-/home/hatch/android-sdk}/platforms/android-35/android.jar"
javac -encoding UTF-8 --release 8 -classpath "$AJAR" -d out/java-checks src-java/jp/seaside/pibridge/*.java tests-java/jp/seaside/pibridge/*.java
java -cp out/java-checks jp.seaside.pibridge.AudioCoreTests | tee out/java-checks.txt
java -cp "out/java-checks:$AJAR" jp.seaside.pibridge.CallAudioCueTests | tee out/cue-checks.txt
java -cp "out/java-checks:$AJAR" jp.seaside.pibridge.V08AudioTests | tee out/v08-audio-checks.txt
java -cp "out/java-checks:$AJAR" jp.seaside.pibridge.V44AudioTests | tee out/v44-audio-checks.txt
python3 - <<'PY'
from pathlib import Path
counts = [sum(line.startswith('PASS ') for line in (Path('out')/name).read_text().splitlines())
          for name in ['core-checks.txt', 'v06-checks.txt', 'v07-checks.txt', 'v08-checks.txt', 'v10-checks.txt', 'v11-checks.txt', 'v12-checks.txt', 'v13-checks.txt', 'v14-checks.txt', 'v15-checks.txt', 'java-checks.txt', 'cue-checks.txt', 'v08-audio-checks.txt']]
assert counts[0] >= 80 and all(n > 0 for n in counts)
# v0.11 removes THINK-only scheduling/cue cases and adds three Java OFF/two-cue cases.
# Keep exact counts for every other suite; do not silently lose existing idle/barge/start/end checks.
assert counts[:5] == [80, 32, 19, 36, 70] and counts[10:] == [42, 25, 11], counts
assert counts[5] == 127, 'All v0.11 UI/lifecycle/boundary checks must run'
assert counts[6] == 16, 'All v0.12 auto-start checks must run'
assert counts[7] == 25, 'All v0.13 in-call toggle and meta checks must run'
assert counts[8] == 193, 'All v0.14 protocol/probe/UI/chunk and F1-F10 regression checks must run'
assert counts[9] == 181, 'All 159 v0.15 checks plus 22 cases generated by the two v0.17 StopReason values must run'
review = sum(line.startswith('PASS ') for line in Path('out/v15-review-checks.txt').read_text().splitlines())
assert review == 72, review
v16 = sum(line.startswith('PASS ') for line in Path('out/v16-checks.txt').read_text().splitlines())
assert v16 == 203, 'All 135 original v0.16 and 68 implementation-review checks must run'
v17 = sum(line.startswith('PASS ') for line in Path('out/v17-checks.txt').read_text().splitlines())
assert v17 == 291, 'All 204 original v0.17 and 87 implementation-review checks must run'
v18 = sum(line.startswith('PASS ') for line in Path('out/v18-checks.txt').read_text().splitlines())
assert v18 == 259, 'All 222 v0.18 checks plus 37 implementation-review race, route-wait and wiring checks must run'
v19 = sum(line.startswith('PASS ') for line in Path('out/v19-checks.txt').read_text().splitlines())
assert v19 == 362, 'All v0.19 checks including F1-F4 header fit, wiring, invalid inputs and geometry boundaries must run'
assert sum(counts) + review + v16 + v17 + v18 == 1682, 'Preserve all pre-v0.19 checks'
v20 = sum(line.startswith('PASS ') for line in Path('out/v20-checks.txt').read_text().splitlines())
assert v20 == 609, 'All 602 original v0.20 and 7 implementation-review boundary, lifecycle and Manifest checks must run'
assert sum(counts) + review + v16 + v17 + v18 + v19 == 2044, 'Preserve all pre-v0.20 checks'
v21 = sum(line.startswith('PASS ') for line in Path('out/v21-checks.txt').read_text().splitlines())
assert v21 == 16, 'All v0.21 window-tier checks must run'
v22 = sum(line.startswith('PASS ') for line in Path('out/v22-checks.txt').read_text().splitlines())
assert v22 == 13, 'All v0.22 identity, permissions, notification isolation, copy and overlay checks must run'
v23 = sum(line.startswith('PASS ') for line in Path('out/v23-checks.txt').read_text().splitlines())
assert v23 == 38, 'All v0.23 assistant entry, lock policy, retrigger and B UI regression checks must run'
v24 = sum(line.startswith('PASS ') for line in Path('out/v24-checks.txt').read_text().splitlines())
assert v24 == 75, 'All v0.24 token classification, held backoff, history, guide and notification checks must run'
v25 = sum(line.startswith('PASS ') for line in Path('out/v25-checks.txt').read_text().splitlines())
assert v25 == 13, 'All v0.25 quiet UI checks must run'
v26 = sum(line.startswith('PASS ') for line in Path('out/v26-checks.txt').read_text().splitlines())
assert v26 == 5, 'All v0.26 contrast checks must run'
v27 = sum(line.startswith('PASS ') for line in Path('out/v27-checks.txt').read_text().splitlines())
assert v27 == 12, 'All v0.27 settings-access checks must run'
v28 = sum(line.startswith('PASS ') for line in Path('out/v28-checks.txt').read_text().splitlines())
assert v28 == 7, 'All v0.28 notification and settings-border checks must run'
v29 = sum(line.startswith('PASS ') for line in Path('out/v29-checks.txt').read_text().splitlines())
assert v29 == 10, 'All v0.29 auto-start queue and switch contrast checks must run'
v30 = sum(line.startswith('PASS ') for line in Path('out/v30-checks.txt').read_text().splitlines())
assert v30 == 10, 'All v0.30 mode-switch command checks must run'
v31 = sum(line.startswith('PASS ') for line in Path('out/v31-checks.txt').read_text().splitlines())
assert v31 == 10, 'All v0.31 audio-stability checks must run'
v32 = sum(line.startswith('PASS ') for line in Path('out/v32-checks.txt').read_text().splitlines())
assert v32 == 8, 'All v0.32 deferred auto-close checks must run'
v33 = sum(line.startswith('PASS ') for line in Path('out/v33-checks.txt').read_text().splitlines())
assert v33 == 8, 'All v0.33 mode-switch return-path checks must run'
v34 = sum(line.startswith('PASS ') for line in Path('out/v34-checks.txt').read_text().splitlines())
assert v34 == 10, 'All v0.34 launch-mode checks must run'
v35 = sum(line.startswith('PASS ') for line in Path('out/v35-checks.txt').read_text().splitlines())
assert v35 == 13, 'All v0.35 thinking-tone checks must run'
v36 = sum(line.startswith('PASS ') for line in Path('out/v36-checks.txt').read_text().splitlines())
assert v36 == 11, 'All v0.36 screen-off mode-switch checks must run'
v37 = sum(line.startswith('PASS ') for line in Path('out/v37-checks.txt').read_text().splitlines())
assert v37 == 5, 'All v0.37 cue-volume checks must run'
v38 = sum(line.startswith('PASS ') for line in Path('out/v38-checks.txt').read_text().splitlines())
assert v38 == 7, 'All v0.38 voice-command setup checks must run'
v39 = sum(line.startswith('PASS ') for line in Path('out/v39-checks.txt').read_text().splitlines())
assert v39 == 5, 'All v0.39 role-request and switch checks must run'
v40 = sum(line.startswith('PASS ') for line in Path('out/v40-checks.txt').read_text().splitlines())
assert v40 == 4, 'All v0.40 switch-geometry checks must run'
v41 = sum(line.startswith('PASS ') for line in Path('out/v41-checks.txt').read_text().splitlines())
assert v41 == 5, 'All v0.41 switch-frame checks must run'
v42 = sum(line.startswith('PASS ') for line in Path('out/v42-checks.txt').read_text().splitlines())
assert v42 == 8, 'All v0.42 pocket consecutive auto-start checks must run'
v43 = sum(line.startswith('PASS ') for line in Path('out/v43-checks.txt').read_text().splitlines())
assert v43 == 43, 'All v0.43 reply, interrupt, BLE drain, TTS deadline and private receiver checks must run'
v44 = sum(line.startswith('PASS ') for line in Path('out/v44-checks.txt').read_text().splitlines())
assert v44 == 47, 'All v0.44 candidate, lifecycle, PCM, cancellation, paced quiet handoff and post-barge new-turn checks must run'
v44java = sum(line.startswith('PASS ') for line in Path('out/v44-audio-checks.txt').read_text().splitlines())
assert v44java == 2, 'Actual Java playback duck and partial-write checks must run'
text = f'PASS: {sum(counts) + review + v16 + v17 + v18 + v19 + v20 + v21 + v22 + v23 + v24 + v25 + v26 + v27 + v28 + v29 + v30 + v31 + v32 + v33 + v34 + v35 + v36 + v37 + v38 + v39 + v40 + v41 + v42 + v43 + v44 + v44java} tests (Kotlin {sum(counts[:10]) + review + v16 + v17 + v18 + v19 + v20 + v21 + v22 + v23 + v24 + v25 + v26 + v27 + v28 + v29 + v30 + v31 + v32 + v33 + v34 + v35 + v36 + v37 + v38 + v39 + v40 + v41 + v42 + v43 + v44} = core {counts[0]} + v0.6 {counts[1]} + v0.7 {counts[2]} + v0.8 {counts[3]} + v0.10 {counts[4]} + v0.11 {counts[5]} + v0.12 {counts[6]} + v0.13 {counts[7]} + v0.14 {counts[8]} + v0.15 {counts[9]} + v0.15 review {review} + v0.16 {v16} + v0.17 {v17} + v0.18 {v18} + v0.19 {v19} + v0.20 {v20} + v0.21 {v21} + v0.22 {v22} + v0.23 {v23} + v0.24 {v24} + v0.25 {v25} + v0.26 {v26} + v0.27 {v27} + v0.28 {v28} + v0.29 {v29} + v0.30 {v30} + v0.31 {v31} + v0.32 {v32} + v0.33 {v33} + v0.34 {v34} + v0.35 {v35} + v0.36 {v36} + v0.37 {v37} + v0.38 {v38} + v0.39 {v39} + v0.40 {v40} + v0.41 {v41} + v0.42 {v42} + v0.43 {v43} + v0.44 {v44}; Java {sum(counts[10:]) + v44java} = core {counts[10]} + cues {counts[11]} + v0.8 {counts[12]} + v0.44 {v44java}). Synthetic data only.'
print(text)
Path('out/test-summary.txt').write_text(text+'\n')
PY
