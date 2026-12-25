package net.ryuya_dev.accessibilitykeeper

import android.app.Application
import android.content.SharedPreferences
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

/** フレームワークの Binder を受け取り、リモート設定を system_server と共有する。 */
class ModuleApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val options =
            DynamicColorsOptions.Builder()
                .setPrecondition { _, _ -> isMaterialYouEnabled(this) }
                .build()
        DynamicColors.applyToActivitiesIfAvailable(this, options)
        XposedServiceHelper.registerListener(
            object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    current = service
                    Thread({ DexKitProvider.warmupAll(this@ModuleApplication) }, "DexKitWarmup")
                        .start()
                    listeners.forEach { it() }
                }

                override fun onServiceDied(service: XposedService) {
                    if (current === service) current = null
                    listeners.forEach { it() }
                }
            },
        )
    }

    companion object {
        @Volatile private var current: XposedService? = null
        val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

        val isConnected: Boolean
            get() = current != null

        val settings: SharedPreferences?
            get() = current?.let {
                runCatching { it.getRemotePreferences(KeeperHooks.GROUP) }.getOrNull()
            }

        val dexCache: SharedPreferences?
            get() = current?.let {
                runCatching { it.getRemotePreferences(DexFeatureCache.REMOTE_GROUP) }.getOrNull()
            }
    }
}
