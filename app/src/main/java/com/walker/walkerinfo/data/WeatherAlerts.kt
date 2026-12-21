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
import java.util.concurrent.TimeUnit

/** Enables/disables the periodic Pirate Weather alert check and tells the UI the current state. */
object WeatherAlerts {
    const val WORK_NAME = "weather_alert_watch"
    private const val PREFS = "weather_alerts"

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
            val request = PeriodicWorkRequestBuilder<WeatherAlertCheckWorker>(15, TimeUnit.MINUTES).build()
            manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.REPLACE, request)
        } else {
            manager.cancelUniqueWork(WORK_NAME)
        }
    }
}

/**
 * Periodically reads sensor.pirateweather_alerts and notifies when the set of
 * active alerts changes (new alert appeared). The first successful check only
 * records the baseline fingerprint, so enabling it never fires a backlog alert.
 */
class WeatherAlertCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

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

            val stateJson = fetchState(OkHttpClient(), baseUrl, token, ALERTS_ENTITY) ?: return@withContext Result.success()
            val attributes = stateJson.optJSONObject("attributes") ?: JSONObject()

            val keys = attributes.keys()
            val parts = mutableListOf<String>()
            var firstTitle = ""
            var firstEvent = ""
            while (keys.hasNext()) {
                val key = keys.next()
                if (!key.startsWith("alert_")) continue
                val alert = attributes.optJSONObject(key)
                val title = alert?.optString("title") ?: ""
                val event = alert?.optString("event") ?: ""
                val start = alert?.optString("start") ?: ""
                val fingerprintPart = if (alert != null) "$title|$event|$start" else attributes.opt(key)?.toString().orEmpty()
                parts += "$key=$fingerprintPart"
                if (firstTitle.isBlank() && title.isNotBlank()) {
                    firstTitle = title
                    firstEvent = event
                }
            }
            val fingerprint = parts.sorted().joinToString(";")

            val prefs = ctx.getSharedPreferences("weather_alerts", Context.MODE_PRIVATE)
            val previous = prefs.getString("fingerprint", null)
            if (previous != null && fingerprint.isNotBlank() && fingerprint != previous) {
                val title = firstTitle.ifBlank { "Pirate Weather alert" }
                val body = listOf(firstEvent, title).filter { it.isNotBlank() }.distinct().joinToString(" — ")
                notify(ctx, title, body.ifBlank { "A new weather alert is active. Open Walker Info for details." }, fingerprint.hashCode())
            }
            prefs.edit().putString("fingerprint", fingerprint).apply()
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

    private suspend fun notify(context: Context, title: String, body: String, id: Int) {
        val channelId = "weather_alerts"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(channelId) == null) {
            val channel = NotificationChannel(channelId, "Weather alerts", NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = "New Pirate Weather alerts"
            manager.createNotificationChannel(channel)
        }
        val openIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPi = PendingIntent.getActivity(context, 9100, openIntent,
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
        if (WeatherAlerts.isSpeakEnabled(context)) {
            Speaker.speak(context, "$title. $body")
        }
    }

    private companion object {
        const val ALERTS_ENTITY = "sensor.pirateweather_alerts"
    }
}
