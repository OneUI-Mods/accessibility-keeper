package net.ryuya_dev.accessibilitykeeper

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.InlineDeoptimizer
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal data class PackageUnstoppedFilterSpec(val action: String, val dataScheme: String?)

/**
 * system_server 専用フック実装。
 *
 * アプリの強制終了時に通常は削除されるユーザー補助サービスの有効設定とショートカットを維持する。 すべてのフックへ ExceptionMode.PROTECTIVE
 * を設定し、コールバック内部の例外も捕捉して system_server のクラッシュを防止する。
 */
internal class KeeperHooks(
    private val framework: XposedInterface,
    loader: ClassLoader,
    private val settings: SharedPreferences,
    /** 再起動・ホットリロードを跨いでアプリの次回起動を待機するサービス一覧。 */
    val waiting: MutableSet<ComponentName>,
    private val hotReloadGate: HotReloadGate,
) {
    private val forceStopBindings = AccessibilityDexResolvers.resolveForceStop()
    private val binderDiedBindings = AccessibilityDexResolvers.resolveBinderDied()
    private val manager =
        loader.loadClass(
            forceStopBindings?.managerClass
                ?: "com.android.server.accessibility.AccessibilityManagerService",
        )
    private val userState =
        loader.loadClass(
            forceStopBindings?.userStateClass
                ?: "com.android.server.accessibility.AccessibilityUserState",
        )
    private val connection =
        loader.loadClass(
            binderDiedBindings?.abstractConnectionClass
                ?: "com.android.server.accessibility.AbstractAccessibilityServiceConnection",
        )
    private val serviceConnection =
        loader.loadClass(
            binderDiedBindings?.serviceConnectionClass
                ?: "com.android.server.accessibility.AccessibilityServiceConnection",
        )
    private val forceStopped =
        manager.method(
            "onPackagesForceStoppedLocked",
            Boolean::class.javaPrimitiveType!!,
            Array<String>::class.java,
            userState,
        )
    private val binderDied = serviceConnection.method("binderDied", Void.TYPE)
    private val getLock = manager.method("getLock", Any::class.java)
    private val currentUserState = manager.method("getCurrentUserState", userState)
    private val userStateChanged =
        try {
            manager.method("onUserStateChangedLocked", Void.TYPE, userState)
        } catch (_: NoSuchMethodException) {
            manager.method(
                "onUserStateChangedLocked",
                Void.TYPE,
                userState,
                Boolean::class.javaPrimitiveType!!,
            )
        }
    private val enabled = userState.field("mEnabledServices", Set::class.java)
    private val binding = userState.field("mBindingServices", Set::class.java)
    private val crashed = userState.field("mCrashedServices", Set::class.java)
    private val userId = userState.field("mUserId", Int::class.javaPrimitiveType!!)
    private val component = connection.field("mComponentName", ComponentName::class.java)
    private val system =
        connection.getDeclaredField("mSystemSupport").apply {
            val declared = type
            val validType =
                declared == manager ||
                    (declared.name == connection.name + "\$SystemSupport" &&
                        declared.isInterface &&
                        declared.isAssignableFrom(manager))
            check(validType && !Modifier.isStatic(modifiers)) {
                "Incompatible accessibility field: $this"
            }
            isAccessible = true
        }
    private val context = manager.field("mContext", Context::class.java)
    private val transaction = HookTransaction { error ->
        Log.w(TAG, "フックの解除に失敗しました", error)
    }
    // 待機が空になったときはフックを維持したまま受信だけを停止する。
    private val receiverTransaction = HookTransaction { error ->
        Log.w(TAG, "停止解除の受信処理を終了できませんでした", error)
    }
    @Volatile private var closed = false
    @Volatile private var owner = WeakReference<Any>(null)
    @Volatile private var receivers = emptyList<BroadcastReceiver>()

    private fun Class<*>.field(name: String, type: Class<*>): Field =
        getDeclaredField(name).apply {
            check(this.type == type && !Modifier.isStatic(modifiers)) {
                "Incompatible accessibility field: $this"
            }
            isAccessible = true
        }

    private fun Class<*>.method(name: String, result: Class<*>, vararg args: Class<*>): Method =
        getDeclaredMethod(name, *args).apply {
            check(returnType == result && !Modifier.isStatic(modifiers)) {
                "Incompatible accessibility method: $this"
            }
            isAccessible = true
        }

    private fun notifyUserStateChanged(service: Any, state: Any) {
        if (userStateChanged.parameterCount == 1) {
            userStateChanged.invoke(service, state)
        } else {
            // One UI 7 / 8 では通常状態変更に 2 引数オーバーロードが使用される
            userStateChanged.invoke(service, state, false)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun set(field: Field, state: Any) = field.get(state) as MutableSet<ComponentName>

    private val reconnect: Boolean
        get() = runCatching { settings.getBoolean(KEY_RECONNECT, false) }.getOrDefault(false)

    private val active: Boolean
        get() = runCatching { settings.getBoolean(KEY_ENABLED, true) }.getOrDefault(true)

    fun install() {
        hotReloadGate.track()
        try {
            transaction.addCleanup { stopListening() }
            transaction.addHook(
                framework.hook(forceStopped).setExceptionMode(ExceptionMode.PROTECTIVE).intercept {
                    chain ->
                    hotReloadGate.invoke(chain) { onForceStopped(chain) }
                },
            )
            transaction.addHook(
                framework.hook(binderDied).setExceptionMode(ExceptionMode.PROTECTIVE).intercept {
                    chain ->
                    hotReloadGate.invoke(chain) { onBinderDied(chain) }
                },
            )
            runCatching { deoptimizeCallers() }
                .onFailure { error -> Log.w(TAG, "フック対象クラスの最適化解除に失敗しました", error) }
            transaction.commit()
        } catch (error: Throwable) {
            closed = true
            transaction.rollback()
            throw error
        }
    }

    /** パッケージ監視側がユーザー補助ロックを保持している間に呼び出される。 */
    private fun onForceStopped(chain: XposedInterface.Chain): Any? {
        val packages = chain.getArg(0) as? Array<*> ?: return chain.proceed()
        val state = chain.getArg(1) ?: return chain.proceed()
        val service = chain.thisObject ?: return chain.proceed()
        if (closed || !active || packages.isEmpty()) return chain.proceed()
        var proceededPartially = false
        return try {
            val stopped = packages.filterIsInstance<String>().toHashSet()
            val excluded = ExcludedAppsStore.readExcluded(settings)
            val kept =
                set(enabled, state).filter {
                    it.packageName in stopped && it.packageName !in excluded
                }
            if (kept.isEmpty()) return chain.proceed()
            val keptPackages = kept.mapTo(HashSet()) { it.packageName }
            val others = stopped.filter { it !in keptPackages }.toTypedArray()
            val reconnectNow = reconnect
            // 停止状態の照会中に起動したアプリも拾えるよう、照会より先に受信を開始する。
            if (!reconnectNow) listen(service)
            if (others.isNotEmpty()) {
                proceededPartially = true
                chain.proceed(arrayOf(others, state))
            }
            val pm = (context.get(service) as Context).packageManager
            val (resume, wait) =
                kept.partition {
                    reconnectNow ||
                        runCatching { !pm.isPackageStopped(it.packageName) }.getOrDefault(false)
                }
            set(binding, state).removeAll(kept.toSet())
            markRecent(resume)
            val resumed = resume.toSet()
            set(crashed, state).removeAll(resumed)
            waiting.removeAll(resumed)
            set(crashed, state).addAll(wait)
            waiting.addAll(wait)
            Log.i(
                TAG,
                "KEPT ${kept.joinToString { it.flattenToShortString() }} reconnect=$reconnectNow waiting=${wait.size}",
            )
            true
        } catch (error: Throwable) {
            Log.e(TAG, "onPackagesForceStoppedLocked フック処理で例外が発生しました", error)
            if (proceededPartially) true else chain.proceed()
        } finally {
            stopListeningIfIdle()
        }
    }

    private fun onBinderDied(chain: XposedInterface.Chain): Any? {
        val result = chain.proceed()
        // 強制終了直後に復帰させたサービスが binderDied でクラッシュ扱いになるのを防ぐ。
        runCatching {
            if (closed || !active) return@runCatching
            val name = component.get(chain.thisObject) as? ComponentName ?: return@runCatching
            val service = system.get(chain.thisObject) ?: return@runCatching
            if (!isManager(service) || !recentlyKept(name)) return@runCatching
            synchronized(getLock.invoke(service)!!) {
                val state = currentUserState.invoke(service)!!
                if (set(enabled, state).contains(name) && set(crashed, state).remove(name)) {
                    notifyUserStateChanged(service, state)
                }
            }
        }
            .onFailure { error -> Log.e(TAG, "binderDied フック処理で例外が発生しました", error) }
        return result
    }

    fun isManager(instance: Any): Boolean = manager.isInstance(instance)

    /** system_server ではリフレクションだけでフック対象とその呼び出し元を列挙する。 */
    private fun deoptimizeCallers() {
        val monitors = runCatching {
            manager.declaredClasses.filter {
                it.simpleName.contains("PackageMonitor") ||
                    it.superclass?.simpleName == "PackageMonitor"
            }
        }
            .getOrDefault(emptyList())
        val classes =
            (listOf(manager, serviceConnection, connection) + monitors).distinct().toTypedArray()
        InlineDeoptimizer.deoptimizeClasses(
            framework,
            *classes,
            onError = { member, error -> Log.w(TAG, "最適化解除に失敗しました: $member", error) },
        )
    }

    private val recent = HashMap<ComponentName, Long>()

    private fun recentlyKept(name: ComponentName): Boolean =
        synchronized(recent) {
            (recent[name] ?: 0L) > android.os.SystemClock.uptimeMillis() - RECENT_MS
        }

    /** ユーザー補助ロックを保持したまま、配信形式ごとに別のレシーバを登録する。 */
    @Synchronized
    private fun listen(service: Any) {
        if (hotReloadGate.isRetired || closed) return
        if (receivers.isNotEmpty()) {
            owner = WeakReference(service)
            return
        }
        val receiverContext = context.get(service) as Context
        val worker = HandlerThread("AccessibilityKeeper").apply { start() }
        receivers =
            registerUnstoppedReceivers(
                transaction = receiverTransaction,
                stopWorker = { worker.quitSafely() },
                register = { spec ->
                    val receiver =
                        object : BroadcastReceiver() {
                            override fun onReceive(context: Context, intent: Intent) {
                                hotReloadGate.runOrBypass(
                                    bypass = {},
                                    active = { onPackageUnstopped(this, intent) },
                                )
                            }
                        }
                    val filter =
                        IntentFilter(spec.action).apply {
                            spec.dataScheme?.let { addDataScheme(it) }
                        }
                    receiverContext.registerReceiver(
                        receiver,
                        filter,
                        null,
                        Handler(worker.looper),
                        Context.RECEIVER_NOT_EXPORTED,
                    )
                    receiver
                },
                unregister = { receiverContext.unregisterReceiver(it) },
            )
        owner = WeakReference(service)
    }

    private fun onPackageUnstopped(receiver: BroadcastReceiver, intent: Intent) {
        try {
            val pkg =
                resolveUnstoppedPackage(
                    intent.data?.schemeSpecificPart,
                    intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME),
                ) ?: return
            val service = synchronized(this) { owner.get() } ?: return
            synchronized(getLock.invoke(service)!!) {
                // 解除前にキューに入っていた古い通知は新しい待機に適用しない。
                if (closed || receiver !in receivers) return
                val released =
                    synchronized(waiting) { waiting.filterTo(HashSet()) { it.packageName == pkg } }
                if (released.isEmpty()) return
                val state = currentUserState.invoke(service)!!
                set(crashed, state).removeAll(released)
                waiting.removeAll(released)
                stopListeningIfIdle()
                notifyUserStateChanged(service, state)
                Log.i(TAG, "RESUMED $pkg user=${userId.getInt(state)}")
            }
        } catch (error: Throwable) {
            Log.e(TAG, "ACTION_PACKAGE_UNSTOPPED 受信処理で例外が発生しました", error)
        }
    }

    private fun stopListeningIfIdle() {
        if (receivers.isNotEmpty() && synchronized(waiting) { waiting.isEmpty() }) stopListening()
    }

    @Synchronized
    private fun stopListening() {
        receivers = emptyList()
        receiverTransaction.releaseAll()
    }

    fun markRecent(names: Collection<ComponentName>) {
        val now = android.os.SystemClock.uptimeMillis()
        synchronized(recent) { names.forEach { recent[it] = now } }
    }

    fun close() {
        closed = true
        transaction.releaseAll()
        owner.clear()
    }

    /** ホットリロード時に待機中サービスを引き継ぎ、新世代で受信リスナーを再登録する。 */
    fun resume(manager: Any?) {
        runCatching {
            if (manager != null) {
                synchronized(getLock.invoke(manager)!!) {
                    if (synchronized(waiting) { waiting.isNotEmpty() }) listen(manager)
                }
            }
        }
            .onFailure { error -> Log.w(TAG, "待機中サービスの再開準備に失敗しました", error) }
    }

    val managerInstance: Any?
        get() = owner.get()

    companion object {
        const val TAG = "AccessibilityKeeper"
        const val GROUP = "settings"
        const val KEY_ENABLED = "enabled"
        const val KEY_RECONNECT = "reconnect"

        /** ユーザーが除外指定したパッケージ集合。未指定アプリはすべて許可を維持する。 */
        const val KEY_EXCLUDED = "excluded"
        private const val RECENT_MS = 10_000L

        internal val PACKAGE_UNSTOPPED_FILTER_SPECS =
            listOf(
                PackageUnstoppedFilterSpec(Intent.ACTION_PACKAGE_UNSTOPPED, "package"),
                PackageUnstoppedFilterSpec(Intent.ACTION_PACKAGE_UNSTOPPED, null),
            )

        internal fun resolveUnstoppedPackage(
            dataSchemeSpecificPart: String?,
            extraPackageName: String?,
        ): String? =
            dataSchemeSpecificPart?.takeIf { it.isNotBlank() }
                ?: extraPackageName?.takeIf { it.isNotBlank() }

        /** 待機専用の登録を逆順に解除し、途中で失敗した場合も最後にワーカーを止める。 */
        internal fun <T> registerUnstoppedReceivers(
            transaction: HookTransaction,
            stopWorker: () -> Unit,
            register: (PackageUnstoppedFilterSpec) -> T,
            unregister: (T) -> Unit,
        ): List<T> {
            transaction.addCleanup(stopWorker)
            return try {
                PACKAGE_UNSTOPPED_FILTER_SPECS.map { spec ->
                    val receiver = register(spec)
                    transaction.addCleanup { unregister(receiver) }
                    receiver
                }
            } catch (error: Throwable) {
                transaction.releaseAll()
                throw error
            }
        }
    }
}
