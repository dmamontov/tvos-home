**English** · [Русский](docs/ru/README.md) · [简体中文](docs/zh/README.md)

# tvOS Home

tvOS Home is a customizable **Android TV launcher**. Pin YouTube, your console’s HDMI input and AirPlay to the dock, then switch between them with your remote.

On TVs with limited RAM, use the [resource monitor](#memory-use) to check memory use and the [optimization wizard](#tv-optimization) to review background services.

[Download APK](https://github.com/dmamontov/tvos-home/releases/latest/download/tvos-home.apk) · [Releases](https://github.com/dmamontov/tvos-home/releases) · [Build from source](docs/README.md) · [CI](https://github.com/dmamontov/tvos-home/actions/workflows/ci.yml)

<table>
<tr>
<td align="center"><a href="docs/screenshots/home.png"><img src="docs/screenshots/home.png" width="270" alt="Home screen"></a><br><sub>Home screen</sub></td>
<td align="center"><a href="docs/screenshots/control-center.png"><img src="docs/screenshots/control-center.png" width="270" alt="Control panel"></a><br><sub>Control panel</sub></td>
<td align="center"><a href="docs/screenshots/search.png"><img src="docs/screenshots/search.png" width="270" alt="Movie search"></a><br><sub>Movie search</sub></td>
</tr>
</table>

## Quick start

1. Install `tvos-home.apk` on a TV or box running Android 7.0 or later. The APK covers ARMv7, ARM64 and x86-64.
2. Open **tvOS Home** from Apps. Choose a language and set up your profile. Press Home and select tvOS Home if your TV offers a choice.
3. Hold **OK** on a tile to move it or put it in a folder. In **Settings → Appearance and scenes**, choose 4 to 12 tiles for the dock or adjust the scale by hand.

Keep the factory home app available. Some TVs lock the Home button. Android installs tvOS Home 1.0.0 (`com.dmamontov.tvoshome`) alongside earlier packages. Before you switch, back up your settings under **About**. Restore them in tvOS Home, grant the permissions you need and test the Home button before you remove the old app.

Install new releases manually from [GitHub Releases](https://github.com/dmamontov/tvos-home/releases). The app never checks for new versions or downloads APKs in the background.

## TV optimization

Open **Settings → TV optimization** to see what you can change on your TV. The offline catalog covers **545 profiles from 148 brands**. Browse the profiles without changing any settings. tvOS Home checks the model, firmware and installed packages before enabling profile-based changes. This release allows those changes on a matching Xiaomi MiTV-MSSP1 running Android 9, build PI.5925. Other profiles are read-only.

- Review recommendation services, telemetry and preinstalled apps separately. Google apps have their own list. Disabling Google Search can stop voice input from the remote.
- Under **Other features**, you can shorten system animations or choose AdGuard DNS for the whole TV. Some changes require local ADB. The home screen works without it.
- Review the list before you select **Apply selected**. tvOS Home records the previous values and checks each change. Use **History and undo** to restore one item or a whole operation.

<table>
<tr>
<td align="center"><a href="docs/screenshots/optimization.png"><img src="docs/screenshots/optimization.png" width="270" alt="Review changes"></a><br><sub>Review changes</sub></td>
<td align="center"><a href="docs/screenshots/google-apps.png"><img src="docs/screenshots/google-apps.png" width="270" alt="Optional Google apps"></a><br><sub>Optional Google apps</sub></td>
<td align="center"><a href="docs/screenshots/permissions.png"><img src="docs/screenshots/permissions.png" width="270" alt="Permission guide"></a><br><sub>Permission guide</sub></td>
</tr>
</table>

## Memory use

On a Mi TV running Android 9, two home screen readings were **63.6 and 51.1 MiB PSS** in a pre-release build. PSS counts the app's share of memory it uses with other processes. These readings vary with the TV, the apps in use and the cache. Check your own TV in **Control Panel → Resource monitor**.

tvOS Home uses C++ for layout and image processing, limits the recent app cache to 12 entries and runs AirPlay in a separate process. Close the receiver screen to release that process. Disconnecting the sender leaves the receiver ready for another connection.

## Home screen

Each of up to three profiles can have its own apps and background. Select the weather next to the clock for a forecast. You can hide the activity dots for apps and HDMI inputs separately.

<table>
<tr>
<td align="center"><a href="docs/screenshots/wallpaper.png"><img src="docs/screenshots/wallpaper.png" width="270" alt="Wallpaper and weather"></a><br><sub>Wallpaper and weather</sub></td>
<td align="center"><a href="docs/screenshots/apps.png"><img src="docs/screenshots/apps.png" width="270" alt="App grid"></a><br><sub>App grid</sub></td>
<td align="center"><a href="docs/screenshots/dock.png"><img src="docs/screenshots/dock.png" width="270" alt="Dock and indicators"></a><br><sub>Dock and indicators</sub></td>
</tr>
</table>

## Find something to watch

Type a title or use the microphone. Pick an installed app to search there. Apps that share results can show them on the home screen. Enable JustWatch for movie posters and details. Select a poster to choose an app.

<table>
<tr>
<td align="center"><a href="docs/screenshots/catalogs.png"><img src="docs/screenshots/catalogs.png" width="270" alt="Results from apps"></a><br><sub>Results from apps</sub></td>
<td align="center"><a href="docs/screenshots/movie.png"><img src="docs/screenshots/movie.png" width="270" alt="Choose where to watch"></a><br><sub>Choose where to watch</sub></td>
<td align="center"><a href="docs/screenshots/providers.png"><img src="docs/screenshots/providers.png" width="270" alt="Search sources"></a><br><sub>Search sources</sub></td>
</tr>
</table>

## HDMI, AirPlay and sound

In **Settings → Inputs**, give each port a name and an icon. Hiding a tile keeps the preset. To use the TV as a display, open **Inputs → AirPlay** and select the TV in Screen Mirroring on a Mac or iPhone. Enter the TV code on the sending device. On a Mac, you can also extend your desktop.

<table>
<tr>
<td align="center"><a href="docs/screenshots/inputs.png"><img src="docs/screenshots/inputs.png" width="270" alt="Input switcher"></a><br><sub>Input switcher</sub></td>
<td align="center"><a href="docs/screenshots/presets.png"><img src="docs/screenshots/presets.png" width="270" alt="HDMI presets"></a><br><sub>HDMI presets</sub></td>
<td align="center"><a href="docs/screenshots/ports.png"><img src="docs/screenshots/ports.png" width="270" alt="Input shortcuts"></a><br><sub>Input shortcuts</sub></td>
</tr>
</table>

Choose **Low latency** for a pointer or **Smooth video** for playback. **Auto** adjusts buffering to the connection. Open the control panel to pair Bluetooth speakers or check memory and network traffic.

<table>
<tr>
<td align="center"><a href="docs/screenshots/airplay.png"><img src="docs/screenshots/airplay.png" width="270" alt="AirPlay video modes"></a><br><sub>AirPlay video modes</sub></td>
<td align="center"><a href="docs/screenshots/bluetooth.png"><img src="docs/screenshots/bluetooth.png" width="270" alt="Bluetooth audio"></a><br><sub>Bluetooth audio</sub></td>
<td align="center"><a href="docs/screenshots/hdmi-tile.png"><img src="docs/screenshots/hdmi-tile.png" width="270" alt="HDMI tile"></a><br><sub>HDMI tile</sub></td>
</tr>
</table>

## Files and storage

Plug in a USB drive or open **Files → Receive files**. On a phone or computer on the same network, open the address on the TV, enter the code and choose a file. Approve the transfer on the TV. Look in **Downloads** when it finishes. Closing the receive screen stops the upload server.

<table>
<tr>
<td align="center"><a href="docs/screenshots/files.png"><img src="docs/screenshots/files.png" width="270" alt="Files"></a><br><sub>Files</sub></td>
<td align="center"><a href="docs/screenshots/storage.png"><img src="docs/screenshots/storage.png" width="270" alt="Storage by category"></a><br><sub>Storage by category</sub></td>
<td align="center"><a href="docs/screenshots/cleanup.png"><img src="docs/screenshots/cleanup.png" width="270" alt="Cleanup review"></a><br><sub>Cleanup review</sub></td>
</tr>
</table>

Hold **OK** on an app in **Files → Apps** to see the actions your TV permits. Review cleanup suggestions before deleting anything. Android may open system settings to complete an action.

<table>
<tr>
<td align="center"><a href="docs/screenshots/packages.png"><img src="docs/screenshots/packages.png" width="270" alt="Installed apps"></a><br><sub>Installed apps</sub></td>
<td align="center"><a href="docs/screenshots/cache.png"><img src="docs/screenshots/cache.png" width="270" alt="App cache"></a><br><sub>App cache</sub></td>
<td align="center"><a href="docs/screenshots/wake.png"><img src="docs/screenshots/wake.png" width="270" alt="Wake animation"></a><br><sub>Wake animation</sub></td>
</tr>
</table>

## Remote and permissions

Assign single, double and triple presses under **Settings → Button mapper**. For example, double-press Back to return to the previous app. Some remotes reserve the assistant key. Enable presentation mode and pair a browser to queue images, videos and web pages.

<table>
<tr>
<td align="center"><a href="docs/screenshots/settings.png"><img src="docs/screenshots/settings.png" width="270" alt="Settings"></a><br><sub>Settings</sub></td>
<td align="center"><a href="docs/screenshots/menu-button.png"><img src="docs/screenshots/menu-button.png" width="270" alt="Menu button"></a><br><sub>Menu button</sub></td>
<td align="center"><a href="docs/screenshots/shortcuts.png"><img src="docs/screenshots/shortcuts.png" width="270" alt="Double press on Back"></a><br><sub>Double press on Back</sub></td>
</tr>
</table>

Grant access as you use each feature. Button mapping across apps uses Accessibility. Recent screenshots require screen capture consent. The TV speech service can process voice input online. Selected search providers and JustWatch can receive your query. File uploads use local HTTP, so use a trusted network.

These screenshots show the Russian interface on a Mi TV across several builds. Select an image to see it at full size.

## Contributing

Read [AGENTS.md](AGENTS.md) and the [build guide](docs/README.md). In a bug report, include the TV model, Android version, tvOS Home version and the buttons you pressed. Hide pairing codes, personal files and account names in screenshots.

## Related projects

Based on [tvOS Launcher](https://github.com/techgenius1/tvOS-Launcher) by techgenius.

| Area | Projects |
| --- | --- |
| Home screen | [Hume Launcher](https://github.com/petrobot-admin/hume-launcher) · [Couch TV](https://github.com/Seagey/couch-tv) |
| Screen mirroring | [Android AirPlay Server](https://github.com/jqssun/android-airplay-server) · [UxPlay](https://github.com/FDH2/UxPlay) |
| TV profiles | [CleanYourTV](https://github.com/Gathin23/cleanyourtv) |
| Code and data | [Kotlin](https://github.com/JetBrains/kotlin) · [LZ4](https://github.com/lz4/lz4) · [QR Code generator](https://www.nayuki.io/page/qr-code-generator-library) |
| Fonts and icons | [Inter](https://github.com/rsms/inter) · [Antonio](https://fonts.google.com/specimen/Antonio) · [Varela Round](https://fonts.google.com/specimen/Varela+Round) · [Font Awesome](https://github.com/FortAwesome/Font-Awesome) |

This independent project has no affiliation with Apple.
