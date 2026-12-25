package net.ryuya_dev.accessibilitykeeper

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Log
import java.io.File
import org.luckypray.dexkit.DexKitBridge

/**
 * モジュール自身のアプリプロセス上で services.jar の機能別 DexKit 解析を実行し、 Device Protected Storage 永続キャッシュ付きで
 * system_server へ解決結果を返す ContentProvider。
 *
 * system_server（Process.SYSTEM_UID）または自プロセス（Process.myUid()）以外の呼び出しは SecurityException で拒否する。
 */
class DexKitProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        enforceCallerAuthorized()
        val ctx = context ?: return null
        return when (method) {
            METHOD_RESOLVE -> handleResolve(ctx, arg)
            METHOD_RESOLVE_BATCH -> {
                val requested = extras?.getStringArrayList(KEY_KEYS)?.toSet() ?: return null
                if (!ALLOWED_FEATURES.containsAll(requested)) return null
                val results = resolveFeatures(ctx, requested)
                Bundle().apply {
                    for ((feature, result) in results) result.encode()?.let {
                        putString(feature, it)
                    }
                }
            }
            METHOD_REPORT_GUARD -> handleReportGuard(ctx, extras)
            else -> null
        }
    }

    private fun handleResolve(ctx: Context, arg: String?): Bundle? {
        val feature = arg?.takeIf { it in ALLOWED_FEATURES } ?: return null
        return when (val outcome = resolveOutcomeInAppProcess(ctx, feature)) {
            is ScanOutcome.Ready -> {
                val keys = ArrayList<String>(outcome.bindings.size)
                val values = ArrayList<String>(outcome.bindings.size)
                for ((k, v) in outcome.bindings) {
                    keys.add(k)
                    values.add(v)
                }
                Bundle().apply {
                    putBoolean(KEY_HIT, true)
                    putBoolean(KEY_DEFINITIVE, true)
                    putStringArrayList(KEY_KEYS, keys)
                    putStringArrayList(KEY_VALUES, values)
                }
            }
            ScanOutcome.Missing ->
                Bundle().apply {
                    putBoolean(KEY_HIT, false)
                    putBoolean(KEY_DEFINITIVE, true)
                }
            is ScanOutcome.Failed ->
                Bundle().apply {
                    putBoolean(KEY_HIT, false)
                    putBoolean(KEY_DEFINITIVE, false)
                }
        }
    }

    private fun handleReportGuard(ctx: Context, extras: Bundle?): Bundle {
        if (extras != null) {
            val saved =
                saveGuardReport(
                    prefs = guardStatusPrefs(ctx),
                    blocked = extras.getBoolean(KEY_GUARD_BLOCKED, false),
                    failures = extras.getInt(KEY_GUARD_FAILURES, 0),
                    moduleVersion = extras.getInt(KEY_GUARD_MODULE_VERSION, 0),
                    fingerprint = extras.getString(KEY_GUARD_FINGERPRINT).orEmpty(),
                    resetEpoch = extras.getLong(KEY_GUARD_RESET_EPOCH, 0L),
                    hookStatus = extras.getString(KEY_HOOK_STATUS).orEmpty(),
                    bootCount = SystemServerCrashGuard.bootCount(ctx),
                    reportedAt = extras.getLong(KEY_REPORTED_AT, 0L),
                )
            if (saved) ModuleApplication.listeners.forEach { it() }
        }
        return Bundle()
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    /** DexKit 解析の正規化された結果。一時例外と正常未一致を厳密に区別する。 */
    internal sealed interface ScanOutcome {
        data class Ready(val bindings: Map<String, String>) : ScanOutcome

        data object Missing : ScanOutcome

        data class Failed(val error: Throwable) : ScanOutcome
    }

    companion object {
        val URI: Uri
            get() = Uri.parse("content://${BuildConfig.APPLICATION_ID}.dexkit")

        const val METHOD_RESOLVE = "resolve"
        const val METHOD_RESOLVE_BATCH = "resolve_batch"
        const val METHOD_REPORT_GUARD = "report_guard"
        const val KEY_HIT = "hit"
        const val KEY_DEFINITIVE = "definitive"
        const val KEY_KEYS = "keys"
        const val KEY_VALUES = "values"

        const val KEY_HOOK_STATUS = "hook_status"
        const val KEY_REPORTED_AT = "reported_at"
        const val PREF_BOOT_COUNT = "boot_count"
        const val KEY_GUARD_BLOCKED = "guard_blocked"
        const val KEY_GUARD_FAILURES = "guard_failures"
        const val KEY_GUARD_MODULE_VERSION = "guard_module_version"
        const val KEY_GUARD_FINGERPRINT = "guard_fingerprint"
        const val KEY_GUARD_RESET_EPOCH = "guard_reset_epoch"

        const val PREF_GUARD_HAS_REPORT = "has_report"
        const val PREF_GUARD_BLOCKED = "blocked"
        const val PREF_GUARD_FAILURES = "failures"
        const val PREF_GUARD_MODULE_VERSION = "module_version"
        const val PREF_GUARD_FINGERPRINT = "fingerprint"
        const val PREF_GUARD_RESET_EPOCH = "reset_epoch"

        private const val PREFS_NAME = "dexkit_feature_cache"
        private const val GUARD_PREFS_NAME = "crash_guard_status"
        internal val ALLOWED_FEATURES = AccessibilityDexResolvers.features

        /** 事前解析と IPC 経由の解析に共通のロック。 */
        private val scanLock = Any()

        @Volatile private var nativeLoaded = false

        /** 呼び出し元 UID が system_server または自アプリ自身であるかを判定する。 */
        internal fun isAuthorizedCallerUid(callingUid: Int, myUid: Int): Boolean =
            callingUid == Process.SYSTEM_UID || callingUid == myUid

        internal fun enforceCallerAuthorized(
            callingUid: Int = Binder.getCallingUid(),
            myUid: Int = Process.myUid(),
            logDenied: (String) -> Unit = { message -> Log.w(KeeperHooks.TAG, message) },
        ) {
            if (!isAuthorizedCallerUid(callingUid, myUid)) {
                logDenied("DEXKIT_PROVIDER_DENIED callingUid=$callingUid myUid=$myUid")
                throw SecurityException("Unauthorized caller uid=$callingUid")
            }
        }

        /** Direct Boot 環境下でも安全に利用できる Device Protected Storage の SharedPreferences を返す。 */
        internal fun cachePrefs(context: Context): SharedPreferences =
            context
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        /** CrashGuard の報告状態を保存する Device Protected Storage の SharedPreferences を返す。 */
        internal fun guardStatusPrefs(context: Context): SharedPreferences =
            context
                .createDeviceProtectedStorageContext()
                .getSharedPreferences(GUARD_PREFS_NAME, Context.MODE_PRIVATE)

        /** 旧世代の遅延した報告が、新世代の稼働状態を上書きしないようにする。 */
        @Synchronized
        internal fun saveGuardReport(
            prefs: SharedPreferences,
            blocked: Boolean,
            failures: Int,
            moduleVersion: Int,
            fingerprint: String,
            resetEpoch: Long,
            hookStatus: String,
            bootCount: Int,
            reportedAt: Long,
        ): Boolean = runCatching {
            if (
                prefs.getInt(PREF_BOOT_COUNT, -1) == bootCount &&
                    prefs.getLong(KEY_REPORTED_AT, -1L) > reportedAt
            )
                return false
            prefs
                .edit()
                .putString(KEY_HOOK_STATUS, hookStatus)
                .putInt(PREF_BOOT_COUNT, bootCount)
                .putLong(KEY_REPORTED_AT, reportedAt)
                .putBoolean(PREF_GUARD_HAS_REPORT, true)
                .putBoolean(PREF_GUARD_BLOCKED, blocked)
                .putInt(PREF_GUARD_FAILURES, failures)
                .putInt(PREF_GUARD_MODULE_VERSION, moduleVersion)
                .putString(PREF_GUARD_FINGERPRINT, fingerprint)
                .putLong(PREF_GUARD_RESET_EPOCH, resetEpoch)
                .commit()
        }
            .getOrDefault(false)

        private fun ensureNativeLoadedLocked() {
            if (nativeLoaded) return
            System.loadLibrary("dexkit")
            nativeLoaded = true
        }

        internal fun resolveOutcomeInAppProcess(context: Context, feature: String): ScanOutcome =
            resolveFeatures(context, setOf(feature)).getValue(feature)

        internal fun warmupAll(context: Context) {
            resolveFeatures(context, ALLOWED_FEATURES)
        }

        private fun resolveFeatures(
            context: Context,
            features: Set<String>,
        ): Map<String, ScanOutcome> {
            val jar = File(DexFeatureCache.SERVICES_JAR)
            if (!jar.isFile || !jar.canRead()) {
                return features.associateWith {
                    ScanOutcome.Failed(IllegalStateException("services.jar を読み込めません"))
                }
            }
            return warmupWithStore(
                features,
                jar,
                cachePrefs(context),
                { ModuleApplication.dexCache },
                { missing -> scanBatchWithNative(jar, missing) },
            )
        }

        internal fun resolveWithStore(
            feature: String,
            jar: File,
            prefs: SharedPreferences,
            remotePrefsProvider: () -> SharedPreferences?,
            scanner: (String) -> ScanOutcome,
            logInfo: (String) -> Unit = { message -> Log.i(KeeperHooks.TAG, message) },
            logWarn: (String) -> Unit = { message -> Log.w(KeeperHooks.TAG, message) },
        ): ScanOutcome =
            warmupWithStore(
                    listOf(feature),
                    jar,
                    prefs,
                    remotePrefsProvider,
                    { mapOf(feature to scanner(feature)) },
                    logInfo,
                    logWarn,
                )
                .getValue(feature)

        /** 同時要求を直列化し、未解決の機能だけを一括で解析する。各保存先への書き込みも一度にまとめる。 */
        internal fun warmupWithStore(
            features: Collection<String>,
            jar: File,
            prefs: SharedPreferences,
            remotePrefsProvider: () -> SharedPreferences?,
            batchScanner: (List<String>) -> Map<String, ScanOutcome>,
            logInfo: (String) -> Unit = { message -> Log.i(KeeperHooks.TAG, message) },
            logWarn: (String) -> Unit = { message -> Log.w(KeeperHooks.TAG, message) },
        ): Map<String, ScanOutcome> =
            synchronized(scanLock) {
                val keys = features.associateWith { DexFeatureCache.buildKey(it, jar) }
                val results = mutableMapOf<String, ScanOutcome>()
                val encoded = mutableMapOf<String, String>()
                for ((feature, key) in keys) {
                    val raw = prefs.getString(key, null) ?: continue
                    val cached = DexFeatureCache.decode(raw) ?: continue
                    encoded[key] = raw
                    results[feature] =
                        if (cached.ready) ScanOutcome.Ready(cached.bindings)
                        else ScanOutcome.Missing
                }
                val missing = keys.keys.filterNot { it in results }
                if (missing.isNotEmpty()) {
                    val scanned = batchScanner(missing)
                    for (feature in missing) {
                        val outcome =
                            scanned[feature]
                                ?: ScanOutcome.Failed(IllegalStateException("解析結果がありません"))
                        results[feature] = outcome
                        if (outcome is ScanOutcome.Failed) {
                            // 一時的な失敗は未検出として保存せず、次回の解析で再試行する。
                            logWarn("DEXKIT_SCAN_FAILED feature=$feature ${outcome.error}")
                            continue
                        }
                        encoded[keys.getValue(feature)] = checkNotNull(outcome.encode())
                        logInfo("DEXKIT_RESOLVED feature=$feature")
                    }
                    saveChanged(prefs, encoded)
                }
                runCatching { remotePrefsProvider()?.let { saveChanged(it, encoded) } }
                    .onFailure { logWarn("DEXKIT_REMOTE_FAILED $it") }
                results
            }

        private fun ScanOutcome.encode(): String? =
            when (this) {
                is ScanOutcome.Ready -> DexFeatureCache.encode(true, bindings)
                ScanOutcome.Missing -> DexFeatureCache.encode(false, emptyMap())
                is ScanOutcome.Failed -> null
            }

        private fun scanBatchWithNative(
            jar: File,
            features: List<String>,
        ): Map<String, ScanOutcome> =
            try {
                ensureNativeLoadedLocked()
                DexKitBridge.create(jar.path).use { bridge ->
                    bridge.setThreadNum(2)
                    val results = LinkedHashMap<String, ScanOutcome>(features.size)
                    for (feature in features) {
                        results[feature] =
                            try {
                                val found = AccessibilityDexResolvers.scanFeature(feature, bridge)
                                if (!found.isNullOrEmpty()) {
                                    ScanOutcome.Ready(found)
                                } else {
                                    ScanOutcome.Missing
                                }
                            } catch (error: Throwable) {
                                ScanOutcome.Failed(error)
                            }
                    }
                    results
                }
            } catch (error: Throwable) {
                features.associateWith { ScanOutcome.Failed(error) }
            }

        private fun saveChanged(prefs: SharedPreferences, encoded: Map<String, String>) {
            val changes = encoded.filter { (key, value) -> prefs.getString(key, null) != value }
            if (changes.isEmpty()) return
            val edit = prefs.edit()
            val prefixes = changes.keys.map { it.substringBefore('|') + "|" }
            for (existing in prefs.all.keys) {
                if (existing !in changes && prefixes.any { existing.startsWith(it) })
                    edit.remove(existing)
            }
            changes.forEach { (key, value) -> edit.putString(key, value) }
            edit.commit()
        }
    }
}
