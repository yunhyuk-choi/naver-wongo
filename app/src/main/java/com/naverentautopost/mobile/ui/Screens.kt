package com.naverentautopost.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.naverentautopost.mobile.BuildConfig
import com.naverentautopost.mobile.data.OutboxEntry
import com.naverentautopost.mobile.data.Releases
import java.io.File
import java.time.LocalDate

/** 액티비티가 해 주는 일 — 브라우저 열기 · 복사 · 설치 · 저장 권한. */
interface Actions {
    fun openUrl(url: String, chrome: Boolean = false)
    fun copy(label: String, text: String)
    fun install(apk: File)
    fun withDownloadsPermission(then: () -> Unit)
}

fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = composed {
    clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(vm: AppViewModel, actions: Actions) {
    val snack = remember { SnackbarHostState() }
    val msg = vm.message
    LaunchedEffect(msg) {
        if (msg != null) {
            snack.showSnackbar(msg)
            vm.message = null
        }
    }
    val screen = vm.screen
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(when (screen) {
                        Screen.Home -> "네이버 원고"
                        Screen.Login -> "OneDrive 로그인"
                        is Screen.Preview -> "미리보기"
                        is Screen.Record -> "발행 기록"
                        Screen.Settings -> "설정 · 업데이트"
                    }, fontWeight = FontWeight.Bold)
                },
                navigationIcon = {
                    if (screen != Screen.Home) TextButton(onClick = { vm.back() }) { Text("← 뒤로") }
                },
                actions = {
                    if (screen == Screen.Home) TextButton(onClick = { vm.push(Screen.Settings) }) { Text("설정") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            vm.busy?.let {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(it, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            when (screen) {
                Screen.Home -> HomeScreen(vm, actions)
                Screen.Login -> LoginScreen(vm, actions)
                is Screen.Preview -> PreviewScreen(vm, actions, screen.name)
                is Screen.Record -> RecordScreen(vm, screen.url)
                Screen.Settings -> SettingsScreen(vm, actions)
            }
        }
    }
    vm.handedOff?.let { name -> HandOffDialog(vm, actions, name) }
}

// =================================================================== 목록
private enum class Group(val label: String) { TODAY("오늘"), UPCOMING("다가오는 글"), OVERDUE("지난 글 · 아직 발행 안 함"), DONE("발행됨") }

private fun groupOf(e: OutboxEntry, today: LocalDate): Group = when {
    e.published != null -> Group.DONE
    e.scheduled == today -> Group.TODAY
    e.scheduled.isAfter(today) -> Group.UPCOMING
    else -> Group.OVERDUE
}

@Composable
private fun HomeScreen(vm: AppViewModel, actions: Actions) {
    val today = LocalDate.now()
    val groups = vm.entries.groupBy { groupOf(it, today) }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
        if (!vm.connected) {
            item {
                Banner(Color(0xFFFFF4E6)) {
                    Text("OneDrive 로그인이 필요하다", fontWeight = FontWeight.Bold)
                    Text("개인 Microsoft 계정으로 한 번 로그인하면 유지된다. 받아 둔 원고는 로그인 없이도 볼 수 있다.", fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { vm.startLogin() }) { Text("로그인") }
                }
            }
        }
        vm.update?.let { u ->
            item {
                Banner(Color(0xFFE7F5FF)) {
                    Text("새 버전 ${u.versionName} 이 있다 (지금 ${BuildConfig.VERSION_NAME})", fontWeight = FontWeight.Bold)
                    Button(onClick = { vm.downloadUpdate { actions.install(it) } }) { Text("내려받아 설치") }
                }
            }
        }
        if (vm.logNeedsSync) {
            item {
                Banner(Color(0xFFFFF0F6)) {
                    Text("발행 기록이 OneDrive 에 아직 반영되지 않았다", fontWeight = FontWeight.Bold)
                    Button(onClick = { vm.syncLog() }, enabled = vm.connected) { Text("지금 맞추기") }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.refresh() }, enabled = vm.connected && vm.busy == null) { Text("새로고침") }
                OutlinedButton(onClick = { vm.downloadAll() }, enabled = vm.connected && vm.busy == null) { Text("전부 받아 두기") }
            }
            Text(
                "OneDrive 「naver-ent-autopost/outbox」 · 마지막 확인 ${vm.repo.lastRefreshed ?: "없음"}",
                fontSize = 12.sp, color = Color(0xFF888888), modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        if (vm.entries.isEmpty()) {
            item {
                Text("원고가 없다 — PC 에서 `python -m scripts.outbox export … --upload` 로 올린 뒤 새로고침.",
                    modifier = Modifier.padding(16.dp), fontSize = 14.sp)
            }
        }
        Group.entries.forEach { g ->
            val list = groups[g].orEmpty()
            if (list.isNotEmpty()) {
                item(key = "h-${g.name}") {
                    Text("${g.label} (${list.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp))
                }
                items(if (g == Group.DONE) list.sortedByDescending { it.scheduled } else list, key = { it.name }) { e ->
                    EntryRow(e, g) { vm.open(e) }
                }
            }
        }
    }
}

@Composable
private fun Banner(color: Color, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = color),
    ) { Column(Modifier.padding(12.dp)) { content() } }
}

@Composable
private fun Badge(text: String, color: Color) {
    Text(text, fontSize = 11.sp, color = Color.White, fontWeight = FontWeight.Bold,
        modifier = Modifier.background(color, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
}

@Composable
private fun EntryRow(e: OutboxEntry, g: Group, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${e.scheduled}", fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(e.ref, fontSize = 13.sp, color = Color(0xFF666666), fontFamily = FontFamily.Monospace)
            when (g) {
                Group.TODAY -> Badge("오늘", Color(0xFF7048E8))
                Group.OVERDUE -> Badge("지남", Color(0xFFE8590C))
                Group.DONE -> Badge("발행됨", Color(0xFF2B8A3E))
                Group.UPCOMING -> Unit
            }
            if (e.cached) Badge(if (e.stale) "새 판 있음" else "받아 둠", if (e.stale) Color(0xFFF08C00) else Color(0xFF868E96))
            if (e.remoteSize == 0L && e.cached) Badge("오프라인", Color(0xFF495057))
        }
        Text(e.title, fontSize = 15.sp, maxLines = 2)
        val extra = buildList {
            if (e.photos > 0) add("사진 ${e.photos}장")
            if (e.remoteSize > 0) add("%.1fMB".format(e.remoteSize / 1048576.0))
            e.published?.let { add(it.url.removePrefix("https://")) }
        }
        if (extra.isNotEmpty()) Text(extra.joinToString(" · "), fontSize = 12.sp, color = Color(0xFF888888))
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

// =================================================================== 로그인
@Composable
private fun LoginScreen(vm: AppViewModel, actions: Actions) {
    Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("개인 Microsoft 계정(개인 OneDrive)으로 로그인한다. 회사·학교 계정은 받지 않는다.", fontSize = 14.sp)
        Text("앱이 쓰는 자리는 OneDrive 「naver-ent-autopost/outbox」 폴더 하나뿐이다.", fontSize = 13.sp, color = Color(0xFF666666))
        val dc = vm.deviceCode
        if (dc != null) {
            Text("1. 아래 코드를 복사한다", fontWeight = FontWeight.Bold)
            SelectionContainer {
                Text(dc.userCode, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.background(Color(0xFFF1F3F5), RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 8.dp))
            }
            OutlinedButton(onClick = { actions.copy("로그인 코드", dc.userCode) }) { Text("코드 복사") }
            Text("2. 브라우저에서 ${dc.verificationUri} 를 열고 코드를 붙여넣은 뒤 로그인한다", fontWeight = FontWeight.Bold)
            Button(onClick = { actions.openUrl(dc.verificationUri) }) { Text("브라우저 열기") }
            Text("3. 이 화면으로 돌아오면 자동으로 이어진다", fontWeight = FontWeight.Bold)
        }
        Text(vm.loginStatus.replace("**", ""), fontSize = 14.sp)
        if (dc == null && vm.loginStatus.isNotEmpty() && !vm.connected && !vm.loginStatus.endsWith("…")) {
            Button(onClick = { vm.back(); vm.startLogin() }) { Text("다시 시도") }
        }
    }
}

// =================================================================== 미리보기
@Composable
private fun PreviewScreen(vm: AppViewModel, actions: Actions, name: String) {
    val m = vm.preview
    val entry = vm.entries.firstOrNull { it.name == name }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            when {
                m != null -> LazyColumn(Modifier.fillMaxSize()) { manuscriptItems(m) { actions.openUrl(it) } }
                vm.previewError != null -> Text("이 원고를 못 연다 — ${vm.previewError}", modifier = Modifier.padding(16.dp))
                else -> Text("불러오는 중…", modifier = Modifier.padding(16.dp))
            }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            entry?.published?.let {
                Text("발행됨: ${it.url}", fontSize = 12.sp, color = Color(0xFF2B8A3E), modifier = Modifier.padding(bottom = 6.dp))
            }
            Button(
                onClick = { actions.withDownloadsPermission { vm.handOff(name, m!!.ref) { } } },
                enabled = m != null && vm.busy == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("네이버로 넘기기 (다운로드 폴더에 저장 → Chrome)") }
        }
    }
}

@Composable
private fun HandOffDialog(vm: AppViewModel, actions: Actions, name: String) {
    AlertDialog(
        onDismissRequest = { vm.handedOff = null },
        title = { Text("다운로드 폴더에 저장했다") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text("1. 「Chrome 열기」 → 네이버 블로그 글쓰기 (로그인은 Chrome 에서)")
                Text("2. 주소창을 누르고 「nea폰」 입력 → ☆ 북마크 항목을 누른다", fontWeight = FontWeight.Bold)
                Text("3. 📂 원고 파일 고르기 → ☰ 다운로드 → 위 파일")
                Text("4. 본문 넣기 → 훑어보고 네이버 발행은 직접 누른다")
                Text("5. 발행된 글 화면에서 ⋮ → 공유 → 「네이버 원고」 앱 → 기록")
                Text("글쓰기 주소: ${vm.repo.writeUrl}", fontSize = 12.sp, color = Color(0xFF888888))
            }
        },
        confirmButton = {
            Button(onClick = { actions.openUrl(vm.repo.writeUrl, chrome = true); vm.handedOff = null }) { Text("Chrome 열기") }
        },
        dismissButton = { TextButton(onClick = { vm.handedOff = null }) { Text("닫기") } },
    )
}

// =================================================================== 발행 기록 (공유 받기)
@Composable
private fun RecordScreen(vm: AppViewModel, url: String) {
    var ref by remember(url) { mutableStateOf(vm.pendingRef ?: "") }
    val today = LocalDate.now()
    // 후보: 아직 발행 안 된 원고를 오늘에 가까운 순으로.
    val candidates = vm.entries.filter { it.published == null }
        .sortedBy { kotlin.math.abs(it.scheduled.toEpochDay() - today.toEpochDay()) }.take(12)
    val already = vm.entries.firstOrNull { it.published?.url == url }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("발행된 글 주소", fontWeight = FontWeight.Bold)
        SelectionContainer { Text(url, fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
        already?.let { Text("이미 ${it.ref} 로 기록돼 있다 — 다시 기록하면 번호를 바꾼다", color = Color(0xFFE8590C), fontSize = 13.sp) }
        OutlinedTextField(value = ref, onValueChange = { ref = it.trim() }, label = { Text("원고 번호 (t123 · b5)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        if (candidates.isNotEmpty()) {
            Text("아직 발행 안 한 원고에서 고르기", fontSize = 13.sp, color = Color(0xFF666666))
            candidates.forEach { e ->
                val selected = e.ref == ref
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (selected) Color(0xFFE7F5FF) else Color.Transparent, RoundedCornerShape(6.dp))
                        .clickable { ref = e.ref }.padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(e.ref, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.width(64.dp))
                    Text("${e.scheduled}", fontSize = 13.sp)
                    Text(e.title, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
        Button(onClick = { vm.record(ref, url) { vm.back() } }, enabled = ref.isNotBlank() && vm.busy == null,
            modifier = Modifier.fillMaxWidth()) { Text("기록 (OneDrive published.txt 에 반영)") }
        Text("PC 로 돌아가면 `python -m scripts.outbox mark --from-onedrive` 로 DB 에 반영한다.", fontSize = 12.sp, color = Color(0xFF888888))
    }
}

// =================================================================== 설정 · 업데이트
@Composable
private fun SettingsScreen(vm: AppViewModel, actions: Actions) {
    var url by remember { mutableStateOf(vm.repo.writeUrl) }
    val log = remember(vm.entries) { vm.publishLog() }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("앱 버전 ${BuildConfig.VERSION_NAME} (코드 ${BuildConfig.VERSION_CODE})", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.checkUpdate() }, enabled = vm.busy == null) { Text("업데이트 확인") }
            vm.update?.let { Button(onClick = { vm.downloadUpdate { f -> actions.install(f) } }) { Text("${it.versionName} 설치") } }
        }
        Text("새 버전은 GitHub ${Releases.REPO} 의 최신 릴리스에서 받는다 (APK 크기·sha256 대조 후 설치).",
            fontSize = 12.sp, color = Color(0xFF888888))
        HorizontalDivider()
        Text("네이버 글쓰기 주소", fontWeight = FontWeight.Bold)
        OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("모바일 글쓰기 화면이 바로 안 뜨면 https://m.blog.naver.com/<블로그ID>/postwrite 처럼 바꿔 본다.",
            fontSize = 12.sp, color = Color(0xFF888888))
        OutlinedButton(onClick = { vm.repo.writeUrl = url; vm.message = "저장했다" }) { Text("주소 저장") }
        HorizontalDivider()
        Text("발행 기록 (${log.size}건)", fontWeight = FontWeight.Bold)
        val text = log.joinToString("\n") { it.line() }
        SelectionContainer {
            Text(text.ifEmpty { "아직 없다" }, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().background(Color(0xFFF8F9FA)).padding(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { actions.copy("발행 기록", text) }, enabled = text.isNotEmpty()) { Text("전체 복사") }
            OutlinedButton(onClick = { vm.syncLog() }, enabled = vm.connected && vm.busy == null) { Text("OneDrive 와 맞추기") }
        }
        HorizontalDivider()
        if (vm.connected) {
            Text("OneDrive: 연결됨", fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { vm.logout() }) { Text("OneDrive 로그아웃") }
        } else {
            Text("OneDrive: 로그인 안 됨", fontWeight = FontWeight.Bold)
            Button(onClick = { vm.startLogin() }) { Text("로그인") }
        }
    }
}
