package net.ryuya_dev.accessibilitykeeper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceRetentionTest {
    private val retention = ServiceRetention<String> { it.substringBefore('/') }
    private val key = ServiceKey(0, "app/First")
    private val workKey = key.copy(userId = 10)
    private val connection = Any()
    private val client = Any()

    @Test
    fun earlyBootAndOrdinaryCrashesDoNotReconnect() {
        assertFalse(retention.consume(key, connection, client, 0L))
        assertFalse(retention.consume(key, connection, client, 9_999L))
        retention.reconnect(key, connection, client, 10_000L)
        assertFalse(retention.consume(workKey, connection, client, 10_010L))
        assertTrue(retention.consume(key, connection, client, 10_020L))
        assertFalse(retention.consume(key, connection, client, 10_030L))
    }

    @Test
    fun newConnectionOrReplacedClientCannotUsePreviousForceStop() {
        retention.reconnect(key, connection, client, 10L)
        assertFalse(retention.consume(key, Any(), client, 11L))
        retention.reconnect(key, connection, client, 12L)
        assertFalse(retention.consume(key, connection, Any(), 13L))
        retention.reconnect(key, null, null, 14L)
        assertFalse(retention.consume(key, connection, null, 15L))
        retention.reconnect(key, connection, null, 16L)
        assertFalse(retention.consume(key, connection, client, 17L))
    }

    @Test
    fun movingToWaitingInvalidatesOnlyThatUsersRecord() {
        retention.reconnect(key, connection, client, 0L)
        retention.reconnect(workKey, connection, client, 0L)
        retention.waitForLaunch(key)
        assertFalse(retention.consume(key, connection, client, 1L))
        assertTrue(retention.consume(workKey, connection, client, 1L))
        retention.reconnect(key, connection, client, 2L)
        assertFalse(retention.hasWaiting(0))
    }

    @Test
    fun expiredRecordsAreRejectedAndPruned() {
        retention.reconnect(key, connection, client, 1L)
        assertFalse(retention.consume(key, connection, client, 10_001L))
        retention.reconnect(key, connection, client, 2L)
        retention.reconnect(workKey, connection, client, 3L)
        retention.pruneRecent(10_002L)
        assertFalse(retention.consume(key, connection, client, 9_999L))
        assertTrue(retention.consume(workKey, connection, client, 10_002L))
    }

    @Test
    fun legacySnapshotOnlyRestoresCurrentUsersEnabledAndCrashedServices() {
        val saved = setOf("app/First", "app/Disabled", "app/Running")
        val enabled = setOf("app/First", "app/Running", "other/Second")
        val crashed = setOf("app/First", "app/Disabled", "other/Second")
        retention.restoreLegacy(10, saved, enabled, crashed)
        assertEquals(mapOf(10 to setOf("app/First")), retention.snapshot())
        assertFalse(retention.hasWaiting(0))
    }

    @Test
    fun resumeRechecksOncePerUserAndPackageAfterRegistering() {
        val second = key.copy(component = "app/Second")
        listOf(key, second, workKey).forEach(retention::waitForLaunch)
        val saved = retention.snapshot()
        val restored = ServiceRetention<String> { it.substringBefore('/') }
        for ((user, names) in saved) restored.restore(user, names)
        val listening = mutableSetOf<Int>()
        val queries = mutableListOf<Pair<Int, String>>()
        val crashed = saved.mapValues { it.value.toMutableSet() }
        val notifications = mutableListOf<Int>()
        restored.resume(
            register = { listening.add(it) },
            isStopped = { user, pkg ->
                assertTrue(user in listening)
                queries.add(user to pkg)
                user == 10
            },
            release = { user, names ->
                crashed.getValue(user).removeAll(names)
                notifications.add(user)
            },
            stopIfIdle = { listening.removeAll { !restored.hasWaiting(it) } },
        )
        assertEquals(listOf(0 to "app", 10 to "app"), queries)
        assertEquals(setOf(10), listening)
        assertEquals(listOf(0), notifications)
        assertTrue(crashed.getValue(0).isEmpty())
        assertEquals(setOf(key.component), crashed.getValue(10))
        assertEquals(mapOf(10 to setOf(key.component)), restored.snapshot())
        assertEquals(saved, retention.snapshot())

        restored.onUnstopped(0, "app") { _, _ -> error("別ユーザーの通知です") }
        restored.onUnstopped(10, "other") { _, _ -> error("別パッケージの通知です") }
        assertTrue(restored.hasWaiting(10, "app"))
        restored.onUnstopped(10, "app") { user, _ -> notifications.add(user) }
        assertEquals(listOf(0, 10), notifications)
        assertTrue(restored.snapshot().isEmpty())
    }

    @Test
    fun lastPackageLaunchedDuringReloadStopsReceiverAndWorkerImmediately() {
        retention.waitForLaunch(key)
        val events = mutableListOf<String>()
        retention.resume(
            register = { events += "register" },
            isStopped = { _, _ ->
                events += "query"
                false
            },
            release = { _, names ->
                assertEquals(setOf(key.component), names)
                events += "notify"
            },
            stopIfIdle = {
                assertFalse(retention.hasWaiting(0))
                events += "stop"
            },
        )
        assertEquals(listOf("register", "query", "notify", "stop"), events)
    }
}
