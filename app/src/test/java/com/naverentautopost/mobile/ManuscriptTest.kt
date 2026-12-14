package com.naverentautopost.mobile

import com.naverentautopost.mobile.data.Block
import com.naverentautopost.mobile.data.ManuscriptException
import com.naverentautopost.mobile.data.ManuscriptName
import com.naverentautopost.mobile.data.Manuscripts
import com.naverentautopost.mobile.data.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/** 원고 파싱 — 정본 `app/outbox.py validate` 와 같은 기준. */
class ManuscriptTest {
    private fun res(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream(name)!!.use { it.readBytes() }

    @Test
    fun parsesManuscriptExportedByThePcApp() {
        // PC `outbox.build` 가 테스트베드 시드로 만든 진짜 원고(사진 바이트 포함).
        val m = Manuscripts.parse(res("manuscript-testbed.json"))
        assertEquals("t1", m.ref)
        assertEquals("topic", m.kind)
        assertEquals(LocalDate.of(2026, 12, 26), m.scheduled)
        assertNull(m.scheduledTime)   // 시각 없는 예전 원고도 그대로 읽힌다
        assertTrue(m.title.isNotBlank())
        assertEquals(2, m.photoCount)
        assertTrue(m.blocks.first() is Block.Quote)
        assertTrue(m.blocks.last() is Block.Sources)
        assertTrue(m.blocks.filterIsInstance<Block.Photo>().all { it.dataUri.startsWith("data:image/") })
        assertTrue(m.hashtags.isNotEmpty())
    }

    private val rich = """
        {"schema":"nea-manuscript/1","kind":"bundle","id":5,"ref":"b5","scheduled":"2026-12-28",
         "title":"겉제목","exported_at":"x","uploader_version":"1.0.0",
         "payload":{"title":"교대역 회식 추천","hashtags":["회식","#교대역"," "],
          "blocks":[
           {"type":"quote","text":"요약"},
           {"type":"heading","text":"소제목"},
           {"type":"para","text":"첫 줄\n둘째 줄","lines":[[{"t":"첫 ","bold":true},{"t":"줄","color":"#e64980"}],[{"t":"둘째 줄","bg":"#ffec99"}]]},
           {"type":"photo","media_id":1,"data_uri":"data:image/png;base64,iVBORw0KGgo=","mime":"image/png","width":10,"height":5,"credit":"출처: A","caption":"캡션","source_url":"","platform":"","platform_label":"인스타","press":true},
           {"type":"place","placeId":"123","name":"가게","address":"서울","lat":37.5,"lng":127.0,"tel":"02","bookingUrl":""},
           {"type":"quote","text":"잠깐!","style":"line"},
           {"type":"link","url":"https://blog.naver.com/x/1","title":"꿀팁","summary":"요약","thumbnail":"","domain":"blog.naver.com"},
           {"type":"sources","items":[{"name":"매체","url":"https://e.x"}],"notes":["고지"]},
           {"type":"future_widget"}
          ]}}
    """.trimIndent()

    @Test
    fun parsesEveryBlockKindOfTheContract() {
        val m = Manuscripts.parse(rich.toByteArray())
        assertEquals("b5", m.ref)
        assertEquals("교대역 회식 추천", m.title)   // payload.title 이 이긴다
        assertEquals(listOf("회식", "#교대역"), m.hashtags)
        val para = m.blocks[2] as Block.Para
        val lines = para.lines!!
        assertEquals(2, lines.size)
        assertTrue(lines[0][0].bold)
        assertEquals("#e64980", lines[0][1].color)
        assertEquals("#ffec99", lines[1][0].bg)
        val photo = m.blocks[3] as Block.Photo
        assertTrue(photo.press)
        assertEquals("캡션", photo.caption)
        val place = m.blocks[4] as Block.Place
        assertEquals(37.5, place.lat, 1e-9)
        assertEquals("line", (m.blocks[5] as Block.Quote).style)
        assertEquals("", (m.blocks[0] as Block.Quote).style)
        assertEquals("꿀팁", (m.blocks[6] as Block.Link).title)
        assertEquals(listOf("고지"), (m.blocks[7] as Block.Sources).notes)
        assertEquals("future_widget", (m.blocks[8] as Block.Unknown).type)   // 모르는 블록도 죽지 않는다
    }

    private fun refuses(json: String, why: String) {
        try {
            Manuscripts.parse(json.toByteArray())
            fail("받으면 안 된다: $why")
        } catch (e: ManuscriptException) {
            assertTrue("${e.message} ∌ $why", e.message!!.contains(why))
        }
    }

    @Test
    fun refusesMalformedManuscriptsLikeThePcValidator() {
        refuses("not json", "JSON 이 아니다")
        refuses("[]", "JSON 객체가 아니다")
        refuses(rich.replace("nea-manuscript/1", "other/1"), "원고 형식이 아니다")
        refuses(rich.replace("\"ref\":\"b5\"", "\"ref\":\"x5\""), "원고 번호 모양")
        refuses(rich.replace("\"id\":5", "\"id\":6"), "어긋난다")
        refuses(rich.replace("2026-12-28", "12/28"), "예정일")
        refuses(rich.replace("data:image/png;base64,iVBORw0KGgo=", "https://cdn/x.png"), "바이트가 없다")
        refuses("""{"schema":"nea-manuscript/1","kind":"topic","id":1,"ref":"t1","scheduled":"2026-12-26","payload":{"blocks":[]}}""",
            "본문 블록이 없다")
    }

    @Test
    fun acceptsUtf8Bom() {
        val m = Manuscripts.parse(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + rich.toByteArray())
        assertEquals("b5", m.ref)
    }

    @Test
    fun readsListInfoFromTheFileName() {
        // `app/outbox.py filename_for` 모양.
        val n = ManuscriptName.parse("2026-12-26_t10076_교대역-회식-추천.json")!!
        assertEquals(LocalDate.of(2026, 12, 26), n.scheduled)
        assertEquals("t10076", n.ref)
        assertEquals("교대역-회식-추천", n.slug)
        assertNull(ManuscriptName.parse("published.txt"))
        assertNull(ManuscriptName.parse("2026-13-40_t1_x.json"))
        assertNull(ManuscriptName.parse("notes.json"))
    }

    // ---------------------------------------------------------- 발행 예정 시각 (PC `parse_time` 과 같은 규칙)
    private fun withTime(v: String) = rich.replace("\"scheduled\":\"2026-12-28\",", "\"scheduled\":\"2026-12-28\",\"scheduled_time\":$v,")

    @Test
    fun readsOptionalScheduledTime() {
        assertEquals(LocalTime.of(13, 0), Manuscripts.parse(withTime("\"13:00\"").toByteArray()).scheduledTime)
        assertEquals(LocalTime.of(0, 5), Manuscripts.parse(withTime("\" 00:05 \"").toByteArray()).scheduledTime)
        assertEquals(LocalTime.of(23, 59), Manuscripts.parse(withTime("\"23:59\"").toByteArray()).scheduledTime)
        assertNull(Manuscripts.parse(withTime("null").toByteArray()).scheduledTime)
        assertNull(Manuscripts.parse(withTime("\"\"").toByteArray()).scheduledTime)
        assertNull(Manuscripts.parse(rich.toByteArray()).scheduledTime)
    }

    @Test
    fun refusesMalformedScheduledTimeLikeThePcValidator() {
        for (bad in listOf("\"24:00\"", "\"1:00\"", "\"13:60\"", "\"1300\"", "\"13:00:00\"", "\"13시\"", "\"5pm\"", "1700", "true", "{}", "[]")) {
            refuses(withTime(bad), "예정 시각")
        }
    }

    @Test
    fun readsBothFileNameShapes() {
        val t = ManuscriptName.parse("2026-12-15_1300_t11369_제목-요약.json")!!
        assertEquals(LocalDate.of(2026, 12, 15), t.scheduled)
        assertEquals(LocalTime.of(13, 0), t.time)
        assertEquals("t11369", t.ref)
        assertEquals("제목-요약", t.slug)
        val old = ManuscriptName.parse("2026-12-15_t11369_제목-요약.json")!!
        assertNull(old.time)
        assertEquals("t11369", old.ref)
        assertEquals("제목-요약", old.slug)
        assertEquals("b5", ManuscriptName.parse("2026-12-19_1000_B5_x.json")!!.ref)
        assertNull(ManuscriptName.parse("2026-12-15_2500_t1_x.json"))
        assertNull(ManuscriptName.parse("2026-12-15_1360_t1_x.json"))
        assertNull(ManuscriptName.parse("2026-12-15_130_t1_x.json"))
    }

    @Test
    fun scheduleLabelShowsDateWeekdayAndTime() {
        assertEquals("12/15 (화) 13:00", Schedule.label(LocalDate.of(2026, 12, 15), LocalTime.of(13, 0)))
        assertEquals("12/15 (화)", Schedule.label(LocalDate.of(2026, 12, 15), null))
        assertEquals("12/19 (토) 08:05", Schedule.label(LocalDate.of(2026, 12, 19), LocalTime.of(8, 5)))
        assertEquals("1/1 (금)", Schedule.label(LocalDate.of(2027, 1, 1), null))
    }

    @Test
    fun sortsByDateThenTime() {
        val names = listOf(
            "2026-12-16_0800_t11533_c.json", "2026-12-15_1700_t11366_b.json", "2026-12-15_t1_old.json",
            "2026-12-15_0800_t11530_a.json", "2026-12-14_1700_t11342_z.json", "2026-12-15_1300_t11369_m.json",
        )
        val sorted = names.mapNotNull { ManuscriptName.parse(it) }.sortedBy { Schedule.sortKey(it.scheduled, it.time) }.map { it.ref }
        assertEquals(listOf("t11342", "t1", "t11530", "t11369", "t11366", "t11533"), sorted)
    }
}
