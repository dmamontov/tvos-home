"""Build the display receiver against the matching upstream Kotlin and JNI release.
Only the media engine is included. No second application is installed or run.
"""
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import zipfile

if __package__:
    from .dependencies import ROOT, pinned
else:
    from dependencies import ROOT, pinned
BUILD = ROOT / 'build' / 'airplay'
COMMIT = 'a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea'
RELEASE = 'https://github.com/jqssun/android-airplay-server/releases/download/v0.0.36/app-release.apk'
ARCHIVE = 'https://codeload.github.com/jqssun/android-airplay-server/tar.gz/' + COMMIT
SOURCE_HASH = '413372e8d7681955b28bb1a1bc29a1631aef4bf1ef94f66cc878b7b03e5b7e44'
RELEASE_HASH = 'b8c7c595ed93f91562feedce92c27800f08f9c84df424f6ac2045e82324cf2a4'
ABIS = ('armeabi-v7a', 'arm64-v8a', 'x86_64')
LIBRARIES = ('libairplay_native.so', 'libc++_shared.so', 'libcrypto.so', 'liboboe.so')


def compiler():
    # Use the bundled compiler when Gradle 8.9 is already cached.
    home = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle'))
    for lib in (home / 'wrapper' / 'dists').glob('gradle-8.9-bin/*/gradle-8.9/lib'):
        std = lib / 'kotlin-stdlib-1.9.23.jar'
        if std.is_file() and (lib / 'kotlin-compiler-embeddable-1.9.23.jar').is_file():
            return ['java', '-cp', str(lib / '*'), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler'], std
    exe = shutil.which('kotlinc')
    if exe:
        return [exe], Path(exe).resolve().parents[1] / 'lib' / 'kotlin-stdlib.jar'
    raise SystemExit('Install Kotlin CLI 1.9.23+ or use a Gradle 8.9 distribution in the wrapper cache.')


def prepare(sdk):
    if __package__:
        from . import airplay_peers, native_pixels
    else:
        import airplay_peers, native_pixels
    BUILD.mkdir(parents=True, exist_ok=True)
    apk = pinned('app-release.apk', RELEASE, RELEASE_HASH)
    src = pinned('upstream.tar.gz', ARCHIVE, SOURCE_HASH)
    clang = native_pixels.ndk_compiler(Path(sdk).resolve().parents[2])
    paired = BUILD / 'paired'
    if paired.exists():
        shutil.rmtree(paired)
    command, std = compiler()
    shutil.copyfile(std, BUILD / 'stdlib.jar')
    prefix = 'android-airplay-server-' + COMMIT + '/'
    inputs = []
    with tarfile.open(src) as archive:
        def read(name):
            return archive.extractfile(prefix + name).read()
        (BUILD / 'COPYING').write_bytes(read('LICENSE'))
        if clang:
            paired.mkdir()
            airplay_peers.build(clang, native_pixels.TARGETS, apk, archive,
                                prefix + 'app/src/main/cpp/', paired, ROOT / 'src/main/cpp', pinned)
        for unit in ('bridge/NativeBridge', 'bridge/RaopCallbackHandler', 'bridge/LogListener', 'renderer/AudioRenderer',
                     'renderer/AudioConfig', 'renderer/DecoderSelector', 'renderer/EglCore',
                     'renderer/VideoPipeline', 'viewmodel/MainViewModel'):
            data = read('app/src/main/kotlin/io/github/jqssun/airplay/' + unit + '.kt')
            if unit == 'bridge/NativeBridge' and clang:
                data = airplay_peers.once(data.decode(), 'object NativeBridge {',
                                           'typealias NativeBridge = PairedBridge\n\nobject PairedBridge {')
                data = airplay_peers.once(data, 'loadLibrary("airplay_native")',
                                           'loadLibrary("airplay_paired")').encode()
            if unit == 'renderer/VideoPipeline':
                # tvOS Home may attach the protected display after the first frame.
                # Preserve the texture transform even when no second frame arrives.
                before = b'st.updateTexImage()\n            hasFrame = true'
                if data.count(before) != 1:
                    raise ValueError('Check the late surface path against the pinned source')
                data = data.replace(before, b'st.updateTexImage()\n            st.getTransformMatrix(texMatrix)\n            hasFrame = true')
                shader = (ROOT / 'src/main/cpp/airplay/airplay_picture.glsl').read_text()
                start = data.index(b'private const val FRAG =')
                end = data.index(b'\n    }', start)
                data = data[:start] + ('private const val FRAG = """' + shader + '"""').encode() + data[end:]
            if unit == 'viewmodel/MainViewModel':
                # The audio renderer exposes this record. Leave all AndroidX UI code out.
                start = data.index(b'data class AudioDebug(')
                data = b'package io.github.jqssun.airplay.viewmodel\n' + data[start:data.index(b'\n)', start) + 2]
            path = BUILD / (unit.split('/')[-1] + '.kt')
            path.write_bytes(data)
            inputs.append(str(path))
    cp = os.pathsep.join([str(sdk), str(std)])
    subprocess.run(command + ['-no-stdlib', '-no-reflect', '-jvm-target', '1.8',
                              '-classpath', cp, '-d', str(BUILD / 'engine.jar')] + inputs, check=True)


def verify_callbacks():
    # JNI looks up methods on the concrete callback object, including the separate log sink.
    prefix = 'android-airplay-server-' + COMMIT + '/app/src/main/cpp/'
    with tarfile.open(pinned('upstream.tar.gz', ARCHIVE, SOURCE_HASH)) as src:
        code = '\n'.join(src.extractfile(prefix + f).read().decode() for f in
                         ('android_raop_callbacks.c', 'log_sink.h'))
    required = set(re.findall(r'GetMethodID\([^;]+?"(on\w+)"\s*,\s*"([^"]+)"', code))
    required.add(('onDisplayKind', '(I)V'))
    signatures = subprocess.check_output(['javap', '-s', '-classpath', str(ROOT / 'build' / 'classes'),
                                          'com.dmamontov.tvoshome.AirPlaySession'], text=True)
    declared = set(re.findall(r'public (?:final )?[\w.]+ (on\w+)\([^)]*\);\s+descriptor: (\S+)', signatures))
    if len(required) < 21 or not required.issubset(declared):
        raise ValueError(f'AirPlay callbacks found: {len(required)}, missing: {required - declared}')
    print(f'AirPlay JNI callbacks verified: {len(required)}')


def package():
    verify_callbacks()
    source = pinned('app-release.apk', RELEASE, RELEASE_HASH)
    with zipfile.ZipFile(source) as native, zipfile.ZipFile(ROOT / 'build' / 'unsigned.apk', 'a',
                                                         compression=zipfile.ZIP_DEFLATED) as out:
        for abi in ABIS:
            for lib in LIBRARIES:
                entry = 'lib/' + abi + '/' + lib
                out.writestr(entry, native.read(entry))
            if (BUILD / 'paired').is_dir():
                lib = 'libairplay_paired.so'
                out.write(BUILD / 'paired' / abi / lib, 'lib/' + abi + '/' + lib)
        out.write(BUILD / 'COPYING', 'assets/airplay/COPYING')
        out.write(ROOT / 'LICENSE', 'assets/airplay/Apache-2.0')


if __name__ == '__main__':
    if sys.argv[1:] == ['package']:
        package()
    elif len(sys.argv) == 3 and sys.argv[1] == 'prepare':
        prepare(sys.argv[2])
    else:
        sys.exit('Usage: airplay.py prepare android.jar | package')
