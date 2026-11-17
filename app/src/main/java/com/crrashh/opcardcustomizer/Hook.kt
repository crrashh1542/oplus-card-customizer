package com.crrashh.opcardcustomizer

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.View
import com.crrashh.opcardcustomizer.cardtype.CardTypes
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.result.ClassData
import org.luckypray.dexkit.result.MethodData
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

/**
 * LSPosed 模块入口。
 *
 * 作用域：com.finshell.wallet（ColorOS / 一加钱包）
 *
 * 原理：
 *  钱包的卡面图片最终都会经过 [com.finshell.finui.widget.imageview.CircleNetworkImageView]。
 *  外层卡片控件（FinBigCardFaceView / FinUINfcCardFaceView / FinCustomCardView /
 *  FinSmallCardFaceView）把卡面地址转交给它的 `setImageUrl` / `setImageBitmap` /
 *  `e1` / `g1` 等方法，再由 Glide 加载。hook 这些入口，把图片地址替换成用户设置的
 *  本地图片（file://），即可实现自定义卡面。
 *
 * 两个必须注意的坑（改动时务必保留）：
 *
 *  1. ART 内联。`setImageUrl(String)` 之类的方法体只有一行，ART 会把它内联进调用方，
 *     此时 dex 里明明有 invoke 指令，hook 却永远不会被回调（表现为「模块已启用、
 *     hook 成功，但一条日志都没有」）。所以这里除了 hook 深层的工作方法（e1 / g1 等，
 *     方法体大、不会被内联），还会收集每个 hook 点的调用方并用
 *     [XposedInterface.deoptimize] 反优化，强制它们真的调用被 hook 的方法。
 *
 *  2. 包可见性。Android 11+ 下钱包进程**完全看不见**本模块（实测
 *     `PackageManager.getPackageInfo()` 直接 NameNotFoundException，ContentProvider
 *     查询恒为 null，显式广播也投递不到；`forceQueryable` 对普通应用无效）。
 *     因此模块与本进程的通信统一走 127.0.0.1 的本机桥（[BridgeServer] / [BridgeClient]）。
 */
class Hook : XposedModule() {

    init {
        // DexKit 依赖 native 库，必须先加载
        try {
            System.loadLibrary("dexkit")
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "加载 libdexkit 失败: $t")
        }
    }

    private var bridge: DexKitBridge? = null

    /** url -> 替换地址；空串表示「已查询但无替换」，按 [CardConfig.version] 失效 */
    private val cache = ConcurrentHashMap<String, String>()
    private var cacheVersion = -1L

    /** 卡片类 -> 可用的卡名 getter（反射结果缓存） */
    private val nameMethods = ConcurrentHashMap<Class<*>, List<java.lang.reflect.Method>>()

    /** 每个 hook 点是否已打印过「被调用」日志，避免刷屏 */
    private val hitLogged = ConcurrentHashMap<String, AtomicBoolean>()

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != TARGET_PACKAGE) return

        val apkPath = param.applicationInfo.sourceDir
        val loader = param.classLoader

        val app = currentApplication()
        if (app != null) {
            CardConfig.ensureLoaded(app)
            BridgeServer.start(app)
        } else {
            // onPackageReady 时 Application 往往还没 attach，轮询等它出来再起桥；
            // 这样即使当前页面没加载过卡面，模块 App 也能连上钱包进程做同步。
            log(Log.WARN, TAG, "早期阶段取不到 Application，稍后重试启动桥接服务")
            startBridgeWhenApplicationReady()
        }

        val targets = try {
            locateTargets(apkPath)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "定位目标方法失败: $t")
            emptyList()
        }

        if (targets.isEmpty()) {
            log(Log.ERROR, TAG, "未找到 hook 目标方法，模块不生效")
            return
        }

        var hooked = 0
        for (target in targets) {
            val method = try {
                target.data.getMethodInstance(loader)
            } catch (t: Throwable) {
                log(Log.ERROR, TAG, "取方法实例失败: ${target.label} -> $t")
                continue
            }
            try {
                hook(method).intercept { chain -> interceptCall(chain, target) }
                hooked++
            } catch (t: Throwable) {
                log(Log.ERROR, TAG, "hook 失败: ${target.label} -> $t")
            }
        }
        log(Log.INFO, TAG, "hook 完成 $hooked/${targets.size}: ${targets.joinToString { it.label }}")

        deoptimizeCallers(loader, targets)

        log(
            Log.INFO, TAG,
            "初始化完成 framework=${getFrameworkName()} ${getFrameworkVersion()} api=${getApiVersion()}",
        )
    }

    /**
     * 替换 URL 参数；无替换时原样放行。
     *
     * 只改动「用户确实设置过卡面」的 http(s) 地址，其余参数一律原样透传，
     * 因此同一个调用点上出现多个字符串参数（如 `k1(String, String, String, String)`）也不会误伤。
     */
    private fun interceptCall(chain: XposedInterface.Chain, target: Target): Any? {
        if (target.recordOnly) return interceptDataGetter(chain, target)

        val label = target.label
        hitLogged.getOrPut(label) { AtomicBoolean(false) }.let { flag ->
            if (flag.compareAndSet(false, true)) {
                log(Log.INFO, TAG, "首次命中 hook 点: $label")
            }
        }

        val args = try {
            chain.getArgs()
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "[$label] 取参数失败: $t")
            return chain.proceed()
        }

        val ctx = resolveContext(chain) ?: run {
            log(Log.WARN, TAG, "[$label] 无法获取 Context，本次放行")
            return chain.proceed()
        }
        // 兜底：早期阶段没拿到 Application 时在这里补启动
        CardConfig.ensureLoaded(ctx)
        BridgeServer.start(ctx)

        var replaced: Array<Any?>? = null
        for (i in args.indices) {
            val url = args[i] as? String ?: continue
            if (url.isEmpty()) continue

            if (CardStore.shouldRecord(url) && isCardFace(chain, target)) {
                CardConfig.record(ctx, url, null, null)
            }

            val replacement = resolve(ctx, url) ?: continue
            if (replaced == null) replaced = args.toTypedArray()
            replaced[i] = replacement
        }

        val newArgs = replaced ?: return chain.proceed()
        return try {
            chain.proceed(newArgs)
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "[$label] 替换后调用失败: $t")
            chain.proceed()
        }
    }

    /**
     * 数据层 hook（只记录、不替换）。
     *
     * 钱包把卡片从数据库/接口读出来时，就会对**每一张卡**调用 `getCardImg()` 之类的
     * getter，所以这里可以在用户完全不打开卡片的情况下一次性拿到全部卡片，
     * 顺便从同一个对象上取到卡名。
     *
     * 注意：这些 getter 方法体只有一行，同样需要靠 [deoptimizeCallers] 破内联。
     */
    private fun interceptDataGetter(chain: XposedInterface.Chain, target: Target): Any? {
        // 先让原方法执行，拿它真正的返回值；任何异常都原样抛回给钱包
        val result = chain.proceed()

        try {
            val url = result as? String
            if (!url.isNullOrEmpty() && CardStore.shouldRecord(url)) {
                val ctx = resolveContext(chain)
                if (ctx != null) {
                    CardConfig.ensureLoaded(ctx)
                    BridgeServer.start(ctx)
                    val model = try {
                        chain.getThisObject()
                    } catch (t: Throwable) {
                        null
                    }
                    CardConfig.record(
                        ctx,
                        url,
                        cardNameOf(model),
                        cardTypeOf(model),
                        balanceOf(model),
                    )
                    hitLogged.getOrPut(target.label) { AtomicBoolean(false) }.let { flag ->
                        if (flag.compareAndSet(false, true)) {
                            log(Log.INFO, TAG, "首次命中数据层: ${target.label}")
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "[${target.label}] 记录卡片失败: $t")
        }
        return result
    }

    /** 从卡片对象上读显示名（不同卡片类型用不同的 getter） */
    private fun cardNameOf(model: Any?): String? {
        if (model == null) return null
        val cls = model.javaClass
        val methods = nameMethods.getOrPut(cls) {
            NAME_GETTERS.mapNotNull { name ->
                try {
                    cls.getMethod(name)
                } catch (t: Throwable) {
                    null
                }
            }
        }
        for (m in methods) {
            try {
                val value = m.invoke(model) as? String
                if (!value.isNullOrBlank()) return value.trim()
            } catch (t: Throwable) {
                // 继续试下一个
            }
        }
        return null
    }

    /**
     * 从卡片对象上读类型。
     *
     * 首选钱包的 `getCardType()`（对应数据库 `NFC_CARD.CARD_TYPE`，如 1=银行卡、
     * 5=交通卡、6=门禁卡、33=乘车码）；没有该字段的模型再按 `appCode` / `AID` 兜底。
     */
    private fun cardTypeOf(model: Any?): String? {
        if (model == null) return null
        val raw = readString(model, "getCardType")?.trim()
        if (!raw.isNullOrEmpty()) {
            val mapped = CardTypes.fromWalletType(raw)
            // 认不出来时不要直接归到「其他」，先看看 appCode / AID 能不能救回来
            if (mapped != CardTypes.OTHER) return mapped
        }
        val appCode = readString(model, "getAppCode")
        val aid = readString(model, "getAid")
        return CardTypes.fromSignals(appCode, aid)
    }

    /**
     * 读卡片余额（单位：分）。
     *
     * 钱包数据库 `NFC_CARD.ACCT_AMOUNT` 就是分：实测 京津冀 600→6.00 元、
     * 天府通 1000→10.00 元、优行卡 5000→50.00 元（该卡显示「乘车额度」）。
     * `NfcCard` 上是 `getAcctAmount()`（Long），详情模型上可能是 `getBalance()`（String）。
     *
     * @return 分；没有余额概念（门禁卡 / 银行卡 / 乘车码）或取不到时返回 null
     */
    private fun balanceOf(model: Any?): Long? {
        if (model == null) return null
        val raw = readAny(model, "getAcctAmount") ?: readAny(model, "getBalance") ?: return null
        val cents = when (raw) {
            is Number -> raw.toLong()
            is String -> {
                val text = raw.trim()
                if (text.isEmpty()) return null
                val value = text.toDoubleOrNull() ?: return null
                // String 形式一般已经是「分」，带小数点时按「元」处理
                if (text.contains('.')) (value * 100).roundToLong() else value.toLong()
            }
            else -> null
        }
        return cents?.takeIf { it > 0L }
    }

    /** 反射调用无参 getter，原样返回结果 */
    private fun readAny(model: Any, methodName: String): Any? {
        return try {
            model.javaClass.getMethod(methodName).invoke(model)
        } catch (t: Throwable) {
            null
        }
    }

    /** 反射调用无参 getter，取字符串结果（数字也一并转成字符串） */
    private fun readString(model: Any, methodName: String): String? {
        return try {
            val value = model.javaClass.getMethod(methodName).invoke(model)
            when (value) {
                null -> null
                is String -> value
                is Number -> value.toString()
                else -> value.toString()
            }
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * 判断这次调用加载的是不是**卡面**。
     *
     * `CircleNetworkImageView` 在钱包里到处都在用（图标、广告位、Lottie、头像……），
     * 只按 URL 过滤仍然会录进上百条噪音。所以：
     *  - 调用点本身就是卡面控件（FinBigCardFaceView / FinUINfcCardFaceView 等）时直接算；
     *  - 调用点是 CircleNetworkImageView 时，看它挂在哪个容器下面。
     */
    private fun isCardFace(chain: XposedInterface.Chain, target: Target): Boolean {
        if (target.cardFaceWidget) return true
        val view = try {
            chain.getThisObject() as? View
        } catch (t: Throwable) {
            null
        } ?: return false
        var node: android.view.ViewParent? = view.parent
        var depth = 0
        while (node != null && depth < 8) {
            val name = node.javaClass.name
            if (name in CARD_FACE_CONTAINERS) return true
            node = node.parent
            depth++
        }
        return false
    }

    /**
     * 取 Context：优先用被 hook 的 View（这些方法都是实例方法），其次退回 ActivityThread 反射。
     */
    private fun resolveContext(chain: XposedInterface.Chain): Context? {
        try {
            (chain.getThisObject() as? View)?.let { return it.context }
        } catch (t: Throwable) {
            // ignore
        }
        return currentApplication()
    }

    /** 查自定义卡面；命中返回 file:// 地址 */
    private fun resolve(context: Context, url: String): String? {
        if (cacheVersion != CardConfig.version) {
            cache.clear()
            cacheVersion = CardConfig.version
        }
        cache[url]?.let { return if (it.isEmpty()) null else it }

        val value = try {
            CardConfig.imageFile(context, url)?.let { "file://" + it.absolutePath }
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "读取替换地址失败: $t")
            null
        }
        cache[url] = value.orEmpty()
        return value
    }

    // ---------------------------------------------------------------------

    private class Target(
        val data: MethodData,
        val label: String,
        val cardFaceWidget: Boolean,
        val recordOnly: Boolean = false,
    )

    /**
     * 用 DexKit 在目标 APK 中定位所有卡面图片入口。
     * 任一类/方法定位失败都不会抛异常，只是不装对应的 hook。
     */
    private fun locateTargets(apkPath: String): List<Target> {
        val b = bridge ?: DexKitBridge.create(apkPath).also { bridge = it }
        val result = mutableListOf<Target>()

        for ((className, names) in TARGET_CLASSES) {
            val classData: ClassData = try {
                b.findClass(FindClass.create().matcher(ClassMatcher.create().className(className)))
                    .singleOrNull() ?: run {
                    log(Log.WARN, TAG, "未找到类: $className")
                    continue
                }
            } catch (t: Throwable) {
                log(Log.ERROR, TAG, "查找类失败: $className -> $t")
                continue
            }

            for (method in classData.methods) {
                if (method.methodName !in names) continue
                if (method.paramCount == 0) continue
                if (method.paramTypeNames.firstOrNull() != "java.lang.String") continue
                result.add(Target(method, "${classData.simpleName}#${method.methodName}/${method.paramCount}", className in CARD_FACE_CONTAINERS))
            }
        }

        // 数据层：无参 String getter，只记录不替换
        for ((className, getters) in CARD_MODEL_GETTERS) {
            val classData: ClassData = try {
                b.findClass(FindClass.create().matcher(ClassMatcher.create().className(className)))
                    .singleOrNull() ?: run {
                    // 不同钱包版本的模型类有差异，缺失属正常，不刷警告
                    null
                }
            } catch (t: Throwable) {
                null
            } ?: continue

            for (method in classData.methods) {
                if (method.methodName !in getters) continue
                if (method.paramCount != 0) continue
                if (method.returnTypeName != "java.lang.String") continue
                result.add(
                    Target(
                        method,
                        "${classData.simpleName}#${method.methodName}()",
                        cardFaceWidget = false,
                        recordOnly = true,
                    )
                )
            }
        }

        return result
    }

    /**
     * 反优化 hook 点的调用方，破解 ART 内联 —— 否则一行式方法（如 `setImageUrl`）
     * 被内联进调用方后，hook 永远不会被回调。
     */
    private fun deoptimizeCallers(loader: ClassLoader, targets: List<Target>) {
        var count = 0
        var failed = 0
        // 数据层 hook 是「一次性读取全部卡片」的关键，优先反优化
        for (target in targets.sortedBy { if (it.recordOnly) 0 else 1 }) {
            val callers = try {
                target.data.callers
            } catch (t: Throwable) {
                log(Log.WARN, TAG, "获取调用方失败: ${target.label} -> $t")
                continue
            }
            for (caller in callers) {
                if (count >= MAX_DEOPTIMIZE) {
                    log(Log.WARN, TAG, "反优化数量达到上限 $MAX_DEOPTIMIZE，已停止")
                    return
                }
                try {
                    deoptimize(caller.getMethodInstance(loader))
                    count++
                } catch (t: Throwable) {
                    failed++
                }
            }
        }
        log(Log.INFO, TAG, "反优化调用方: 成功 $count，失败 $failed")
    }

    /** 轮询等待 Application 出现，然后启动本机桥（最多等 10 秒） */
    private fun startBridgeWhenApplicationReady() {
        Thread({
            repeat(100) {
                val app = currentApplication()
                if (app != null) {
                    try {
                        CardConfig.ensureLoaded(app)
                        BridgeServer.start(app)
                    } catch (t: Throwable) {
                        log(Log.ERROR, TAG, "延迟启动桥接服务失败: $t")
                    }
                    return@Thread
                }
                try {
                    Thread.sleep(100)
                } catch (ignored: InterruptedException) {
                    return@Thread
                }
            }
        }, "OpCardBridgeInit").apply {
            isDaemon = true
            start()
        }
    }

    private fun currentApplication(): Context? {        // 1) ActivityThread.currentApplication()
        try {
            val ctx = Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication")
                .invoke(null) as? Context
            if (ctx != null) return ctx
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "currentApplication 反射失败: $t")
        }
        // 2) ActivityThread.currentActivityThread().getApplication()
        return try {
            val at = Class.forName("android.app.ActivityThread")
                .getMethod("currentActivityThread")
                .invoke(null)
            at?.javaClass?.getMethod("getApplication")?.invoke(at) as? Context
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "getApplication 反射失败: $t")
            null
        }
    }

    private companion object {
        const val TAG = "OpCardCustomizer"
        const val TARGET_PACKAGE = "com.finshell.wallet"

        /** 每次启动最多反优化多少个调用方，避免拖慢钱包启动 */
        const val MAX_DEOPTIMIZE = 400

        /** 承载卡面图片的容器控件：看到这些类名就说明是卡面，而不是图标/广告位 */
        val CARD_FACE_CONTAINERS = setOf(
            "com.finshell.finui.widget.atomic.FinBigCardFaceView",
            "com.finshell.finui.widget.atomic.card.FinCustomCardView",
            "com.finshell.finui.widget.atomic.FinSmallCardFaceView",
            "com.finshell.finui.widget.atomic.card.FinUINfcCardFaceView",
        )

        /**
         * 卡片数据模型 -> 返回卡面地址的 getter。
         *
         * 钱包把卡片读出来时会对每张卡调用这些 getter，因此这里可以**一次性拿到全部卡片**，
         * 用户不必逐张打开详情页。类名取自钱包 5.52.0，缺失的会被静默跳过。
         */
        val CARD_MODEL_GETTERS: Map<String, Set<String>> = mapOf(
            // 本地卡片（交通卡 / 门禁卡 / 银行卡都在这里）
            "com.nearme.wallet.db.NfcCard" to setOf("getCardImg", "getNewCardImg", "getLocalImgPath"),
            "com.nearme.wallet.db.NfcCardDetail" to setOf("getCardImg", "getCardImgUrl", "getLocalImgPath"),
            // 交通卡详情接口
            "com.nearme.nfc.domain.transit.rsp.CardDetailRsp" to setOf("getCardImg", "getNewCardImg"),
            // 银行卡
            "com.nearme.pay.domain.rsp.CardDetailRspVo" to setOf("getCardImg"),
            "com.nearme.pay.domain.rsp.PayCardInfo" to setOf("getCardImg"),
            // 超级卡 / 车钥匙 / 门禁 / 备用卡
            "com.finshell.wallet.supercard.net.rsp.CardInfo" to setOf("getCardImg"),
            "com.nearme.wallet.db.CarInfo" to setOf("getCardImg"),
            "com.nearme.nfc.domain.door.rsp.CardTheme" to setOf("getCardImg"),
            "com.nearme.wallet.entrance.bean.EntranceCard" to setOf("getCardImg"),
            "com.nearme.iccoa.net.VerifyIssuerCardRsp" to setOf("getCardImg"),
            "com.nearme.wallet.nfc.bus.net.BackupCard" to setOf("getCardImg"),
        )

        /** 卡片对象上可能的显示名 getter（按优先级尝试） */
        val NAME_GETTERS = listOf(
            "getCardName",
            "getDisplayName",
            "getName",
            "getNickName",
            "getCardNickName",
        )

        /**
         * 类名 -> 需要 hook 的方法名（顺序即反优化的优先级：越靠前越重要）。
         *
         * `CircleNetworkImageView` 是最终承载卡面图片的 View；其余是外层卡片控件
         * （卡详情页 / 卡列表 / 小卡面），它们把地址转交给这个 View。
         */
        val TARGET_CLASSES: Map<String, Set<String>> = mapOf(
            "com.finshell.finui.widget.imageview.CircleNetworkImageView" to linkedSetOf(
                // 对外入口（最常走这两条）
                "setImageUrl",
                "setImageBitmap",
                // 内部实现（方法体较大，不易被 ART 内联，作为兜底）
                "e1", "g1", "j1", "k1", "d1", "f1", "h1", "i1", "a1", "b1",
                "setImageUrlByTemp",
                // Glide 入口（卡列表缩略图）
                "A0",
            ),
            // 卡详情页 / 卡包大卡面
            "com.finshell.finui.widget.atomic.FinBigCardFaceView" to setOf("setCardFaceUrl"),
            "com.finshell.finui.widget.atomic.card.FinCustomCardView" to setOf("setCardFaceUrl"),
            // 卡列表小卡面
            "com.finshell.finui.widget.atomic.FinSmallCardFaceView" to setOf("setImageBitmap", "setCardFaceUrl"),
            // NFC 卡面（交通卡 / 门禁卡）
            "com.finshell.finui.widget.atomic.card.FinUINfcCardFaceView" to setOf("showCardImg"),
        )
    }
}
