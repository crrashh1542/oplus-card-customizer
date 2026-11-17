package com.crrashh.opcardcustomizer

import android.content.Context
import android.util.Base64
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 钱包进程里的本机桥服务端（详见 [BridgeProto]）。
 *
 * 在 hook 完成初始化后启动，监听 127.0.0.1 上的一个固定端口；
 * 模块 App 打开时连上来拉取「识别到的卡片地址」并推送「自定义卡面」。
 */
internal object BridgeServer {

    private const val TAG = "OpCardCustomizer"
    private const val MAIN_PROCESS = "com.finshell.wallet"

    private val started = AtomicBoolean(false)

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    var port: Int = -1
        private set

    fun start(context: Context) {
        // 只在钱包**主进程**起桥：卡面渲染发生在主进程，其它子进程（:temp / :plugin）
        // 各起一个监听反而会抢端口，让推送到子进程的配置对主进程不可见。
        val processName = if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.app.Application.getProcessName()
        } else {
            null
        }
        if (processName != null && processName != MAIN_PROCESS) return
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        Thread({ runServer(app) }, "OpCardBridge").apply {
            isDaemon = true
            start()
        }
    }

    private fun runServer(context: Context) {
        val socket = try {
            bindFirstFreePort()
        } catch (t: Throwable) {
            Log.e(TAG, "桥接服务启动失败: $t")
            started.set(false)
            return
        }
        server = socket
        port = socket.localPort
        Log.i(TAG, "桥接服务已启动 127.0.0.1:$port")

        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (t: Throwable) {
                if (!socket.isClosed) Log.w(TAG, "accept 失败: $t")
                break
            }
            Thread({ handle(context, client) }, "OpCardBridgeConn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun bindFirstFreePort(): ServerSocket {
        val loopback = InetAddress.getByName(BridgeProto.HOST)
        var last: Throwable? = null
        for (p in BridgeProto.PORTS) {
            try {
                return ServerSocket(p, 4, loopback)
            } catch (t: Throwable) {
                last = t
            }
        }
        throw last ?: IllegalStateException("no port available")
    }

    private fun handle(context: Context, client: Socket) {
        client.use { c ->
            c.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(c.getInputStream(), Charsets.UTF_8))
            val writer = PrintWriter(OutputStreamWriter(c.getOutputStream(), Charsets.UTF_8), false)
            try {
                val line = reader.readLine() ?: return
                when {
                    line == BridgeProto.CMD_PING -> writer.println(BridgeProto.PONG)

                    line == BridgeProto.CMD_URLS -> {
                        CardConfig.ensureLoaded(context)
                        for (entry in CardConfig.snapshotEntries()) {
                            writer.println(
                                "${entry.url}\t${entry.name}\t${entry.type}\t" +
                                    (entry.balanceCents?.toString() ?: "")
                            )
                        }
                        writer.println(BridgeProto.END)
                    }

                    line == BridgeProto.CMD_CLEAR -> {
                        CardConfig.ensureLoaded(context)
                        CardConfig.clear(context)
                        writer.println(BridgeProto.OK)
                    }

                    line.startsWith(BridgeProto.CMD_PUT + " ") -> {
                        val url = line.substring(BridgeProto.CMD_PUT.length + 1).trim()
                        val b64 = reader.readLine()
                        if (url.isEmpty() || b64.isNullOrEmpty()) {
                            writer.println("ERR bad request")
                        } else {
                            CardConfig.ensureLoaded(context)
                            val bytes = Base64.decode(b64, Base64.NO_WRAP)
                            writer.println(
                                if (CardConfig.putImage(context, url, bytes)) BridgeProto.OK
                                else "ERR write failed"
                            )
                        }
                    }

                    line.startsWith(BridgeProto.CMD_DEL + " ") -> {
                        val url = line.substring(BridgeProto.CMD_DEL.length + 1).trim()
                        CardConfig.ensureLoaded(context)
                        CardConfig.removeImage(context, url)
                        writer.println(BridgeProto.OK)
                    }

                    else -> writer.println("ERR unknown command")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "处理桥接请求失败: $t")
                try {
                    writer.println("ERR ${t.javaClass.simpleName}")
                } catch (ignored: Throwable) {
                    // ignore
                }
            } finally {
                writer.flush()
            }
        }
    }
}
