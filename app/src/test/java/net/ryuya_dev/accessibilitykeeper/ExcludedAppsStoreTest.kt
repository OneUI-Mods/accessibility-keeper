package net.ryuya_dev.accessibilitykeeper

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExcludedAppsStoreTest {
    @Test
    fun switchesKeepByDefaultAndOnlyPersistAppsTurnedOff() {
        val settings = InMemorySharedPreferences()
        assertTrue(ExcludedAppsStore.readExcluded(null).isEmpty())
        assertTrue(ExcludedAppsStore.isKept(ExcludedAppsStore.readExcluded(settings), "app.one"))
        assertFalse(settings.contains(KeeperHooks.KEY_EXCLUDED))

        val off = ExcludedAppsStore.setAppKept(settings, "app.one", keep = false)
        assertFalse(ExcludedAppsStore.isKept(off, "app.one"))
        assertEquals(setOf("app.one"), settings.getStringSet(KeeperHooks.KEY_EXCLUDED, null))
        val on = ExcludedAppsStore.setAppKept(settings, "app.one", keep = true)
        assertTrue(ExcludedAppsStore.isKept(on, "app.one"))
        assertEquals(emptySet<String>(), settings.getStringSet(KeeperHooks.KEY_EXCLUDED, null))
        assertEquals(setOf("app.one"), off)
        assertEquals(2, settings.applyCount.get())
        assertEquals(0, settings.commitCount.get())
    }

    @Test
    fun updatingVisibleAppsPreservesUnlistedPackagesAndEarlierSnapshots() {
        val settings = InMemorySharedPreferences()
        val original = hashSetOf("app.hidden", "app.other")
        settings.edit().putStringSet(KeeperHooks.KEY_EXCLUDED, original).apply()
        val off = ExcludedAppsStore.setAppKept(settings, "app.visible", keep = false)
        assertEquals(original + "app.visible", off)
        val on = ExcludedAppsStore.setAppKept(settings, "app.other", keep = true)
        assertEquals(setOf("app.hidden", "app.visible"), on)
        assertEquals(on, ExcludedAppsStore.readExcluded(settings))
        assertEquals(original + "app.visible", off)

        val next = ExcludedAppsStore.updateExcluded(original, "app.hidden", keep = true)
        assertEquals(setOf("app.other"), next)
        assertNotSame(original, next)
        assertEquals(setOf("app.hidden", "app.other"), original)
    }

    @Test
    fun readingAndUpdatingNeverMutatesThePreferencesOwnedSet() {
        val stored = hashSetOf("app.hidden")
        val settings =
            object : SharedPreferences by InMemorySharedPreferences() {
                override fun getStringSet(key: String?, defValues: MutableSet<String>?) = stored
            }
        val snapshot = ExcludedAppsStore.readExcluded(settings)
        assertNotSame(stored, snapshot)
        stored.add("app.other")
        assertEquals(setOf("app.hidden"), snapshot)
        val updated = ExcludedAppsStore.setAppKept(settings, "app.visible", keep = false)
        assertEquals(setOf("app.hidden", "app.other", "app.visible"), updated)
        assertEquals(setOf("app.hidden", "app.other"), stored)
    }

    @Test
    fun failedReadFallsBackForDisplayWithoutOverwritingSavedExclusions() {
        val backing = InMemorySharedPreferences()
        val settings =
            object : SharedPreferences by backing {
                override fun getStringSet(
                    key: String?,
                    defValues: MutableSet<String>?,
                ): MutableSet<String>? = error("読み取り失敗")
            }
        assertTrue(ExcludedAppsStore.readExcluded(settings).isEmpty())
        assertThrows(IllegalStateException::class.java) {
            ExcludedAppsStore.setAppKept(settings, "app.one", keep = false)
        }
        assertEquals(0, backing.applyCount.get())
    }

    @Test
    fun deduplicatesServicesAndSortsByLabelIgnoringCaseThenByPackage() {
        val items =
            listOf(
                AccessibilityAppItem("z.app", "Alpha"),
                AccessibilityAppItem("", "invalid"),
                AccessibilityAppItem("  ", "invalid"),
                AccessibilityAppItem("beta.app", ""),
                AccessibilityAppItem("z.app", "Second service"),
                AccessibilityAppItem("a.app", "alpha"),
                AccessibilityAppItem("c.app", "  "),
                AccessibilityAppItem("b.app", "Delta"),
            )
        assertEquals(
            listOf(
                AccessibilityAppItem("a.app", "alpha"),
                AccessibilityAppItem("z.app", "Alpha"),
                AccessibilityAppItem("beta.app", "beta.app"),
                AccessibilityAppItem("c.app", "c.app"),
                AccessibilityAppItem("b.app", "Delta"),
            ),
            ExcludedAppsStore.deduplicateAndSort(items),
        )
    }
}
