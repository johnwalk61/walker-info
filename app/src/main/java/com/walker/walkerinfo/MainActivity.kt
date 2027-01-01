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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.walker.walkerinfo.data.HomeAssistantRepository
import com.walker.walkerinfo.data.Speaker
import com.walker.walkerinfo.model.HouseStatusItem
import com.walker.walkerinfo.model.PersonLocation
import com.walker.walkerinfo.model.TimelineEntry
import com.walker.walkerinfo.model.PirateWeatherData
import com.walker.walkerinfo.model.PirateWeatherSensor
import com.walker.walkerinfo.model.WeatherField
import com.walker.walkerinfo.model.WeatherForecastEntry
import com.walker.walkerinfo.model.WastePickup
import com.walker.walkerinfo.model.ClimateRuntimeDay
import com.walker.walkerinfo.ui.theme.WalkerInfoTheme
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex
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
        SuiteGrants.ensureListener(this)
        SuiteGrants.onDone = {
            Toast.makeText(this, "All Walker permissions granted", Toast.LENGTH_SHORT).show()
        }
        Configuration.getInstance().load(this, getSharedPreferences("walker_osm", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName
        repository = HomeAssistantRepository(this)
        val openTab = intent?.getStringExtra("open_tab") ?: ""
        val openAction = intent?.getStringExtra("action") ?: ""
        val preferences = getSharedPreferences("walker_info_preferences", MODE_PRIVATE)
        setContent {
            var darkTheme by remember { mutableStateOf(preferences.getBoolean("dark_theme", true)) }
            WalkerInfoTheme(darkTheme = darkTheme) {
                App(
                    repository = repository,
                    darkTheme = darkTheme,
                    initialTab = when (openTab) { "weather" -> 1; "info" -> 2; else -> 0 },
                    initialAction = openAction,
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
    onDarkThemeChange: (Boolean) -> Unit,
    initialTab: Int = 0,
    initialAction: String = ""
) {
    val people by repository.people.collectAsState()
    val weather by repository.weather.collectAsState()
    val house by repository.house.collectAsState()
    val cameras by repository.cameras.collectAsState()
    val waste by repository.waste.collectAsState()
    val climateWeek by repository.climateWeek.collectAsState()
    val cacheUpdatedAt by repository.cacheUpdatedAt.collectAsState()
    val houseDangerCount = house.count { item ->
        val severity = houseStatusLabel(item).second
        (item.group == "Smoke & CO (X-Sense)" && item.entityId.contains("alarm_status") && item.state == "on") ||
            (item.group == "Smoke & CO (X-Sense)" && item.entityId.contains("life_end") && item.state == "on") ||
            (item.group == "Water & leaks" && item.state == "on") ||
            (item.group == "Batteries" && severity == 2) ||
            (item.group == "Doors & locks" && severity == 2)
    }
    val weatherAlertCount = weather.alerts.size
    val appContext = LocalContext.current
    var mapStyle by remember {
        mutableStateOf(
            appContext.getSharedPreferences("walker_prefs", Context.MODE_PRIVATE).getString("map_style", "standard") ?: "standard"
        )
    }
    var arrivalAlerts by remember { mutableStateOf(com.walker.walkerinfo.data.ArrivalAlerts.isEnabled(appContext)) }
    var arrivalSpeak by remember { mutableStateOf(com.walker.walkerinfo.data.ArrivalAlerts.isSpeakEnabled(appContext)) }
    val notifPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            com.walker.walkerinfo.data.ArrivalAlerts.setEnabled(appContext, true)
            arrivalAlerts = true
        } else {
            Toast.makeText(appContext, "Notifications not granted — arrival alerts stay off.", Toast.LENGTH_LONG).show()
        }
    }
    var weatherAlerts by remember { mutableStateOf(com.walker.walkerinfo.data.WeatherAlerts.isEnabled(appContext)) }
    var weatherSpeak by remember { mutableStateOf(com.walker.walkerinfo.data.WeatherAlerts.isSpeakEnabled(appContext)) }
    var wasteReminders by remember { mutableStateOf(com.walker.walkerinfo.data.WasteReminders.isEnabled(appContext)) }
    var wasteSpeak by remember { mutableStateOf(com.walker.walkerinfo.data.WasteReminders.isSpeakEnabled(appContext)) }
    var doorAlerts by remember { mutableStateOf(com.walker.walkerinfo.data.DoorAlerts.isEnabled(appContext)) }
    var doorSpeak by remember { mutableStateOf(com.walker.walkerinfo.data.DoorAlerts.isSpeakEnabled(appContext)) }
    var honorDndSpeak by remember { mutableStateOf(com.walker.walkerinfo.data.Speaker.honorDndEnabled(appContext)) }
    val weatherNotifPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            com.walker.walkerinfo.data.WeatherAlerts.setEnabled(appContext, true)
            weatherAlerts = true
        } else {
            Toast.makeText(appContext, "Notifications not granted — weather alerts stay off.", Toast.LENGTH_LONG).show()
        }
    }
    val wasteNotifPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            com.walker.walkerinfo.data.WasteReminders.setEnabled(appContext, true)
            wasteReminders = true
        } else {
            Toast.makeText(appContext, "Notifications not granted — waste reminders stay off.", Toast.LENGTH_LONG).show()
        }
    }
    val doorNotifPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            com.walker.walkerinfo.data.DoorAlerts.setEnabled(appContext, true)
            doorAlerts = true
        } else {
            Toast.makeText(appContext, "Notifications not granted — door alerts stay off.", Toast.LENGTH_LONG).show()
        }
    }
    var selectedTab by remember { mutableStateOf(initialTab) }
    var status by remember { mutableStateOf("Not connected") }
    var selectedPersonId by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    var diagnosticsOpen by remember { mutableStateOf(false) }
    var settingsPageOpen by remember { mutableStateOf(false) }
    var zoomRequest by remember { mutableStateOf(0) }
    var focusRequest by remember { mutableStateOf(0) }
    var url by remember { mutableStateOf(repository.getUrl()) }
    var token by remember { mutableStateOf(repository.getToken()) }
    var frigateUrl by remember { mutableStateOf(getFrigateUrl(appContext)) }
    var appUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var updateDismissed by remember { mutableStateOf(false) }
    var lastUpdateCheck by remember { mutableLongStateOf(0L) }
    val updateContext = LocalContext.current
    val updateScope = rememberCoroutineScope()

    var pendingNotifEnable by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showNotifOffer by remember { mutableStateOf(false) }

    fun setArrivalAlertsEnabled(enabled: Boolean) {
        if (!enabled) {
            com.walker.walkerinfo.data.ArrivalAlerts.setEnabled(appContext, false)
            arrivalAlerts = false
        } else if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotifEnable = { setArrivalAlertsEnabled(true) }; showNotifOffer = true
        } else {
            com.walker.walkerinfo.data.ArrivalAlerts.setEnabled(appContext, true)
            arrivalAlerts = true
            Toast.makeText(appContext, "Arrival alerts on — checked every 15 minutes.", Toast.LENGTH_LONG).show()
        }
    }

    fun setWeatherAlertsEnabled(enabled: Boolean) {
        if (!enabled) {
            com.walker.walkerinfo.data.WeatherAlerts.setEnabled(appContext, false)
            weatherAlerts = false
        } else if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotifEnable = { setWeatherAlertsEnabled(true) }; showNotifOffer = true
        } else {
            com.walker.walkerinfo.data.WeatherAlerts.setEnabled(appContext, true)
            weatherAlerts = true
            Toast.makeText(appContext, "Weather alerts on — checked every 15 minutes.", Toast.LENGTH_LONG).show()
        }
    }

    fun setArrivalSpeakEnabled(enabled: Boolean) {
        com.walker.walkerinfo.data.ArrivalAlerts.setSpeakEnabled(appContext, enabled)
        arrivalSpeak = enabled
    }

    fun setWeatherSpeakEnabled(enabled: Boolean) {
        com.walker.walkerinfo.data.WeatherAlerts.setSpeakEnabled(appContext, enabled)
        weatherSpeak = enabled
    }

    fun setWasteRemindersEnabled(enabled: Boolean) {
        if (!enabled) {
            com.walker.walkerinfo.data.WasteReminders.setEnabled(appContext, false)
            wasteReminders = false
        } else if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotifEnable = { setWasteRemindersEnabled(true) }; showNotifOffer = true
        } else {
            com.walker.walkerinfo.data.WasteReminders.setEnabled(appContext, true)
            wasteReminders = true
            Toast.makeText(appContext, "Waste reminders on — checked every 15 minutes.", Toast.LENGTH_LONG).show()
        }
    }

    fun setWasteSpeakEnabled(enabled: Boolean) {
        com.walker.walkerinfo.data.WasteReminders.setSpeakEnabled(appContext, enabled)
        wasteSpeak = enabled
    }

    fun setHonorDndSpeakEnabled(enabled: Boolean) {
        com.walker.walkerinfo.data.Speaker.setHonorDndEnabled(appContext, enabled)
        honorDndSpeak = enabled
    }

    fun setDoorAlertsEnabled(enabled: Boolean) {
        if (!enabled) {
            com.walker.walkerinfo.data.DoorAlerts.setEnabled(appContext, false)
            doorAlerts = false
        } else if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotifEnable = { setDoorAlertsEnabled(true) }; showNotifOffer = true
        } else {
            com.walker.walkerinfo.data.DoorAlerts.setEnabled(appContext, true)
            doorAlerts = true
            Toast.makeText(appContext, "Door alerts on — checked every 15 minutes.", Toast.LENGTH_LONG).show()
        }
    }

    fun setDoorSpeakEnabled(enabled: Boolean) {
        com.walker.walkerinfo.data.DoorAlerts.setSpeakEnabled(appContext, enabled)
        doorSpeak = enabled
    }

    fun grantAllSuite() {
        when {
            !SuiteGrants.isInstalled(appContext) ->
                Toast.makeText(appContext, "Install Shizuku first", Toast.LENGTH_LONG).show()
            !SuiteGrants.isRunning() ->
                Toast.makeText(appContext, "Shizuku server not running — open Shizuku to start it", Toast.LENGTH_LONG).show()
            else -> {
                val started = SuiteGrants.grantAll(appContext)
                Toast.makeText(
                    appContext,
                    if (started) "Granting all Walker permissions…" else "Shizuku grant failed",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    if (showNotifOffer && pendingNotifEnable != null) {
        AlertDialog(
            onDismissRequest = { showNotifOffer = false; pendingNotifEnable = null },
            title = { Text("Notifications permission") },
            text = { Text("Grant notifications (and other Walker permissions) through Shizuku, or allow them manually.") },
            confirmButton = {
                TextButton(onClick = {
                    when {
                        !SuiteGrants.isInstalled(appContext) ->
                            Toast.makeText(appContext, "Install Shizuku first", Toast.LENGTH_LONG).show()
                        !SuiteGrants.isRunning() ->
                            Toast.makeText(appContext, "Shizuku server not running — open Shizuku to start it", Toast.LENGTH_LONG).show()
                        else -> {
                            val prevDone = SuiteGrants.onDone
                            SuiteGrants.onDone = {
                                SuiteGrants.onDone = prevDone
                                val action = pendingNotifEnable
                                pendingNotifEnable = null
                                showNotifOffer = false
                                action?.invoke()
                            }
                            val started = SuiteGrants.grantAll(appContext)
                            if (!started) {
                                SuiteGrants.onDone = prevDone
                                Toast.makeText(appContext, "Shizuku grant failed", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(appContext, "Granting all Walker permissions…", Toast.LENGTH_SHORT).show()
                                showNotifOffer = false
                            }
                        }
                    }
                }) { Text("Grant via Shizuku") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val action = pendingNotifEnable
                    pendingNotifEnable = null
                    showNotifOffer = false
                    action?.invoke()
                }) { Text("Allow manually") }
            },
        )
    }

    fun checkForUpdates() {
        Toast.makeText(updateContext, "Checking GitHub for updates…", Toast.LENGTH_SHORT).show()
        updateScope.launch {
            when (val outcome = UpdateChecker.checkVerbose(updateContext, "walker-info")) {
                is UpdateChecker.UpdateCheckOutcome.Found -> { appUpdate = outcome.update; updateDismissed = false }
                is UpdateChecker.UpdateCheckOutcome.UpToDate ->
                    Toast.makeText(updateContext, "You're up to date (v${UpdateChecker.installedVersion(updateContext)}; latest is v${outcome.latestTag})", Toast.LENGTH_LONG).show()
                is UpdateChecker.UpdateCheckOutcome.Failed ->
                    Toast.makeText(updateContext, outcome.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun openClimate() {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage("com.walker.walkerclimate")
        if (launchIntent != null) {
            appContext.startActivity(launchIntent)
        } else {
            selectedTab = 1
        }
    }

    fun reconnectRepository() {
        repository.disconnect()
        repository.connect { status = it }
    }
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

    // Deep links from the widget sections and launcher shortcuts.
    LaunchedEffect(initialAction) {
        when (initialAction) {
            "refresh_weather" -> repository.refreshWeatherForecasts()
            "zoom_people" -> zoomRequest++
        }
    }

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
                                    text = { Text("Zoom to people") },
                                    onClick = {
                                        menuOpen = false
                                        selectedTab = 0
                                        selectedPersonId = null
                                        zoomRequest++
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Open Walker Climate") },
                                    onClick = {
                                        menuOpen = false
                                        openClimate()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (mapStyle == "hybrid") "Map style: Satellite" else "Map style: Standard") },
                                    onClick = {
                                        menuOpen = false
                                        selectedTab = 0
                                        mapStyle = if (mapStyle == "hybrid") "standard" else "hybrid"
                                        appContext.getSharedPreferences("walker_prefs", Context.MODE_PRIVATE)
                                            .edit().putString("map_style", mapStyle).apply()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (darkTheme) "Switch to light theme" else "Switch to dark theme") },
                                    onClick = { menuOpen = false; onDarkThemeChange(!darkTheme) }
                                )
                                DropdownMenuItem(
                                    text = { Text("Settings") },
                                    onClick = { menuOpen = false; settingsPageOpen = true }
                                )
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Text("👥") },
                    label = { Text("People") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { openClimate() },
                    icon = { Text("🌤️") },
                    label = { Text("Climate") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {
                        BadgedBox(badge = {
                            if (houseDangerCount > 0) Badge { Text("$houseDangerCount") }
                        }) { Text("🏠") }
                    },
                    label = { Text("Info") }
                )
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
                // The strip is drawn last inside the Box (on top) with space
                // reserved for it in the inner Column: the osmdroid AndroidView
                // map can paint over earlier siblings, which hid the strip
                // when it was a plain Column child above the map.
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Column(Modifier.fillMaxSize()) {
                        if (people.isNotEmpty()) {
                            Spacer(Modifier.height(44.dp))
                        }
                        PeopleMap(
                            people = people,
                            zoomRequest = zoomRequest,
                            focusRequest = focusRequest,
                            selectedPersonId = selectedPersonId,
                            onPersonSelected = { id ->
                                selectedPersonId = id
                                if (id != null) focusRequest++
                            },
                            mapStyle = mapStyle,
                            modifier = Modifier.weight(0.36f).fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 10.dp).clip(RoundedCornerShape(12.dp))
                        )
                        PeopleHistory(
                            people = people,
                            selectedPersonId = selectedPersonId,
                            onPersonSelected = { selectedPersonId = it },
                            repository = repository,
                            modifier = Modifier.weight(0.64f).fillMaxWidth()
                        )
                    }
                    if (people.isNotEmpty()) {
                        Row(
                            modifier = Modifier.align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (selectedPersonId != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.clickable {
                                        selectedPersonId = null
                                        zoomRequest++
                                    }
                                ) {
                                    Text(
                                        "Family",
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        maxLines = 1
                                    )
                                }
                            }
                            people.forEach { person ->
                                val isHome = person.state == "home"
                                Surface(
                                    color = if (isHome) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.clickable {
                                        selectedPersonId = person.entityId
                                        focusRequest++
                                    }
                                ) {
                                    Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            color = if (isHome) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            shape = CircleShape,
                                            modifier = Modifier.size(10.dp)
                                        ) {}
                                        Spacer(Modifier.width(7.dp))
                                        Text(person.friendlyName, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = { reconnectRepository() },
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 52.dp, end = 12.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                    ) { Text("⟳", style = MaterialTheme.typography.titleLarge) }
                }
            } else if (selectedTab == 1) {
                // The Weather tab was replaced by a link to Walker Climate
                // (the tab bar entry launches Climate directly when installed;
                // deep links such as the widget's old weather section land here).
                ClimateLinkScreen(modifier = Modifier.weight(1f).fillMaxWidth())
            } else {
                HouseInfoScreen(
                    house = house,
                    waste = waste,
                    climateWeek = climateWeek,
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
                    OutlinedTextField(
                        value = frigateUrl,
                        onValueChange = { frigateUrl = it },
                        label = { Text("Frigate URL") },
                        placeholder = { Text("https://frigate.example.com") },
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
                    setFrigateUrl(appContext, frigateUrl)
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

    if (settingsPageOpen) {
        SettingsDialog(
            darkTheme = darkTheme,
            onDarkThemeChange = { onDarkThemeChange(it) },
            arrivalAlertsOn = arrivalAlerts,
            onArrivalAlertsChange = { setArrivalAlertsEnabled(it) },
            weatherAlertsOn = weatherAlerts,
            onWeatherAlertsChange = { setWeatherAlertsEnabled(it) },
            arrivalSpeakOn = arrivalSpeak,
            onArrivalSpeakChange = { setArrivalSpeakEnabled(it) },
            weatherSpeakOn = weatherSpeak,
            onWeatherSpeakChange = { setWeatherSpeakEnabled(it) },
            wasteRemindersOn = wasteReminders,
            onWasteRemindersChange = { setWasteRemindersEnabled(it) },
            wasteSpeakOn = wasteSpeak,
            onWasteSpeakChange = { setWasteSpeakEnabled(it) },
            doorAlertsOn = doorAlerts,
            onDoorAlertsChange = { setDoorAlertsEnabled(it) },
            doorSpeakOn = doorSpeak,
            onDoorSpeakChange = { setDoorSpeakEnabled(it) },
            honorDndOn = honorDndSpeak,
            onHonorDndChange = { setHonorDndSpeakEnabled(it) },
            onTestVoice = {
                updateScope.launch {
                    Speaker.speak(appContext, "Walker Info test voice. Arrival, weather and waste announcements will sound like this.", userInitiated = true)
                }
            },
            onOpenConnection = { settingsPageOpen = false; settingsOpen = true },
            onReconnect = { reconnectRepository() },
            onCheckForUpdates = { checkForUpdates() },
            onGrantAll = { grantAllSuite() },
            onDiagnostics = { settingsPageOpen = false; diagnosticsOpen = true },
            onAbout = { settingsPageOpen = false; aboutOpen = true },
            onDismiss = { settingsPageOpen = false }
        )
    }

    if (diagnosticsOpen) {
        DiagnosticsDialog(repository, status, cacheUpdatedAt) { diagnosticsOpen = false }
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
                    """Version ${UpdateChecker.installedVersion(appContext)}

Shows Home Assistant people, their location-history helpers, and when each helper last changed — with Call/Text buttons per person (in the list and on the map), phone battery, place names, distance from home, today's home/away timeline, and drive times. Optional arrival alerts every 15 minutes, each optionally spoken aloud. Includes current conditions, Pirate Weather sensors, alerts, rain-starting-soon, Frigate camera snapshots, and horizontally scrolling hourly and daily forecasts (temperature, conditions, precipitation, high/low, and wind).

Developed by John Walker

Map data © OpenStreetMap contributors."""
                )
            },
            confirmButton = { TextButton(onClick = { aboutOpen = false }) { Text("Done") } }
        )
    }
}

@Composable
private fun SettingsDialog(
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    arrivalAlertsOn: Boolean,
    onArrivalAlertsChange: (Boolean) -> Unit,
    weatherAlertsOn: Boolean,
    onWeatherAlertsChange: (Boolean) -> Unit,
    arrivalSpeakOn: Boolean,
    onArrivalSpeakChange: (Boolean) -> Unit,
    weatherSpeakOn: Boolean,
    onWeatherSpeakChange: (Boolean) -> Unit,
    wasteRemindersOn: Boolean,
    onWasteRemindersChange: (Boolean) -> Unit,
    wasteSpeakOn: Boolean,
    onWasteSpeakChange: (Boolean) -> Unit,
    doorAlertsOn: Boolean,
    onDoorAlertsChange: (Boolean) -> Unit,
    doorSpeakOn: Boolean,
    onDoorSpeakChange: (Boolean) -> Unit,
    honorDndOn: Boolean,
    onHonorDndChange: (Boolean) -> Unit,
    onTestVoice: () -> Unit,
    onOpenConnection: () -> Unit,
    onReconnect: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onGrantAll: () -> Unit,
    onDiagnostics: () -> Unit,
    onAbout: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(10.dp))
                Text("CONNECTION", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                SettingsRow("Home Assistant settings", "URL, token, Frigate URL") { onOpenConnection() }
                SettingsRow("Reconnect", "Disconnect and reconnect to Home Assistant") { onReconnect() }
                Spacer(Modifier.height(10.dp))
                Text("NOTIFICATIONS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                SettingsSwitchRow("Arrival alerts", "Arrived/left home, checked every 15 minutes", arrivalAlertsOn, onArrivalAlertsChange)
                SettingsSwitchRow("Weather alerts", "New Pirate Weather alerts, checked every 15 minutes", weatherAlertsOn, onWeatherAlertsChange)
                SettingsSwitchRow("Speak arrival alerts aloud", "Announce arrivals/departures with the device voice", arrivalSpeakOn, onArrivalSpeakChange)
                SettingsSwitchRow("Speak weather alerts aloud", "Announce new weather alerts with the device voice", weatherSpeakOn, onWeatherSpeakChange)
                SettingsSwitchRow("Waste reminders", "Put bins out tonight / bring back in — checked every 15 minutes", wasteRemindersOn, onWasteRemindersChange)
                SettingsSwitchRow("Speak waste reminders aloud", "Announce waste reminders with the device voice", wasteSpeakOn, onWasteSpeakChange)
                SettingsSwitchRow("Door alerts", "Notify if a door is left open over 15 minutes", doorAlertsOn, onDoorAlertsChange)
                SettingsSwitchRow("Speak door alerts aloud", "Announce door alerts with the device voice", doorSpeakOn, onDoorSpeakChange)
                SettingsSwitchRow("Respect Do Not Disturb", "Voice announcements pause while DND is on or the phone is face down", honorDndOn, onHonorDndChange)
                SettingsRow("Test voice", "Hear a sample announcement") { onTestVoice() }
                Spacer(Modifier.height(10.dp))
                Text("APPEARANCE", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                SettingsSwitchRow("Dark theme", "Light or dark app theme", darkTheme, onDarkThemeChange)
                Spacer(Modifier.height(10.dp))
                Text("APP", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                SettingsRow("Check for updates", "Look for a new version on GitHub") { onCheckForUpdates() }
                SettingsRow("Grant all permissions", "Suite-wide via Shizuku (all Walker apps)") { onGrantAll() }
                SettingsRow("Diagnostics", "Connection, sync and forecast health") { onDiagnostics() }
                SettingsRow("About Walker Info", "Version and feature summary") { onAbout() }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Walker Info v${UpdateChecker.installedVersion(context)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SettingsSwitchRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun DiagnosticsDialog(
    repository: HomeAssistantRepository,
    status: String,
    cacheUpdatedAt: Long?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    fun age(timestamp: Long): String {
        if (timestamp <= 0L) return "never"
        val seconds = ((System.currentTimeMillis() - timestamp) / 1000).coerceAtLeast(0)
        return when {
            seconds < 60 -> "${seconds}s ago"
            seconds < 3600 -> "${seconds / 60}m ago"
            seconds < 86400 -> "${seconds / 3600}h ago"
            else -> "${seconds / 86400}d ago"
        }
    }
    val host = repository.getUrl().substringAfter("://").substringBefore("/").ifBlank { "(not set)" }
    val text = listOf(
        "Walker Info v${UpdateChecker.installedVersion(context)}",
        "Home Assistant: $host",
        "Status: $status",
        "HA websocket last message: ${age(repository.diagnosticsLastMessageAt())}",
        "States tracked: ${repository.diagnosticsStateCount()}",
        "Reconnect attempt: ${repository.diagnosticsReconnectAttempt()}",
        "Last forecast fetch: ${age(repository.diagnosticsForecastAt())} — ${repository.diagnosticsForecastResult()}",
        "Cached snapshot: ${cacheUpdatedAt?.let { formatCacheTime(it) } ?: "none"}"
    ).joinToString("\n")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Diagnostics") },
        text = { Text(text, style = MaterialTheme.typography.bodySmall) },
        dismissButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(text))
                Toast.makeText(context, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy") }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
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

@OptIn(ExperimentalTextApi::class)
private val TallTempFontFamily = FontFamily(
    Font(
        R.font.google_sans_flex,
        FontWeight.Normal,
        variationSettings = FontVariation.Settings(
            FontVariation.width(52f),
            FontVariation.Setting("ROND", 100f)
        )
    )
)

/** Full-screen ambient gradient by HA weather condition (Overcast-style). */
private fun conditionGradient(condition: String, dark: Boolean): Brush {
    val stops = when (condition) {
        "sunny" -> if (dark) listOf(Color(0xFF0B1E3A), Color(0xFF14406E)) else listOf(Color(0xFF4A90D9), Color(0xFFBFE3FF))
        "clear-night" -> listOf(Color(0xFF070B1E), Color(0xFF17264A))
        "rain", "pouring", "drizzle", "lightning", "lightning-rainy", "hail" ->
            if (dark) listOf(Color(0xFF101820), Color(0xFF22303E)) else listOf(Color(0xFF5B7A99), Color(0xFFB9CBD9))
        "snow", "snowy-rainy" ->
            if (dark) listOf(Color(0xFF1B2735), Color(0xFF33455A)) else listOf(Color(0xFFDCE9F5), Color(0xFFF4F9FF))
        else -> if (dark) listOf(Color(0xFF14181D), Color(0xFF1E242E)) else listOf(Color(0xFFF2F5F9), Color(0xFFE3EAF2))
    }
    return Brush.verticalGradient(stops)
}

/** Animated weather backdrop (rain streaks, drifting snow, sun glow, stars). */
@Composable
private fun WeatherEffectLayer(icon: String, modifier: Modifier = Modifier) {
    val effect = when (icon) {
        "rain", "pouring", "drizzle", "lightning", "lightning-rainy", "hail" -> "rain"
        "snow", "snowy-rainy" -> "snow"
        "sunny" -> "sun"
        "clear-night" -> "stars"
        else -> "none"
    }
    if (effect == "none") return
    val duration = if (effect == "rain") 650 else 5000
    val transition = rememberInfiniteTransition(label = "weather-effect")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = duration, easing = LinearEasing), RepeatMode.Restart),
        label = "weather-effect-progress"
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        when (effect) {
            "sun" -> {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFFFC94D).copy(alpha = 0.35f), Color.Transparent),
                        center = Offset(w * 0.85f, h * 0.15f),
                        radius = w * 0.55f
                    ),
                    radius = w * 0.55f,
                    center = Offset(w * 0.85f, h * 0.15f)
                )
            }
            "stars" -> {
                for (i in 0 until 60) {
                    val x = ((i * 137) % 1000) / 1000f * w
                    val y = ((i * 89) % 1000) / 1000f * h
                    drawCircle(Color.White.copy(alpha = 0.25f + (i % 5) * 0.12f), radius = 1.6f, center = Offset(x, y))
                }
            }
            "rain" -> {
                val count = (w / 14).toInt().coerceIn(40, 140)
                for (i in 0 until count) {
                    val seedX = ((i * 97) % 1000) / 1000f
                    val seedY = ((i * 57) % 1000) / 1000f
                    val x = seedX * w
                    val y = ((seedY + progress) % 1f) * h
                    drawLine(Color(0xFF7FB2E5).copy(alpha = 0.35f), Offset(x, y), Offset(x - 4f, y + 14f), strokeWidth = 2f)
                }
            }
            "snow" -> {
                val count = (w / 16).toInt().coerceIn(30, 110)
                val drift = kotlin.math.sin(progress * 6.283f)
                for (i in 0 until count) {
                    val seedX = ((i * 131) % 1000) / 1000f
                    val seedY = ((i * 71) % 1000) / 1000f
                    val x = (seedX * w + drift * 10f * (i % 3 + 1)).coerceIn(0f, w)
                    val y = ((seedY + progress) % 1f) * h
                    drawCircle(Color.White.copy(alpha = 0.75f), radius = 2f + (i % 3), center = Offset(x, y))
                }
            }
        }
    }
}

private fun moonPhaseText(date: LocalDate): String {
    val synodic = 29.53058867
    val knownNewMoon = LocalDate.of(2000, 1, 6).toEpochDay().toDouble()
    val age = (((date.toEpochDay() - knownNewMoon) % synodic) + synodic) % synodic
    val illumination = (1 - kotlin.math.cos(2 * Math.PI * age / synodic)) / 2
    val emoji = when {
        age < 1.84 -> "🌑"
        age < 5.53 -> "🌒"
        age < 9.22 -> "🌓"
        age < 12.91 -> "🌔"
        age < 16.61 -> "🌕"
        age < 20.30 -> "🌖"
        age < 23.99 -> "🌗"
        age < 27.68 -> "🌘"
        else -> "🌑"
    }
    return "$emoji ${kotlin.math.round(illumination * 100).toInt()}% lit"
}

/** Landing screen for the old Weather tab slot: a link to Walker Climate. */
@Composable
private fun ClimateLinkScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("🌤️", style = MaterialTheme.typography.displayLarge)
        Text("Walker Climate", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Weather now lives in Walker Climate.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = {
            val launchIntent = context.packageManager.getLaunchIntentForPackage("com.walker.walkerclimate")
            if (launchIntent != null) {
                context.startActivity(launchIntent)
            } else {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/johnwalk61/walker-climate/releases"))
                    )
                }
            }
        }) { Text("Open Walker Climate") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PirateWeatherScreen(
    weather: PirateWeatherData,
    house: List<HouseStatusItem>,
    darkTheme: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    var query by remember { mutableStateOf("") }
    // Accumulated scroll distance drives the hero temperature shrink (Overcast-style).
    var totalScrollPx by remember { mutableFloatStateOf(0f) }
    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                totalScrollPx = (totalScrollPx - consumed.y).coerceAtLeast(0f)
                return super.onPostScroll(consumed, available, source)
            }
        }
    }
    // Long sensor groups start collapsed; summaries and forecasts start open.
    var expandedSections by remember {
        mutableStateOf(setOf("Forecast summaries"))
    }
    fun toggle(section: String) {
        expandedSections = if (section in expandedSections) expandedSections - section else expandedSections + section
    }
    val temperatureUnit = weather.currentFields.firstOrNull { it.label.equals("Temperature", true) }?.unit?.ifBlank { "°" } ?: "°"
    val windUnit = weather.currentFields.firstOrNull { it.label.contains("wind speed", true) }?.unit?.ifBlank { "" }.orEmpty()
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
    Box(modifier.background(conditionGradient(weather.condition, darkTheme))) {
        WeatherEffectLayer(icon = weather.condition, modifier = Modifier.matchParentSize())
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = weather.forecastLoading,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).nestedScroll(nestedScrollConnection),
        contentPadding = PaddingValues(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            val staleMinutes = ageInMinutes(weather.updatedAt)
            val isStale = staleMinutes != null && staleMinutes > 30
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
                        Text("Now", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        val temperature = weather.currentFields.firstOrNull { it.label.equals("Temperature", true) }
                        val shrinkDistancePx = with(LocalDensity.current) { 140.dp.toPx() }
                        val collapseProgress = (totalScrollPx / shrinkDistancePx).coerceIn(0f, 1f)
                        val heroTempSize = 84f + (40f - 84f) * collapseProgress
                        val heroEmojiSize = 36f + (20f - 36f) * collapseProgress
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = (8f - 6f * collapseProgress).dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(weatherEmoji(weather.condition), fontSize = heroEmojiSize.sp)
                            if (temperature != null) {
                                val roundedTemp = temperature.value.toDoubleOrNull()
                                    ?.let { kotlin.math.round(it).toInt().toString() } ?: temperature.value
                                Row(verticalAlignment = Alignment.Top) {
                                    Text(
                                        roundedTemp,
                                        fontFamily = TallTempFontFamily,
                                        fontSize = heroTempSize.sp,
                                        lineHeight = (heroTempSize * 0.88f).sp,
                                        letterSpacing = ((-2f + 1.5f * collapseProgress).sp)
                                    )
                                    if (temperature.unit.isNotBlank()) {
                                        Text(
                                            temperature.unit,
                                            fontFamily = TallTempFontFamily,
                                            fontSize = (28f + (18f - 28f) * collapseProgress).sp,
                                            lineHeight = (28f + (18f - 28f) * collapseProgress).sp,
                                            modifier = Modifier.padding(top = (10f - 4f * collapseProgress).dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                weather.condition.replace('-', ' ').replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1
                            )
                        }
                        WeatherFieldsGrid(
                            weather.currentFields.filterNot { it.label.equals("Temperature", true) } +
                                WeatherField("Moon", moonPhaseText(LocalDate.now()), "")
                        )
                    }
                }
            }
            item { TodaySummaryBlock(weather, todaySensors, temperatureUnit, windUnit) }
            if (weather.hourlyForecast.isNotEmpty()) {
                item { HourlyForecastStrip(weather.hourlyForecast, temperatureUnit, windUnit) }
            }
            if (weather.dailyForecast.isNotEmpty()) {
                item { DailyForecastStrip(weather.dailyForecast, temperatureUnit, windUnit) }
            weather.latitude?.let { lat ->
                weather.longitude?.let { lon ->
                    item { RadarCard(latitude = lat, longitude = lon) }
                }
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
                        title = "Today details",
                        sensors = todaySensors,
                        expanded = "Today details" in expandedSections,
                        onToggle = { toggle("Today details") }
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
private fun TodaySummaryBlock(
    weather: PirateWeatherData,
    todaySensors: List<PirateWeatherSensor>,
    temperatureUnit: String,
    windUnit: String
) {
    val dailyToday = weather.dailyForecast.firstOrNull()
    val zone = ZoneId.systemDefault()
    val refDate = dailyToday?.let { forecastInstant(it.dateTime)?.atZone(zone)?.toLocalDate() }
        ?: LocalDate.now(zone)
    val hourlyToday = weather.hourlyForecast.filter { entry ->
        forecastInstant(entry.dateTime)?.atZone(zone)?.toLocalDate() == refDate
    }
    val hourlyTemps = hourlyToday.mapNotNull { forecastTemperature(it) }
    val dailyHigh = dailyToday?.let { forecastHighField(it) }
    val dailyLow = dailyToday?.let { forecastLowField(it) }
    val highValue = dailyHigh?.value?.toDoubleOrNull() ?: hourlyTemps.maxOrNull()
    val lowValue = dailyLow?.value?.toDoubleOrNull() ?: hourlyTemps.minOrNull()
    val precipField = dailyToday?.let { forecastPrecipField(it) }
        ?: hourlyToday.mapNotNull { forecastPrecipField(it) }
            .maxByOrNull { precipPercent(it) ?: -1 }
    val windField = dailyToday?.let { forecastWindField(it) }
        ?: hourlyToday.firstNotNullOfOrNull { forecastWindField(it) }
        ?: weather.currentFields.firstOrNull { it.label.contains("wind speed", true) }
    val windBearingField = dailyToday?.let { forecastWindBearingField(it) }
        ?: hourlyToday.firstNotNullOfOrNull { forecastWindBearingField(it) }
    val condition = dailyToday?.condition
        ?: hourlyToday.firstOrNull { it.condition != null }?.condition
        ?: weather.condition.takeIf { it.isNotBlank() }
    if (dailyToday == null && hourlyToday.isEmpty() && todaySensors.isEmpty()) return

    val summaryFields = mutableListOf<WeatherField>()
    precipField?.let { summaryFields += WeatherField("Precipitation chance", precipText(it)) }
    windField?.let { summaryFields += WeatherField("Wind", windText(it, windBearingField, windUnit)) }
    todaySensors.firstOrNull { it.name.contains("sunrise", true) || it.entityId.contains("sunrise", true) }?.let {
        summaryFields += WeatherField("Sunrise", formatSensorTime(it.value))
    }
    todaySensors.firstOrNull { it.name.contains("sunset", true) || it.entityId.contains("sunset", true) }?.let {
        summaryFields += WeatherField("Sunset", formatSensorTime(it.value))
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Today", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f), maxLines = 1)
                Text(
                    java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()).format(refDate),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            if (condition != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(weatherEmoji(condition), style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        condition.replace('-', ' ').replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1
                    )
                }
            }
            if (highValue != null || lowValue != null) {
                val parts = buildList {
                    highValue?.let { add("High ${formatTemperatureValue(it, temperatureUnit)}") }
                    lowValue?.let { add("Low ${formatTemperatureValue(it, temperatureUnit)}") }
                }
                Text(parts.joinToString("  ·  "), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
            }
            if (summaryFields.isNotEmpty()) WeatherFieldsGrid(summaryFields)
        }
    }
}

@Composable
private fun HourlyForecastStrip(
    forecast: List<WeatherForecastEntry>,
    temperatureUnit: String,
    windUnit: String
) {
    val temps = forecast.mapNotNull { forecastTemperature(it) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hourly", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f), maxLines = 1)
            if (temps.isNotEmpty()) {
                Text(
                    "Low ${formatTemperatureValue(temps.min(), temperatureUnit)} · High ${formatTemperatureValue(temps.max(), temperatureUnit)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            itemsIndexed(forecast, key = { index, entry -> "$index-${entry.dateTime}" }) { index, entry ->
                val tempField = forecastTemperatureField(entry)
                val precipField = forecastPrecipField(entry)
                Card(Modifier.width(100.dp).height(190.dp)) {
                    Column(
                        Modifier.fillMaxSize().padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            if (index == 0) "Now" else formatForecastHour(entry.dateTime),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1
                        )
                        Text(entry.condition?.let { weatherEmoji(it) } ?: "🌤️", style = MaterialTheme.typography.headlineLarge)
                        Text(
                            tempField?.let { formatTemperatureField(it, temperatureUnit) } ?: "—",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                        Text("💧 ${precipField?.let { precipText(it) } ?: "—"}", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        Text(
                            forecastWindField(entry)?.let { "🌬️ ${windText(it, forecastWindBearingField(entry), windUnit)}" } ?: "🌬️ —",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                        Text(
                            entry.condition?.replace('-', ' ')?.replaceFirstChar { it.uppercase() } ?: "—",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyForecastStrip(
    forecast: List<WeatherForecastEntry>,
    temperatureUnit: String,
    windUnit: String
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Daily", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            itemsIndexed(forecast, key = { index, entry -> "$index-${entry.dateTime}" }) { index, entry ->
                val highField = forecastHighField(entry)
                val lowField = forecastLowField(entry)
                val precipField = forecastPrecipField(entry)
                Card(Modifier.width(132.dp).height(196.dp)) {
                    Column(
                        Modifier.fillMaxSize().padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            if (index == 0) "Today" else formatForecastDay(entry.dateTime),
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                        Text(entry.condition?.let { weatherEmoji(it) } ?: "🌤️", style = MaterialTheme.typography.headlineLarge)
                        Text(
                            entry.condition?.replace('-', ' ')?.replaceFirstChar { it.uppercase() } ?: "—",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2
                        )
                        val highText = highField?.let { formatTemperatureField(it, temperatureUnit) } ?: "—"
                        val lowText = lowField?.let { formatTemperatureField(it, temperatureUnit) } ?: "—"
                        Text("↑ $highText", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                        Text("↓ $lowText", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.secondary, maxLines = 1)
                        Text("💧 ${precipField?.let { precipText(it) } ?: "—"}", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        Text(
                            forecastWindField(entry)?.let { "🌬️ ${windText(it, forecastWindBearingField(entry), windUnit)}" } ?: "🌬️ —",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

private fun forecastInstant(value: String): Instant? =
    runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(value).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()

private fun WeatherForecastEntry.fieldByLabels(vararg labels: String): WeatherField? =
    fields.firstOrNull { field -> labels.any { field.label.equals(it, ignoreCase = true) } }

private fun forecastTemperatureField(entry: WeatherForecastEntry): WeatherField? =
    entry.fieldByLabels("Temperature", "Apparent temperature")

private fun forecastTemperature(entry: WeatherForecastEntry): Double? =
    forecastTemperatureField(entry)?.value?.toDoubleOrNull()

private fun forecastHighField(entry: WeatherForecastEntry): WeatherField? =
    entry.fieldByLabels("Temperature", "High temperature", "Temperature high", "Max temperature", "Maximum temperature")

private fun forecastLowField(entry: WeatherForecastEntry): WeatherField? =
    entry.fieldByLabels(
        "Templow", "Low temperature", "Temperature low", "Overnight low temperature",
        "Min temperature", "Minimum temperature", "Apparent temperature low"
    )

private fun forecastPrecipField(entry: WeatherForecastEntry): WeatherField? =
    entry.fields.firstOrNull {
        it.label.contains("precipitation probability", ignoreCase = true) ||
            it.label.equals("Precipitation chance", ignoreCase = true)
    }

private fun forecastWindField(entry: WeatherForecastEntry): WeatherField? =
    entry.fields.firstOrNull { it.label.contains("wind speed", ignoreCase = true) }

private fun forecastWindBearingField(entry: WeatherForecastEntry): WeatherField? =
    entry.fields.firstOrNull { it.label.contains("wind bearing", ignoreCase = true) }

private fun precipPercent(field: WeatherField): Int? {
    val raw = field.value.toDoubleOrNull() ?: return null
    val pct = if (raw <= 1.0) raw * 100.0 else raw
    return Math.round(pct).toInt()
}

private fun precipText(field: WeatherField): String = "${precipPercent(field) ?: field.value}%"

private fun formatTemperatureValue(value: Double, unit: String): String {
    val number = formatNumber(value)
    return if (unit.isBlank()) number else if (unit.startsWith("°")) "$number$unit" else "$number $unit"
}

private fun formatTemperatureField(field: WeatherField, fallbackUnit: String): String {
    val parsed = field.value.toDoubleOrNull()
    return if (parsed != null) {
        formatTemperatureValue(parsed, field.unit.ifBlank { fallbackUnit })
    } else if (field.unit.isNotBlank()) {
        "${field.value} ${field.unit}"
    } else if (fallbackUnit.isNotBlank() && !fallbackUnit.startsWith("°")) {
        "${field.value} $fallbackUnit"
    } else {
        "${field.value}$fallbackUnit"
    }
}

private fun compassDirection(degrees: Double): String {
    val normalized = ((degrees % 360.0) + 360.0) % 360.0
    val index = (((normalized + 22.5) / 45.0).toInt()) % 8
    return arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[index]
}

private fun windText(field: WeatherField, bearingField: WeatherField?, fallbackUnit: String): String {
    val parsed = field.value.toDoubleOrNull()
    val base = if (parsed != null) {
        val unit = field.unit.ifBlank { fallbackUnit }
        if (unit.isBlank()) formatNumber(parsed) else "${formatNumber(parsed)} $unit"
    } else {
        listOf(field.value, field.unit.ifBlank { fallbackUnit }).filter { it.isNotBlank() }.joinToString(" ")
    }
    val bearing = bearingField?.value?.toDoubleOrNull() ?: return base
    return "$base ${compassDirection(bearing)}"
}

private fun formatSensorTime(value: String): String {
    val instant = forecastInstant(value) ?: return value
    return java.time.format.DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(instant)
}

private fun formatForecastHour(value: String): String {
    val instant = forecastInstant(value) ?: return value.replace('T', ' ')
    val zoned = instant.atZone(ZoneId.systemDefault())
    val pattern = if (zoned.hour == 0) "EEE" else "h a"
    return java.time.format.DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(zoned)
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

private fun getFrigateUrl(context: Context): String {
    val prefs = context.getSharedPreferences("walker_info_preferences", Context.MODE_PRIVATE)
    return prefs.getString("frigate_url", "https://frigate.johnwalker.ca") ?: "https://frigate.johnwalker.ca"
}

private fun setFrigateUrl(context: Context, value: String) {
    val prefs = context.getSharedPreferences("walker_info_preferences", Context.MODE_PRIVATE)
    prefs.edit().putString("frigate_url", value.trim()).apply()
}

private fun launchCameraClick(context: Context, entityId: String) {
    if (entityId.contains("porch", ignoreCase = true) && launchArloApp(context)) {
        return
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getFrigateUrl(context))))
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
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getFrigateUrl(context))))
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
    waste: List<WastePickup>,
    climateWeek: List<ClimateRuntimeDay>,
    cameras: List<String>,
    repository: HomeAssistantRepository,
    modifier: Modifier = Modifier
) {
    val groups = listOf(
        "Smoke & CO (X-Sense)", "Climate", "Doors & locks",
        "Water & leaks", "Batteries", "Motion"
    )
    var pendingClimate by remember { mutableStateOf<Pair<HouseStatusItem, ClimateTarget>?>(null) }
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
        item { HouseChecklistCard(house) }
        item { WasteCard(waste) }
        item { FrigateStrip(cameras, repository) }
        groups.forEach { group ->
            val items = house.filter { it.group == group }
            if (items.isNotEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        WeatherSectionTitle(group)
                        items.forEach { item ->
                            HouseStatusRow(item, onTargetAdjust = { newTarget -> pendingClimate = item to newTarget })
                        }
                        if (group == "Climate") {
                            ClimateWeekCard(climateWeek)
                        }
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

    val pending = pendingClimate
    if (pending != null) {
        val (item, adjustment) = pending
        val detail = when (adjustment) {
            is ClimateTarget.Single -> "target to ${formatNumber(adjustment.value)}${item.temperatureUnit}"
            is ClimateTarget.Range ->
                "range to ${formatNumber(adjustment.low)}${item.temperatureUnit} – ${formatNumber(adjustment.high)}${item.temperatureUnit}"
        }
        AlertDialog(
            onDismissRequest = { pendingClimate = null },
            title = { Text("Set thermostat?") },
            text = { Text("Set ${item.name} $detail?") },
            confirmButton = {
                TextButton(onClick = {
                    when (adjustment) {
                        is ClimateTarget.Single ->
                            repository.setClimateTemperature(item.entityId, adjustment.value)
                        is ClimateTarget.Range ->
                            repository.setClimateTemperatureRange(item.entityId, adjustment.high, adjustment.low)
                    }
                    pendingClimate = null
                }) { Text("Set") }
            },
            dismissButton = { TextButton(onClick = { pendingClimate = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ClimateWeekCard(week: List<ClimateRuntimeDay>) {
    if (week.isEmpty()) return
    val heatingTotal = week.sumOf { it.heatingHours }
    val coolingTotal = week.sumOf { it.coolingHours }
    fun fmt(value: Double): String = if (value >= 10) "%.0fh".format(value) else "%.1fh".format(value)
    val maxHours = maxOf(week.maxOf { it.heatingHours }, week.maxOf { it.coolingHours }, 1.0)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Last 7 days: heating ${fmt(heatingTotal)} · cooling ${fmt(coolingTotal)}",
                style = MaterialTheme.typography.titleSmall
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                week.forEach { day ->
                    val date = runCatching { LocalDate.parse(day.dateIso) }.getOrNull()
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Box(
                                Modifier.width(7.dp)
                                    .height(maxOf(2.0, day.heatingHours / maxHours * 36).toInt().dp)
                                    .background(
                                        if (day.heatingHours > 0) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.outlineVariant
                                    )
                            )
                            Box(
                                Modifier.width(7.dp)
                                    .height(maxOf(2.0, day.coolingHours / maxHours * 36).toInt().dp)
                                    .background(
                                        if (day.coolingHours > 0) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant
                                    )
                            )
                        }
                        Text(
                            date?.dayOfWeek?.name?.first()?.toString() ?: "?",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.error))
                    Spacer(Modifier.width(4.dp))
                    Text("Heating", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary))
                    Spacer(Modifier.width(4.dp))
                    Text("Cooling", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun HouseChecklistCard(house: List<HouseStatusItem>) {
    if (house.isEmpty()) return
    fun firstBad(group: String, predicate: (HouseStatusItem, Pair<String, Int>) -> Boolean): HouseStatusItem? =
        house.filter { it.group == group }.firstOrNull { predicate(it, houseStatusLabel(it)) }
    val smokeBad = firstBad("Smoke & CO (X-Sense)") { item, severity ->
        (item.entityId.contains("alarm_status") && item.state == "on") ||
            (item.entityId.contains("life_end") && item.state == "on") ||
            severity.second == 1 || severity.second == 2
    }
    val doorsBad = firstBad("Doors & locks") { _, severity -> severity.second == 1 || severity.second == 2 }
    val waterBad = firstBad("Water & leaks") { item, _ -> item.state == "on" }
    val battBad = firstBad("Batteries") { _, severity -> severity.second == 1 || severity.second == 2 }
    val rows = listOf(
        Triple("Smoke & CO", smokeBad, "No alarms detected"),
        Triple("Doors & locks", doorsBad, "Closed & locked"),
        Triple("Water & leaks", waterBad, "Dry"),
        Triple("Batteries", battBad, "All OK")
    )
    val toCheck = rows.count { it.second != null }
    val anyDanger = rows.any { row ->
        val bad = row.second
        bad != null && (houseStatusLabel(bad).second == 2 || (bad.group == "Water & leaks" && bad.state == "on"))
    }
    val container = when {
        toCheck == 0 -> CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        anyDanger -> CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
        else -> CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    }
    val content = when {
        toCheck == 0 -> MaterialTheme.colorScheme.onPrimaryContainer
        anyDanger -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onTertiaryContainer
    }
    Card(Modifier.fillMaxWidth(), colors = container) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (toCheck == 0) "✓ House secured" else "House checklist — $toCheck to check",
                style = MaterialTheme.typography.titleMedium,
                color = content
            )
            rows.forEach { (label, bad, okDetail) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (bad == null) "✓" else "⚠", style = MaterialTheme.typography.titleSmall, color = content)
                    Spacer(Modifier.width(9.dp))
                    Column {
                        Text(label, style = MaterialTheme.typography.titleSmall, color = content)
                        Text(
                            bad?.let { "${it.name}: ${houseStatusLabel(it).first}" } ?: okDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = content
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WasteCard(waste: List<WastePickup>) {
    if (waste.isEmpty()) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("🗑 Waste collection", style = MaterialTheme.typography.titleMedium, maxLines = 1)
            // Evening-before (6–9pm, matching the reminder worker) put-out banner.
            if (java.time.LocalTime.now().hour in 18..20) {
                val tonightKinds = waste.filter { it.daysUntil == 1 }.map { it.kind }.distinct()
                if (tonightKinds.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "🌙 Put out tonight: ${tonightKinds.joinToString(" + ")}",
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }
            // Same-day pickups share one line: "🗑 Garbage + ♻ Recycling: …".
            waste.groupBy { it.dateIso }.values.forEach { sameDay ->
                val pickup = sameDay.first()
                val rel = when (pickup.daysUntil) {
                    0 -> "today"
                    1 -> "tomorrow · out tonight"
                    else -> "in ${pickup.daysUntil}d"
                }
                val dateLabel = runCatching {
                    LocalDate.parse(pickup.dateIso)
                        .format(java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
                }.getOrDefault(pickup.dateIso)
                val kinds = sameDay.joinToString(" + ") { item ->
                    val icon = if (item.kind.equals("Recycling", ignoreCase = true)) "♻" else "🗑"
                    "$icon ${item.kind}"
                }
                Text(
                    "$kinds: $dateLabel · $rel",
                    style = if (pickup.daysUntil <= 1) {
                        MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                    maxLines = 1
                )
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

private sealed interface ClimateTarget {
    data class Single(val value: Double) : ClimateTarget
    data class Range(val high: Double, val low: Double) : ClimateTarget
}

@Composable
private fun HouseStatusRow(item: HouseStatusItem, onTargetAdjust: ((ClimateTarget) -> Unit)? = null) {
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
            val target = item.targetTemperature
            val targetHigh = item.targetTempHigh
            val targetLow = item.targetTempLow
            if (item.group == "Climate" && onTargetAdjust != null &&
                (target != null || (targetHigh != null && targetLow != null))
            ) {
                val step = if (item.temperatureUnit.contains("F", ignoreCase = true)) 1.0 else 0.5
                val stepLabel = if (step == 1.0) "1°" else "0.5°"
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        if (target != null) {
                            onTargetAdjust(ClimateTarget.Single(target - step))
                        } else {
                            onTargetAdjust(ClimateTarget.Range(targetHigh!! - step, targetLow!! - step))
                        }
                    }) { Text("− $stepLabel") }
                    Text(
                        if (target != null) {
                            "Target ${formatNumber(target)}${item.temperatureUnit}"
                        } else {
                            "${formatNumber(targetLow!!)}${item.temperatureUnit} – ${formatNumber(targetHigh!!)}${item.temperatureUnit}"
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(onClick = {
                        if (target != null) {
                            onTargetAdjust(ClimateTarget.Single(target + step))
                        } else {
                            onTargetAdjust(ClimateTarget.Range(targetHigh!! + step, targetLow!! + step))
                        }
                    }) { Text("+ $stepLabel") }
                }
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
            // Lock reporting is unreliable, so lock states are informational only
            // (severity 3), never warnings. Jammed remains a danger.
            item.entityId.startsWith("lock.") -> when (state.lowercase(Locale.ROOT)) {
                "locked" -> "Locked" to 0
                "unlocked" -> "Unlocked" to 3
                "jammed" -> "Jammed!" to 2
                else -> state.replaceFirstChar { it.uppercase() } to 3
            }
            item.entityId.contains("door_lock_status") ->
                if (state == "on") "Locked" to 0 else "Unlocked" to 3
            item.entityId.startsWith("binary_sensor.") ->
                if (state == "on") "Open" to 1 else "Closed" to 0
            else -> {
                val open = state.contains("open", true)
                (state.replaceFirstChar { it.uppercase() }) to if (open) 1 else 0
            }
        }
        "Water & leaks" ->
            if (state == "on") "Water detected!" to 2 else "Dry" to 0
        "Climate" -> when {
            item.entityId.contains("heating_today") || item.entityId.contains("cooling_today") ->
                formatDurationHours(state) to 0
            else -> state.replace('_', ' ').replaceFirstChar { it.uppercase() } to 0
        }
        "Batteries" -> when {
            item.entityId.endsWith("battery_low") ->
                if (state == "on") "Low battery" to 2 else "OK" to 0
            else -> batteryLabel(state)
        }
        "Motion" -> if (state == "on") "Motion detected" to 3 else "No motion" to 3
        else -> state to 3
    }
}

/** Ecobee Heating/Cooling Today sensors report fractional hours; render as e.g. "1h 45m today". */
private fun formatDurationHours(state: String): String {
    val hours = state.toDoubleOrNull() ?: return state
    val totalMinutes = kotlin.math.round(hours * 60).toInt()
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m today"
        h > 0 -> "${h}h today"
        else -> "${m}m today"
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
        val navButton = mView.findViewById<AndroidButton>(ID_NAVIGATE)
        navButton.visibility = View.VISIBLE
        navButton.setOnClickListener {
            val point = marker.position
            navigateToPerson(context, point.latitude, point.longitude, marker.title ?: "")
        }
        @Suppress("UNUSED_EXPRESSION") density
    }

    override fun onClose() {}

    companion object {
        private const val ID_TITLE = 1001
        private const val ID_SNIPPET = 1002
        private const val ID_CALL = 1003
        private const val ID_TEXT = 1004
        private const val ID_NAVIGATE = 1005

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
                addView(AndroidButton(context).apply {
                    id = ID_NAVIGATE
                    text = "🧭 Navigate"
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

// osmdroid's built-in USGS_SAT points at a National Map service that now 404s
// (and USGS imagery is US-only at street zooms). Esri World Imagery is HTTPS
// and covers Canada at every zoom; attribution required by Esri's terms.
// ArcGIS tile URLs are {z}/{y}/{x}, so this cannot use XYTileSource (which
// appends {z}/{x}/{y} and does no placeholder substitution).
private class EsriSatelliteTileSource : OnlineTileSourceBase(
    "EsriWorldImagery",
    1, 19, 256, ".jpg",
    arrayOf("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/"),
    "Tiles © Esri"
) {
    override fun getTileURLString(tileIndex: Long): String {
        val z = MapTileIndex.getZoom(tileIndex)
        val x = MapTileIndex.getX(tileIndex)
        val y = MapTileIndex.getY(tileIndex)
        return "$baseUrl$z/$y/$x.jpg"
    }
}

private val SatelliteTileSource = EsriSatelliteTileSource()

@Composable
private fun PeopleMap(
    people: List<PersonLocation>,
    zoomRequest: Int,
    focusRequest: Int = 0,
    selectedPersonId: String?,
    onPersonSelected: (String?) -> Unit,
    mapStyle: String = "standard",
    modifier: Modifier = Modifier
) {
    var lastFitSignature by remember { mutableStateOf("") }
    var lastFitRequest by remember { mutableStateOf(-1) }
    var lastFocusRequest by remember { mutableStateOf(-1) }
    var lastSelectedPersonId by remember { mutableStateOf<String?>(null) }
    var lastMapStyle by remember { mutableStateOf("") }
    // True until the first family fit has been applied with people present,
    // so a load that finishes after the first frame still frames everyone.
    var initialFitPending by remember { mutableStateOf(true) }
    // Set when the user pinch-zooms or pans the map themselves; while set,
    // location updates must not move the camera again.
    val manualCamera = remember { mutableStateOf(false) }
    // Timestamp of the last programmatic camera move, so the resulting
    // scroll/zoom events aren't mistaken for manual gestures.
    val programmaticAt = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val phoneResolver = rememberPersonPhoneResolver(people)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            MapView(context).apply {
                setTileSource(if (mapStyle == "hybrid") SatelliteTileSource else TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)
                controller.setZoom(2.0)
                controller.setCenter(GeoPoint(20.0, 0.0))
                // Listener registered after the startup zoom/center so those
                // programmatic moves aren't mistaken for manual gestures.
                addMapListener(object : MapListener {
                    override fun onScroll(event: ScrollEvent?): Boolean {
                        if (System.currentTimeMillis() - programmaticAt.longValue > 1500L) manualCamera.value = true
                        return false
                    }
                    override fun onZoom(event: ZoomEvent?): Boolean {
                        if (System.currentTimeMillis() - programmaticAt.longValue > 1500L) manualCamera.value = true
                        return false
                    }
                })
            }
        },
        update = { map ->
            if (lastMapStyle != mapStyle) {
                lastMapStyle = mapStyle
                map.setTileSource(if (mapStyle == "hybrid") SatelliteTileSource else TileSourceFactory.MAPNIK)
                map.invalidate()
            }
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
            val focusRequested = focusRequest != lastFocusRequest
            val manualOverride = manualCamera.value

            fun fitAllPeople() {
                if (locatedPeople.isEmpty()) return
                initialFitPending = false
                val minLatitude = locatedPeople.minOf { it.latitude!! }
                val maxLatitude = locatedPeople.maxOf { it.latitude!! }
                val minLongitude = locatedPeople.minOf { it.longitude!! }
                val maxLongitude = locatedPeople.maxOf { it.longitude!! }
                val latitudeSpan = (maxLatitude - minLatitude).coerceAtLeast(0.02)
                val longitudeSpan = (maxLongitude - minLongitude).coerceAtLeast(0.02)
                val latitudePadding = latitudeSpan * 0.08
                val longitudePadding = longitudeSpan * 0.08
                val bounds = BoundingBox(
                    (maxLatitude + latitudePadding).coerceAtMost(85.0),
                    (maxLongitude + longitudePadding).coerceAtMost(180.0),
                    (minLatitude - latitudePadding).coerceAtLeast(-85.0),
                    (minLongitude - longitudePadding).coerceAtLeast(-180.0)
                )
                val paddingPixels = (18 * map.resources.displayMetrics.density).toInt()
                // zoomToBoundingBox needs a laid-out map size; on first load
                // the view may still be 0x0, in which case retry next frame
                // instead of fitting to a zero-size map (world zoom).
                lateinit var applyFit: Runnable
                applyFit = Runnable {
                    if (map.width == 0 || map.height == 0) {
                        map.post(applyFit)
                    } else {
                        map.zoomToBoundingBox(bounds, false, paddingPixels)
                        // Family/default view should land at a usable local zoom,
                        // not halfway between towns when someone is far out.
                        if (map.zoomLevelDouble < 12.5) {
                            map.controller.setZoom(12.5)
                            map.controller.setCenter(
                                GeoPoint(
                                    (minLatitude + maxLatitude) / 2.0,
                                    (minLongitude + maxLongitude) / 2.0
                                )
                            )
                        }
                        map.invalidate()
                    }
                }
                map.post(applyFit)
            }

            val selectedPerson = locatedPeople.firstOrNull { it.entityId == selectedPersonId }
            if (selectedPerson != null && (selectionChanged || focusRequested || (locationsChanged && !manualOverride))) {
                // Stay focused on the selected person, including as they move —
                // unless the user has manually zoomed/panned since selecting them.
                manualCamera.value = false
                initialFitPending = false
                programmaticAt.longValue = System.currentTimeMillis()
                val point = GeoPoint(selectedPerson.latitude!!, selectedPerson.longitude!!)
                map.post {
                    map.controller.setZoom(15.0)
                    map.controller.animateTo(point)
                }
            } else if (locatedPeople.isNotEmpty() && (fitRequested || selectionChanged || (initialFitPending && !manualOverride) || (locationsChanged && !manualOverride))) {
                // Family / zoom-to-people and selection changes always move the
                // camera; plain location updates only do when untouched manually.
                manualCamera.value = false
                programmaticAt.longValue = System.currentTimeMillis()
                fitAllPeople()
            }

            lastFitSignature = locationsSignature
            lastFitRequest = zoomRequest
            lastFocusRequest = focusRequest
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
                                    val label = when (entry.state) {
                                        "home" -> "Home"
                                        "not_home" -> "Away"
                                        else -> entry.state.replace('_', ' ').replaceFirstChar { it.uppercase() }
                                    }
                                    "$label ${timeFormat.format(Instant.ofEpochMilli(entry.epochMillis))}"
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

/** OSRM driving time home -> person, as "🚗 ~24 min drive from home" (null on failure).
 *  An explicit User-Agent is required: the OSRM demo server 403s Android's
 *  default Dalvik UA. */
private fun computeDriveTime(homeLat: Double, homeLon: Double, lat: Double, lon: Double): String? {
    return try {
        val url = "https://router.project-osrm.org/route/v1/driving/$homeLon,$homeLat;$lon,$lat?overview=false&steps=false"
        val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "WalkerInfo (Android)")
            setRequestProperty("Accept", "application/json")
        }
        if (connection.responseCode !in 200..299) return null
        val text = connection.inputStream.bufferedReader().use { it.readText() }
        val seconds = org.json.JSONObject(text).optJSONArray("routes")?.optJSONObject(0)?.optDouble("duration") ?: return null
        val minutes = kotlin.math.round(seconds / 60.0).toInt()
        if (minutes >= 90) "🚗 ~${minutes / 60}h ${minutes % 60}m drive from home" else "🚗 ~$minutes min drive from home"
    } catch (e: Exception) {
        null
    }
}

private fun navigateToPerson(context: Context, latitude: Double?, longitude: Double?, label: String) {
    if (latitude == null || longitude == null) {
        Toast.makeText(context, "No location for $label", Toast.LENGTH_SHORT).show()
        return
    }
    val uri = Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude(${Uri.encode(label)})")
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.makeText(context, "No maps app available", Toast.LENGTH_SHORT).show() }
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
