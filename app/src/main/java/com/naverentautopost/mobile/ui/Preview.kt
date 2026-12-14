package com.naverentautopost.mobile.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.naverentautopost.mobile.data.Block
import com.naverentautopost.mobile.data.Manuscript
import com.naverentautopost.mobile.data.Run
import com.naverentautopost.mobile.data.Schedule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val NaverGreen = Color(0xFF03C75A)
private val Muted = Color(0xFF888888)

/** 원고 -> 네이버 글과 비슷한 모양. 블록 계약은 PC `app/publish.py` 머리말이 정본. */
fun LazyListScope.manuscriptItems(m: Manuscript, onLink: (String) -> Unit) {
    item(key = "title") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("${m.ref} · 예정 ${Schedule.label(m.scheduled, m.scheduledTime)} · 사진 ${m.photoCount}장", color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            Text(m.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 30.sp)
            Spacer(Modifier.height(12.dp))
            HorizontalDivider()
        }
    }
    m.blocks.forEachIndexed { i, b ->
        item(key = "b$i") {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) { BlockView(b, onLink) }
        }
    }
    if (m.hashtags.isNotEmpty()) {
        item(key = "tags") { Hashtags(m.hashtags) }
    }
    item(key = "end") { Spacer(Modifier.height(96.dp)) }
}

@Composable
private fun BlockView(b: Block, onLink: (String) -> Unit) {
    when (b) {
        is Block.Heading -> Text(b.text, fontSize = 19.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp))
        is Block.Para -> ParaView(b)
        is Block.Quote -> if (b.style == "line") LineQuote(b.text) else BarQuote(b.text)
        is Block.Photo -> PhotoView(b)
        is Block.Place -> PlaceCard(b, onLink)
        is Block.Link -> LinkCard(b, onLink)
        is Block.Sources -> SourcesView(b, onLink)
        is Block.Unknown -> Text("[이 앱이 모르는 블록: ${b.type}]", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun ParaView(b: Block.Para) {
    // "줄바꿈 하나 = 단락 하나" — PC 업로더와 같은 계약. lines 가 있으면 강조를 입힌다.
    val lines: List<List<Run>> = b.lines ?: b.text.split("\n").map { listOf(Run(it)) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        lines.forEach { runs ->
            Text(runsText(runs), fontSize = 16.sp, lineHeight = 26.sp)
        }
    }
}

private fun parseColor(hex: String?): Color? = try {
    hex?.let { Color(android.graphics.Color.parseColor(it)) }
} catch (e: Exception) {
    null
}

private fun runsText(runs: List<Run>): AnnotatedString = buildAnnotatedString {
    if (runs.all { it.text.isEmpty() }) { append(" "); return@buildAnnotatedString }
    runs.forEach { r ->
        withStyle(SpanStyle(
            fontWeight = if (r.bold) FontWeight.Bold else null,
            color = parseColor(r.color) ?: Color.Unspecified,
            background = parseColor(r.bg) ?: Color.Unspecified,
        )) { append(r.text) }
    }
}

@Composable
private fun BarQuote(text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Box(Modifier.width(4.dp).height(48.dp).background(Color(0xFF333333)))
        Text(text, fontSize = 17.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun LineQuote(text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(Modifier.width(48.dp), thickness = 2.dp, color = Color(0xFF333333))
        Text(text, fontSize = 17.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(vertical = 10.dp))
        HorizontalDivider(Modifier.width(48.dp), thickness = 2.dp, color = Color(0xFF333333))
    }
}

/** data URI -> 축소한 비트맵(폭 ≤ 1080). 원고 하나에 사진 열 장이 넘어도 메모리가 터지지 않게. */
private fun decodeDataUri(uri: String, maxWidth: Int = 1080): ImageBitmap? = try {
    val bytes = Base64.decode(uri.substringAfter(','), Base64.DEFAULT)
    decodeScaled(bytes, maxWidth)
} catch (e: Exception) {
    null
}

private fun decodeScaled(bytes: ByteArray, maxWidth: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
}

@Composable
private fun PhotoView(b: Block.Photo) {
    val img by produceState<ImageBitmap?>(null, b.dataUri) {
        value = withContext(Dispatchers.Default) { decodeDataUri(b.dataUri) }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val ratio = if (b.width > 0 && b.height > 0) b.width.toFloat() / b.height else 4f / 3f
        val bmp = img
        if (bmp != null) {
            Image(bmp, contentDescription = b.caption.ifEmpty { b.credit }, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height))
        } else {
            Box(Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(0.4f, 3f)).background(Color(0xFFEEEEEE)))
        }
        if (b.caption.isNotEmpty()) {
            // 포스트잇 캡션 — PC 업로더의 quotation_postit 자리.
            Text(b.caption, fontSize = 14.sp, lineHeight = 21.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    .background(Color(0xFFFFF9DB), RoundedCornerShape(4.dp)).padding(10.dp))
        }
        if (b.credit.isNotEmpty()) {
            Text(b.credit, fontSize = 12.sp, color = Muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
}

@Composable
private fun PlaceCard(b: Block.Place, onLink: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .border(1.dp, Color(0xFFDDDDDD), RoundedCornerShape(8.dp))
    ) {
        // 지도 썸네일 자리 — 실제 글에서는 네이버가 좌표로 그린다. 여기서는 외부 지도를 부르지 않는다.
        Box(Modifier.fillMaxWidth().height(120.dp).background(Color(0xFFE6F4EA)), contentAlignment = Alignment.Center) {
            Text("📍 지도 (${"%.4f".format(b.lat)}, ${"%.4f".format(b.lng)})", color = Color(0xFF2B8A3E), fontSize = 13.sp)
        }
        Column(Modifier.padding(12.dp)) {
            Text(b.name, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (b.address.isNotEmpty()) Text(b.address, fontSize = 13.sp, color = Color(0xFF555555))
            if (b.tel.isNotEmpty()) Text(b.tel, fontSize = 13.sp, color = Color(0xFF555555))
            Text("네이버 지도에서 보기", fontSize = 13.sp, color = NaverGreen,
                modifier = Modifier.padding(top = 4.dp).clickableNoRipple {
                    onLink("https://m.place.naver.com/place/${b.placeId}")
                })
        }
    }
}

/** 링크 카드 썸네일 — 네이버 저장소(`*.pstatic.net`) 주소만 받는다(PC `link_block` 과 같은 선). */
private suspend fun loadThumb(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
    if (!Regex("^https://([a-z0-9-]+\\.)*pstatic\\.net/", RegexOption.IGNORE_CASE).containsMatchIn(url)) return@withContext null
    try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        try {
            if (c.responseCode != 200) null else decodeScaled(c.inputStream.use { it.readBytes() }, 600)
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        null
    }
}

@Composable
private fun LinkCard(b: Block.Link, onLink: (String) -> Unit) {
    val thumb by produceState<ImageBitmap?>(null, b.thumbnail) { value = if (b.thumbnail.isEmpty()) null else loadThumb(b.thumbnail) }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .border(1.dp, Color(0xFFDDDDDD), RoundedCornerShape(8.dp))
            .clickableNoRipple { onLink(b.url) }
    ) {
        thumb?.let {
            Image(it, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(1.9f))
        }
        Column(Modifier.padding(12.dp)) {
            Text(b.title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (b.summary.isNotEmpty()) Text(b.summary, fontSize = 13.sp, color = Color(0xFF555555), maxLines = 2)
            Text(b.domain, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun SourcesView(b: Block.Sources, onLink: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        HorizontalDivider()
        Text("출처", fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        b.items.forEach { s ->
            Text("· ${s.name}", fontSize = 13.sp, color = if (s.url.isNotEmpty()) Color(0xFF1C7ED6) else Color.Unspecified,
                modifier = Modifier.clickableNoRipple { if (s.url.startsWith("http")) onLink(s.url) })
        }
        b.notes.forEach { n -> Text(n, fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Hashtags(tags: List<String>) {
    FlowRow(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { t ->
            Text(if (t.startsWith("#")) t else "#$t", fontSize = 13.sp, color = Color(0xFF1C7ED6),
                modifier = Modifier.background(Color(0xFFF1F3F5), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
        }
    }
}
