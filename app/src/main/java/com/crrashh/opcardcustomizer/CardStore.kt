package com.crrashh.opcardcustomizer

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import java.io.File
import java.util.UUID

/**
 * 模块 App 侧的卡片数据存取（唯一数据源）。
 *
 * 数据协议（本进程 SharedPreferences `opcard`）：
 *  - `card_urls`       : 识别到的卡片图地址，'\n' 分隔
 *  - `localimg_<url>`  : 模块内保存的卡面文件名（用于列表缩略图）
 *  - `needs_push`      : 有卡面还没成功推送到钱包进程，回到前台时需要重试
 *
 * 图片本体保存在模块自己的 `files/images/` 里供缩略图使用；
 * 真正生效的副本由 [BridgeClient] 推送到钱包进程的 `files/images/`（见 [CardConfig]）。
 */
object CardStore {

    const val PREFS_NAME = "opcard"

    private const val KEY_URLS = "card_urls"
    private const val KEY_LOCAL_PREFIX = "localimg_"
    private const val KEY_NAME_PREFIX = "name_"
    private const val KEY_TYPE_PREFIX = "type_"
    private const val KEY_BALANCE_PREFIX = "balance_"
    private const val KEY_NEEDS_PUSH = "needs_push"
    private const val KEY_PENDING_REMOVE = "pending_remove"
    private const val KEY_SNAP_ENABLED = "snap_enabled"

    /** 卡面显示比例（宽/高），取自钱包 NfcCardFaceAutoSizeHelper.DEFAULT_CARD_RATIO */
    const val CARD_RATIO = 1.62f

    /** 导出图片的目标宽度（高度按比例自动） */
    const val OUTPUT_WIDTH = 1080

    /** 单张卡面字节上限：再大就超过本机桥单行传输的舒适区间 */
    const val MAX_IMAGE_BYTES = 700 * 1024

    // ---------------------------------------------------------------------

    fun local(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun localImageKey(url: String) = KEY_LOCAL_PREFIX + url

    fun nameKey(url: String) = KEY_NAME_PREFIX + url
    fun typeKey(url: String) = KEY_TYPE_PREFIX + url
    fun balanceKey(url: String) = KEY_BALANCE_PREFIX + url

    /** 卡片显示名（钱包里同步过来的）；没有则返回 null */
    fun getCardName(prefs: SharedPreferences, url: String): String? =
        prefs.getString(nameKey(url), null)?.takeIf { it.isNotBlank() }

    fun setCardName(prefs: SharedPreferences, url: String, name: String?) {
        if (name.isNullOrBlank()) return
        if (prefs.getString(nameKey(url), null) == name) return
        prefs.edit().putString(nameKey(url), name).apply()
    }

    /** 卡片类型 key（见 CardTypes）；未知返回 null，UI 按「其他」展示 */
    fun getCardType(prefs: SharedPreferences, url: String): String? =
        prefs.getString(typeKey(url), null)?.takeIf { it.isNotBlank() }

    fun setCardType(prefs: SharedPreferences, url: String, type: String?) {
        if (type.isNullOrBlank()) return
        if (prefs.getString(typeKey(url), null) == type) return
        prefs.edit().putString(typeKey(url), type).apply()
    }

    /** 余额（单位：分）；没有则返回 null */
    /** 编辑页「自动吸附」开关（全局偏好，默认开） */
    fun isSnapEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_SNAP_ENABLED, true)

    fun setSnapEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SNAP_ENABLED, enabled).apply()
    }

    fun getCardBalance(prefs: SharedPreferences, url: String): Long? =
        prefs.getLong(balanceKey(url), 0L).takeIf { it > 0L }

    fun setCardBalance(prefs: SharedPreferences, url: String, balanceCents: Long?) {
        if (balanceCents == null || balanceCents <= 0L) return
        if (prefs.getLong(balanceKey(url), 0L) == balanceCents) return
        prefs.edit().putLong(balanceKey(url), balanceCents).apply()
    }

    // ---------------------------------------------------------------------
    // 识别到的 URL
    // ---------------------------------------------------------------------

    fun getUrls(prefs: SharedPreferences): List<String> {
        val raw = prefs.getString(KEY_URLS, "").orEmpty()
        if (raw.isEmpty()) return emptyList()
        return raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    /** @return true 表示新增了一条 */
    fun addUrl(prefs: SharedPreferences, url: String): Boolean {
        if (url.isBlank()) return false
        val current = getUrls(prefs).toMutableList()
        if (current.contains(url)) return false
        current.add(url)
        prefs.edit().putString(KEY_URLS, current.joinToString("\n")).apply()
        return true
    }

    fun clearAll(context: Context) {
        val prefs = local(context)
        val ed = prefs.edit()
        for (u in getUrls(prefs)) {
            val name = prefs.getString(localImageKey(u), null)
            if (name != null) File(File(context.filesDir, "images"), name).delete()
            ed.remove(localImageKey(u))
            ed.remove(nameKey(u))
            ed.remove(typeKey(u))
            ed.remove(balanceKey(u))
        }
        ed.remove(KEY_URLS)
        ed.remove(KEY_NEEDS_PUSH)
        ed.remove(KEY_PENDING_REMOVE)
        ed.apply()
    }

    // ---------------------------------------------------------------------
    // 自定义卡面
    // ---------------------------------------------------------------------

    fun getLocalImageName(prefs: SharedPreferences, url: String): String? =
        prefs.getString(localImageKey(url), null)

    fun getLocalImageFile(context: Context, url: String): File? {
        val name = getLocalImageName(local(context), url) ?: return null
        val f = File(File(context.filesDir, "images"), name)
        return if (f.exists()) f else null
    }

    /**
     * 保存裁剪结果并推送到钱包进程。
     *
     * @return true 表示已成功下发，钱包下次渲染卡面时生效
     */
    fun saveImage(context: Context, url: String, bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return false
        val name = fileNameFor(url)
        val dir = File(context.filesDir, "images")
        if (!dir.exists()) dir.mkdirs()
        File(dir, name).writeBytes(bytes)
        local(context).edit().putString(localImageKey(url), name).apply()

        val pushed = BridgeClient.pushImage(url, bytes)
        markNeedsPush(context, !pushed)
        return pushed
    }

    /** 把裁剪好的 Bitmap 编码成 JPEG 保存并下发 */
    fun saveCropped(context: Context, url: String, bitmap: Bitmap): Boolean = try {
        var quality = 88
        var bytes: ByteArray
        while (true) {
            val bos = java.io.ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bos)) return false
            bytes = bos.toByteArray()
            // 太大就降质重压，直到进入本机桥的舒适区间
            if (bytes.size <= MAX_IMAGE_BYTES || quality <= 55) break
            quality -= 8
        }
        if (bytes.size > MAX_IMAGE_BYTES) return false
        saveImage(context, url, bytes)
    } catch (t: Throwable) {
        false
    }

    fun removeImage(context: Context, url: String) {
        val name = getLocalImageName(local(context), url)
        if (name != null) {
            File(File(context.filesDir, "images"), name).delete()
        }
        local(context).edit().remove(localImageKey(url)).apply()

        // 先记下待删除，推送成功后再清掉；钱包进程没起来时下次回到前台会重试
        val pending = getPendingRemovals(context).toMutableSet()
        pending.add(url)
        savePendingRemovals(context, pending)

        if (BridgeClient.removeImage(url)) {
            pending.remove(url)
            savePendingRemovals(context, pending)
        }
    }

    /** 重试此前没推送成功的删除操作 */
    fun flushPendingRemovals(context: Context) {
        val pending = getPendingRemovals(context).toMutableSet()
        if (pending.isEmpty()) return
        val done = mutableListOf<String>()
        for (url in pending) {
            if (BridgeClient.removeImage(url)) done.add(url)
        }
        if (done.isNotEmpty()) {
            pending.removeAll(done.toSet())
            savePendingRemovals(context, pending)
        }
    }

    private fun getPendingRemovals(context: Context): Set<String> =
        local(context).getString(KEY_PENDING_REMOVE, "")
            .orEmpty()
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun savePendingRemovals(context: Context, urls: Set<String>) {
        local(context).edit().putString(KEY_PENDING_REMOVE, urls.joinToString("\n")).apply()
    }

    // ---------------------------------------------------------------------
    // 待重试标记
    // ---------------------------------------------------------------------

    fun markNeedsPush(context: Context, needed: Boolean) {
        local(context).edit().putBoolean(KEY_NEEDS_PUSH, needed).apply()
    }

    fun needsPush(context: Context): Boolean = local(context).getBoolean(KEY_NEEDS_PUSH, false)

    /** 把所有本地卡面重新推一遍（钱包进程重启后 / 上次推送失败时用） */
    fun pushAll(context: Context): Boolean {
        val prefs = local(context)
        var allOk = true
        for (url in getUrls(prefs)) {
            val file = getLocalImageFile(context, url)
            if (file == null) continue
            val ok = try {
                BridgeClient.pushImage(url, file.readBytes())
            } catch (t: Throwable) {
                false
            }
            if (!ok) allOk = false
        }
        markNeedsPush(context, !allOk)
        return allOk
    }

    /** 由 url 生成稳定的文件名（同一条卡片始终对应模块内的同一个文件） */
    private fun fileNameFor(url: String): String =
        "card_" + UUID.nameUUIDFromBytes(url.toByteArray(Charsets.UTF_8)).toString() + ".jpg"

    /**
     * 过滤规则：只保留「像卡面图片」的 http(s) 地址。
     *
     * 钱包里的 CircleNetworkImageView 也用来加载广告图、图标、Lottie 配置（.json）、
     * 动图（.gif）等，不筛掉的话卡片列表会被上百条噪音刷满。
     */
    fun shouldRecord(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        if (path.isEmpty()) return false
        // 广告位
        if (path.contains("advertisement") || path.contains("/ad/")) return false
        val last = path.substringAfterLast('/')
        if (last.isEmpty()) return false
        // 只认图片扩展名（钱包的卡面常见 .png/.jpg．.-q90.webp/.svg）
        val ext = last.substringAfterLast('.', "")
        if (ext !in IMAGE_EXTENSIONS) return false
        // 图标 / logo / 头像
        return !(last.contains("icon") || last.contains("logo") || last.contains("avatar"))
    }

    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "svg")

    /** 列表里显示哪些卡片（历史数据里可能残留旧版记录的大量噪音，这里再筛一次） */
    fun displayableUrls(prefs: SharedPreferences): List<String> =
        getUrls(prefs).filter {
            shouldRecord(it) && !isPlaceholderName(getCardName(prefs, it))
        }

    /**
     * 钱包的卡片列表里除了真卡，还有「添加卡」「去开通」这类占位条目，
     * 它们的卡面是通用素材图，不该出现在自定义列表里。
     */
    fun isPlaceholderName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        return PLACEHOLDER_NAME_PARTS.any { name.contains(it) }
    }

    private val PLACEHOLDER_NAME_PARTS = listOf(
        "添加卡", "添加银行卡", "添加交通卡", "添加门禁卡", "添加车钥匙",
        "去开通", "立即开通", "开通卡片", "查看更多", "查看全部", "更多卡片",
    )
}
