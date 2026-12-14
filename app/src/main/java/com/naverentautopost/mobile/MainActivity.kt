package com.naverentautopost.mobile

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.naverentautopost.mobile.ui.Actions
import com.naverentautopost.mobile.ui.App
import com.naverentautopost.mobile.ui.AppViewModel
import java.io.File

class MainActivity : ComponentActivity(), Actions {
    private val vm: AppViewModel by viewModels()
    private var afterPermission: (() -> Unit)? = null

    private val askWrite = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val then = afterPermission
        afterPermission = null
        if (ok) then?.invoke() else vm.message = "저장 권한이 없어 다운로드 폴더에 못 넣었다"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF03C75A), secondary = Color(0xFF7048E8))) {
                BackHandler(enabled = vm.stack.size > 1) { vm.back() }
                App(vm, this)
            }
        }
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        // 브라우저에서 코드를 넣고 돌아왔으면 기다리지 말고 바로 로그인 완료를 확인한다.
        vm.onAppResumed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** Chrome 글 화면 「공유 → 네이버 원고」 — text/plain 으로 주소(와 제목)가 온다. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            vm.onShared(intent.getStringExtra(Intent.EXTRA_TEXT))
        }
    }

    override fun openUrl(url: String, chrome: Boolean) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (chrome) {
            // 북마클릿은 Chrome 에서만 돈다 — Chrome 이 있으면 Chrome 으로 연다.
            try {
                startActivity(Intent(view).setPackage("com.android.chrome"))
                return
            } catch (e: ActivityNotFoundException) {
                vm.message = "Chrome 이 없어 기본 브라우저로 연다 — 북마클릿은 Chrome 에서만 돈다"
            }
        }
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            vm.message = "주소를 열 앱이 없다"
        }
    }

    override fun copy(label: String, text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(this, "복사했다", Toast.LENGTH_SHORT).show()
    }

    override fun install(apk: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            vm.message = "「이 출처의 앱 허용」을 켠 뒤 돌아와서 다시 「설치」를 눌러줘"
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", apk)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(i)
        } catch (e: ActivityNotFoundException) {
            vm.message = "설치 화면을 못 열었다"
        }
    }

    override fun withDownloadsPermission(then: () -> Unit) {
        // 안드로이드 10+ 는 MediaStore 로 권한 없이 「다운로드」에 쓴다. 8~9 만 저장 권한이 필요하다.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        ) {
            then()
            return
        }
        afterPermission = then
        askWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
}
