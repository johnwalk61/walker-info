package com.walker.walkerinfo.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Enables/disables the periodic arrival check and tells the UI the current state. */
object ArrivalAlerts {
    const val WORK_NAME = "arrival_watch"
    private const val PREFS = "arrival_watch"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)

    fun isSpeakEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("speak_aloud", false)

    fun setSpeakEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("speak_aloud", enabled).apply()
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply()
        val manager = WorkManager.getInstance(context.applicationContext)
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<ArrivalCheckWorker>(15, TimeUnit.MINUTES).build()
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.REPLACE, request)
        } else {
            manager.cancelUniqueWork(WORK_NAME)
        }
    }
}

/**
 * Periodically reads each watched person's HA state and notifies on
 * arriving home / leaving home, plus once a day if a person's location
 * has been stale (unchanged) for over 12 hours.
 */
class ArrivalCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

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

            val watchPrefs = ctx.getSharedPreferences("arrival_watch", Context.MODE_PRIVATE)
            val personIds = watchPrefs.getStringSet("person_ids", null)?.toList().orEmpty()
            if (personIds.isEmpty()) return@withContext Result.success()

            val client = OkHttpClient()
            val today = java.time.LocalDate.now().toString()
            for (entityId in personIds) {
                val name = watchPrefs.getString("name_$entityId", null)
                    ?: entityId.removePrefix("person.").replace('_', ' ').replaceFirstChar { it.uppercase() }
                val stateJson = fetchState(client, baseUrl, token, entityId) ?: continue
                val state = stateJson.optString("state")
                if (state.isBlank() || state == "unknown" || state == "unavailable") continue
                val lastChanged = stateJson.optString("last_changed")

                val previous = watchPrefs.getString("prev_$entityId", null)
                if (previous != null && previous != state && (previous == "home" || state == "home")) {
                    val title = if (state == "home") "$name arrived home" else "$name left home"
                    notify(ctx, title, if (state == "home") "$name is now home." else "$name is now $state.")
                }
                watchPrefs.edit().putString("prev_$entityId", state).apply()

                // Stale-location nudge (once per day per person, after 12h unchanged).
                val changedMillis = runCatching { Instant.parse(lastChanged).toEpochMilli() }.getOrNull()
                if (changedMillis != null) {
                    val staleHours = (System.currentTimeMillis() - changedMillis) / 3_600_000.0
                    val staleKey = "stale_notified_$entityId"
                    if (staleHours > 12.0 && watchPrefs.getString(staleKey, null) != today) {
                        notify(ctx, "$name's location looks stale", "No update from $name in over 12 hours (last seen ${"%.0f".format(staleHours)}h ago).")
                        watchPrefs.edit().putString(staleKey, today).apply()
                    } else if (staleHours <= 12.0 && watchPrefs.contains(staleKey)) {
                        watchPrefs.edit().remove(staleKey).apply()
                    }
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

    private suspend fun notify(context: Context, title: String, body: String) {
        val channelId = "arrivals"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(channelId) == null) {
            val channel = NotificationChannel(channelId, "Arrivals & departures", NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = "When people arrive home or leave, and stale-location nudges"
            manager.createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(title.hashCode(), notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS not granted yet.
        }
        if (ArrivalAlerts.isSpeakEnabled(context)) {
            Speaker.speak(context, "$title. $body")
        }
    }
}
