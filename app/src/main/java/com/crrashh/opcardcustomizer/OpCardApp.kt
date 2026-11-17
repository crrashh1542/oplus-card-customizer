package com.crrashh.opcardcustomizer

import android.app.Application
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.jvm.Volatile

/**
 * 注册 LibXposed 服务监听。
 *
 * LSPosed 环境就绪后会把 service 绑定给模块 App（[onServiceBind]），卸载 / 停用时回调
 * [onServiceDied]。模块 App 自己不在 hook 作用域里，所以这是判断「LSPosed 环境是否就绪」
 * 最直接的时机——不用等钱包进程被注入完成。
 *
 * 注意：这代表 LibXposed 服务已连接（模块已启用），不代表已经注入到钱包进程。
 */
class OpCardApp : Application(), XposedServiceHelper.OnServiceListener {

    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) {
        xposedService = service
        notifyServiceStateChanged(service)
    }

    override fun onServiceDied(service: XposedService) {
        xposedService = null
        notifyServiceStateChanged(null)
    }

    private fun notifyServiceStateChanged(service: XposedService?) {
        // 回调里可能有人移除监听，所以先确认还在集合里再回调
        for (listener in serviceStateListeners) {
            if (serviceStateListeners.contains(listener)) {
                listener.onServiceStateChanged(service)
            }
        }
    }

    interface ServiceStateListener {
        fun onServiceStateChanged(service: XposedService?)
    }

    companion object {
        @Volatile
        var xposedService: XposedService? = null
            private set

        private val serviceStateListeners = CopyOnWriteArraySet<ServiceStateListener>()

        fun addServiceStateListener(listener: ServiceStateListener, notifyImmediately: Boolean) {
            serviceStateListeners.add(listener)
            if (notifyImmediately) {
                listener.onServiceStateChanged(xposedService)
            }
        }

        fun removeServiceStateListener(listener: ServiceStateListener) {
            serviceStateListeners.remove(listener)
        }
    }
}
