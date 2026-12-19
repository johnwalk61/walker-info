package com.walker.walkerinfo

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.location.Geocoder
import android.view.View
import android.widget.Button as AndroidButton
import android.widget.LinearLayout
import android.widget.TextView as AndroidTextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.walker.walkerinfo.data.HomeAssistantRepository
import com.walker.walkerinfo.model.HouseStatusItem
import com.walker.walkerinfo.model.PersonLocation
import com.walker.walkerinfo.model.TimelineEntry
import com.walker.walkerinfo.model.PirateWeatherData
import com.walker.walkerinfo.model.PirateWeatherSensor
import com.walker.walkerinfo.model.WeatherField
import com.walker.walkerinfo.model.WeatherForecastEntry
import com.walker.walkerinfo.ui.theme.WalkerInfoTheme
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.infowindow.InfoWindow
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var repository: HomeAssistantRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().load(this, getSharedPreferences("walker_osm", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName
        repository = HomeAssistantRepository(this)
        val preferences = getSharedPreferences("walker_info_preferences", MODE_PRIVATE)
        setContent {
            var darkTheme by remember { mutableStateOf(preferences.getBoolean("dark_theme", true)) }
            WalkerInfoTheme(darkTheme = darkTheme) {
                App(
                    repository = repository,
                    darkTheme = darkTheme,
                    onDarkThemeChange = { enabled ->
                        darkTheme = enabled
                        preferences.edit().putBoolean("dark_theme", enabled).apply()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(
    repository: HomeAssistantRepository,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit
) {
    val people by repository.people.collectAsState()
    val weather by repository.weather.collectAsState()
    val house by repository.house.collectAsState()
    val cameras by repository.cameras.collectAsState()
    val cacheUpdatedAt by repository.cacheUpdatedAt.collectAsState()
    val appContext = LocalContext.current
    var arrivalAlerts by remember { mutableStateOf(com.walker.walkerinfo.data.ArrivalAlerts.isEnabled(appContext)) }
    val notifPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            com.walker.walkerinfo.data.ArrivalAlerts.setEnabled(appContext, true)
            arrivalAlerts = true
        } else {
            Toast.makeText(appContext, "Notifications not granted — arrival alerts stay off.", Toast.LENGTH_LONG).show()
        }
    }
    var selectedTab by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("Not connected") }
    var selectedPersonId by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    var zoomRequest by remember { mutableStateOf(0) }
    var url by remember { mutableStateOf(repository.getUrl()) }
    var token by remember { mutableStateOf(repository.getToken()) }
    var appUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var updateDismissed by remember { mutableStateOf(false) }
    var lastUpdateCheck by remember { mutableLongStateOf(0L) }
    val updateContext = LocalContext.current
    val updateScope = rememberCoroutineScope()
    // Re-check on every resume (throttled to hourly), not just at cold launch.
    DisposableEffect(Unit) {
        val activity = updateContext as? ComponentActivity
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val now = System.currentTimeMillis()
                if (now - lastUpdateCheck > 3_600_000L) {
                    lastUpdateCheck = now
                    updateScope.launch {
                        val found = UpdateChecker.check(updateContext, "walker-info")
                        if (found != null) { appUpdate = found; updateDismissed = false }
                    }
                }
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(Unit) { repository.connect { status = it } }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                painter = painterResource(R.drawable.walker_globe),
                                contentDescription = "Walker Info globe",
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("Walker Info")
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { menuOpen = true }) { Text("⋮", style = MaterialTheme.typography.headlineSmall) }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Home Assistant settings") },
                                    onClick = { menuOpen = false; settingsOpen = true }
                                )
                                DropdownMenuItem(
                                    text = { Text("Zoom to people") },
                                    onClick = {
                                        menuOpen = false
                                        selectedTab = 0
                                        selectedPersonId = null
                                        zoomRequest++
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Refresh weather") },
                                    onClick = {
                                        menuOpen = false
                                        selectedTab = 1
                                        repository.refreshWeatherForecasts()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (darkTheme) "Switch to light theme" else "Switch to dark theme") },
                                    onClick = { menuOpen = false; onDarkThemeChange(!darkTheme) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Reconnect") },
                                    onClick = {
                                        menuOpen = false
                                        repository.disconnect()
                                        repository.connect { status = it }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (arrivalAlerts) "Arrival alerts: On" else "Arrival alerts: Off") },
                                    onClick = {
                                        menuOpen = false
                                        if (arrivalAlerts) {
                                            com.walker.walkerinfo.data.ArrivalAlerts.setEnabled(appContext, false)
                                            arrivalAlerts = false
                                        } else if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        } else {
                                            com.walker.walkerinfo.data.ArrivalAlerts.setEnabled(appContext, true)
                                            arrivalAlerts = true
                                            Toast.makeText(appContext, "Arrival alerts on — checked every 15 minutes.", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Check for updates") },
                                    onClick = {
                                        menuOpen = false
                                        Toast.makeText(updateContext, "Checking GitHub for updates…", Toast.LENGTH_SHORT).show()
                                        updateScope.launch {
                                            val found = UpdateChecker.check(updateContext, "walker-info")
                                            if (found != null) { appUpdate = found; updateDismissed = false }
                                            else Toast.makeText(updateContext, "You're up to date (v${UpdateChecker.installedVersion(updateContext)})", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("About Walker Info") },
                                    onClick = { menuOpen = false; aboutOpen = true }
                                )
                            }
                        }
                    }
                )
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("People") })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Weather") })
                    Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Info") })
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Text(
                text = status,
                color = if (status == "Connected") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
            )
            if (cacheUpdatedAt != null && status != "Connected") {
                Text(
                    "Showing cached data from ${formatCacheTime(cacheUpdatedAt!!)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }
            if (selectedTab == 0) {
                PeopleMap(
                    people = people,
                    zoomRequest = zoomRequest,
                    selectedPersonId = selectedPersonId,
                    onPersonSelected = { selectedPersonId = it },
                    modifier = Modifier.weight(0.36f).fillMaxWidth().padding(horizontal = 10.dp)
                )
                PeopleHistory(
                    people = people,
                    selectedPersonId = selectedPersonId,
                    onPersonSelected = { selectedPersonId = it },
                    repository = repository,
                    modifier = Modifier.weight(0.64f).fillMaxWidth()
                )
            } else if (selectedTab == 1) {
                PirateWeatherScreen(
                    weather = weather,
                    house = house,
                    onRefresh = repository::refreshWeatherForecasts,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            } else {
                HouseInfoScreen(
                    house = house,
                    cameras = cameras,
                    repository = repository,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            }
        }
    }

    if (appUpdate != null && !updateDismissed) {
        UpdateAvailableDialog(appUpdate!!) { updateDismissed = true }
    }

    if (settingsOpen) {
        AlertDialog(
            onDismissRequest = { settingsOpen = false },
            title = { Text("Home Assistant connection") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Home Assistant URL") },
                        placeholder = { Text("https://homeassistant.example.com") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Long-lived access token") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    if (url.startsWith("http://", ignoreCase = true)) {
                        Text(
                            "HTTP sends your token unencrypted. Use HTTPS outside a trusted local network.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    repository.saveCredentials(url, token)
                    repository.disconnect()
                    repository.connect { status = it }
                    settingsOpen = false
                }) { Text("Save and connect") }
            },
            dismissButton = {
                TextButton(onClick = { settingsOpen = false }) { Text("Cancel") }
            }
        )
    }

    if (aboutOpen) {
        AlertDialog(
            onDismissRequest = { aboutOpen = false },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.walker_globe),
                    contentDescription = null,
                    modifier = Modifier.size(48.dp)
                )
            },
            title = { Text("Walker Info") },
            text = {
                Text(
                    """Version 2.28

Shows Home Assistant people, their location-history helpers, and when each helper last changed — with Call/Text buttons per person (in the list and on the map), phone battery, place names, distance from home, today's home/away timeline, and drive times. Optional arrival alerts every 15 minutes. Includes current conditions, Pirate Weather sensors, alerts, rain-starting-soon, Frigate camera snapshots, and hourly/daily forecasts.

Developed by John Walker

Map data © OpenStreetMap contributors."""
                )
            },
            confirmButton = { TextButton(onClick = { aboutOpen = false }) { Text("Done") } }
        )
    }
}

@Composable
private fun UpdateAvailableDialog(update: AppUpdate, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Update available: v${update.versionName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (update.notes.isNotBlank()) Text(update.notes.take(900), style = MaterialTheme.typography.bodySmall)
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Downloading…", style = MaterialTheme.typography.bodySmall) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(enabled = !busy, onClick = {
                busy = true; error = null
                scope.launch {
                    try {
                        val file = UpdateChecker.download(ctx, update)
                        val opened = UpdateChecker.openInstaller(ctx, file)
                        if (!opened) Toast.makeText(ctx, "Allow installs from this app, then tap Download & install again.", Toast.LENGTH_LONG).show()
                        onDismiss()
                    } catch (e: Exception) {
                        error = "Download failed: ${e.message}"; busy = false
                    }
                }
            }) { Text(if (busy) "Downloading…" else "Download & install") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Later") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PirateWeatherScreen(
    weather: PirateWeatherData,
    house: List<HouseStatusItem>,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    var query by remember { mutableStateOf("") }
    // Long sensor groups start collapsed; summaries and forecasts start open.
    var expandedSections by remember {
        mutableStateOf(setOf("Forecast summaries", "Next hours", "Next days"))
    }
    fun toggle(section: String) {
        expandedSections = if (section in expandedSections) expandedSections - section else expandedSections + section
    }
    val summarySensors = weather.sensors.filter { it.entityId.contains("summary") }
    val todaySensors = weather.sensors.filter { it.entityId.endsWith("_0d") && it !in summarySensors }
    val nextDaySensors = weather.sensors.filter { it.entityId.endsWith("_24h") && it !in summarySensors }
    val currentSensors = weather.sensors.filter { it !in summarySensors && it !in todaySensors && it !in nextDaySensors }
    val hasAlertSensor = weather.sensors.any { it.entityId == "sensor.pirateweather_alerts" }
    val searching = query.isNotBlank()
    val searchResults = if (searching) {
        val needle = query.trim().lowercase(Locale.ROOT)
        weather.sensors.filter { sensor ->
            sensor.name.lowercase(Locale.ROOT).contains(needle) ||
                sensor.entityId.lowercase(Locale.ROOT).contains(needle) ||
                sensor.value.lowercase(Locale.ROOT).contains(needle)
        }
    } else {
        emptyList()
    }

    // Sections stay stacked in one vertical scroll. Headings are full-width,
    // single-line horizontal titles above each section (see WeatherSectionHeader).
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = weather.forecastLoading,
        onRefresh = onRefresh,
        modifier = modifier
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        contentPadding = PaddingValues(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            val staleMinutes = ageInMinutes(weather.updatedAt)
            val isStale = staleMinutes != null && staleMinutes > 30
            val houseAlerts = house.mapNotNull { item ->
                val (label, severity) = houseStatusLabel(item)
                if (severity >= 2 && (item.group == "Smoke & CO (X-Sense)" || item.group == "Water & leaks" || item.group == "Doors & locks" || item.group == "Batteries")) "${item.name}: $label" else null
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Pirate Weather", style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                    Text(
                        if (weather.updatedAt.isNullOrBlank()) "Live Home Assistant data" else "Updated ${timeSince(weather.updatedAt)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isStale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                OutlinedButton(onClick = onRefresh) { Text("Refresh") }
            }
            if (isStale) {
                Spacer(Modifier.height(6.dp))
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text("Weather data may be stale (${timeSince(weather.updatedAt)}). Tap Refresh.", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (houseAlerts.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("⚠ House alert", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        Text(houseAlerts.joinToString(" • "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search sensors") },
                placeholder = { Text("e.g. uv, wind, sunrise") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (weather.forecastLoading) {
            item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
        if (weather.forecastError != null) {
            item {
                Text(
                    "Forecast: ${weather.forecastError}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        // Rain starting soon: first upcoming hour with >=50% precipitation chance.
        val rainSoon = weather.hourlyForecast.drop(1).firstOrNull { entry ->
            val raw = entry.fields.firstOrNull { it.label.contains("precipitation probability", true) }?.value?.toDoubleOrNull() ?: 0.0
            val pct = if (raw > 1.0) raw else raw * 100.0
            pct >= 50.0
        }
        if (rainSoon != null) {
            val raw = rainSoon.fields.firstOrNull { it.label.contains("precipitation probability", true) }?.value?.toDoubleOrNull() ?: 0.0
            val pct = (if (raw > 1.0) raw else raw * 100.0).toInt()
            item {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                    Text(
                        "🌧 Rain likely starting around ${formatForecastDate(rainSoon.dateTime)} ($pct% chance)",
                        Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
        if (!weather.available) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        "Pirate Weather data is unavailable. Check that weather.pirateweather is enabled in Home Assistant.",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val temperature = weather.currentFields.firstOrNull { it.label.equals("Temperature", true) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(weatherEmoji(weather.condition), style = MaterialTheme.typography.displaySmall)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    weather.condition.replace('-', ' ').replaceFirstChar { it.uppercase() },
                                    style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1
                                )
                                if (temperature != null) {
                                    Text("${temperature.value}${temperature.unit}", style = MaterialTheme.typography.headlineMedium, maxLines = 1)
                                }
                            }
                        }
                        WeatherFieldsGrid(weather.currentFields.filterNot { it.label.equals("Temperature", true) })
                    }
                }
            }
            if (weather.dailyForecast.isNotEmpty()) {
                item {
                    ForecastSection(
                        title = "Next days",
                        forecast = weather.dailyForecast,
                        expanded = "Next days" in expandedSections,
                        onToggle = { toggle("Next days") },
                        daily = true
                    )
                }
            }
        }
        if (searching) {
            item {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WeatherSectionTitle("Search results (${searchResults.size})")
                    if (searchResults.isEmpty()) {
                        Text("No sensors match \"$query\"", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        WeatherSensorRows(searchResults)
                    }
                }
            }
        } else {
            if (weather.alerts.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        WeatherSectionTitle("Weather alerts")
                        weather.alerts.forEach { alert ->
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                                Text(alert, Modifier.fillMaxWidth().padding(16.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                    }
                }
            } else if (hasAlertSensor) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        WeatherSectionTitle("Weather alerts")
                        Text("No active weather alerts", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (summarySensors.isNotEmpty()) {
                item {
                    WeatherSensorSection(
                        title = "Forecast summaries",
                        sensors = summarySensors,
                        expanded = "Forecast summaries" in expandedSections,
                        onToggle = { toggle("Forecast summaries") }
                    )
                }
            }
            if (weather.hourlyForecast.isNotEmpty()) {
                item { HourlyTemperatureChart(weather.hourlyForecast) }
            }
            if (weather.hourlyForecast.isNotEmpty()) {
                item {
                    ForecastSection(
                        title = "Next hours",
                        forecast = weather.hourlyForecast,
                        expanded = "Next hours" in expandedSections,
                        onToggle = { toggle("Next hours") }
                    )
                }
            }

            if (currentSensors.isNotEmpty()) {
                item {
                    WeatherSensorSection(
                        title = "Current measurements",
                        sensors = currentSensors,
                        expanded = "Current measurements" in expandedSections,
                        onToggle = { toggle("Current measurements") }
                    )
                }
            }
            if (todaySensors.isNotEmpty()) {
                item {
                    WeatherSensorSection(
                        title = "Today",
                        sensors = todaySensors,
                        expanded = "Today" in expandedSections,
                        onToggle = { toggle("Today") }
                    )
                }
            }
            if (nextDaySensors.isNotEmpty()) {
                item {
                    WeatherSensorSection(
                        title = "Next 24 hours",
                        sensors = nextDaySensors,
                        expanded = "Next 24 hours" in expandedSections,
                        onToggle = { toggle("Next 24 hours") }
                    )
                }
            }
            if (weather.sensors.isEmpty() && weather.available) {
                item { Text("No Pirate Weather sensors were returned by Home Assistant.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
    }
}

@Composable
private fun WeatherSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        maxLines = 1,
        softWrap = false
    )
}

@Composable
private fun WeatherSectionHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            softWrap = false
        )
        Text("$count", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(if (expanded) "⌄" else "›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun WeatherFieldsGrid(fields: List<WeatherField>) {
    fields.chunked(2).forEach { rowFields ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            rowFields.forEach { field ->
                Column(Modifier.weight(1f).padding(vertical = 3.dp)) {
                    Text(field.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${field.value}${if (field.unit.isBlank()) "" else " ${field.unit}"}", style = MaterialTheme.typography.bodyLarge)
                }
            }
            if (rowFields.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun WeatherSensorRows(sensors: List<PirateWeatherSensor>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        sensors.forEach { sensor ->
            Card(Modifier.fillMaxWidth()) {
                // Label on top, value underneath at full width with no line
                // limit, so long summary text wraps over multiple lines
                // instead of being truncated.
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        sensor.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "${sensor.value}${if (sensor.unit.isBlank()) "" else " ${sensor.unit}"}",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun WeatherSensorSection(
    title: String,
    sensors: List<PirateWeatherSensor>,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        WeatherSectionHeader(title, sensors.size, expanded, onToggle)
        if (expanded) WeatherSensorRows(sensors)
    }
}

@Composable
private fun ForecastSection(
    title: String,
    forecast: List<WeatherForecastEntry>,
    expanded: Boolean,
    onToggle: () -> Unit,
    daily: Boolean = false
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WeatherSectionHeader(title, forecast.size, expanded, onToggle)
        if (expanded) {
            forecast.forEach { entry ->
                val high = entry.fields.firstOrNull { it.label.equals("Temperature", true) || it.label.equals("High temperature", true) || it.label.equals("Temperature high", true) }
                val low = entry.fields.firstOrNull { it.label.equals("Templow", true) || it.label.equals("Low temperature", true) || it.label.equals("Temperature low", true) || it.label.equals("Apparent temperature low", true) || it.label.equals("Overnight low temperature", true) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(if (daily) formatForecastDay(entry.dateTime) else formatForecastDate(entry.dateTime), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
                        entry.condition?.let {
                            Text("${weatherEmoji(it)}  ${it.replace('-', ' ').replaceFirstChar { ch -> ch.uppercase() }}", maxLines = 1, softWrap = false)
                        }
                        if (daily && (high != null || low != null)) {
                            val parts = buildList {
                                high?.let { add("High ${it.value}${if (it.unit.isBlank()) "" else " ${it.unit}"}") }
                                low?.let { add("Low ${it.value}${if (it.unit.isBlank()) "" else " ${it.unit}"}") }
                            }
                            Text(parts.joinToString("  ·  "), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        WeatherFieldsGrid(entry.fields)
                    }
                }
            }
        }
    }
}

@Composable
private fun HourlyTemperatureChart(forecast: List<WeatherForecastEntry>) {
    val temperatures = forecast.mapNotNull { entry ->
        entry.fields.firstOrNull { it.label.equals("Temperature", true) }?.value?.toDoubleOrNull()
    }
    if (temperatures.size < 2) return
    val precipProbabilities = forecast.map { entry ->
        entry.fields.firstOrNull { it.label.contains("precipitation probability", true) }?.value?.toDoubleOrNull() ?: 0.0
    }
    val precipMax = precipProbabilities.maxOrNull() ?: 0.0
    val precipScale = if (precipMax > 1.0) 100.0 else 1.0
    val temperatureUnit = forecast.firstNotNullOfOrNull { entry ->
        entry.fields.firstOrNull { it.label.equals("Temperature", true) }?.unit
    }.orEmpty()
    val min = temperatures.min()
    val max = temperatures.max()
    val lineColor = MaterialTheme.colorScheme.primary
    val barColor = MaterialTheme.colorScheme.secondary
    val gridColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Hourly temperature", style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            Text(
                "Low ${formatNumber(min)}${temperatureUnit} · High ${formatNumber(max)}${temperatureUnit}" +
                    if (precipMax > 0) " · Max precip. chance ${formatNumber(precipMax / precipScale * 100.0)}%" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Canvas(
                Modifier.fillMaxWidth().height(150.dp)
            ) {
                val w = size.width
                val h = size.height
                val topPad = h * 0.12f
                val bottomPad = h * 0.08f
                val usable = h - topPad - bottomPad
                for (i in 0..3) {
                    val y = topPad + usable * i / 3f
                    drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                }
                val span = (max - min).takeIf { it > 0.0 } ?: 1.0
                val stepX = w / (temperatures.lastIndex).coerceAtLeast(1)
                // Precipitation chance bars along the bottom.
                if (precipMax > 0.0) {
                    val barWidth = (stepX * 0.55f).coerceAtLeast(2f)
                    precipProbabilities.forEachIndexed { index, value ->
                        val fraction = (value / (precipScale)).coerceIn(0.0, 1.0).toFloat()
                        val barHeight = (h * 0.30f * fraction).coerceAtLeast(1f)
                        val x = index * stepX + (stepX - barWidth) / 2f
                        drawRect(
                            color = barColor.copy(alpha = 0.45f),
                            topLeft = Offset(x, h - barHeight),
                            size = Size(barWidth, barHeight)
                        )
                    }
                }
                val points = temperatures.mapIndexed { index, value ->
                    val fraction = ((value - min) / span).toFloat()
                    Offset(index * stepX, topPad + usable * (1f - fraction))
                }
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(points.first().x, points.first().y)
                    points.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(path, lineColor, style = Stroke(width = 3f))
                points.forEach { drawCircle(lineColor, radius = 4f, center = it) }
            }
            Row(Modifier.fillMaxWidth()) {
                Text(formatForecastDate(forecast.first().dateTime), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(formatForecastDate(forecast.last().dateTime), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun formatNumber(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else String.format(Locale.ROOT, "%.1f", value)

private fun formatCacheTime(millis: Long): String {
    val formatter = java.time.format.DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
    return formatter.format(Instant.ofEpochMilli(millis))
}

private fun weatherEmoji(condition: String): String = when (condition.lowercase(Locale.ROOT)) {
    "sunny", "clear-night" -> if (condition == "clear-night") "🌙" else "☀️"
    "partlycloudy" -> "⛅"
    "cloudy", "windy-variant", "fog" -> "☁️"
    "rainy", "pouring" -> "🌧️"
    "lightning", "lightning-rainy" -> "⛈️"
    "snowy", "snowy-rainy", "hail" -> "❄️"
    else -> "🌤️"
}

private fun formatForecastDate(value: String): String {
    val instant = runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
        ?: return value.replace('T', ' ')
    val formatter = java.time.format.DateTimeFormatter.ofPattern("EEE h:mm a", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
    return formatter.format(instant)
}

private fun formatForecastDay(value: String): String {
    val instant = runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
        ?: return value.replace('T', ' ')
    val formatter = java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
    return formatter.format(instant)
}

/** Launches the Arlo app (com.arlo.app). Returns false if not launchable. */
private fun launchArloApp(context: Context): Boolean {
    val pkg = "com.arlo.app"
    // 1) Standard launcher intent (works when package is visible via <queries>).
    try {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent != null) {
            context.startActivity(launchIntent)
            return true
        }
    } catch (e: Exception) { }
    // 2) Explicit main activity intent, as a fallback.
    try {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(pkg, "com.arlo.app.main.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    } catch (e: Exception) { }
    // 3) Try any other installed Arlo package.
    for (alt in listOf("com.arlo.android", "org.arlo.android")) {
        try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(alt)
            if (launchIntent != null) {
                context.startActivity(launchIntent)
                return true
            }
        } catch (e: Exception) { }
    }
    return false
}

private fun launchCameraClick(context: Context, entityId: String) {
    if (entityId.contains("porch", ignoreCase = true) && launchArloApp(context)) {
        return
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://frigate.johnwalker.ca")))
    } catch (e: Exception) {
        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
    }
}


@Composable
private fun FrigateStrip(cameras: List<String>, repository: HomeAssistantRepository) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📷 Frigate cameras", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { refreshTick++ }) { Text("Refresh") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://frigate.johnwalker.ca")))
                    } catch (e: Exception) {
                        Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Open Frigate ↗") }
            }
            if (cameras.isEmpty()) {
                Text("No camera entities found in Home Assistant yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(cameras) { entityId ->
                        val bitmap by produceState<android.graphics.Bitmap?>(null, entityId, refreshTick) {
                            val bytes = repository.fetchCameraSnapshot(entityId)
                            value = bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
                        }
                        Column(Modifier.width(220.dp)) {
                            val image = bitmap
                            if (image != null) {
                                Image(
                                    bitmap = image.asImageBitmap(),
                                    contentDescription = entityId,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.width(220.dp).aspectRatio(16f / 9f)
                                        .clickable {
                                            launchCameraClick(context, entityId)
                                        }
                                )
                            } else {
                                Box(Modifier.width(220.dp).aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
                                    Text("Loading…", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            val label = if (entityId.contains("porch", ignoreCase = true)) {
                                "${entityId.removePrefix("camera.")} (Arlo)"
                            } else {
                                "${entityId.removePrefix("camera.")} (Frigate)"
                            }
                            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HouseInfoScreen(
    house: List<HouseStatusItem>,
    cameras: List<String>,
    repository: HomeAssistantRepository,
    modifier: Modifier = Modifier
) {
    val groups = listOf(
        "Smoke & CO (X-Sense)", "Doors & locks", "Water & leaks",
        "Climate", "Batteries", "Motion"
    )
    LazyColumn(
        modifier = modifier.padding(horizontal = 12.dp),
        contentPadding = PaddingValues(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column {
                Text("House status", style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                Text(
                    if (house.isEmpty()) "Waiting for Home Assistant house sensors…" else "${house.size} sensors · live from Home Assistant",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
        item { HouseSummaryCard(house) }
        item { FrigateStrip(cameras, repository) }
        groups.forEach { group ->
            val items = house.filter { it.group == group }
            if (items.isNotEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        WeatherSectionTitle(group)
                        items.forEach { item -> HouseStatusRow(item) }
                    }
                }
            }
        }
        if (house.isEmpty()) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        "No house sensors have been received yet. Check that Walker Info is connected in the menu settings.",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HouseSummaryCard(house: List<HouseStatusItem>) {
    if (house.isEmpty()) return
    val dangers = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    house.forEach { item ->
        val (label, severity) = houseStatusLabel(item)
        when {
            item.group == "Smoke & CO (X-Sense)" && item.entityId.contains("alarm_status") && item.state == "on" ->
                dangers.add("${item.name}: alarm detected")
            item.group == "Smoke & CO (X-Sense)" && item.entityId.contains("life_end") && item.state == "on" ->
                dangers.add("${item.name}: end-of-life warning")
            item.group == "Water & leaks" && item.state == "on" ->
                dangers.add("${item.name}: water detected")
            item.group == "Batteries" && severity == 2 ->
                dangers.add("${item.name}: ${label.lowercase(Locale.ROOT)}")
            item.group == "Doors & locks" && (severity == 2) ->
                dangers.add("${item.name}: ${label.lowercase(Locale.ROOT)}")
            item.group == "Doors & locks" && severity == 1 ->
                warnings.add("${item.name}: ${label.lowercase(Locale.ROOT)}")
            item.group == "Batteries" && severity == 1 ->
                warnings.add("${item.name}: ${label.lowercase(Locale.ROOT)}")
            item.group == "Smoke & CO (X-Sense)" && severity == 1 ->
                warnings.add("${item.name}: ${label.lowercase(Locale.ROOT)}")
        }
    }
    val (container, content, titleToBody) = when {
        dangers.isNotEmpty() -> Triple(
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            MaterialTheme.colorScheme.onErrorContainer,
            "⚠ Attention needed" to dangers.joinToString("\n")
        )
        warnings.isNotEmpty() -> Triple(
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            MaterialTheme.colorScheme.onTertiaryContainer,
            "Worth checking" to warnings.joinToString("\n")
        )
        else -> Triple(
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            MaterialTheme.colorScheme.onPrimaryContainer,
            "✓ No problems detected" to
                "No smoke or leak alarms, and no low batteries among the reported sensors."
        )
    }
    val title = titleToBody.first
    val body = titleToBody.second
    Card(Modifier.fillMaxWidth(), colors = container) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = content)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = content, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun HouseStatusRow(item: HouseStatusItem) {
    val (label, severity) = houseStatusLabel(item)
    val dotColor = when (severity) {
        2 -> MaterialTheme.colorScheme.error
        1 -> MaterialTheme.colorScheme.tertiary
        3 -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.primary
    }
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(color = dotColor, shape = CircleShape, modifier = Modifier.size(12.dp)) {}
                Spacer(Modifier.width(9.dp))
                Text(item.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            }
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth())
            if (item.extraInfo.isNotBlank()) {
                Text(item.extraInfo, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
            }
            if (!item.lastChanged.isNullOrBlank()) {
                Text(
                    "Last changed ${timeSince(item.lastChanged)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

private fun houseStatusLabel(item: HouseStatusItem): Pair<String, Int> {
    val state = item.state
    if (state.isBlank() || state == "unknown" || state == "unavailable") return "Unavailable" to 3
    return when (item.group) {
        "Smoke & CO (X-Sense)" -> when {
            item.entityId.contains("alarm_status") ->
                if (state == "on") "Alarm detected!" to 2 else "No alarm" to 0
            item.entityId.contains("connected") ->
                if (state == "on") "Connected" to 0 else "Disconnected" to 1
            item.entityId.contains("mute") || item.entityId.contains("silenced") ->
                if (state == "on") "Silenced / muted" to 1 else "Not muted" to 0
            item.entityId.contains("life_end") ->
                if (state == "on") "End-of-life warning" to 2 else "OK" to 0
            item.entityId.endsWith("battery") -> batteryLabel(state)
            else -> (state + if (item.unit.isBlank()) "" else " ${item.unit}") to 0
        }
        "Doors & locks" -> when {
            item.entityId.startsWith("lock.") -> when (state.lowercase(Locale.ROOT)) {
                "locked" -> "Locked" to 0
                "unlocked" -> "Unlocked" to 1
                "jammed" -> "Jammed!" to 2
                else -> state.replaceFirstChar { it.uppercase() } to 3
            }
            item.entityId.contains("door_lock_status") ->
                if (state == "on") "Locked" to 0 else "Unlocked" to 1
            item.entityId.startsWith("binary_sensor.") ->
                if (state == "on") "Open" to 1 else "Closed" to 0
            else -> {
                val open = state.contains("open", true)
                (state.replaceFirstChar { it.uppercase() }) to if (open) 1 else 0
            }
        }
        "Water & leaks" ->
            if (state == "on") "Water detected!" to 2 else "Dry" to 0
        "Climate" -> state.replace('_', ' ').replaceFirstChar { it.uppercase() } to 0
        "Batteries" -> when {
            item.entityId.endsWith("battery_low") ->
                if (state == "on") "Low battery" to 2 else "OK" to 0
            else -> batteryLabel(state)
        }
        "Motion" -> if (state == "on") "Motion detected" to 3 else "No motion" to 3
        else -> state to 3
    }
}

private fun batteryLabel(state: String): Pair<String, Int> {
    val level = state.toDoubleOrNull() ?: return state to 3
    val text = if (level % 1.0 == 0.0) level.toInt().toString() else String.format(Locale.ROOT, "%.1f", level)
    return when {
        level < 20 -> "Low · $text%" to 2
        level < 35 -> "$text% · getting low" to 1
        else -> "$text%" to 0
    }
}

/** Resolves a dialable number per person: manual override (saved on device) first, then Contacts by name. */
private class PersonPhoneResolver {
    var manualPhones by mutableStateOf<Map<String, String>>(emptyMap())
    var contactPhones by mutableStateOf<Map<String, String>>(emptyMap())
    fun phoneFor(person: PersonLocation): String? =
        manualPhones[person.entityId]
            ?: contactPhones[person.friendlyName.trim().lowercase(Locale.ROOT)]
            ?: contactPhones[person.friendlyName.trim().lowercase(Locale.ROOT).substringBefore(" ")]
    fun reloadManual(context: Context) { manualPhones = loadManualPhones(context) }
}

@Composable
private fun rememberPersonPhoneResolver(people: List<PersonLocation>): PersonPhoneResolver {
    val context = LocalContext.current
    val resolver = remember { PersonPhoneResolver() }
    val scope = rememberCoroutineScope()
    val contactsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch {
            resolver.contactPhones = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { loadContactPhones(context) }
        }
    }
    LaunchedEffect(people.map { it.entityId }) {
        resolver.reloadManual(context)
        if (people.isEmpty()) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            resolver.contactPhones = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { loadContactPhones(context) }
        } else {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }
    return resolver
}

/** Map popup for a person: name, status line, and Call/Text buttons when a number is known. */
private class PersonCallInfoWindow(map: MapView) : InfoWindow(createPersonInfoLayout(map.context), map) {
    override fun onOpen(item: Any?) {
        val marker = item as? Marker ?: return
        val context = mView.context
        val density = context.resources.displayMetrics.density
        mView.findViewById<AndroidTextView>(ID_TITLE).text = marker.title ?: ""
        mView.findViewById<AndroidTextView>(ID_SNIPPET).text = marker.snippet ?: ""
        val phone = marker.relatedObject as? String
        val callButton = mView.findViewById<AndroidButton>(ID_CALL)
        val textButton = mView.findViewById<AndroidButton>(ID_TEXT)
        val visibility = if (phone.isNullOrBlank()) View.GONE else View.VISIBLE
        callButton.visibility = visibility
        textButton.visibility = visibility
        if (!phone.isNullOrBlank()) {
            callButton.setOnClickListener { dialNumber(context, phone) }
            textButton.setOnClickListener { textNumber(context, phone) }
        }
        @Suppress("UNUSED_EXPRESSION") density
    }

    override fun onClose() {}

    companion object {
        private const val ID_TITLE = 1001
        private const val ID_SNIPPET = 1002
        private const val ID_CALL = 1003
        private const val ID_TEXT = 1004

        private fun createPersonInfoLayout(context: Context): View {
            val density = context.resources.displayMetrics.density
            fun dp(value: Float) = (value * density).toInt()
            val background = android.graphics.drawable.GradientDrawable().apply {
                setColor(AndroidColor.WHITE)
                cornerRadius = dp(12f).toFloat()
            }
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
                this.background = background
                minimumWidth = dp(180f)
            }
            val title = AndroidTextView(context).apply {
                id = ID_TITLE
                textSize = 16f
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextColor(AndroidColor.BLACK)
            }
            val snippet = AndroidTextView(context).apply {
                id = ID_SNIPPET
                textSize = 13f
                setTextColor(AndroidColor.DKGRAY)
            }
            val buttons = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(AndroidButton(context).apply {
                    id = ID_CALL
                    text = "📞 Call"
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                addView(AndroidButton(context).apply {
                    id = ID_TEXT
                    text = "💬 Text"
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                })
            }
            root.addView(title)
            root.addView(snippet)
            root.addView(buttons)
            return root
        }
    }
}

@Composable
private fun PeopleMap(
    people: List<PersonLocation>,
    zoomRequest: Int,
    selectedPersonId: String?,
    onPersonSelected: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var lastFitSignature by remember { mutableStateOf("") }
    var lastFitRequest by remember { mutableStateOf(-1) }
    var lastSelectedPersonId by remember { mutableStateOf<String?>(null) }
    val phoneResolver = rememberPersonPhoneResolver(people)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            MapView(context).apply {
                setTileSource(TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                controller.setZoom(2.0)
                controller.setCenter(GeoPoint(20.0, 0.0))
            }
        },
        update = { map ->
            val locatedPeople = people.filter { it.latitude != null && it.longitude != null }
            map.overlays.removeAll { it is Marker }
            locatedPeople.forEachIndexed { index, person ->
                val point = GeoPoint(person.latitude!!, person.longitude!!)
                val selected = person.entityId == selectedPersonId
                map.overlays += Marker(map).apply {
                    position = point
                    title = person.friendlyName
                    snippet = person.locationHistory.ifBlank { person.state }
                    relatedObject = phoneResolver.phoneFor(person)
                    infoWindow = PersonCallInfoWindow(map)
                    setIcon(createPersonMarkerIcon(map.context, person.friendlyName, markerColors[index % markerColors.size], selected))
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    setOnMarkerClickListener { marker, _ ->
                        onPersonSelected(person.entityId)
                        marker.showInfoWindow()
                        true
                    }
                }
            }

            val locationsSignature = locatedPeople.joinToString("|") { "${it.entityId}:${it.latitude},${it.longitude}" }
            val locationsChanged = locationsSignature != lastFitSignature
            val selectionChanged = selectedPersonId != lastSelectedPersonId
            val fitRequested = zoomRequest != lastFitRequest

            fun fitAllPeople() {
                if (locatedPeople.isEmpty()) return
                val minLatitude = locatedPeople.minOf { it.latitude!! }
                val maxLatitude = locatedPeople.maxOf { it.latitude!! }
                val minLongitude = locatedPeople.minOf { it.longitude!! }
                val maxLongitude = locatedPeople.maxOf { it.longitude!! }
                val latitudeSpan = (maxLatitude - minLatitude).coerceAtLeast(0.02)
                val longitudeSpan = (maxLongitude - minLongitude).coerceAtLeast(0.02)
                val latitudePadding = latitudeSpan * 0.18
                val longitudePadding = longitudeSpan * 0.18
                val bounds = BoundingBox(
                    (maxLatitude + latitudePadding).coerceAtMost(85.0),
                    (maxLongitude + longitudePadding).coerceAtMost(180.0),
                    (minLatitude - latitudePadding).coerceAtLeast(-85.0),
                    (minLongitude - longitudePadding).coerceAtLeast(-180.0)
                )
                val paddingPixels = (36 * map.resources.displayMetrics.density).toInt()
                map.post {
                    map.zoomToBoundingBox(bounds, true, paddingPixels)
                    map.invalidate()
                }
            }

            if (selectionChanged && selectedPersonId != null) {
                locatedPeople.firstOrNull { it.entityId == selectedPersonId }?.let { person ->
                    val point = GeoPoint(person.latitude!!, person.longitude!!)
                    map.post {
                        map.controller.setZoom(15.0)
                        map.controller.animateTo(point)
                    }
                }
            } else if (locatedPeople.isNotEmpty() && (locationsChanged || fitRequested || selectionChanged)) {
                fitAllPeople()
            }

            lastFitSignature = locationsSignature
            lastFitRequest = zoomRequest
            lastSelectedPersonId = selectedPersonId
            map.invalidate()
        }
    )
}

private val markerColors = listOf(
    AndroidColor.rgb(37, 99, 235),
    AndroidColor.rgb(219, 39, 119),
    AndroidColor.rgb(5, 150, 105),
    AndroidColor.rgb(217, 119, 6),
    AndroidColor.rgb(124, 58, 237),
    AndroidColor.rgb(8, 145, 178)
)

private fun initials(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        words.size > 1 -> "${words.first().first()}${words.last().first()}".uppercase(Locale.ROOT)
        words.isNotEmpty() -> words.first().take(2).uppercase(Locale.ROOT)
        else -> "?"
    }
}

private fun createPersonMarkerIcon(context: Context, name: String, color: Int, selected: Boolean): BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val width = (64 * density).toInt()
    val height = (78 * density).toInt()
    val centerX = width / 2f
    val centerY = 29 * density
    val radius = (if (selected) 25 else 22) * density
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }
    val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3 * density
        this.color = AndroidColor.WHITE
    }
    val tip = Path().apply {
        moveTo(centerX - radius * 0.55f, centerY + radius * 0.62f)
        lineTo(centerX + radius * 0.55f, centerY + radius * 0.62f)
        lineTo(centerX, height - 4 * density)
        close()
    }
    canvas.drawPath(tip, fill)
    canvas.drawPath(tip, outline)
    canvas.drawCircle(centerX, centerY, radius, fill)
    canvas.drawCircle(centerX, centerY, radius, outline)
    if (selected) {
        val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3 * density
            this.color = AndroidColor.YELLOW
        }
        canvas.drawCircle(centerX, centerY, radius + 4 * density, highlight)
    }
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = AndroidColor.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 17 * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val textCenterOffset = (textPaint.descent() + textPaint.ascent()) / 2
    canvas.drawText(initials(name), centerX, centerY - textCenterOffset, textPaint)
    return BitmapDrawable(context.resources, bitmap)
}

@Composable
private fun PeopleHistory(
    people: List<PersonLocation>,
    selectedPersonId: String?,
    onPersonSelected: (String?) -> Unit,
    repository: HomeAssistantRepository,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val phoneResolver = rememberPersonPhoneResolver(people)
    val cardScope = rememberCoroutineScope()
    var editPerson by remember { mutableStateOf<PersonLocation?>(null) }
    fun phoneFor(person: PersonLocation): String? = phoneResolver.phoneFor(person)

    if (people.isEmpty()) {
        Box(modifier.padding(20.dp), contentAlignment = Alignment.Center) {
            Text("No Home Assistant people found. Check the connection settings.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(selectedPersonId, people.map { it.entityId }) {
        val idx = people.indexOfFirst { it.entityId == selectedPersonId }
        if (idx >= 0) listState.animateScrollToItem(idx)
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        itemsIndexed(people, key = { _, person -> person.entityId }) { index, person ->
            val selected = person.entityId == selectedPersonId
            val ageMinutes = ageInMinutes(person.lastChanged)
            val freshnessLabel = when {
                ageMinutes == null -> "Time unavailable"
                ageMinutes >= 60 -> "STALE · ${timeSince(person.lastChanged)}"
                else -> "Since ${timeSince(person.lastChanged)}"
            }
            val freshnessBackground = when {
                ageMinutes == null || ageMinutes >= 1440 -> MaterialTheme.colorScheme.errorContainer
                ageMinutes >= 60 -> MaterialTheme.colorScheme.tertiaryContainer
                else -> MaterialTheme.colorScheme.primaryContainer
            }
            val freshnessForeground = when {
                ageMinutes == null || ageMinutes >= 1440 -> MaterialTheme.colorScheme.onErrorContainer
                ageMinutes >= 60 -> MaterialTheme.colorScheme.onTertiaryContainer
                else -> MaterialTheme.colorScheme.onPrimaryContainer
            }
            Card(
                onClick = { onPersonSelected(if (selected) null else person.entityId) },
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
                ),
                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            color = androidx.compose.ui.graphics.Color(markerColors[index % markerColors.size]),
                            shape = CircleShape,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(initials(person.friendlyName), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(person.friendlyName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Surface(color = freshnessBackground, shape = CircleShape) {
                            Text(
                                freshnessLabel,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = freshnessForeground
                            )
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(
                        text = person.locationHistory.ifBlank { "No location history helper value" },
                        style = MaterialTheme.typography.bodyLarge
                    )
                    if (person.latitude != null && person.longitude != null) {
                        var placeName by remember(person.entityId, person.latitude, person.longitude) { mutableStateOf<String?>(null) }
                        LaunchedEffect(person.entityId, person.latitude, person.longitude) {
                            placeName = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                reverseGeocodePlace(context, person.latitude!!, person.longitude!!)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        val detailParts = mutableListOf(person.state)
                        detailParts += placeName ?: "${"%.5f".format(Locale.ROOT, person.latitude)}, ${"%.5f".format(Locale.ROOT, person.longitude)}"
                        person.distanceKmFromHome?.let { km ->
                            detailParts += if (person.state.equals("home", true) || km < 0.15) "at home" else "${"%.1f".format(Locale.ROOT, km)} km from home"
                        }
                        person.batteryLevel?.let { level ->
                            detailParts += if (level < 20) "🪫 Battery $level%" else "🔋 Battery $level%"
                        }
                        Text(
                            detailParts.joinToString("  ·  "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val phone = phoneFor(person)
                    Spacer(Modifier.height(8.dp))
                    if (phone != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { dialNumber(context, phone) }) { Text("📞 Call") }
                            OutlinedButton(onClick = { textNumber(context, phone) }) { Text("💬 Text") }
                            Text(phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = { editPerson = person }) { Text("✏️ Edit number") }
                            OutlinedButton(onClick = {
                                val lat = person.latitude; val lon = person.longitude
                                if (lat == null || lon == null) {
                                    Toast.makeText(context, "No location for ${person.friendlyName}", Toast.LENGTH_SHORT).show()
                                } else {
                                    val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(person.friendlyName)})")
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                        .onFailure { Toast.makeText(context, "No maps app available", Toast.LENGTH_SHORT).show() }
                                }
                            }) { Text("🧭 Navigate") }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = { editPerson = person }) { Text("＋ Add phone number") }
                            OutlinedButton(onClick = {
                                val lat = person.latitude; val lon = person.longitude
                                if (lat == null || lon == null) {
                                    Toast.makeText(context, "No location for ${person.friendlyName}", Toast.LENGTH_SHORT).show()
                                } else {
                                    val uri = Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(person.friendlyName)})")
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                                        .onFailure { Toast.makeText(context, "No maps app available", Toast.LENGTH_SHORT).show() }
                                }
                            }) { Text("🧭 Navigate") }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        var driveText by remember(person.entityId) { mutableStateOf<String?>(null) }
                        var driveLoading by remember(person.entityId) { mutableStateOf(false) }
                        OutlinedButton(onClick = {
                            if (driveLoading) return@OutlinedButton
                            val homeLat = person.homeLatitude; val homeLon = person.homeLongitude
                            val lat = person.latitude; val lon = person.longitude
                            if (homeLat == null || homeLon == null || lat == null || lon == null) {
                                Toast.makeText(context, "Home coordinates unavailable (check zone.home in HA)", Toast.LENGTH_LONG).show()
                                return@OutlinedButton
                            }
                            driveLoading = true
                            cardScope.launch {
                                driveText = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    computeDriveTime(homeLat, homeLon, lat, lon)
                                }
                                driveLoading = false
                                if (driveText == null) Toast.makeText(context, "Drive time unavailable", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text(if (driveLoading) "🚗 …" else "🚗 Drive time") }
                        driveText?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                    if (selected) {
                        var timeline by remember(person.entityId) { mutableStateOf<List<TimelineEntry>>(emptyList()) }
                        LaunchedEffect(person.entityId) {
                            timeline = repository.fetchTodayTimeline(person.entityId)
                        }
                        if (timeline.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            val timeFormat = java.time.format.DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault()).withZone(java.time.ZoneId.systemDefault())
                            Text(
                                "🕗 Today: " + timeline.joinToString("  ·  ") { entry ->
                                    "${entry.state} ${timeFormat.format(Instant.ofEpochMilli(entry.epochMillis))}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    editPerson?.let { person ->
        var numberText by remember(person.entityId) { mutableStateOf(phoneResolver.manualPhones[person.entityId] ?: phoneFor(person) ?: "") }
        AlertDialog(
            onDismissRequest = { editPerson = null },
            title = { Text("Phone for ${person.friendlyName}") },
            text = {
                Column {
                    Text("Used for the Call/Text buttons. Saved on this device; leave blank to fall back to your Android Contacts match.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(numberText, { numberText = it }, label = { Text("Phone number") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    saveManualPhone(context, person.entityId, numberText.trim().takeIf { it.isNotBlank() })
                    phoneResolver.reloadManual(context)
                    editPerson = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editPerson = null }) { Text("Cancel") } }
        )
    }
}

private fun loadManualPhones(context: Context): Map<String, String> {
    val prefs = context.getSharedPreferences("walker_info_preferences", Context.MODE_PRIVATE)
    return prefs.all.entries
        .filter { it.key.startsWith("phone_") && it.value is String && (it.value as String).isNotBlank() }
        .associate { it.key.removePrefix("phone_") to it.value as String }
}

private fun saveManualPhone(context: Context, entityId: String, number: String?) {
    val prefs = context.getSharedPreferences("walker_info_preferences", Context.MODE_PRIVATE)
    val editor = prefs.edit()
    if (number.isNullOrBlank()) editor.remove("phone_$entityId") else editor.putString("phone_$entityId", number)
    editor.apply()
}

/** Android Contacts number keyed by lowercase name (full name and first name). */
private fun loadContactPhones(context: Context): Map<String, String> {
    val result = mutableMapOf<String, String>()
    try {
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx)?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: continue
                val number = cursor.getString(numIdx)?.trim()?.takeIf { it.isNotBlank() } ?: continue
                result.putIfAbsent(name, number)
                val first = name.substringBefore(" ")
                if (first.isNotBlank()) result.putIfAbsent(first, number)
            }
        }
    } catch (e: Exception) {
        // Contacts unavailable/permission revoked — manual numbers still work.
    }
    return result
}

/** Best-effort place name ("123 Oak St, Springfield"); null if geocoding is unavailable. */
private fun reverseGeocodePlace(context: Context, latitude: Double, longitude: Double): String? {
    return try {
        val results = Geocoder(context, Locale.getDefault()).getFromLocation(latitude, longitude, 1)
        val address = results?.firstOrNull() ?: return null
        val street = listOfNotNull(address.subThoroughfare, address.thoroughfare).joinToString(" ").trim()
        val city = address.subLocality ?: address.locality
        listOfNotNull(street.takeIf { it.isNotBlank() }, city?.takeIf { it.isNotBlank() }).joinToString(", ").takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }
}

/** OSRM driving time home -> person, as "🚗 ~24 min drive from home" (null on failure). */
private fun computeDriveTime(homeLat: Double, homeLon: Double, lat: Double, lon: Double): String? {
    return try {
        val url = "https://router.project-osrm.org/route/v1/driving/$homeLon,$homeLat;$lon,$lat?overview=false"
        val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
        }
        val text = connection.inputStream.bufferedReader().use { it.readText() }
        val seconds = org.json.JSONObject(text).optJSONArray("routes")?.optJSONObject(0)?.optDouble("duration") ?: return null
        val minutes = kotlin.math.round(seconds / 60.0).toInt()
        if (minutes >= 90) "🚗 ~${minutes / 60}h ${minutes % 60}m drive from home" else "🚗 ~$minutes min drive from home"
    } catch (e: Exception) {
        null
    }
}

private fun dialNumber(context: Context, number: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
    } catch (e: Exception) {
        Toast.makeText(context, "No dialer available", Toast.LENGTH_SHORT).show()
    }
}

private fun textNumber(context: Context, number: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${number.replace(" ", "")}")))
    } catch (e: Exception) {
        Toast.makeText(context, "No messaging app available", Toast.LENGTH_SHORT).show()
    }
}

private fun timestampInstant(value: String?): Instant? {
    if (value.isNullOrBlank()) return null
    val raw = value.trim()
    val numeric = raw.toDoubleOrNull()
    val epochInstant = numeric?.let { timestamp ->
        runCatching {
            if (timestamp >= 10_000_000_000.0) Instant.ofEpochMilli(timestamp.toLong())
            else Instant.ofEpochMilli((timestamp * 1000.0).toLong())
        }.getOrNull()
    }
    val normalized = if (raw.length > 10 && raw[10] == ' ') {
        raw.substring(0, 10) + "T" + raw.substring(11)
    } else raw
    return epochInstant
        ?: runCatching { Instant.parse(normalized) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(normalized).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(normalized).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
        ?: runCatching { LocalDate.parse(normalized).atStartOfDay(ZoneId.systemDefault()).toInstant() }.getOrNull()
}

private fun ageInMinutes(value: String?): Long? = timestampInstant(value)?.let { instant ->
    Duration.between(instant, Instant.now()).toMinutes().coerceAtLeast(0)
}

private fun timeSince(value: String?): String {
    val minutes = ageInMinutes(value) ?: return "unknown"
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes minute${if (minutes == 1L) "" else "s"} ago"
        minutes < 1440 -> {
            val hours = minutes / 60
            "$hours hour${if (hours == 1L) "" else "s"} ago"
        }
        else -> {
            val days = minutes / 1440
            "$days day${if (days == 1L) "" else "s"} ago"
        }
    }
}
