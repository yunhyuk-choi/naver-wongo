package com.naverentautopost.mobile.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 개인 OneDrive — Microsoft Graph. PC `app/onedrive.py` 와 **같은 방식·같은 값**:
 *  - 공개 클라이언트(Microsoft Graph PowerShell 공개 id) + device-code 로그인 + 회전 refresh token
 *  - 인가 주소 `/consumers/` — 개인 Microsoft 계정만
 *  - 권한 `Files.ReadWrite offline_access`
 *  - 쓰는 자리: `naver-ent-autopost/outbox`(원고·발행 기록) 하나뿐 — 앱 업데이트는 GitHub Releases(`Releases.kt`)
 *
 * ⚠️ 비밀 규율: 토큰·device code·다운로드 주소는 **로그·예외 문구 어디에도 싣지 않는다.**
 * 사용자 코드는 로그인 화면에만 보인다(로그로 보내지 않는다).
 */
object Graph {
    const val GRAPH = "https://graph.microsoft.com/v1.0"
    const val AUTHORITY = "https://login.microsoftonline.com/consumers/oauth2/v2.0"
    const val PUBLIC_CLIENT_ID = "14d82eec-204b-4c2f-b7e8-296a70dab67e"
    const val SCOPE = "Files.ReadWrite offline_access"
    const val ROOT = "naver-ent-autopost"
    const val OUTBOX = "$ROOT/outbox"
    val FOLDERS = setOf(OUTBOX)
}

open class OneDriveException(message: String) : Exception(message)
class NotConnectedException(message: String) : OneDriveException(message)

/**
 * 서버 응답을 못 받은 실패(DNS·연결·타임아웃 등 IOException) — **일시 오류**일 수 있다.
 * 예: 앱이 백그라운드로 가 OS 가 네트워크를 막은 동안. 문구에는 호스트 이름만 싣는다.
 */
class NetworkException(message: String) : OneDriveException(message)

class HttpResp(val status: Int, val body: ByteArray, val headers: Map<String, String> = emptyMap()) {
    fun text(): String = String(body, Charsets.UTF_8)
}

/** HTTP 한 자리 — 테스트가 바꿔 끼운다(진짜 Graph 에 가지 않는다). */
fun interface Http {
    fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResp
}

/** HttpURLConnection 구현. **리디렉트를 따라가지 않는다** — Authorization 이 다른 호스트로 새지 않게. */
object UrlConnectionHttp : Http {
    override fun request(method: String, url: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Int): HttpResp {
        // ⚠️ 문구에는 **호스트 이름만** — 경로·쿼리(다운로드 주소는 그 자체가 자격증명이다)는 싣지 않는다.
        val where = hostOf(url)?.let { "$method $it" } ?: method
        val c = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw NetworkException("네트워크 실패 ($where): ${e.javaClass.simpleName}")
        } catch (e: Exception) {
            throw OneDriveException("네트워크 실패 ($method)")
        }
        try {
            c.requestMethod = method
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = timeoutMs
            c.useCaches = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            val bytes = stream?.use { s ->
                val out = ByteArrayOutputStream()
                s.copyTo(out, 64 * 1024)
                out.toByteArray()
            } ?: ByteArray(0)
            val hs = c.headerFields.filterKeys { it != null }.mapValues { it.value.firstOrNull() ?: "" }
            return HttpResp(status, bytes, hs)
        } catch (e: IOException) {
            // ⚠️ 주소를 싣지 않는다(호스트 이름만) — 다운로드 주소는 그 자체가 자격증명이다.
            throw NetworkException("네트워크 실패 ($where): ${e.javaClass.simpleName}")
        } finally {
            c.disconnect()
        }
    }

    /** 주소의 호스트 이름만. 이상한 주소면 null(아무것도 싣지 않는다). */
    internal fun hostOf(url: String): String? = try {
        URL(url).host?.takeIf { h -> h.isNotEmpty() && h.all { it.isLetterOrDigit() || it == '.' || it == '-' } }
    } catch (e: Exception) {
        null
    }
}

/** refresh token 보관 — 앱에서는 Keystore 로 암호화된 저장소(`TokenStore`). */
interface RefreshTokenStore {
    fun load(): String?
    fun save(token: String?)
}

data class DeviceCode(
    val userCode: String,
    val verificationUri: String,
    val message: String,
    val intervalSec: Int,
    val expiresInSec: Int,
    internal val deviceCode: String,
) {
    override fun toString(): String = "DeviceCode(…)"   // 값이 실수로 로그에 찍히지 않게
}

sealed interface PollResult {
    data object Pending : PollResult
    data object SlowDown : PollResult
    data object Done : PollResult
    data class Failed(val reason: String) : PollResult
}

data class DriveItem(val name: String, val size: Long, val eTag: String, val lastModified: String)

class OneDriveClient(
    private val tokens: RefreshTokenStore,
    private val http: Http = UrlConnectionHttp,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var access: String = ""
    private var accessExp: Long = 0

    fun connected(): Boolean = !tokens.load().isNullOrEmpty()

    fun logout() {
        tokens.save(null)
        access = ""; accessExp = 0
    }

    private fun form(vararg kv: Pair<String, String>): ByteArray =
        kv.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }.toByteArray(Charsets.US_ASCII)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private val formHeaders = mapOf("Content-Type" to "application/x-www-form-urlencoded")

    private fun obj(r: HttpResp): JsonObject = try {
        json.parseToJsonElement(r.text().ifEmpty { "{}" }) as? JsonObject ?: JsonObject(emptyMap())
    } catch (e: Exception) {
        throw OneDriveException("JSON 이 아닌 응답 (HTTP ${r.status})")
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content ?: ""

    // ---------------------------------------------------------------- 로그인
    fun startDeviceLogin(): DeviceCode {
        val r = http.request("POST", "${Graph.AUTHORITY}/devicecode", formHeaders,
            form("client_id" to Graph.PUBLIC_CLIENT_ID, "scope" to Graph.SCOPE), 30_000)
        if (r.status != 200) throw OneDriveException("device-code 요청 실패 (HTTP ${r.status})")
        val j = obj(r)
        val dc = j.s("device_code")
        if (dc.isEmpty()) throw OneDriveException("device-code 응답에 코드가 없다")
        return DeviceCode(
            userCode = j.s("user_code"),
            verificationUri = j.s("verification_uri").ifEmpty { "https://microsoft.com/devicelogin" },
            message = j.s("message"),
            intervalSec = (j.s("interval").toIntOrNull() ?: 5).coerceAtLeast(1),
            expiresInSec = (j.s("expires_in").toIntOrNull() ?: 900).coerceAtMost(900),
            deviceCode = dc,
        )
    }

    /** 한 번 묻는다. 기다리기(interval)는 부르는 쪽 몫이다. 성공하면 refresh token 을 저장한다. */
    fun pollDeviceLogin(code: DeviceCode): PollResult {
        val r = http.request("POST", "${Graph.AUTHORITY}/token", formHeaders, form(
            "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            "client_id" to Graph.PUBLIC_CLIENT_ID, "device_code" to code.deviceCode,
        ), 30_000)
        val j = if (r.body.isNotEmpty()) obj(r) else JsonObject(emptyMap())
        if (r.status == 200 && j.s("refresh_token").isNotEmpty()) {
            tokens.save(j.s("refresh_token"))
            access = j.s("access_token")
            accessExp = clock() + (minOf(j.s("expires_in").toLongOrNull() ?: 3600, 3600) - 300) * 1000
            return PollResult.Done
        }
        return when (val err = j.s("error")) {
            "authorization_pending" -> PollResult.Pending
            "slow_down" -> PollResult.SlowDown
            "authorization_declined", "expired_token", "bad_verification_code" -> PollResult.Failed(err)
            else -> PollResult.Failed("HTTP ${r.status} ${err.ifEmpty { "?" }}")
        }
    }

    /** 살아 있는 access token. 필요하면 갱신하고 **회전된 refresh token 을 저장한다.** */
    @Synchronized
    fun accessToken(): String {
        val now = clock()
        if (access.isNotEmpty() && now < accessExp) return access
        val rt = tokens.load()
        if (rt.isNullOrEmpty()) throw NotConnectedException("OneDrive 로그인이 안 돼 있다")
        val r = http.request("POST", "${Graph.AUTHORITY}/token", formHeaders, form(
            "grant_type" to "refresh_token", "client_id" to Graph.PUBLIC_CLIENT_ID,
            "refresh_token" to rt, "scope" to Graph.SCOPE,
        ), 30_000)
        if (r.status != 200) {
            if (r.status == 400 || r.status == 401) {
                throw NotConnectedException("OneDrive 로그인이 만료됐다 (HTTP ${r.status}) — 다시 로그인해줘")
            }
            throw OneDriveException("토큰 갱신 실패 (HTTP ${r.status})")
        }
        val j = obj(r)
        val tok = j.s("access_token")
        if (tok.isEmpty()) throw OneDriveException("토큰 갱신 응답에 access token 이 없다")
        val newRt = j.s("refresh_token")
        if (newRt.isNotEmpty() && newRt != rt) tokens.save(newRt)
        access = tok
        accessExp = now + (minOf(j.s("expires_in").toLongOrNull() ?: 3600, 3600) - 300) * 1000
        return tok
    }

    // ---------------------------------------------------------------- 파일
    private fun auth() = mapOf("Authorization" to "Bearer ${accessToken()}")

    private fun pathUrl(path: String): String =
        "${Graph.GRAPH}/me/drive/root:/" + path.split('/').joinToString("/") { enc(it).replace("+", "%20") }

    private fun requireOurs(folder: String, name: String? = null) {
        require(folder in Graph.FOLDERS) { "우리 폴더가 아니다: $folder" }
        if (name != null) require(name.isNotEmpty() && '/' !in name && '\\' !in name) { "파일 이름이 이상하다" }
    }

    fun list(folder: String): List<DriveItem> {
        requireOurs(folder)
        val r = http.request("GET", pathUrl(folder) +
            ":/children?\$select=name,size,eTag,lastModifiedDateTime,file&\$top=500", auth(), null, 30_000)
        if (r.status == 404) return emptyList()
        if (r.status != 200) throw OneDriveException("목록 실패 (HTTP ${r.status})")
        val arr = obj(r)["value"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { it as? JsonObject }
            .filter { it["file"] != null || it["folder"] == null }
            .map { DriveItem(it.s("name"), (it["size"] as? JsonPrimitive)?.longOrNull ?: 0, it.s("eTag"), it.s("lastModifiedDateTime")) }
    }

    /** 파일 내용. 없으면 null. 내용은 Graph 가 준 **사전 인가 주소**로 받는다(Bearer 를 붙이지 않는다). */
    fun download(folder: String, name: String, timeoutMs: Int = 120_000): ByteArray? {
        requireOurs(folder, name)
        val meta = http.request("GET", pathUrl("$folder/$name"), auth(), null, 30_000)
        if (meta.status == 404) return null
        if (meta.status != 200) throw OneDriveException("파일 조회 실패 (HTTP ${meta.status})")
        val j = obj(meta)
        val dl = j.s("@microsoft.graph.downloadUrl")
        if (dl.isEmpty() || !dl.startsWith("https://")) throw OneDriveException("다운로드 주소가 없다")
        val expected = (j["size"] as? JsonPrimitive)?.longOrNull ?: -1
        val r = http.request("GET", dl, emptyMap(), null, timeoutMs)
        if (r.status != 200) throw OneDriveException("내려받기 실패 (HTTP ${r.status})")
        if (expected >= 0 && r.body.size.toLong() != expected) {
            throw OneDriveException("내려받은 크기가 다르다 (${r.body.size} ≠ $expected)")
        }
        return r.body
    }

    private fun ensureFolder(folder: String) {
        var parent = ""
        for (part in folder.split('/')) {
            val here = if (parent.isEmpty()) part else "$parent/$part"
            val r = http.request("GET", pathUrl(here) + "?\$select=id,folder", auth(), null, 30_000)
            if (r.status == 200) {
                if (obj(r)["folder"] == null) throw OneDriveException("$here 가 폴더가 아니다")
                parent = here; continue
            }
            if (r.status != 404) throw OneDriveException("폴더 확인 실패 (HTTP ${r.status})")
            val url = if (parent.isEmpty()) "${Graph.GRAPH}/me/drive/root/children" else pathUrl(parent) + ":/children"
            val body = buildJsonObject {
                put("name", part); put("folder", JsonObject(emptyMap()))
                put("@microsoft.graph.conflictBehavior", "fail")
            }.toString().toByteArray()
            val c = http.request("POST", url, auth() + ("Content-Type" to "application/json"), body, 30_000)
            if (c.status !in setOf(200, 201, 409)) throw OneDriveException("폴더 만들기 실패 (HTTP ${c.status})")
            parent = here
        }
    }

    /** 작은 파일(≤4MB) 올리기 — 발행 기록용. 같은 이름이면 덮어쓴다. 올라간 크기를 대조한다. */
    fun uploadSmall(folder: String, name: String, data: ByteArray, contentType: String = "text/plain; charset=utf-8") {
        requireOurs(folder, name)
        require(data.size <= 4 * 1024 * 1024) { "작은 파일만 올린다" }
        ensureFolder(folder)
        val r = http.request("PUT", pathUrl("$folder/$name") + ":/content?@microsoft.graph.conflictBehavior=replace",
            auth() + ("Content-Type" to contentType), data, 60_000)
        if (r.status != 200 && r.status != 201) throw OneDriveException("업로드 실패 (HTTP ${r.status})")
        val got = (obj(r)["size"] as? JsonPrimitive)?.longOrNull ?: -1
        if (got != data.size.toLong()) throw OneDriveException("올라간 크기가 다르다 ($got ≠ ${data.size})")
    }
}
