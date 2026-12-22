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
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Enables/disables the periodic door-left-open check and tells the UI the current state. */
object DoorAlerts {
    const val WORK_NAME = "door_open_watch"
    private const val PREFS = "door_alerts"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply()
        val manager = WorkManager.getInstance(context.applicationContext)
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<DoorOpenWorker>(15, TimeUnit.MINUTES).build()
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
 * Notifies when a door contact has been continuously open for at least
 * [OPEN_ALERT_MINUTES] minutes (checked every 15 minutes; the door entity
 * list is maintained by the app's house publishing). Lock entities are
 * deliberately excluded — only reliable door/opening contacts are watched.
 * Each open episode notifies once (deduped by its last_changed timestamp).
 */
class DoorOpenWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val ctx = applicationContext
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

            val prefs = ctx.getSharedPreferences("door_alerts", Context.MODE_PRIVATE)
            val entityIds = prefs.getStringSet("door_entity_ids", null)?.toList().orEmpty()
            if (entityIds.isEmpty()) return@withContext Result.success()

            val client = OkHttpClient()
            for (entityId in entityIds) {
                val stateJson = fetchState(client, baseUrl, token, entityId) ?: continue
                val state = stateJson.optString("state")
                val isOpen = if (entityId.startsWith("binary_sensor.")) {
                    state == "on"
                } else {
                    state.contains("open", ignoreCase = true)
                }
                if (!isOpen) continue
                val lastChanged = stateJson.optString("last_changed")
                val changedMillis = runCatching { Instant.parse(lastChanged).toEpochMilli() }.getOrNull() ?: continue
                val openMinutes = (System.currentTimeMillis() - changedMillis) / 60_000.0
                if (openMinutes < OPEN_ALERT_MINUTES) continue
                val dedupeKey = "notified_$entityId"
                if (prefs.getString(dedupeKey, null) == lastChanged) continue
                val name = stateJson.optJSONObject("attributes")?.optString("friendly_name")
                    ?: entityId.substringAfter('.').replace('_', ' ').replaceFirstChar { it.uppercase() }
                val title = "$name left open"
                val body = "$name has been open for over ${OPEN_ALERT_MINUTES.toInt()} minutes."
                notify(ctx, title, body, (entityId + lastChanged).hashCode())
                if (DoorAlerts.isSpeakEnabled(ctx)) {
                    Speaker.speak(ctx, "$title. $body")
                }
                prefs.edit().putString(dedupeKey, lastChanged).apply()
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
        val channelId = "door_alerts"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(channelId) == null) {
            val channel = NotificationChannel(channelId, "Door left open", NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = "When a door has been left open too long"
            manager.createNotificationChannel(channel)
        }
        val openIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPi = PendingIntent.getActivity(context, 9300, openIntent,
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
        const val OPEN_ALERT_MINUTES = 15.0
    }
}
