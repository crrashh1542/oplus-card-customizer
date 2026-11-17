package com.crrashh.opcardcustomizer.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.crrashh.opcardcustomizer.BitmapUtils
import com.crrashh.opcardcustomizer.CardStore
import com.crrashh.opcardcustomizer.R
import com.crrashh.opcardcustomizer.RemoteImageLoader
import com.crrashh.opcardcustomizer.framing.FaceFraming
import com.crrashh.opcardcustomizer.framing.Framing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 卡面编辑页。
 *
 *  - 中间窗口就是钱包里的卡面本身（1.62:1、14dp 圆角）：单指拖动、双指缩放（以手势中心为锚点）、
 *    双击复位，平移会被夹紧保证始终铺满；
 *  - 「选择图片」从相册选图，「导入卡面」读取本模块导出的 ZIP，「导出卡面」把当前取景导出成 ZIP；
 *  - 缩放 / 水平位置 / 垂直位置三个滑块与手势等价；
 *  - 「自动吸附」打开时，拖动接近中心线会自动对齐；
 *  - 右上角「保存」把当前取景下发给钱包。
 *
 * 几何计算全部在 [FaceFraming] 里，绘制与导出共用同一套参数（所见即所得）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewScreen(
    url: String,
    onClose: () -> Unit,
    onSaved: (Boolean) -> Unit,
    onExported: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { CardStore.local(context) }
    val cardName = remember(url) { CardStore.getCardName(prefs, url) }
    val customFile = remember(url) { CardStore.getLocalImageFile(context, url) }

    // 编辑用图片：初始是当前卡面（自定义图或钱包原图），选图/导入后可替换
    val loaded by produceState<Bitmap?>(null, url, customFile) {
        value = withContext(Dispatchers.IO) {
            if (customFile != null) {
                BitmapUtils.decodeScaled(customFile.absolutePath, PREVIEW_MAX_DIM)
            } else {
                RemoteImageLoader.load(context, url, PREVIEW_MAX_DIM)
            }
        }
    }
    var image by remember(url) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(loaded) { if (image == null && loaded != null) image = loaded }

    var frame by remember { mutableStateOf(IntSize.Zero) }
    var framing by remember { mutableStateOf(Framing()) }
    var snapEnabled by remember { mutableStateOf(CardStore.isSnapEnabled(prefs)) }
    var busy by remember { mutableStateOf(false) }
    // 吸附引导线：某一瞬间吸附真的把偏移从「非 0」变成「0」时才显示，短暂停留后消失
    var guideX by remember { mutableStateOf(false) }
    var guideY by remember { mutableStateOf(false) }
    var guideTick by remember { mutableIntStateOf(0) }
    // 当前缩放下两个方向还剩多少可移动余量（0 表示这个方向没有余量）
    val maxX = if (image != null && frame != IntSize.Zero) {
        FaceFraming.maxOffsetX(
            framing.zoom,
            image!!.width.toFloat(),
            image!!.height.toFloat(),
            frame.width.toFloat(),
            frame.height.toFloat(),
        )
    } else {
        0f
    }
    val maxY = if (image != null && frame != IntSize.Zero) {
        FaceFraming.maxOffsetY(
            framing.zoom,
            image!!.width.toFloat(),
            image!!.height.toFloat(),
            frame.width.toFloat(),
            frame.height.toFloat(),
        )
    } else {
        0f
    }

    LaunchedEffect(guideTick) {
        if (guideTick == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(GUIDE_SHOW_MS)
        guideX = false
        guideY = false
    }

    // pointerInput 的 lambda 不会随状态重建，手势里必须读「最新」值
    val latestFraming by rememberUpdatedState(framing)
    val latestFrame by rememberUpdatedState(frame)
    val latestSnap by rememberUpdatedState(snapEnabled)
    val latestOnFraming by rememberUpdatedState<(Framing) -> Unit> { framing = it }

    /**
     * 夹紧 + 按需吸附，所有改取景的入口都走这里。
     *
     * @param trackSnap 是否检测「这次吸附把某个方向拉回了中心」——手势/滑块用 true，
     *                  重置、换图这种主动归位用 false（否则一进来就闪引导线）
     */
    fun applyFraming(next: Framing, trackSnap: Boolean = false) {
        val bmp = image ?: return
        val size = frame
        if (size == IntSize.Zero) {
            framing = next
            return
        }
        val clamped = FaceFraming.clampOffset(
            next,
            bmp.width.toFloat(),
            bmp.height.toFloat(),
            size.width.toFloat(),
            size.height.toFloat(),
        )
        var result = clamped
        if (snapEnabled) {
            val snapped = FaceFraming.snapToCenter(clamped)
            if (trackSnap) {
                // 只有「本来不在中心、被吸附拉回中心」才算一次吸附
                val snapX = clamped.offsetX != 0f && snapped.offsetX == 0f
                val snapY = clamped.offsetY != 0f && snapped.offsetY == 0f
                if (snapX || snapY) {
                    guideX = snapX
                    guideY = snapY
                    guideTick++
                }
            }
            result = snapped
        }
        framing = result
    }
    val latestApply by rememberUpdatedState<(Framing) -> Unit> { f ->
        applyFraming(f, trackSnap = true)
    }

    fun replaceImage(bmp: Bitmap, restored: Framing? = null) {
        image = bmp
        framing = Framing()
        applyFraming(restored ?: Framing())
    }

    // 相册选图
    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { BitmapUtils.decodeSampled(context, uri, 2048) }
            if (bmp != null) replaceImage(bmp)
        }
    }

    // 导入本模块导出的 ZIP
    val importZip = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) { FaceArchive.import(context, uri) }
            busy = false
            if (result != null) replaceImage(result.bitmap, result.framing)
        }
    }

    fun renderCurrent(): ByteArray? {
        val bmp = image ?: return null
        val size = frame
        if (size == IntSize.Zero) return null
        val rect = FaceFraming.sourceRect(
            framing = framing,
            imgW = bmp.width.toFloat(),
            imgH = bmp.height.toFloat(),
            canvasW = size.width.toFloat(),
            canvasH = size.height.toFloat(),
        )
        val cropped = BitmapUtils.cropAndScale(
            bmp,
            Rect(rect.left, rect.top, rect.right, rect.bottom),
            CardStore.OUTPUT_WIDTH,
        ) ?: return null
        val out = java.io.ByteArrayOutputStream()
        if (!cropped.compress(Bitmap.CompressFormat.JPEG, 90, out)) return null
        return out.toByteArray()
    }

    fun save() {
        if (image == null || frame == IntSize.Zero || busy) return
        busy = true
        val bytes = renderCurrent()
        scope.launch {
            val pushed = withContext(Dispatchers.IO) {
                try {
                    bytes != null && CardStore.saveImage(context, url, bytes)
                } catch (t: Throwable) {
                    false
                }
            }
            busy = false
            onSaved(pushed)
        }
    }

    fun exportZip() {
        val bmp = image ?: return
        val bytes = renderCurrent() ?: return
        if (busy) return
        busy = true
        scope.launch {
            val where = withContext(Dispatchers.IO) {
                FaceArchive.export(context, bytes, bmp, framing, cardName)
            }
            busy = false
            onExported(where)
        }
    }

    /** 重置卡面：清掉这张卡的自定义卡面，回到钱包默认图 */
    fun resetFace() {
        if (busy) return
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) {
                try {
                    CardStore.removeImage(context, url)
                } catch (t: Throwable) {
                    // 本地/钱包任一侧失败都不影响后续重新载入原图
                }
            }
            val original = withContext(Dispatchers.IO) {
                RemoteImageLoader.load(context, url, PREVIEW_MAX_DIM)
            }
            busy = false
            if (original != null) {
                replaceImage(original)
            } else {
                image = null
            }
            Toast.makeText(context, R.string.msg_face_reset, Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = cardName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.title_preview),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.action_close),
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { save() }, enabled = image != null && !busy) {
                        Text(stringResource(R.string.action_save))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(16.dp))

            CardFaceEditor(
                image = image,
                framing = framing,
                // 吸附发生时显示对应方向的虚线中心线
                guideX = guideX,
                guideY = guideY,
                onFrame = { frame = it },
                onGesture = { panX, panY, zoomFactor, anchorX, anchorY ->
                    val bmp = image
                    val size = latestFrame
                    if (bmp != null && size != IntSize.Zero) {
                        val next = FaceFraming.gesture(
                            current = latestFraming,
                            imgW = bmp.width.toFloat(),
                            imgH = bmp.height.toFloat(),
                            canvasW = size.width.toFloat(),
                            canvasH = size.height.toFloat(),
                            panX = panX,
                            panY = panY,
                            zoomFactor = zoomFactor,
                            anchorX = anchorX,
                            anchorY = anchorY,
                        )
                        latestApply(next)
                    }
                },
                onReset = { applyFraming(Framing()) },
            )

            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.preview_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))

            // 图片相关的操作：一组可点行（标题 + 说明 + 箭头）
            SettingsGroup {
                ActionRow(
                    title = stringResource(R.string.action_pick_image),
                    summary = stringResource(R.string.desc_pick_image),
                    enabled = !busy,
                    onClick = {
                        pickImage.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                )
                ActionRow(
                    title = stringResource(R.string.action_reset_face),
                    summary = stringResource(R.string.desc_reset_face),
                    enabled = !busy,
                    onClick = { resetFace() },
                )
                ActionRow(
                    title = stringResource(R.string.action_import_face),
                    summary = stringResource(R.string.desc_import_face),
                    enabled = !busy,
                    onClick = {
                        importZip.launch(arrayOf("application/zip", "application/octet-stream"))
                    },
                )
                ActionRow(
                    title = stringResource(R.string.action_export_face),
                    summary = stringResource(R.string.desc_export_face),
                    enabled = image != null && !busy,
                    showDivider = false,
                    onClick = { exportZip() },
                )
            }

            Spacer(Modifier.height(16.dp))

            // 取景参数：缩放 / 水平位置 / 垂直位置 / 自动吸附，一个组里每项一行
            SettingsGroup {
                SliderRow(
                    title = stringResource(R.string.slider_zoom),
                    valueText = String.format(Locale.CHINA, "%.2fx", framing.zoom),
                    value = framing.zoom,
                    range = FaceFraming.MIN_ZOOM..FaceFraming.MAX_ZOOM,
                    onChange = { applyFraming(framing.copy(zoom = it), trackSnap = true) },
                )
                GroupDivider()
                SliderRow(
                    title = stringResource(R.string.slider_offset_x),
                    valueText = String.format(Locale.CHINA, "%+.0f%%", framing.offsetX * 100f),
                    value = framing.offsetX,
                    range = -maxX..maxX,
                    onChange = { applyFraming(framing.copy(offsetX = it), trackSnap = true) },
                )
                GroupDivider()
                SliderRow(
                    title = stringResource(R.string.slider_offset_y),
                    valueText = String.format(Locale.CHINA, "%+.0f%%", framing.offsetY * 100f),
                    value = framing.offsetY,
                    range = -maxY..maxY,
                    onChange = { applyFraming(framing.copy(offsetY = it), trackSnap = true) },
                )
                GroupDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.snap_title),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.snap_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = snapEnabled,
                        onCheckedChange = {
                            snapEnabled = it
                            CardStore.setSnapEnabled(prefs, it)
                            if (it) applyFraming(framing)
                        },
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 组内分隔线（与卡片左对齐留白） */
@Composable
private fun GroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}


/** 组内一行：标题 + 数值 + 滑块 */
@Composable
private fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    // 严格对称的区间：0% 永远落在滑块正中。
    // 某个方向暂时没有可移动余量（range 为 0）时用占位区间，保证和另一条滑块的
    // 位置、样式完全一致——拖动会被夹紧回 0%，不会真的移动。
    val symmetric = if (range.endInclusive > range.start) {
        val half = maxOf(range.start.let { -it }, range.endInclusive)
        -half..half
    } else {
        -PLACEHOLDER_HALF_RANGE..PLACEHOLDER_HALF_RANGE
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value.coerceIn(symmetric.start, symmetric.endInclusive),
            onValueChange = onChange,
            valueRange = symmetric,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 卡面窗口：比例、圆角与钱包一致；内部图片按 [FaceFraming] 的绘制参数直接画出来，
 * 和导出用的是同一套几何。
 */
@Composable
private fun CardFaceEditor(
    image: Bitmap?,
    framing: Framing,
    guideX: Boolean,
    guideY: Boolean,
    onFrame: (IntSize) -> Unit,
    onGesture: (panX: Float, panY: Float, zoomFactor: Float, anchorX: Float, anchorY: Float) -> Unit,
    onReset: () -> Unit,
) {
    val shape = RoundedCornerShape(CARD_CORNER_RADIUS)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(CardStore.CARD_RATIO)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .onSizeChanged(onFrame)
            .pointerInput(image) {
                if (image == null) return@pointerInput
                detectTransformGestures(panZoomLock = false) { centroid, pan, zoom, _ ->
                    onGesture(pan.x, pan.y, zoom, centroid.x, centroid.y)
                }
            }
            .pointerInput(image) {
                if (image == null) return@pointerInput
                detectTapGestures(onDoubleTap = { onReset() })
            },
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            val bitmap = remember(image) { image.asImageBitmap() }
            val guideColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f)
            Canvas(Modifier.fillMaxSize()) {
                val p = FaceFraming.placement(
                    framing = framing,
                    imgW = bitmap.width.toFloat(),
                    imgH = bitmap.height.toFloat(),
                    canvasW = size.width,
                    canvasH = size.height,
                )
                drawImage(
                    image = bitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bitmap.width, bitmap.height),
                    dstOffset = IntOffset(p.dx.roundToInt(), p.dy.roundToInt()),
                    dstSize = IntSize(p.width.roundToInt(), p.height.roundToInt()),
                )
                // 吸附发生时显示虚线中心线
                val stroke = GUIDE_STROKE_DP.dp.toPx()
                val dash = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                    floatArrayOf(GUIDE_DASH_DP.dp.toPx(), GUIDE_GAP_DP.dp.toPx()),
                    0f,
                )
                if (guideX) {
                    drawLine(
                        color = guideColor,
                        start = androidx.compose.ui.geometry.Offset(size.width / 2f, 0f),
                        end = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height),
                        strokeWidth = stroke,
                        pathEffect = dash,
                    )
                }
                if (guideY) {
                    drawLine(
                        color = guideColor,
                        start = androidx.compose.ui.geometry.Offset(0f, size.height / 2f),
                        end = androidx.compose.ui.geometry.Offset(size.width, size.height / 2f),
                        strokeWidth = stroke,
                        pathEffect = dash,
                    )
                }
            }
        } else {
            CircularProgressIndicator(strokeWidth = 2.dp)
        }
    }
}

/** 一组设置项：圆角卡片容器 + 分隔线 */
@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Column(content = content)
    }
}

/** 单个操作行：标题 + 说明 + 箭头 */
@Composable
private fun ActionRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    showDivider: Boolean = true,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                    },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

/** 某个方向没有可移动余量时滑块的占位半区间（只为保持居中外观） */
private const val PLACEHOLDER_HALF_RANGE = 0.5f

/** 吸附触发后引导线显示时长 */
private const val GUIDE_SHOW_MS = 900L

/** 引导线粗细 / 虚线段 / 间隔 */
private const val GUIDE_STROKE_DP = 1.5f
private const val GUIDE_DASH_DP = 7f
private const val GUIDE_GAP_DP = 5f

/** 钱包卡面的圆角（欧加钱包 328:202 规格用 14dp） */
private val CARD_CORNER_RADIUS = 14.dp

/** 预览解码的最大边长：比卡面窗口宽约 1.6 倍，放大时也不糊 */
private const val PREVIEW_MAX_DIM = 1600
