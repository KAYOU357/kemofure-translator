# 兽娘翻译

面向 ColorOS 17 的 Android 实时屏幕翻译器(其他安卓设备的可用性尚待研究，至少gpt大人说没问题）。它通过系统屏幕分享识别《けものフレンズ３》的日语文字，然后用悬浮字幕显示简体中文译文。

## 安装与使用

1. 从 GitHub Releases 下载 `kemofure-translator-0.3.0-android-arm64.apk`，传到手机安装，再开启「悬浮窗权限」。在 ARM64 手机上导入 `Hy-MT3-1.8B-Q4_K_M.gguf` 后可直接使用高质量离线翻译。游戏画面始终在手机上识别。
2. 打开游戏一次，使游戏出现在系统分享选择器里。回到翻译器，选好「原文下方小字」或「覆盖原文」，再点「开始翻译」。
3. 在系统分享提示中选「单个应用」，选择《けものフレンズ３》。切到游戏后，译文会随屏幕上的文字自动更新。点击时，触控会传到游戏。
4. 从通知栏、系统屏幕分享状态或翻译器主界面停止。切换字幕样式时可以保留当前分享会话。

下方小字会优先放在原文下方，空间不足时尝试放在上方。原文区域特别窄、密集或文字很小时，可以试用覆盖模式。只想看剧情时，可以把识别范围切到「仅画面下半部」。

如果只使用基础离线模型，首次下载需要连接 Google 的模型下载服务。译文基于画面 OCR 和机器翻译，日文特效字、词库外的专名和快速跳过的对白仍可能出现误译。

## 高质量离线模型

解压 Releases 的 `Hy-MT3-1.8B-offline-model.zip`，把其中的 `Hy-MT3-1.8B-Q4_K_M.gguf` 文件传到手机后，在应用里点「导入高质量离线模型」并选择该文件。应用会校验并把约 1.35 GB 的模型保存到自己的存储空间。导入成功后，关闭「剧情翻译增强（USB）」即可让手机独立翻译剧情、战斗教学和较长的说明。角色名和固定术语继续查内置词库，短界面标签可使用基础模型。 [模型出处](https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF)

手机模型在第一次遇到需要翻译的台词时加载。它参考当前说话人、游戏场景、专名和前两句对白。运行本地模型时会增加手机的运算与内存用量，点「停止翻译」会同时结束推理。

## 剧情翻译增强

译文会在文字连续出现后显示，已显示的台词会忽略偶发识别差异。常见角色名、按钮和玩法术语优先使用内置译名。

「剧情翻译增强（USB）」可以让电脑上的 Hy-MT3 本地模型翻译剧情或战斗教学。它会参考识别到的角色名、游戏术语和前两句台词。通过 USB 传输的是识别后的文本，画面在手机上处理。USB 连接或模型服务不可用时，手机继续使用离线翻译。

在 Windows x64 电脑解压 Releases 的 `kemofure-translator-0.3.0-windows-usb.zip`，把 GGUF 放在启动脚本旁边。安装 Android SDK Platform-Tools 并将 `adb.exe` 加入 PATH，或把 `platform-tools` 文件夹放在脚本旁边。连接已授权 USB 调试的手机，在解压目录运行 `powershell -File .\Start-SceneTranslation.ps1`，再在手机上打开「剧情翻译增强（USB）」。运行同一脚本加 `-Stop` 可以关闭电脑本地模型。 [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools)

## 词库来源

词库收录 39 个角色称呼和 23 项用语。用户指定使用「薮猫」和「未来」。其余参考加帕里图书馆的日中名称、战斗系统和实机画面。逐条出处随 `app/src/main/res/raw/japari_glossary.tsv` 一起打包。维基条目按 CC BY 4.0 标注来源。 [角色目录](https://japari-cn.com/doku.php?id=游戏&idx=游戏:兽娘动物园3:friends列表) · [战斗系统](https://japari-cn.com/doku.php?id=游戏:兽娘动物园3:战斗系统) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)

## 源码构建

使用 JDK 17、Android SDK 35 与 Gradle 8.11.1。Windows 下运行 `gradlew.bat :app:assembleDebug`，其他系统运行 `./gradlew :app:assembleDebug`。APK 输出到 `app/build/outputs/apk/debug/`。一加 Ace 6 至尊版使用 ARM64 版本，x86-64 版本可供模拟器使用。

首次构建会从上游下载并校验固定版本的 Android llama.cpp 发行包。也可以从 Releases 下载相同的 `llama-b13361-bin-android-arm64.tar.gz`，构建时传入 `"-PllamaAndroidArchive=<压缩包路径>"`。

本项目使用 Android 14 起的单应用屏幕分享、ML Kit 的内置日文文字识别和设备端日中翻译。

ARM64 APK 中的手机推理运行库取自 [llama.cpp b13361 Android ARM64 CPU 发行包](https://github.com/ggml-org/llama.cpp/releases/tag/b13361)。MIT 许可文本随 APK 打包。Android 版执行文件在 APK 内名为 `libkemofure_llama_server.so`，随应用安装后在手机本机回环地址监听，由翻译服务控制启动和停止。

组件的出处及许可见 [第三方声明](THIRD_PARTY_NOTICES.md)。
