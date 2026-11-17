# 欧加卡包助手

欧加卡包助手是为 ColorOS 的 NFC 卡片提供自定义卡面的 LSPosed 模块。

## 主要功能

- 自动识别当前系统卡包中所有 NFC 卡片
- 为卡片提供自定义卡面图片的能力
- 可对导入的图片进行编辑
- 可将编辑好的卡面导出并分享

## 食用方法

1. 在 [Releases](https://github.com/crrashh1542/oplus-card-customizer/releases) 下载本模块，安装并在 LSPosed 中启用。
2. 重启钱包 App 并进入一次卡包，以保证模块能够读取本地卡片。
3. 回到本模块主界面刷新，选择任意卡片，进入卡面编辑页。你可以导入自己喜欢的图片，也可以导入他人配置好的卡面。
4. 保存后重新进入钱包的卡片详情页，即可看到新卡面。

以下为已经过测试并验证的环境，其它版本或环境的可用性请各位自测：

`com.finshell.wallet` 版本 5.52.0，版本号 552004，Android 16，LSPosed 2.2.1。

## To developers

环境要求：JDK 17+、Android SDK 37。受限于 Kotlin 技术水平，本模块的逻辑部分大多数由 AI 完成，请多多见谅orz

### 构建方法
首先克隆仓库并配置相关依赖，建议使用 Android Studio 进行配置。

构建 debug 版本：
```bash
# Linux / macOS / Git Bash
./gradlew :app:assembleDebug
# Windows PowerShell / CMD
.\gradlew.bat :app:assembleDebug
```

构建签名生产版本：
```bash
"<SDK>/build-tools/37.0.0/apksigner" sign --ks <keystore> \
  --out app-release.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

> [!NOTE]
> 在自动化测试时可绕过 UI 界面，直接用调试 Intent 给某张卡注入卡面，举个栗子 ↓
> ```bash
> adb shell am start -n com.crrashh.opcardcustomizer/.MainActivity \
>   --es opcard_debug_image /sdcard/Download/x.png \
>   --es opcard_debug_url   "https://.../card.webp"
> ```
>
> 其中 `opcard_debug_url` 换成列表里目标卡片的卡面地址（可用 `adb logcat -s OpCardCustomizer` 查看“记录卡片”日志）。若需移除自定义卡面，在编辑页点击“重置卡面”。

## 其它
(C) 2026 crrashh1542. 除本人绘制的应用图标外，源码以 [GPL-3.0](./LICENSE) 协议开源。