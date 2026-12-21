#!/usr/bin/env python3
"""Deterministic dependency normalization and APK resource assembly (standard library only)."""
import pathlib
import re
import sys
import zipfile

root = pathlib.Path(__file__).resolve().parents[1]
out = root / 'out'

def excluded(name):
    return (name.startswith('META-INF/versions/') or name.endswith('module-info.class')
            or name.upper() == 'META-INF/MANIFEST.MF'
            or bool(re.match(r'^META-INF/[^/]+\.(SF|DSA|RSA|EC)$', name, re.I)))

if sys.argv[1] == 'prepare':
    (out / 'dependencies').mkdir(parents=True, exist_ok=True)
    expected = {
        'kotlin-stdlib-2.4.21.jar': 'kotlin/Unit.class',
        'kotlinx-coroutines-core-jvm-1.11.0.jar': 'kotlinx/coroutines/Job.class',
        'kotlinx-serialization-core-jvm-1.13.0.jar': 'kotlinx/serialization/KSerializer.class',
        'kotlinx-serialization-json-jvm-1.13.0.jar': 'kotlinx/serialization/json/Json.class',
        'bcprov-jdk18on-1.87.jar': 'org/bouncycastle/math/ec/rfc7748/X25519.class',
        'okhttp-jvm-5.4.0.jar': 'okhttp3/OkHttpClient.class',
        'okio-jvm-3.16.4.jar': 'okio/Buffer.class',
        'annotations-13.0.jar': 'org/jetbrains/annotations/NotNull.class',
    }
    assert {p.name for p in (root/'libs').glob('*.jar')} == set(expected), 'Unexpected/missing dependency jars'
    for name, sample in sorted(expected.items()):
        with zipfile.ZipFile(root/'libs'/name) as src, zipfile.ZipFile(out/'dependencies'/name, 'w') as dst:
            assert sample in src.namelist(), f'Missing JVM classes: {name}'
            for info in src.infolist():
                if info.filename.endswith('.class') and not excluded(info.filename):
                    dst.writestr(info, src.read(info))
    imports = []
    for path in (root/'src').rglob('*.kt'):
        source = path.read_text()
        imports.extend(str(path.relative_to(root))+": "+line for line in source.splitlines() if line.startswith("import "))
        assert not re.search(r'Dispatchers\s*\.\s*Main\b', source), path
        assert not re.search(r'import gg\.neighbor\.musedive\.(?:a11y|talk|ui|core\.(?:command|plan|cue))\b', source), path
        assert not re.search(r'\b(?:DeviceGuide|GadgetTools|UploadForm|AppPrefs|PairingImport)\.', source), path
    for path in (root/'src-java').rglob('*.java'):
        source = path.read_text()
        assert not re.search(r'\b(?:WsClient|CallClient|SecretStore|CallService)\b', source), path
        imports.extend(str(path.relative_to(root))+": "+line for line in source.splitlines() if line.startswith("import "))
    (out/'import-audit.txt').write_text('\n'.join(imports)+'\n')
    print('PASS: JVM jar classes, excluded dependencies, Dispatchers.Main gate')
else:
    resources = {}
    services = {}
    for jar in sorted((root/'libs').glob('*.jar')):
        with zipfile.ZipFile(jar) as z:
            for name in z.namelist():
                if name.endswith(('/', '.class')) or excluded(name):
                    continue
                data = z.read(name)
                if name.startswith('META-INF/services/'):
                    services.setdefault(name, set()).update(line for line in data.decode().splitlines() if line.strip())
                elif name not in resources:
                    resources[name] = data
                elif resources[name] != data:
                    # Preserve colliding legal notices under per-dependency asset names.
                    resources[f'assets/dependency-notices/{jar.stem}/{name}'] = data
    for name, lines in services.items():
        resources[name] = ('\n'.join(sorted(lines))+'\n').encode()
    for name in ['LICENSE', 'NOTICE', 'THIRD_PARTY_NOTICES.md', 'UPSTREAM.md']:
        resources['assets/'+name] = (root/name).read_bytes()
    for pcm in sorted((root/'assets/cues').glob('*.pcm')):
        resources['assets/cues/'+pcm.name] = pcm.read_bytes()
    with zipfile.ZipFile(out/'base.apk') as src, zipfile.ZipFile(out/'unsigned.apk', 'w') as dst:
        for info in src.infolist():
            if info.filename == 'resources.arsc':
                info.compress_type = zipfile.ZIP_STORED
            dst.writestr(info, src.read(info))
        for dex in sorted((out/'dex').glob('classes*.dex')):
            dst.write(dex, dex.name, compress_type=zipfile.ZIP_DEFLATED)
        for name, data in sorted(resources.items()):
            dst.writestr(name, data, compress_type=zipfile.ZIP_DEFLATED)
    print('Packaged all dex files, dependency resources/services and legal notices')
