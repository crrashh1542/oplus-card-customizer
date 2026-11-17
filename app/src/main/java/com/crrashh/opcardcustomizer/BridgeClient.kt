package com.crrashh.opcardcustomizer

import android.util.Base64
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 模块 App 侧的本机桥客户端（详见 [BridgeProto]）。
 *
 * 所有方法都是阻塞的，必须在 IO 线程调用；连不上钱包进程里的服务端时返回
 * null / false，由调用方决定是否稍后重试（例如回到前台时再来一次）。
 */
internal object BridgeClient {

    private const val TAG = "OpCardCustomizer"
    private const val CONNECT_TIMEOUT_MS = 500
    private const val READ_TIMEOUT_MS = 5000

    private inline fun <T> withConnection(fallback: T, block: (BufferedReader, PrintWriter) -> T): T {
        for (port in BridgeProto.PORTS) {
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(BridgeProto.HOST, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = READ_TIMEOUT_MS
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val writer = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), false)
                return block(reader, writer)
            } catch (t: Throwable) {
                // 换下一个端口重试
            } finally {
                try {
                    socket?.close()
                } catch (ignored: Throwable) {
                    // ignore
                }
            }
        }
        return fallback
    }

    /** 钱包进程是否在线（hook 已启动桥接服务） */
    fun ping(): Boolean = withConnection(false) { reader, writer ->
        writer.println(BridgeProto.CMD_PING)
        writer.flush()
        reader.readLine() == BridgeProto.PONG
    }

    /** 拉取钱包进程识别到的卡片（地址 + 卡名 + 类型）；失败返回 null */
    fun fetchCards(): List<CardEntry>? = withConnection(null) { reader, writer ->
        writer.println(BridgeProto.CMD_URLS)
        writer.flush()
        val out = mutableListOf<CardEntry>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line == BridgeProto.END) return@withConnection out
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            val url = parts.getOrNull(0).orEmpty()
            val name = parts.getOrNull(1).orEmpty()
            val type = parts.getOrNull(2).orEmpty()
            val balance = parts.getOrNull(3)?.trim()?.toLongOrNull()
            if (url.isNotEmpty()) out.add(CardEntry(url, name, type, balance))
            if (out.size > 5000) break
        }
        null
    }

    data class CardEntry(
        val url: String,
        val name: String,
        val type: String,
        val balanceCents: Long?,
    )

    /** 推送一张自定义卡面（原始 JPEG 字节） */
    fun pushImage(url: String, bytes: ByteArray): Boolean {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return withConnection(false) { reader, writer ->
            writer.println("${BridgeProto.CMD_PUT} $url")
            writer.println(b64)
            writer.flush()
            val reply = reader.readLine()
            val ok = reply == BridgeProto.OK
            if (!ok) Log.w(TAG, "推送卡面失败: $reply")
            ok
        }
    }

    fun removeImage(url: String): Boolean = withConnection(false) { reader, writer ->
        writer.println("${BridgeProto.CMD_DEL} $url")
        writer.flush()
        reader.readLine() == BridgeProto.OK
    }

    fun clear(): Boolean = withConnection(false) { reader, writer ->
        writer.println(BridgeProto.CMD_CLEAR)
        writer.flush()
        reader.readLine() == BridgeProto.OK
    }
}
