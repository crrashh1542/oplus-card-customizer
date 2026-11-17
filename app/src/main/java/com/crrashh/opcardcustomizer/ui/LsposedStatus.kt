package com.crrashh.opcardcustomizer.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import com.crrashh.opcardcustomizer.BridgeClient
import io.github.libxposed.service.XposedService

/**
 * 首页状态卡片的检测结果。
 *
 * @param activated LibXposed 服务是否已连接（= LSPosed 环境就绪、模块已启用）
 * @param framework LSPosed 框架信息，例如「LSPosed 1.9.2（API 102）」；拿不到为 null
 * @param walletVersion 钱包版本，例如「5.52.0 (552004)」；未安装为 null
 * @param moduleRunning 模块是否已注入正在运行的钱包进程（能连上本机桥）
 */
data class LsposedStatus(
    val activated: Boolean,
    val framework: String?,
    val walletVersion: String?,
    val moduleRunning: Boolean,
)

/**
 * 检测 LSPosed 环境。
 *
 * 主要依据是 [XposedService] 是否已连接（由 [com.crrashh.opcardcustomizer.OpCardApp]
 * 在进程启动时注册监听），它比「等钱包进程被注入」更早、更直接。
 * 钱包进程是否在线用本机桥探针单独判断，作为卡片上的补充信息。
 *
 * 注意这是阻塞调用（Socket），必须放在 IO 线程。
 */
object LsposedStatusDetector {

    private const val WALLET_PACKAGE = "com.finshell.wallet"

    fun detect(context: Context, service: XposedService?): LsposedStatus = LsposedStatus(
        activated = service != null,
        framework = service?.frameworkInfo(),
        walletVersion = packageVersion(context.packageManager, WALLET_PACKAGE),
        moduleRunning = moduleRunning(),
    )

    /** 「LSPosed 1.9.2（API 102）」 */
    private fun XposedService.frameworkInfo(): String? {
        val base = listOfNotNull(
            frameworkName.takeIf { it.isNotBlank() },
            frameworkVersion.takeIf { it.isNotBlank() },
        ).joinToString(" ").takeIf { it.isNotEmpty() } ?: return null
        return "$base（API $apiVersion）"
    }

    private fun moduleRunning(): Boolean = try {
        BridgeClient.ping()
    } catch (t: Throwable) {
        false
    }

    /** 已安装则返回「版本名 (versionCode)」，未安装返回 null */
    private fun packageVersion(pm: PackageManager, pkg: String): String? = try {
        val info = pm.getPackageInfo(pkg, 0)
        val code = PackageInfoCompat.getLongVersionCode(info)
        val name = info.versionName
        if (name.isNullOrBlank()) code.toString() else "$name ($code)"
    } catch (t: Throwable) {
        null
    }
}
