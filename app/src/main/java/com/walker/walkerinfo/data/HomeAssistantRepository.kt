package com.walker.walkerinfo.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.walker.walkerinfo.model.HouseStatusItem
import com.walker.walkerinfo.model.PersonLocation
import com.walker.walkerinfo.model.PirateWeatherData
import com.walker.walkerinfo.model.PirateWeatherSensor
import com.walker.walkerinfo.model.WeatherField
import com.walker.walkerinfo.model.WeatherForecastEntry
import com.walker.walkerinfo.model.WastePickup
import com.walker.walkerinfo.model.ClimateRuntimeDay
import com.walker.walkerinfo.widget.WalkerWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class HomeAssistantRepository(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        "walker_info_secure",
        MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
        context,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    private val client = OkHttpClient()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var shouldReconnect = false
    @Volatile private var connectionGeneration = 0
    private var nextId = 1
    private var reconnectAttempt = 0
    // True after the first successful auth in this process; used to keep
    // transient cold-launch failures (network/DNS not ready yet) from being
    // reported as a lost connection.
    private var hasConnectedOnce = false
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private var reconnectRunnable: Runnable? = null
    private val reconnectDelaysSeconds = listOf(2L, 5L, 10L, 20L, 30L, 60L)
    private val states = mutableMapOf<String, JSONObject>()
    private val appContext = context.applicationContext
    private val cachePrefs = appContext.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
    private val _cacheUpdatedAt = MutableStateFlow<Long?>(null)
    val cacheUpdatedAt: StateFlow<Long?> = _cacheUpdatedAt
    private var lastCacheJson: String? = null
    private val cacheLock = Any()

    companion object {
        const val CACHE_PREFS = "walker_info_cache"
        const val CACHE_KEY = "snapshot"
    }

    private val _people = MutableStateFlow<List<PersonLocation>>(emptyList())
    val people: StateFlow<List<PersonLocation>> = _people
    private val _weather = MutableStateFlow(PirateWeatherData())
    val weather: StateFlow<PirateWeatherData> = _weather
    private val _house = MutableStateFlow<List<HouseStatusItem>>(emptyList())
    val house: StateFlow<List<HouseStatusItem>> = _house
    private val _cameras = MutableStateFlow<List<String>>(emptyList())
    val cameras: StateFlow<List<String>> = _cameras

    private fun publishCameras() {
        // Only these two cameras are shown in the strip.
        val wanted = setOf("camera.front_yard_tapo_c210_hd_stream", "camera.porch_porch")
        _cameras.value = states.keys.filter { it in wanted }.sorted()
    }

    /** Latest snapshot JPEG bytes for a camera entity via HA's camera_proxy (uses the saved HA token). */
    suspend fun fetchCameraSnapshot(entityId: String): ByteArray? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val url = getUrl(); val token = getToken()
                if (url.isBlank() || token.isBlank()) return@withContext null
                val request = Request.Builder()
                    .url("$url/api/camera_proxy/$entityId")
                    .header("Authorization", "Bearer $token")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else response.body?.bytes()
                }
            } catch (e: Exception) {
                null
            }
        }

    /** Today's state transitions for a person entity from HA history (home/away timeline). */
    suspend fun fetchTodayTimeline(entityId: String): List<com.walker.walkerinfo.model.TimelineEntry> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val url = getUrl(); val token = getToken()
                if (url.isBlank() || token.isBlank()) return@withContext emptyList()
                val start = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toString()
                val request = Request.Builder()
                    .url("$url/api/history/period/$start?filter_entity_id=$entityId&minimal_response=1&significant_changes_only=1")
                    .header("Authorization", "Bearer $token")
                    .build()
                val text = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else response.body?.string()
                } ?: return@withContext emptyList()
                val root = org.json.JSONArray(text)
                val entries = mutableListOf<com.walker.walkerinfo.model.TimelineEntry>()
                var previousState: String? = null
                for (g in 0 until root.length()) {
                    val group = root.optJSONArray(g) ?: continue
                    for (i in 0 until group.length()) {
                        val item = group.optJSONObject(i) ?: continue
                        if (item.optString("entity_id") != entityId) continue
                        val state = item.optString("state")
                        val millis = runCatching { java.time.Instant.parse(item.optString("last_changed")).toEpochMilli() }.getOrNull() ?: continue
                        if (state.isNotBlank() && state != "unknown" && state != "unavailable" && state != previousState) {
                            entries += com.walker.walkerinfo.model.TimelineEntry(state, millis)
                            previousState = state
                        }
                    }
                }
                // Drop the history API's first record when it's just the state
                // carried over at midnight ("not_home 12:00 AM") — not a real
                // transition today.
                val dayStartMillis = runCatching { java.time.Instant.parse(start).toEpochMilli() }.getOrDefault(0L)
                entries.sortedBy { it.epochMillis }
                    .filterIndexed { index, entry -> index > 0 || entry.epochMillis > dayStartMillis + 60_000 }
            } catch (e: Exception) {
                emptyList()
            }
        }
    private var hourlyForecast: List<WeatherForecastEntry> = emptyList()
    private var dailyForecast: List<WeatherForecastEntry> = emptyList()
    private var forecastLoading = false
    private var forecastError: String? = null
    // True while a forecast fetch (including retries) is running; only touched under synchronized(states).
    private var forecastInFlight = false
    // Bumped on every new fetch and on connect/disconnect so a stale fetch thread can abandon its results.
    private var forecastRunId = 0
    // Last known availability of weather.pirateweather, to refetch forecasts when it recovers.
    private var weatherWasUnavailable = false
    // Fresh Walker Climate provider snapshot (preferred weather source when
    // <3h old, so Walker Info doesn't also draw weather data from the internet).
    @Volatile private var climateSnapshot: PirateWeatherData? = null
    @Volatile private var climateFetchedAtMs: Long = 0L
    private val sendLock = Any()
    @Volatile private var lastWsMessageAt = 0L
    @Volatile private var forecastLastFetchAt = 0L
    @Volatile private var forecastLastResult = "Not fetched yet"
    private val _waste = MutableStateFlow<List<WastePickup>>(emptyList())
    val waste: StateFlow<List<WastePickup>> = _waste
    private val _climateWeek = MutableStateFlow<List<ClimateRuntimeDay>>(emptyList())
    val climateWeek: StateFlow<List<ClimateRuntimeDay>> = _climateWeek

    init {
        // After all StateFlow properties above are initialized (init blocks
        // and property initializers run in declaration order) — calling
        // loadCache() earlier threw on the uninitialized flows and the
        // surrounding runCatching silently discarded the whole cache, so
        // cold starts showed no cached data until HA reconnected.
        loadCache()
    }

    fun getUrl(): String = prefs.getString("url", "") ?: ""
    fun getToken(): String = prefs.getString("token", "") ?: ""

    // Diagnostics (menu → Diagnostics). Never exposes the token.
    fun diagnosticsLastMessageAt(): Long = lastWsMessageAt
    fun diagnosticsForecastAt(): Long = forecastLastFetchAt
    fun diagnosticsForecastResult(): String = forecastLastResult
    fun diagnosticsStateCount(): Int = synchronized(states) { states.size }
    fun diagnosticsReconnectAttempt(): Int = reconnectAttempt

    fun saveCredentials(url: String, token: String) {
        prefs.edit().putString("url", url.trim().trimEnd('/')).putString("token", token.trim()).apply()
    }

    fun connect(onStatus: (String) -> Unit) {
        shouldReconnect = true
        reconnectAttempt = 0
        cancelScheduledReconnect()
        synchronized(states) {
            // Invalidate any forecast fetch still running for the old connection.
            forecastRunId++
            forecastInFlight = false
            forecastLoading = false
        }
        connectionGeneration++
        socket?.cancel()
        socket = null
        openSocket(onStatus)
    }

    private fun openSocket(onStatus: (String) -> Unit) {
        val baseUrl = getUrl()
        val token = getToken()
        if (baseUrl.isBlank() || token.isBlank()) {
            shouldReconnect = false
            onStatus("Set up Home Assistant in the menu")
            return
        }

        val generation = ++connectionGeneration
        nextId = 1
        try {
            val wsUrl = baseUrl.replace(Regex("^http"), "ws") + "/api/websocket"
            val request = Request.Builder().url(wsUrl).build()
            socket = client.newWebSocket(request, object : WebSocketListener() {
                private fun isCurrentConnection() = generation == connectionGeneration

                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (isCurrentConnection()) onStatus("Connecting to Home Assistant…")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!isCurrentConnection()) return
                    lastWsMessageAt = System.currentTimeMillis()
                    val message = JSONObject(text)
                    when (message.optString("type")) {
                        "auth_required" -> webSocket.send(JSONObject().apply {
                            put("type", "auth")
                            put("access_token", token)
                        }.toString())

                        "auth_ok" -> {
                            reconnectAttempt = 0
                            hasConnectedOnce = true
                            onStatus("Connected")
                            webSocket.send(JSONObject().apply {
                                put("id", nextId++)
                                put("type", "subscribe_events")
                                put("event_type", "state_changed")
                            }.toString())
                            webSocket.send(JSONObject().apply {
                                put("id", nextId++)
                                put("type", "get_states")
                            }.toString())
                            refreshWeatherForecasts()
                        }

                        "result" -> {
                            val result = message.opt("result")
                            if (result is JSONArray) parseStates(result)
                        }

                        "event" -> {
                            val data = message.optJSONObject("event")?.optJSONObject("data") ?: return
                            val newState = data.optJSONObject("new_state")
                            val entityId = data.optString("entity_id")
                            if (newState == null) removeState(entityId) else updateState(entityId, newState)
                        }

                        "auth_invalid" -> {
                            shouldReconnect = false
                            cancelScheduledReconnect()
                            onStatus("Invalid access token. Update it in Home Assistant settings.")
                            webSocket.close(1000, "invalid access token")
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!isCurrentConnection()) return
                    socket = null
                    val friendlyReason = when (t) {
                        is java.net.UnknownHostException -> "waiting for network/DNS"
                        is java.net.SocketTimeoutException -> "connection timed out"
                        is java.net.ConnectException -> "couldn't reach Home Assistant"
                        else -> t.message ?: "connection error"
                    }
                    scheduleReconnect(generation, onStatus, friendlyReason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!isCurrentConnection()) return
                    socket = null
                    if (shouldReconnect) scheduleReconnect(generation, onStatus, "connection closed")
                }
            })
        } catch (e: Exception) {
            shouldReconnect = false
            onStatus("Could not connect: ${e.message ?: "check the HA URL"}")
        }
    }

    private fun scheduleReconnect(generation: Int, onStatus: (String) -> Unit, reason: String) {
        if (!shouldReconnect || generation != connectionGeneration) return
        cancelScheduledReconnect()
        val attemptIndex = reconnectAttempt
        val delaySeconds = reconnectDelaysSeconds[
            attemptIndex.coerceAtMost(reconnectDelaysSeconds.lastIndex)
        ]
        reconnectAttempt++
        // Before the first successful connection in this process, early
        // failures are almost always the network/DNS still waking up at
        // launch — report "Connecting…" instead of an alarming lost message.
        if (!hasConnectedOnce && attemptIndex < 2) {
            onStatus("Connecting to Home Assistant…")
        } else {
            onStatus("Connection lost ($reason). Retrying in ${delaySeconds}s…")
        }
        val retry = Runnable {
            reconnectRunnable = null
            if (shouldReconnect && generation == connectionGeneration) openSocket(onStatus)
        }
        reconnectRunnable = retry
        reconnectHandler.postDelayed(retry, delaySeconds * 1000)
    }

    private fun cancelScheduledReconnect() {
        reconnectRunnable?.let(reconnectHandler::removeCallbacks)
        reconnectRunnable = null
    }

    fun disconnect() {
        shouldReconnect = false
        cancelScheduledReconnect()
        synchronized(states) {
            // Invalidate any forecast fetch still running for the old connection.
            forecastRunId++
            forecastInFlight = false
            forecastLoading = false
        }
        connectionGeneration++
        socket?.close(1000, "closed by user")
        socket = null
    }

    private fun parseStates(array: JSONArray) {
        synchronized(states) {
            states.clear()
            for (i in 0 until array.length()) {
                val state = array.optJSONObject(i) ?: continue
                val entityId = state.optString("entity_id")
                if (isRelevant(entityId)) states[entityId] = state
            }
            publishPeople()
            publishWeather()
            publishHouse()
            publishWaste()
        }
    }

    private fun updateState(entityId: String, state: JSONObject) {
        if (!isRelevant(entityId)) return
        synchronized(states) {
            states[entityId] = state
            publishPeople()
            publishWeather()
            publishHouse()
            publishWaste()
            publishCameras()
        }
    }

    private fun removeState(entityId: String) {
        if (!isRelevant(entityId)) return
        synchronized(states) {
            states.remove(entityId)
            publishPeople()
            publishWeather()
            publishHouse()
            publishWaste()
            publishCameras()
        }
    }

    private fun isRelevant(entityId: String): Boolean =
        entityId.startsWith("person.") ||
            entityId.startsWith("camera.") ||
            entityId == "zone.home" ||
            entityId.startsWith("device_tracker.") ||
            entityId.startsWith("input_text.") && entityId.endsWith("_location_history") ||
            entityId.startsWith("sensor.") && entityId.endsWith("_last_changed") ||
            entityId.startsWith("sensor.") && (entityId.endsWith("_battery") || entityId.endsWith("_battery_level") || entityId.contains("_battery_")) ||
            entityId == "weather.pirateweather" ||
            entityId.startsWith("sensor.waste_collection_schedule") ||
            entityId.startsWith("sensor.pirateweather_") ||
            houseGroup(entityId) != null

    private fun publishPeople() {
        val personStates = states.values
            .filter { it.optString("entity_id").startsWith("person.") }
            .sortedBy { it.optJSONObject("attributes")?.optString("friendly_name")?.lowercase(Locale.ROOT) ?: "" }

        val homeAttrs = states["zone.home"]?.optJSONObject("attributes")
        val homeLatitude = homeAttrs?.opt("latitude")?.toString()?.toDoubleOrNull()
        val homeLongitude = homeAttrs?.opt("longitude")?.toString()?.toDoubleOrNull()

        _people.value = personStates.map { state ->
            val entityId = state.optString("entity_id")
            val attributes = state.optJSONObject("attributes") ?: JSONObject()
            val friendlyName = attributes.optString("friendly_name", entityId.removePrefix("person."))
            val helperSlugs = listOf(entityId.removePrefix("person."), slugify(friendlyName)).distinct()
            val historyState = helperSlugs.firstNotNullOfOrNull { slug -> states["input_text.${slug}_location_history"] }
            val lastChangedState = helperSlugs.firstNotNullOfOrNull { slug -> states["sensor.${slug}_last_changed"] }
            val history = historyState?.optString("state")
                ?.takeUnless { it.isBlank() || it == "unknown" || it == "unavailable" }
                .orEmpty()
            val changedAt = lastChangedState?.optString("state")
                ?.takeUnless { it.isBlank() || it == "unknown" || it == "unavailable" }
                ?: state.optString("last_changed").takeUnless { it.isBlank() || it == "unknown" || it == "unavailable" }
            val latitude = attributes.opt("latitude")?.toString()?.toDoubleOrNull()
            val longitude = attributes.opt("longitude")?.toString()?.toDoubleOrNull()
            PersonLocation(
                entityId = entityId,
                friendlyName = friendlyName,
                state = state.optString("state"),
                latitude = latitude,
                longitude = longitude,
                locationHistory = history,
                lastChanged = changedAt,
                batteryLevel = batteryLevelFor(attributes, helperSlugs),
                distanceKmFromHome = distanceFromHomeKm(latitude, longitude),
                homeLatitude = homeLatitude,
                homeLongitude = homeLongitude
            )
        }
        // Keep the background arrival-watch worker's person list current.
        try {
            val watchPrefs = appContext.getSharedPreferences("arrival_watch", Context.MODE_PRIVATE)
            val editor = watchPrefs.edit()
            editor.putStringSet("person_ids", _people.value.map { it.entityId }.toSet())
            _people.value.forEach { editor.putString("name_${it.entityId}", it.friendlyName) }
            editor.apply()
        } catch (e: Exception) { }
        saveCacheIfChanged()
    }


    /** Best-effort phone battery for a person: direct attribute, then HA mobile-app
     *  battery sensors matched by the person's/device-tracker's slug. */
    private fun batteryLevelFor(attributes: JSONObject, helperSlugs: List<String>): Int? {
        attributes.opt("battery_level")?.toString()?.toDoubleOrNull()?.let { return it.toInt() }
        attributes.opt("battery")?.toString()?.toDoubleOrNull()?.let { return it.toInt() }
        val slugs = mutableListOf<String>()
        slugs += helperSlugs
        attributes.optJSONArray("device_trackers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val trackerId = arr.optString(i)
                slugs += trackerId.substringAfter('.')
                val trackerAttrs = states[trackerId]?.optJSONObject("attributes")
                trackerAttrs?.opt("battery_level")?.toString()?.toDoubleOrNull()?.let { return it.toInt() }
                trackerAttrs?.opt("battery")?.toString()?.toDoubleOrNull()?.let { return it.toInt() }
            }
        }
        slugs += states.keys.filter { it.startsWith("device_tracker.") }
            .map { it.removePrefix("device_tracker.") }
            .filter { slug -> helperSlugs.any { slug.contains(it) || it.contains(slug) } }
        val patterns = listOf(
            { s: String -> "sensor.${s}_battery" },
            { s: String -> "sensor.${s}_battery_level" },
            { s: String -> "sensor.${s}_phone_battery" },
            { s: String -> "sensor.battery_${s}" }
        )
        for (slug in slugs.distinct()) {
            for (pattern in patterns) {
                val value = states[pattern(slug)]?.optString("state")?.toDoubleOrNull() ?: continue
                if (value in 0.0..100.0) return value.toInt()
            }
        }
        return null
    }

    private fun distanceFromHomeKm(latitude: Double?, longitude: Double?): Double? {
        if (latitude == null || longitude == null) return null
        val homeAttrs = states["zone.home"]?.optJSONObject("attributes") ?: return null
        val homeLat = homeAttrs.opt("latitude")?.toString()?.toDoubleOrNull() ?: return null
        val homeLon = homeAttrs.opt("longitude")?.toString()?.toDoubleOrNull() ?: return null
        val dLat = Math.toRadians(latitude - homeLat)
        val dLon = Math.toRadians(longitude - homeLon)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(homeLat)) * cos(Math.toRadians(latitude)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * 6371.0 * asin(sqrt(a))
    }

    private fun houseGroup(entityId: String): String? {
        if (entityId.contains("pirateweather")) return null
        return when {
            entityId.contains("smoke") -> "Smoke & CO (X-Sense)"
            entityId.startsWith("binary_sensor.") &&
                (entityId.contains("leak") || entityId.contains("moisture")) -> "Water & leaks"
            entityId.startsWith("lock.") ||
                entityId == "sensor.locks" ||
                entityId == "sensor.door_door_open_closed" ||
                entityId.contains("door_lock") ||
                (entityId.startsWith("binary_sensor.") &&
                    (entityId.contains("door") || entityId.contains("opening")) &&
                    !entityId.contains("battery")) -> "Doors & locks"
            entityId.startsWith("climate.") ||
                entityId.contains("heating_today") || entityId.contains("cooling_today") -> "Climate"
            entityId.endsWith("battery") || entityId.endsWith("battery_low") -> "Batteries"
            entityId.startsWith("binary_sensor.") &&
                entityId.contains("motion") &&
                !entityId.contains("occupancy") &&
                !entityId.endsWith("_t") &&
                !entityId.contains("wyze_cam") -> "Motion"
            else -> null
        }
    }

    private fun publishHouse() {
        val groupOrder = listOf(
            "Smoke & CO (X-Sense)", "Climate", "Doors & locks",
            "Water & leaks", "Batteries", "Motion"
        )
        _house.value = states.values.mapNotNull { state ->
            val entityId = state.optString("entity_id")
            val group = houseGroup(entityId) ?: return@mapNotNull null
            val attributes = state.optJSONObject("attributes") ?: JSONObject()
            val name = attributes.optString(
                "friendly_name",
                formatLabel(entityId.substringAfter('.'))
            )
            val extraInfo = if (group == "Climate") climateExtraInfo(attributes) else ""
            HouseStatusItem(
                entityId = entityId,
                name = name,
                state = state.optString("state"),
                unit = attributes.optString("unit_of_measurement"),
                group = group,
                lastChanged = state.optString("last_changed").takeIf { it.isNotBlank() && it != "unknown" },
                extraInfo = extraInfo,
                currentTemperature = if (group == "Climate") attributes.opt("current_temperature")?.toString()?.toDoubleOrNull() else null,
                targetTemperature = if (group == "Climate") attributes.opt("temperature")?.toString()?.toDoubleOrNull() else null,
                targetTempHigh = if (group == "Climate") attributes.opt("target_temp_high")?.toString()?.toDoubleOrNull() else null,
                targetTempLow = if (group == "Climate") attributes.opt("target_temp_low")?.toString()?.toDoubleOrNull() else null,
                temperatureUnit = if (group == "Climate") attributes.optString("temperature_unit") else ""
            )
        }.sortedWith(
            compareBy<HouseStatusItem> { groupOrder.indexOf(it.group) }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
        // Keep the door-open worker's entity list current (contacts only, no locks).
        try {
            val doorIds = _house.value
                .filter { it.group == "Doors & locks" && (it.entityId.startsWith("binary_sensor.") || it.entityId == "sensor.door_door_open_closed") }
                .map { it.entityId }.toSet()
            if (doorIds.isNotEmpty()) {
                appContext.getSharedPreferences("door_alerts", Context.MODE_PRIVATE)
                    .edit().putStringSet("door_entity_ids", doorIds).apply()
            }
        } catch (e: Exception) { }
        // Snapshot today's Ecobee runtimes and build the rolling 7-day view.
        try {
            val runtimePrefs = appContext.getSharedPreferences("climate_runtime", Context.MODE_PRIVATE)
            val heating = states["sensor.heating_today"]?.optString("state")?.toDoubleOrNull()
            val cooling = states["sensor.cooling_today"]?.optString("state")?.toDoubleOrNull()
            val today = java.time.LocalDate.now()
            if (heating != null && cooling != null) {
                runtimePrefs.edit().putString(today.toString(), "$heating|$cooling").apply()
            }
            _climateWeek.value = (6 downTo 0).map { offset ->
                val date = today.minusDays(offset.toLong())
                val stored = runtimePrefs.getString(date.toString(), null)?.split("|")
                val h = if (date == today && heating != null) heating else stored?.getOrNull(0)?.toDoubleOrNull() ?: 0.0
                val c = if (date == today && cooling != null) cooling else stored?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                ClimateRuntimeDay(dateIso = date.toString(), heatingHours = h, coolingHours = c)
            }
        } catch (e: Exception) { }
        saveCacheIfChanged()
    }

    private fun climateExtraInfo(attributes: JSONObject): String {
        val unit = attributes.optString("temperature_unit")
        val parts = mutableListOf<String>()
        attributes.opt("current_temperature")?.let { parts.add("Current $it$unit") }
        attributes.opt("temperature")?.let { parts.add("Target $it$unit") }
        attributes.optString("hvac_action").takeIf { it.isNotBlank() }?.let { parts.add(it.replace('_', ' ')) }
        attributes.opt("humidity")?.let { parts.add("Humidity $it%") }
        return parts.joinToString(" · ")
    }

    /** Next Garbage/Recycling pickups from the Waste Collection Schedule sensor
     *  (attributes map ISO dates to labels, e.g. "2026-12-22" -> "Recycling pickup, GreenBin"). */
    private fun publishWaste() {
        val attributes = states["sensor.waste_collection_schedule_waste_schedule"]
            ?.optJSONObject("attributes") ?: JSONObject()
        val today = java.time.LocalDate.now()
        val entries = mutableListOf<Pair<java.time.LocalDate, String>>()
        val keys = attributes.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val date = runCatching { java.time.LocalDate.parse(key) }.getOrNull() ?: continue
            if (date.isBefore(today)) continue
            val label = attributes.optString(key)
            if (label.isNotBlank()) entries += date to label
        }
        entries.sortBy { it.first }
        // Next pickup per kind only (soonest Garbage, soonest Recycling, …),
        // chronologically — no repeats of the same kind in the list.
        val pickups = entries.map { (date, label) ->
            val kind = when {
                label.contains("Recycling", ignoreCase = true) -> "Recycling"
                label.contains("Garbage", ignoreCase = true) -> "Garbage"
                else -> label.substringBefore(",").trim().removeSuffix(" pickup").trim().ifBlank { label }
            }
            WastePickup(
                label = label,
                kind = kind,
                dateIso = date.toString(),
                daysUntil = java.time.temporal.ChronoUnit.DAYS.between(today, date).toInt()
            )
        }
        _waste.value = pickups.distinctBy { it.kind }.take(3)
        saveCacheIfChanged()
    }

    private fun publishWeather() {
        val weatherState = states["weather.pirateweather"]
        val attributes = weatherState?.optJSONObject("attributes") ?: JSONObject()
        val units = mapOf(
            "temperature" to attributes.optString("temperature_unit"),
            "apparent_temperature" to attributes.optString("temperature_unit"),
            "dew_point" to attributes.optString("temperature_unit"),
            "wind_speed" to attributes.optString("wind_speed_unit"),
            "wind_gust_speed" to attributes.optString("wind_speed_unit"),
            "pressure" to attributes.optString("pressure_unit"),
            "visibility" to attributes.optString("visibility_unit"),
            "precipitation" to attributes.optString("precipitation_unit")
        )
        val metadata = setOf(
            "friendly_name", "icon", "supported_features", "attribution", "forecast",
            "temperature_unit", "wind_speed_unit", "pressure_unit", "visibility_unit", "precipitation_unit"
        )
        val currentFields = attributes.keys().asSequence()
            .filterNot { it in metadata }
            .mapNotNull { key ->
                val value = jsonValue(attributes.opt(key)) ?: return@mapNotNull null
                WeatherField(formatLabel(key), value, units[key].orEmpty())
            }
            .toList()
        val sensors = states.values
            .filter { it.optString("entity_id").startsWith("sensor.pirateweather_") }
            .map { sensorState ->
                val sensorAttributes = sensorState.optJSONObject("attributes") ?: JSONObject()
                val entityId = sensorState.optString("entity_id")
                PirateWeatherSensor(
                    entityId = entityId,
                    name = sensorAttributes.optString("friendly_name", formatLabel(entityId.removePrefix("sensor.pirateweather_"))),
                    value = sensorState.optString("state"),
                    unit = sensorAttributes.optString("unit_of_measurement")
                )
            }
            .sortedBy { it.entityId }
        val alertsAttributes = states["sensor.pirateweather_alerts"]?.optJSONObject("attributes")
        val alerts = alertsAttributes?.keys()?.asSequence()
            ?.filter { it.startsWith("alert_") }
            ?.mapNotNull { jsonValue(alertsAttributes.opt(it)) }
            ?.filter { it.isNotBlank() && it != "unknown" && it != "unavailable" }
            ?.toList()
            .orEmpty()

        val available = weatherState != null && weatherState.optString("state") !in setOf("unknown", "unavailable")
        val homeAttrs = states["zone.home"]?.optJSONObject("attributes")
        val radarLatitude = homeAttrs?.opt("latitude")?.toString()?.toDoubleOrNull()
            ?: attributes.opt("latitude")?.toString()?.toDoubleOrNull()
        val radarLongitude = homeAttrs?.opt("longitude")?.toString()?.toDoubleOrNull()
            ?: attributes.opt("longitude")?.toString()?.toDoubleOrNull()
        val haData = PirateWeatherData(
            available = available,
            condition = weatherState?.optString("state").orEmpty(),
            currentFields = currentFields,
            sensors = sensors,
            alerts = alerts,
            hourlyForecast = hourlyForecast,
            dailyForecast = dailyForecast,
            updatedAt = weatherState?.optString("last_updated"),
            latitude = radarLatitude,
            longitude = radarLongitude,
            forecastLoading = forecastLoading,
            forecastError = forecastError
        )
        // Prefer fresh Walker Climate data when available (keeps Walker Info
        // from also drawing weather from the internet); HA remains fallback.
        val climate = climateSnapshot
        _weather.value = if (climate != null && climateFetchedAtMs > 0 &&
            System.currentTimeMillis() - climateFetchedAtMs < 3 * 3600_000L
        ) {
            climate.copy(
                latitude = radarLatitude ?: climate.latitude,
                longitude = radarLongitude ?: climate.longitude
            )
        } else {
            haData
        }
        saveCacheIfChanged()
        // HA returns 500 for weather.get_forecasts while weather.pirateweather is
        // unavailable, so refetch as soon as the entity comes back. Callers hold
        // synchronized(states); refreshWeatherForecasts re-acquires it (reentrant).
        if (available && weatherWasUnavailable) {
            weatherWasUnavailable = false
            refreshWeatherForecasts()
        } else if (!available) {
            weatherWasUnavailable = true
        }
    }

    /** Fetch Walker Climate's shared weather payload (current/hourly/daily/alerts),
     *  or null when Climate isn't installed or its cache is stale (>3h). */
    private fun tryFetchClimateWeather(): Pair<PirateWeatherData, Long>? {
        val jsonText = runCatching {
            appContext.contentResolver.call(
                android.net.Uri.parse("content://com.walker.walkerclimate.weather"),
                "weather_json", null, null
            )?.getString("json")
        }.getOrNull() ?: return null
        if (jsonText.isBlank() || jsonText == "{}") return null
        return parseClimateWeather(jsonText)
    }

    private fun parseClimateWeather(text: String): Pair<PirateWeatherData, Long>? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (!root.has("currently")) return null
        val fetchedAt = root.optLong("fetchedAt", 0L)
        if (fetchedAt <= 0 || System.currentTimeMillis() - fetchedAt > 3 * 3600_000L) return null
        val units = root.optString("units", "si")
        val tempUnit = if (units == "us") "°F" else "°C"
        val windUnit = when (units) { "us", "uk2" -> "mph"; "ca" -> "km/h"; else -> "m/s" }
        val distUnit = if (units == "us" || units == "uk2") "mi" else "km"
        val precipUnit = if (units == "us") "in" else "mm"
        val cur = root.optJSONObject("currently") ?: return null
        fun numOf(o: JSONObject, key: String): Double? = o.opt(key)?.toString()?.toDoubleOrNull()
        fun pctOf(o: JSONObject, key: String): Double? =
            numOf(o, key)?.let { if (it <= 1.0) it * 100.0 else it }

        val currentFields = mutableListOf<WeatherField>()
        numOf(cur, "temperature")?.let { currentFields += WeatherField("Temperature", it.toString(), tempUnit) }
        numOf(cur, "apparentTemperature")?.let { currentFields += WeatherField("Apparent temperature", it.toString(), tempUnit) }
        pctOf(cur, "humidity")?.let { currentFields += WeatherField("Humidity", it.toString(), "%") }
        numOf(cur, "windSpeed")?.let { currentFields += WeatherField("Wind speed", it.toString(), windUnit) }
        numOf(cur, "windGust")?.let { currentFields += WeatherField("Wind gust", it.toString(), windUnit) }
        numOf(cur, "windBearing")?.let { currentFields += WeatherField("Wind bearing", it.toString(), "°") }
        numOf(cur, "dewPoint")?.let { currentFields += WeatherField("Dew point", it.toString(), tempUnit) }
        numOf(cur, "pressure")?.let { currentFields += WeatherField("Pressure", it.toString(), "hPa") }
        numOf(cur, "visibility")?.let { currentFields += WeatherField("Visibility", it.toString(), distUnit) }
        pctOf(cur, "cloudCover")?.let { currentFields += WeatherField("Cloud cover", it.toString(), "%") }
        numOf(cur, "uvIndex")?.let { currentFields += WeatherField("UV index", it.toString()) }
        numOf(cur, "precipIntensity")?.let { currentFields += WeatherField("Precipitation", it.toString(), precipUnit) }
        pctOf(cur, "precipProbability")?.let { currentFields += WeatherField("Precipitation chance", it.toString(), "%") }

        fun hourlyFields(o: JSONObject): List<WeatherField> = buildList {
            numOf(o, "temperature")?.let { add(WeatherField("Temperature", it.toString(), tempUnit)) }
            numOf(o, "apparentTemperature")?.let { add(WeatherField("Apparent temperature", it.toString(), tempUnit)) }
            numOf(o, "precipProbability")?.let { add(WeatherField("Precipitation probability", it.toString())) }
            numOf(o, "precipIntensity")?.let { add(WeatherField("Precipitation", it.toString(), precipUnit)) }
            numOf(o, "windSpeed")?.let { add(WeatherField("Wind speed", it.toString(), windUnit)) }
            numOf(o, "windGust")?.let { add(WeatherField("Wind gust", it.toString(), windUnit)) }
            pctOf(o, "humidity")?.let { add(WeatherField("Humidity", it.toString(), "%")) }
            numOf(o, "uvIndex")?.let { add(WeatherField("UV index", it.toString())) }
            numOf(o, "dewPoint")?.let { add(WeatherField("Dew point", it.toString(), tempUnit)) }
            numOf(o, "pressure")?.let { add(WeatherField("Pressure", it.toString(), "hPa")) }
        }
        fun dailyFields(o: JSONObject): List<WeatherField> = buildList {
            numOf(o, "tempHigh")?.let { add(WeatherField("Temperature", it.toString(), tempUnit)) }
            numOf(o, "tempLow")?.let { add(WeatherField("Templow", it.toString(), tempUnit)) }
            numOf(o, "precipProbability")?.let { add(WeatherField("Precipitation probability", it.toString())) }
            numOf(o, "precipAccumulation")?.let { add(WeatherField("Precipitation", it.toString(), precipUnit)) }
            numOf(o, "windSpeed")?.let { add(WeatherField("Wind speed", it.toString(), windUnit)) }
            pctOf(o, "humidity")?.let { add(WeatherField("Humidity", it.toString(), "%")) }
            numOf(o, "uvIndex")?.let { add(WeatherField("UV index", it.toString())) }
        }

        val hourlyForecast = mutableListOf<WeatherForecastEntry>()
        val hourlyArr = root.optJSONArray("hourly")
        if (hourlyArr != null) {
            for (i in 0 until hourlyArr.length()) {
                val o = hourlyArr.optJSONObject(i) ?: continue
                val epoch = o.optLong("epoch", 0L)
                if (epoch <= 0) continue
                hourlyForecast += WeatherForecastEntry(
                    dateTime = java.time.Instant.ofEpochSecond(epoch).toString(),
                    condition = o.optString("icon").ifBlank { null },
                    fields = hourlyFields(o)
                )
            }
        }
        val dailyForecast = mutableListOf<WeatherForecastEntry>()
        val dailyArr = root.optJSONArray("daily")
        if (dailyArr != null) {
            for (i in 0 until dailyArr.length()) {
                val o = dailyArr.optJSONObject(i) ?: continue
                val epoch = o.optLong("epoch", 0L)
                if (epoch <= 0) continue
                dailyForecast += WeatherForecastEntry(
                    dateTime = java.time.Instant.ofEpochSecond(epoch).toString(),
                    condition = o.optString("icon").ifBlank { null },
                    fields = dailyFields(o)
                )
            }
        }

        val sensors = mutableListOf<PirateWeatherSensor>()
        currentFields.forEach { field ->
            sensors += PirateWeatherSensor(
                entityId = "climate.${field.label.lowercase().replace(' ', '_')}",
                name = field.label,
                value = field.value,
                unit = field.unit
            )
        }
        dailyArr?.optJSONObject(0)?.let { today ->
            fun dnum(key: String): Double? = today.opt(key)?.toString()?.toDoubleOrNull()
            dnum("tempHigh")?.let { sensors += PirateWeatherSensor("climate.daytime_high_temperature_0d", "Daytime high", it.toString(), tempUnit) }
            dnum("tempLow")?.let { sensors += PirateWeatherSensor("climate.overnight_low_temperature_0d", "Overnight low", it.toString(), tempUnit) }
            dnum("precipProbability")?.let { p ->
                sensors += PirateWeatherSensor(
                    "climate.precipitation_probability_0d", "Precipitation probability",
                    (if (p <= 1.0) p * 100.0 else p).toString(), "%"
                )
            }
            dnum("windSpeed")?.let { sensors += PirateWeatherSensor("climate.wind_speed_0d", "Wind speed", it.toString(), windUnit) }
            dnum("uvIndex")?.let { sensors += PirateWeatherSensor("climate.uv_index_0d", "UV index", it.toString()) }
            val sunrise = today.optLong("sunriseEpoch", 0L)
            if (sunrise > 0) {
                sensors += PirateWeatherSensor(
                    "climate.sunrise_0d", "Sunrise",
                    java.time.Instant.ofEpochSecond(sunrise).toString(), ""
                )
            }
            val sunset = today.optLong("sunsetEpoch", 0L)
            if (sunset > 0) {
                sensors += PirateWeatherSensor(
                    "climate.sunset_0d", "Sunset",
                    java.time.Instant.ofEpochSecond(sunset).toString(), ""
                )
            }
        }

        val alerts = mutableListOf<String>()
        val alertsArr = root.optJSONArray("alerts")
        if (alertsArr != null) {
            val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE h:mm a", java.util.Locale.getDefault())
                .withZone(java.time.ZoneId.systemDefault())
            for (i in 0 until alertsArr.length()) {
                val a = alertsArr.optJSONObject(i) ?: continue
                val title = a.optString("title").ifBlank { continue }
                val severity = a.optString("severity")
                val start = a.optLong("startEpoch", 0L)
                val end = a.optLong("endEpoch", 0L)
                val window = if (start > 0 && end > 0) {
                    " (${fmt.format(java.time.Instant.ofEpochSecond(start))} – ${fmt.format(java.time.Instant.ofEpochSecond(end))})"
                } else {
                    ""
                }
                val desc = a.optString("description")
                alerts += "⚠️ $title${if (severity.isNotBlank()) " ($severity)" else ""}$window${if (desc.isNotBlank()) " — $desc" else ""}"
            }
        }

        val data = PirateWeatherData(
            available = numOf(cur, "temperature") != null,
            condition = cur.optString("icon"),
            currentFields = currentFields,
            sensors = sensors,
            alerts = alerts,
            hourlyForecast = hourlyForecast,
            dailyForecast = dailyForecast,
            updatedAt = java.time.Instant.ofEpochMilli(fetchedAt).toString(),
            latitude = if (root.has("latitude")) root.optDouble("latitude") else null,
            longitude = if (root.has("longitude")) root.optDouble("longitude") else null,
            forecastLoading = false,
            forecastError = null
        )
        return data to fetchedAt
    }

    fun refreshWeatherForecasts() {
        val baseUrl = getUrl()
        val token = getToken()
        if (baseUrl.isBlank() || token.isBlank()) return
        val runId: Int
        synchronized(states) {
            if (forecastInFlight) return
            forecastInFlight = true
            forecastLoading = true
            forecastError = null
            runId = ++forecastRunId
            publishWeather()
        }
        Thread {
            // Preferred source: Walker Climate's shared cache (fresh <3h), so
            // Walker Info doesn't also draw weather from the internet. Falls
            // through to the HA forecast service below when unavailable/stale.
            val climateData = tryFetchClimateWeather()
            if (climateData != null) {
                synchronized(states) {
                    if (runId == forecastRunId) {
                        climateSnapshot = climateData.first
                        climateFetchedAtMs = climateData.second
                        forecastInFlight = false
                        forecastLoading = false
                        forecastError = null
                        publishWeather()
                    }
                }
                return@Thread
            }
            var hourlyResult: Pair<List<WeatherForecastEntry>, String?>? = null
            var dailyResult: Pair<List<WeatherForecastEntry>, String?>? = null
            // Retry failed types only. Short backoff covers HA still starting up;
            // publishWeather refetches when the entity leaves "unavailable" again.
            val retryDelaysMs = listOf(5_000L, 20_000L)
            var attempt = 0
            var aborted = false
            while (true) {
                synchronized(states) { aborted = runId != forecastRunId }
                if (aborted) break
                if (hourlyResult == null || hourlyResult?.second != null) {
                    hourlyResult = fetchForecast(baseUrl, token, "hourly")
                }
                if (dailyResult == null || dailyResult?.second != null) {
                    dailyResult = fetchForecast(baseUrl, token, "daily")
                }
                if (hourlyResult?.second == null && dailyResult?.second == null) break
                if (attempt >= retryDelaysMs.size) break
                try {
                    Thread.sleep(retryDelaysMs[attempt])
                } catch (e: InterruptedException) {
                    break
                }
                attempt++
            }
            if (!aborted) {
                synchronized(states) {
                    if (runId == forecastRunId) {
                        // Keep the previous forecast for any type that failed.
                        hourlyResult?.let { (entries, error) -> if (error == null) hourlyForecast = entries }
                        dailyResult?.let { (entries, error) -> if (error == null) dailyForecast = entries }
                        val errorText = listOfNotNull(hourlyResult?.second, dailyResult?.second)
                            .distinct().joinToString("; ")
                        forecastError = when {
                            errorText.isBlank() -> null
                            hourlyForecast.isNotEmpty() || dailyForecast.isNotEmpty() ->
                                "$errorText (previous forecast kept)"
                            else -> errorText
                        }
                        forecastLoading = false
                        forecastInFlight = false
                        forecastLastFetchAt = System.currentTimeMillis()
                        forecastLastResult = if (errorText.isBlank()) {
                            "OK — hourly ${hourlyForecast.size}, daily ${dailyForecast.size}"
                        } else {
                            errorText
                        }
                        publishWeather()
                    }
                }
            }
        }.start()
    }

    /** Set a climate entity's target temperature via the HA websocket.
     *  [temperature] is in the entity's currently displayed unit scale. */
    fun setClimateTemperature(entityId: String, temperature: Double) {
        sendClimateService(JSONObject().apply {
            put("entity_id", entityId)
            put("temperature", temperature)
        })
    }

    /** Heat-cool (auto) mode: set both range bounds, preserving the spread. */
    fun setClimateTemperatureRange(entityId: String, high: Double, low: Double) {
        sendClimateService(JSONObject().apply {
            put("entity_id", entityId)
            put("target_temp_high", high)
            put("target_temp_low", low)
        })
    }

    private fun sendClimateService(serviceData: JSONObject) {
        val payload = JSONObject().apply {
            synchronized(sendLock) { put("id", nextId++) }
            put("type", "call_service")
            put("domain", "climate")
            put("service", "set_temperature")
            put("service_data", serviceData)
        }
        synchronized(sendLock) { socket?.send(payload.toString()) }
    }

    private fun fetchForecast(baseUrl: String, token: String, type: String): Pair<List<WeatherForecastEntry>, String?> {
        return try {
            val payload = JSONObject().apply {
                put("entity_id", "weather.pirateweather")
                put("type", type)
            }
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url("$baseUrl/api/services/weather/get_forecasts?return_response")
                .header("Authorization", "Bearer $token")
                .post(body)
                .build()
            client.newCall(request).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val snippet = responseText.replace(Regex("\\s+"), " ").trim().take(140).ifBlank { "no response body" }
                    return@use emptyList<WeatherForecastEntry>() to "${type.replaceFirstChar { it.uppercase() }} forecast request failed (${response.code}): $snippet"
                }
                val root = JSONObject(responseText)
                val forecastArray = findForecastArray(root)
                    ?: return@use emptyList<WeatherForecastEntry>() to "No ${type} forecast returned by Home Assistant"
                val entries = (0 until forecastArray.length()).mapNotNull { index ->
                    forecastArray.optJSONObject(index)?.let { parseForecastEntry(it) }
                }
                entries to null
            }
        } catch (e: Exception) {
            emptyList<WeatherForecastEntry>() to "${type.replaceFirstChar { it.uppercase() }} forecast unavailable: ${e.message ?: "request failed"}"
        }
    }

    private fun findForecastArray(value: JSONObject): JSONArray? {
        value.optJSONArray("forecast")?.let { return it }
        val keys = value.keys()
        while (keys.hasNext()) {
            when (val child = value.opt(keys.next())) {
                is JSONObject -> findForecastArray(child)?.let { return it }
                is JSONArray -> for (index in 0 until child.length()) {
                    val item = child.optJSONObject(index) ?: continue
                    findForecastArray(item)?.let { return it }
                }
            }
        }
        return null
    }

    private fun parseForecastEntry(value: JSONObject): WeatherForecastEntry {
        val fields = value.keys().asSequence()
            .filterNot { it in setOf("datetime", "condition", "is_daytime") }
            .mapNotNull { key ->
                val fieldValue = jsonValue(value.opt(key)) ?: return@mapNotNull null
                WeatherField(formatLabel(key), fieldValue)
            }
            .toList()
        return WeatherForecastEntry(
            dateTime = value.optString("datetime"),
            condition = value.optString("condition").takeIf { it.isNotBlank() && it != "null" },
            fields = fields
        )
    }

    private fun jsonValue(value: Any?): String? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject, is JSONArray -> value.toString()
        else -> value.toString()
    }

    private fun formatLabel(value: String): String = value
        .replace('_', ' ')
        .replace(Regex("([a-z])([A-Z])"), "$1 $2")
        .replaceFirstChar { it.uppercase(Locale.ROOT) }


    private fun loadCache() {
        runCatching {
            val jsonText = cachePrefs.getString(CACHE_KEY, null) ?: return
            lastCacheJson = jsonText
            val snapshot = JSONObject(jsonText)
            val savedAt = snapshot.optLong("savedAt", 0L)
            if (savedAt > 0) _cacheUpdatedAt.value = savedAt
            val peopleArray = snapshot.optJSONArray("people") ?: JSONArray()
            _people.value = (0 until peopleArray.length()).mapNotNull { index ->
                val person = peopleArray.optJSONObject(index) ?: return@mapNotNull null
                PersonLocation(
                    entityId = person.optString("entity_id"),
                    friendlyName = person.optString("friendly_name"),
                    state = person.optString("state"),
                    latitude = person.opt("latitude")?.toString()?.toDoubleOrNull(),
                    longitude = person.opt("longitude")?.toString()?.toDoubleOrNull(),
                    locationHistory = person.optString("location_history"),
                    lastChanged = person.optString("last_changed").takeIf { it.isNotBlank() },
                    batteryLevel = if (person.has("battery_level") && !person.isNull("battery_level")) person.optInt("battery_level") else null,
                    distanceKmFromHome = if (person.has("distance_km") && !person.isNull("distance_km")) person.optDouble("distance_km") else null,
                    homeLatitude = if (person.has("home_latitude") && !person.isNull("home_latitude")) person.optDouble("home_latitude") else null,
                    homeLongitude = if (person.has("home_longitude") && !person.isNull("home_longitude")) person.optDouble("home_longitude") else null
                )
            }
            val houseArray = snapshot.optJSONArray("house")
            if (houseArray != null) {
                _house.value = (0 until houseArray.length()).mapNotNull { index ->
                    val item = houseArray.optJSONObject(index) ?: return@mapNotNull null
                    HouseStatusItem(
                        entityId = item.optString("entity_id"),
                        name = item.optString("name"),
                        state = item.optString("state"),
                        unit = item.optString("unit"),
                        group = item.optString("group"),
                        lastChanged = item.optString("last_changed").takeIf { it.isNotBlank() },
                        extraInfo = item.optString("extra_info")
                    )
                }
            }
            val weatherObject = snapshot.optJSONObject("weather") ?: return
            _weather.value = PirateWeatherData(
                available = weatherObject.optBoolean("available"),
                condition = weatherObject.optString("condition"),
                currentFields = parseCachedFields(weatherObject.optJSONArray("current_fields")),
                sensors = parseCachedSensors(weatherObject.optJSONArray("sensors")),
                alerts = weatherObject.optJSONArray("alerts").toStringList(),
                hourlyForecast = parseCachedForecast(weatherObject.optJSONArray("hourly_forecast")),
                dailyForecast = parseCachedForecast(weatherObject.optJSONArray("daily_forecast")),
                updatedAt = weatherObject.optString("updated_at").takeIf { it.isNotBlank() },
                latitude = if (weatherObject.has("latitude") && !weatherObject.isNull("latitude")) weatherObject.optDouble("latitude") else null,
                longitude = if (weatherObject.has("longitude") && !weatherObject.isNull("longitude")) weatherObject.optDouble("longitude") else null
            )
            val wasteArray = snapshot.optJSONArray("waste")
            if (wasteArray != null) {
                val today = java.time.LocalDate.now()
                _waste.value = (0 until wasteArray.length()).mapNotNull { index ->
                    val item = wasteArray.optJSONObject(index) ?: return@mapNotNull null
                    val dateIso = item.optString("date")
                    val date = runCatching { java.time.LocalDate.parse(dateIso) }.getOrNull() ?: return@mapNotNull null
                    WastePickup(
                        label = item.optString("label"),
                        kind = item.optString("kind"),
                        dateIso = dateIso,
                        daysUntil = java.time.temporal.ChronoUnit.DAYS.between(today, date).toInt()
                    )
                }.sortedBy { it.dateIso }.distinctBy { it.kind }.take(3)
            }
        }
    }

    private fun parseCachedFields(array: JSONArray?): List<WeatherField> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val field = array.optJSONObject(index) ?: return@mapNotNull null
            WeatherField(field.optString("label"), field.optString("value"), field.optString("unit"))
        }
    }

    private fun parseCachedSensors(array: JSONArray?): List<PirateWeatherSensor> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val sensor = array.optJSONObject(index) ?: return@mapNotNull null
            PirateWeatherSensor(
                entityId = sensor.optString("entity_id"),
                name = sensor.optString("name"),
                value = sensor.optString("value"),
                unit = sensor.optString("unit")
            )
        }
    }

    private fun parseCachedForecast(array: JSONArray?): List<WeatherForecastEntry> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            WeatherForecastEntry(
                dateTime = entry.optString("datetime"),
                condition = entry.optString("condition").takeIf { it.isNotBlank() && it != "null" },
                fields = parseCachedFields(entry.optJSONArray("fields"))
            )
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        this ?: return emptyList()
        return (0 until length()).mapNotNull { index -> optString(index).takeIf { it.isNotBlank() } }
    }

    private fun saveCacheIfChanged() {
        if (_weather.value.forecastLoading) return
        val people = _people.value
        val weather = _weather.value
        val house = _house.value
        if (people.isEmpty() && weather.sensors.isEmpty() && !weather.available && house.isEmpty()) return
        synchronized(cacheLock) {
            val snapshot = JSONObject().apply {
                put("savedAt", System.currentTimeMillis())
                put("people", JSONArray().apply {
                    people.forEach { person ->
                        put(JSONObject().apply {
                            put("entity_id", person.entityId)
                            put("friendly_name", person.friendlyName)
                            put("state", person.state)
                            put("latitude", person.latitude ?: JSONObject.NULL)
                            put("longitude", person.longitude ?: JSONObject.NULL)
                            put("location_history", person.locationHistory)
                            put("last_changed", person.lastChanged ?: "")
                            put("battery_level", person.batteryLevel ?: JSONObject.NULL)
                            put("distance_km", person.distanceKmFromHome ?: JSONObject.NULL)
                            put("home_latitude", person.homeLatitude ?: JSONObject.NULL)
                            put("home_longitude", person.homeLongitude ?: JSONObject.NULL)
                        })
                    }
                })
                put("weather", JSONObject().apply {
                    put("available", weather.available)
                    put("condition", weather.condition)
                    put("current_fields", weather.currentFields.fieldsToJsonArray())
                    put("sensors", JSONArray().apply {
                        weather.sensors.forEach { sensor ->
                            put(JSONObject().apply {
                                put("entity_id", sensor.entityId)
                                put("name", sensor.name)
                                put("value", sensor.value)
                                put("unit", sensor.unit)
                            })
                        }
                    })
                    put("alerts", JSONArray(weather.alerts))
                    put("hourly_forecast", weather.hourlyForecast.forecastToJsonArray())
                    put("daily_forecast", weather.dailyForecast.forecastToJsonArray())
                    put("updated_at", weather.updatedAt ?: "")
                    put("latitude", weather.latitude ?: JSONObject.NULL)
                    put("longitude", weather.longitude ?: JSONObject.NULL)
                })
                put("house", JSONArray().apply {
                    house.forEach { item ->
                        put(JSONObject().apply {
                            put("entity_id", item.entityId)
                            put("name", item.name)
                            put("state", item.state)
                            put("unit", item.unit)
                            put("group", item.group)
                            put("last_changed", item.lastChanged ?: "")
                            put("extra_info", item.extraInfo)
                        })
                    }
                })
                put("waste", JSONArray().apply {
                    _waste.value.forEach { pickup ->
                        put(JSONObject().apply {
                            put("label", pickup.label)
                            put("kind", pickup.kind)
                            put("date", pickup.dateIso)
                        })
                    }
                })
            }
            // Compare without the timestamp so unchanged data is not rewritten.
            val comparable = JSONObject(snapshot.toString()).apply { remove("savedAt") }.toString()
            if (comparable == lastCacheJson?.let { runCatching { JSONObject(it).apply { remove("savedAt") }.toString() }.getOrNull() }) return
            val jsonText = snapshot.toString()
            lastCacheJson = jsonText
            cachePrefs.edit().putString(CACHE_KEY, jsonText).apply()
            _cacheUpdatedAt.value = snapshot.optLong("savedAt")
            runCatching { WalkerWidgetProvider.updateAll(appContext) }
        }
    }

    private fun List<WeatherField>.fieldsToJsonArray(): JSONArray = JSONArray().apply {
        forEach { field ->
            put(JSONObject().apply {
                put("label", field.label)
                put("value", field.value)
                put("unit", field.unit)
            })
        }
    }

    private fun List<WeatherForecastEntry>.forecastToJsonArray(): JSONArray = JSONArray().apply {
        forEach { entry ->
            put(JSONObject().apply {
                put("datetime", entry.dateTime)
                put("condition", entry.condition ?: JSONObject.NULL)
                put("fields", entry.fields.fieldsToJsonArray())
            })
        }
    }

    private fun slugify(value: String): String = value
        .lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
}
