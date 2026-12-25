package net.ryuya_dev.accessibilitykeeper

import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** DexKitProvider の認可・共通ロック排他・負キャッシュ対称性・commit 永続化を検証するテスト。 */
class DexKitProviderTest {
    @get:Rule val temp = TemporaryFolder()

    @Before
    fun setUp() {
        DexFeatureCache.resetForTest()
        DexFeatureCache.fingerprintProvider = { "fp-test" }
    }

    @After
    fun tearDown() {
        DexFeatureCache.resetForTest()
    }

    @Test
    fun enforcesStrictCallerUidAuthorization() {
        val myUid = 10250
        assertTrue(DexKitProvider.isAuthorizedCallerUid(Process.SYSTEM_UID, myUid))
        assertTrue(DexKitProvider.isAuthorizedCallerUid(myUid, myUid))
        assertFalse(DexKitProvider.isAuthorizedCallerUid(2000, myUid))
        assertFalse(DexKitProvider.isAuthorizedCallerUid(10999, myUid))

        // 許可 UID では例外を投げない
        DexKitProvider.enforceCallerAuthorized(
            callingUid = Process.SYSTEM_UID,
            myUid = myUid,
            logDenied = {},
        )
        DexKitProvider.enforceCallerAuthorized(callingUid = myUid, myUid = myUid, logDenied = {})

        // 非許可 UID では SecurityException で拒否する
        var deniedLogged = false
        val thrown = runCatching {
            DexKitProvider.enforceCallerAuthorized(
                callingUid = 10999,
                myUid = myUid,
                logDenied = { deniedLogged = true },
            )
        }
            .exceptionOrNull()
        assertTrue(thrown is SecurityException)
        assertTrue(deniedLogged)
    }

    @Test
    fun transientFailuresNeverPersistMissingStateWhileNormalMissingIsSymmetric() {
        val jar = temp.newFile("services.jar").apply { writeText("jar") }
        val prefs = InMemorySharedPreferences()
        val remote = InMemorySharedPreferences()
        val feature = AccessibilityDexResolvers.FEATURE_FORCE_STOP
        val key = DexFeatureCache.buildKey(feature, jar)

        // resolveWithStore: 一時例外では STATE_MISSING を永続化しない
        val failedResolve =
            DexKitProvider.resolveWithStore(
                feature = feature,
                jar = jar,
                prefs = prefs,
                remotePrefsProvider = { remote },
                scanner = { DexKitProvider.ScanOutcome.Failed(UnsatisfiedLinkError("libdexkit")) },
                logInfo = {},
                logWarn = {},
            )
        assertTrue(failedResolve is DexKitProvider.ScanOutcome.Failed)
        assertNull(prefs.getString(key, null))
        assertNull(remote.getString(key, null))

        // warmupWithStore: 一時例外では STATE_MISSING を永続化しない
        DexKitProvider.warmupWithStore(
            features = listOf(feature),
            jar = jar,
            prefs = prefs,
            remotePrefsProvider = { remote },
            batchScanner = {
                mapOf(feature to DexKitProvider.ScanOutcome.Failed(OutOfMemoryError()))
            },
            logInfo = {},
            logWarn = {},
        )
        assertNull(prefs.getString(key, null))
        assertNull(remote.getString(key, null))

        // resolveWithStore: 正常未一致は STATE_MISSING を commit() で保存する
        val missingResolve =
            DexKitProvider.resolveWithStore(
                feature = feature,
                jar = jar,
                prefs = prefs,
                remotePrefsProvider = { remote },
                scanner = { DexKitProvider.ScanOutcome.Missing },
                logInfo = {},
                logWarn = {},
            )
        assertEquals(DexKitProvider.ScanOutcome.Missing, missingResolve)
        val storedMissing = prefs.getString(key, null)
        assertNotNull(storedMissing)
        assertFalse(DexFeatureCache.decode(storedMissing!!)!!.ready)
        assertEquals(1, prefs.commitCount.get())
        assertEquals(0, prefs.applyCount.get())
        assertEquals(1, remote.commitCount.get())
        assertEquals(0, remote.applyCount.get())

        // warmupWithStore: 正常未一致でも同じく STATE_MISSING を commit() で保存する
        val prefs2 = InMemorySharedPreferences()
        val remote2 = InMemorySharedPreferences()
        DexKitProvider.warmupWithStore(
            features = listOf(feature),
            jar = jar,
            prefs = prefs2,
            remotePrefsProvider = { remote2 },
            batchScanner = { mapOf(feature to DexKitProvider.ScanOutcome.Missing) },
            logInfo = {},
            logWarn = {},
        )
        assertEquals(storedMissing, prefs2.getString(key, null))
        assertEquals(1, prefs2.commitCount.get())
        assertEquals(0, prefs2.applyCount.get())
    }

    @Test
    fun warmupAndResolveMutuallyExcludeAndShareCache() {
        val jar = temp.newFile("services.jar").apply { writeText("jar") }
        val prefs = InMemorySharedPreferences()
        val remote = InMemorySharedPreferences()
        val feature = AccessibilityDexResolvers.FEATURE_BINDER_DIED
        val warmupEntered = CountDownLatch(1)
        val allowWarmupFinish = CountDownLatch(1)
        val concurrentCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val resolveScannerCalled = AtomicInteger(0)

        val executor = Executors.newFixedThreadPool(2)
        try {
            val warmupFuture = executor.submit {
                DexKitProvider.warmupWithStore(
                    features = listOf(feature),
                    jar = jar,
                    prefs = prefs,
                    remotePrefsProvider = { remote },
                    batchScanner = { features ->
                        val current = concurrentCount.incrementAndGet()
                        maxConcurrent.accumulateAndGet(current, ::maxOf)
                        warmupEntered.countDown()
                        allowWarmupFinish.await(3, TimeUnit.SECONDS)
                        concurrentCount.decrementAndGet()
                        features.associateWith {
                            DexKitProvider.ScanOutcome.Ready(
                                mapOf(
                                    "abstractConnection" to "a.Abstract",
                                    "serviceConnection" to "a.Service",
                                ),
                            )
                        }
                    },
                    logInfo = {},
                    logWarn = {},
                )
            }

            assertTrue(warmupEntered.await(2, TimeUnit.SECONDS))

            val resolveFuture =
                executor.submit<DexKitProvider.ScanOutcome> {
                    DexKitProvider.resolveWithStore(
                        feature = feature,
                        jar = jar,
                        prefs = prefs,
                        remotePrefsProvider = { remote },
                        scanner = {
                            val current = concurrentCount.incrementAndGet()
                            maxConcurrent.accumulateAndGet(current, ::maxOf)
                            resolveScannerCalled.incrementAndGet()
                            concurrentCount.decrementAndGet()
                            DexKitProvider.ScanOutcome.Missing
                        },
                        logInfo = {},
                        logWarn = {},
                    )
                }

            Thread.sleep(50L)
            allowWarmupFinish.countDown()

            warmupFuture.get(3, TimeUnit.SECONDS)
            val outcome = resolveFuture.get(3, TimeUnit.SECONDS)

            // 同時実行は常に 1 以下であり、後続の resolve は warmup 結果をキャッシュヒットする
            assertEquals(1, maxConcurrent.get())
            assertEquals(0, resolveScannerCalled.get())
            assertTrue(outcome is DexKitProvider.ScanOutcome.Ready)
            assertEquals(
                mapOf("abstractConnection" to "a.Abstract", "serviceConnection" to "a.Service"),
                (outcome as DexKitProvider.ScanOutcome.Ready).bindings,
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun commitsOncePerStoreForBothFeaturesAndSkipsUnchangedMirrors() {
        val jar = temp.newFile("services.jar")
        val local = InMemorySharedPreferences()
        val remote = InMemorySharedPreferences()
        val features = AccessibilityDexResolvers.features
        var scans = 0
        fun warmup() =
            DexKitProvider.warmupWithStore(
                features,
                jar,
                local,
                { remote },
                batchScanner = { missing ->
                    scans++
                    missing.associateWith {
                        if (it == AccessibilityDexResolvers.FEATURE_FORCE_STOP)
                            DexKitProvider.ScanOutcome.Missing
                        else
                            DexKitProvider.ScanOutcome.Ready(
                                mapOf("serviceConnection" to "example.Service"),
                            )
                    }
                },
                logInfo = {},
                logWarn = {},
            )
        val first = warmup()
        assertEquals(features, first.keys)
        assertEquals(first, warmup())
        assertEquals(1, scans)
        assertEquals(1, local.commitCount.get())
        assertEquals(1, remote.commitCount.get())
        assertEquals(local.all, remote.all)
        remote.edit().clear().commit()
        warmup()
        assertEquals(3, remote.commitCount.get())
        assertEquals(1, local.commitCount.get())
        assertEquals(local.all, remote.all)
    }
}
