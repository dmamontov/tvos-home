# tvOS Home

This is an Android TV home screen written in Kotlin and C++17. People use it from a couch with a remote. Preserve image quality, predictable focus and responsiveness on TVs with limited RAM.

## Before editing

1. Read the task and run `git status --short`. Keep existing work intact. For a bug, identify the sequence that triggers it and find the closest test in `src/test/`.
2. Trace the whole interaction. A remote shortcut can involve a system event, a stored mapping, an accessibility service and an action in the foreground screen.
3. Build and test locally first. If the owner requests local work only, do not connect to a TV, even to read its state.

## Code map

The Android package is `com.dmamontov.tvoshome`. Android updates, provider authorities and JNI exports use this identifier. Changing it requires a migration plan.

- `src/main/AndroidManifest.xml` registers the application and components. Keep APK resources in `src/main/res/` and runtime data in `src/main/assets/`.
- `src/main/kotlin/com/dmamontov/tvoshome/` contains the entry activity and feature directories. The directories group related files within the same Kotlin package. The presentation module uses its own subpackage. Keep the QR implementation under `io/nayuki/`.
- `src/main/cpp/` groups C++ by feature. Include headers by paths relative to this directory. Put JNI entry points under `jni/`, shared primitives under `common/` and upstream code under `third_party/`.
- Mirror Kotlin features under `src/test/kotlin/`. Keep sanitizer tests in `src/test/cpp/`. Only production code goes into the APK.
- `tools/build/` holds the build scripts, translation packer and R8 rules. `tools/test/` holds the host runner and APK checks. Keep generated files under `build/` and cached downloads under `builds/`.

| Area | Start here |
| --- | --- |
| Startup, home and folders | `AndroidManifest.xml`, `MainActivity.kt`, `SceneHome.kt`, `TvGrid.kt`, `HomeNavigation.kt`, `HomeFolders.kt` |
| Focus, spacing and animation | `Ui.kt`, `SettingsStyle.kt`, `Glyphs.kt`, `TileMotion.kt`, `PanelMotion.kt`, `GlassLens.kt` |
| Control panel, weather and inputs | `ControlPanelOverlay.kt`, `ForecastPanel.kt`, `AudioPanel.kt`, `Inputs.kt`, `HdmiSignal.kt` |
| Remote and permissions | `PowerService.kt`, `ButtonMapper.kt`, `RemoteKeys.kt`, `PermissionGuide.kt`, `LocalAdb.kt` |
| Recent apps and search | `RecentAppsOverlay.kt`, `RecentCapture.kt`, `SearchPanel.kt`, `AppCatalogs.kt`, `SearchWork.kt` |
| Files and uploads | `FilesActivity.kt`, `StorageInspector.kt`, `ReceiveActivity.kt`, `ReceiveServer.kt`, `FileInbox.kt`, `src/main/assets/receive.html` |
| AirPlay | `AirPlayActivity.kt`, `AirPlaySession.kt`, `AirPlayInput.kt`, `AirPlayVideo.kt`, `src/main/cpp/airplay/` |
| Presentations | The `present/` package and its web client under `src/main/assets/present/` |
| Settings and profiles | `SettingsActivity.kt`, `Profiles.kt`, `SettingsArchive.kt` |

## Kotlin and C++

- Keep Android lifecycle, views, permissions, ContentResolver, Bluetooth and codecs in Kotlin. Use C++17 in `src/main/cpp/` for repeated work such as geometry, pixel processing, filtering and parsing.
- Pass a complete operation or buffer across JNI. Avoid a call per pixel or row. Use the existing `NativeCore` and `NativePixels` interfaces. Match declarations to the definitions in `src/main/cpp/jni/*_jni.cpp`.
- Preserve the Kotlin fallback. Exercise both paths with the same inputs, including empty data, long strings, invalid dimensions and buffer boundaries. Distinguish UTF-8 byte counts from UTF-16 indices.
- Check lengths and integer overflow before allocating. Release JNI references, strings, file descriptors and locks on every exit path. The native build disables exceptions and RTTI.
- Test reading older settings, profiles, folders, tile order and caches before changing a stored format. Add a migration test when the format changes.

## TV interaction

- Use `Ui.unit` and existing styles, typefaces and glyphs. The design grid is 960 × 540. Check focused tiles at full scale, shadows near screen edges, long labels and Cyrillic text.
- Navigate in both directions with the D-pad. Check OK, long press, Back, dismissing a dialog and restoring focus after a refresh. Keep hidden views out of the focus chain.
- Check dock layouts with 4, 6, 8 and 12 columns, manual scale and a partial last row. Hiding an HDMI tile must preserve its preset. Keep AirPlay available through the control panel when its home tile is hidden.
- Open and close a panel while the wallpaper changes. Test an empty result, denied access and leaving a screen before its request finishes.
- Add strings through `I18n.kt`, `Translations.kt` and `RuExtras.kt`. Preserve keys and formatting arguments. The build generates packed dictionaries using `tools/build/PackTranslations.kt`.

## Memory and latency

- Keep decoding, filesystem scans and network waits off the UI thread. Bound caches by bytes. Unregister listeners and cancel pending work when a screen closes. Discard late responses for an earlier screen.
- Avoid long-lived references to activities. Before releasing a bitmap, check which view or worker still uses it. When leaving AirPlay, verify queue shutdown, decoder teardown and surface release in the `:airplay` process.
- Measure proportional set size (PSS) separately for tvOS Home and the receiver. Compare the same screen after the same warmup and after closing it. For animations, report late frames. For AirPlay, record resolution and video mode.
- Preserve wallpaper, blur, preview and video quality. Look for duplicate buffers, avoidable copies and objects retained after navigation. Separate measured results from estimates.

## Device access and privacy

- Keep basic use available without local ADB. Explain which feature needs each extra permission. Handle denial and revocation.
- Accept file uploads only while the receive screen is open. Require the code and approval on the TV. Validate the name, size, path and available space. Remove partial files after interrupted transfers. The presentation server has separate authorization and a separate switch.
- Obtain consent before capturing the screen or using the microphone. Keep queries, PINs, addresses, credentials, personal files and mirrored frames out of logs and fixtures. Use synthetic test data.
- Check the owner's authorization before installing an APK, switching inputs, restarting the TV or interrupting playback. Get explicit approval before deleting files, clearing app data, disabling packages or changing startup behavior.
- Use only the handle `dmamontov` and the owner's GitHub noreply address for public author metadata. Check the commit author and committer, every translation, the release notes and the packaged credits for personal information. Preserve required third-party attribution.

## Verification

Follow the build guide in [English](docs/README.md), [Russian](docs/ru/BUILD.md) or [Simplified Chinese](docs/zh/BUILD.md). Use JDK 17, Kotlin 1.9.23, Android SDK 34, Build Tools 34.0.0, NDK 27.2.12479018 and the test `JSON_JAR`.

```sh
bash build.sh
zipalign -c 4 build/tvos-home.apk
apksigner verify --verbose build/tvos-home.apk
JNI_EXPORTS=1 python3 -u tools/test/run.py
git diff --check
git diff --cached --check
```

- The runner compares Kotlin and JNI, checks DEX members, exported methods on all three ABIs and the offline device catalog, then runs C++ tests under ASan and UBSan. Confirm the JSON tests ran. Register new tests in `tools/test/run.py`.
- For a bug fix, include a regression test that fails on the old behavior. For documentation changes, check relative links, image captions and parity between the three versions.
- Report what ran, what you skipped and any known limits. Mark host checks separately from on-device tests of remote input, network behavior and animation timing.

## Documentation and releases

- Keep [English](README.md), [Russian](docs/ru/README.md) and [Simplified Chinese](docs/zh/README.md) aligned, including their build guides. Write this file in English. Apply stop-slop to project prose. Use the exact on-screen labels for actions.
- Share one set of real screenshots in `docs/screenshots/`. Check full-size images for personal names, locations, addresses, pairing codes, QR codes, notifications and file names. Exclude or redact private details before publication.
- Use the same project links in all three READMEs. Keep attribution and license details in `src/main/assets/airplay/credits.md`, which ships inside the APK. When updating AirPlay, review pinned revisions, hashes, JNI signatures and links to the matching sources.
- Match versions in `build.sh` and `build.ps1`. For a release, increment the version code, match the version name to tag `vX.Y.Z` and wait for CI on the intended commit.
- Use debug signing in CI. Sign the public APK separately and verify its certificate fingerprint and SHA-256. Name the release asset `tvos-home.apk`. Users install releases manually. Keep version checks, downloads and self-installation out of the app. Files can hand a user-selected APK to the Android installer. Publish only when the owner requests a release.
- Review staged files before pushing. Exclude keys, passwords, backups, binaries from local builds, logs, TV dumps, IDE settings and temporary tools. Rewrite published history only at the owner's request.
