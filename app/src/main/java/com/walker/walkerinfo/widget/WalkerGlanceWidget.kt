package com.walker.walkerinfo.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.actionStartActivity
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.OffsetDateTime
import java.time.ZoneId

class WalkerGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = loadSnapshot(context)
        val weatherText = weatherLine(snapshot)
        val (wasteText, wasteBold) = wasteLine(snapshot)
        val houseBadgeText = houseBadge(snapshot)
        val peopleList = parsePeople(snapshot)

        provideContent {
            GlanceTheme {
                Column(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .background(GlanceTheme.colors.surface)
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
                        modifier = GlanceModifier.clickable(
                            actionRunCallback<OpenTabCallback>(
                                actionParametersOf(OpenTabKey to "weather")
                            )
                        ),
                        style = TextStyle(
                            color = GlanceTheme.colors.primary,
                            fontSize = 13.sp,
                        ),
                    )

                    Spacer(modifier = GlanceModifier.height(6.dp))

                    if (wasteText.isNotBlank()) {
                        Text(
                            text = wasteText,
                            style = TextStyle(
                                color = GlanceTheme.colors.primary,
                                fontSize = 13.sp,
                                fontWeight = if (wasteBold) FontWeight.Bold else FontWeight.Normal,
                            ),
                        )
                        Spacer(modifier = GlanceModifier.height(4.dp))
                    }

                    if (houseBadgeText.isNotBlank()) {
                        Text(
                            text = houseBadgeText,
                            style = TextStyle(
                                color = GlanceTheme.colors.error,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        Spacer(modifier = GlanceModifier.height(4.dp))
                    }

                    if (peopleList.isEmpty()) {
                        Text(
                            text = "No cached locations — open Walker Info",
                            style = TextStyle(
                                color = GlanceTheme.colors.onSurfaceVariant,
                                fontSize = 13.sp,
                            ),
                        )
                    } else {
                        Column(
                            modifier = GlanceModifier.fillMaxWidth().clickable(
                                actionRunCallback<OpenTabCallback>(
                                    actionParametersOf(OpenTabKey to "people")
                                )
                            )
                        ) {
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

        private fun wasteLine(snapshot: JSONObject?): Pair<String, Boolean> {
            val waste = snapshot?.optJSONArray("waste") ?: return "" to false
            val today = LocalDate.now()
            val entries = mutableListOf<Triple<String, LocalDate, Long>>()
            for (i in 0 until waste.length()) {
                val item = waste.optJSONObject(i) ?: continue
                val date = runCatching { LocalDate.parse(item.optString("date")) }.getOrNull() ?: continue
                val days = ChronoUnit.DAYS.between(today, date)
                if (days < 0) continue
                entries += Triple(item.optString("kind").ifBlank { "Pickup" }, date, days)
            }
            val bestDays = entries.minOfOrNull { it.third } ?: return "" to false
            // Group every kind due on the soonest day onto the one line.
            val sameDay = entries.filter { it.third == bestDays }.distinctBy { it.first }
            val kinds = sameDay.joinToString(" + ") { (kind, _, _) ->
                val icon = if (kind.equals("Recycling", ignoreCase = true)) "♻" else "🗑"
                "$icon $kind"
            }
            val date = sameDay.first().second
            val rel = when (bestDays) {
                0L -> "today"
                1L -> "tomorrow · out tonight"
                else -> "in ${bestDays}d"
            }
            val dateLabel = date.format(java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d"))
            return "$kinds: $dateLabel · $rel" to (bestDays <= 1)
        }

        /** Attention-needed count mirroring the Info tab summary's danger rules. */
        private fun houseBadge(snapshot: JSONObject?): String {
            val house = snapshot?.optJSONArray("house") ?: return ""
            var count = 0
            var firstName = ""
            for (i in 0 until house.length()) {
                val item = house.optJSONObject(i) ?: continue
                val entityId = item.optString("entity_id")
                val group = item.optString("group")
                val state = item.optString("state")
                val danger = when {
                    group == "Smoke & CO (X-Sense)" &&
                        (entityId.contains("alarm_status") || entityId.contains("life_end")) && state == "on" -> true
                    group == "Water & leaks" && state == "on" -> true
                    group == "Batteries" && entityId.endsWith("battery_low") && state == "on" -> true
                    group == "Batteries" && (state.toDoubleOrNull()?.let { it < 20 } == true) -> true
                    group == "Doors & locks" && entityId.startsWith("lock.") && state == "jammed" -> true
                    else -> false
                }
                if (danger) {
                    count++
                    if (firstName.isBlank()) firstName = item.optString("name").ifBlank { entityId }
                }
            }
            if (count == 0) return ""
            val noun = if (count == 1) "house issue" else "house issues"
            return "⚠ $count $noun: $firstName"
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

private val OpenTabKey = ActionParameters.Key<String>("open_tab")

/** Opens Walker Info on a specific tab (used by the widget's weather/people sections). */
class OpenTabCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val tab = parameters[OpenTabKey] ?: "people"
        val intent = Intent(context, MainActivity::class.java)
            .putExtra("open_tab", tab)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

class WalkerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WalkerGlanceWidget()
}
