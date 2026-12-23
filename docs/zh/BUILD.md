[English](../README.md) · [Русский](../ru/BUILD.md) · **简体中文**

# 构建 tvOS Home

[简介与安装](README.md) · [项目规则](../../AGENTS.md) · [GitHub Actions](../../.github/workflows/ci.yml)

## 项目结构

| 目录 | 内容 |
| --- | --- |
| `src/main/kotlin/com/dmamontov/tvoshome/` | Android 入口及按功能分组的 Kotlin 源码 |
| `src/main/cpp/` | 原生功能模块、JNI 接口和第三方库 |
| `src/main/res/`、`src/main/assets/` | Android 资源、字体、图片和本地网页 |
| `src/test/kotlin/`、`src/test/cpp/` | JVM 测试和 C++ 测试 |
| `tools/build/`、`tools/test/` | 构建脚本和测试运行工具 |

## 开发工具

安装 JDK 17、Kotlin CLI 1.9.23、Python 3.10 或更高版本、curl、zip 和 Android SDK 命令行工具。在电脑上运行测试还需要支持 AddressSanitizer 和 UndefinedBehaviorSanitizer 的 Clang。[CI 工作流](../../.github/workflows/ci.yml)列出了 Kotlin 和测试用 JSON 库的下载地址与 SHA-256 校验值。

将 `JAVA_HOME` 和 `ANDROID_HOME` 分别设为 JDK 和 Android SDK 的安装目录，确保终端能找到 `kotlinc`、`sdkmanager` 和 `java`。在 macOS 或 Linux 上，进入仓库根目录后执行以下命令。

```sh
sdkmanager "platforms;android-34" "build-tools;34.0.0" "ndk;27.2.12479018"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/build-tools/34.0.0:$PATH"
bash build.sh
zipalign -c 4 build/tvos-home.apk
apksigner verify --verbose --print-certs build/tvos-home.apk
```

在 Windows 上安装相同的 SDK 软件包，然后在 PowerShell 中运行 `./build.ps1`。请将 Python、curl 和 Kotlin 命令行工具加入 `PATH`。在 macOS 或 Linux 上运行主机测试。

两个脚本都会重建 `build/` 目录、编译 Kotlin、用 AAPT2 打包资源，并用 R8 精简 Kotlin 运行库。NDK 为 ARMv7、ARM64 和 x86-64 编译桌面原生库及 AirPlay 配对模块。未安装 NDK 时，部分操作会改用 Kotlin 实现。完整构建和测试需要 NDK。

## 测试

主机测试使用 `org.json:json:20140107` 代替 Android SDK 中的占位实现。将 `JSON_JAR` 指向本地 JAR 文件，或执行以下命令下载并校验。

```sh
mkdir -p builds/test
export JSON_JAR="$PWD/builds/test/json.jar"
curl -fsSL --retry 3 -o "$JSON_JAR" https://repo.maven.apache.org/maven2/org/json/json/20140107/json-20140107.jar
echo "8e5aa0a368bee60347b5a4ad861d9f68c7793f60deeea89efd449eb70d5ae622  $JSON_JAR" | shasum -a 256 -c -
JNI_EXPORTS=1 python3 -u tools/test/run.py
```

如果缺少该 JAR，脚本会跳过部分搜索、内容列表、历史记录和存储格式测试。设置 `JNI_EXPORTS=1` 后，脚本还会用 JVM 签名及单独的 D8 构建结果核对签名 APK。最后，脚本运行 C++ 测试，检查内存错误和未定义行为。整个过程无需连接电视。

## AirPlay 接收端源码

首次构建时，脚本将依赖项下载到 `builds/dependencies/`，之后每次构建都会校验 SHA-256。[目录导入脚本](../../tools/build/import_tv_catalog.py)只读取 [CleanYourTV](https://github.com/Gathin23/cleanyourtv/tree/1c3254d68d3f0e530de8d31e0076d179cd578ab9) 的许可文件和设备数据。电视可离线使用全部 545 份设备配置。

| 来源 | 构建所用内容 |
| --- | --- |
| [Android AirPlay Server v0.0.36](https://github.com/jqssun/android-airplay-server/releases/tag/v0.0.36) | APK 中的接收端库、Oboe、加密库和 C++ 运行库。 |
| [服务端源码 a46cca0](https://github.com/jqssun/android-airplay-server/tree/a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea) | Kotlin 桥接代码、解码器选择、音频输出、GL 视频处理、JNI 适配器、原生构建脚本和依赖版本。 |
| [UxPlay df67c21](https://github.com/FDH2/UxPlay/tree/df67c212a433cf6dda3676dd40c097900d24e645) | 接收端源码及配套的适配器头文件。 |

如需查看或重新编译上游库，请检出指定版本和全部子模块，再按服务端仓库中的原生构建说明操作。

```sh
git clone https://github.com/jqssun/android-airplay-server.git builds/server
git -C builds/server checkout --detach a46cca0a6a1274e9e33c0e750f0f1c1eb1d881ea
git -C builds/server submodule update --init --recursive
```

[airplay.py](../../tools/build/airplay.py) 选取上游文件、调整视频处理流程并验证 JNI 回调。[airplay_peers.py](../../tools/build/airplay_peers.py) 编译配对模块。桌面负责接收界面、网络发现、会话管理和视频输出。

## 签名和发布

首次本地构建会创建 `debug.keystore`。向 `main` 推送代码或提交拉取请求时，GitHub Actions 会构建并测试调试版 APK。可在工作流页面的 Artifacts 区域下载安装包。请将正式签名密钥保存在 CI 之外。

发布时，请检出待发布的提交，确认工作区干净，并使用已通过测试的 `build/aligned.apk`。将 `KEYSTORE` 设为密钥库路径，`KEY_ALIAS` 设为密钥别名。等 `apksigner` 提示后再输入密码。

```sh
apksigner sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" --out tvos-home.apk build/aligned.apk
zipalign -c 4 tvos-home.apk
apksigner verify --verbose --print-certs tvos-home.apk
aapt2 dump badging tvos-home.apk
shasum -a 256 tvos-home.apk
```

请使用同一密钥为 `com.dmamontov.tvoshome` 的每个版本签名。只上传 `tvos-home.apk` 作为 GitHub 发布附件，并在发布说明中注明 SHA-256 和该版本标签下的构建指南链接。
