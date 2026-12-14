package com.naverentautopost.mobile.data

import java.net.URI
import java.net.URLDecoder

/**
 * 발행 기록 — 원고 번호 + 네이버 글 주소.
 *
 * 줄 형식은 모바일 업로더 `logLine` · PC `python -m scripts.outbox mark` 입력과 **같다**:
 *     t123 https://blog.naver.com/<ID>/<글번호> 2026-12-26 제목
 * 앞 둘(번호·주소)이 필수고 예정일·제목은 사람이 읽으라고 붙인다.
 * OneDrive `naver-ent-autopost/outbox/published.txt` 가 이 줄들의 모음이다.
 */
data class PublishEntry(val ref: String, val url: String, val scheduled: String = "", val title: String = "") {
    fun line(): String = buildString {
        append(ref).append(' ').append(url)
        if (scheduled.isNotBlank()) append(' ').append(scheduled.trim())
        if (title.isNotBlank()) append(' ').append(title.replace(Regex("\\s+"), " ").trim())
    }
}

object PublishLog {
    const val FILE_NAME = "published.txt"
    private val REF_TOKEN = Regex("(?<![A-Za-z0-9])([tTbB])(\\d+)(?![A-Za-z0-9])")
    private val URL_TOKEN = Regex("https?://[^\\s<>\"']+")
    private val BLOG_ID = Regex("[A-Za-z0-9_-]+")
    private val LOG_NO = Regex("\\d{6,}")
    private val PATH_POST = Regex("^/([A-Za-z0-9_-]+)/(\\d{6,})(?:/|$)")

    /**
     * 네이버 블로그 글 주소 -> `https://blog.naver.com/{ID}/{글번호}`. 글 주소가 아니면 "".
     * PC `app/outbox.py canonical_post_url` · 모바일 업로더 `postUrlOf` 와 같은 규칙.
     */
    fun canonicalPostUrl(url: String): String {
        val u = try { URI(url.trim()) } catch (e: Exception) { return "" }
        val host = (u.host ?: "").lowercase()
        if (!(host == "blog.naver.com" || host.endsWith(".blog.naver.com"))) return ""
        val q = query(u.rawQuery)
        var bid = q["blogId"] ?: ""
        var no = q["logNo"] ?: ""
        if (bid.isEmpty() || no.isEmpty()) {
            val m = PATH_POST.find(u.rawPath ?: "")
            if (m != null) {
                bid = m.groupValues[1]; no = m.groupValues[2]
            }
        }
        if (bid.isEmpty() || !BLOG_ID.matches(bid) || !LOG_NO.matches(no)) return ""
        return "https://blog.naver.com/$bid/$no"
    }

    private fun query(raw: String?): Map<String, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            val k = pair.substringBefore('=')
            val v = pair.substringAfter('=', "")
            val key = try { URLDecoder.decode(k, "UTF-8") } catch (e: Exception) { k }
            if (key !in out) out[key] = try { URLDecoder.decode(v, "UTF-8") } catch (e: Exception) { v }
        }
        return out
    }

    /** Chrome 「공유」 문구(제목 + 줄바꿈 + 주소 등)에서 네이버 글 주소를 찾는다. 없으면 "". */
    fun postUrlFromShare(text: String?): String {
        if (text.isNullOrBlank()) return ""
        for (m in URL_TOKEN.findAll(text)) {
            val c = canonicalPostUrl(m.value.trimEnd('.', ',', ')', ']'))
            if (c.isNotEmpty()) return c
        }
        return ""
    }

    fun normalizeRef(ref: String): String? {
        val r = ref.trim().lowercase()
        return if (Regex("[tb]\\d+").matches(r)) r else null
    }

    /**
     * `published.txt` 내용 -> 항목들. PC `parse_published` 와 같은 판정으로
     * **번호와 글 주소가 둘 다 있는 줄만** 받는다(나머지는 버린다 — PC 도 건드리지 않는 줄이다).
     */
    fun parse(text: String): List<PublishEntry> {
        val out = ArrayList<PublishEntry>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val urlM = URL_TOKEN.find(line) ?: continue
            val rest = URL_TOKEN.replace(line, " ")
            val refM = REF_TOKEN.find(rest) ?: continue
            val url = canonicalPostUrl(urlM.value)
            if (url.isEmpty()) continue
            val ref = (refM.groupValues[1] + refM.groupValues[2]).lowercase()
            // 사람이 읽는 꼬리(예정일 · 제목)는 주소 뒤에서 그대로 보존한다.
            val tail = line.substring(urlM.range.last + 1).trim()
            val date = Regex("^(\\d{4}-\\d{2}-\\d{2})\\s*").find(tail)
            val scheduled = date?.groupValues?.get(1) ?: ""
            val title = if (date != null) tail.substring(date.range.last + 1).trim() else tail
            out.add(PublishEntry(ref, url, scheduled, title))
        }
        return out
    }

    /**
     * 두 기록을 합친다 — **주소가 키**다(모바일 업로더 `addLog` 와 같다: 같은 주소는 한 줄).
     * 순서: base 의 순서를 지키고, extra 에만 있는 것을 뒤에 붙인다. 같은 주소면 extra 가 이긴다
     * (사람이 방금 고친 번호가 최신이다).
     */
    fun merge(base: List<PublishEntry>, extra: List<PublishEntry>): List<PublishEntry> {
        val byUrl = LinkedHashMap<String, PublishEntry>()
        for (e in base) byUrl[e.url] = e
        for (e in extra) byUrl[e.url] = e
        return byUrl.values.toList()
    }

    fun render(entries: List<PublishEntry>): String =
        if (entries.isEmpty()) "" else entries.joinToString("\n", postfix = "\n") { it.line() }
}
