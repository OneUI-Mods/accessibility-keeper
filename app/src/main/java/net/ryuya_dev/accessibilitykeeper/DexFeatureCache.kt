package net.ryuya_dev.accessibilitykeeper

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * system_server 側で機能別 DexKit 解決結果を取得・永続キャッシュするヘルパー。
 *
 * 起動時スレッドではメモリ → RemotePreferences → /data/system ディスクキャッシュのみを同期参照し、
 * キャッシュミス時はバックグラウンド専用ワーカー（acquireUnstableContentProviderClient＋タイムアウト付き）で 非同期に IPC 解決とディスク保存を行う。
 */
internal object DexFeatureCache {
    const val SERVICES_JAR = "/system/framework/services.jar"
    const val REMOTE_GROUP = "dexkit_cache"
    const val SCHEMA_VERSION = 3
    private const val CACHE_FILE = "/data/system/accessibilitykeeper_dexkit.properties"
    private const val STATE_READY = "ready"
    private const val STATE_MISSING = "missing"
    private const val MAX_STORED_ENTRIES = 32
    private const val IPC_TIMEOUT_MS = 15_000L

    internal data class CachedEntry(val ready: Boolean, val bindings: Map<String, String>)

    private val memory = ConcurrentHashMap<String, CachedEntry>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var remotePrefs: SharedPreferences? = null

    /** テスト差し替え用の依存定義。通常運用時は既定値が使用される。 */
    @Volatile internal var cacheFile: File = File(CACHE_FILE)
    @Volatile internal var fingerprintProvider: () -> String = { currentFingerprint() }
    @Volatile
    internal var logWarn: (String, Throwable?) -> Unit = { message, error ->
        if (error != null) Log.w(KeeperHooks.TAG, message, error)
        else Log.w(KeeperHooks.TAG, message)
    }
    @Volatile
    internal var logInfo: (String) -> Unit = { message -> Log.i(KeeperHooks.TAG, message) }
    @Volatile
    internal var logDebug: (String) -> Unit = { message -> Log.d(KeeperHooks.TAG, message) }
    @Volatile internal var providerInvoker: ((String) -> CachedEntry?)? = null
    @Volatile internal var backgroundExecutorOverride: Executor? = null

    private val executorLock = Any()
    private val diskLock = Any()
    private val generation = System.nanoTime()
    @Volatile private var defaultBackgroundExecutor: ThreadPoolExecutor? = null
    @Volatile private var ipcExecutor: ExecutorService? = null
    @Volatile private var shutDown = false

    private fun backgroundExecutor(): Executor? =
        synchronized(executorLock) {
            if (shutDown) return@synchronized null
            backgroundExecutorOverride
                ?: defaultBackgroundExecutor
                ?: ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
                        Thread(task, "AccessibilityKeeperDexCache").apply { isDaemon = true }
                    }
                    .apply {
                        allowCoreThreadTimeOut(true)
                        defaultBackgroundExecutor = this
                    }
        }

    internal fun getOrCreateIpcExecutor(): ExecutorService? =
        synchronized(executorLock) {
            if (shutDown) return@synchronized null
            ipcExecutor
                ?: Executors.newCachedThreadPool { task ->
                        Thread(task, "AccessibilityKeeperDexIpc").apply { isDaemon = true }
                    }
                    .also { ipcExecutor = it }
        }

    /** system_server 側から参照する RemotePreferences を設定する。 */
    fun configureRemote(prefs: SharedPreferences?) {
        synchronized(executorLock) {
            if (!shutDown) remotePrefs = prefs
        }
    }

    /** 旧世代への再投入を禁止し、生成済みのワーカーだけを停止する。 */
    fun shutdown() {
        val (background, ipc) =
            synchronized(executorLock) {
                shutDown = true
                val executors = defaultBackgroundExecutor to ipcExecutor
                remotePrefs = null
                inFlight.clear()
                executors
            }
        try {
            background?.shutdownNow()
        } finally {
            ipc?.shutdownNow()
        }
    }

    /** 停止要求とは別に、実行キューやファイルのロックを保持しない場所で終了を確認する。 */
    fun awaitRetire(deadline: RetirementDeadline): Boolean =
        deadline.await(defaultBackgroundExecutor) && deadline.await(ipcExecutor)

    internal fun currentFingerprint(): String = runCatching {
        Build.FINGERPRINT
    }
        .getOrNull()
        .orEmpty()

    internal fun buildKey(
        feature: String,
        jar: File,
        moduleVersion: Int = BuildConfig.VERSION_CODE,
        fingerprint: String = fingerprintProvider(),
        schemaVersion: Int = SCHEMA_VERSION,
    ): String =
        "$feature|s$schemaVersion|$moduleVersion|$fingerprint|${jar.length()}|${jar.lastModified()}|${jar.path}"

    /** フック先の決定には同期結果だけを使い、登録後に未解決分の解析を開始する。 */
    internal class Lookup(
        val cached: Map<String, Map<String, String>>,
        private val missing: Map<String, String>,
        private val updates: Map<String, CachedEntry>,
    ) {
        fun schedule(onResolved: (Map<String, Map<String, String>>) -> Unit = {}) {
            if (shutDown) return
            val pending = missing.filterValues { inFlight.add(it) }
            if (pending.isEmpty() && updates.isEmpty()) return
            try {
                val executor = backgroundExecutor()
                if (executor == null) {
                    inFlight.removeAll(pending.values.toSet())
                    return
                }
                executor.execute {
                    try {
                        if (shutDown) return@execute
                        val changes = updates.toMutableMap()
                        val ready = mutableMapOf<String, Map<String, String>>()
                        val results = resolveMissing(pending.keys)
                        for ((feature, key) in pending) {
                            if (shutDown) return@execute
                            val entry = results[feature] ?: continue
                            memory[key] = entry
                            changes[key] = entry
                            if (entry.ready) ready[feature] = entry.bindings
                        }
                        if (!shutDown && changes.isNotEmpty()) writeDisk(changes)
                        if (!shutDown && ready.isNotEmpty()) onResolved(ready)
                    } catch (error: Throwable) {
                        if (!shutDown) logWarn("DEXKIT_BG_RESOLVE_FAILED", error)
                    } finally {
                        pending.values.forEach { inFlight.remove(it) }
                    }
                }
            } catch (error: Throwable) {
                pending.values.forEach { inFlight.remove(it) }
                if (!shutDown) logWarn("DEXKIT_BG_SCHEDULE_FAILED", error)
            }
        }
    }

    fun resolve(feature: String, jarPath: String = SERVICES_JAR): Map<String, String>? {
        val lookup = lookup(setOf(feature), jarPath)
        lookup.schedule()
        return lookup.cached[feature]
    }

    fun lookup(features: Set<String>, jarPath: String = SERVICES_JAR): Lookup {
        val jar = File(jarPath)
        if (shutDown || !jar.isFile || !jar.canRead())
            return Lookup(emptyMap(), emptyMap(), emptyMap())
        val cached = mutableMapOf<String, Map<String, String>>()
        val missing = mutableMapOf<String, String>()
        val updates = mutableMapOf<String, CachedEntry>()
        val disk by lazy(LazyThreadSafetyMode.NONE) { readProperties(cacheFile) }
        for (feature in features) {
            val key = buildKey(feature, jar)
            val entry =
                memory[key]
                    ?: run {
                        val remote = readRemote(key)
                        val stored = disk.getProperty(key)?.let(::decode)
                        if (remote != null && remote != stored) updates[key] = remote
                        (remote ?: stored)?.also { memory[key] = it }
                    }
            if (entry == null) missing[feature] = key
            else if (entry.ready) cached[feature] = entry.bindings
        }
        return Lookup(cached, missing, updates)
    }

    private fun resolveMissing(features: Set<String>): Map<String, CachedEntry> {
        if (features.isEmpty()) return emptyMap()
        val invoker = providerInvoker
        if (invoker != null || features.size == 1) {
            val resolve = invoker ?: ::callProviderWithTimeout
            return buildMap {
                for (feature in features) {
                    if (shutDown) break
                    resolve(feature)?.let { put(feature, it) }
                }
            }
        }
        val request =
            Bundle().apply { putStringArrayList(DexKitProvider.KEY_KEYS, ArrayList(features)) }
        val reply =
            callProviderRawWithTimeout(DexKitProvider.METHOD_RESOLVE_BATCH, null, request)
                ?: return emptyMap()
        return buildMap {
            for (feature in features) {
                reply.getString(feature)?.let(::decode)?.let { put(feature, it) }
            }
        }
    }

    /** system_server の CrashGuard 状態を非同期でアプリ側 Provider へ通知する。 */
    fun reportCrashGuardAsync(state: SystemServerCrashGuard.GuardState) {
        if (shutDown) return
        runCatching {
            val reportedAt = SystemClock.elapsedRealtimeNanos()
            backgroundExecutor()?.execute {
                if (shutDown) return@execute
                val bundle = SystemServerCrashGuard.toReportBundle(state)
                bundle.putLong(DexKitProvider.KEY_REPORTED_AT, reportedAt)
                callProviderRawWithTimeout(DexKitProvider.METHOD_REPORT_GUARD, null, bundle)
            }
        }
            .onFailure { error ->
                if (!shutDown) logWarn("CRASH_GUARD_REPORT_SCHEDULE_FAILED", error)
            }
    }

    private fun readRemote(key: String): CachedEntry? = runCatching {
        val raw = remotePrefs?.getString(key, null) ?: return@runCatching null
        decode(raw)
    }
        .getOrNull()

    private fun callProviderWithTimeout(feature: String): CachedEntry? {
        val reply =
            callProviderRawWithTimeout(DexKitProvider.METHOD_RESOLVE, feature, null) ?: return null
        val hit = reply.getBoolean(DexKitProvider.KEY_HIT, false)
        if (!hit) {
            val definitive = reply.getBoolean(DexKitProvider.KEY_DEFINITIVE, false)
            return if (definitive) CachedEntry(ready = false, bindings = emptyMap()) else null
        }
        val keys = reply.getStringArrayList(DexKitProvider.KEY_KEYS).orEmpty()
        val values = reply.getStringArrayList(DexKitProvider.KEY_VALUES).orEmpty()
        if (keys.size != values.size || keys.isEmpty()) return null
        val map = LinkedHashMap<String, String>(keys.size)
        for (i in keys.indices) map[keys[i]] = values[i]
        logInfo("DEXKIT_IPC_RESOLVED feature=$feature bindings=${map.size}")
        return CachedEntry(ready = true, bindings = map)
    }

    private fun callProviderRawWithTimeout(method: String, arg: String?, extras: Bundle?): Bundle? {
        val executor = getOrCreateIpcExecutor() ?: return null
        val future =
            try {
                executor.submit(
                    Callable<Bundle?> {
                        val activityThread = Class.forName("android.app.ActivityThread")
                        val current =
                            activityThread.getDeclaredMethod("currentActivityThread").invoke(null)
                                ?: return@Callable null
                        val context =
                            activityThread.getDeclaredMethod("getSystemContext").invoke(current)
                                as? Context ?: return@Callable null
                        val client =
                            context.contentResolver.acquireUnstableContentProviderClient(
                                DexKitProvider.URI,
                            ) ?: return@Callable null
                        try {
                            client.call(method, arg, extras)
                        } finally {
                            runCatching { client.close() }
                                .onFailure { logDebug("DexKit の接続を閉じられませんでした: $it") }
                        }
                    },
                )
            } catch (_: RejectedExecutionException) {
                // 取得から投入までの間に世代交代で停止された。
                return null
            }
        return try {
            future.get(IPC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            null
        } catch (error: TimeoutException) {
            future.cancel(true)
            logWarn("DEXKIT_IPC_TIMEOUT method=$method arg=$arg timeoutMs=$IPC_TIMEOUT_MS", error)
            null
        } catch (error: Throwable) {
            val cause = error.cause ?: error
            logDebug(
                "DEXKIT_IPC_DEFERRED method=$method arg=$arg ${cause.javaClass.simpleName}: ${cause.message}",
            )
            null
        }
    }

    private fun readProperties(file: File): Properties = runCatching {
        val props = Properties()
        if (file.isFile && file.canRead()) FileInputStream(file).use { props.load(it) }
        props
    }
        .getOrElse { error ->
            logWarn("DEXKIT_DISK_READ_FAILED path=${file.path}", error)
            Properties()
        }

    internal fun readDisk(key: String): CachedEntry? =
        readProperties(cacheFile).getProperty(key)?.let(::decode)

    /** 差分がある場合だけ一度同期し、世代の停止と最終置換を排他する。 */
    internal fun writeDisk(entries: Map<String, CachedEntry>, beforeReplace: (File) -> Unit = {}) {
        synchronized(diskLock) {
            if (shutDown || entries.isEmpty()) return
            val file = cacheFile
            try {
                val props = readProperties(file)
                val changed = entries.filter { (key, entry) ->
                    props.getProperty(key)?.let(::decode) != entry
                }
                if (changed.isEmpty()) return
                val prefixes = changed.keys.map { it.substringBefore('|') + "|" }
                for (existing in props.stringPropertyNames()) {
                    if (prefixes.any { existing.startsWith(it) }) props.remove(existing)
                }
                if (props.size + changed.size > MAX_STORED_ENTRIES) props.clear()
                for ((key, entry) in entries) props.setProperty(
                    key,
                    encode(entry.ready, entry.bindings),
                )
                val parent = checkNotNull(file.absoluteFile.parentFile)
                if (!parent.exists()) parent.mkdirs()
                val temp = File.createTempFile("${file.name}.$generation.", ".tmp", parent)
                try {
                    FileOutputStream(temp).use { out ->
                        props.store(out, "AccessibilityKeeper DexKit キャッシュ")
                        out.fd.sync()
                    }
                    beforeReplace(temp)
                    synchronized(executorLock) {
                        if (!shutDown && !temp.renameTo(file)) {
                            logWarn("DEXKIT_DISK_RENAME_FAILED path=${file.path}", null)
                        }
                    }
                } finally {
                    temp.delete()
                }
            } catch (error: Throwable) {
                if (!shutDown) logWarn("DEXKIT_DISK_WRITE_FAILED path=${file.path}", error)
            }
        }
    }

    internal fun encode(ready: Boolean, bindings: Map<String, String>): String = buildString {
        append(if (ready) STATE_READY else STATE_MISSING)
        for ((k, v) in bindings) append('\n').append(k).append('=').append(v)
    }

    internal fun decode(raw: String): CachedEntry? {
        val lines = raw.split('\n')
        val state =
            lines.firstOrNull()?.takeIf { it == STATE_READY || it == STATE_MISSING } ?: return null
        val bindings = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            bindings[line.substring(0, sep)] = line.substring(sep + 1)
        }
        if ((state == STATE_READY) != bindings.isNotEmpty()) return null
        return CachedEntry(ready = state == STATE_READY, bindings = bindings)
    }

    internal fun isBackgroundExecutorActiveForTest(): Boolean =
        defaultBackgroundExecutor?.isShutdown == false

    internal fun backgroundExecutorAllowsCoreThreadTimeOutForTest(): Boolean =
        defaultBackgroundExecutor?.allowsCoreThreadTimeOut() == true

    internal fun isIpcExecutorActiveForTest(): Boolean = ipcExecutor?.isShutdown == false

    /** ユニットテスト用に内部状態を初期化する。 */
    internal fun resetForTest() {
        shutdown()
        check(awaitRetire(RetirementDeadline()))
        memory.clear()
        cacheFile = File(CACHE_FILE)
        fingerprintProvider = { currentFingerprint() }
        logWarn = { message, error ->
            if (error != null) Log.w(KeeperHooks.TAG, message, error)
            else Log.w(KeeperHooks.TAG, message)
        }
        logInfo = { message -> Log.i(KeeperHooks.TAG, message) }
        logDebug = { message -> Log.d(KeeperHooks.TAG, message) }
        providerInvoker = null
        backgroundExecutorOverride = null
        synchronized(executorLock) {
            defaultBackgroundExecutor = null
            ipcExecutor = null
            shutDown = false
        }
    }
}
