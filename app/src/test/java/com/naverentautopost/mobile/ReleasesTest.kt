package com.naverentautopost.mobile

import com.naverentautopost.mobile.data.AppVersion
import com.naverentautopost.mobile.data.Http
import com.naverentautopost.mobile.data.HttpResp
import com.naverentautopost.mobile.data.Releases
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** GitHub Releases 흉내 — 진짜 api.github.com 에 가지 않는다. */
class ReleasesTest {
    private val apkBytes = "PK\u0003\u0004fake-apk".repeat(50).toByteArray()
    private val sha = AppVersion.sha256Hex(apkBytes)
    private val dl = "https://github.com/o/r/releases/download/v1.0.1"
    private val cdn = "https://release-assets.githubusercontent.com/x"

    inner class FakeGitHub(
        var tag: String = "v1.0.1",
        var versionJson: String = """{"versionCode":2,"versionName":"1.0.1","apk":"naver-wongo-1.0.1.apk","size":${apkBytes.size},"sha256":"$sha"}""",
        var assetSize: Long = apkBytes.size.toLong(),
        var digest: String = "sha256:$sha",
        var latestStatus: Int = 200,
        var apk: ByteArray = apkBytes,
    ) : Http {
        val calls = mutableListOf<String>()
        override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResp {
            calls += url
            assertEquals("GET", method)
            assertFalse("토큰을 보내지 않는다", headers.keys.any { it.equals("Authorization", true) })
            assertTrue("GitHub 는 User-Agent 를 요구한다", headers.containsKey("User-Agent"))
            return when (url) {
                Releases.LATEST_URL -> if (latestStatus != 200) HttpResp(latestStatus, ByteArray(0)) else HttpResp(200, """
                    {"tag_name":"$tag","draft":false,"assets":[
                      {"name":"version.json","size":200,"browser_download_url":"$dl/version.json"},
                      {"name":"naver-wongo-1.0.1.apk","size":$assetSize,"digest":"$digest","browser_download_url":"$dl/naver-wongo-1.0.1.apk"}
                    ]}""".toByteArray())
                // 자산은 githubusercontent 로 리디렉트된다
                "$dl/version.json" -> HttpResp(302, ByteArray(0), mapOf("Location" to "$cdn/version.json"))
                "$dl/naver-wongo-1.0.1.apk" -> HttpResp(302, ByteArray(0), mapOf("location" to "$cdn/apk"))
                "$cdn/version.json" -> HttpResp(200, versionJson.toByteArray())
                "$cdn/apk" -> HttpResp(200, apk)
                else -> HttpResp(404, ByteArray(0))
            }
        }
    }

    @Test
    fun findsLatestReleaseFollowsRedirectsAndVerifiesApk() {
        val gh = FakeGitHub()
        val r = Releases(gh)
        val v = r.latest()!!
        assertEquals(2, v.versionCode)
        assertEquals("1.0.1", v.versionName)
        assertEquals("$dl/naver-wongo-1.0.1.apk", v.downloadUrl)
        assertTrue(v.isNewerThan(1))
        assertFalse(v.isNewerThan(2))
        assertArrayEquals(apkBytes, r.downloadApk(v))
        assertEquals(Releases.LATEST_URL, gh.calls.first())
        assertTrue(gh.calls.contains("$cdn/apk"))
    }

    @Test
    fun digestIsOptional() {
        assertEquals(2, Releases(FakeGitHub(digest = "")).latest()!!.versionCode)
    }

    @Test
    fun noReleaseYetIsNull() {
        assertNull(Releases(FakeGitHub(latestStatus = 404)).latest())
    }

    @Test
    fun refusesInconsistentReleases() {
        listOf(
            FakeGitHub(tag = "v9.9.9"),                                 // 태그 ≠ versionName
            FakeGitHub(assetSize = 1),                                  // 자산 크기 ≠ size
            FakeGitHub(digest = "sha256:" + "0".repeat(64)),            // GitHub digest ≠ sha256
            FakeGitHub(versionJson = """{"versionCode":2,"versionName":"1.0.1","apk":"other.apk","size":1,"sha256":"$sha"}"""),  // 자산 없음
            FakeGitHub(versionJson = "garbage"),
            FakeGitHub(latestStatus = 403),                             // 요청 한도
        ).forEach {
            try { Releases(it).latest(); fail("받으면 안 된다") } catch (e: Releases.UpdateException) { /* ok */ }
        }
    }

    @Test
    fun refusesTamperedApkBytes() {
        val good = Releases(FakeGitHub()).latest()!!
        val tampered = apkBytes.copyOf().also { it[it.size - 1] = 'X'.code.toByte() }
        try {
            Releases(FakeGitHub(apk = tampered)).downloadApk(good); fail()
        } catch (e: Releases.UpdateException) {
            assertTrue(e.message!!.contains("sha256"))
        }
    }

    @Test
    fun refusesNonHttpsRedirect() {
        val gh = object : Http {
            override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int) =
                HttpResp(302, ByteArray(0), mapOf("Location" to "http://evil.example/apk"))
        }
        val v = AppVersion(2, "1.0.1", "a.apk", 1, sha, "https://github.com/x")
        try { Releases(gh).downloadApk(v); fail() } catch (e: Releases.UpdateException) { /* ok */ }
    }
}
