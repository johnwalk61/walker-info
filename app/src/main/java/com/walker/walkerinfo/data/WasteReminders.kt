package com.walker.walkerinfo.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.walker.walkerinfo.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Enables/disables the periodic waste put-out / bring-back reminders and tells the UI the current state. */
object WasteReminders {
    const val WORK_NAME = "waste_reminder_watch"
    private const val PREFS = "waste_reminders"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply()
        val manager = WorkManager.getInstance(context.applicationContext)
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<WasteReminderWorker>(15, TimeUnit.MINUTES).build()
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.REPLACE, request)
        } else {
            manager.cancelUniqueWork(WORK_NAME)
        }
    }

    fun isSpeakEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("speak_aloud", false)

    fun setSpeakEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("speak_aloud", enabled).apply()
    }
}

/**
 * Evening-before "put it out tonight" and next-evening "bring the bins back in"
 * reminders, derived from HA's Waste Collection Schedule sensor. Each fires at
 * most once per pickup (deduped by date in prefs).
 */
class WasteReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val ctx = applicationContext
            val now = LocalTime.now()
            if (now.hour !in 18..20) return@withContext Result.success()
            val securePrefs = EncryptedSharedPreferences.create(
                "walker_info_secure",
                MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
                ctx,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            val baseUrl = (securePrefs.getString("url", "") ?: "").trimEnd('/')
            val token = securePrefs.getString("token", "") ?: ""
            if (baseUrl.isBlank() || token.isBlank()) return@withContext Result.success()

            val stateJson = fetchState(OkHttpClient(), baseUrl, token, WASTE_ENTITY) ?: return@withContext Result.success()
            val attributes = stateJson.optJSONObject("attributes") ?: JSONObject()
            val entries = mutableMapOf<String, String>()
            val keys = attributes.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                runCatching { LocalDate.parse(key) }.getOrNull() ?: continue
                val label = attributes.optString(key)
                if (label.isNotBlank()) entries[key] = label
            }
            if (entries.isEmpty()) return@withContext Result.success()

            val today = LocalDate.now()
            val prefs = ctx.getSharedPreferences("waste_reminders", Context.MODE_PRIVATE)
            val speak = WasteReminders.isSpeakEnabled(ctx)

            fun kindOf(label: String): String = when {
                label.contains("Recycling", ignoreCase = true) -> "Recycling"
                label.contains("Garbage", ignoreCase = true) -> "Garbage"
                else -> label.substringBefore(",").trim().removeSuffix(" pickup").trim().ifBlank { label }
            }
            fun kindsOn(date: LocalDate): String =
                entries[date.toString()]?.let { kindOf(it) } ?: ""

            // Evening before a pickup: put it out tonight.
            val tomorrow = today.plusDays(1)
            val tomorrowKinds = kindsOn(tomorrow)
            if (tomorrowKinds.isNotBlank()) {
                val dedupeKey = "evening_notified_$tomorrow"
                if (!prefs.getBoolean(dedupeKey, false)) {
                    val dateLabel = tomorrow.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
                    val title = "Put the bins out tonight"
                    val body = "Tomorrow is $tomorrowKinds pickup ($dateLabel). Put it out this evening."
                    notify(ctx, title, body, dedupeKey.hashCode())
                    if (speak) Speaker.speak(ctx, "$title. $body")
                    prefs.edit().putBoolean(dedupeKey, true).apply()
                }
            }

            // Evening after a pickup: bring the bins back in.
            val yesterday = today.minusDays(1)
            val yesterdayKinds = kindsOn(yesterday)
            if (yesterdayKinds.isNotBlank()) {
                val dedupeKey = "bringback_notified_$yesterday"
                if (!prefs.getBoolean(dedupeKey, false)) {
                    val title = "Bring the bins back in"
                    val body = "$yesterdayKinds pickup was yesterday. Bring the bins in if they're still out."
                    notify(ctx, title, body, dedupeKey.hashCode())
                    if (speak) Speaker.speak(ctx, "$title. $body")
                    prefs.edit().putBoolean(dedupeKey, true).apply()
                }
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    private fun fetchState(client: OkHttpClient, baseUrl: String, token: String, entityId: String): JSONObject? {
        return try {
            val request = Request.Builder()
                .url("$baseUrl/api/states/$entityId")
                .header("Authorization", "Bearer $token")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()?.let { JSONObject(it) }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun notify(context: Context, title: String, body: String, id: Int) {
        val channelId = "waste_reminders"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(channelId) == null) {
            val channel = NotificationChannel(channelId, "Waste reminders", NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = "Put bins out the evening before pickup and bring them back in after"
            manager.createNotificationChannel(channel)
        }
        val openIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPi = PendingIntent.getActivity(context, 9200, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted yet.
        }
    }

    private companion object {
        const val WASTE_ENTITY = "sensor.waste_collection_schedule_waste_schedule"
    }
}
