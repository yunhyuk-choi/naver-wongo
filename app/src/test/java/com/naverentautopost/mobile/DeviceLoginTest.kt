package com.naverentautopost.mobile

import com.naverentautopost.mobile.data.DeviceCode
import com.naverentautopost.mobile.data.DeviceLogin
import com.naverentautopost.mobile.data.LoginOutcome
import com.naverentautopost.mobile.data.LoginWait
import com.naverentautopost.mobile.data.NetworkException
import com.naverentautopost.mobile.data.OneDriveException
import com.naverentautopost.mobile.data.PollResult
import com.naverentautopost.mobile.data.UrlConnectionHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 로그인 기다리기 — 진짜 시간·네트워크를 쓰지 않는다(가짜 시계 · 가짜 poll). */
class DeviceLoginTest {
    private val code = DeviceCode("ABCD-1234", "https://microsoft.com/devicelogin", "", 5, 60, "DC-SECRET")

    /** 기다리기가 시계를 그만큼 앞으로 민다. */
    private class FakeClock {
        var t = 0L
        val waits = mutableListOf<Long>()
        suspend fun wait(ms: Long) { waits += ms; t += ms }
    }

    private fun script(vararg steps: () -> PollResult): Pair<suspend () -> PollResult, () -> Int> {
        var i = 0
        return Pair({ steps[i++]() }, { i })
    }

    @Test
    fun networkErrorsWhileInBackgroundDoNotEndTheLoginAndItCompletesLater() = runBlocking {
        val clock = FakeClock()
        val seen = mutableListOf<LoginWait>()
        val net = { throw NetworkException("네트워크 실패 (POST login.microsoftonline.com): UnknownHostException") }
        val (poll, count) = script(
            { PollResult.Pending },
            net, net, net,                      // 브라우저로 넘어간 동안 — DNS 실패
            { PollResult.Pending },             // 돌아왔다
            { PollResult.Done },
        )
        val out = DeviceLogin.await(code, poll, clock::wait, { clock.t }, { seen += it })
        assertEquals(LoginOutcome.Done, out)
        assertEquals(6, count())
        assertEquals(listOf(LoginWait.Network, LoginWait.Pending), seen)
    }

    @Test
    fun keepsRetryingNetworkErrorsUntilTheCodeExpires() = runBlocking {
        val clock = FakeClock()
        var polls = 0
        val out = DeviceLogin.await(code, { polls++; throw NetworkException("네트워크 실패 (POST login.microsoftonline.com): UnknownHostException") },
            clock::wait, { clock.t })
        assertEquals(LoginOutcome.Expired, out)
        assertTrue("만료까지 여러 번 물어야 한다: $polls", polls >= 10)
        assertTrue("만료 뒤에는 묻지 않는다", clock.t <= 60_000L + 5_000L)
    }

    @Test
    fun serverRefusalEndsTheLogin() = runBlocking {
        for (reason in listOf("authorization_declined", "expired_token", "bad_verification_code")) {
            val clock = FakeClock()
            val (poll, count) = script(
                { PollResult.Pending },
                { throw NetworkException("네트워크 실패 (POST login.microsoftonline.com): UnknownHostException") },
                { PollResult.Failed(reason) },
                { fail("거절 뒤에 또 묻지 않는다"); PollResult.Pending },
            )
            val out = DeviceLogin.await(code, poll, clock::wait, { clock.t })
            assertEquals(LoginOutcome.Failed(reason), out)
            assertEquals(3, count())
        }
    }

    @Test
    fun nonNetworkErrorIsNotSwallowed() = runBlocking {
        val clock = FakeClock()
        try {
            DeviceLogin.await(code, { throw OneDriveException("JSON 이 아닌 응답 (HTTP 500)") }, clock::wait, { clock.t })
            fail("네트워크 오류가 아니면 올려야 한다")
        } catch (e: OneDriveException) {
            assertFalse(e is NetworkException)
        }
    }

    @Test
    fun slowDownWidensTheInterval() = runBlocking {
        val clock = FakeClock()
        val (poll, _) = script({ PollResult.SlowDown }, { PollResult.Done })
        assertEquals(LoginOutcome.Done, DeviceLogin.await(code, poll, clock::wait, { clock.t }))
        assertEquals(listOf(5_000L, 10_000L), clock.waits)
    }

    @Test
    fun startRetriesNetworkErrorsBrieflyThenGivesUp() = runBlocking {
        val clock = FakeClock()
        var tries = 0
        val got = DeviceLogin.retryOnNetwork(wait = clock::wait) {
            if (tries++ < 2) throw NetworkException("네트워크 실패 (POST login.microsoftonline.com): UnknownHostException")
            "ok"
        }
        assertEquals("ok", got)
        assertEquals(3, tries)

        tries = 0
        try {
            DeviceLogin.retryOnNetwork(wait = clock::wait) {
                tries++; throw NetworkException("네트워크 실패 (POST login.microsoftonline.com): UnknownHostException")
            }
            fail("재시도가 다 떨어지면 실패해야 한다")
        } catch (e: NetworkException) {
            assertEquals(3, tries)
        }

        tries = 0
        try {
            DeviceLogin.retryOnNetwork(wait = clock::wait) { tries++; throw OneDriveException("device-code 요청 실패 (HTTP 400)") }
            fail()
        } catch (e: OneDriveException) {
            assertEquals("서버 응답 실패는 다시 하지 않는다", 1, tries)
        }
    }

    @Test
    fun networkMessageCarriesOnlyTheHostName() {
        assertEquals("login.microsoftonline.com",
            UrlConnectionHttp.hostOf("https://login.microsoftonline.com/consumers/oauth2/v2.0/token?x=SECRET"))
        assertEquals("download.example", UrlConnectionHttp.hostOf("https://download.example/CAPABILITY-SECRET?tempauth=TOKEN"))
        assertNull(UrlConnectionHttp.hostOf("not a url"))

        // 진짜로 실패시켜 문구를 본다 — 존재하지 않는 도메인(.invalid 은 절대 풀리지 않는다).
        try {
            UrlConnectionHttp.request("POST", "https://no-such-host.invalid/path/CAPABILITY-SECRET?code=DC-SECRET",
                emptyMap(), "device_code=DC-SECRET".toByteArray(), 2_000)
            fail("풀리지 않는 호스트다")
        } catch (e: NetworkException) {
            val m = e.message!!
            assertTrue(m, m.startsWith("네트워크 실패 (POST no-such-host.invalid): "))
            assertFalse(m, m.contains("SECRET") || m.contains("/path") || m.contains("https"))
        }
    }
}
