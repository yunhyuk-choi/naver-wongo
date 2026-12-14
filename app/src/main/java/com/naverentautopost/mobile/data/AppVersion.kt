package com.naverentautopost.mobile.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest

/**
 * GitHub Release 에 APK 와 함께 올리는 `version.json` — `gradlew releaseAssets` 가 만든다.
 *
 *     {"versionCode": 2, "versionName": "1.0.1", "apk": "naver-wongo-1.0.1.apk",
 *      "size": 1234567, "sha256": "…"}
 *
 * 새 버전 판정은 **versionCode 만** 본다(안드로이드가 설치를 허락하는 기준과 같다).
 * [downloadUrl] 은 version.json 에 없다 — 같은 릴리스의 APK 자산 주소를 [Releases] 가 채운다.
 */
data class AppVersion(
    val versionCode: Int,
    val versionName: String,
    val apk: String,
    val size: Long,
    val sha256: String,
    val downloadUrl: String = "",
) {
    fun isNewerThan(installedCode: Int): Boolean = versionCode > installedCode

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val SAFE_NAME = Regex("^[A-Za-z0-9._-]+\\.apk$")
        private val HEX64 = Regex("^[0-9a-f]{64}$")

        fun parse(text: String): AppVersion {
            val o = try {
                json.parseToJsonElement(text) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: throw IllegalArgumentException("version.json 이 JSON 객체가 아니다")
            fun s(k: String) = (o[k] as? JsonPrimitive)?.content ?: ""
            val code = s("versionCode").toIntOrNull() ?: throw IllegalArgumentException("versionCode 가 없다")
            val apk = s("apk")
            // 릴리스 자산 이름만 받는다(경로·이상한 이름 거부).
            require(SAFE_NAME.matches(apk)) { "apk 이름이 이상하다" }
            val sha = s("sha256").lowercase()
            require(HEX64.matches(sha)) { "sha256 이 없다" }
            val size = (o["size"] as? JsonPrimitive)?.longOrNull ?: 0L
            require(size > 0) { "size 가 없다" }
            return AppVersion(code, s("versionName"), apk, size, sha)
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
