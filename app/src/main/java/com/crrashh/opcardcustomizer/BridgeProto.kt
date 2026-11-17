package com.crrashh.opcardcustomizer

/**
 * 模块 ↔ 钱包 的本机桥协议。
 *
 * 为什么不用 ContentProvider / 广播？
 *   Android 11+ 的包可见性会让钱包进程**完全看不见**本模块（实测
 *   `PackageManager.getPackageInfo()` -> NameNotFoundException，
 *   ContentProvider 查询恒为 null，显式广播也投递不到），
 *   这是钱包这类 targetSdk 30+ 应用的标准行为，模块侧无法解除。
 *   LSPosed 的 remote preferences 虽然不受此限制，但需要框架在启动时把
 *   service binder 投递给模块 App，安装/升级模块后必须重启设备才生效。
 *
 *   本机 127.0.0.1 的 TCP 连接不受包可见性影响，双方只要有 INTERNET 权限即可，
 *   且不依赖框架服务的绑定时机，因此作为主通道。
 *
 * 协议：一行命令 + 一行结果，UTF-8。
 *   URLS             -> 逐行返回卡片，格式 `<url>\t<卡名>`，以 [END] 结尾
 *   PUT <url>\n<b64> -> 写入该卡片的自定义卡面（base64 JPEG），返回 OK
 *   DEL <url>        -> 移除该卡片的自定义卡面，返回 OK
 *   CLEAR            -> 清空全部，返回 OK
 *   PING             -> PONG
 */
internal object BridgeProto {

    /** 依次尝试的端口：钱包进程的 hook 会绑定第一个可用端口 */
    val PORTS = intArrayOf(47121, 47122, 47123)

    const val HOST = "127.0.0.1"

    const val CMD_URLS = "URLS"
    const val CMD_PUT = "PUT"
    const val CMD_DEL = "DEL"
    const val CMD_CLEAR = "CLEAR"
    const val CMD_PING = "PING"

    const val END = "END"
    const val OK = "OK"
    const val PONG = "PONG"
}
