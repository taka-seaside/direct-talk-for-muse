#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Offline, Gradle-free build. Only generated out/ is replaced; the debug key is retained.
set -euo pipefail
cd "$(dirname "$0")"
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_BIN="$(command -v java || true)"
  [ -n "$JAVA_BIN" ] && JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$JAVA_BIN")")")"
  export JAVA_HOME="${JAVA_HOME:-}"
fi
[ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ] || { echo "JDK 17 not found. Set JAVA_HOME (see README)."; exit 1; }
export PATH="$JAVA_HOME/bin:$PATH"
SDK_ROOT="${ANDROID_SDK_ROOT:-$HOME/android-sdk}"
BT="$SDK_ROOT/build-tools/35.0.0"
AJAR="$SDK_ROOT/platforms/android-35/android.jar"
KOTLINC="$PWD/tools/kotlinc/bin/kotlinc"
APK="$PWD/direct-talk-v0.42.apk"
python3 - <<'PY'
from pathlib import Path
import shutil
p=Path('out')
if p.is_symlink(): raise SystemExit('Refusing symlink out/')
if p.exists(): shutil.rmtree(p)
(p/'dex').mkdir(parents=True)
PY
exec > >(tee out/build.log) 2>&1
printf '== Tool versions ==\n'
java -version
"$KOTLINC" -version
java -cp "$PWD/tools/r8-9.6.3.jar" com.android.tools.r8.D8 --version
"$BT/aapt2" version
printf '== Dependency and source gates ==\n'
python3 scripts/package.py prepare
sha256sum libs/*.jar > out/dependency-sha256.txt
printf '== aapt2 ==\n'
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -o out/base.apk -I "$AJAR" --manifest AndroidManifest.xml \
    --min-sdk-version 26 --target-sdk-version 35 --version-code 42 --version-name 0.42 out/res.zip
printf '== Java audio (Android API only, Java 8) ==\n'
mkdir -p out/java
mapfile -t JAVA_SOURCES < <(find src-java -name '*.java' -type f | sort)
javac -encoding UTF-8 --release 8 -classpath "$AJAR" -d out/java "${JAVA_SOURCES[@]}"
jar cf out/audio-java.jar -C out/java .
printf '== Kotlin ==\n'
CP="$AJAR:$PWD/out/audio-java.jar"
for dep in libs/*.jar; do CP="$CP:$PWD/$dep"; done
mapfile -t SOURCES < <(find src -name '*.kt' -type f | sort)
"$KOTLINC" -jvm-target 1.8 -no-stdlib -no-reflect -classpath "$CP" -d out/classes.jar "${SOURCES[@]}"
printf '== d8 (all dependencies, multi-dex) ==\n'
# SDK35 D8 8.6 predates Kotlin 2.4 metadata (5,372 warnings). Use R8 9.6.3 D8
# (tools/r8-9.6.3.jar, from Google Maven) which rewrites it cleanly; keep full log.
if ! java -Xmx2g -cp "$PWD/tools/r8-9.6.3.jar" com.android.tools.r8.D8 \
    --min-api 26 --lib "$AJAR" --output out/dex out/classes.jar out/audio-java.jar out/dependencies/*.jar > out/d8.log 2>&1; then
    tail -n 60 out/d8.log
    exit 1
fi
printf 'D8 complete; diagnostics: %s lines (out/d8.log)\n' "$(wc -l < out/d8.log)"
if rg -q 'Warning:' out/d8.log; then
    printf 'WARNING: D8 emitted diagnostics.\n'
fi
printf '== APK assembly ==\n'
python3 scripts/package.py assemble
"$BT/zipalign" -p -f 4 out/unsigned.apk out/aligned.apk
if [ ! -f debug.keystore ]; then
    keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname 'CN=Direct Talk Debug,O=Local Build,C=JP'
    chmod 600 debug.keystore
fi
"$BT/apksigner" sign --ks debug.keystore --ks-key-alias androiddebugkey --ks-pass pass:android \
    --key-pass pass:android --out "$APK" out/aligned.apk
printf '== Verification ==\n'
"$BT/apksigner" verify --verbose "$APK" | tee out/signature.txt
"$BT/zipalign" -c -v 4 "$APK" > out/zipalign.txt
"$BT/aapt2" dump badging "$APK" > out/badging.txt
"$BT/aapt2" dump permissions "$APK" > out/permissions.txt
"$BT/aapt2" dump xmltree "$APK" --file AndroidManifest.xml > out/manifest.txt
for dex in out/dex/classes*.dex; do "$BT/dexdump" -l plain "$dex"; done > out/dexdump.txt
python3 scripts/verify_apk.py
sha256sum "$APK" | tee out/apk-sha256.txt
printf 'Build complete: %s\n' "$APK"
