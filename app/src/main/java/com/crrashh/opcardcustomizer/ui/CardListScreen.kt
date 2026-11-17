package com.crrashh.opcardcustomizer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.crrashh.opcardcustomizer.BitmapUtils
import com.crrashh.opcardcustomizer.CardStore
import com.crrashh.opcardcustomizer.R
import com.crrashh.opcardcustomizer.RemoteImageLoader
import com.crrashh.opcardcustomizer.cardtype.CardTypes
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 卡片列表。
 *
 * 所有卡片放在一个圆角容器里，每行一张卡：缩略图 + 卡名 + 信息行（交通卡显示余额，其它显示类型）。
 * 自定义卡面的设置/移除都在编辑页里做，列表行上不再放 ✕ / ＋ 图标。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardListScreen(
    refreshKey: Int,
    xposedService: XposedService?,
    onOpen: (String) -> Unit,
    onRefreshed: () -> Unit,
    onSyncRequested: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val prefs = remember { CardStore.local(context) }
    var cards by remember { mutableStateOf<List<CardUi>>(emptyList()) }

    /**
     * 首页顶部状态卡片的数据。
     *
     * 跟着 [refreshKey] 走：回前台 / 手动刷新时重新检测一次（用户可能刚在 LSPosed 里启用，
     * 或刚打开过钱包进程）。检测包含 Socket，所以在 IO 线程做。
     */
    val status by produceState<LsposedStatus?>(initialValue = null, refreshKey, xposedService) {
        value = withContext(Dispatchers.IO) { LsposedStatusDetector.detect(context, xposedService) }
    }

    /**
     * 重新读一遍卡片列表。
     *
     * 状态里放 [CardUi] 而不是裸的 url：卡片信息（缩略图文件、余额…）变化时 url 不变，
     * 只放 url 的话 Compose 会认为值没变（List 结构相等）而不重组。
     */
    fun reload() {
        cards = CardStore.displayableUrls(prefs).map { url ->
            CardUi(
                url = url,
                name = CardStore.getCardName(prefs, url),
                type = CardStore.getCardType(prefs, url) ?: CardTypes.OTHER,
                balanceCents = CardStore.getCardBalance(prefs, url),
                imageFile = CardStore.getLocalImageFile(context, url),
            )
        }
    }

    LaunchedEffect(refreshKey) { reload() }

    // 回到前台时刷新（hook 可能在后台写入新的卡片地址）
    val lifecycleOwner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                reload()
                onRefreshed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 类型标签（Compose 里 stringResource 只能在组合作用域取，所以先算好）
    val typeLabels = mapOf(
        CardTypes.TRANSIT to stringResource(R.string.type_transit),
        CardTypes.DOOR to stringResource(R.string.type_door),
        CardTypes.BANK to stringResource(R.string.type_bank),
        CardTypes.QR to stringResource(R.string.type_qr),
        CardTypes.OTHER to stringResource(R.string.type_other),
    )
    val otherLabel = typeLabels.getValue(CardTypes.OTHER)
    fun typeLabel(type: String): String = typeLabels[type] ?: otherLabel

    /** 按类型分组，分组顺序固定为 交通卡 → 门禁卡 → 银行卡 → 乘车码 → 其他 */
    val groups = remember(cards) {
        cards.groupBy { it.type }
            .toList()
            .sortedBy { entry ->
                CardTypes.ORDER.indexOf(entry.first).let { if (it < 0) Int.MAX_VALUE else it }
            }
    }

    /** url -> 在整体列表中的序号（仅用于「未读到卡名」时的兜底标题） */
    val indexOfUrl = remember(cards) { cards.withIndex().associate { it.value.url to it.index } }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_card_list)) },
                actions = {
                    IconButton(onClick = onSyncRequested) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.action_refresh),
                        )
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            // 顶部状态卡片：未检测到 LSPosed 为红色，已激活为应用主题色
            status?.let { LsposedStatusCard(it) }
            Spacer(Modifier.height(12.dp))

            if (cards.isEmpty()) {
                EmptyState()
            } else {
                // 每种卡片类型一个组：组名在容器外，容器里每行一张卡
                groups.forEach { (type, groupCards) ->
                    SectionLabel(text = typeLabel(type))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            groupCards.forEachIndexed { cardIndex, card ->
                                CardItem(
                                    card = card,
                                    index = indexOfUrl[card.url] ?: 0,
                                    infoText = infoTextOf(
                                        type = card.type,
                                        typeLabel = typeLabel(card.type),
                                        balanceCents = card.balanceCents,
                                    ),
                                    onClick = { onOpen(card.url) },
                                )
                                if (cardIndex != groupCards.lastIndex) {
                                    androidx.compose.material3.HorizontalDivider(
                                        modifier = Modifier.padding(start = 16.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                }
            }
        }
    }
}

/** 信息行文案：交通卡给余额，其它给类型 */
@Composable
private fun infoTextOf(type: String, typeLabel: String, balanceCents: Long?): String {
    return if (type == CardTypes.TRANSIT && balanceCents != null) {
        stringResource(R.string.card_balance, formatYuan(balanceCents))
    } else {
        typeLabel
    }
}

/** 列表里一条卡片的数据快照 */
internal data class CardUi(
    val url: String,
    val name: String?,
    val type: String,
    val balanceCents: Long?,
    val imageFile: File?,
)

/** 组名（在卡片容器之外，不放在组内） */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
    )
}

@Composable
private fun CardItem(
    card: CardUi,
    index: Int,
    infoText: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(url = card.url, file = card.imageFile)

        Spacer(Modifier.width(16.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = card.name?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.card_title_index, index + 1),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = infoText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 卡面缩略图。
 *
 * 尺寸按 [CardStore.CARD_RATIO]（1.62:1，与钱包内的卡面比例一致）取宽高比，
 * 这样列表里看到的就是卡面在钱包里的实际形状，而不是被裁成正方形。
 */
@Composable
private fun Thumbnail(url: String, file: File?) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, url, file) {
        value = withContext(Dispatchers.IO) {
            if (file != null) {
                BitmapUtils.decodeScaled(file.absolutePath, PREVIEW_MAX_DIM)
            } else {
                RemoteImageLoader.load(context, url, PREVIEW_MAX_DIM)
            }
        }
    }
    Box(
        modifier = Modifier
            .width(PREVIEW_WIDTH)
            .aspectRatio(CardStore.CARD_RATIO)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(
                Icons.Filled.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_credit_card_off_outline),
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.empty_list),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.empty_list_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 分 -> 「6.00」 */
internal fun formatYuan(cents: Long): String =
    String.format(java.util.Locale.CHINA, "%.2f", cents / 100.0)

/** 卡面缩略图的显示宽度 */
private val PREVIEW_WIDTH = 104.dp

/** 缩略图解码的最大边长（像素） */
private const val PREVIEW_MAX_DIM = 400
