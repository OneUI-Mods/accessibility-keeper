package net.ryuya_dev.accessibilitykeeper

import android.content.ComponentName
import android.util.Log
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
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
    private val hotReloadGate = HotReloadGate { error ->
        Log.w(KeeperHooks.TAG, "ホットリロード退避処理で例外が発生しました", error)
    }
    private val pendingOldHooks = PendingOldHooks { error ->
        Log.w(KeeperHooks.TAG, "旧世代フックの解除に失敗しました", error)
    }
    private var hooks: KeeperHooks? = null
    @Volatile private var loader: ClassLoader? = null

    init {
        // フックが未登録でも、退避時には旧フック、保護タイマー、報告先の順に停止する。
        hotReloadGate.addRetireAction { DexFeatureCache.shutdown() }
        hotReloadGate.addRetireAction { crashGuard.shutdown() }
        hotReloadGate.addRetireAction { pendingOldHooks.unhookAll() }
    }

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
        var installed: KeeperHooks? = null
        var retireHandle: CancelHandle? = null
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
            installed = KeeperHooks(this, classLoader, resolvedSettings, waiting, hotReloadGate)
            if (manager != null && !installed.isManager(manager)) {
                Log.w(KeeperHooks.TAG, "退避されたユーザー補助マネージャーの型が不正です")
                installed.close()
                crashGuard.markHealthy()
                return
            }
            installed.install()
            installed.resume(manager)
            hooks = installed
            retireHandle = hotReloadGate.addRetireAction { installed.close() }
            crashGuard.scheduleHealthy()
            Log.i(KeeperHooks.TAG, "READY build=${BuildConfig.VERSION_CODE}")
            if (isHotReload) {
                Log.i(
                    KeeperHooks.TAG,
                    "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${android.os.Process.myPid()}",
                )
            }
        } catch (error: Throwable) {
            retireHandle?.cancel()
            installed?.close()
            hooks = null
            if (error is ReflectiveOperationException) crashGuard.markHealthy()
            Log.e(KeeperHooks.TAG, "UNSUPPORTED", error)
        } finally {
            // 抑止時や失敗時も含め、初期化が終わってから退避を受け付ける。
            loader = classLoader
        }
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val classLoader = loader ?: return false
        return try {
            hotReloadGate.tryRetire {
                val current = hooks
                val savedWaiting =
                    current?.waiting ?: Collections.synchronizedSet(HashSet<ComponentName>())
                param.setSavedInstanceState(
                    arrayOf(classLoader, savedWaiting, current?.managerInstance),
                )
                hooks = null
            }
        } catch (error: Throwable) {
            Log.w(KeeperHooks.TAG, "ホットリロード用の状態を保存できませんでした", error)
            false
        }
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        pendingOldHooks.track(param.oldHookHandles)
        pendingOldHooks.unhookAfter {
            try {
                val state = param.savedInstanceState as? Array<*>
                val classLoader = state?.getOrNull(0) as? ClassLoader
                val savedWaiting = state?.getOrNull(1) as? Set<*>
                if (
                    state == null || state.size != 3 || classLoader == null || savedWaiting == null
                ) {
                    Log.w(KeeperHooks.TAG, "ホットリロードの退避状態の型または要素数が不正です")
                    return
                }
                val waiting = Collections.synchronizedSet(HashSet<ComponentName>())
                synchronized(savedWaiting) {
                    for (component in savedWaiting) {
                        if (component !is ComponentName) {
                            Log.w(KeeperHooks.TAG, "退避された待機サービスの型が不正です")
                            return
                        }
                        waiting.add(component)
                    }
                }
                start(classLoader, waiting, state[2], isHotReload = true)
            } catch (error: Throwable) {
                Log.w(KeeperHooks.TAG, "ホットリロードの退避状態を復元できませんでした", error)
            }
        }
    }
}
