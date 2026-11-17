package com.crrashh.opcardcustomizer

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.crrashh.opcardcustomizer.ui.CardListScreen
import com.crrashh.opcardcustomizer.ui.PreviewScreen
import com.crrashh.opcardcustomizer.ui.theme.OpCardTheme
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity(), OpCardApp.ServiceStateListener {

    /** LibXposed 服务连接状态：非 null 即 LSPosed 环境已就绪 */
    private var xposedService by mutableStateOf<XposedService?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleDebugIntent(intent)
        setContent {
            OpCardTheme {
                App(xposedService)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        OpCardApp.addServiceStateListener(this, notifyImmediately = true)
    }

    override fun onStop() {
        OpCardApp.removeServiceStateListener(this)
        super.onStop()
    }

    override fun onServiceStateChanged(service: XposedService?) {
        xposedService = service
    }

    override fun onResume() {
        super.onResume()
        // 每次回到前台补一次同步，避免与钱包进程的状态不一致
        Thread {
            CardStore.flushPendingRemovals(this)
            if (CardStore.needsPush(this)) CardStore.pushAll(this)
        }.start()
    }

    /**
     * 只用于自动化验证：
     * ```
     * adb shell am start -n com.crrashh.opcardcustomizer/.MainActivity \
     *   --es opcard_debug_image /sdcard/Download/x.png \
     *   --es opcard_debug_url https://.../card.webp
     * ```
     * 会把指定图片按卡面比例裁剪后直接推送到钱包进程。
     */
    private fun handleDebugIntent(intent: Intent?) {
        val path = intent?.getStringExtra(EXTRA_DEBUG_IMAGE) ?: return
        val url = intent.getStringExtra(EXTRA_DEBUG_URL) ?: return
        Thread {
            val ok = try {
                val file = File(path)
                if (!file.exists()) {
                    false
                } else {
                    val bmp = BitmapUtils.decodeSampled(file.absolutePath, 1600)
                    if (bmp == null) {
                        false
                    } else {
                        // 原样保存，不预先裁剪：取景交给预览页里的拖动 / 缩放
                        CardStore.saveCropped(this, url, bmp)
                    }
                }
            } catch (t: Throwable) {
                Log.e("OpCardCustomizer", "调试写入失败", t)
                false
            }
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (ok) "调试卡面已下发" else "调试卡面下发失败",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }.start()
    }

    private companion object {
        const val EXTRA_DEBUG_IMAGE = "opcard_debug_image"
        const val EXTRA_DEBUG_URL = "opcard_debug_url"
    }
}

/** 换页动画时长（毫秒） */
private const val PAGE_DURATION_MS = 280

@Composable
private fun App(xposedService: XposedService?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val msgFaceSaved = stringResource(R.string.msg_face_saved)
    val msgExportFailed = stringResource(R.string.msg_export_failed)
    val msgWalletOffline = stringResource(R.string.msg_wallet_offline)

    /** 列表刷新计数：变了就重新读一遍卡片数据 */
    var refreshKey by remember { mutableIntStateOf(0) }

    /** 当前预览的卡片地址；null 表示在列表页 */
    var previewUrl by remember { mutableStateOf<String?>(null) }
    /** 页面位置：0 = 列表，1 = 预览。换页动画与返回手势共用这一份进度 */
    val pageProgress = remember { Animatable(0f) }

    /** 打开预览页（从右侧滑入） */
    fun openPreview(url: String) {
        previewUrl = url
        scope.launch { pageProgress.animateTo(1f, tween(PAGE_DURATION_MS)) }
    }

    /** 关闭预览页，回到列表 */
    fun closePreview() {
        scope.launch {
            pageProgress.animateTo(0f, tween(PAGE_DURATION_MS))
            previewUrl = null
            // 编辑页里可能改了/重置了卡面，回到列表必须重新读一遍数据，
            // 否则列表会继续显示旧缩略图（Compose 的 produceState 键没变就不会重算）
            refreshKey++
        }
    }

    /**
     * 与钱包进程同步：拉取它识别到的卡片地址；如果上次有卡面没推成功则补推。
     * @return 钱包进程是否可达
     */
    suspend fun syncWithWallet(): Boolean = withContext(Dispatchers.IO) {
        val ok = BridgeClient.ping()
        if (ok) {
            BridgeClient.fetchCards()?.let { cards ->
                val prefs = CardStore.local(context)
                var changed = false
                for (card in cards) {
                    // 「添加卡」之类的占位条目不是真卡，直接跳过
                    if (CardStore.isPlaceholderName(card.name)) continue
                    if (CardStore.addUrl(prefs, card.url)) changed = true
                    if (card.name.isNotBlank()) CardStore.setCardName(prefs, card.url, card.name)
                    if (card.type.isNotBlank()) CardStore.setCardType(prefs, card.url, card.type)
                    CardStore.setCardBalance(prefs, card.url, card.balanceCents)
                }
                if (changed) Log.i("OpCardCustomizer", "从钱包同步到 ${cards.size} 张卡片")
            }
            if (CardStore.needsPush(context)) CardStore.pushAll(context)
        }
        ok
    }

    // 首次进入 + 每次回到前台都同步一次
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (syncWithWallet()) refreshKey++
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    if (syncWithWallet()) refreshKey++
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 预测返回手势：跟随手指把预览页滑走；中途取消则弹回预览页
    PredictiveBackHandler(enabled = previewUrl != null) { events ->
        try {
            events.collect { event -> pageProgress.snapTo(1f - event.progress) }
            previewUrl = null
            pageProgress.snapTo(0f)
            refreshKey++
        } catch (e: kotlinx.coroutines.CancellationException) {
            scope.launch { pageProgress.animateTo(1f, tween(PAGE_DURATION_MS)) }
        }
    }

    // 不要再套一层 Scaffold：内层页面自己就有 Scaffold + TopAppBar，
    // 外层再加一份系统栏 inset 会让标题到屏幕顶部空出两倍状态栏的高度。
    Box(Modifier.fillMaxSize()) {
        CardListScreen(
            refreshKey = refreshKey,
            xposedService = xposedService,
            modifier = Modifier.fillMaxSize(),
            onOpen = { url -> openPreview(url) },
            onRefreshed = { refreshKey++ },
            onSyncRequested = {
                scope.launch {
                    if (!syncWithWallet()) snackbarHostState.showSnackbar(msgWalletOffline)
                    refreshKey++
                }
            },
        )

        // 预览页叠在列表之上，位置由 pageProgress 决定（换页动画与返回手势共用）
        val previewing = previewUrl
        if (previewing != null) {
            val p = pageProgress.value
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = size.width * (1f - p)
                        alpha = p
                        val s = 0.96f + 0.04f * p
                        scaleX = s
                        scaleY = s
                    }
            ) {
                PreviewScreen(
                    url = previewing,
                    modifier = Modifier.fillMaxSize(),
                    onClose = { closePreview() },
                    onExported = { where ->
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                where?.let { context.getString(R.string.msg_exported, it) }
                                    ?: msgExportFailed
                            )
                        }
                    },
                    onSaved = { pushed ->
                        closePreview()
                        refreshKey++
                        scope.launch {
                            snackbarHostState.showSnackbar(if (pushed) msgFaceSaved else msgWalletOffline)
                        }
                    },
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
        )
    }
}
