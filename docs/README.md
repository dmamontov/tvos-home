**English** · [Русский](ru/BUILD.md) · [简体中文](zh/BUILD.md)

# Build tvOS Home

[Overview and installation](../README.md) · [Project rules](../AGENTS.md) · [GitHub Actions](../.github/workflows/ci.yml)

## Project layout

| Directory | Contents |
| --- | --- |
| `src/main/kotlin/com/dmamontov/tvoshome/` | Android entry point and Kotlin files grouped by feature |
| `src/main/cpp/` | Native features, JNI bindings and third-party code |
| `src/main/res/`, `src/main/assets/` | Android resources, fonts, images and local web pages |
| `src/test/kotlin/`, `src/test/cpp/` | JVM tests and native tests |
| `tools/build/`, `tools/test/` | Build scripts and test runners |

## Tools

Use JDK 17, Kotlin CLI 1.9.23, Python 3.10 or newer, curl, zip and the Android SDK command-line tools. The host tests also use Clang with AddressSanitizer and UndefinedBehaviorSanitizer. The [CI workflow](../.github/workflows/ci.yml) contains the exact download URLs and SHA-256 checks for Kotlin and the test library.

Set `JAVA_HOME` and `ANDROID_HOME` to your JDK and SDK directories. Put `kotlinc`, `sdkmanager` and `java` on your path. On macOS or Linux, run these commands from the repository root.

```sh
sdkmanager "platforms;android-34" "build-tools;34.0.0" "ndk;27.2.12479018"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/build-tools/34.0.0:$PATH"
bash build.sh
zipalign -c 4 build/tvos-home.apk
apksigner verify --verbose --print-certs build/tvos-home.apk
```

On Windows, install the same SDK packages and run `./build.ps1` in PowerShell. Keep `python`, `curl` and the Kotlin command line tools on your path. Run the host tests on macOS or Linux.

Both scripts recreate `build/`. They compile Kotlin, package resources with AAPT2 and shrink the Kotlin runtime with R8. The NDK builds tvOS Home library and paired receiver adapter for ARMv7, ARM64 and x86-64. Without the NDK the app falls back to Kotlin for supported operations. Use the NDK for feature parity and for tests.

## Tests

The host checks use the real JSON implementation in place of Android SDK stubs. Set `JSON_JAR` to a local copy of `org.json:json:20140107`, or download it as follows.

```sh
mkdir -p builds/test
export JSON_JAR="$PWD/builds/test/json.jar"
curl -fsSL --retry 3 -o "$JSON_JAR" https://repo.maven.apache.org/maven2/org/json/json/20140107/json-20140107.jar
echo "8e5aa0a368bee60347b5a4ad861d9f68c7793f60deeea89efd449eb70d5ae622  $JSON_JAR" | shasum -a 256 -c -
JNI_EXPORTS=1 python3 -u tools/test/run.py
```

Without this JAR the runner skips tests for search, feeds, history and storage formats. With `JNI_EXPORTS=1` it also checks the signed APK against the JVM signatures and a separate D8 build. The last steps run the C++ tests under sanitizers. These checks never connect to a TV.

## Receiver sources

The first build downloads the following dependencies to `builds/dependencies/`. Each build checks their SHA-256 digests. The [catalog importer](../tools/build/import_tv_catalog.py) reads only the license and device data from [CleanYourTV](https://github.com/Gathin23/cleanyourtv/tree/1c3254d68d3f0e530de8d31e0076d179cd578ab9). It packages 545 profiles for offline use.

| Input | What the build uses |
| --- | --- |
| [Android AirPlay Server v0.0.36](https://github.com/jqssun/android-airplay-server/releases/tag/v0.0.36) | The APK supplies the receiver, Oboe, crypto and C++ runtime libraries. |
| [Server source at a46cca0](https://github.com/jqssun/android-airplay-server/tree/a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea) | Kotlin bridge, decoder selection, audio renderer, GL pipeline, JNI adapter, native build files and dependency revisions. |
| [UxPlay at df67c21](https://github.com/FDH2/UxPlay/tree/df67c212a433cf6dda3676dd40c097900d24e645) | Receiver source and matching headers for the adapter. |

To inspect or rebuild the upstream libraries, check out the server revision with its submodules and follow its native build instructions.

```sh
git clone https://github.com/jqssun/android-airplay-server.git builds/server
git -C builds/server checkout --detach a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea
git -C builds/server submodule update --init --recursive
```

[airplay.py](../tools/build/airplay.py) selects the upstream files, adjusts the video pipeline and verifies JNI callbacks. [airplay_peers.py](../tools/build/airplay_peers.py) builds the pairing adapter. tvOS Home supplies the activity, discovery, session lifetime and video output.

## Signing and releases

A local build creates `debug.keystore` on first use. GitHub Actions builds and tests the debug APK on pushes to main and on pull requests. Download it from the job artifacts for testing. The release key stays offline.

For a release, build from a clean checkout of the release commit. Use the aligned APK from the tested build. Supply your own keystore path and alias. Let `apksigner` prompt for the password.

```sh
apksigner sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" --out tvos-home.apk build/aligned.apk
zipalign -c 4 tvos-home.apk
apksigner verify --verbose --print-certs tvos-home.apk
aapt2 dump badging tvos-home.apk
shasum -a 256 tvos-home.apk
```

Use the same signing key for every release of `com.dmamontov.tvoshome`. Attach only `tvos-home.apk` to the matching GitHub release. Include its SHA-256 and a link to this guide at that tag.
