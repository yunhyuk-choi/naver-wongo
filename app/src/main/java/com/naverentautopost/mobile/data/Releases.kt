package com.naverentautopost.mobile.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 앱 업데이트 — 공개 GitHub 레포의 **최신 릴리스**를 본다. 인증·토큰 없음(공개 API, IP 당 시간 60회).
 *
 * ## 릴리스 규약 (README 「새 버전 내기」)
 * - 태그 `v<versionName>` (예: `v1.0.1`). 초안·프리릴리스는 `releases/latest` 에 안 잡힌다.
 * - 자산 두 개: `naver-wongo-<versionName>.apk`(서명된 APK) + `version.json`([AppVersion] 모양).
 *   둘 다 `gradlew releaseAssets` 가 `app/build/release-assets/` 에 만든다.
 *
 * ## 대조 (하나라도 어긋나면 설치하지 않는다)
 * 1. 태그 == `v` + version.json 의 versionName
 * 2. version.json 의 `apk` 이름의 자산이 같은 릴리스에 있고, 그 자산 크기 == version.json 의 size
 * 3. GitHub 가 자산에 `digest`(`sha256:…`)를 주면 그것도 version.json 의 sha256 과 같아야 한다
 * 4. 내려받은 바이트의 크기·sha256 == version.json
 *
 * 자산 내려받기는 GitHub 가 다른 호스트(githubusercontent)로 리디렉트한다. 인증 헤더가 없으므로
 * 리디렉트를 따라가도 샐 것이 없다 — 다만 https 만, 최대 [MAX_REDIRECTS] 번.
 */
class Releases(
    private val http: Http = UrlConnectionHttp,
    private val latestUrl: String = LATEST_URL,
) {
    companion object {
        const val REPO = "yunhyuk-choi/naver-wongo"
        const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
        const val RELEASES_PAGE = "https://github.com/$REPO/releases"
        const val VERSION_ASSET = "version.json"
        const val MAX_REDIRECTS = 5
        private val API_HEADERS = mapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to "naver-wongo-android",
        )
        private val DOWNLOAD_HEADERS = mapOf(
            "Accept" to "application/octet-stream",
            "User-Agent" to "naver-wongo-android",
        )
    }

    class UpdateException(message: String) : Exception(message)

    private data class Asset(val name: String, val size: Long, val url: String, val digest: String)

    private val json = Json { ignoreUnknownKeys = true }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content ?: ""

    /** 최신 릴리스의 버전. 릴리스가 아직 없으면 null. */
    fun latest(): AppVersion? {
        val r = http.request("GET", latestUrl, API_HEADERS, null, 30_000)
        if (r.status == 404) return null
        if (r.status == 403 || r.status == 429) throw UpdateException("GitHub 요청 한도에 걸렸다 — 잠시 뒤 다시 (HTTP ${r.status})")
        if (r.status != 200) throw UpdateException("릴리스 조회 실패 (HTTP ${r.status})")
        val rel = try {
            json.parseToJsonElement(r.text()) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: throw UpdateException("릴리스 응답이 JSON 이 아니다")
        val assets = (rel["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            Asset(it.s("name"), (it["size"] as? JsonPrimitive)?.longOrNull ?: -1,
                it.s("browser_download_url"), it.s("digest"))
        }.associateBy { it.name }

        val va = assets[VERSION_ASSET] ?: throw UpdateException("최신 릴리스에 $VERSION_ASSET 자산이 없다")
        val v = try {
            AppVersion.parse(get(va.url, 30_000).toString(Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            throw UpdateException("version.json 을 못 읽었다 — ${e.message}")
        }
        val tag = rel.s("tag_name")
        if (tag != "v${v.versionName}") throw UpdateException("릴리스 태그($tag)와 version.json 버전(${v.versionName})이 다르다")
        val apk = assets[v.apk] ?: throw UpdateException("릴리스에 ${v.apk} 자산이 없다")
        if (apk.size != v.size) throw UpdateException("APK 자산 크기가 version.json 과 다르다")
        val d = apk.digest.lowercase()
        if (d.startsWith("sha256:") && d.removePrefix("sha256:") != v.sha256) {
            throw UpdateException("APK 자산 sha256 이 version.json 과 다르다")
        }
        if (!apk.url.startsWith("https://")) throw UpdateException("APK 내려받기 주소가 없다")
        return v.copy(downloadUrl = apk.url)
    }

    /** APK 바이트 — 크기·sha256 을 version.json 과 대조한다. */
    fun downloadApk(v: AppVersion): ByteArray {
        if (!v.downloadUrl.startsWith("https://")) throw UpdateException("APK 내려받기 주소가 없다")
        val bytes = get(v.downloadUrl, 300_000)
        if (bytes.size.toLong() != v.size) throw UpdateException("APK 크기가 version.json 과 다르다")
        if (AppVersion.sha256Hex(bytes) != v.sha256) throw UpdateException("APK sha256 이 version.json 과 다르다 — 설치하지 않는다")
        return bytes
    }

    /** GET — https 리디렉트만 따라간다(인증 헤더 없음). */
    private fun get(start: String, timeoutMs: Int): ByteArray {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (!url.startsWith("https://")) throw UpdateException("https 가 아닌 주소로 가지 않는다")
            val r = http.request("GET", url, DOWNLOAD_HEADERS, null, timeoutMs)
            when (r.status) {
                200 -> return r.body
                301, 302, 303, 307, 308 -> {
                    val loc = r.headers.entries.firstOrNull { it.key.equals("Location", ignoreCase = true) }?.value
                        ?: throw UpdateException("리디렉트에 Location 이 없다")
                    url = loc
                }
                else -> throw UpdateException("내려받기 실패 (HTTP ${r.status})")
            }
        }
        throw UpdateException("리디렉트가 너무 많다")
    }
}
