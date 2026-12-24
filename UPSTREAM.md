# Upstream and modifications

Source: ClaudeDive for Android / MuseDive for Android, `notef-neighbor/musedive-android`, Apache-2.0.
Extracted from commit `125d04898d6d38ae4569b286c1426cd2b962893f`.
Original LICENSE, NOTICE and THIRD_PARTY_NOTICES.md and retained source headers are preserved.
The pairing/link protocol code includes portions adapted from the Muse Gadget SDK as identified in upstream file headers.

2026-12-19: Extracted the pairing and link layers for Pi Bridge Direct Test. Replaced application/service/UI/notifications;
added registration profile data (full schema copied verbatim from upstream GadgetTools.kt), guide-only default,
explicit verification arguments, BLE lifecycle/GATT guards, storage commit checks, diagnostics and forced refresh.
Crypto primitives, Noise and pairing wire format are retained without algorithm changes.
Model ID, platform and User-Agent prefix retain upstream values. The display name was changed on 2026-12-24 to "Direct Talk (model)" so paired devices are distinguishable in the Muse app.

Dependencies: provided Kotlin 2.4.21, coroutines 1.11.0, serialization 1.13.0, bcprov 1.87,
OkHttp 5.4.0, Okio 3.16.4, JetBrains annotations 13.0. Their embedded legal resources are included in the APK.
Run ./setup-tools.sh once to fetch the pinned dependency/compiler jars (network required for that step);
after that, build.sh works offline. JDK 17, Android SDK 35, Python 3 and bash are external build
prerequisites. No Gradle, original checkout or production Pi Bridge tree is required.
