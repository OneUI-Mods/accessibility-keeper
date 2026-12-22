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
import dev.ryuya.xposedkit.InlineDeoptimizer
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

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
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private var owner = WeakReference<Any>(null)
    private var receiver: BroadcastReceiver? = null
    private var receiverContext: Context? = null
    private var thread: HandlerThread? = null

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
        handles +=
            framework.hook(forceStopped).setExceptionMode(ExceptionMode.PROTECTIVE).intercept {
                chain ->
                val packages = chain.getArg(0) as? Array<*> ?: return@intercept chain.proceed()
                val state = chain.getArg(1) ?: return@intercept chain.proceed()
                if (!active || packages.isEmpty()) return@intercept chain.proceed()
                var proceededPartially = false
                try {
                    // パッケージ監視側のユーザー補助ロック保持中に呼び出される
                    val stopped = packages.filterIsInstance<String>().toHashSet()
                    val excluded = runCatching {
                        settings.getStringSet(KEY_EXCLUDED, emptySet())
                    }
                        .getOrNull()
                        .orEmpty()
                    val kept =
                        set(enabled, state).filter {
                            it.packageName in stopped && it.packageName !in excluded
                        }
                    if (kept.isEmpty()) return@intercept chain.proceed()
                    val keptPackages = kept.mapTo(HashSet()) { it.packageName }
                    val others = stopped.filter { it !in keptPackages }.toTypedArray()
                    if (others.isNotEmpty()) {
                        proceededPartially = true
                        chain.proceed(arrayOf(others, state))
                    }
                    set(binding, state).removeAll(kept.toSet())
                    listen(chain.thisObject)
                    val pm = (context.get(chain.thisObject) as Context).packageManager
                    // すでに自前で再起動済みのアプリは待機状態にせず即座に復帰対象とする
                    val (resume, wait) =
                        kept.partition {
                            reconnect ||
                                runCatching { !pm.isPackageStopped(it.packageName) }
                                    .getOrDefault(false)
                        }
                    markRecent(resume)
                    set(crashed, state).removeAll(resume.toSet())
                    waiting.removeAll(resume.toSet())
                    set(crashed, state).addAll(wait)
                    waiting.addAll(wait)
                    Log.i(
                        TAG,
                        "KEPT ${kept.joinToString { it.flattenToShortString() }} reconnect=$reconnect waiting=${wait.size}",
                    )
                    true
                } catch (error: Throwable) {
                    Log.e(TAG, "onPackagesForceStoppedLocked フック処理で例外が発生しました", error)
                    if (proceededPartially) true else chain.proceed()
                }
            }
        handles +=
            framework.hook(binderDied).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain
                ->
                val result = chain.proceed()
                // 強制終了直後に復帰させたサービスが binderDied でクラッシュ扱いになるのを防ぐ
                runCatching {
                    if (active) {
                        val name = component.get(chain.thisObject) as? ComponentName
                        val service = system.get(chain.thisObject)
                        if (
                            name != null &&
                                service != null &&
                                manager.isInstance(service) &&
                                recentlyKept(name)
                        ) {
                            synchronized(getLock.invoke(service)!!) {
                                val state = currentUserState.invoke(service)!!
                                if (
                                    set(enabled, state).contains(name) &&
                                        set(crashed, state).remove(name)
                                ) {
                                    notifyUserStateChanged(service, state)
                                }
                            }
                        }
                    }
                }
                    .onFailure { error ->
                        Log.e(TAG, "binderDied フック処理で例外が発生しました", error)
                    }
                result
            }
        runCatching { deoptimizeCallers() }
            .onFailure { error -> Log.w(TAG, "フック対象クラスの最適化解除に失敗しました", error) }
    }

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

    /** ロック保持下で呼び出される。アプリが停止状態を抜けた際に待機中サービスを再開する。 */
    private fun listen(service: Any) {
        owner = WeakReference(service)
        if (receiver != null) return
        val context = context.get(service) as Context
        val worker = HandlerThread("AccessibilityKeeper").apply { start() }
        val listener =
            object : BroadcastReceiver() {
                override fun onReceive(ignored: Context, intent: Intent) {
                    runCatching {
                        val pkg =
                            intent.data?.schemeSpecificPart
                                ?: intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)
                                ?: return@runCatching
                        val manager = owner.get() ?: return@runCatching
                        synchronized(getLock.invoke(manager)!!) {
                            val state = currentUserState.invoke(manager)!!
                            val released = waiting.filter { it.packageName == pkg }
                            if (released.isEmpty()) return@runCatching
                            waiting.removeAll(released.toSet())
                            set(crashed, state).removeAll(released.toSet())
                            notifyUserStateChanged(manager, state)
                            Log.i(TAG, "RESUMED $pkg user=${userId.getInt(state)}")
                        }
                    }
                        .onFailure { error ->
                            Log.e(TAG, "ACTION_PACKAGE_UNSTOPPED 受信処理で例外が発生しました", error)
                        }
                }
            }
        context.registerReceiver(
            listener,
            // 送信元によって package data 付き・なしの両方で配信される
            IntentFilter(Intent.ACTION_PACKAGE_UNSTOPPED),
            null,
            Handler(worker.looper),
            Context.RECEIVER_NOT_EXPORTED,
        )
        receiver = listener
        receiverContext = context
        thread = worker
    }

    fun markRecent(names: Collection<ComponentName>) {
        val now = android.os.SystemClock.uptimeMillis()
        synchronized(recent) { names.forEach { recent[it] = now } }
    }

    fun close() {
        handles.forEach { runCatching { it.unhook() } }
        handles.clear()
        receiver?.let { runCatching { receiverContext?.unregisterReceiver(it) } }
        receiver = null
        thread?.quitSafely()
        thread = null
    }

    /** ホットリロード時に待機中サービスを引き継ぎ、新世代で受信リスナーを再登録する。 */
    fun resume(manager: Any?) {
        runCatching {
            if (manager != null && waiting.isNotEmpty()) {
                synchronized(getLock.invoke(manager)!!) { listen(manager) }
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
    }
}
