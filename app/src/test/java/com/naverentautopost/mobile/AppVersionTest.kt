package com.naverentautopost.mobile

import com.naverentautopost.mobile.data.AppVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppVersionTest {
    private val sha = "a".repeat(64)

    @Test
    fun parsesVersionJsonWrittenByReleaseAssets() {
        val v = AppVersion.parse("""{"versionCode":3,"versionName":"1.2.0","apk":"naver-wongo-1.2.0.apk","size":1234,"sha256":"$sha"}""")
        assertEquals(3, v.versionCode)
        assertEquals("1.2.0", v.versionName)
        assertTrue(v.isNewerThan(2))
        assertFalse(v.isNewerThan(3))
        assertFalse(v.isNewerThan(4))
    }

    @Test
    fun refusesUnsafeOrIncompleteVersionJson() {
        listOf(
            "not json",
            """{"versionName":"1"}""",
            """{"versionCode":2,"apk":"../evil.apk","size":1,"sha256":"$sha"}""",
            """{"versionCode":2,"apk":"a.apk","size":1,"sha256":"short"}""",
            """{"versionCode":2,"apk":"a.apk","size":0,"sha256":"$sha"}""",
        ).forEach {
            try {
                AppVersion.parse(it); fail("받으면 안 된다: $it")
            } catch (e: IllegalArgumentException) { /* ok */ }
        }
    }

    @Test
    fun sha256MatchesPythonHashlib() {
        // python -c "import hashlib;print(hashlib.sha256(b'nea').hexdigest())"
        assertEquals("11e74850959a58a843bea93e99414a3a198e5f17078a2566b453caa62aaff4da", AppVersion.sha256Hex("nea".toByteArray()))
    }
}
