#!/usr/bin/env bash
# Fetch pinned build-time jars (libs/) and compiler tools (tools/) with SHA-256 checks.
# JDK 17 and Android SDK 35 are separate prerequisites; see README.md.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p libs tools

fetch() { # url dest sha256
  local url="$1" dest="$2" sha="$3"
  if [ -f "$dest" ] && echo "$sha  $dest" | sha256sum -c - >/dev/null 2>&1; then
    echo "OK (cached): $dest"; return
  fi
  echo "Downloading: $dest"
  curl -fL --retry 3 -o "$dest.tmp" "$url"
  echo "$sha  $dest.tmp" | sha256sum -c -
  mv "$dest.tmp" "$dest"
}

M=https://repo1.maven.org/maven2
fetch "$M/org/jetbrains/kotlin/kotlin-stdlib/2.4.21/kotlin-stdlib-2.4.21.jar" libs/kotlin-stdlib-2.4.21.jar bd8250210584cb659847dce9cda660f8e9906e5def7fbebcea93dc6dcb6a88a3
fetch "$M/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.11.0/kotlinx-coroutines-core-jvm-1.11.0.jar" libs/kotlinx-coroutines-core-jvm-1.11.0.jar d1d75aa01dffbb4d1c520e67e4c4e7f5f6174718e7cb4632412503f2f0e604fa
fetch "$M/org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.13.0/kotlinx-serialization-core-jvm-1.13.0.jar" libs/kotlinx-serialization-core-jvm-1.13.0.jar db2eb98f585a408970ce726af9dfbaccbdfe5df498ccd9dba9918d208974302d
fetch "$M/org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.13.0/kotlinx-serialization-json-jvm-1.13.0.jar" libs/kotlinx-serialization-json-jvm-1.13.0.jar 389b0dd9b4b952db889c160a2478b1cbe54680804f5315756108389dbe9df251
fetch "$M/org/bouncycastle/bcprov-jdk18on/1.87/bcprov-jdk18on-1.87.jar" libs/bcprov-jdk18on-1.87.jar 12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa
fetch "$M/com/squareup/okhttp3/okhttp-jvm/5.4.0/okhttp-jvm-5.4.0.jar" libs/okhttp-jvm-5.4.0.jar b15e605ca0a4b12c62ea7f657dad413c236c947e875854767349cdbe20df473c
fetch "$M/com/squareup/okio/okio-jvm/3.16.4/okio-jvm-3.16.4.jar" libs/okio-jvm-3.16.4.jar 2196b993cd34dbbd919e7e01f57a4781b58bee80f86106163e287c20343a96a7
fetch "$M/org/jetbrains/annotations/13.0/annotations-13.0.jar" libs/annotations-13.0.jar ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478
fetch "https://maven.google.com/com/android/tools/r8/9.6.3/r8-9.6.3.jar" tools/r8-9.6.3.jar 1b6a1ae2e088c7821256c71e1e5df7b0d0b1e4ed397bede779bfe116754895ac
fetch "https://github.com/JetBrains/kotlin/releases/download/v2.4.21/kotlin-compiler-2.4.21.zip" tools/kotlin-compiler-2.4.21.zip 7cc140e76daf416a0424a5557f99afd7ca89ebd463ea1101261e3e01c33e75cd

if [ ! -x tools/kotlinc/bin/kotlinc ]; then
  echo "Extracting Kotlin compiler..."
  python3 -c "import zipfile; zipfile.ZipFile('tools/kotlin-compiler-2.4.21.zip').extractall('tools')"
  chmod +x tools/kotlinc/bin/*
fi
echo "Tools ready. Next: ./build.sh"
