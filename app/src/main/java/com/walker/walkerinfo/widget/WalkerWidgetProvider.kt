package com.walker.walkerinfo.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.walker.walkerinfo.MainActivity
import com.walker.walkerinfo.R
import com.walker.walkerinfo.data.HomeAssistantRepository
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

class WalkerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
    }

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, WalkerWidgetProvider::class.java))
            ids.forEach { updateWidget(context, manager, it) }
        }

        private fun updateWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_walker)
            val snapshot = loadSnapshot(context)
            views.setTextViewText(R.id.widget_weather, weatherLine(snapshot))
            views.setTextViewText(R.id.widget_people, peopleLines(snapshot))
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
            manager.updateAppWidget(appWidgetId, views)
        }

        private fun loadSnapshot(context: Context): JSONObject? {
            val prefs = context.getSharedPreferences(
                HomeAssistantRepository.CACHE_PREFS,
                Context.MODE_PRIVATE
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
                    if (field.optString("label").equals(label, true)) {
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

        private fun peopleLines(snapshot: JSONObject?): String {
            val people = snapshot?.optJSONArray("people")
            if (people == null || people.length() == 0) return "No cached locations — open Walker Info"
            return (0 until people.length()).joinToString("\n") { index ->
                val person = people.optJSONObject(index)
                if (person == null) {
                    ""
                } else {
                    val name = person.optString("friendly_name")
                    val state = person.optString("state")
                    val changed = person.optString("last_changed")
                    val history = person.optString("location_history")
                    val detail = history.ifBlank { state }
                    "$name: $detail (${relativeTime(changed)})"
                }
            }.ifBlank { "No cached locations — open Walker Info" }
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
