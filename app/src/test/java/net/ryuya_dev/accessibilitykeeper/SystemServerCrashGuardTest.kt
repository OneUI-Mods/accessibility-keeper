package net.ryuya_dev.accessibilitykeeper

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** SystemServerCrashGuard のブートループ抑止・解除・遅延確定・I/O エラー記録を検証するテスト。 */
class SystemServerCrashGuardTest {
    @get:Rule val temp = TemporaryFolder()
    private val minimumDelayMs = 20L
    private val pollIntervalMs = 30L

    @Test
    fun schedulerTimesOutWhenIdleAndIgnoresRequestsAfterShutdown() {
        val guard = SystemServerCrashGuard(stateFile = File(temp.root, "guard.properties"))
        try {
            assertTrue(guard.allowsCoreThreadTimeOut)
            assertFalse(guard.isShutdown)
            guard.scheduleHealthy()
        } finally {
            guard.shutdown()
        }
        assertTrue(guard.isShutdown)
        guard.scheduleHealthy()
        assertTrue(guard.isShutdown)
    }

    @Test
    fun blocksAfterThreeConsecutiveIncompleteStartupsWithinWindow() {
        val file = File(temp.root, "guard.properties")
        val now = AtomicLong(1_000_000L)
        val warnings = mutableListOf<String>()
        val guard =
            SystemServerCrashGuard(
                stateFile = file,
                moduleVersion = 16,
                fingerprintProvider = { "fp-1" },
                clockMs = { now.get() },
                healthyDelayMs = 50_000L,
                windowMs = 600_000L,
                maxFailures = 3,
                logWarn = { msg, _ -> warnings += msg },
                logInfo = {},
            )
        try {
            // 1 回目の起動開始（未完了のまま終了想定）
            val attempt1 = guard.beginAttempt(resetEpoch = 0L)
            assertTrue(attempt1.allowed)
            assertEquals(0, attempt1.state.failures)

            // 2 回目の起動（1 回目未完了を計上）
            now.addAndGet(30_000L)
            val attempt2 = guard.beginAttempt(resetEpoch = 0L)
            assertTrue(attempt2.allowed)
            assertEquals(1, attempt2.state.failures)

            // 3 回目の起動（2 回目未完了を計上）
            now.addAndGet(30_000L)
            val attempt3 = guard.beginAttempt(resetEpoch = 0L)
            assertTrue(attempt3.allowed)
            assertEquals(2, attempt3.state.failures)

            // 4 回目の起動（3 回連続未完了で自動抑止発動）
            now.addAndGet(30_000L)
            val attempt4 = guard.beginAttempt(resetEpoch = 0L)
            assertFalse(attempt4.allowed)
            assertTrue(attempt4.state.blocked)
            assertEquals(3, attempt4.state.failures)

            // 以降の起動も抑止を維持する
            now.addAndGet(30_000L)
            val attempt5 = guard.beginAttempt(resetEpoch = 0L)
            assertFalse(attempt5.allowed)
            assertTrue(attempt5.state.blocked)
            assertTrue(warnings.any { it.contains("CRASH_GUARD_TRIPPED") })
        } finally {
            guard.shutdown()
        }
    }

    @Test
    fun resetsAutomaticallyOnVersionFingerprintAndManualEpochChange() {
        val file = File(temp.root, "guard.properties")
        val now = AtomicLong(2_000_000L)
        var version = 16
        var fingerprint = "fp-a"

        fun createGuard() =
            SystemServerCrashGuard(
                stateFile = file,
                moduleVersion = version,
                fingerprintProvider = { fingerprint },
                clockMs = { now.get() },
                logWarn = { _, _ -> },
                logInfo = {},
            )

        // 3 回連続未完了でブロック状態にする
        val guard1 = createGuard()
        try {
            repeat(3) {
                assertTrue(guard1.beginAttempt(resetEpoch = 0L).allowed)
                now.addAndGet(10_000L)
            }
            assertFalse(guard1.beginAttempt(resetEpoch = 0L).allowed)
        } finally {
            guard1.shutdown()
        }

        // モジュール版更新で自動解除
        version = 17
        val guard2 = createGuard()
        try {
            val afterUpdate = guard2.beginAttempt(resetEpoch = 0L)
            assertTrue(afterUpdate.allowed)
            assertTrue(afterUpdate.resetTriggered)
            assertFalse(afterUpdate.state.blocked)

            // 再度ブロック状態へ
            repeat(2) {
                now.addAndGet(10_000L)
                assertTrue(guard2.beginAttempt(resetEpoch = 0L).allowed)
            }
            now.addAndGet(10_000L)
            assertFalse(guard2.beginAttempt(resetEpoch = 0L).allowed)
        } finally {
            guard2.shutdown()
        }

        // Build.FINGERPRINT 更新で自動解除
        fingerprint = "fp-b"
        val guard3 = createGuard()
        try {
            val afterFp = guard3.beginAttempt(resetEpoch = 0L)
            assertTrue(afterFp.allowed)
            assertTrue(afterFp.resetTriggered)

            // 再度ブロック状態へ
            repeat(2) {
                now.addAndGet(10_000L)
                assertTrue(guard3.beginAttempt(resetEpoch = 0L).allowed)
            }
            now.addAndGet(10_000L)
            assertFalse(guard3.beginAttempt(resetEpoch = 0L).allowed)

            // 手動リセット (resetEpoch=1) で解除し、直後のクラッシュは確実に 1 回目として計上される
            now.addAndGet(10_000L)
            val afterManualReset = guard3.beginAttempt(resetEpoch = 1L)
            assertTrue(afterManualReset.allowed)
            assertTrue(afterManualReset.resetTriggered)
            assertEquals(1L, afterManualReset.state.resetEpoch)

            now.addAndGet(10_000L)
            val firstCrashAfterReset = guard3.beginAttempt(resetEpoch = 1L)
            assertTrue(firstCrashAfterReset.allowed)
            assertFalse(firstCrashAfterReset.resetTriggered)
            assertEquals(1, firstCrashAfterReset.state.failures)
        } finally {
            guard3.shutdown()
        }
    }

    @Test
    fun expiresOldFailuresOutsideWindowAndSupportsHotReloadWithoutFalseCount() {
        val file = File(temp.root, "guard.properties")
        val now = AtomicLong(3_000_000L)
        val guard =
            SystemServerCrashGuard(
                stateFile = file,
                moduleVersion = 16,
                fingerprintProvider = { "fp-1" },
                clockMs = { now.get() },
                windowMs = 600_000L,
                maxFailures = 3,
                logWarn = { _, _ -> },
                logInfo = {},
            )
        try {
            // 1 回目の起動開始後、ホットリロードは未完了クラッシュとして誤計上しない
            assertTrue(guard.beginAttempt(resetEpoch = 0L).allowed)
            now.addAndGet(5_000L)
            val reloaded = guard.beginAttempt(resetEpoch = 0L, isHotReload = true)
            assertTrue(reloaded.allowed)
            assertEquals(0, reloaded.state.failures)

            // 600 秒超の経過後は古い未完了状態をリセットする
            now.addAndGet(600_001L)
            val afterWindow = guard.beginAttempt(resetEpoch = 0L)
            assertTrue(afterWindow.allowed)
            assertEquals(0, afterWindow.state.failures)
        } finally {
            guard.shutdown()
        }
    }

    @Test
    fun delayedHealthyMarksStateHealthyAndCanBeCancelledOnHotReload() {
        val file = File(temp.root, "guard.properties")
        val now = AtomicLong(4_000_000L)
        val healthyLatch = CountDownLatch(1)
        val guard =
            SystemServerCrashGuard(
                stateFile = file,
                moduleVersion = 16,
                fingerprintProvider = { "fp-1" },
                clockMs = { now.get() },
                healthyDelayMs = 60L,
                logWarn = { _, _ -> },
                logInfo = { if (it.contains("CRASH_GUARD_HEALTHY")) healthyLatch.countDown() },
            )
        try {
            assertTrue(guard.beginAttempt(resetEpoch = 0L).allowed)
            guard.scheduleHealthy()
            // ホットリロード想定で即座にキャンセルすると未完了のまま残る
            guard.cancelScheduledHealthy()
            Thread.sleep(100L)
            assertEquals(1L, healthyLatch.count)

            // 改めてスケジュールすると正常確定される
            guard.scheduleHealthy()
            assertTrue(healthyLatch.await(2, TimeUnit.SECONDS))

            // 正常確定後の次回起動では失敗回数が増えない
            now.addAndGet(10_000L)
            val nextBoot = guard.beginAttempt(resetEpoch = 0L)
            assertTrue(nextBoot.allowed)
            assertEquals(0, nextBoot.state.failures)
        } finally {
            guard.shutdown()
        }
    }

    @Test
    fun pollsUntilBootCompletesAndMarksHealthyBeforeMaximumDelay() {
        val healthy = CountDownLatch(1)
        val checkTimes = mutableListOf<Long>()
        val guard =
            pollingGuard(healthy) {
                checkTimes += System.nanoTime()
                checkTimes.size == 3
            }
        try {
            assertTrue(guard.beginAttempt(resetEpoch = 0L).allowed)
            val scheduledAt = System.nanoTime()
            guard.scheduleHealthy()

            // 上限の 5 秒を待たず、3 回目の確認で正常起動が確定する。
            assertTrue(healthy.await(2, TimeUnit.SECONDS))
            assertEquals(3, checkTimes.size)
            assertTrue(
                checkTimes.first() - scheduledAt >= TimeUnit.MILLISECONDS.toNanos(minimumDelayMs),
            )
            for ((previous, current) in checkTimes.zipWithNext()) {
                assertTrue(current - previous >= TimeUnit.MILLISECONDS.toNanos(pollIntervalMs))
            }
            assertEquals(0, guard.beginAttempt(resetEpoch = 0L).state.failures)
        } finally {
            guard.shutdown()
        }
    }

    @Test
    fun cancellingDuringPollingStopsBootChecksAndLeavesStartupPending() {
        val healthy = CountDownLatch(1)
        val incompleteChecks = CountDownLatch(2)
        val bootCompleted = AtomicBoolean(false)
        val checkedAfterCancel = AtomicBoolean(false)
        val guard =
            pollingGuard(healthy) {
                val completed = bootCompleted.get()
                if (completed) checkedAfterCancel.set(true) else incompleteChecks.countDown()
                completed
            }
        try {
            assertTrue(guard.beginAttempt(resetEpoch = 0L).allowed)
            guard.scheduleHealthy()
            assertTrue(incompleteChecks.await(2, TimeUnit.SECONDS))
            guard.cancelScheduledHealthy()
            bootCompleted.set(true)

            // 世代の照合で正常確定を防ぐだけでなく、次の確認自体も取り消される。
            assertFalse(healthy.await(200, TimeUnit.MILLISECONDS))
            assertFalse(checkedAfterCancel.get())
            assertEquals(1, guard.beginAttempt(resetEpoch = 0L).state.failures)
        } finally {
            guard.shutdown()
        }
    }

    private fun pollingGuard(healthy: CountDownLatch, isBootCompleted: () -> Boolean) =
        SystemServerCrashGuard(
            stateFile = File(temp.root, "guard.properties"),
            moduleVersion = 16,
            fingerprintProvider = { "fp-1" },
            healthyDelayMs = 5_000L,
            logWarn = { _, _ -> },
            logInfo = { if (it.contains("CRASH_GUARD_HEALTHY")) healthy.countDown() },
            healthyMinDelayMs = minimumDelayMs,
            bootPollIntervalMs = pollIntervalMs,
            isBootCompleted = isBootCompleted,
        )

    @Test
    fun logsWarningOnIoFailureWhenStatePathIsDirectory() {
        val dirInsteadOfFile = temp.newFolder("not_a_file")
        val warnings = mutableListOf<String>()
        val guard =
            SystemServerCrashGuard(
                stateFile = dirInsteadOfFile,
                moduleVersion = 16,
                fingerprintProvider = { "fp-1" },
                logWarn = { msg, _ -> warnings += msg },
                logInfo = {},
            )
        try {
            val result = guard.beginAttempt(resetEpoch = 0L)
            assertTrue(result.allowed)
            assertTrue(warnings.isNotEmpty())
        } finally {
            guard.shutdown()
        }
    }
}
