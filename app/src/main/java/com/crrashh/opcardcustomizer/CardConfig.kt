package com.crrashh.opcardcustomizer

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 钱包进程内的卡面配置存储。
 *
 * 数据来自两处：
 *  - 数据层 hook（`NfcCard#getCardImg` 等）：拿到**全部本地卡片**的卡面地址和卡名，
 *    不需要逐张打开卡片详情页；
 *  - 视图层 hook（卡面控件）：补录某些只在渲染时才知道的地址。
 *
 * 模块 App 通过本机桥拉取这些信息，推过来的自定义卡面也存在这里。
 * 全部落在**钱包自己的**数据目录：
 *
 * ```
 * /data/data/com.finshell.wallet/files/
 * ├── opcard_config.json            # { "urls": [...], "names": { url: 卡名 }, "images": { url: 文件名 } }
 * └── images/card_<md5>.jpg         # 裁剪好的卡面
 * ```
 *
 * 落盘在钱包目录有两个好处：
 *  1. 钱包进程能直接读，Glide 也能用 `file://` 加载；
 *  2. 钱包进程重启后配置仍在，不必要求模块 App 同时在前台。
 */
internal object CardConfig {

    private const val TAG = "OpCardCustomizer"
    private const val INDEX_NAME = "opcard_config.json"
    private const val IMAGE_DIR = "images"
    private const val MAIN_PROCESS = "com.finshell.wallet"

    /**
     * 只有钱包**主进程**可以写配置。
     *
     * 卡面渲染在主进程，而 `:temp` / `:plugin` 这些子进程里 hook 也会被触发；
     * 如果允许它们写，子进程会拿自己**过时的内存快照**把主进程刚写好的数据覆盖掉
     * （实测会把 7 张卡缩成 1 张）。
     */
    private val mainProcess: Boolean by lazy {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                android.app.Application.getProcessName() == MAIN_PROCESS
            } else {
                true
            }
        } catch (t: Throwable) {
            true
        }
    }

    private val lock = Any()
    private var loadedFor: File? = null
    private var loadedStamp: Long = -1L

    /** url -> 图片文件名 */
    private val images = LinkedHashMap<String, String>()

    /** url -> 卡片显示名（可能为空） */
    private val names = LinkedHashMap<String, String>()

    /** url -> 卡片类型 key（见 CardTypes） */
    private val types = LinkedHashMap<String, String>()

    /** url -> 余额（单位：分）；交通卡才有意义 */
    private val balances = LinkedHashMap<String, Long>()

    /** 识别到的卡片图地址（按首次出现的顺序） */
    private val urls = LinkedHashSet<String>()

    /** 每次配置变化自增，供 hook 侧的替换结果缓存失效 */
    @Volatile
    var version: Long = 0L
        private set

    fun ensureLoaded(context: Context) {
        val root = context.filesDir ?: return
        val index = File(root, INDEX_NAME)
        // 其它进程也可能写这个文件（本机桥、子进程），时间戳变了就重新加载
        val stamp = index.lastModified()
        if (loadedFor == root && stamp == loadedStamp) return
        synchronized(lock) {
            if (loadedFor == root && stamp == loadedStamp) return
            images.clear()
            names.clear()
            urls.clear()
            loadFromFile(index)
            loadedFor = root
            loadedStamp = stamp
        }
    }

    private fun loadFromFile(f: File) {
        if (!f.exists()) return
        try {
            val json = JSONObject(f.readText())
            json.optJSONArray("urls")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotEmpty() }?.let { urls.add(it) }
                }
            }
            json.optJSONObject("names")?.let { obj ->
                for (key in obj.keys()) {
                    val name = obj.optString(key)
                    if (key.isNotEmpty() && name.isNotEmpty()) names[key] = name
                }
            }
            json.optJSONObject("types")?.let { obj ->
                for (key in obj.keys()) {
                    val type = obj.optString(key)
                    if (key.isNotEmpty() && type.isNotEmpty()) types[key] = type
                }
            }
            json.optJSONObject("balances")?.let { obj ->
                for (key in obj.keys()) {
                    val cents = obj.optLong(key, 0L)
                    if (key.isNotEmpty() && cents > 0L) balances[key] = cents
                }
            }
            json.optJSONObject("images")?.let { obj ->
                for (key in obj.keys()) {
                    val name = obj.optString(key)
                    if (key.isNotEmpty() && name.isNotEmpty()) images[key] = name
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "读取配置失败: $t")
        }
    }

    private fun save(context: Context) {
        try {
            val json = JSONObject()
            json.put("urls", JSONArray(urls.toList()))
            val nameObj = JSONObject()
            for ((k, v) in names) nameObj.put(k, v)
            json.put("names", nameObj)
            val typeObj = JSONObject()
            for ((k, v) in types) typeObj.put(k, v)
            json.put("types", typeObj)
            val balanceObj = JSONObject()
            for ((k, v) in balances) balanceObj.put(k, v)
            json.put("balances", balanceObj)
            val imgObj = JSONObject()
            for ((k, v) in images) imgObj.put(k, v)
            json.put("images", imgObj)
            val target = File(context.filesDir, INDEX_NAME)
            // 先写临时文件再改名，避免写到一半被中断时把配置写坏
            val tmp = File(context.filesDir, "$INDEX_NAME.tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(target)) {
                target.writeText(json.toString())
                tmp.delete()
            }
            // 自己写的不需要再重读
            loadedStamp = target.lastModified()
        } catch (t: Throwable) {
            Log.e(TAG, "保存配置失败: $t")
        }
    }

    fun imageDir(context: Context): File {
        val dir = File(context.filesDir, IMAGE_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** 卡片对应的本地卡面文件；没有自定义时返回 null */
    fun imageFile(context: Context, url: String): File? {
        ensureLoaded(context)
        val name = synchronized(lock) { images[url] } ?: return null
        val f = File(File(context.filesDir, IMAGE_DIR), name)
        return if (f.exists() && f.length() > 0) f else null
    }

    /** 一张卡片的完整信息 */
    data class Entry(val url: String, val name: String, val type: String, val balanceCents: Long?)

    /** 全部识别到的卡片：地址 + 卡名 + 类型（后两者可能为空） */
    fun snapshotEntries(): List<Entry> = synchronized(lock) {
        urls.map { Entry(it, names[it] ?: "", types[it] ?: "", balances[it]?.takeIf { b -> b > 0L }) }
    }

    /**
     * 记录一张卡片；重复地址不会重复登记，但会补全卡名与类型。
     *
     * @return true 表示新增或信息有变化
     */
    fun record(
        context: Context,
        url: String,
        name: String?,
        type: String?,
        balanceCents: Long? = null,
    ): Boolean {
        // 子进程只读不写：否则会用过期快照覆盖主进程的数据
        if (!mainProcess) return false
        // 必须先 load：否则 save() 会用空 map 覆盖掉已有的卡面/卡名
        ensureLoaded(context)
        val cleanName = name?.replace('\t', ' ')?.replace('\n', ' ')?.trim().orEmpty()
        val cleanType = type?.trim().orEmpty()
        val added = synchronized(lock) {
            var changed = urls.add(url)
            if (cleanName.isNotEmpty() && names[url] != cleanName) {
                names[url] = cleanName
                changed = true
            }
            if (cleanType.isNotEmpty() && types[url] != cleanType) {
                types[url] = cleanType
                changed = true
            }
            if (balanceCents != null && balanceCents > 0L && balances[url] != balanceCents) {
                balances[url] = balanceCents
                changed = true
            }
            if (changed) save(context)
            urls.contains(url) && changed
        }
        if (added) Log.i(TAG, "记录卡片: url=$url name=$cleanName type=$cleanType balance=$balanceCents")
        return added
    }

    /** 写入自定义卡面（base64 JPEG） */
    fun putImage(context: Context, url: String, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        ensureLoaded(context)
        return try {
            val name = "card_" + md5Hex(bytes) + ".jpg"
            File(imageDir(context), name).writeBytes(bytes)
            var replaced: String? = null
            synchronized(lock) {
                // 换图时把旧文件删掉，避免钱包目录里堆垃圾
                replaced = images.put(url, name)
                val old = replaced
                if (old != null && old != name) {
                    val removed = File(imageDir(context), old).delete()
                    Log.i(TAG, "删除旧卡面文件: $old -> $removed")
                }
                urls.add(url)
                save(context)
                version++
            }
            Log.i(
                TAG,
                "已写入卡面: $url -> $name (${bytes.size} B) 旧文件=${replaced} 映射数=${images.size}",
            )
            true
        } catch (t: Throwable) {
            Log.e(TAG, "写入卡面失败: $t")
            false
        }
    }

    fun removeImage(context: Context, url: String) {
        ensureLoaded(context)
        synchronized(lock) {
            images.remove(url)?.let { name ->
                File(File(context.filesDir, IMAGE_DIR), name).delete()
            }
            save(context)
            version++
        }
        Log.i(TAG, "已移除卡面: $url")
    }

    fun clear(context: Context) {
        ensureLoaded(context)
        synchronized(lock) {
            for (name in images.values) {
                File(File(context.filesDir, IMAGE_DIR), name).delete()
            }
            images.clear()
            urls.clear()
            names.clear()
            types.clear()
            balances.clear()
            save(context)
            version++
        }
        Log.i(TAG, "已清空全部卡面")
    }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
