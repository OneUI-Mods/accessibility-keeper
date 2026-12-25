package net.ryuya_dev.accessibilitykeeper

import dev.ryuya.xposedkit.CrashGuardState
import dev.ryuya.xposedkit.CrashGuardStorage
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 共有ライブラリの保存状態と、フック側で扱う起動判定・報告内容の対応を検証する。 */
class SystemServerCrashGuardKitTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var file: File
    private lateinit var guard: SystemServerCrashGuard
    private var now = 1_000L
    private val reports = mutableListOf<SystemServerCrashGuard.GuardState>()

    @Before
    fun setUp() {
        file = File(temp.root, "guard.properties")
        guard =
            SystemServerCrashGuard(
                stateFile = file,
                moduleVersion = 16,
                fingerprintProvider = { "fp" },
                clockMs = { now },
                maxFailures = 2,
                logWarn = { _, _ -> },
                logInfo = {},
                onStateReported = { reports += it },
            )
    }

    @After fun tearDown() = guard.shutdown()

    @Test
    fun hotReloadKeepsPreviousFailuresAndHealthyPreservesEpoch() {
        val first = guard.beginAttempt(resetEpoch = 7L)
        assertFalse(first.resetTriggered)
        assertEquals(0L, first.state.windowStartMs)

        now += 100L
        val second = guard.beginAttempt(resetEpoch = null)
        assertEquals(1, second.state.failures)
        assertEquals(1_000L, second.state.windowStartMs)
        assertEquals(7L, second.state.resetEpoch)

        now += 100L
        val reload = guard.beginAttempt(resetEpoch = null, isHotReload = true)
        assertTrue(reload.allowed)
        assertEquals(second.state.copy(pendingAtMs = now), reload.state)
        assertEquals(reload.state, reports.last())

        guard.markHealthy()
        assertEquals(
            CrashGuardState(moduleVersion = 16, scopeSignature = "fp", resetEpoch = 7L),
            CrashGuardStorage.read(file, signatureKey = "fingerprint"),
        )
        assertEquals(SystemServerCrashGuard.GuardState(16, "fp", 7L), reports.last())
    }

    @Test
    fun hotReloadKeepsBlockUntilEpochIsResetToZero() {
        repeat(2) { assertTrue(guard.beginAttempt(resetEpoch = 7L).allowed) }
        val blocked = guard.beginAttempt(resetEpoch = 7L)
        assertFalse(blocked.allowed)
        assertTrue(blocked.state.blocked)
        assertEquals(2, blocked.state.failures)
        assertFalse(blocked.state.pending)
        assertEquals(0L, blocked.state.pendingAtMs)
        assertEquals(blocked, guard.beginAttempt(resetEpoch = null, isHotReload = true))

        val reset = guard.beginAttempt(resetEpoch = 0L, isHotReload = true)
        assertTrue(reset.allowed)
        assertTrue(reset.resetTriggered)
        assertTrue(reset.state.pending)
        assertEquals(0, reset.state.failures)
        assertEquals(0L, reset.state.resetEpoch)
        assertEquals(1, guard.beginAttempt(resetEpoch = 0L).state.failures)
    }

    @Test
    fun onlyConfirmedRegistrationCanReportInstalledAndHealthyDoesNotMaskFailure() {
        guard.beginAttempt(resetEpoch = 0L)
        assertEquals(SystemServerCrashGuard.HookStatus.UNKNOWN, reports.last().hookStatus)
        guard.markHealthy()
        assertEquals(SystemServerCrashGuard.HookStatus.UNKNOWN, reports.last().hookStatus)
        guard.beginAttempt(resetEpoch = 0L)
        guard.reportInstallation(installed = false)
        guard.markHealthy()
        assertEquals(SystemServerCrashGuard.HookStatus.FAILED, reports.last().hookStatus)
        guard.beginAttempt(resetEpoch = 0L, isHotReload = true)
        guard.reportInstallation(installed = true)
        guard.markHealthy()
        assertEquals(SystemServerCrashGuard.HookStatus.INSTALLED, reports.last().hookStatus)
        guard.scheduleHealthy()
        guard.shutdown()
        assertTrue(guard.awaitRetire(RetirementDeadline()))
    }

    @Test
    fun blockedAttemptCannotReportSuccessfulInstallation() {
        repeat(3) { guard.beginAttempt(resetEpoch = 0L) }
        assertTrue(reports.last().blocked)
        guard.reportInstallation(installed = true)
        assertEquals(SystemServerCrashGuard.HookStatus.SUPPRESSED, reports.last().hookStatus)
    }

    @Test
    fun absentStaleOrUnrecognizedReportsNeverShowInstalled() {
        val prefs = InMemorySharedPreferences()
        fun status(
            epoch: Long? = 7L,
            boot: Int = 2,
            version: Int = 24,
            fingerprint: String = "fp",
        ) = SystemServerCrashGuard.readReportedStatus(prefs, epoch, boot, version, fingerprint)
        fun report(hook: String, time: Long, blocked: Boolean = false) =
            DexKitProvider.saveGuardReport(prefs, blocked, 3, 24, "fp", 7L, hook, 2, time)
        val unknown = SystemServerCrashGuard.StatusReport()
        assertEquals(unknown, status())
        assertTrue(report("invalid", 1L))
        assertEquals(SystemServerCrashGuard.HookStatus.UNKNOWN, status().hook)
        assertTrue(report("INSTALLED", 3L))
        assertFalse(report("FAILED", 2L))
        assertEquals(SystemServerCrashGuard.HookStatus.INSTALLED, status().hook)
        assertEquals(SystemServerCrashGuard.HookStatus.INSTALLED, status(epoch = null).hook)
        assertEquals(unknown, status(boot = 3))
        assertEquals(unknown, status(version = 25))
        assertEquals(unknown, status(fingerprint = "updated"))
        assertEquals(SystemServerCrashGuard.HookStatus.UNKNOWN, status(epoch = 8L).hook)
        assertEquals(SystemServerCrashGuard.ReportedStatus.RESET_PENDING, status(epoch = 8L).guard)
        assertTrue(report("FAILED", 4L))
        assertEquals(SystemServerCrashGuard.HookStatus.FAILED, status().hook)
        assertEquals(SystemServerCrashGuard.ReportedStatus.Allowed, status().guard)
        assertTrue(report("INSTALLED", 5L, blocked = true))
        assertEquals(SystemServerCrashGuard.HookStatus.SUPPRESSED, status().hook)
        assertEquals(SystemServerCrashGuard.ReportedStatus.Blocked(3), status().guard)
    }
}
