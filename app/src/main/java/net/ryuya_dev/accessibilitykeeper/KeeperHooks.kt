package net.ryuya_dev.accessibilitykeeper

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import dev.ryuya.xposedkit.AutoDeoptSession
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
 * を設定し、モジュール側の例外と元処理の例外を分離する。
 */
internal class KeeperHooks(
    private val framework: XposedInterface,
    private val loader: ClassLoader,
    private val settings: SharedPreferences,
    private val hotReloadGate: HotReloadGate,
) {
    private val retention = ServiceRetention<ComponentName> { it.packageName }
    private val features = DexFeatureCache.lookup(AccessibilityDexResolvers.features)
    private val forceStopBindings = features.cached[AccessibilityDexResolvers.FEATURE_FORCE_STOP]
    private val binderDiedBindings = features.cached[AccessibilityDexResolvers.FEATURE_BINDER_DIED]
    private val deopt = AutoDeoptSession(framework, loader, logTag = TAG)
    private val manager =
        loader.loadClass(
            forceStopBindings?.get("manager")
                ?: "com.android.server.accessibility.AccessibilityManagerService",
        )
    private val userState =
        loader.loadClass(
            forceStopBindings?.get("userState")
                ?: "com.android.server.accessibility.AccessibilityUserState",
        )
    private val connection =
        loader.loadClass(
            binderDiedBindings?.get("abstractConnection")
                ?: "com.android.server.accessibility.AbstractAccessibilityServiceConnection",
        )
    private val serviceConnection =
        loader.loadClass(
            binderDiedBindings?.get("serviceConnection")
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
    private val stateForUser = manager.method("getUserStateLocked", userState, Integer.TYPE)
    private val userHandleOf = UserHandle::class.java.getMethod("of", Integer.TYPE)
    private val createUserContext =
        Context::class.java.getMethod("createContextAsUser", UserHandle::class.java, Integer.TYPE)
    private val contextUserId = Context::class.java.getMethod("getUserId")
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
    private val serviceMap = userState.optionalField("mComponentNameToServiceMap")
    private val connectionState = serviceConnection.optionalField("mUserStateWeakReference")
    private val clientBinder = connection.optionalField("mClientBinder")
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

    private class Subscription(
        val context: Context,
        val user: UserHandle,
        val receivers: List<BroadcastReceiver>,
        val transaction: HookTransaction,
    )

    private val subscriptions = mutableMapOf<Int, Subscription>()
    private val workers = mutableListOf<HandlerThread>()
    @Volatile private var closed = false
    @Volatile private var owner = WeakReference<Any>(null)

    private fun Class<*>.optionalField(name: String): Field? = runCatching {
        getDeclaredField(name).apply {
            check(!Modifier.isStatic(modifiers))
            isAccessible = true
        }
    }
        .getOrNull()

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
            transaction.addCleanup {
                subscriptions.values.forEach { it.transaction.releaseAll() }
                subscriptions.clear()
            }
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
            runCatching {
                features.schedule(::deoptimizeCallers)
                deoptimizeCallers(features.cached)
            }
                .onFailure { error -> Log.w(TAG, "フック呼び出し元の最適化解除に失敗しました", error) }
            transaction.commit()
        } catch (error: Throwable) {
            closed = true
            transaction.rollback()
            throw error
        }
    }

    /** パッケージ監視側がユーザー補助ロックを保持している間に呼び出される。 */
    private fun onForceStopped(chain: XposedInterface.Chain): Any? =
        try {
            executeForceStop(chain, { prepareForceStop(chain) }) {
                Log.e(TAG, "強制終了の保持処理に失敗しました", it)
            }
        } finally {
            // 後片付けに失敗しても元処理の例外は置き換えない。
            runCatching { stopListeningIfIdle() }.onFailure { Log.w(TAG, "停止解除の受信を終了できませんでした", it) }
        }

    private fun prepareForceStop(chain: XposedInterface.Chain): ForceStopPlan? {
        val packages = chain.getArg(0) as? Array<*> ?: return null
        val state = chain.getArg(1) ?: return null
        val service = chain.thisObject ?: return null
        if (closed || !active || packages.isEmpty()) return null
        val stoppedAt = SystemClock.uptimeMillis()
        retention.pruneRecent(stoppedAt)
        val stopped = packages.filterIsInstance<String>().toSet()
        val excluded = ExcludedAppsStore.readExcluded(settings)
        val kept =
            set(enabled, state).filterTo(mutableSetOf()) {
                it.packageName in stopped && it.packageName !in excluded
            }
        if (kept.isEmpty()) return null
        val id = userId.getInt(state)
        require(id >= 0)
        val keptPackages = kept.mapTo(HashSet()) { it.packageName }
        val others = stopped.filter { it !in keptPackages }.toTypedArray()
        val bindingServices = set(binding, state)
        val crashedServices = set(crashed, state)
        val connections = serviceMap?.get(state) as? Map<*, *>
        // 照会の直前に起動したアプリも拾うため、登録を先に済ませる。
        val waitingPackages =
            if (reconnect) emptySet()
            else {
                listen(service, id)
                retention.stoppedPackages(kept) { isStopped(id, it) }
            }
        // 元処理が一部の接続を更新しても、新しい接続を強制終了の対象と取り違えない。
        val clients =
            kept
                .filterNot { it.packageName in waitingPackages }
                .associateWith { name ->
                    val instance =
                        connections?.get(name)?.takeIf { serviceConnection.isInstance(it) }
                    instance to instance?.let { clientBinder?.get(it) }
                }
        val remaining = if (others.isEmpty()) null else arrayOf<Any>(others, state)
        return ForceStopPlan(remaining) {
            bindingServices.removeAll(kept)
            for (name in kept) {
                val key = ServiceKey(id, name)
                if (name.packageName in waitingPackages) {
                    retention.waitForLaunch(key)
                    crashedServices.add(name)
                } else {
                    val (instance, client) = clients.getValue(name)
                    retention.reconnect(key, instance, client, stoppedAt)
                    crashedServices.remove(name)
                }
            }
            Log.i(
                TAG,
                "KEPT user=$id services=${kept.size} waitingPackages=${waitingPackages.size}",
            )
        }
    }

    private fun onBinderDied(chain: XposedInterface.Chain): Any? {
        // 元処理が接続先を消去する前に、切断されたクライアントを控える。
        val instance = chain.thisObject ?: return chain.proceed()
        val client = runCatching { clientBinder?.get(instance) }.getOrNull()
        var completed = false
        return try {
            chain.proceed().also { completed = true }
        } finally {
            // 元処理が失敗した場合も記録だけは消費し、次の通常クラッシュに持ち越さない。
            finishBinderDeath(instance, client, completed)
        }
    }

    private fun finishBinderDeath(instance: Any, client: Any?, completed: Boolean) {
        runCatching {
            val name = component.get(instance) as? ComponentName ?: return@runCatching
            val service = system.get(instance) ?: return@runCatching
            if (closed || !isManager(service)) return@runCatching
            synchronized(getLock.invoke(service)!!) {
                val state =
                    (connectionState?.get(instance) as? WeakReference<*>)?.get()
                        ?: return@synchronized
                val id = userId.getInt(state)
                if (
                    !retention.consume(
                        ServiceKey(id, name),
                        instance,
                        client,
                        SystemClock.uptimeMillis(),
                    )
                )
                    return@synchronized
                if (
                    completed &&
                        active &&
                        stateForUser.invoke(service, id) === state &&
                        name in set(enabled, state) &&
                        set(crashed, state).remove(name)
                ) {
                    notifyUserStateChanged(service, state)
                }
            }
        }
            .onFailure { Log.e(TAG, "binderDied フック処理で例外が発生しました", it) }
    }

    fun isManager(instance: Any): Boolean = manager.isInstance(instance)

    /** services.jar の解析はアプリ側に限定し、実際に登録したメソッドと一致する直接の呼び出し元だけを扱う。 */
    private fun deoptimizeCallers(bindings: Map<String, Map<String, String>>) {
        if (closed || hotReloadGate.isRetired || bindings.isEmpty()) return
        val targets =
            mapOf(
                AccessibilityDexResolvers.FEATURE_FORCE_STOP to forceStopped,
                AccessibilityDexResolvers.FEATURE_BINDER_DIED to binderDied,
            )
        for ((feature, target) in targets) {
            val raw = bindings[feature] ?: continue
            val callers =
                AccessibilityDexResolvers.callers(raw, InlineDeoptimizer.methodDescriptor(target))
            if (callers.isNotEmpty()) {
                deopt.deoptimizeSync(InlineDeoptimizer.resolveExecutables(loader, callers))
            }
        }
    }

    /** ユーザーごとに専用のコンテキストで登録し、停止状態の照会にも同じものを使う。 */
    private fun listen(service: Any, id: Int) {
        if (id in subscriptions) return
        check(!closed && !hotReloadGate.isRetired && id >= 0)
        val base = context.get(service) as Context
        val user = userHandleOf.invoke(null, id) as UserHandle
        val receiverContext =
            if (contextUserId.invoke(base) == id) base
            else {
                createUserContext.invoke(base, user, 0) as Context
            }
        check(contextUserId.invoke(receiverContext) == id)
        val registration = HookTransaction { Log.w(TAG, "停止解除の受信処理を終了できませんでした", it) }
        workers.removeAll { !it.isAlive }
        val worker = HandlerThread("AccessibilityKeeper-$id").apply { start() }
        workers.add(worker)
        val receivers =
            registerUnstoppedReceivers(
                transaction = registration,
                stopWorker = { worker.quitSafely() },
                register = { spec ->
                    val receiver =
                        object : BroadcastReceiver() {
                            override fun onReceive(context: Context, intent: Intent) {
                                hotReloadGate.runOrBypass(
                                    bypass = {},
                                    active = { onPackageUnstopped(this, id, intent) },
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
        subscriptions[id] = Subscription(receiverContext, user, receivers, registration)
        owner = WeakReference(service)
    }

    private fun isStopped(id: Int, pkg: String): Boolean = runCatching {
        subscriptions.getValue(id).context.packageManager.isPackageStopped(pkg)
    }
        .getOrDefault(true)

    private fun onPackageUnstopped(receiver: BroadcastReceiver, id: Int, intent: Intent) {
        try {
            val pkg =
                resolveUnstoppedPackage(
                    intent.data?.schemeSpecificPart,
                    intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME),
                ) ?: return
            val service = owner.get() ?: return
            synchronized(getLock.invoke(service)!!) {
                // 再停止後に届いた古い通知や、解除済みの登録からの通知を無視する。
                val subscription = subscriptions[id] ?: return
                if (closed || receiver !in subscription.receivers || !retention.hasWaiting(id, pkg))
                    return
                val user = intent.getParcelableExtra(Intent.EXTRA_USER, UserHandle::class.java)
                val uid = intent.getIntExtra(Intent.EXTRA_UID, -1)
                if (user != null && user != subscription.user) return
                if (uid >= 0 && UserHandle.getUserHandleForUid(uid) != subscription.user) return
                if (isStopped(id, pkg)) return
                try {
                    retention.onUnstopped(id, pkg) { user, names -> release(service, user, names) }
                } finally {
                    stopListeningIfIdle()
                }
            }
        } catch (error: Throwable) {
            Log.e(TAG, "ACTION_PACKAGE_UNSTOPPED 受信処理で例外が発生しました", error)
        }
    }

    private fun release(service: Any, id: Int, names: Set<ComponentName>) {
        val state = stateForUser.invoke(service, id)!!
        check(userId.getInt(state) == id)
        val enabledServices = set(enabled, state)
        set(crashed, state).removeAll(names)
        if (names.any { it in enabledServices }) notifyUserStateChanged(service, state)
    }

    private fun stopListeningIfIdle() {
        subscriptions.entries.removeAll { (id, subscription) ->
            if (retention.hasWaiting(id)) false
            else {
                subscription.transaction.releaseAll()
                true
            }
        }
    }

    fun close() {
        closed = true
        deopt.requestRetire()
        transaction.releaseAll()
        owner.clear()
    }

    /** フックと受信処理を停止した後、ユーザー補助ロックを保持しない退役スレッドでだけ待つ。 */
    fun awaitRetire(deadline: RetirementDeadline): Boolean =
        workers.all { deadline.await(it) } && deopt.awaitRetire(deadline.remainingMillis())

    fun savedWaiting(): Map<Int, Set<ComponentName>> = retention.snapshot()

    /** 旧版の集合にはユーザー情報がないため、現在の状態で待機を確認できたものだけを引き継ぐ。 */
    fun resume(service: Any?, saved: Any?) {
        if (service == null) {
            require((saved is Set<*> && saved.isEmpty()) || (saved is Bundle && saved.isEmpty))
            return
        }
        synchronized(getLock.invoke(service)!!) {
            when (saved) {
                is Bundle ->
                    for (key in saved.keySet()) {
                        val id = key.toInt()
                        val components =
                            requireNotNull(
                                saved.getParcelableArrayList(key, ComponentName::class.java),
                            )
                        retention.restore(id, components)
                    }
                is Set<*> ->
                    synchronized(saved) {
                        val state = currentUserState.invoke(service)!!
                        val components = saved.filterIsInstanceTo(mutableSetOf<ComponentName>())
                        require(components.size == saved.size)
                        retention.restoreLegacy(
                            userId.getInt(state),
                            components,
                            set(enabled, state),
                            set(crashed, state),
                        )
                    }
                else -> error("退避された待機情報の形式が不正です")
            }
            retention.resume(
                register = { listen(service, it) },
                isStopped = ::isStopped,
                release = { id, names -> release(service, id, names) },
                stopIfIdle = ::stopListeningIfIdle,
            )
        }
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
