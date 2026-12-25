package net.ryuya_dev.accessibilitykeeper

import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference

/** 保持対象がなければ計画を作らず、全件が保持対象なら元の処理を省略する。 */
internal class ForceStopPlan(val remainingArgs: Array<Any>?, val keep: () -> Unit)

/** 元の処理や後続フックの例外は捕捉せず、部分実行後も再試行しない。 */
internal inline fun executeForceStop(
    chain: XposedInterface.Chain,
    prepare: () -> ForceStopPlan?,
    report: (Throwable) -> Unit,
): Any? {
    val plan = runCatching { prepare() }.onFailure { report(it) }.getOrNull()
    if (plan == null) return chain.proceed()
    if (plan.remainingArgs != null) chain.proceed(plan.remainingArgs)
    runCatching { plan.keep() }.onFailure { report(it) }
    return true
}

internal data class ServiceKey<T>(val userId: Int, val component: T)

/** ユーザー補助ロック内だけで更新する。接続やクライアントの寿命は延ばさない。 */
internal class ServiceRetention<T>(private val packageOf: (T) -> String) {
    private class Recent(connection: Any, client: Any?, val stoppedAt: Long) {
        val connection = WeakReference(connection)
        val client = client?.let { WeakReference(it) }
    }

    private val waiting = mutableSetOf<ServiceKey<T>>()
    private val recent = mutableMapOf<ServiceKey<T>, Recent>()

    fun snapshot(): Map<Int, Set<T>> =
        waiting.groupBy({ it.userId }, { it.component }).mapValues { HashSet(it.value) }

    fun hasWaiting(userId: Int, packageName: String? = null): Boolean = waiting.any {
        it.userId == userId && (packageName == null || packageOf(it.component) == packageName)
    }

    fun pruneRecent(now: Long) {
        recent.values.removeAll {
            now - it.stoppedAt !in 0L until RECENT_MS ||
                it.connection.get() == null ||
                (it.client != null && it.client.get() == null)
        }
    }

    fun restore(userId: Int, components: Collection<T>) {
        require(userId >= 0)
        components.forEach { waitForLaunch(ServiceKey(userId, it)) }
    }

    /** ユーザー情報のない旧版からは、現在も有効かつクラッシュ扱いのサービスだけを復元する。 */
    fun restoreLegacy(userId: Int, saved: Set<T>, enabled: Set<T>, crashed: Set<T>) {
        restore(userId, saved.filter { it in enabled && it in crashed })
    }

    fun waitForLaunch(key: ServiceKey<T>) {
        recent.remove(key)
        waiting.add(key)
    }

    fun reconnect(key: ServiceKey<T>, connection: Any?, client: Any?, stoppedAt: Long) {
        waiting.remove(key)
        if (connection == null) recent.remove(key)
        else recent[key] = Recent(connection, client, stoppedAt)
    }

    /** 強制終了時と同じ接続に対してだけ、一度だけクラッシュ扱いを取り消せる。 */
    fun consume(key: ServiceKey<T>, connection: Any, client: Any?, now: Long): Boolean {
        val record = recent.remove(key) ?: return false
        return now - record.stoppedAt in 0L until RECENT_MS &&
            record.connection.get() === connection &&
            if (record.client == null) client == null
            else client != null && record.client.get() === client
    }

    fun stoppedPackages(components: Collection<T>, isStopped: (String) -> Boolean): Set<String> =
        components.mapTo(mutableSetOf(), packageOf).filterTo(mutableSetOf(), isStopped)

    /** 登録と照会の順序を固定し、世代交代中に届かなかった停止解除もここで回収する。 */
    fun resume(
        register: (Int) -> Unit,
        isStopped: (Int, String) -> Boolean,
        release: (Int, Set<T>) -> Unit,
        stopIfIdle: () -> Unit,
    ) {
        try {
            for ((userId, components) in snapshot()) {
                register(userId)
                val stopped = stoppedPackages(components) { isStopped(userId, it) }
                val resumed = components.filterTo(mutableSetOf()) { packageOf(it) !in stopped }
                releaseWaiting(userId, resumed, release)
            }
        } finally {
            stopIfIdle()
        }
    }

    fun onUnstopped(userId: Int, packageName: String, release: (Int, Set<T>) -> Unit) {
        val resumed =
            waiting
                .filter { it.userId == userId && packageOf(it.component) == packageName }
                .mapTo(mutableSetOf()) { it.component }
        releaseWaiting(userId, resumed, release)
    }

    private fun releaseWaiting(userId: Int, components: Set<T>, release: (Int, Set<T>) -> Unit) {
        if (components.isEmpty()) return
        release(userId, components)
        components.forEach { waiting.remove(ServiceKey(userId, it)) }
    }

    private companion object {
        const val RECENT_MS = 10_000L
    }
}
