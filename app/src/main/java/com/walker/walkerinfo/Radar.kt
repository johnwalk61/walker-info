package com.walker.walkerinfo

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

data class RadarFrame(val timeMillis: Long, val tiles: List<String>)

/** RainViewer radar (free tier zoom 7): last 6 past frames plus nowcast, 3x3 tile grid. */
private suspend fun fetchRadarFrames(latitude: Double, longitude: Double): List<RadarFrame> =
    withContext(Dispatchers.IO) {
        val zoom = 7
        val n = 1 shl zoom
        val x = (longitude + 180.0) / 360.0 * n
        val latRad = Math.toRadians(latitude)
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
        val tileX = floor(x).toInt()
        val tileY = floor(y).toInt()

        val text = httpGetText("https://api.rainviewer.com/public/weather-maps.json")
            ?: throw IOException("RainViewer unavailable")
        val root = JSONObject(text)
        val host = root.optString("host").ifBlank { "https://tilecache.rainviewer.com" }
        val radar = root.optJSONObject("radar") ?: throw IOException("Bad RainViewer response")

        val rawFrames = mutableListOf<Pair<Long, String>>()
        fun collect(array: org.json.JSONArray?, last: Int) {
            if (array == null) return
            val start = maxOf(0, array.length() - last)
            for (i in start until array.length()) {
                val frame = array.optJSONObject(i) ?: continue
                val path = frame.optString("path")
                if (path.isNotBlank()) rawFrames += (frame.optLong("time") * 1000L) to (host + path)
            }
        }
        collect(radar.optJSONArray("past"), 6)
        collect(radar.optJSONArray("nowcast"), 3)
        if (rawFrames.isEmpty()) throw IOException("No radar frames available")

        rawFrames.map { (timeMillis, base) ->
            val tiles = mutableListOf<String>()
            for (dy in -1..1) for (dx in -1..1) {
                val tx = Math.floorMod(tileX + dx, n)
                val ty = (tileY + dy).coerceIn(0, n - 1)
                tiles += "$base/512/$zoom/$tx/$ty/2/1_1.png"
            }
            RadarFrame(timeMillis, tiles)
        }.sortedBy { it.timeMillis }
    }

private fun httpGetText(url: String): String? = try {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 15_000
        setRequestProperty("Accept", "application/json")
    }
    if (connection.responseCode !in 200..299) null
    else connection.inputStream.bufferedReader().use { it.readText() }
} catch (e: Exception) {
    null
}

private fun tileFraction(latitude: Double, longitude: Double): Pair<Double, Double> {
    val n = 128.0
    val x = (longitude + 180.0) / 360.0 * n
    val latRad = Math.toRadians(latitude)
    val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
    return (x - floor(x)) to (y - floor(y))
}

@Composable
fun RadarCard(latitude: Double, longitude: Double, modifier: Modifier = Modifier) {
    var frames by remember { mutableStateOf<List<RadarFrame>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(true) }
    var frameIndex by remember { mutableIntStateOf(0) }
    val bitmapCache = remember { mutableStateMapOf<String, ImageBitmap?>() }

    LaunchedEffect(latitude, longitude) {
        try {
            frames = fetchRadarFrames(latitude, longitude)
            frameIndex = 0
        } catch (e: Exception) {
            error = e.message ?: "Radar unavailable"
        }
    }
    LaunchedEffect(frames, playing) {
        if (playing && frames.size > 1) {
            while (true) {
                delay(900)
                frameIndex = (frameIndex + 1) % frames.size
            }
        }
    }

    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Radar",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (frames.size > 1) {
                    TextButton(onClick = { playing = !playing }) {
                        Text(if (playing) "⏸ Pause" else "▶ Play")
                    }
                }
            }
            when {
                frames.isEmpty() && error != null -> Text(
                    "Radar unavailable: $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                frames.isEmpty() -> Box(
                    Modifier.fillMaxWidth().aspectRatio(1f),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator() }
                else -> {
                    val frame = frames[frameIndex.coerceIn(0, frames.lastIndex)]
                    BoxWithConstraints(
                        Modifier.fillMaxWidth().aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF10151D))
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            for (row in 0..2) {
                                Row(Modifier.weight(1f)) {
                                    for (col in 0..2) {
                                        RadarTileImage(
                                            url = frame.tiles[row * 3 + col],
                                            cache = bitmapCache,
                                            modifier = Modifier.weight(1f).fillMaxSize()
                                        )
                                    }
                                }
                            }
                        }
                        val (fracX, fracY) = tileFraction(latitude, longitude)
                        val dotX = maxWidth * ((1 + fracX) / 3).toFloat()
                        val dotY = maxHeight * ((1 + fracY) / 3).toFloat()
                        Box(
                            Modifier.offset(x = dotX - 5.dp, y = dotY - 5.dp)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .border(2.dp, Color.White, CircleShape)
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            Instant.ofEpochMilli(frame.timeMillis).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("h:mm a", Locale.ROOT)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            frames.forEachIndexed { index, _ ->
                                Box(
                                    Modifier.size(if (index == frameIndex.coerceIn(0, frames.lastIndex)) 8.dp else 6.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (index == frameIndex.coerceIn(0, frames.lastIndex)) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.outlineVariant
                                        )
                                )
                            }
                        }
                    }
                    Text(
                        "Radar: RainViewer",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun RadarTileImage(
    url: String,
    cache: MutableMap<String, ImageBitmap?>,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(url) { mutableStateOf(cache[url]) }
    LaunchedEffect(url) {
        if (bitmap == null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 10_000
                    }
                    connection.inputStream.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
                }.getOrNull()
            }
            cache[url] = loaded
            bitmap = loaded
        }
    }
    val current = bitmap
    if (current != null) {
        Image(bitmap = current, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else {
        Box(modifier.background(Color(0xFF1B2430)))
    }
}
