package net.ryuya_dev.accessibilitykeeper

import android.content.ComponentName
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.util.Collections

/** system_server にのみロードされる Xposed エントリーポイント。 */
class HookEntry : XposedModule() {
    private val crashGuard =
        SystemServerCrashGuard(
            onStateReported = { state -> DexFeatureCache.reportCrashGuardAsync(state) },
        )
    private var hooks: KeeperHooks? = null
    private var loader: ClassLoader? = null

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        start(
            classLoader = param.classLoader,
            waiting = Collections.synchronizedSet(HashSet()),
            manager = null,
            isHotReload = false,
        )
    }

    private fun start(
        classLoader: ClassLoader,
        waiting: MutableSet<ComponentName>,
        manager: Any?,
        isHotReload: Boolean,
    ) {
        loader = classLoader
        var installed: KeeperHooks? = null
        try {
            val settings = runCatching { getRemotePreferences(KeeperHooks.GROUP) }.getOrNull()
            val resetEpoch = SystemServerCrashGuard.readResetEpoch(settings)
            val attempt =
                crashGuard.beginAttempt(resetEpoch = resetEpoch, isHotReload = isHotReload)
            if (!attempt.allowed) {
                Log.w(
                    KeeperHooks.TAG,
                    "CRASH_GUARD_SUPPRESSED hooks skipped failures=${attempt.state.failures}",
                )
                return
            }

            DexFeatureCache.configureRemote(
                runCatching { getRemotePreferences(DexFeatureCache.REMOTE_GROUP) }.getOrNull(),
            )
            val resolvedSettings = settings ?: getRemotePreferences(KeeperHooks.GROUP)
            installed = KeeperHooks(this, classLoader, resolvedSettings, waiting)
            installed.install()
            installed.resume(manager)
            hooks = installed
            crashGuard.scheduleHealthy()
            Log.i(KeeperHooks.TAG, "READY build=${BuildConfig.VERSION_CODE}")
        } catch (error: ReflectiveOperationException) {
            installed?.close()
            crashGuard.markHealthy()
            Log.e(KeeperHooks.TAG, "UNSUPPORTED", error)
        } catch (error: RuntimeException) {
            installed?.close()
            Log.e(KeeperHooks.TAG, "UNSUPPORTED", error)
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        crashGuard.cancelScheduledHealthy()
        val classLoader = loader ?: return false
        val current = hooks
        val savedWaiting = current?.waiting ?: Collections.synchronizedSet(HashSet<ComponentName>())
        param.setSavedInstanceState(arrayOf(classLoader, savedWaiting, current?.managerInstance))
        current?.close()
        hooks = null
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        crashGuard.cancelScheduledHealthy()
        val state = param.savedInstanceState as Array<*>
        @Suppress("UNCHECKED_CAST")
        start(
            classLoader = state[0] as ClassLoader,
            waiting = state[1] as MutableSet<ComponentName>,
            manager = state[2],
            isHotReload = true,
        )
        param.oldHookHandles.forEach { runCatching { it.unhook() } }
        Log.i(
            KeeperHooks.TAG,
            "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${android.os.Process.myPid()}",
        )
    }
}
