package com.naverentautopost.mobile.data

/**
 * device-code 로그인의 기다리기 — 화면(ViewModel)과 떨어진 순수 로직이라 테스트가 시계·기다리기를 바꿔 끼운다.
 *
 * 사용자는 코드를 넣으러 브라우저로 넘어가므로 그동안 앱은 백그라운드다. 그때 OS 가 네트워크를 막으면
 * poll 이 DNS 단계에서 실패한다(`NetworkException`). 이것은 **일시 오류**라 로그인을 포기하지 않고
 * device code 가 만료될 때까지 계속 묻는다. 서버가 준 진짜 실패(거절·만료 등)만 끝낸다.
 *
 * ⚠️ 비밀 규율: device code 는 상태·결과 어디에도 싣지 않는다.
 */
sealed interface LoginOutcome {
    data object Done : LoginOutcome
    data class Failed(val reason: String) : LoginOutcome
    data object Expired : LoginOutcome
}

enum class LoginWait {
    /** 서버가 "아직"이라고 답했다 — 사용자가 브라우저에서 로그인하길 기다린다. */
    Pending,
    /** 서버에 닿지 못했다 — 네트워크가 돌아오길(앱으로 돌아오길) 기다린다. */
    Network,
}

object DeviceLogin {
    /**
     * device code 가 만료될 때까지 묻는다.
     *  - [poll]: 한 번 묻기. `NetworkException` 은 일시 오류로 보고 다음 차례에 다시 묻는다.
     *  - [wait]: 다음 차례까지 기다리기(ms). 부르는 쪽이 앱 복귀 때 일찍 깨울 수 있다.
     *  - [onWait]: 기다리는 이유가 바뀔 때만 부른다.
     */
    suspend fun await(
        code: DeviceCode,
        poll: suspend () -> PollResult,
        wait: suspend (Long) -> Unit,
        now: () -> Long = System::currentTimeMillis,
        onWait: (LoginWait) -> Unit = {},
    ): LoginOutcome {
        var interval = code.intervalSec
        val deadline = now() + code.expiresInSec * 1000L
        var state = LoginWait.Pending
        fun set(s: LoginWait) {
            if (s != state) { state = s; onWait(s) }
        }
        while (now() < deadline) {
            wait(interval * 1000L)
            if (now() >= deadline) break
            val r = try {
                poll()
            } catch (e: NetworkException) {
                set(LoginWait.Network)
                continue
            }
            when (r) {
                PollResult.Pending -> set(LoginWait.Pending)
                PollResult.SlowDown -> { set(LoginWait.Pending); interval += 5 }
                PollResult.Done -> return LoginOutcome.Done
                is PollResult.Failed -> return LoginOutcome.Failed(r.reason)
            }
        }
        return LoginOutcome.Expired
    }

    /** 네트워크 오류일 때만 짧게 다시 한다([retries] 회). 그 밖의 실패는 바로 올린다. */
    suspend fun <T> retryOnNetwork(
        retries: Int = 2,
        backoffMs: Long = 1_500,
        wait: suspend (Long) -> Unit,
        block: suspend () -> T,
    ): T {
        var left = retries
        while (true) {
            try {
                return block()
            } catch (e: NetworkException) {
                if (left-- <= 0) throw e
                wait(backoffMs)
            }
        }
    }
}
