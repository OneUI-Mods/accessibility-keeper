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

    @Test
    fun twoFeaturesShareOneWriteAndIdenticalRemoteHitsSkipItEntirely() {
        val jar = temp.newFile("services.jar")
        val cache = File(temp.root, "cache.properties")
        val tasks = mutableListOf<Runnable>()
        val remote = InMemorySharedPreferences()
        val features = AccessibilityDexResolvers.features
        fun configure() {
            DexFeatureCache.cacheFile = cache
            DexFeatureCache.fingerprintProvider = { "fp" }
            DexFeatureCache.configureRemote(remote)
            DexFeatureCache.backgroundExecutorOverride = Executor { tasks.add(it) }
        }
        configure()
        val entries = features.associate { feature ->
            val key = DexFeatureCache.buildKey(feature, jar)
            val bindings = mapOf("target" to feature)
            remote.edit().putString(key, DexFeatureCache.encode(true, bindings)).commit()
            key to DexFeatureCache.CachedEntry(true, bindings)
        }
        val lookup = DexFeatureCache.lookup(features, jar.path)
        assertEquals(features, lookup.cached.keys)
        lookup.schedule()
        tasks.single().run()
        tasks.clear()
        for ((key, entry) in entries) assertEquals(entry, DexFeatureCache.readDisk(key))

        val originalTime = 1_600_000_000_000L
        assertTrue(cache.setLastModified(originalTime))
        var replaceCount = 0
        DexFeatureCache.writeDisk(entries) { replaceCount++ }
        assertEquals(0, replaceCount)
        assertEquals(originalTime, cache.lastModified())

        DexFeatureCache.resetForTest()
        configure()
        val second = DexFeatureCache.lookup(features, jar.path)
        second.schedule()
        assertEquals(lookup.cached, second.cached)
        assertTrue(tasks.isEmpty())
        assertEquals(originalTime, cache.lastModified())
    }

    @Test
    fun retirementBeforeRenamePreservesNewGenerationAndCleansUniqueTempFile() {
        val file = File(temp.root, "cache.properties")
        DexFeatureCache.cacheFile = file
        val key = "force|s3|24"
        val entries = mapOf(key to DexFeatureCache.CachedEntry(true, mapOf("manager" to "old")))
        val paths = mutableListOf<File>()
        DexFeatureCache.writeDisk(entries) { paths.add(it) }
        DexFeatureCache.writeDisk(mapOf(key to DexFeatureCache.CachedEntry(false, emptyMap()))) {
            paths.add(it)
            DexFeatureCache.shutdown()
            file.writeText("new-generation")
        }
        assertEquals(2, paths.distinct().size)
        assertTrue(paths.none { it.exists() || it.name == "cache.properties.tmp" })
        assertEquals("new-generation", file.readText())
        DexFeatureCache.writeDisk(entries)
        assertEquals("new-generation", file.readText())
    }

    @Test
    fun asynchronousResolutionReturnsOnlyFreshBindingsAndCachesMissingResults() {
        val jar = temp.newFile("services.jar")
        val tasks = mutableListOf<Runnable>()
        val features = AccessibilityDexResolvers.features
        val hit = AccessibilityDexResolvers.FEATURE_BINDER_DIED
        DexFeatureCache.cacheFile = File(temp.root, "cache.properties")
        DexFeatureCache.fingerprintProvider = { "fp" }
        DexFeatureCache.backgroundExecutorOverride = Executor { tasks.add(it) }
        val bindings = mapOf("serviceConnection" to "a.Service")
        DexFeatureCache.providerInvoker = { feature ->
            if (feature == hit) DexFeatureCache.CachedEntry(true, bindings)
            else DexFeatureCache.CachedEntry(false, emptyMap())
        }
        val resolved = mutableListOf<Map<String, Map<String, String>>>()
        DexFeatureCache.lookup(features, jar.path).schedule { resolved += it }
        assertTrue(resolved.isEmpty())
        tasks.single().run()
        assertEquals(listOf(mapOf(hit to bindings)), resolved)
        val second = DexFeatureCache.lookup(features, jar.path)
        second.schedule()
        assertEquals(mapOf(hit to bindings), second.cached)
        assertEquals(1, tasks.size)
        for (feature in features) {
            val key = DexFeatureCache.buildKey(feature, jar)
            assertEquals(feature == hit, DexFeatureCache.readDisk(key)?.ready)
        }
    }

    @Test
    fun callerCacheRequiresExactTargetAndValidDescriptorsAcrossDiskEncoding() {
        val target = "Lexample/Service;->binderDied()V"
        val callers = listOf("Lexample/Service;->disconnect()V", "Lexample/Other;->notify(I)V")
        val raw =
            mapOf(
                "serviceConnection" to "example.Service",
                "sig" to target,
                "0" to callers.first(),
                "1" to callers.last(),
            )
        val entry = checkNotNull(DexFeatureCache.decode(DexFeatureCache.encode(true, raw)))
        assertEquals(callers, AccessibilityDexResolvers.callers(entry.bindings, target))
        assertTrue(
            AccessibilityDexResolvers.callers(entry.bindings, "Lother/Service;->binderDied()V")
                .isEmpty(),
        )
        assertTrue(AccessibilityDexResolvers.callers(raw + ("1" to "invalid"), target).isEmpty())
        assertTrue(AccessibilityDexResolvers.callers(raw - "0", target).isEmpty())
    }

    @Test
    fun retiringBusyIpcWorkerTimesOutThenCanBeVerifiedAgain() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val executor = checkNotNull(DexFeatureCache.getOrCreateIpcExecutor())
        executor.execute {
            started.countDown()
            try {
                release.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                interrupted.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            DexFeatureCache.shutdown()
            assertTrue(interrupted.await(2, TimeUnit.SECONDS))
            assertFalse(DexFeatureCache.awaitRetire(RetirementDeadline(10)))
        } finally {
            release.countDown()
        }
        assertTrue(DexFeatureCache.awaitRetire(RetirementDeadline()))
    }
}
