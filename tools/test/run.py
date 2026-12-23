"""Compare the host JNI core and Kotlin fallback after an NDK-enabled APK build."""
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/build"))
import compile_home
import jni_headers
import native_pixels

SDK = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
           or Path.home() / "Library/Android/sdk")
if not SDK.is_dir():
    SDK = Path.home() / "Android/Sdk"


def verify_dex(apk, out):
    """Compare home and engine members in the signed APK with a full D8 build."""
    bt = SDK / "build-tools/34.0.0"
    jars = [ROOT / "build" / f for f in ("classes.jar", "airplay/engine.jar", "airplay/stdlib.jar")]
    owned = set()
    for jar in jars[:2]:
        with zipfile.ZipFile(jar) as source:
            owned.update("L" + n[:-6] + ";" for n in source.namelist() if n.endswith(".class"))

    def members(dex):
        dump = subprocess.check_output([bt / "dexdump", dex], text=True)
        found = {}
        for block in dump.split("Class descriptor  : ")[1:]:
            owner = block.split("'", 2)[1]
            if owner in owned:
                found[owner] = set(re.findall(r"name +: '(.+)'\s+type +: '(.+)'", block))
        return found

    baseline = out / "baseline"
    baseline.mkdir()
    subprocess.run([bt / "d8", "--release", "--min-api", "24", "--lib",
                    SDK / "platforms/android-34/android.jar", "--output", baseline, *jars], check=True)
    with zipfile.ZipFile(apk) as archive:
        signed = Path(archive.extract("classes.dex", out))
    # File browsing can open Android's installer. Home must never install its own APK.
    bytecode = signed.read_bytes()
    if any(token in bytecode for token in (b"api.github.com/repos/", b"pm install -r",
                                           b"Landroid/content/pm/PackageInstaller$Session;")):
        raise SystemExit("Unexpected self-install code in the APK")
    expected = members(baseline / "classes.dex")
    actual = members(signed)
    if not owned or owned != actual.keys() or owned != expected.keys():
        raise SystemExit(f"Missing DEX classes: {owned - actual.keys()} (D8: {owned - expected.keys()})")
    if ("onLog", "(Ljava/lang/String;)V") not in actual["Lcom/dmamontov/tvoshome/AirPlaySession;"]:
        raise SystemExit("AirPlay log callback missing from DEX")
    for owner in owned:
        missing = expected[owner] - actual[owner]
        if missing:
            raise SystemExit(f"DEX members missing from {owner}: {missing}")
    print(f"DEX retained {len(owned)} home and engine classes and {sum(map(len, expected.values()))} members")


def packaged_jni(apk, out, options):
    """Compare JVM declarations, Android definitions and the exports in the signed APK."""
    clang = native_pixels.ndk_compiler(SDK)
    if clang is None or not clang.with_name("llvm-nm").is_file():
        raise SystemExit("JNI_EXPORTS requires the Android NDK with clang++ and llvm-nm.")
    # Include all prototypes before the definitions. C linkage catches mismatched
    # parameter and return types even when the short JNI symbol stays the same.
    umbrella = out / "home_jni.h"
    expected = jni_headers.header(ROOT / "build/classes", umbrella)
    elf = {"armeabi-v7a": (1, 40), "arm64-v8a": (2, 183), "x86_64": (2, 62)}
    entries = {abi: f"lib/{abi}/{native_pixels.LIB}" for abi in native_pixels.TARGETS}
    with zipfile.ZipFile(apk) as archive:
        paired = subprocess.check_output([
            "javap", "-classpath", ROOT / "build/airplay/engine.jar",
            "io.github.jqssun.airplay.bridge.PairedBridge"
        ], text=True)
        methods = re.findall(r"\bnative\s+[\w.$<>?, ]+\s+(native\w+)\(", paired)
        bridge_exports = {"Java_io_github_jqssun_airplay_bridge_PairedBridge_" + m for m in methods}
        if len(bridge_exports) != 23:
            raise SystemExit("Review the paired receiver methods against the pinned JNI release")
        names = [n for n in archive.namelist() if n.startswith("lib/") and n.endswith("/" + native_pixels.LIB)]
        if sorted(names) != sorted(entries.values()):
            raise SystemExit(f"Expected one tvOS Home library per ABI {list(entries)}, found {names}")
        for abi, triple in native_pixels.TARGETS.items():
            data = archive.read(entries[abi])
            if (len(data) < 20 or data[:4] != b"\x7fELF" or data[5] != 1
                    or (data[4], int.from_bytes(data[18:20], "little")) != elf[abi]):
                raise SystemExit(f"Wrong ELF architecture or malformed library in {entries[abi]}")
            library = out / (abi + ".so")
            library.write_bytes(data)
            symbols = subprocess.check_output([clang.with_name("llvm-nm"), "--dynamic", "--defined-only",
                                               library], text=True)
            actual = set(re.findall(r"\bJava_\w+$", symbols, re.MULTILINE))
            if actual != expected:
                raise SystemExit(f"{abi} JNI exports differ. Missing {sorted(expected - actual)}, "
                                 f"unexpected {sorted(actual - expected)}")
            adapter = out / (abi + "-paired.so")
            adapter.write_bytes(archive.read(f"lib/{abi}/libairplay_paired.so"))
            exported = subprocess.check_output([clang.with_name("llvm-nm"), "--dynamic",
                                                "--defined-only", adapter], text=True)
            if set(re.findall(r"\bJava_\w+$", exported, re.MULTILINE)) != bridge_exports:
                raise SystemExit(f"{abi} paired AirPlay adapter JNI exports differ")
            subprocess.run([clang, "--target=" + triple + "24", *options, "-fno-exceptions", "-fno-rtti",
                            "-fsyntax-only", "-include", umbrella,
                            *native_pixels.JNI_SOURCES], check=True)
            print(f"{abi} JNI signatures and APK exports matched for {len(expected)} methods")


def main():
    system = platform.system().lower()
    if system not in ("darwin", "linux"):
        raise SystemExit("Run the host JNI comparison on macOS or Linux.")
    if os.environ.get("JAVA_HOME"):
        java = Path(os.environ["JAVA_HOME"])
    elif system == "darwin":
        java = Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "17"], text=True).strip())
    else:
        java = Path(shutil.which("java")).resolve().parents[1]
    build = ROOT / "build"
    apk = build / "tvos-home.apk"
    if not apk.is_file() or not (build / "words/ru.bin").is_file():
        raise SystemExit("Build an APK with the NDK first.")
    import check_catalog
    check_catalog.check(apk)
    with tempfile.TemporaryDirectory(prefix="test-home-") as folder:
        out = Path(folder)
        suffix = "dylib" if system == "darwin" else "so"
        lib = out / ("libhome_pixels." + suffix)
        compiler = os.environ.get("CXX", "clang++")
        options = ["-O2", "-std=c++17", "-ffp-contract=off", "-I", str(native_pixels.CPP), "-Wall", "-Wextra", "-Werror"]
        if os.environ.get("JNI_EXPORTS") == "1":
            packaged_jni(apk, out, options)
            verify_dex(apk, out)
        subprocess.run([compiler, *options, "-fPIC", "-shared", "-I", java / "include",
                        "-I", java / "include" / system, native_pixels.CPP / "jni/core_jni.cpp",
                        native_pixels.CPP / "jni/runtime_jni.cpp", native_pixels.CPP / "jni/logic_jni.cpp", "-o", lib],
                       check=True)
        cp = os.pathsep.join(str(p) for p in (out, build / "classes", SDK / "platforms/android-34/android.jar",
                                              build / "airplay/engine.jar", build / "airplay/stdlib.jar"))
        mode_tests = {"NativeCoreTest", "HomePlanTest", "RuntimeRulesTest", "LogicTest", "WatchTest", "CacheFilesTest",
                      "SceneGeometryTest", "SearchRemoteTest", "VolumeKeysTest", "OfferGroupsTest", "MediaBufferTest",
                      "PanelLayoutTest", "ContentRulesTest", "OverlayLayoutTest", "ProfileAudioTest",
                      "PickerKeysTest", "PackageProfilesTest", "ProgramCursorTest", "ShelfCacheTest",
                      "ForecastCacheTest", "WatchItemsTest", "WatchWriteTest", "CloudRowsTest", "ViewerProfilesTest",
                      "FeedRowsTest", "WeatherFeedTest", "SearchRowsTest", "CacheWriteTest", "DirectoryRowsTest",
                      "ReceiveInputTest", "QrLinkTest", "CardWriterTest", "PackageChecklistTest", "PreferenceWritesTest",
                      "WatchShelfTest", "LegacyCssTest", "SlideCodecTest", "SettingsArchiveTest", "AppFolderTest"}
        tests = ["OptimizerTest", "NativeCoreTest", "HomePlanTest", "NativeWordsTest", "TvGridTest", "AirPlayFramesTest", "OverlayRuntimeTest", "AudioDevicesTest", "CacheFilesTest",
                 "RuntimeRulesTest", "FileTreeTest", "DirectoryRowsTest", "FileActionsTest", "LogicTest", "WatchTest",
                 "SceneGeometryTest", "SearchRemoteTest", "VolumeKeysTest", "OfferGroupsTest", "MediaBufferTest", "PanelLayoutTest",
                 "ContentRulesTest", "ModelIndexTest", "ForecastLayoutTest", "InputsTest", "InspectionTest",
                 "OverlayLayoutTest", "ProfileAudioTest", "PickerKeysTest", "PackageProfilesTest",
                 "ProgramCursorTest", "ReceiveInputTest", "QrLinkTest", "PackageChecklistTest", "AppStartupTest", "AppFolderTest",
                 "WatchShelfTest", "LegacyCssTest", "ImageInputTest", "PixelBlurTest"]
        # android.jar supplies method stubs only. Use a local org.json jar when available.
        json_jar = Path(os.environ.get("JSON_JAR") or
                        Path.home() / ".m2/repository/org/json/json/20140107/json-20140107.jar")
        if json_jar.is_file():
            cp = str(json_jar) + os.pathsep + cp
            tests.extend(("CloudItemsTest", "ShelfCacheTest", "ForecastCacheTest", "WatchItemsTest", "WatchWriteTest",
                          "CloudRowsTest", "ViewerProfilesTest", "FeedRowsTest", "WeatherFeedTest",
                          "SearchRowsTest", "CacheWriteTest", "CardWriterTest", "PreferenceWritesTest",
                          "SlideCodecTest", "SettingsArchiveTest"))
        else:
            print("Skipping cloud, shelf, forecast and history tests. Set JSON_JAR to run them.")
        compile_home.kotlin([ROOT / "src/test/kotlin"], cp, out, "checks", friends=[build / "classes"])
        subprocess.run([java / "bin/java", "-Xverify:all", "-cp", cp,
                        "com.dmamontov.tvoshome.HomeBindingsTest",
                        build / "classes", ROOT / "src/main/AndroidManifest.xml"], check=True)
        results = []
        for native in (True, False):
            path = out if native else out / "no-libraries"
            command = [java / "bin/java", "-Xcheck:jni", "-Djava.library.path=" + str(path), "-cp", cp]
            for test in tests:
                if test == "ImageInputTest" and not native:
                    continue  # Pure Kotlin stream wrapper, independent of the JNI library.
                vm = ["-Xmx12m"] if test == "ImageInputTest" else []
                args = []
                if test in ("NativeWordsTest", "ModelIndexTest", "PackageProfilesTest", "PackageChecklistTest"):
                    if test == "NativeWordsTest" and not native:
                        continue
                    args.append(str(apk))
                if test in mode_tests and not native:
                    args.append("fallback")
                subpackage = "present." if test in ("LegacyCssTest", "SlideCodecTest") else ""
                output = subprocess.check_output([*command, *vm, "com.dmamontov.tvoshome." + subpackage + test,
                                                  *args], text=True)
                print(output, end="")
                if test == "NativeCoreTest":
                    results.append(output.split("layoutAndTiming=")[1].strip())
        if results[0] != results[1]:
            raise SystemExit("Geometry or frame times differ between implementations")
        for target in ("native_core_test", "native_pixels_test", "airplay_peers_test"):
            subprocess.run([compiler, *options, "-fsanitize=address,undefined", "-fno-sanitize-recover=all",
                            "-pthread", ROOT / "src/test/cpp" / (target + ".cpp"), "-o", out / target], check=True)
            subprocess.run([out / target], check=True, cwd=out if target == "airplay_peers_test" else None)


if __name__ == "__main__":
    main()
