package com.naverentautopost.mobile.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/** 목록 한 줄 — 원격 목록(마지막으로 본 것)과 로컬 캐시를 합친 것. */
data class OutboxEntry(
    val name: String,
    val scheduled: LocalDate,
    val time: LocalTime?,       // 파일 이름의 예정 시각 — 없으면 null(날짜만 있는 예전 원고)
    val ref: String,
    val title: String,          // 내려받았으면 원고의 제목, 아니면 파일 이름의 제목 요약
    val remoteSize: Long,       // 0 = 원격에 없음(오프라인 캐시만)
    val cached: Boolean,
    val stale: Boolean,         // 캐시가 원격과 크기가 다르다 — 다시 받아야 한다
    val photos: Int,
    val published: PublishEntry?,
) {
    /** 「12/15 (화) 13:00」 · 시각 없으면 「12/15 (화)」. */
    val scheduleLabel: String get() = Schedule.label(scheduled, time)
    val sortKey: Long get() = Schedule.sortKey(scheduled, time)
}

class Repo(private val context: Context) {
    val tokens = TokenStore(context)
    val drive = OneDriveClient(tokens)
    private val json = Json { ignoreUnknownKeys = true }
    private val dir = File(context.filesDir, "outbox").apply { mkdirs() }
    private val indexFile = File(context.filesDir, "outbox-index.json")
    private val metaFile = File(context.filesDir, "outbox-meta.json")
    private val logFile = File(context.filesDir, PublishLog.FILE_NAME)
    private val prefs = context.getSharedPreferences("nea_app", Context.MODE_PRIVATE)

    // ------------------------------------------------------------- 설정
    var writeUrl: String
        get() = prefs.getString("write_url", null) ?: DEFAULT_WRITE_URL
        set(v) = prefs.edit().putString("write_url", v.trim().ifEmpty { DEFAULT_WRITE_URL }).apply()

    /** 마지막으로 네이버로 넘긴 원고 — 공유로 주소를 받을 때 번호를 미리 채운다(업로더의 PENDING 과 같은 생각). */
    var pendingRef: String?
        get() = prefs.getString("pending_ref", null)
        set(v) = prefs.edit().putString("pending_ref", v).apply()

    var logNeedsSync: Boolean
        get() = prefs.getBoolean("log_dirty", false)
        set(v) = prefs.edit().putBoolean("log_dirty", v).apply()

    var lastRefreshed: String?
        get() = prefs.getString("last_refreshed", null)
        set(v) = prefs.edit().putString("last_refreshed", v).apply()

    // ------------------------------------------------------------- 목록
    private fun readIndex(): List<DriveItem> = try {
        (json.parseToJsonElement(indexFile.readText()) as JsonArray).map {
            val o = it as JsonObject
            DriveItem(o.s("name"), (o["size"] as? JsonPrimitive)?.longOrNull ?: 0, o.s("eTag"), o.s("lastModified"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeIndex(items: List<DriveItem>) {
        val arr = buildJsonArray {
            items.forEach { i ->
                add(buildJsonObject { put("name", i.name); put("size", i.size); put("eTag", i.eTag); put("lastModified", i.lastModified) })
            }
        }
        atomicWrite(indexFile, arr.toString().toByteArray())
    }

    private fun readMeta(): MutableMap<String, Pair<String, Int>> = try {
        val o = json.parseToJsonElement(metaFile.readText()) as JsonObject
        o.mapValues { (_, v) ->
            val m = v as JsonObject
            m.s("title") to (m.s("photos").toIntOrNull() ?: 0)
        }.toMutableMap()
    } catch (e: Exception) {
        mutableMapOf()
    }

    private fun writeMeta(meta: Map<String, Pair<String, Int>>) {
        val o = buildJsonObject {
            meta.forEach { (k, v) -> put(k, buildJsonObject { put("title", v.first); put("photos", v.second.toString()) }) }
        }
        atomicWrite(metaFile, o.toString().toByteArray())
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content ?: ""

    fun entries(): List<OutboxEntry> {
        val remote = readIndex().associateBy { it.name }
        val local = dir.listFiles()?.filter { it.name.endsWith(".json") }?.associateBy { it.name } ?: emptyMap()
        val meta = readMeta()
        val log = publishLog().associateBy { it.ref }
        return (remote.keys + local.keys).mapNotNull { name ->
            val n = ManuscriptName.parse(name) ?: return@mapNotNull null
            val r = remote[name]
            val f = local[name]
            val m = meta[name]
            OutboxEntry(
                name = name,
                scheduled = n.scheduled,
                time = n.time,
                ref = n.ref,
                title = m?.first?.takeIf { it.isNotEmpty() } ?: n.slug.replace('-', ' '),
                remoteSize = r?.size ?: 0,
                cached = f != null,
                stale = f != null && r != null && f.length() != r.size,
                photos = m?.second ?: 0,
                published = log[n.ref],
            )
        }.sortedWith(compareBy<OutboxEntry> { it.sortKey }.thenBy { it.ref })
    }

    /** OneDrive 목록을 다시 보고, 원격에서 사라진(다시 내보내져 이름이 바뀐) 캐시는 지운다. 발행 기록도 맞춘다. */
    fun refresh() {
        val items = drive.list(Graph.OUTBOX).filter { ManuscriptName.parse(it.name) != null }
        writeIndex(items)
        val names = items.map { it.name }.toSet()
        dir.listFiles()?.forEach { if (it.name !in names) it.delete() }
        val meta = readMeta()
        if (meta.keys.retainAll(names)) writeMeta(meta)
        syncPublished()
        lastRefreshed = java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' ')
    }

    fun download(name: String) {
        val bytes = drive.download(Graph.OUTBOX, name) ?: throw OneDriveException("OneDrive 에 그 파일이 없다 — 목록을 새로 고쳐줘")
        val m = Manuscripts.parse(bytes)     // 받은 것이 온전한 원고인지 — 저장 전에 본다
        atomicWrite(File(dir, name), bytes)
        val meta = readMeta()
        meta[name] = m.title to m.photoCount
        writeMeta(meta)
    }

    fun localBytes(name: String): ByteArray? = File(dir, name).takeIf { it.isFile }?.readBytes()

    fun load(name: String): Manuscript {
        val b = localBytes(name) ?: throw ManuscriptException("아직 내려받지 않은 원고다")
        return Manuscripts.parse(b)
    }

    // ------------------------------------------------------------- 발행 기록
    fun publishLog(): List<PublishEntry> =
        if (logFile.isFile) PublishLog.parse(logFile.readText(Charsets.UTF_8)) else emptyList()

    /** 기록을 로컬에 먼저 남기고(오프라인이어도 잃지 않게) OneDrive 에 맞춘다. 맞추기 실패는 예외로 알린다. */
    fun record(entry: PublishEntry) {
        val merged = PublishLog.merge(publishLog(), listOf(entry))
        atomicWrite(logFile, PublishLog.render(merged).toByteArray(Charsets.UTF_8))
        logNeedsSync = true
        if (pendingRef == entry.ref) pendingRef = null
        syncPublished()
    }

    /** 원격 `published.txt` 와 로컬을 합쳐 양쪽을 같게 한다. 로그인 안 돼 있으면 아무것도 안 한다. */
    fun syncPublished() {
        if (!drive.connected()) return
        val remoteText = drive.download(Graph.OUTBOX, PublishLog.FILE_NAME)?.toString(Charsets.UTF_8) ?: ""
        val merged = PublishLog.merge(PublishLog.parse(remoteText), publishLog())
        val rendered = PublishLog.render(merged)
        if (rendered != remoteText) {
            drive.uploadSmall(Graph.OUTBOX, PublishLog.FILE_NAME, rendered.toByteArray(Charsets.UTF_8))
        }
        atomicWrite(logFile, rendered.toByteArray(Charsets.UTF_8))
        logNeedsSync = false
    }

    // ------------------------------------------------------------- 네이버로 넘기기
    /**
     * 원고 파일을 폰 「다운로드」 폴더에 같은 이름으로 저장한다 — Chrome 북마클릿의 파일 선택기에서
     * 「다운로드」로 바로 고를 수 있게. 같은 이름의 예전 사본(이 앱이 만든 것)은 지우고 쓴다.
     */
    fun saveToDownloads(name: String): String {
        val bytes = localBytes(name) ?: throw ManuscriptException("아직 내려받지 않은 원고다")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            resolver.delete(coll, "${MediaStore.Downloads.DISPLAY_NAME}=?", arrayOf(name))
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(coll, values) ?: throw IllegalStateException("다운로드 폴더에 파일을 못 만들었다")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IllegalStateException("파일을 못 열었다")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
            val f = File(d, name)
            f.writeBytes(bytes)
            MediaScannerConnection.scanFile(context, arrayOf(f.absolutePath), arrayOf("application/json"), null)
        }
        return name
    }

    // ------------------------------------------------------------- 업데이트 (GitHub Releases — Releases.kt)
    private val releases = Releases()

    /** 최신 릴리스의 버전. 릴리스가 아직 없으면 null. OneDrive 로그인과 무관하다. */
    fun checkUpdate(): AppVersion? = releases.latest()

    /** 새 APK 를 받아 크기·sha256 을 대조하고 캐시에 둔다. 어긋나면 설치하지 않는다. */
    fun downloadApk(v: AppVersion): File {
        val bytes = releases.downloadApk(v)
        val d = File(context.cacheDir, "apk").apply { mkdirs() }
        d.listFiles()?.forEach { it.delete() }
        val f = File(d, "update.apk")
        f.writeBytes(bytes)
        return f
    }

    fun logout() {
        drive.logout()
    }

    private fun atomicWrite(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IllegalStateException("파일을 못 썼다: ${f.name}")
        }
    }

    companion object {
        const val DEFAULT_WRITE_URL = "https://m.blog.naver.com/PostWriteForm.naver"
    }
}
