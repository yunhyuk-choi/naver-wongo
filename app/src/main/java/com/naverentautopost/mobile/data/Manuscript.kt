package com.naverentautopost.mobile.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * 원고 파일(`nea-manuscript/1`) — 정본은 PC 레포의 `app/outbox.py` 다.
 *
 * 검사 기준은 `app/outbox.py validate` · 모바일 업로더 `checkManuscript` 와 같다:
 *  - schema 가 `nea-manuscript/` 로 시작
 *  - ref(`t123`·`b5`)와 kind·id 가 맞는다
 *  - scheduled 가 날짜
 *  - (선택) scheduled_time 은 없거나·null·빈 값이면 시각 없음, 있으면 24시간 `HH:MM`
 *    (`app/outbox.py parse_time` 과 같은 규칙 — 두 자리 시 00~23 : 두 자리 분 00~59)
 *  - payload.blocks 가 비어 있지 않고, 사진 블록마다 `data:image/…` 바이트가 있다
 *
 * 블록 모양의 정본은 `app/publish.py` 머리말 「문서 블록 계약」이다.
 */
class ManuscriptException(message: String) : Exception(message)

data class Run(val text: String, val bold: Boolean = false, val color: String? = null, val bg: String? = null)

sealed interface Block {
    /** 요약 인용구(style 없음 — 세로줄) 또는 가로줄 인용구(style = "line"). */
    data class Quote(val text: String, val style: String) : Block
    data class Heading(val text: String) : Block
    /** 본문 단락. `lines` 는 강조가 있을 때만 있다 — 없으면 `text`(평문)를 줄 단위로 쓴다. */
    data class Para(val text: String, val lines: List<List<Run>>?) : Block
    data class Photo(
        val dataUri: String,
        val mime: String,
        val width: Int,
        val height: Int,
        val credit: String,
        val caption: String,
        val sourceUrl: String,
        val platformLabel: String,
        val press: Boolean,
    ) : Block
    data class Source(val name: String, val url: String)
    data class Sources(val items: List<Source>, val notes: List<String>) : Block
    data class Place(
        val placeId: String,
        val name: String,
        val address: String,
        val lat: Double,
        val lng: Double,
        val tel: String,
        val bookingUrl: String,
    ) : Block
    data class Link(val url: String, val title: String, val summary: String, val thumbnail: String, val domain: String) : Block
    /** 이 앱이 모르는 블록 — 버리지 않고 자리만 표시한다(PC 가 새 블록을 늘려도 미리보기가 죽지 않게). */
    data class Unknown(val type: String) : Block
}

data class Manuscript(
    val schema: String,
    val kind: String,
    val id: Int,
    val ref: String,
    val scheduled: LocalDate,
    /** 발행 예정 시각 — 원고에 없으면 null(날짜만 있는 예전 원고). */
    val scheduledTime: LocalTime?,
    val title: String,
    val exportedAt: String,
    val uploaderVersion: String,
    val blocks: List<Block>,
    val hashtags: List<String>,
) {
    val photoCount: Int get() = blocks.count { it is Block.Photo }
}

object Manuscripts {
    const val SCHEMA_PREFIX = "nea-manuscript/"
    private val json = Json { ignoreUnknownKeys = true }
    private val REF = Regex("([tb])(\\d+)")
    private val TIME = Regex("([01]\\d|2[0-3]):([0-5]\\d)")

    /** 예정 시각 `HH:MM` -> LocalTime. 비면 null. 모양이 틀리면 예외(PC `parse_time` 과 같은 규칙). */
    fun parseTime(raw: String?): LocalTime? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        val m = TIME.matchEntire(s)
            ?: throw ManuscriptException("예정 시각 모양이 아니다: '$raw' (예: 13:00 — 24시간 HH:MM)")
        return LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt())
    }

    /** `t123` -> ("topic", 123). 모양이 틀리면 예외. */
    fun parseRef(ref: String): Pair<String, Int> {
        val m = REF.matchEntire(ref.trim().lowercase())
            ?: throw ManuscriptException("원고 번호 모양이 아니다: '$ref' (예: t123 · b5)")
        val kind = if (m.groupValues[1] == "t") "topic" else "bundle"
        return kind to m.groupValues[2].toInt()
    }

    fun parse(raw: ByteArray): Manuscript {
        var text = String(raw, Charsets.UTF_8)
        if (text.startsWith("﻿")) text = text.substring(1)
        val el = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw ManuscriptException("JSON 이 아니다 — 파일이 덜 내려받아졌을 수 있다")
        }
        return fromJson(el)
    }

    fun fromJson(el: JsonElement): Manuscript {
        val doc = el as? JsonObject ?: throw ManuscriptException("원고가 JSON 객체가 아니다")
        val schema = doc.str("schema")
        if (!schema.startsWith(SCHEMA_PREFIX)) throw ManuscriptException("원고 형식이 아니다 (schema='$schema')")
        val ref = doc.str("ref")
        val (kind, id) = parseRef(ref)
        if (doc.str("kind") != kind || doc.int("id") != id) {
            throw ManuscriptException("원고 번호(ref)와 kind·id 가 어긋난다")
        }
        val scheduled = try {
            LocalDate.parse(doc.str("scheduled").trim())
        } catch (e: Exception) {
            throw ManuscriptException("예정일 모양이 아니다: '${doc.str("scheduled")}'")
        }
        val rawTime = doc["scheduled_time"]
        if (rawTime != null && rawTime !is JsonPrimitive) throw ManuscriptException("예정 시각 모양이 아니다: '$rawTime'")
        val scheduledTime = parseTime(rawTime?.strOrNull())
        val payload = doc["payload"] as? JsonObject ?: throw ManuscriptException("원고에 본문 블록이 없다")
        val rawBlocks = payload["blocks"] as? JsonArray
        if (rawBlocks == null || rawBlocks.isEmpty()) throw ManuscriptException("원고에 본문 블록이 없다")
        val bad = rawBlocks.withIndex().filter { (_, b) ->
            b is JsonObject && b.str("type") == "photo" && !b.str("data_uri").startsWith("data:image/")
        }
        if (bad.isNotEmpty()) {
            throw ManuscriptException(bad.joinToString(" · ") { "사진 블록 #${it.index} 에 바이트가 없다" })
        }
        val title = payload.str("title").ifEmpty { doc.str("title") }
        return Manuscript(
            schema = schema,
            kind = kind,
            id = id,
            ref = "${ref.trim().lowercase()}",
            scheduled = scheduled,
            scheduledTime = scheduledTime,
            title = title,
            exportedAt = doc.str("exported_at"),
            uploaderVersion = doc.str("uploader_version"),
            blocks = rawBlocks.mapNotNull { (it as? JsonObject)?.let(::block) },
            hashtags = (payload["hashtags"] as? JsonArray)?.mapNotNull { it.strOrNull()?.trim()?.takeIf(String::isNotEmpty) }
                ?: emptyList(),
        )
    }

    private fun block(b: JsonObject): Block = when (val type = b.str("type")) {
        "quote" -> Block.Quote(b.str("text"), b.str("style"))
        "heading" -> Block.Heading(b.str("text"))
        "para" -> Block.Para(b.str("text"), (b["lines"] as? JsonArray)?.let(::lines))
        "photo" -> Block.Photo(
            dataUri = b.str("data_uri"),
            mime = b.str("mime").ifEmpty { "image/jpeg" },
            width = b.int("width"),
            height = b.int("height"),
            credit = b.str("credit"),
            caption = b.str("caption"),
            sourceUrl = b.str("source_url"),
            platformLabel = b.str("platform_label"),
            press = (b["press"] as? JsonPrimitive)?.booleanOrNull ?: false,
        )
        "sources" -> Block.Sources(
            items = (b["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }
                ?.map { Block.Source(it.str("name"), it.str("url")) } ?: emptyList(),
            notes = (b["notes"] as? JsonArray)?.mapNotNull { it.strOrNull() } ?: emptyList(),
        )
        "place" -> Block.Place(
            placeId = b.str("placeId"),
            name = b.str("name"),
            address = b.str("address"),
            lat = (b["lat"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            lng = (b["lng"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            tel = b.str("tel"),
            bookingUrl = b.str("bookingUrl"),
        )
        "link" -> Block.Link(b.str("url"), b.str("title"), b.str("summary"), b.str("thumbnail"), b.str("domain"))
        else -> Block.Unknown(type)
    }

    private fun lines(arr: JsonArray): List<List<Run>> = arr.map { line ->
        (line as? JsonArray)?.mapNotNull { r ->
            val o = r as? JsonObject ?: return@mapNotNull null
            Run(
                text = o.str("t"),
                bold = (o["bold"] as? JsonPrimitive)?.booleanOrNull ?: false,
                color = o.str("color").ifEmpty { null },
                bg = o.str("bg").ifEmpty { null },
            )
        } ?: emptyList()
    }

    private fun JsonElement.strOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonObject.str(key: String): String = this[key]?.strOrNull() ?: ""

    private fun JsonObject.int(key: String): Int {
        val p = this[key] as? JsonPrimitive ?: return 0
        return p.intOrNull ?: p.content.toDoubleOrNull()?.toInt() ?: 0
    }
}

/**
 * 파일 이름 (`app/outbox.py filename_for`) -> 목록용 정보. 두 모양을 다 읽는다:
 *  - `2026-12-15_1300_t123_제목요약.json` — 예정 시각 있음
 *  - `2026-12-15_t123_제목요약.json`      — 시각 없음(예전 모양)
 * 내려받기 전에도 목록을 예정일·시각순으로 세울 수 있게 이름만으로 읽는다.
 */
data class ManuscriptName(val scheduled: LocalDate, val ref: String, val slug: String, val time: LocalTime? = null) {
    companion object {
        private val NAME = Regex("^(\\d{4}-\\d{2}-\\d{2})(?:_(\\d{2})(\\d{2}))?_([tb]\\d+)_(.*)\\.json$", RegexOption.IGNORE_CASE)

        fun parse(name: String): ManuscriptName? {
            val m = NAME.matchEntire(name) ?: return null
            val d = try { LocalDate.parse(m.groupValues[1]) } catch (e: Exception) { return null }
            val t = if (m.groupValues[2].isEmpty()) null else {
                val h = m.groupValues[2].toInt()
                val mi = m.groupValues[3].toInt()
                if (h > 23 || mi > 59) return null
                LocalTime.of(h, mi)
            }
            return ManuscriptName(d, m.groupValues[4].lowercase(), m.groupValues[5], t)
        }
    }
}

/** 목록·미리보기의 예정 표시 — 「12/15 (화) 13:00」, 시각이 없으면 「12/15 (화)」. */
object Schedule {
    fun label(date: LocalDate, time: LocalTime?): String {
        val dow = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.KOREAN)
        val day = "%d/%d (%s)".format(date.monthValue, date.dayOfMonth, dow)
        return if (time == null) day else "%s %02d:%02d".format(day, time.hour, time.minute)
    }

    /** 날짜+시각 정렬 키 — 같은 날이면 시각 없는 원고가 앞에 선다. */
    fun sortKey(date: LocalDate, time: LocalTime?): Long =
        date.toEpochDay() * 2000 + (time?.let { 1 + it.hour * 60 + it.minute } ?: 0)
}
