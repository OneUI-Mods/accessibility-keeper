package net.ryuya_dev.accessibilitykeeper

import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** 元の処理とモジュール側の判定・後処理の例外境界を確認する。 */
class ForceStopTest {
    private val calls = mutableListOf<Any?>()
    private val reports = mutableListOf<Throwable>()

    private fun chain(original: () -> Any?): XposedInterface.Chain =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(XposedInterface.Chain::class.java)) {
            _,
            method,
            args ->
            check(method.name == "proceed")
            calls.add(args?.single())
            original()
        } as XposedInterface.Chain

    @Test
    fun noKeptServicesPropagatesOriginalExceptionExactlyOnce() {
        val failure = IllegalStateException("元処理の失敗")
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                executeForceStop(chain { throw failure }, { null }) { reports += it }
            }
        assertSame(failure, thrown)
        assertEquals(listOf(null), calls)
        assertEquals(emptyList<Throwable>(), reports)
    }

    @Test
    fun partialProceedPropagatesExceptionWithoutRetryOrKeep() {
        val remaining = arrayOf<Any>(arrayOf("other.app"), Any())
        val failure = IllegalArgumentException("部分実行の失敗")
        var kept = 0
        val thrown =
            assertThrows(IllegalArgumentException::class.java) {
                executeForceStop(chain { throw failure }, { ForceStopPlan(remaining) { kept++ } }) {
                    reports += it
                }
            }
        assertSame(failure, thrown)
        assertSame(remaining, calls.single())
        assertEquals(0, kept)
        assertEquals(emptyList<Throwable>(), reports)
    }

    @Test
    fun preparationFailureFallsBackOnceAndKeepsOriginalReturnValue() {
        val failure = IllegalStateException("判定の失敗")
        val result = executeForceStop(chain { false }, { throw failure }) { reports += it }
        assertEquals(false, result)
        assertEquals(listOf(null), calls)
        assertSame(failure, reports.single())
    }

    @Test
    fun keepFailureAfterPartialProceedDoesNotRunOriginalAgain() {
        val failure = IllegalStateException("保持処理の失敗")
        val remaining = arrayOf<Any>(arrayOf("other.app"), Any())
        val result =
            executeForceStop(chain { false }, { ForceStopPlan(remaining) { throw failure } }) {
                reports += it
            }
        assertEquals(true, result)
        assertSame(remaining, calls.single())
        assertSame(failure, reports.single())
    }

    @Test
    fun fullyKeptServicesNeverReachOriginal() {
        var kept = 0
        val result =
            executeForceStop(chain { error("元処理を呼び出しました") }, { ForceStopPlan(null) { kept++ } }) {
                throw it
            }
        assertEquals(true, result)
        assertEquals(1, kept)
        assertEquals(0, calls.size)
    }
}
