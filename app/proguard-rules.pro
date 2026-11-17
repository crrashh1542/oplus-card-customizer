# ---------------------------------------------------------------------------
# LSPosed 模块入口：必须保留，否则框架无法加载模块
# ---------------------------------------------------------------------------
-keep class com.crrashh.opcardcustomizer.Hook { *; }
-keep class com.crrashh.opcardcustomizer.Hook$* { *; }

# libxposed API 通过反射/框架约定访问目标类
-keep class io.github.libxposed.** { *; }
-dontwarn io.github.libxposed.**

# ---------------------------------------------------------------------------
# DexKit：native 桥 + 查询 DSL
# ---------------------------------------------------------------------------
-keep class org.luckypray.dexkit.** { *; }
-dontwarn org.luckypray.dexkit.**
-keepclasseswithmembernames class * {
    native <methods>;
}

# ---------------------------------------------------------------------------
# RemotePreferences：跨进程 SharedPreferences 桥
# ---------------------------------------------------------------------------
-keep class com.crossbowffs.remotepreferences.** { *; }
-dontwarn com.crossbowffs.remotepreferences.**

# ---------------------------------------------------------------------------
# 目标应用（钱包）被 hook 的类/方法：R8 不应改写它们的签名
# ---------------------------------------------------------------------------
-keep class com.finshell.finui.widget.imageview.CircleNetworkImageView { *; }

# ---------------------------------------------------------------------------
# 通用
# ---------------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn androidx.compose.**
