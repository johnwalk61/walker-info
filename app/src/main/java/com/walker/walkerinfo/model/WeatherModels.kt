package com.walker.walkerinfo.model

data class WeatherField(val label: String, val value: String, val unit: String = "")

data class PirateWeatherSensor(
    val entityId: String,
    val name: String,
    val value: String,
    val unit: String = ""
)

data class WeatherForecastEntry(
    val dateTime: String,
    val condition: String?,
    val fields: List<WeatherField>
)

data class PirateWeatherData(
    val available: Boolean = false,
    val condition: String = "",
    val currentFields: List<WeatherField> = emptyList(),
    val sensors: List<PirateWeatherSensor> = emptyList(),
    val alerts: List<String> = emptyList(),
    val hourlyForecast: List<WeatherForecastEntry> = emptyList(),
    val dailyForecast: List<WeatherForecastEntry> = emptyList(),
    val updatedAt: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val forecastLoading: Boolean = false,
    val forecastError: String? = null
)
