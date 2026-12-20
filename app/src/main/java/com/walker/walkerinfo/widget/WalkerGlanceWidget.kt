package com.walker.walkerinfo.widget

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.walker.walkerinfo.MainActivity
import com.walker.walkerinfo.data.HomeAssistantRepository
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId

class WalkerGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = loadSnapshot(context)
        val weatherText = weatherLine(snapshot)
        val peopleList = parsePeople(snapshot)

        provideContent {
            GlanceTheme {
                Column(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .background(Color(0xFF0F172A))
                        .padding(12.dp)
                        .clickable(actionStartActivity<MainActivity>()),
                ) {
                    Text(
                        text = "Walker Info",
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )

                    Spacer(modifier = GlanceModifier.height(4.dp))

                    Text(
                        text = weatherText,
                        style = TextStyle(
                            color = GlanceTheme.colors.primary,
                            fontSize = 13.sp,
                        ),
                    )

                    Spacer(modifier = GlanceModifier.height(6.dp))

                    if (peopleList.isEmpty()) {
                        Text(
                            text = "No cached locations — open Walker Info",
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 13.sp,
                            ),
                        )
                    } else {
                        Column(modifier = GlanceModifier.fillMaxWidth()) {
                            peopleList.forEach { personLine ->
                                Text(
                                    text = personLine,
                                    style = TextStyle(
                                        color = GlanceTheme.colors.onSurface,
                                        fontSize = 13.sp,
                                    ),
                                )
                                Spacer(modifier = GlanceModifier.height(2.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        suspend fun updateAllWidgets(context: Context) {
            WalkerGlanceWidget().updateAll(context)
        }

        private fun loadSnapshot(context: Context): JSONObject? {
            val prefs = context.getSharedPreferences(
                HomeAssistantRepository.CACHE_PREFS,
                Context.MODE_PRIVATE,
            )
            val text = prefs.getString(HomeAssistantRepository.CACHE_KEY, null) ?: return null
            return runCatching { JSONObject(text) }.getOrNull()
        }

        private fun weatherLine(snapshot: JSONObject?): String {
            val weather = snapshot?.optJSONObject("weather") ?: return "Open Walker Info to connect"
            if (!weather.optBoolean("available")) return "Weather unavailable — open Walker Info"
            val condition = weather.optString("condition").replace('-', ' ')
                .replaceFirstChar { it.uppercase() }
            val fields = weather.optJSONArray("current_fields")
            fun fieldValue(label: String): String {
                if (fields == null) return ""
                for (i in 0 until fields.length()) {
                    val field = fields.optJSONObject(i) ?: continue
                    if (field.optString("label").equals(label, ignoreCase = true)) {
                        return (field.optString("value") + field.optString("unit")).trim()
                    }
                }
                return ""
            }
            val temperature = fieldValue("Temperature")
            val feelsLike = fieldValue("Apparent temperature")
            val sensors = weather.optJSONArray("sensors")
            fun sensorValue(entityId: String): String {
                if (sensors == null) return ""
                for (i in 0 until sensors.length()) {
                    val sensor = sensors.optJSONObject(i) ?: continue
                    if (sensor.optString("entity_id") == entityId) {
                        return (sensor.optString("value") + sensor.optString("unit")).trim()
                    }
                }
                return ""
            }
            val high = sensorValue("sensor.pirateweather_daytime_high_temperature_0d")
            val low = sensorValue("sensor.pirateweather_overnight_low_temperature_0d")
            return buildList {
                if (condition.isNotBlank()) add(condition)
                if (temperature.isNotBlank()) add(temperature)
                if (feelsLike.isNotBlank()) add("feels $feelsLike")
                if (high.isNotBlank()) add("H $high")
                if (low.isNotBlank()) add("L $low")
            }.joinToString(" · ")
        }

        private fun parsePeople(snapshot: JSONObject?): List<String> {
            val people = snapshot?.optJSONArray("people") ?: return emptyList()
            if (people.length() == 0) return emptyList()
            return (0 until people.length()).mapNotNull { index ->
                val person = people.optJSONObject(index) ?: return@mapNotNull null
                val name = person.optString("friendly_name")
                val state = person.optString("state")
                val changed = person.optString("last_changed")
                val history = person.optString("location_history")
                val detail = history.ifBlank { state }
                "$name: $detail (${relativeTime(changed)})"
            }
        }

        private fun relativeTime(value: String?): String {
            if (value.isNullOrBlank()) return "unknown"
            val raw = value.trim()
            val instant = raw.toDoubleOrNull()?.let { timestamp ->
                runCatching {
                    if (timestamp >= 10_000_000_000.0) Instant.ofEpochMilli(timestamp.toLong())
                    else Instant.ofEpochMilli((timestamp * 1000.0).toLong())
                }.getOrNull()
            } ?: runCatching { Instant.parse(raw) }.getOrNull()
                ?: runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()
                ?: runCatching { LocalDateTime.parse(raw).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
                ?: return "unknown"
            val minutes = Duration.between(instant, Instant.now()).toMinutes().coerceAtLeast(0)
            return when {
                minutes < 1 -> "just now"
                minutes < 60 -> "$minutes min ago"
                minutes < 1440 -> "${minutes / 60} hr ago"
                else -> "${minutes / 1440} d ago"
            }
        }
    }
}

class WalkerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WalkerGlanceWidget()
}
