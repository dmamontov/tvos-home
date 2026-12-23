[English](../../README.md) · [Русский](../ru/README.md) · **简体中文**

# tvOS Home

tvOS Home 是一款可自定义的 **Android TV 桌面启动器**。把 YouTube、游戏机的 HDMI 输入和 AirPlay 固定到程序坞，用遥控器就能在它们之间切换。

如果电视内存有限，可以用[资源监视器](#内存占用)查看内存占用，再用[优化向导](#电视优化)检查后台服务。

[下载 APK](https://github.com/dmamontov/tvos-home/releases/latest/download/tvos-home.apk) · [版本记录](https://github.com/dmamontov/tvos-home/releases) · [从源码构建](BUILD.md) · [持续集成](https://github.com/dmamontov/tvos-home/actions/workflows/ci.yml)

<table>
<tr>
<td align="center"><a href="../screenshots/home.png"><img src="../screenshots/home.png" width="270" alt="主屏幕"></a><br><sub>主屏幕</sub></td>
<td align="center"><a href="../screenshots/control-center.png"><img src="../screenshots/control-center.png" width="270" alt="控制面板"></a><br><sub>控制面板</sub></td>
<td align="center"><a href="../screenshots/search.png"><img src="../screenshots/search.png" width="270" alt="影片搜索"></a><br><sub>影片搜索</sub></td>
</tr>
</table>

## 安装

1. 在运行 Android 7.0 或更高版本的电视或机顶盒上安装 `tvos-home.apk`。同一个安装包支持 ARMv7、ARM64 和 x86-64。
2. 从应用列表打开 **tvOS Home**，选择语言并创建个人资料。按下主页键。如果系统询问要使用哪个桌面，请选择 tvOS Home。
3. 长按遥控器的 **确定键**，可以移动图标或把应用放进文件夹。在 **设置 → 外观与场景** 中，可以将程序坞设为显示 4 至 12 个图标，也可以手动调整缩放比例。

请保留电视自带的桌面。部分厂商限制了主页键的用途。Android 会将 tvOS Home 1.0.0（`com.dmamontov.tvoshome`）与旧版应用分开安装。切换前请在 **关于** 页面备份设置。在 tvOS Home 中恢复设置并授予所需权限，确认主页键能打开新应用后，再卸载旧版应用。

请从 [GitHub 发布页](https://github.com/dmamontov/tvos-home/releases) 手动下载并安装新版本。应用不会在后台检查新版本或下载 APK。

## 电视优化

打开 **设置 → 电视优化**。离线目录包含 **148 个品牌的 545 份设备配置**。浏览配置不会更改系统设置。桌面会先核对型号、固件和已安装的软件包。此版本仅允许在通过全部检查的 Xiaomi MiTV-MSSP1 上按配置停用应用，系统须为 Android 9，固件版本须为 PI.5925。其他配置仅供查看。

- 可以分别查看推荐服务、遥测服务和预装应用。Google 应用有独立的选项列表。停用 Google 搜索可能会导致遥控器语音输入失效。
- 在 **其他功能** 中，可以缩短系统动画时长，也可以为整台电视启用 AdGuard DNS。部分更改需要本地 ADB。主屏幕无需 ADB 即可使用。
- 选择 **应用所选更改** 前，请检查清单。桌面会保存原值并逐项验证结果。在 **历史记录与撤销** 中，既可以恢复单个项目，也可以撤销整次操作。

<table>
<tr>
<td align="center"><a href="../screenshots/optimization.png"><img src="../screenshots/optimization.png" width="270" alt="检查更改"></a><br><sub>检查更改</sub></td>
<td align="center"><a href="../screenshots/google-apps.png"><img src="../screenshots/google-apps.png" width="270" alt="可选的 Google 应用"></a><br><sub>可选的 Google 应用</sub></td>
<td align="center"><a href="../screenshots/permissions.png"><img src="../screenshots/permissions.png" width="270" alt="权限和 ADB"></a><br><sub>权限和 ADB</sub></td>
</tr>
</table>

## 内存占用

在运行 Android 9 的小米电视上，测试版主屏幕的两次 PSS 读数分别为 **63.6 MiB 和 51.1 MiB**。PSS 按比例计算各进程占用的共享内存。实际用量随电视型号、正在运行的应用和缓存而变化。打开 **控制面板 → 资源监视器** 可以查看自己电视上的数据。

桌面使用 C++ 计算图标布局和处理图像，最近任务缓存最多保留 12 条记录。AirPlay 使用独立进程。关闭接收界面后，电视会释放该进程的内存。如果仅在 Mac 上断开投屏，电视会继续等待连接。

## 主屏幕

最多可以创建三份个人资料，分别设置壁纸和应用顺序。选中时钟旁的天气图标即可查看预报。应用运行状态和 HDMI 连接状态的指示灯可以分别关闭。

<table>
<tr>
<td align="center"><a href="../screenshots/wallpaper.png"><img src="../screenshots/wallpaper.png" width="270" alt="壁纸和天气"></a><br><sub>壁纸和天气</sub></td>
<td align="center"><a href="../screenshots/apps.png"><img src="../screenshots/apps.png" width="270" alt="应用网格"></a><br><sub>应用网格</sub></td>
<td align="center"><a href="../screenshots/dock.png"><img src="../screenshots/dock.png" width="270" alt="程序坞和状态指示灯"></a><br><sub>程序坞和状态指示灯</sub></td>
</tr>
</table>

## 搜索影视内容

输入片名或按麦克风键，再选择已安装的应用进行搜索。支持共享搜索结果的应用可以直接在桌面显示匹配内容。打开 JustWatch 后，可以浏览海报和简介。选中海报，按确定键选择播放应用。

<table>
<tr>
<td align="center"><a href="../screenshots/catalogs.png"><img src="../screenshots/catalogs.png" width="270" alt="应用内搜索结果"></a><br><sub>应用内搜索结果</sub></td>
<td align="center"><a href="../screenshots/movie.png"><img src="../screenshots/movie.png" width="270" alt="选择播放应用"></a><br><sub>选择播放应用</sub></td>
<td align="center"><a href="../screenshots/providers.png"><img src="../screenshots/providers.png" width="270" alt="搜索来源"></a><br><sub>搜索来源</sub></td>
</tr>
</table>

## HDMI、AirPlay 和音频

在 **设置 → 输入源** 中为每个端口设置名称和图标。隐藏快捷方式后，设置仍会保留。要投屏，请在电视上打开 **输入源 → AirPlay**，然后在 Mac 或 iPhone 的“屏幕镜像”中选择电视，并在发送设备上输入电视显示的代码。Mac 也可以将电视用作扩展显示器。

<table>
<tr>
<td align="center"><a href="../screenshots/inputs.png"><img src="../screenshots/inputs.png" width="270" alt="切换输入源"></a><br><sub>切换输入源</sub></td>
<td align="center"><a href="../screenshots/presets.png"><img src="../screenshots/presets.png" width="270" alt="HDMI 图标预设"></a><br><sub>HDMI 图标预设</sub></td>
<td align="center"><a href="../screenshots/ports.png"><img src="../screenshots/ports.png" width="270" alt="输入源快捷方式"></a><br><sub>输入源快捷方式</sub></td>
</tr>
</table>

操作鼠标时可选“低延迟”，看电影时可试试“流畅视频”。“自动”模式会按连接状况调整缓冲。通过控制面板可以连接蓝牙音箱，查看内存占用和网络速率。

<table>
<tr>
<td align="center"><a href="../screenshots/airplay.png"><img src="../screenshots/airplay.png" width="270" alt="AirPlay 视频模式"></a><br><sub>AirPlay 视频模式</sub></td>
<td align="center"><a href="../screenshots/bluetooth.png"><img src="../screenshots/bluetooth.png" width="270" alt="蓝牙音频"></a><br><sub>蓝牙音频</sub></td>
<td align="center"><a href="../screenshots/hdmi-tile.png"><img src="../screenshots/hdmi-tile.png" width="270" alt="HDMI 磁贴"></a><br><sub>HDMI 磁贴</sub></td>
</tr>
</table>

## 文件和存储

插入 U 盘，或打开 **文件 → 接收文件**。让手机或电脑与电视连接到同一局域网。在浏览器中打开电视显示的地址，输入代码并选择文件。在电视上确认接收后，即可在“下载”中找到文件。关闭接收页面后，上传服务随即停止。

<table>
<tr>
<td align="center"><a href="../screenshots/files.png"><img src="../screenshots/files.png" width="270" alt="文件"></a><br><sub>文件</sub></td>
<td align="center"><a href="../screenshots/storage.png"><img src="../screenshots/storage.png" width="270" alt="存储空间分析"></a><br><sub>存储空间分析</sub></td>
<td align="center"><a href="../screenshots/cleanup.png"><img src="../screenshots/cleanup.png" width="270" alt="清理建议"></a><br><sub>清理建议</sub></td>
</tr>
</table>

在 **文件 → 应用** 中长按确定键，查看电视允许的操作。清理前请逐项核对文件。部分操作需要在 Android 系统设置中完成。

<table>
<tr>
<td align="center"><a href="../screenshots/packages.png"><img src="../screenshots/packages.png" width="270" alt="已安装的应用"></a><br><sub>已安装的应用</sub></td>
<td align="center"><a href="../screenshots/cache.png"><img src="../screenshots/cache.png" width="270" alt="清理应用缓存"></a><br><sub>清理应用缓存</sub></td>
<td align="center"><a href="../screenshots/wake.png"><img src="../screenshots/wake.png" width="270" alt="唤醒动画"></a><br><sub>唤醒动画</sub></td>
</tr>
</table>

## 遥控器和权限

在 **设置 → 按键映射** 中，可以为单击、双击和三击分别指定操作。例如，双击返回键即可切回上一个应用。部分遥控器的语音助手键只能启动系统搜索。

<table>
<tr>
<td align="center"><a href="../screenshots/settings.png"><img src="../screenshots/settings.png" width="270" alt="设置"></a><br><sub>设置</sub></td>
<td align="center"><a href="../screenshots/menu-button.png"><img src="../screenshots/menu-button.png" width="270" alt="菜单键"></a><br><sub>菜单键</sub></td>
<td align="center"><a href="../screenshots/shortcuts.png"><img src="../screenshots/shortcuts.png" width="270" alt="双击返回键"></a><br><sub>双击返回键</sub></td>
</tr>
</table>

要轮播图片、视频和网页，请打开演示模式，用电视显示的代码配对浏览器。

请按需授权。跨应用按键映射需要无障碍服务。最近任务预览需要屏幕捕获权限。电视的语音识别服务可能会在线处理语音。选中的搜索服务和 JustWatch 可能会收到搜索词。文件传输使用未加密的局域网 HTTP，请在可信网络中使用。

以上截图来自小米电视上的不同版本，界面语言为俄语。点击图片即可查看原图。

## 参与开发

请先阅读[项目规则](../../AGENTS.md)和[构建指南](BUILD.md)。报告问题时，请注明电视型号、Android 版本、桌面版本和按键顺序。请遮住截图中的配对码、个人文件和账号名称。

## 相关项目

本项目基于 techgenius 的 [tvOS Launcher](https://github.com/techgenius1/tvOS-Launcher) 开发。

| 功能 | 项目 |
| --- | --- |
| 主屏幕 | [Hume Launcher](https://github.com/petrobot-admin/hume-launcher) · [Couch TV](https://github.com/Seagey/couch-tv) |
| 屏幕镜像 | [Android AirPlay Server](https://github.com/jqssun/android-airplay-server) · [UxPlay](https://github.com/FDH2/UxPlay) |
| 电视配置 | [CleanYourTV](https://github.com/Gathin23/cleanyourtv) |
| 代码和数据 | [Kotlin](https://github.com/JetBrains/kotlin) · [LZ4](https://github.com/lz4/lz4) · [QR Code generator](https://www.nayuki.io/page/qr-code-generator-library) |
| 字体和图标 | [Inter](https://github.com/rsms/inter) · [Antonio](https://fonts.google.com/specimen/Antonio) · [Varela Round](https://fonts.google.com/specimen/Varela+Round) · [Font Awesome](https://github.com/FortAwesome/Font-Awesome) |

本项目与 Apple 无隶属关系。
