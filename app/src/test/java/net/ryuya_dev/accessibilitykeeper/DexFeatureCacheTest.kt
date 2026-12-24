package net.ryuya_dev.accessibilitykeeper

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** DexFeatureCache のキー構成・非同期 IPC 解決・ディスク永続化を検証するテスト。 */
class DexFeatureCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Before
    fun setUp() {
        DexFeatureCache.resetForTest()
        DexFeatureCache.logWarn = { _, _ -> }
        DexFeatureCache.logInfo = {}
        DexFeatureCache.logDebug = {}
    }

    @After
    fun tearDown() {
        DexFeatureCache.resetForTest()
    }

    @Test
    fun shutdownLeavesUnusedExecutorsUninitializedAndRejectsNewWork() {
        val jar = temp.newFile("services.jar")
        DexFeatureCache.cacheFile = File(temp.root, "cache.properties")
        DexFeatureCache.fingerprintProvider = { "fp" }
        assertFalse(DexFeatureCache.isBackgroundExecutorActiveForTest())
        assertFalse(DexFeatureCache.isIpcExecutorActiveForTest())
        DexFeatureCache.shutdown()
        DexFeatureCache.shutdown()
        assertNull(DexFeatureCache.resolve("afterShutdown", jar.path))
        DexFeatureCache.reportCrashGuardAsync(SystemServerCrashGuard.GuardState())
        assertNull(DexFeatureCache.getOrCreateIpcExecutor())
        assertFalse(DexFeatureCache.isBackgroundExecutorActiveForTest())
        assertFalse(DexFeatureCache.isIpcExecutorActiveForTest())
    }

    @Test
    fun shutdownInterruptsRunningWorkersAndDoesNotRecreateThem() {
        val jar = temp.newFile("services.jar")
        val started = CountDownLatch(2)
        val interrupted = CountDownLatch(2)
        val block = CountDownLatch(1)
        fun waitForShutdown() {
            started.countDown()
            try {
                block.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                interrupted.countDown()
            }
        }

        DexFeatureCache.cacheFile = File(temp.root, "cache.properties")
        DexFeatureCache.fingerprintProvider = { "fp" }
        DexFeatureCache.providerInvoker = {
            waitForShutdown()
            null
        }
        val ipc = checkNotNull(DexFeatureCache.getOrCreateIpcExecutor())
        ipc.execute { waitForShutdown() }
        try {
            assertNull(DexFeatureCache.resolve("active", jar.path))
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(DexFeatureCache.isBackgroundExecutorActiveForTest())
            assertTrue(DexFeatureCache.backgroundExecutorAllowsCoreThreadTimeOutForTest())
            assertTrue(DexFeatureCache.isIpcExecutorActiveForTest())
            DexFeatureCache.shutdown()
            assertTrue(interrupted.await(2, TimeUnit.SECONDS))
            assertTrue(ipc.isShutdown)
            assertTrue(ipc.awaitTermination(2, TimeUnit.SECONDS))
            assertFalse(DexFeatureCache.isBackgroundExecutorActiveForTest())
            assertFalse(DexFeatureCache.isIpcExecutorActiveForTest())

            val submissions = AtomicInteger()
            DexFeatureCache.backgroundExecutorOverride = Executor { submissions.incrementAndGet() }
            assertNull(DexFeatureCache.resolve("newFeature", jar.path))
            DexFeatureCache.reportCrashGuardAsync(SystemServerCrashGuard.GuardState())
            assertEquals(0, submissions.get())
            assertNull(DexFeatureCache.getOrCreateIpcExecutor())
        } finally {
            block.countDown()
        }
    }

    @Test
    fun queuedResolutionIsSkippedOnShutdownAndCanBeScheduledAfterReset() {
        val jar = temp.newFile("services.jar")
        val tasks = mutableListOf<Runnable>()
        val invocations = AtomicInteger()
        fun schedule() {
            DexFeatureCache.cacheFile = File(temp.root, "cache.properties")
            DexFeatureCache.fingerprintProvider = { "fp" }
            DexFeatureCache.backgroundExecutorOverride = Executor { tasks += it }
            DexFeatureCache.providerInvoker = {
                invocations.incrementAndGet()
                null
            }
            assertNull(DexFeatureCache.resolve("queued", jar.path))
        }
        schedule()
        DexFeatureCache.shutdown()
        tasks.single().run()
        assertEquals(0, invocations.get())
        tasks.clear()
        DexFeatureCache.resetForTest()
        schedule()
        tasks.single().run()
        assertEquals(1, invocations.get())
    }

    @Test
    fun buildKeyIncludesSchemaVersionAndBuildFingerprint() {
        val jar = temp.newFile("services.jar").apply { writeText("dummy") }
        val key1 =
            DexFeatureCache.buildKey(
                feature = AccessibilityDexResolvers.FEATURE_FORCE_STOP,
                jar = jar,
                moduleVersion = 16,
                fingerprint = "brand/device/fp1",
                schemaVersion = 2,
            )
        val key2 =
            DexFeatureCache.buildKey(
                feature = AccessibilityDexResolvers.FEATURE_FORCE_STOP,
                jar = jar,
                moduleVersion = 16,
                fingerprint = "brand/device/fp2",
                schemaVersion = 2,
            )
        val key3 =
            DexFeatureCache.buildKey(
                feature = AccessibilityDexResolvers.FEATURE_FORCE_STOP,
                jar = jar,
                moduleVersion = 16,
                fingerprint = "brand/device/fp1",
                schemaVersion = 3,
            )
        assertTrue(key1.contains("|s2|"))
        assertTrue(key1.contains("|brand/device/fp1|"))
        assertNotEquals(key1, key2)
        assertNotEquals(key1, key3)
    }

    @Test
    fun cacheMissDoesNotBlockCallerAndResolvesAsynchronouslyWithDeduplication() {
        val jar = temp.newFile("services.jar").apply { writeText("jar-bytes") }
        val diskFile = File(temp.root, "dexkit.properties")
        val worker = Executors.newSingleThreadExecutor()
        val releaseIpc = CountDownLatch(1)
        val ipcStarted = CountDownLatch(1)
        val ipcCompleted = CountDownLatch(1)
        val ipcCalls = AtomicInteger(0)
        val callerThreadName = Thread.currentThread().name
        val invokerThreads = CopyOnWriteArrayList<String>()

        DexFeatureCache.cacheFile = diskFile
        DexFeatureCache.fingerprintProvider = { "fp-async" }
        DexFeatureCache.backgroundExecutorOverride = Executor { task ->
            worker.execute {
                task.run()
                ipcCompleted.countDown()
            }
        }
        DexFeatureCache.providerInvoker = { _ ->
            invokerThreads += Thread.currentThread().name
            ipcCalls.incrementAndGet()
            ipcStarted.countDown()
            releaseIpc.await(3, TimeUnit.SECONDS)
            DexFeatureCache.CachedEntry(
                ready = true,
                bindings = mapOf("manager" to "com.example.Manager"),
            )
        }

        try {
            // キャッシュミス時は同期 IPC を行わず即座に null を返す
            assertNull(
                DexFeatureCache.resolve(AccessibilityDexResolvers.FEATURE_FORCE_STOP, jar.path),
            )
            assertTrue(ipcStarted.await(2, TimeUnit.SECONDS))

            // 進行中の同一キーに対する重複呼び出しは再投入されない
            assertNull(
                DexFeatureCache.resolve(AccessibilityDexResolvers.FEATURE_FORCE_STOP, jar.path),
            )

            releaseIpc.countDown()
            assertTrue(ipcCompleted.await(2, TimeUnit.SECONDS))
            assertEquals(1, ipcCalls.get())
            assertFalse(invokerThreads.contains(callerThreadName))

            // バックグラウンド完了後はメモリとディスクから同期取得できる
            val resolved =
                DexFeatureCache.resolve(AccessibilityDexResolvers.FEATURE_FORCE_STOP, jar.path)
            assertEquals(mapOf("manager" to "com.example.Manager"), resolved)
            assertTrue(diskFile.isFile)

            // メモリ消去後もディスクキャッシュから復元できる
            val key = DexFeatureCache.buildKey(AccessibilityDexResolvers.FEATURE_FORCE_STOP, jar)
            val fromDisk = DexFeatureCache.readDisk(key)
            assertEquals(mapOf("manager" to "com.example.Manager"), fromDisk?.bindings)
            assertTrue(fromDisk?.ready == true)
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun resolvesFromRemotePreferencesBeforeDisk() {
        val jar = temp.newFile("services.jar").apply { writeText("remote-jar") }
        val diskFile = File(temp.root, "dexkit.properties")
        val remote = InMemorySharedPreferences()
        val backgroundTasks = AtomicInteger(0)

        DexFeatureCache.cacheFile = diskFile
        DexFeatureCache.fingerprintProvider = { "fp-remote" }
        DexFeatureCache.backgroundExecutorOverride = Executor { task ->
            backgroundTasks.incrementAndGet()
            task.run()
        }
        DexFeatureCache.providerInvoker = { error("Remote ヒット時に IPC は呼ばれないべき") }

        val key = DexFeatureCache.buildKey(AccessibilityDexResolvers.FEATURE_BINDER_DIED, jar)
        remote
            .edit()
            .putString(
                key,
                DexFeatureCache.encode(
                    ready = true,
                    bindings = mapOf("abstractConnection" to "a.B", "serviceConnection" to "a.C"),
                ),
            )
            .commit()
        DexFeatureCache.configureRemote(remote)

        val resolved =
            DexFeatureCache.resolve(AccessibilityDexResolvers.FEATURE_BINDER_DIED, jar.path)
        assertEquals(mapOf("abstractConnection" to "a.B", "serviceConnection" to "a.C"), resolved)
        assertEquals(1, backgroundTasks.get())
        assertTrue(diskFile.isFile)
    }
}
