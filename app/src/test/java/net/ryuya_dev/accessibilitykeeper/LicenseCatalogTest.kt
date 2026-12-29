package net.ryuya_dev.accessibilitykeeper

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ライセンス画面が参照する一覧と、その参照先の本文を検証する。 */
class LicenseCatalogTest {
    private fun read(path: String): String =
        requireNotNull(javaClass.getResourceAsStream("/$path")) { path }
            .bufferedReader()
            .use { it.readText() }

    private fun licenseText(id: String, license: String, asset: String): String {
        val catalog = JSONArray(read("legal/libraries.json"))
        val entry =
            (0 until catalog.length()).map(catalog::getJSONObject).single {
                it.getString("id") == id
            }
        assertEquals(license, entry.getString("license"))
        assertEquals(asset, entry.getString("asset"))
        return read(entry.getString("asset"))
    }

    @Test
    fun dexKitIncludesApacheAndBothGnuLicenses() {
        val text =
            licenseText("org.luckypray:dexkit", "LGPL-3.0 / Apache-2.0", "legal/DEXKIT-2.3.1.txt")
        assertTrue(text.contains("Apache License"))
        assertTrue(text.contains("GNU LESSER GENERAL PUBLIC LICENSE"))
        assertTrue(text.contains("GNU GENERAL PUBLIC LICENSE"))
    }

    @Test
    fun libcxxIncludesLlvmExceptions() {
        val text =
            licenseText(
                "dev.rikka.ndk.thirdparty:cxx",
                "Apache-2.0 WITH LLVM-exception",
                "legal/LIBCXX-1.2.0.txt",
            )
        assertTrue(text.contains("LLVM Exceptions to the Apache 2.0 License"))
    }
}
