package net.ryuya_dev.accessibilitykeeper

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.CrashGuardPolicy
import dev.ryuya.xposedkit.CrashGuardState
import dev.ryuya.xposedkit.CrashGuardStorage
import java.io.File
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * system_server 向けブートループ防止 CrashGuard。
 *
 * 起動のたびに試行回数を記録する。既定では最低 15 秒待ってから 5 秒ごとに起動完了を確認し、完了を検知した時点か、遅くとも 50 秒で正常起動として確定する。
 *
 * 600 秒以内に 3 回連続で起動が完了しなかった場合は、次の起動からフック登録を抑止する。
 * モジュールのバージョン、Build.FINGERPRINT、手動リセットの世代番号のいずれかが変わると抑止を解除する。
 */
internal class SystemServerCrashGuard(
    private val stateFile: File = File(STATE_FILE),
    private val moduleVersion: Int = BuildConfig.VERSION_CODE,
    private val fingerprintProvider: () -> String = { currentFingerprint() },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val healthyDelayMs: Long = HEALTHY_DELAY_MS,
    private val windowMs: Long = WINDOW_MS,
    private val maxFailures: Int = MAX_FAILURES,
    private val logWarn: (String, Throwable?) -> Unit = { message, error ->
        if (error != null) Log.w(KeeperHooks.TAG, message, error)
        else Log.w(KeeperHooks.TAG, message)
    },
    private val logInfo: (String) -> Unit = { message -> Log.i(KeeperHooks.TAG, message) },
    private val onStateReported: ((GuardState) -> Unit)? = null,
    private val healthyMinDelayMs: Long = CrashGuardPolicy.DEFAULT_SYSTEM_BOOT_HEALTHY_MIN_DELAY_MS,
    private val bootPollIntervalMs: Long = CrashGuardPolicy.DEFAULT_SYSTEM_BOOT_POLL_INTERVAL_MS,
    private val isBootCompleted: () -> Boolean = CrashGuardPolicy::isSystemBootCompleted,
) {
    /** 起動判定とアプリへの報告に使う保護状態のスナップショット。 */
    internal data class GuardState(
        val moduleVersion: Int = 0,
        val fingerprint: String = "",
        val resetEpoch: Long = 0L,
        val pending: Boolean = false,
        val pendingAtMs: Long = 0L,
        val failures: Int = 0,
        val windowStartMs: Long = 0L,
        val blocked: Boolean = false,
        val hookStatus: HookStatus = HookStatus.UNKNOWN,
    )

    internal enum class HookStatus {
        UNKNOWN,
        INSTALLED,
        FAILED,
        SUPPRESSED,
    }

    /** 起動試行時の判定結果。 */
    internal data class AttemptResult(
        val allowed: Boolean,
        val state: GuardState,
        val resetTriggered: Boolean = false,
    )

    private val lock = Any()
    private val scheduler =
        ScheduledThreadPoolExecutor(1) { task ->
                Thread(task, "AccessibilityKeeperCrashGuard").apply { isDaemon = true }
            }
            .apply {
                setKeepAliveTime(10L, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
                removeOnCancelPolicy = true
            }

    internal val isShutdown: Boolean
        get() = scheduler.isShutdown

    internal val allowsCoreThreadTimeOut: Boolean
        get() = scheduler.allowsCoreThreadTimeOut()

    private var scheduledHealthy: CancelHandle? = null
    private var generation: Long = 0L
    private var lastState: GuardState? = null

    /**
     * 起動試行を開始し、フック登録を許可するかどうかを判定する。
     *
     * @param resetEpoch RemotePreferences から取得した手動リセット世代番号（未取得時は null）
     * @param isHotReload ホットリロード経由の再登録であれば true（直前の未完了状態をクラッシュとみなさない）
     */
    fun beginAttempt(resetEpoch: Long?, isHotReload: Boolean = false): AttemptResult {
        val result =
            synchronized(lock) {
                cancelScheduledHealthyLocked()
                val hadExisting = stateFile.isFile
                val existing = loadLocked()
                val fingerprint = fingerprintProvider()
                val effectiveEpoch = resetEpoch ?: existing.resetEpoch
                val epochChanged = resetEpoch != null && existing.resetEpoch != resetEpoch
                val resetTriggered =
                    hadExisting &&
                        (existing.moduleVersion != moduleVersion ||
                            existing.scopeSignature != fingerprint ||
                            epochChanged)

                val current =
                    when {
                        // 共有ライブラリが自動判定しない 0 への変更も含め、世代変更時は初期化する。
                        epochChanged ->
                            CrashGuardPolicy.evaluateHealthy(
                                moduleVersion,
                                fingerprint,
                                effectiveEpoch,
                            )
                        // ホットリロードは同じ起動の続きなので、今回加算される 1 回分を差し引く。
                        isHotReload &&
                            !resetTriggered &&
                            !existing.disabled &&
                            existing.strikes > 0 -> existing.copy(strikes = existing.strikes - 1)
                        else -> existing
                    }
                // 共有ライブラリの回数には、まだ失敗が確定していない今回の起動も含まれる。
                val (evalAllowed, nextKit) =
                    CrashGuardPolicy.evaluateBegin(
                        current = current,
                        moduleVersion = moduleVersion,
                        scopeSignature = fingerprint,
                        resetEpoch = effectiveEpoch,
                        nowMs = clockMs(),
                        maxStrikes = maxFailures + 1,
                        strikeWindowMs = windowMs,
                    )
                val allowed = evalAllowed && !nextKit.disabled
                // 確定済みの抑止は再保存しない。新しい状態を保存できない場合は起動を許可する。
                val alreadyBlocked = existing.disabled && !resetTriggered
                val saved = alreadyBlocked || saveLocked(nextKit)
                val state = nextKit.toGuardState(blocked = saved && !allowed)
                val attempt =
                    AttemptResult(
                        allowed = !state.blocked,
                        state = state,
                        resetTriggered = resetTriggered,
                    )
                if (saved) logAttempt(attempt, alreadyBlocked, isHotReload)
                lastState = state
                attempt
            }
        notifyReported(result.state)
        return result
    }

    private fun logAttempt(result: AttemptResult, alreadyBlocked: Boolean, isHotReload: Boolean) {
        val state = result.state
        when {
            result.resetTriggered ->
                logInfo("CRASH_GUARD_RESET version=$moduleVersion epoch=${state.resetEpoch}")
            alreadyBlocked ->
                logWarn(
                    "CRASH_GUARD_BLOCKED failures=${state.failures} version=$moduleVersion",
                    null,
                )
            state.blocked ->
                logWarn(
                    "CRASH_GUARD_TRIPPED failures=${state.failures}/$maxFailures windowMs=$windowMs",
                    null,
                )
            !isHotReload && state.failures > 0 ->
                logWarn(
                    "CRASH_GUARD_INCOMPLETE_PREVIOUS failures=${state.failures}/$maxFailures",
                    null,
                )
        }
    }

    /** 起動の安定判定とフック登録は別に記録する。登録前は成功を報告しない。 */
    fun reportInstallation(installed: Boolean) {
        val updated =
            synchronized(lock) {
                if (scheduler.isShutdown) return
                val previous = lastState ?: GuardState(moduleVersion, fingerprintProvider())
                if (previous.blocked) return
                previous
                    .copy(hookStatus = if (installed) HookStatus.INSTALLED else HookStatus.FAILED)
                    .also { lastState = it }
            }
        notifyReported(updated)
    }

    /** 起動完了の検知または待ち時間の上限到達で正常起動を確定する処理を予約する。 */
    fun scheduleHealthy() {
        synchronized(lock) {
            if (scheduler.isShutdown) return
            cancelScheduledHealthyLocked()
            val expectedGeneration = generation
            scheduledHealthy =
                CrashGuardPolicy.scheduleSystemHealthy(
                    executor = scheduler,
                    onHealthy = Runnable { markHealthyInternal(expectedGeneration) },
                    minDelayMs = healthyMinDelayMs,
                    maxDelayMs = healthyDelayMs,
                    pollIntervalMs = bootPollIntervalMs,
                    isBootCompleted = isBootCompleted,
                )
        }
    }

    /** ホットリロード時などに予約済みの起動完了確認を取り消す。 */
    fun cancelScheduledHealthy() {
        synchronized(lock) { cancelScheduledHealthyLocked() }
    }

    /** 現在の起動試行を正常完了として記録する。 */
    fun markHealthy() {
        markHealthyInternal(expectedGeneration = null)
    }

    /** 保存中のワーカーが保護状態のロックを持っていても、停止要求を遅らせない。 */
    fun shutdown() {
        scheduler.shutdownNow()
    }

    fun awaitRetire(deadline: RetirementDeadline): Boolean = deadline.await(scheduler)

    private fun markHealthyInternal(expectedGeneration: Long?) {
        val updated =
            synchronized(lock) {
                if (
                    scheduler.isShutdown ||
                        (expectedGeneration != null && expectedGeneration != generation)
                ) {
                    return
                }
                scheduledHealthy = null
                val effectiveEpoch =
                    if (stateFile.isFile) loadLocked().resetEpoch else lastState?.resetEpoch ?: 0L
                val nextKit =
                    CrashGuardPolicy.evaluateHealthy(
                        moduleVersion,
                        fingerprintProvider(),
                        effectiveEpoch,
                    )
                saveLocked(nextKit)
                val healthy =
                    nextKit
                        .toGuardState()
                        .copy(
                            hookStatus = lastState?.hookStatus ?: HookStatus.UNKNOWN,
                        )
                lastState = healthy
                logInfo("CRASH_GUARD_HEALTHY version=$moduleVersion")
                healthy
            }
        notifyReported(updated)
    }

    private fun cancelScheduledHealthyLocked() {
        generation += 1L
        scheduledHealthy?.cancel()
        scheduledHealthy = null
    }

    private fun notifyReported(state: GuardState) {
        val callback = onStateReported ?: return
        runCatching { callback(state) }
            .onFailure { error ->
                logWarn("CRASH_GUARD_REPORT_FAILED", error)
            }
    }

    private fun CrashGuardState.toGuardState(blocked: Boolean = disabled): GuardState {
        val failures = if (blocked) maxFailures else (strikes - 1).coerceAtLeast(0)
        val pending = !blocked && strikes > 0
        return GuardState(
            moduleVersion = moduleVersion,
            fingerprint = scopeSignature,
            resetEpoch = resetEpoch,
            pending = pending,
            pendingAtMs = if (pending) lastAttemptAtMs else 0L,
            failures = failures,
            windowStartMs = if (failures > 0) windowStartAtMs else 0L,
            blocked = blocked,
            hookStatus = if (blocked) HookStatus.SUPPRESSED else HookStatus.UNKNOWN,
        )
    }

    private fun loadLocked(): CrashGuardState =
        CrashGuardStorage.read(stateFile, signatureKey = PROP_FINGERPRINT, onWarn = logWarn)

    private fun saveLocked(state: CrashGuardState): Boolean =
        CrashGuardStorage.write(
            stateFile,
            state,
            signatureKey = PROP_FINGERPRINT,
            comment = "AccessibilityKeeper の起動保護",
            onWarn = logWarn,
        )

    companion object {
        const val STATE_FILE = "/data/system/accessibilitykeeper_crash_guard.properties"
        const val KEY_RESET_EPOCH = "crash_guard_reset_epoch"
        const val WINDOW_MS = CrashGuardPolicy.DEFAULT_STRIKE_WINDOW_MS
        const val MAX_FAILURES = CrashGuardPolicy.DEFAULT_MAX_STRIKES
        const val HEALTHY_DELAY_MS = CrashGuardPolicy.DEFAULT_SYSTEM_HEALTHY_DELAY_MS

        // 旧形式の定数は互換性のため残し、共有ライブラリには端末識別用のキーだけを指定する。
        private const val PROP_MODULE_VERSION = "module_version"
        private const val PROP_FINGERPRINT = "fingerprint"
        private const val PROP_RESET_EPOCH = "reset_epoch"
        private const val PROP_PENDING = "pending"
        private const val PROP_PENDING_AT = "pending_at_ms"
        private const val PROP_FAILURES = "failures"
        private const val PROP_WINDOW_START = "window_start_ms"
        private const val PROP_BLOCKED = "blocked"

        internal fun currentFingerprint(): String = runCatching {
            Build.FINGERPRINT
        }
            .getOrNull()
            .orEmpty()

        /** RemotePreferences から現在の手動リセット世代番号を読み取る。 */
        fun readResetEpoch(settings: SharedPreferences?): Long? = runCatching {
            if (settings == null || !settings.contains(KEY_RESET_EPOCH)) {
                null
            } else {
                settings.getLong(KEY_RESET_EPOCH, 0L)
            }
        }
            .getOrNull()

        /** system_server からアプリ側 DexKitProvider へ保護状態を非同期報告するための Bundle を構築する。 */
        internal fun toReportBundle(state: GuardState): Bundle =
            Bundle().apply {
                putBoolean(DexKitProvider.KEY_GUARD_BLOCKED, state.blocked)
                putString(DexKitProvider.KEY_HOOK_STATUS, state.hookStatus.name)
                putInt(DexKitProvider.KEY_GUARD_FAILURES, state.failures)
                putInt(DexKitProvider.KEY_GUARD_MODULE_VERSION, state.moduleVersion)
                putString(DexKitProvider.KEY_GUARD_FINGERPRINT, state.fingerprint)
                putLong(DexKitProvider.KEY_GUARD_RESET_EPOCH, state.resetEpoch)
            }

        internal fun bootCount(context: Context): Int = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }
            .getOrDefault(-1)

        /** 前回起動や別ビルドの報告を今回のフック稼働状態として扱わない。 */
        internal fun readReportedStatus(
            prefs: SharedPreferences,
            currentResetEpoch: Long?,
            bootCount: Int,
            moduleVersion: Int = BuildConfig.VERSION_CODE,
            fingerprint: String = currentFingerprint(),
        ): StatusReport {
            if (
                !prefs.getBoolean(DexKitProvider.PREF_GUARD_HAS_REPORT, false) ||
                    bootCount < 0 ||
                    prefs.getInt(DexKitProvider.PREF_BOOT_COUNT, -1) != bootCount ||
                    prefs.getInt(DexKitProvider.PREF_GUARD_MODULE_VERSION, -1) != moduleVersion ||
                    prefs.getString(DexKitProvider.PREF_GUARD_FINGERPRINT, null) != fingerprint
            ) {
                return StatusReport()
            }
            val epoch = prefs.getLong(DexKitProvider.PREF_GUARD_RESET_EPOCH, 0L)
            if (currentResetEpoch != null && currentResetEpoch != epoch) {
                return StatusReport(guard = ReportedStatus.RESET_PENDING)
            }
            if (prefs.getBoolean(DexKitProvider.PREF_GUARD_BLOCKED, false)) {
                val failures = prefs.getInt(DexKitProvider.PREF_GUARD_FAILURES, 0)
                return StatusReport(HookStatus.SUPPRESSED, ReportedStatus.Blocked(failures))
            }
            val hook =
                when (prefs.getString(DexKitProvider.KEY_HOOK_STATUS, null)) {
                    HookStatus.INSTALLED.name -> HookStatus.INSTALLED
                    HookStatus.FAILED.name -> HookStatus.FAILED
                    else -> HookStatus.UNKNOWN
                }
            return StatusReport(hook, ReportedStatus.Allowed)
        }
    }

    internal data class StatusReport(
        val hook: HookStatus = HookStatus.UNKNOWN,
        val guard: ReportedStatus = ReportedStatus.UNKNOWN,
    )

    /** アプリ UI 向けの保護状態表現。 */
    internal sealed interface ReportedStatus {
        data object UNKNOWN : ReportedStatus

        data object Allowed : ReportedStatus

        data object RESET_PENDING : ReportedStatus

        data class Blocked(val failures: Int) : ReportedStatus
    }
}
