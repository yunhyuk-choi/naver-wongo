package com.naverentautopost.mobile

import com.naverentautopost.mobile.data.Graph
import com.naverentautopost.mobile.data.Http
import com.naverentautopost.mobile.data.HttpResp
import com.naverentautopost.mobile.data.NotConnectedException
import com.naverentautopost.mobile.data.OneDriveClient
import com.naverentautopost.mobile.data.PollResult
import com.naverentautopost.mobile.data.RefreshTokenStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.URLDecoder

/** PC tests/test_outbox.py 의 FakeGraph 와 같은 생각 — 진짜 Graph 에 가지 않는다. */
class OneDriveClientTest {
    private val rt0 = "RT-SECRET-0"
    private val rt1 = "RT-SECRET-1"
    private val at = "AT-SECRET"
    private val dc = "DC-SECRET"
    private val dl = "https://download.example/CAPABILITY-SECRET"

    class MemStore(var v: String? = null) : RefreshTokenStore {
        override fun load() = v
        override fun save(token: String?) { v = token }
    }

    inner class FakeGraph : Http {
        val calls = mutableListOf<Pair<String, String>>()
        val files = mutableMapOf<String, ByteArray>()
        var pending = 1

        private fun j(s: String, status: Int = 200) = HttpResp(status, s.toByteArray())

        override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResp {
            calls += method to url
            if (url.endsWith("/devicecode")) {
                assertTrue("개인 계정 전용 주소여야 한다", url.contains("/consumers/"))
                return j("""{"device_code":"$dc","user_code":"ABCD-1234","verification_uri":"https://microsoft.com/devicelogin","interval":1,"expires_in":60}""")
            }
            if (url.endsWith("/token")) {
                val form = String(body!!).split("&").associate { val (k, v) = it.split("="); k to URLDecoder.decode(v, "UTF-8") }
                assertEquals(Graph.PUBLIC_CLIENT_ID, form["client_id"])
                if (form["grant_type"]!!.contains("device_code")) {
                    if (pending-- > 0) return j("""{"error":"authorization_pending"}""", 400)
                    return j("""{"access_token":"$at","refresh_token":"$rt0","expires_in":3600}""")
                }
                assertEquals(Graph.SCOPE, form["scope"])
                if (form["refresh_token"] == "DEAD") return j("""{"error":"invalid_grant"}""", 400)
                return j("""{"access_token":"$at","refresh_token":"$rt1","expires_in":3600}""")
            }
            if (url.startsWith(dl)) {
                assertFalse("다운로드 주소에 Bearer 를 붙이지 않는다", headers.containsKey("Authorization"))
                return HttpResp(200, files[url.removePrefix("$dl/")]!!)
            }
            assertEquals("Bearer $at", headers["Authorization"])
            val path = URLDecoder.decode(url.substringAfter("root:/").substringBefore("?"), "UTF-8")
            assertTrue("우리 폴더 밖: $url", path.startsWith("naver-ent-autopost"))
            return when {
                method == "GET" && path.endsWith(":/children") ->
                    j("""{"value":[""" + files.keys.filter { it.startsWith(path.removeSuffix(":/children") + "/") }.joinToString(",") {
                        """{"name":"${it.substringAfterLast('/')}","size":${files[it]!!.size},"eTag":"e","file":{}}"""
                    } + "]}")
                method == "PUT" && path.endsWith(":/content") -> {
                    files[path.removeSuffix(":/content")] = body!!
                    j("""{"name":"x","size":${body.size}}""", 201)
                }
                method == "GET" && path in files -> j("""{"size":${files[path]!!.size},"@microsoft.graph.downloadUrl":"$dl/$path"}""")
                method == "GET" && (path == "naver-ent-autopost" || path == "naver-ent-autopost/outbox") -> j("""{"id":"f","folder":{}}""")
                method == "GET" -> j("{}", 404)
                else -> fail("예상 밖 호출: $method $url").let { j("{}", 500) }
            }
        }
    }

    @Test
    fun deviceLoginSavesRefreshTokenAndHidesSecretsInToString() {
        val store = MemStore()
        val c = OneDriveClient(store, FakeGraph())
        val code = c.startDeviceLogin()
        assertEquals("ABCD-1234", code.userCode)
        assertFalse(code.toString().contains(dc))
        assertEquals(PollResult.Pending, c.pollDeviceLogin(code))
        assertEquals(PollResult.Done, c.pollDeviceLogin(code))
        assertEquals(rt0, store.v)
        assertTrue(c.connected())
    }

    @Test
    fun refreshRotatesAndPersistsTheNewToken() {
        val store = MemStore(rt0)
        val c = OneDriveClient(store, FakeGraph())
        assertEquals(at, c.accessToken())
        assertEquals("회전된 토큰을 저장해야 한다", rt1, store.v)
    }

    @Test
    fun expiredLoginSaysNotConnectedWithoutLeakingTheToken() {
        val c = OneDriveClient(MemStore("DEAD"), FakeGraph())
        try {
            c.accessToken(); fail()
        } catch (e: NotConnectedException) {
            assertFalse(e.message!!.contains("DEAD"))
        }
        try {
            OneDriveClient(MemStore(null), FakeGraph()).list(Graph.OUTBOX); fail()
        } catch (e: NotConnectedException) { /* ok */ }
    }

    @Test
    fun publishedTxtRoundTripAndListStayInOurFolder() {
        val g = FakeGraph()
        g.files["naver-ent-autopost/outbox/2026-12-26_t1_제목.json"] = "{}".toByteArray()
        val c = OneDriveClient(MemStore(rt0), g)
        assertNull(c.download(Graph.OUTBOX, "published.txt"))
        c.uploadSmall(Graph.OUTBOX, "published.txt", "t1 https://blog.naver.com/a/223000000001\n".toByteArray())
        assertEquals("t1 https://blog.naver.com/a/223000000001\n", String(c.download(Graph.OUTBOX, "published.txt")!!))
        assertEquals(setOf("2026-12-26_t1_제목.json", "published.txt"), c.list(Graph.OUTBOX).map { it.name }.toSet())
    }

    @Test
    fun refusesFoldersAndNamesOutsideOurs() {
        val c = OneDriveClient(MemStore(rt0), FakeGraph())
        listOf<() -> Unit>(
            { c.list("Documents") },
            { c.download(Graph.OUTBOX, "../secret.txt") },
            { c.uploadSmall("naver-ent-autopost", "x.txt", ByteArray(1)) },
        ).forEach {
            try { it(); fail() } catch (e: IllegalArgumentException) { /* ok */ }
        }
    }
}
