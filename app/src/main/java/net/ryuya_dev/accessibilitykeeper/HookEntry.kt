package net.ryuya_dev.accessibilitykeeper

import android.content.ComponentName
import android.os.Bundle
import android.util.Log
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

/** system_server にのみロードされる Xposed エントリーポイント。 */
class HookEntry : XposedModule() {
    private val crashGuard =
        SystemServerCrashGuard(onStateReported = DexFeatureCache::reportCrashGuardAsync)
    private val hotReloadGate = HotReloadGate { error ->
        Log.w(KeeperHooks.TAG, "ホットリロード退避処理で例外が発生しました", error)
    }
    private val pendingOldHooks = PendingOldHooks { error ->
        Log.w(KeeperHooks.TAG, "旧世代フックの解除に失敗しました", error)
    }
    private var hooks: KeeperHooks? = null
    private var inheritedState: Array<*>? = null
    @Volatile private var savedState: Array<*>? = null
    @Volatile private var loader: ClassLoader? = null

    init {
        // 先にすべての停止を要求し、ゲートの書き込みロックが外れた後で終了を確認する。
        hotReloadGate.addRetireAction { DexFeatureCache.shutdown() }
        hotReloadGate.addRetireAction { crashGuard.shutdown() }
        hotReloadGate.addRetireAction { pendingOldHooks.unhookAll() }
        hotReloadGate.addRetireAction { hooks?.close() }
        hotReloadGate.addRequiredRetireAction {
            val deadline = RetirementDeadline()
            val stopped =
                hooks?.awaitRetire(deadline) != false &&
                    crashGuard.awaitRetire(deadline) &&
                    DexFeatureCache.awaitRetire(deadline)
            if (stopped) hooks = null else Log.w(KeeperHooks.TAG, "旧世代のワーカー終了を確認できませんでした")
            stopped
        }
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        start(param.classLoader, null)
    }

    private fun start(classLoader: ClassLoader, previous: Array<*>?) {
        inheritedState = previous
        try {
            val settings = runCatching { getRemotePreferences(KeeperHooks.GROUP) }.getOrNull()
            val attempt =
                crashGuard.beginAttempt(
                    resetEpoch = SystemServerCrashGuard.readResetEpoch(settings),
                    isHotReload = previous != null,
                )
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
            val installed = KeeperHooks(this, classLoader, resolvedSettings, hotReloadGate)
            hooks = installed
            val manager = previous?.get(2)
            require(manager == null || installed.isManager(manager)) { "退避されたユーザー補助マネージャーの型が不正です" }
            installed.install()
            if (previous != null) installed.resume(manager, previous[1])
            inheritedState = null
            crashGuard.reportInstallation(installed = true)
            crashGuard.scheduleHealthy()
            Log.i(KeeperHooks.TAG, "READY build=${BuildConfig.VERSION_CODE}")
            if (previous != null) {
                Log.i(
                    KeeperHooks.TAG,
                    "ONEUI_MODS_HOT_RELOAD package=${BuildConfig.APPLICATION_ID} version=${BuildConfig.VERSION_CODE} pid=${android.os.Process.myPid()}",
                )
            }
        } catch (error: Throwable) {
            hooks?.close()
            crashGuard.reportInstallation(installed = false)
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
            // 終了待ちの再試行では保存処理が再実行されないので、同じ状態を新しい引数へ渡す。
            if (hotReloadGate.isRetired) savedState?.let { param.setSavedInstanceState(it) }
            hotReloadGate.tryRetire {
                val current = hooks
                val state =
                    inheritedState
                        ?: arrayOf(
                            classLoader,
                            waitingBundle(current?.savedWaiting().orEmpty()),
                            current?.managerInstance,
                        )
                param.setSavedInstanceState(state)
                savedState = state
            }
        } catch (error: Throwable) {
            Log.w(KeeperHooks.TAG, "ホットリロード用の状態を保存できませんでした", error)
            false
        }
    }

    /** クラスローダーをまたぐ待機情報には Android 標準型だけを使用する。 */
    private fun waitingBundle(waiting: Map<Int, Set<ComponentName>>): Bundle =
        Bundle().apply {
            for ((user, names) in waiting) putParcelableArrayList(user.toString(), ArrayList(names))
        }

    override fun onHotReloaded(param: HotReloadedParam) {
        if (!param.isSystemServer) return
        pendingOldHooks.track(param.oldHookHandles)
        pendingOldHooks.unhookAfter {
            try {
                val state = param.savedInstanceState as? Array<*>
                val classLoader = state?.getOrNull(0) as? ClassLoader
                require(state != null && state.size == 3 && classLoader != null) {
                    "ホットリロードの退避状態の型または要素数が不正です"
                }
                start(classLoader, state)
            } catch (error: Throwable) {
                crashGuard.reportInstallation(installed = false)
                Log.w(KeeperHooks.TAG, "ホットリロードの退避状態を復元できませんでした", error)
            }
        }
    }
}
