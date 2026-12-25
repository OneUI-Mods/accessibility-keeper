package net.ryuya_dev.accessibilitykeeper

import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** 世代全体で待ち時間を共有する。割り込みやタイムアウト時には終了を次回の退役要求で再確認する。 */
internal class RetirementDeadline(timeoutMs: Long = 1_000L) {
    private val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)

    private fun remainingNanos() = (deadline - System.nanoTime()).coerceAtLeast(0L)

    fun remainingMillis() = TimeUnit.NANOSECONDS.toMillis(remainingNanos())

    fun await(executor: ExecutorService?): Boolean {
        if (executor == null || executor.isTerminated) return true
        return try {
            executor.awaitTermination(remainingNanos(), TimeUnit.NANOSECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun await(thread: Thread): Boolean {
        if (!thread.isAlive) return true
        val remaining = remainingMillis()
        if (remaining == 0L || thread === Thread.currentThread()) return false
        return try {
            thread.join(remaining)
            !thread.isAlive
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}
