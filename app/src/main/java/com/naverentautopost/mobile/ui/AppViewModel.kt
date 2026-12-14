package com.naverentautopost.mobile.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.naverentautopost.mobile.BuildConfig
import com.naverentautopost.mobile.data.AppVersion
import com.naverentautopost.mobile.data.DeviceCode
import com.naverentautopost.mobile.data.DeviceLogin
import com.naverentautopost.mobile.data.LoginOutcome
import com.naverentautopost.mobile.data.LoginWait
import com.naverentautopost.mobile.data.Manuscript
import com.naverentautopost.mobile.data.NotConnectedException
import com.naverentautopost.mobile.data.OutboxEntry
import com.naverentautopost.mobile.data.PublishEntry
import com.naverentautopost.mobile.data.PublishLog
import com.naverentautopost.mobile.data.Repo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

sealed interface Screen {
    data object Home : Screen
    data object Login : Screen
    data class Preview(val name: String) : Screen
    data class Record(val url: String) : Screen
    data object Settings : Screen
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = Repo(app)

    val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen: Screen get() = stack.last()

    var connected by mutableStateOf(repo.drive.connected())
        private set
    var entries by mutableStateOf<List<OutboxEntry>>(emptyList())
        private set
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
    var deviceCode by mutableStateOf<DeviceCode?>(null)
        private set
    var loginStatus by mutableStateOf("")
        private set
    var preview by mutableStateOf<Manuscript?>(null)
        private set
    var previewError by mutableStateOf<String?>(null)
        private set
    var update by mutableStateOf<AppVersion?>(null)
        private set
    var downloadedApk by mutableStateOf<File?>(null)
        private set
    /** 「네이버로 넘기기」 직후 보여 줄 안내 — 저장한 파일 이름. */
    var handedOff by mutableStateOf<String?>(null)

    var logNeedsSync by mutableStateOf(repo.logNeedsSync)
        private set

    private var loginJob: Job? = null

    init {
        reloadLocal()
        if (connected) refresh(quiet = true)
        else viewModelScope.launch { checkUpdateNow() }   // 업데이트 확인은 로그인과 무관하다(GitHub)
    }

    fun push(s: Screen) { stack.add(s) }
    fun back(): Boolean {
        if (stack.size <= 1) return false
        val gone = stack.removeAt(stack.size - 1)
        if (gone is Screen.Login) cancelLogin()
        if (gone is Screen.Preview) { preview = null; previewError = null }
        return true
    }

    private fun reloadLocal() {
        entries = repo.entries()
        logNeedsSync = repo.logNeedsSync
    }

    /** 오래 걸리는 일 한 자리 — 진행 문구 · 실패 문구 · 로그인 만료 처리. 비밀값은 문구에 없다. */
    private fun work(label: String, quiet: Boolean = false, block: suspend () -> Unit) {
        viewModelScope.launch {
            if (!quiet) busy = label
            try {
                block()
            } catch (e: NotConnectedException) {
                connected = repo.drive.connected()
                message = e.message
            } catch (e: Exception) {
                if (!quiet) message = e.message ?: e.javaClass.simpleName
            } finally {
                if (!quiet) busy = null
                reloadLocal()
            }
        }
    }

    // ------------------------------------------------------------- 목록
    fun refresh(quiet: Boolean = false) = work("OneDrive 목록 보는 중…", quiet) {
        withContext(Dispatchers.IO) {
            repo.refresh()
        }
        checkUpdateNow()
    }

    fun downloadAll() = work("원고 내려받는 중…") {
        withContext(Dispatchers.IO) {
            repo.refresh()
            val todo = repo.entries().filter { (!it.cached || it.stale) && it.remoteSize > 0 }
            todo.forEachIndexed { i, e ->
                withContext(Dispatchers.Main) { busy = "원고 내려받는 중… ${i + 1}/${todo.size}" }
                repo.download(e.name)
            }
        }
        message = "오프라인으로 볼 수 있게 받아 두었다"
    }

    fun open(entry: OutboxEntry) {
        preview = null
        previewError = null
        push(Screen.Preview(entry.name))
        work("원고 여는 중…") {
            withContext(Dispatchers.IO) {
                if (!entry.cached || entry.stale) {
                    if (entry.remoteSize > 0 && repo.drive.connected()) repo.download(entry.name)
                }
            }
            try {
                preview = withContext(Dispatchers.Default) { repo.load(entry.name) }
            } catch (e: Exception) {
                previewError = e.message
            }
        }
    }

    // ------------------------------------------------------------- 로그인
    /** 앱 복귀 때 기다리던 poll 을 일찍 깨운다(쌓이지 않게 하나만). */
    private val loginWake = Channel<Unit>(Channel.CONFLATED)

    private suspend fun loginWait(ms: Long) {
        withTimeoutOrNull(ms) { loginWake.receive() }
    }

    fun startLogin() {
        push(Screen.Login)
        deviceCode = null
        loginStatus = "코드 받는 중…"
        loginJob?.cancel()
        while (loginWake.tryReceive().isSuccess) Unit   // 지난 로그인의 깨우기 신호는 버린다
        loginJob = viewModelScope.launch {
            try {
                val dc = DeviceLogin.retryOnNetwork(wait = { delay(it) }) {
                    withContext(Dispatchers.IO) { repo.drive.startDeviceLogin() }
                }
                deviceCode = dc
                val asking = "브라우저에서 코드를 넣고 **개인** Microsoft 계정으로 로그인해줘"
                loginStatus = asking
                val outcome = DeviceLogin.await(
                    code = dc,
                    poll = { withContext(Dispatchers.IO) { repo.drive.pollDeviceLogin(dc) } },
                    wait = ::loginWait,
                    onWait = { w ->
                        loginStatus = when (w) {
                            LoginWait.Pending -> asking
                            LoginWait.Network -> "네트워크 대기 중 — 앱으로 돌아오면 이어서 확인한다"
                        }
                    },
                )
                when (outcome) {
                    LoginOutcome.Done -> {
                        connected = true
                        deviceCode = null
                        loginStatus = "로그인됐다"
                        if (screen is Screen.Login) back()
                        refresh()
                    }
                    is LoginOutcome.Failed -> {
                        loginStatus = "로그인이 끝나지 않았다 (${outcome.reason}) — 다시 시도해줘"
                        deviceCode = null
                    }
                    LoginOutcome.Expired -> {
                        loginStatus = "시간이 지났다 — 다시 시도해줘"
                        deviceCode = null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                loginStatus = e.message ?: "로그인 실패"
                deviceCode = null
            }
        }
    }

    /** 앱이 다시 앞으로 왔다 — 기다리던 로그인이 있으면 바로 한 번 묻는다. */
    fun onAppResumed() {
        if (deviceCode != null && loginJob?.isActive == true) loginWake.trySend(Unit)
    }

    private fun cancelLogin() {
        loginJob?.cancel()
        loginJob = null
        deviceCode = null
    }

    fun logout() {
        repo.logout()
        connected = false
        message = "OneDrive 로그인 정보를 지웠다 (받아 둔 원고는 남아 있다)"
    }

    // ------------------------------------------------------------- 네이버로 넘기기
    fun handOff(name: String, ref: String, onSaved: (String) -> Unit) = work("다운로드 폴더에 저장 중…") {
        val saved = withContext(Dispatchers.IO) { repo.saveToDownloads(name) }
        repo.pendingRef = ref
        handedOff = saved
        onSaved(repo.writeUrl)
    }

    // ------------------------------------------------------------- 발행 기록
    fun onShared(text: String?) {
        val url = PublishLog.postUrlFromShare(text)
        if (url.isEmpty()) {
            message = "공유받은 내용에 네이버 블로그 글 주소가 없다 — 발행된 글 화면에서 「공유」해줘"
            return
        }
        push(Screen.Record(url))
    }

    val pendingRef: String? get() = repo.pendingRef

    fun publishLog(): List<PublishEntry> = repo.publishLog()


    fun record(ref: String, url: String, onDone: () -> Unit) {
        val r = PublishLog.normalizeRef(ref)
        if (r == null) {
            message = "원고 번호는 t123 · b5 모양이다"
            return
        }
        val e = entries.firstOrNull { it.ref == r }
        val entry = PublishEntry(r, url, e?.scheduled?.toString() ?: "", e?.title ?: "")
        work("기록 중…") {
            try {
                withContext(Dispatchers.IO) { repo.record(entry) }
                message = if (repo.logNeedsSync) "폰에 기록했다 — OneDrive 로그인 후 「지금 맞추기」로 반영한다"
                else "기록했다 — OneDrive published.txt 에 반영됨"
            } catch (ex: Exception) {
                connected = repo.drive.connected()
                message = "폰에는 기록했다. OneDrive 반영은 다음 새로고침 때 다시 한다 (${ex.message})"
            }
            onDone()
        }
    }

    fun syncLog() = work("발행 기록 맞추는 중…") {
        withContext(Dispatchers.IO) { repo.syncPublished() }
        message = "발행 기록을 OneDrive 와 맞췄다"
    }

    // ------------------------------------------------------------- 업데이트
    private suspend fun checkUpdateNow() {
        val v = try { withContext(Dispatchers.IO) { repo.checkUpdate() } } catch (e: Exception) { null }
        update = v?.takeIf { it.isNewerThan(BuildConfig.VERSION_CODE) }
    }

    fun checkUpdate() = work("업데이트 확인 중…") {
        val v = withContext(Dispatchers.IO) { repo.checkUpdate() }
        update = v?.takeIf { it.isNewerThan(BuildConfig.VERSION_CODE) }
        message = when {
            v == null -> "GitHub 에 아직 릴리스가 없다"
            update == null -> "최신이다 (설치 ${BuildConfig.VERSION_NAME} · 최신 릴리스 ${v.versionName})"
            else -> "새 버전 ${v.versionName} 이 있다"
        }
    }

    fun downloadUpdate(onReady: (File) -> Unit) {
        val v = update ?: return
        work("새 버전 내려받는 중…") {
            val f = withContext(Dispatchers.IO) { repo.downloadApk(v) }
            downloadedApk = f
            onReady(f)
        }
    }
}
