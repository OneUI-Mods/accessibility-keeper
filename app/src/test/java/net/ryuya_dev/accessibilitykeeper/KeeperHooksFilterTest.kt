package net.ryuya_dev.accessibilitykeeper

import android.content.Intent
import dev.ryuya.xposedkit.HookTransaction
import dev.ryuya.xposedkit.HotReloadGate
import dev.ryuya.xposedkit.PendingOldHooks
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KeeperHooksFilterTest {
    @Test
    fun filtersCoverPackageUrisAndIntentsWithoutData() {
        assertEquals(
            listOf(
                PackageUnstoppedFilterSpec(Intent.ACTION_PACKAGE_UNSTOPPED, "package"),
                PackageUnstoppedFilterSpec(Intent.ACTION_PACKAGE_UNSTOPPED, null),
            ),
            KeeperHooks.PACKAGE_UNSTOPPED_FILTER_SPECS,
        )
    }

    @Test
    fun packageNamePrefersUriThenFallsBackToNonBlankExtra() {
        assertEquals("app.uri", KeeperHooks.resolveUnstoppedPackage("app.uri", "app.extra"))
        assertEquals("app.uri", KeeperHooks.resolveUnstoppedPackage("app.uri", null))
        for (missing in listOf(null, "", " \t")) {
            assertEquals("app.extra", KeeperHooks.resolveUnstoppedPackage(missing, "app.extra"))
            assertNull(KeeperHooks.resolveUnstoppedPackage(missing, null))
            assertNull(KeeperHooks.resolveUnstoppedPackage(missing, ""))
            assertNull(KeeperHooks.resolveUnstoppedPackage(missing, "  "))
        }
    }

    @Test
    fun secondRegistrationFailureReleasesFirstReceiverBeforeWorkerAndCanRetry() {
        val transaction = HookTransaction()
        val events = mutableListOf<String>()
        val failure = IllegalStateException("登録失敗")
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                KeeperHooks.registerUnstoppedReceivers(
                    transaction,
                    stopWorker = { events += "stop" },
                    register = { spec -> spec.dataScheme ?: throw failure },
                    unregister = { events += "unregister $it" },
                )
            }
        assertSame(failure, thrown)
        assertEquals(listOf("unregister package", "stop"), events)

        events.clear()
        val registered = mutableListOf<Any>()
        val receivers =
            KeeperHooks.registerUnstoppedReceivers(
                transaction,
                stopWorker = { events += "stop" },
                register = { Any().also { registered += it } },
                unregister = { events += "unregister ${registered.indexOf(it)}" },
            )
        assertEquals(2, receivers.size)
        assertNotSame(receivers.first(), receivers.last())
        assertTrue(events.isEmpty())
        transaction.releaseAll()
        transaction.releaseAll()
        assertEquals(listOf("unregister 1", "unregister 0", "stop"), events)
    }

    @Test
    fun rollbackReleasesHooksInReverseEvenWhenOneFails() {
        val released = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        val transaction = HookTransaction { errors += it }
        transaction.addHook(hook { released += "forceStopped" })
        transaction.addHook(
            hook {
                released += "binderDied"
                error("解除失敗")
            },
        )
        transaction.rollback()
        transaction.releaseAll()
        assertEquals(listOf("binderDied", "forceStopped"), released)
        assertEquals("解除失敗", errors.single().message)
    }

    @Test
    fun activeCallbackDefersRetirementAndRetiredCallbacksCannotChangeWaiting() {
        val gate = HotReloadGate().apply { track() }
        val transaction = HookTransaction()
        val pending = PendingOldHooks()
        val events = mutableListOf<String>()
        val waiting = mutableSetOf("app")
        transaction.addHook(hook { events += "current" })
        transaction.commit()
        transaction.rollback()
        pending.track(listOf(hook { events += "old" }))
        gate.addRetireAction { events += "cache" }
        gate.addRetireAction { events += "guard" }
        gate.addRetireAction { pending.unhookAll() }
        gate.addRetireAction { transaction.releaseAll() }

        gate.runOrBypass(
            bypass = { error("退避前です") },
            active = { assertFalse(gate.tryRetire { events += "save" }) },
        )
        assertFalse(gate.isRetired)
        assertTrue(events.isEmpty())
        assertTrue(gate.tryRetire { events += "save" })
        assertEquals(listOf("save", "current", "old", "guard", "cache"), events)
        gate.runOrBypass(bypass = {}, active = { waiting.clear() })
        assertEquals(setOf("app"), waiting)
    }

    @Test
    fun failedSaveAllowsRetryAndRetiredHookProceedsExactlyOnce() {
        val gate = HotReloadGate().apply { track() }
        var releases = 0
        var proceeds = 0
        val chain =
            Proxy.newProxyInstance(
                javaClass.classLoader,
                arrayOf(XposedInterface.Chain::class.java),
            ) { _, method, args ->
                check(method.name == "proceed" && args == null)
                proceeds++
                "original"
            } as XposedInterface.Chain
        gate.addRetireAction { releases++ }
        assertThrows(IllegalStateException::class.java) {
            gate.tryRetire { error("保存失敗") }
        }
        assertFalse(gate.isRetired)
        assertEquals(0, releases)
        assertEquals("active", gate.invoke(chain) { "active" })
        assertEquals(0, proceeds)
        assertTrue(gate.tryRetire {})
        assertEquals(1, releases)
        assertEquals("original", gate.invoke(chain) { error("退避済みです") })
        assertEquals(1, proceeds)
    }

    @Test
    fun retirementTimeoutRetriesOnlyTheWorkerCheckAndDoesNotSaveTwice() {
        val gate = HotReloadGate().apply { track() }
        val events = mutableListOf<String>()
        var terminated = false
        gate.addRetireAction { events.add("stop") }
        gate.addRequiredRetireAction {
            events.add("await")
            terminated
        }
        assertFalse(gate.tryRetire { events.add("save") })
        assertTrue(gate.isRetired)
        assertFalse(gate.isFullyRetired)
        terminated = true
        assertTrue(gate.tryRetire { error("退避状態を上書きしました") })
        assertEquals(listOf("save", "stop", "await", "await"), events)
    }

    @Test
    fun pendingHooksAreReleasedOnEarlyReturnAndException() {
        val pending = PendingOldHooks()
        var released = 0
        fun skipInvalidState() {
            pending.unhookAfter {
                return
            }
        }
        pending.track(listOf(hook { released++ }))
        skipInvalidState()
        assertEquals(1, released)
        pending.track(listOf(hook { released++ }))
        assertThrows(IllegalStateException::class.java) {
            pending.unhookAfter { error("復元失敗") }
        }
        assertEquals(2, released)
        assertEquals(0, pending.unhookAll())
    }

    private fun hook(onUnhook: () -> Unit): XposedInterface.HookHandle =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(XposedInterface.HookHandle::class.java),
        ) { _, method, _ ->
            check(method.name == "unhook")
            onUnhook()
            null
        } as XposedInterface.HookHandle
}
