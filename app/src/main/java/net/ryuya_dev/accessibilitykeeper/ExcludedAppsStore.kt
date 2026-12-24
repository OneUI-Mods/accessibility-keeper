package net.ryuya_dev.accessibilitykeeper

import android.content.SharedPreferences

internal data class AccessibilityAppItem(val packageName: String, val label: String)

/** ユーザー補助の許可を維持しないアプリだけをパッケージ名で保存する。 */
internal object ExcludedAppsStore {
    fun deduplicateAndSort(items: Iterable<AccessibilityAppItem>): List<AccessibilityAppItem> =
        items
            .asSequence()
            .filter { it.packageName.isNotBlank() }
            .distinctBy { it.packageName }
            .map { item -> if (item.label.isBlank()) item.copy(label = item.packageName) else item }
            .sortedWith(
                compareBy<AccessibilityAppItem, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
                    .thenBy { it.packageName },
            )
            .toList()

    private fun snapshot(settings: SharedPreferences): Set<String> =
        HashSet(settings.getStringSet(KeeperHooks.KEY_EXCLUDED, emptySet()).orEmpty())

    fun readExcluded(settings: SharedPreferences?): Set<String> = runCatching {
        settings?.let(::snapshot).orEmpty()
    }
        .getOrDefault(emptySet())

    fun isKept(excluded: Set<String>, packageName: String): Boolean = packageName !in excluded

    fun updateExcluded(current: Set<String>, packageName: String, keep: Boolean): Set<String> =
        HashSet(current).apply {
            if (keep) remove(packageName) else add(packageName)
        }

    fun setAppKept(settings: SharedPreferences, packageName: String, keep: Boolean): Set<String> {
        // 読み取り失敗時に空集合で上書きしない。画面にないアプリの除外設定も引き継ぐ。
        val next = updateExcluded(snapshot(settings), packageName, keep)
        settings.edit().putStringSet(KeeperHooks.KEY_EXCLUDED, HashSet(next)).apply()
        return next
    }
}
