package com.naverentautopost.mobile

import com.naverentautopost.mobile.data.PublishEntry
import com.naverentautopost.mobile.data.PublishLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 발행 기록 줄 형식 — 모바일 업로더 `logLine` · PC `scripts.outbox mark` 입력과 같다. */
class PublishLogTest {
    @Test
    fun canonicalUrlMatchesThePcRule() {
        // tests/test_outbox.py test_canonical_post_url 과 같은 표.
        val cases = mapOf(
            "https://m.blog.naver.com/nea_fake/223456789012" to "https://blog.naver.com/nea_fake/223456789012",
            "https://blog.naver.com/nea_fake/223456789012?x=1" to "https://blog.naver.com/nea_fake/223456789012",
            "https://m.blog.naver.com/PostView.naver?blogId=nea_fake&logNo=223456789012" to "https://blog.naver.com/nea_fake/223456789012",
            "https://example.com/nea_fake/223456789012" to "",
            "https://blog.naver.com/nea_fake" to "",
        )
        cases.forEach { (raw, want) -> assertEquals(raw, want, PublishLog.canonicalPostUrl(raw)) }
    }

    @Test
    fun findsThePostUrlInAChromeShareText() {
        val shared = "교대역 회식 장소 추천\nhttps://m.blog.naver.com/nea_fake/223000000001"
        assertEquals("https://blog.naver.com/nea_fake/223000000001", PublishLog.postUrlFromShare(shared))
        assertEquals("", PublishLog.postUrlFromShare("https://www.naver.com/"))
        assertEquals("", PublishLog.postUrlFromShare(null))
    }

    @Test
    fun lineFormatIsWhatThePcMarkCommandReads() {
        val e = PublishEntry("t123", "https://blog.naver.com/nea_fake/223000000001", "2026-12-26", "교대역  회식\n추천")
        assertEquals("t123 https://blog.naver.com/nea_fake/223000000001 2026-12-26 교대역 회식 추천", e.line())
        assertEquals("b5 https://blog.naver.com/nea_fake/223000000002", PublishEntry("b5", "https://blog.naver.com/nea_fake/223000000002").line())
    }

    @Test
    fun parseRoundTripsAndSkipsLinesThePcWouldSkip() {
        val text = """
            # 주석
            t123 https://m.blog.naver.com/nea_fake/223000000001 2026-12-26 교대역 회식
            https://blog.naver.com/nea_fake/223000000002
            b5 https://example.com/x/223000000003
            B7 https://blog.naver.com/nea_fake/223000000004
        """.trimIndent()
        val got = PublishLog.parse(text)
        assertEquals(2, got.size)
        assertEquals(PublishEntry("t123", "https://blog.naver.com/nea_fake/223000000001", "2026-12-26", "교대역 회식"), got[0])
        assertEquals(PublishEntry("b7", "https://blog.naver.com/nea_fake/223000000004"), got[1])
        assertEquals(got, PublishLog.parse(PublishLog.render(got)))
    }

    @Test
    fun mergeKeysOnUrlAndTheNewerRefWins() {
        val remote = listOf(
            PublishEntry("t1", "https://blog.naver.com/a/223000000001"),
            PublishEntry("t2", "https://blog.naver.com/a/223000000002"),
        )
        val local = listOf(
            PublishEntry("t9", "https://blog.naver.com/a/223000000002"),
            PublishEntry("t3", "https://blog.naver.com/a/223000000003"),
        )
        val m = PublishLog.merge(remote, local)
        assertEquals(listOf("t1", "t9", "t3"), m.map { it.ref })
        assertEquals("", PublishLog.render(emptyList()))
        assertEquals(true, PublishLog.render(m).endsWith("\n"))
    }

    @Test
    fun normalizesRefs() {
        assertEquals("t12", PublishLog.normalizeRef(" T12 "))
        assertNull(PublishLog.normalizeRef("12"))
        assertNull(PublishLog.normalizeRef("t12x"))
    }
}
