# AGENTS.md

面向在本仓库中工作的 AI 代理与开发者。普通用户（安装、使用、兼容性、常见问题）请看 [README.md](README.md)。

## 1. 项目定位

为 **ColorOS / 一加钱包（`com.finshell.wallet`）** 的 NFC 卡片提供自定义卡面图片的 LSPosed 模块。

- 模块包名 `com.crrashh.opcardcustomizer`，作用域固定 `com.finshell.wallet`（见 [scope.list](app/src/main/resources/META-INF/xposed/scope.list)）
- LSPosed modern API（libxposed）**102**；[module.prop](app/src/main/resources/META-INF/xposed/module.prop)：`minApiVersion=101` / `targetApiVersion=102` / `staticScope=true`
- minSdk 26 / targetSdk 36 / compileSdk 37，Kotlin + Jetpack Compose + Material 3
- 入口类 `com.crrashh.opcardcustomizer.Hook`，由 [java_init.list](app/src/main/resources/META-INF/xposed/java_init.list) 声明
- 只适配 ColorOS / 一加钱包，不支持 MIUI / HyperOS

## 2. 构建与测试

| 项 | 值 |
|---|---|
| Gradle | 9.9.1（[gradle-wrapper.properties](gradle/wrapper/gradle-wrapper.properties)） |
| Gradle daemon JVM | 21（[gradle-daemon-jvm.properties](gradle/gradle-daemon-jvm.properties)） |
| AGP | 9.5.1（[build.gradle.kts](build.gradle.kts)，AGP 9 内置 Kotlin） |
| Compose Compiler | `org.jetbrains.kotlin.plugin.compose` 2.4.21 |
| 版本目录 | [libs.versions.toml](gradle/libs.versions.toml)：插件与依赖版本集中在此，build 脚本统一用 `libs.*` 引用 |
| Java 兼容级别 | 17（[app/build.gradle.kts](app/build.gradle.kts) `compileOptions`） |
| Android SDK | platform 37 / build-tools 37.0.0 |
| ABI | 仅 `arm64-v8a`（`app/build.gradle.kts` 的 `ndk.abiFilters`；目标设备都是 64 位，去掉其它 ABI 减小包体） |

命令：

```bash
./gradlew :app:assembleDebug      # 调试包（debug keystore 签名，可直接安装）
./gradlew :app:assembleRelease    # 发布包（R8 + 资源压缩，产物未签名）
./gradlew :app:testDebugUnitTest  # 纯 JVM 单元测试
```

产物：

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`

环境注意：

- [local.properties](local.properties) 只含本机 `sdk.dir`，属于机器专属文件，不要提交，也不要假设别人的路径。
- [gradle.properties](gradle.properties) 里写死了本机代理 `127.0.0.1:28120`（`nonProxyHosts=localhost|127.0.0.1`）。换机器/换网络时这是依赖下载失败的第一嫌疑点。
- 单元测试是 JVM 测试（JUnit 4.13.2），只覆盖不依赖 Android 的纯逻辑：[CardStoreTest.kt](app/src/test/java/com/crrashh/opcardcustomizer/CardStoreTest.kt) 与 [FaceFramingTest.kt](app/src/test/java/com/crrashh/opcardcustomizer/framing/FaceFramingTest.kt)。新增纯几何/纯过滤逻辑时请同步加测试。

## 3. 运行时架构

模块被 LSPosed 注入钱包进程后，`Hook.onPackageReady()` 按顺序做四件事：

1. **起本机桥**：`CardConfig.ensureLoaded()` + `BridgeServer.start()`（只在钱包主进程；若此刻拿不到 `Application`，最多轮询 10 s 补启动）。
2. **DexKit 定位**：`locateTargets()` 按「类名 + 方法名 + 首参为 `java.lang.String`」在钱包 APK 里找 hook 点。
3. **装 hook**：逐个 `hook(method).intercept { ... }`。
4. **反优化调用方**：`deoptimizeCallers()`，最多 400 个。

之后分两层工作：

### 3.1 数据层（只记录，不替换）

钱包把卡片从数据库/接口读出来时会对**每一张卡**调用 `getCardImg()` 之类的 getter，因此无需用户打开卡片详情页就能拿到全部卡片。

- hook 无参、返回 `String` 的模型 getter（`Target.recordOnly = true`）
- 先 `chain.proceed()` 拿真实返回值，再 `CardStore.shouldRecord()` 过滤，最后 `CardConfig.record(ctx, url, cardNameOf(model), cardTypeOf(model), balanceOf(model))`
- 卡名来自 `NAME_GETTERS` 反射（结果按类缓存）；类型优先 `getCardType()`（钱包 `NFC_CARD.CARD_TYPE`），缺失时用 `appCode` / `AID` 兜底，映射见 [CardTypes.kt](app/src/main/java/com/crrashh/opcardcustomizer/cardtype/CardTypes.kt)
- **绝不修改这一层的返回值**：改动模型里的地址会干扰钱包自身的卡面编辑器、亮度分析等逻辑

### 3.2 视图层（真正替换卡面）

钱包所有卡面最终都经过 `CircleNetworkImageView`。hook 其入口及外层卡面控件，把地址参数替换为本地 `file://` 地址：

```
模块选图 → 裁剪为 1.62:1 → 经本机桥推送到钱包进程
→ 写入 /data/data/com.finshell.wallet/files/images/card_<md5>.jpg
→ 用 file:// 地址替换原 URL → Glide 加载本地图片
```

替换流程（`interceptCall()`）：

1. 取参数，逐个看 `String` 参数；
2. `CardStore.shouldRecord(url) && isCardFace(...)` → 补录卡片；
3. `resolve(ctx, url)` → 命中则替换该参数，未命中原样透传（所以 `k1(String, String, String, String)` 这种多字符串参数也不会误伤）；
4. 替换后调用失败会回退为原参数重试。

`isCardFace()` 的判定：hook 点本身属于 `CARD_FACE_CONTAINERS` 时直接算；否则沿 `ViewParent` 向上最多 8 层找这四个容器类名。`CircleNetworkImageView` 在钱包里到处都在用（图标、广告、Lottie、头像），只靠 URL 过滤会录进上百条噪音。

`resolve()` 的进程内缓存按 `CardConfig.version` 失效（不是按时间），配置一变即整体清空。

### 3.3 模块 App 侧

[MainActivity.kt](app/src/main/java/com/crrashh/opcardcustomizer/MainActivity.kt) → 启动/回前台时 `syncWithWallet()`（PING → URLS → 写 `CardStore` → 需要时补推）→ [CardListScreen.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/CardListScreen.kt)（按类型分组：**每种类型一个圆角容器，组名在容器外**；组内每行一张卡 = 缩略图 + 卡名 + 余额/类型，行上没有 ✕ / ＋ 按钮；移除自定义卡面走编辑页的「重置卡面」——`CardStore.clearAll()` / 桥 `CLEAR` 能力仍保留）/ [PreviewScreen.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/PreviewScreen.kt)（拖动/双指缩放/双击复位 + 缩放、水平位置、垂直位置三个滑块 + 自动吸附开关（同一组里每项一行）；「选择图片」走系统相册选择器，「导入卡面 / 导出卡面」是含 `face.jpg` / `source.jpg` / `meta.json` 的 ZIP，「重置卡面」清掉该卡自定义卡面并回到钱包默认图；保存时按当前取景导出）。

编辑页的图片状态只存在内存里（选图 / 导入后要再点「保存」才写入钱包）；调试 Intent（见 §7）可以跳过界面直接注入卡面，自动化测试用。列表项右侧的 ➕ 只是状态图标，不是按钮。

首页顶部还有一张状态卡片（[LsposedStatusCard.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/LsposedStatusCard.kt)）：由 [OpCardApp.kt](app/src/main/java/com/crrashh/opcardcustomizer/OpCardApp.kt) 在 Application 里注册 `XposedServiceHelper` 监听，**服务已连接 = LSPosed 环境就绪**（模块已启用，但不代表已注入钱包进程）；卡片据此显示红色未激活 / 主题色已激活，并展示框架版本、钱包版本和「已注入钱包进程 / 钱包进程未运行」（后者走本机桥探针）。不要用「管理器是否安装」来判断，现在的 LSPosed 没有独立管理器。

## 4. 代码地图

| 文件 | 职责 |
|---|---|
| [Hook.kt](app/src/main/java/com/crrashh/opcardcustomizer/Hook.kt) | LSPosed 入口：定位 / hook / 反优化 / 替换；所有目标清单常量在此 |
| [CardConfig.kt](app/src/main/java/com/crrashh/opcardcustomizer/CardConfig.kt) | 钱包进程内的配置存储（落盘在钱包目录），含主进程写入限制 |
| [BridgeProto.kt](app/src/main/java/com/crrashh/opcardcustomizer/BridgeProto.kt) | 本机桥协议常量与端口 |
| [BridgeServer.kt](app/src/main/java/com/crrashh/opcardcustomizer/BridgeServer.kt) | 钱包进程内的桥服务端 |
| [BridgeClient.kt](app/src/main/java/com/crrashh/opcardcustomizer/BridgeClient.kt) | 模块进程的桥客户端（阻塞，必须放 IO 线程） |
| [CardStore.kt](app/src/main/java/com/crrashh/opcardcustomizer/CardStore.kt) | 模块侧数据存取、缩略图文件名、URL 过滤与占位卡名过滤 |
| [RemoteImageLoader.kt](app/src/main/java/com/crrashh/opcardcustomizer/RemoteImageLoader.kt) | 卡片原图下载 + 内存/磁盘缓存；**内存缓存按「url#maxDim」做键**，避免列表缩略图的 320px 小图被预览页复用导致发糊 |
| [BitmapUtils.kt](app/src/main/java/com/crrashh/opcardcustomizer/BitmapUtils.kt) | 解码 / 居中裁剪 / 按矩形裁剪缩放 / 存 JPEG |
| [cardtype/CardTypes.kt](app/src/main/java/com/crrashh/opcardcustomizer/cardtype/CardTypes.kt) | 卡片类型 key + 钱包 `CARD_TYPE` 映射 + appCode/AID 兜底（纯逻辑，可单测） |
| [framing/FaceFraming.kt](app/src/main/java/com/crrashh/opcardcustomizer/framing/FaceFraming.kt) | 纯几何：铺满、缩放、锚点手势、平移夹紧、导出矩形（与 Compose 解耦，可单测） |
| [MainActivity.kt](app/src/main/java/com/crrashh/opcardcustomizer/MainActivity.kt) | Compose 入口、页面导航、前台同步、调试 Intent |
| [OpCardApp.kt](app/src/main/java/com/crrashh/opcardcustomizer/OpCardApp.kt) | Application：注册 LibXposed 服务监听，暴露连接状态 |
| [ui/CardListScreen.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/CardListScreen.kt) | 卡片列表 |
| [ui/LsposedStatus.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/LsposedStatus.kt) | LSPosed 环境检测（服务是否已连接 + 钱包版本 + 钱包进程探针） |
| [ui/LsposedStatusCard.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/LsposedStatusCard.kt) | 首页顶部状态卡片 |
| [ui/PreviewScreen.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/PreviewScreen.kt) | 卡面编辑页：取景（手势 + 滑块 + 吸附）、选图、重置、保存 |
| [ui/FaceArchive.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/FaceArchive.kt) | 卡面 ZIP 导入 / 导出（`face.jpg` + `source.jpg` + `meta.json`，写到 Download/OpCardCustomizer） |
| [ui/theme/Theme.kt](app/src/main/java/com/crrashh/opcardcustomizer/ui/theme/Theme.kt) | MD3 主题（绿） |
| [app/proguard-rules.pro](app/proguard-rules.pro) | R8 keep 规则（模块入口、libxposed、dexkit） |

## 5. 数据与协议

### 5.1 模块进程 SharedPreferences `opcard`（唯一数据源）

| Key | 类型 | 说明 |
|---|---|---|
| `card_urls` | String（`\n` 分隔） | 从钱包同步到的卡片图地址 |
| `name_<url>` | String | 卡片显示名（如「天府通」） |
| `type_<url>` | String | 卡片类型 key：`transit` / `door` / `bank` / `qr` / `other` |
| `balance_<url>` | Long | 交通卡余额，单位**分**（600 = 6.00 元） |
| `localimg_<url>` | String | 模块内缩略图文件名 |
| `needs_push` | Boolean | 有卡面没推送成功，回前台需重试 |
| `pending_remove` | String（`\n` 分隔） | 待重试的删除操作 |
| `snap_enabled` | Boolean | 编辑页「自动吸附」，默认 `true` |

图片在模块 `files/images/card_<UUID(nameUUIDFromBytes(url))>.jpg`；联网缩略图缓存在 `cacheDir/url_cache/<md5(url)>.img`。

### 5.2 钱包进程 `/data/data/com.finshell.wallet/files/`

```
opcard_config.json        # { "urls": [...], "names": {...}, "types": {...}, "balances": {...}, "images": {...} }
images/card_<md5>.jpg     # 裁剪好的卡面，文件名按内容哈希
```

- **只有钱包主进程可写**（`CardConfig.mainProcess` 守卫）：`:temp` / `:plugin` 等子进程 hook 同样会触发，其内存快照可能是旧的，写入会把主进程刚记下的卡片覆盖掉（实测 7 张卡缩成 1 张）。
- `record()` / `putImage()` / `removeImage()` / `clear()` 都会 `ensureLoaded()` 后再改，否则 `save()` 会用空 map 覆盖已有数据。
- `ensureLoaded()` 靠文件 `lastModified()` 判断是否需要重载，以感知其它进程的写入。
- 写文件走「临时文件 + rename」，避免写一半损坏配置。
- `putImage()` 换图时删除旧文件；`version++` 供 hook 侧缓存失效。

### 5.3 本机桥（127.0.0.1，端口依次 47121 / 47122 / 47123）

| 命令 | 说明 |
|---|---|
| `URLS` | 逐行返回 `<url>\t<卡名>\t<类型>\t<余额（分，可为空）>`，以 `END` 结束 |
| `PUT <url>` + 下一行 base64 | 写入该卡片的自定义卡面，返回 `OK` |
| `DEL <url>` / `CLEAR` | 移除某张 / 全部自定义卡面，返回 `OK` |
| `PING` | 返回 `PONG` |

为什么不用 ContentProvider / 广播 / RemotePreferences：见 [BridgeProto.kt](app/src/main/java/com/crrashh/opcardcustomizer/BridgeProto.kt) 注释。要点是 Android 11+ 包可见性让钱包进程**完全看不见**本模块（`getPackageInfo` 抛 `NameNotFoundException`、Provider 查询恒为 null、显式广播投递不到、`forceQueryable` 对普通应用无效）；回环 TCP 不受此限制，也不依赖框架 service 的绑定时机。

## 6. Hook 目标清单

`TARGET_CLASSES`（视图层，首参必须为 `String`）：

| 类 | 方法 |
|---|---|
| `com.finshell.finui.widget.imageview.CircleNetworkImageView` | `setImageUrl`、`setImageBitmap`、`setImageUrlByTemp`、`A0`（Glide 入口），及内部实现 `e1` `g1` `j1` `k1` `d1` `f1` `h1` `i1` `a1` `b1` |
| `com.finshell.finui.widget.atomic.FinBigCardFaceView` | `setCardFaceUrl` |
| `com.finshell.finui.widget.atomic.card.FinCustomCardView` | `setCardFaceUrl` |
| `com.finshell.finui.widget.atomic.FinSmallCardFaceView` | `setImageBitmap`、`setCardFaceUrl` |
| `com.finshell.finui.widget.atomic.card.FinUINfcCardFaceView` | `showCardImg` |

`CARD_FACE_CONTAINERS`（同时用于判定「这个 View 是不是卡面」）：`FinBigCardFaceView`、`FinCustomCardView`、`FinSmallCardFaceView`、`FinUINfcCardFaceView`。

`CARD_MODEL_GETTERS`（数据层，无参返回 `String`）：

| 类 | getter |
|---|---|
| `com.nearme.wallet.db.NfcCard` | `getCardImg`、`getNewCardImg`、`getLocalImgPath` |
| `com.nearme.wallet.db.NfcCardDetail` | `getCardImg`、`getCardImgUrl`、`getLocalImgPath` |
| `com.nearme.nfc.domain.transit.rsp.CardDetailRsp` | `getCardImg`、`getNewCardImg` |
| `com.nearme.pay.domain.rsp.CardDetailRspVo`、`PayCardInfo` | `getCardImg` |
| `com.finshell.wallet.supercard.net.rsp.CardInfo` | `getCardImg` |
| `com.nearme.wallet.db.CarInfo` | `getCardImg` |
| `com.nearme.nfc.domain.door.rsp.CardTheme` | `getCardImg` |
| `com.nearme.wallet.entrance.bean.EntranceCard` | `getCardImg` |
| `com.nearme.iccoa.net.VerifyIssuerCardRsp` | `getCardImg` |
| `com.nearme.wallet.nfc.bus.net.BackupCard` | `getCardImg` |

`NAME_GETTERS`：`getCardName`、`getDisplayName`、`getName`、`getNickName`、`getCardNickName`。

卡片类型由 `Hook.cardTypeOf()` 反射读 `getCardType()`（等价于钱包 `NFC_CARD.CARD_TYPE`），取不到时用 `getAppCode()` / `getAid()` 兜底；映射见 `CardTypes`。实测：`1`=银行卡、`5`=交通卡、`6`=门禁卡、`33`=乘车码、`4`=「添加卡」占位。

余额由 `Hook.balanceOf()` 反射读 `getAcctAmount()`（Long）或 `getBalance()`（String），对应钱包 `NFC_CARD.ACCT_AMOUNT`，单位是**分**（实测 京津冀 600→6.00 元、优行卡 5000→50.00 元）。门禁卡 / 银行卡 / 乘车码没有余额，值为 0 时按「无余额」处理，UI 只给 `transit` 类型显示「当前余额」。「优行卡」的同一字段在钱包里叫「乘车额度」。

类名取自钱包 5.52.0；不同版本模型类有差异，缺失会被静默跳过（不刷警告），只有 `CircleNetworkImageView` 这类核心类缺失才会 WARN。

## 7. 调试入口（自动化验证用）

```
adb shell am start -n com.crrashh.opcardcustomizer/.MainActivity \
  --es opcard_debug_image /sdcard/Download/x.png \
  --es opcard_debug_url   https://.../card.webp
```

会把指定图片按最大边 1600 解码后**原样**存为卡面（不预裁剪，取景交给预览页），经本机桥推送到钱包进程，并 Toast 结果。常量在 `MainActivity` 的 `EXTRA_DEBUG_IMAGE` / `EXTRA_DEBUG_URL`。

## 8. 不可破坏的设定（改动前必读）

1. **ART 内联**：`setImageUrl(String)` 之类的方法体只有一行，ART 会内联进调用方，hook 永远不会被回调（现象：模块已启用、日志有「hook 完成」，但之后一条记录都没有）。必须保留 `deoptimizeCallers()`；数据层 getter 同样是一行式，也要反优化。
2. **包可见性**：不要改回 ContentProvider / 广播 / RemotePreferences 作为主通道。跨进程通信统一走本机桥。
3. **主进程独占写**：`CardConfig` 与 `BridgeServer` 的主进程守卫都要保留。
4. **数据层只记录不替换**：不要在数据层改返回值。
5. **卡面比例 1.62:1**：取自钱包 `NfcCardFaceAutoSizeHelper.DEFAULT_CARD_RATIO`，`CardStore.CARD_RATIO` 与预览/导出共用。
6. **配置变更走 `version`**：任何会改变 `images` 的操作都要 `version++`，否则 hook 侧缓存不失效。
7. **写配置前先 `ensureLoaded()`**。
8. **几何与 UI 分离**：预览绘制与导出必须共用 [FaceFraming.kt](app/src/main/java/com/crrashh/opcardcustomizer/framing/FaceFraming.kt) 的同一套参数（所见即所得），不要在 Compose 层另写一份几何。
9. **手势回调读最新状态**：`PreviewScreen` 用 `rememberUpdatedState` 规避 `pointerInput` lambda 捕获旧值的问题，改动时不要退回直接捕获 `framing` / `frame`。
10. **列表状态要含 `imageFile`，且回列表要 `refreshKey++`**：卡面变化时 url 不变，`CardUi` 必须携带 `imageFile`；另外列表页在编辑页下方一直存在（没有销毁），`ON_RESUME` 不会触发，所以 `closePreview()` / 返回手势关闭预览时必须 `refreshKey++`，否则缩略图会一直显示旧图。

## 9. 常见修改任务

- **新增卡片模型类 / getter**：改 `CARD_MODEL_GETTERS`；新卡名 getter 加进 `NAME_GETTERS`；余额/类型 getter 分别改 `Hook.balanceOf()` / `Hook.cardTypeOf()`。
- **新增卡面控件**：加进 `TARGET_CLASSES` 与 `CARD_FACE_CONTAINERS`。
- **上游改名导致定位失效**：当前定位方式是「类名 + 方法名 + 首参 String」，改名即失效。需要更稳的特征时用 DexKit 的 `usingStrings` 等重新定位，并集中在 `locateTargets()` 里管理。
- **改端口**：只改 `BridgeProto.PORTS`，客户端会依次尝试。
- **升级依赖 / 插件版本**：改 [libs.versions.toml](gradle/libs.versions.toml) 的 `[versions]`；新增依赖先加 `[libraries]` 别名，再在 build 脚本里用 `libs.*` 引用，不要在 build 脚本里写死坐标版本。
- **改输出尺寸/质量**：`CardStore.OUTPUT_WIDTH` / `MAX_IMAGE_BYTES` 与 `saveCropped()` 的降级循环（88 起，每次 -8，下限 55）。
  `BitmapUtils.cropAndScale()` 会把小于 `OUTPUT_WIDTH` 的裁剪区域**放大**到目标宽度——放大倍数大时裁剪区域很小，不放大就会导出几百像素的小图。
- **清理**：[proguard-rules.pro](app/proguard-rules.pro) 里 `com.crossbowffs.remotepreferences` 规则已随依赖移除而过期，可删。

## 10. 排查

日志 tag 统一为 `OpCardCustomizer`：

```bash
adb logcat -s OpCardCustomizer                                    # 桥接 / 卡面记录
adb shell su -c "tail -f /data/adb/lspd/log/modules_*.log"        # hook 安装与回调
```

关键日志：

| 日志 | 含义 |
|---|---|
| `hook 完成 N/M: ...` | N 为成功装上的 hook 数；为 0 说明 DexKit 没找到目标 |
| `未找到 hook 目标方法，模块不生效` | 钱包版本差异导致类/方法名不匹配，需重新定位 |
| `反优化调用方: 成功 N，失败 M` | N 为 0 时 hook 装了也不会回调（ART 内联没破掉） |
| `首次命中数据层:` / `首次命中 hook 点:` | 对应层确实被回调过（每点只打一次） |
| `桥接服务已启动 127.0.0.1:<port>` | 主进程桥已就绪；没有则看是否跑在子进程 |
| `记录卡片: url=... name=...` / `已写入卡面: ...` | 数据层与推送是否成功 |
| `读取替换地址失败` / `写入卡面失败` | 钱包目录权限或 JSON 损坏 |

其他已知点：

- `CardCoverSettingUtil` 的卡面亮度分析走独立 Glide 调用，不会被这些 hook 覆盖，因此替换后卡面文字颜色仍按原图亮度计算。
- 本机桥只监听回环地址，同设备其它应用理论上也能连接；它只影响卡面预览，不影响支付。
- 钱包重启后配置仍在（落在钱包自己目录），不需要模块 App 同时在前台。
