package com.walker.walkerinfo.model

data class PersonLocation(
    val entityId: String,
    val friendlyName: String,
    val state: String,
    val latitude: Double?,
    val longitude: Double?,
    val locationHistory: String,
    val lastChanged: String?,
    val batteryLevel: Int? = null,
    val distanceKmFromHome: Double? = null,
    val homeLatitude: Double? = null,
    val homeLongitude: Double? = null
)

/** One state change in a person's today timeline (from HA history). */
data class TimelineEntry(
    val state: String,
    val epochMillis: Long
)

data class HouseStatusItem(
    val entityId: String,
    val name: String,
    val state: String,
    val unit: String = "",
    val group: String,
    val lastChanged: String? = null,
    val extraInfo: String = "",
    // Climate only: current/target temperature for the setpoint controls.
    val currentTemperature: Double? = null,
    val targetTemperature: Double? = null,
    val targetTempHigh: Double? = null,
    val targetTempLow: Double? = null,
    val temperatureUnit: String = ""
)

/** One day of Ecobee heating/cooling runtime (hours), for the 7-day climate totals. */
data class ClimateRuntimeDay(
    val dateIso: String,
    val heatingHours: Double,
    val coolingHours: Double
)

/** Next Garbage or Recycling pickup from HA's Waste Collection Schedule sensor. */
data class WastePickup(
    val label: String,
    val kind: String,
    val dateIso: String,
    val daysUntil: Int
)
