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
}
