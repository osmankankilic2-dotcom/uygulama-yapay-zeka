package com.aslan.assistant.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.llm.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
data class SavedPlace(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val addressLabel: String = "",
    val radiusMeters: Int = 150
)

@Serializable
enum class LocationTriggerEvent(val displayLabel: String) {
    ENTER("Buraya Geldiğimde (Giriş)"),
    EXIT("Buradan Çıktığımda (Çıkış)")
}

@Serializable
data class LocationRule(
    val id: Int,
    val placeId: String,
    val placeName: String,
    val triggerEvent: LocationTriggerEvent = LocationTriggerEvent.ENTER,
    val actionType: RoutineActionType = RoutineActionType.SILENT_MODE,
    val payload: String = "",
    val enabled: Boolean = true,
    val lastInsideState: Boolean? = null,
    val lastTriggeredAtMs: Long = 0L
)

/**
 * Pure-Android Location & Geofencing Automation Engine (zero Google Play Services bloat).
 * Uses Android LocationManager proximity alerts + passive/network location broadcasts + OpenStreetMap Nominatim
 * so location rules (e.g., "İşe geldiğimde telefonu sessize al") work even while the screen is LOCKED!
 */
object LocationAndRulesEngine {
    private const val PREFS_NAME = "aslan_location_rules"
    private const val KEY_PLACES = "places_json"
    private const val KEY_RULES = "location_rules_json"
    private const val COOLDOWN_MS = 180_000L // 3 minutes anti-jitter cooldown

    const val ACTION_PROXIMITY_ALERT = "com.aslan.assistant.action.LOCATION_PROXIMITY"
    const val ACTION_PASSIVE_LOCATION = "com.aslan.assistant.action.LOCATION_PASSIVE_UPDATE"
    const val EXTRA_RULE_ID = "extra_loc_rule_id"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val nextRuleId = AtomicInteger(500)

    private lateinit var prefs: SharedPreferences
    private lateinit var appContext: Context

    private val _places = MutableStateFlow<List<SavedPlace>>(emptyList())
    val places: StateFlow<List<SavedPlace>> = _places.asStateFlow()

    private val _rules = MutableStateFlow<List<LocationRule>>(emptyList())
    val rules: StateFlow<List<LocationRule>> = _rules.asStateFlow()

    private val _lastKnownSummary = MutableStateFlow<String>("Konum henüz sorgulanmadı.")
    val lastKnownSummary: StateFlow<String> = _lastKnownSummary.asStateFlow()

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawPlaces = prefs.getString(KEY_PLACES, null)
        _places.value = if (rawPlaces.isNullOrBlank()) emptyList()
        else runCatching { json.decodeFromString<List<SavedPlace>>(rawPlaces) }.getOrDefault(emptyList())

        val rawRules = prefs.getString(KEY_RULES, null)
        _rules.value = if (rawRules.isNullOrBlank()) emptyList()
        else runCatching { json.decodeFromString<List<LocationRule>>(rawRules) }.getOrDefault(emptyList())

        val maxId = _rules.value.maxOfOrNull { it.id } ?: 500
        nextRuleId.set(maxId + 1)

        if (_rules.value.any { it.enabled } && hasLocationPermission(appContext)) {
            armAllGeofences(appContext)
        }
    }

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasBackgroundLocationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return hasLocationPermission(context)
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    fun openAppSettingsForLocation(context: Context) {
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    /** Exact WGS-84 Haversine distance in meters. */
    fun haversineDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2.0)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }

    /**
     * Pure geofence transition evaluator (unit-tested).
     * Prevents false re-triggers using lastInsideState + cooldown.
     */
    fun shouldFireRule(
        rule: LocationRule,
        distanceMeters: Double,
        radiusMeters: Int,
        nowMs: Long
    ): Pair<Boolean, Boolean> {
        val safeRadius = radiusMeters.coerceIn(30, 5_000).toDouble()
        val isNowInside = distanceMeters <= safeRadius
        val wasInside = rule.lastInsideState
        val inCooldown = (nowMs - rule.lastTriggeredAtMs) < COOLDOWN_MS

        val fire = if (!rule.enabled || inCooldown || wasInside == null) {
            false
        } else {
            when (rule.triggerEvent) {
                LocationTriggerEvent.ENTER -> !wasInside && isNowInside
                LocationTriggerEvent.EXIT -> wasInside && !isNowInside
            }
        }
        return fire to isNowInside
    }

    @SuppressLint("MissingPermission")
    fun getBestLastKnownLocation(context: Context): Location? {
        if (!hasLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    suspend fun fetchFreshLocation(context: Context, timeoutMs: Long = 7_000L): Location? {
        if (!hasLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val provider = when {
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ->
                LocationManager.NETWORK_PROVIDER
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ->
                LocationManager.GPS_PROVIDER
            else -> return getBestLastKnownLocation(context)
        }

        val fresh = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                val cancelSignal = android.os.CancellationSignal()
                cont.invokeOnCancellation { runCatching { cancelSignal.cancel() } }
                runCatching {
                    LocationManagerCompat.getCurrentLocation(
                        lm,
                        provider,
                        cancelSignal,
                        ContextCompat.getMainExecutor(context)
                    ) { loc ->
                        if (cont.isActive) cont.resume(loc)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
        return fresh ?: getBestLastKnownLocation(context)
    }

    suspend fun reverseGeocodeAddress(context: Context, lat: Double, lon: Double): String = withContext(Dispatchers.IO) {
        // 1. Try keyless OpenStreetMap Nominatim
        val nomUrl = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$lat&lon=$lon&accept-language=tr"
        val req = Request.Builder()
            .url(nomUrl)
            .get()
            .header("User-Agent", "AslanAiAsistan/6.0 (Android Accessibility Assistant)")
            .build()

        val osmAddress = runCatching {
            SharedHttpClient.withTimeout(10).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val obj = json.parseToJsonElement(resp.body.string()) as? JsonObject ?: return@use null
                val addr = obj["address"] as? JsonObject
                val parts = listOfNotNull(
                    (addr?.get("road") as? JsonPrimitive)?.contentOrNull,
                    (addr?.get("suburb") as? JsonPrimitive)?.contentOrNull
                        ?: (addr?.get("neighbourhood") as? JsonPrimitive)?.contentOrNull,
                    (addr?.get("town") as? JsonPrimitive)?.contentOrNull
                        ?: (addr?.get("city_district") as? JsonPrimitive)?.contentOrNull
                        ?: (addr?.get("county") as? JsonPrimitive)?.contentOrNull,
                    (addr?.get("city") as? JsonPrimitive)?.contentOrNull
                        ?: (addr?.get("province") as? JsonPrimitive)?.contentOrNull
                ).distinct()
                if (parts.isNotEmpty()) parts.joinToString(", ")
                else (obj["display_name"] as? JsonPrimitive)?.contentOrNull?.take(90)
            }
        }.getOrNull()

        if (!osmAddress.isNullOrBlank()) return@withContext osmAddress

        // 2. Fallback to Android built-in Geocoder
        runCatching {
            @Suppress("DEPRECATION")
            val list = Geocoder(context, Locale("tr", "TR")).getFromLocation(lat, lon, 1)
            list?.firstOrNull()?.getAddressLine(0)?.take(90)
        }.getOrNull() ?: "%.5f, %.5f".format(Locale.US, lat, lon)
    }

    suspend fun geocodePlaceName(query: String): Triple<Double, Double, String>? = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q=$enc&accept-language=tr"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "AslanAiAsistan/6.0 (Android Accessibility Assistant)")
            .build()
        runCatching {
            SharedHttpClient.withTimeout(12).newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val arr = json.parseToJsonElement(resp.body.string()) as? JsonArray ?: return@use null
                val first = arr.firstOrNull() as? JsonObject ?: return@use null
                val lat = (first["lat"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return@use null
                val lon = (first["lon"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return@use null
                val label = (first["display_name"] as? JsonPrimitive)?.contentOrNull?.take(90) ?: query
                Triple(lat, lon, label)
            }
        }.getOrNull()
    }

    suspend fun describeCurrentLocation(context: Context): Pair<Boolean, String> {
        if (!hasLocationPermission(context)) {
            return false to "Konum izni kapalı. Otomasyon & Araçlar bölümünden Konum iznini açın."
        }
        val loc = fetchFreshLocation(context)
            ?: return false to "Konum şu an alınamadı. Lütfen GPS veya Konum servisinin açık olduğundan emin olun."
        val address = reverseGeocodeAddress(context, loc.latitude, loc.longitude)
        val nearestPlace = _places.value.minByOrNull {
            haversineDistanceMeters(loc.latitude, loc.longitude, it.latitude, it.longitude)
        }
        val placeHint = if (nearestPlace != null) {
            val d = haversineDistanceMeters(loc.latitude, loc.longitude, nearestPlace.latitude, nearestPlace.longitude).toInt()
            if (d <= nearestPlace.radiusMeters) " (${nearestPlace.name} konumundasınız)"
            else if (d < 2000) " (${nearestPlace.name} konumuna yaklaşık $d metre)"
            else ""
        } else ""
        val summary = "Şu anki konumunuz: $address$placeHint."
        _lastKnownSummary.value = summary
        return true to summary
    }

    suspend fun saveCurrentLocationAsPlace(
        context: Context,
        name: String,
        radiusMeters: Int = 150
    ): Pair<Boolean, String> {
        if (!hasLocationPermission(context)) {
            return false to "Mevcut konumu kaydetmek için Konum izni gerekiyor."
        }
        val loc = fetchFreshLocation(context)
            ?: return false to "Güncel konum alınamadı. Konum (GPS) açık olmalı."
        val addr = reverseGeocodeAddress(context, loc.latitude, loc.longitude)
        val place = addOrUpdatePlace(
            name = name,
            latitude = loc.latitude,
            longitude = loc.longitude,
            addressLabel = addr,
            radiusMeters = radiusMeters
        )
        return true to "'${place.name}' konumu kaydedildi ($addr, yarıçap ${place.radiusMeters} m)."
    }

    fun addOrUpdatePlace(
        name: String,
        latitude: Double,
        longitude: Double,
        addressLabel: String = "",
        radiusMeters: Int = 150
    ): SavedPlace {
        val cleanName = name.trim().ifBlank { "Kayıtlı Konum" }
        val existing = _places.value.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
        val place = SavedPlace(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = cleanName,
            latitude = latitude,
            longitude = longitude,
            addressLabel = addressLabel,
            radiusMeters = radiusMeters.coerceIn(50, 5_000)
        )
        val updated = _places.value.filterNot { it.id == place.id } + place
        savePlaces(updated)
        AppLogger.info("Location", "Konum kaydedildi: ${place.name} (${place.radiusMeters}m)")
        return place
    }

    fun deletePlace(context: Context, placeId: String) {
        savePlaces(_places.value.filterNot { it.id == placeId })
        val remainingRules = _rules.value.filterNot { it.placeId == placeId }
        saveRules(remainingRules)
        armAllGeofences(context)
    }

    fun addLocationRule(
        context: Context,
        place: SavedPlace,
        triggerEvent: LocationTriggerEvent,
        actionType: RoutineActionType,
        payload: String = ""
    ): LocationRule {
        val currentLoc = getBestLastKnownLocation(context)
        val initialInside = currentLoc?.let {
            haversineDistanceMeters(it.latitude, it.longitude, place.latitude, place.longitude) <= place.radiusMeters
        }
        val rule = LocationRule(
            id = nextRuleId.getAndIncrement(),
            placeId = place.id,
            placeName = place.name,
            triggerEvent = triggerEvent,
            actionType = actionType,
            payload = payload.trim(),
            enabled = true,
            lastInsideState = initialInside,
            lastTriggeredAtMs = 0L
        )
        saveRules(_rules.value + rule)
        armAllGeofences(context)
        AppLogger.info("Location", "Konum kuralı eklendi: ${place.name} (${triggerEvent.name}) -> ${actionType.name}")
        return rule
    }

    fun toggleLocationRule(context: Context, ruleId: Int, enabled: Boolean) {
        saveRules(_rules.value.map { if (it.id == ruleId) it.copy(enabled = enabled) else it })
        armAllGeofences(context)
    }

    fun deleteLocationRule(context: Context, ruleId: Int) {
        cancelProximityPendingIntent(context, ruleId)
        saveRules(_rules.value.filterNot { it.id == ruleId })
        armAllGeofences(context)
    }

    fun findPlaceByName(query: String): SavedPlace? {
        val norm = AppMatchEngine.normalize(query)
        return _places.value.firstOrNull {
            val pn = AppMatchEngine.normalize(it.name)
            pn == norm || norm.contains(pn) || pn.contains(norm)
        }
    }

    @SuppressLint("MissingPermission")
    fun armAllGeofences(context: Context) {
        if (!hasLocationPermission(context)) return
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val enabledRules = _rules.value.filter { it.enabled }

        // 1. Register proximity alerts for each active rule
        for (rule in enabledRules) {
            val place = _places.value.firstOrNull { it.id == rule.placeId } ?: continue
            val pi = buildProximityPendingIntent(context, rule.id)
            runCatching {
                lm.removeProximityAlert(pi)
                lm.addProximityAlert(
                    place.latitude,
                    place.longitude,
                    place.radiusMeters.toFloat().coerceIn(50f, 5000f),
                    -1L,
                    pi
                )
            }.onFailure { err ->
                AppLogger.warn("Location", "ProximityAlert kurulamadı (${place.name}): ${err.message}")
            }
        }

        // 2. Register low-power passive + network update broadcast so geofences also work reliably on aggressive OEMs
        val passivePi = buildPassiveLocationPendingIntent(context)
        runCatching { lm.removeUpdates(passivePi) }
        if (enabledRules.isNotEmpty()) {
            runCatching {
                if (lm.allProviders.contains(LocationManager.PASSIVE_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 90_000L, 40f, passivePi)
                }
                if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 180_000L, 60f, passivePi)
                }
            }.onFailure { err ->
                AppLogger.warn("Location", "Arka plan konum dinleyici kurulamadı: ${err.message}")
            }
        }
    }

    internal fun handleProximityIntent(context: Context, ruleId: Int, entering: Boolean) {
        if (!::prefs.isInitialized) init(context)
        val rule = _rules.value.firstOrNull { it.id == ruleId } ?: return
        if (!rule.enabled) return
        val now = System.currentTimeMillis()
        if (now - rule.lastTriggeredAtMs < COOLDOWN_MS) return

        val matches = (entering && rule.triggerEvent == LocationTriggerEvent.ENTER) ||
            (!entering && rule.triggerEvent == LocationTriggerEvent.EXIT)

        updateRuleState(rule.id, isInside = entering, triggeredAtMs = if (matches) now else rule.lastTriggeredAtMs)
        if (matches) {
            val evLabel = if (entering) "Giriş" else "Çıkış"
            DeviceRingerController.executeRuleAction(
                context = context.applicationContext,
                actionType = rule.actionType,
                title = "${rule.placeName} ($evLabel)",
                payload = rule.payload.ifBlank { "${rule.placeName} konumuna $evLabel algılandı." }
            )
        }
    }

    internal fun handleLocationSample(context: Context, location: Location) {
        if (!::prefs.isInitialized) init(context)
        val now = System.currentTimeMillis()
        val updated = _rules.value.map { rule ->
            val place = _places.value.firstOrNull { it.id == rule.placeId } ?: return@map rule
            val dist = haversineDistanceMeters(location.latitude, location.longitude, place.latitude, place.longitude)
            val (shouldFire, isInsideNow) = shouldFireRule(rule, dist, place.radiusMeters, now)
            if (shouldFire) {
                val evLabel = if (rule.triggerEvent == LocationTriggerEvent.ENTER) "Giriş" else "Çıkış"
                DeviceRingerController.executeRuleAction(
                    context = context.applicationContext,
                    actionType = rule.actionType,
                    title = "${rule.placeName} ($evLabel)",
                    payload = rule.payload.ifBlank { "${rule.placeName} konumunda kural tetiklendi." }
                )
                rule.copy(lastInsideState = isInsideNow, lastTriggeredAtMs = now)
            } else {
                rule.copy(lastInsideState = isInsideNow)
            }
        }
        saveRules(updated)
    }

    private fun updateRuleState(ruleId: Int, isInside: Boolean, triggeredAtMs: Long) {
        saveRules(
            _rules.value.map {
                if (it.id == ruleId) it.copy(lastInsideState = isInside, lastTriggeredAtMs = triggeredAtMs)
                else it
            }
        )
    }

    private fun cancelProximityPendingIntent(context: Context, ruleId: Int) {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        runCatching { lm.removeProximityAlert(buildProximityPendingIntent(context, ruleId)) }
    }

    private fun buildProximityPendingIntent(context: Context, ruleId: Int): PendingIntent {
        val intent = Intent(context, LocationProximityReceiver::class.java).apply {
            action = ACTION_PROXIMITY_ALERT
            putExtra(EXTRA_RULE_ID, ruleId)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(context, 4000 + ruleId, intent, flags)
    }

    private fun buildPassiveLocationPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, LocationProximityReceiver::class.java).apply {
            action = ACTION_PASSIVE_LOCATION
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(context, 4999, intent, flags)
    }

    private fun savePlaces(list: List<SavedPlace>) {
        if (::prefs.isInitialized) {
            prefs.edit().putString(KEY_PLACES, json.encodeToString(list)).apply()
        }
        _places.value = list
    }

    private fun saveRules(list: List<LocationRule>) {
        if (::prefs.isInitialized) {
            prefs.edit().putString(KEY_RULES, json.encodeToString(list)).apply()
        }
        _rules.value = list
    }
}

class LocationProximityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        when (intent.action) {
            LocationAndRulesEngine.ACTION_PROXIMITY_ALERT -> {
                val ruleId = intent.getIntExtra(LocationAndRulesEngine.EXTRA_RULE_ID, -1)
                val entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)
                if (ruleId >= 0) {
                    LocationAndRulesEngine.handleProximityIntent(context.applicationContext, ruleId, entering)
                }
            }
            LocationAndRulesEngine.ACTION_PASSIVE_LOCATION -> {
                @Suppress("DEPRECATION")
                val loc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED, Location::class.java)
                } else {
                    intent.getParcelableExtra(LocationManager.KEY_LOCATION_CHANGED)
                }
                if (loc != null) {
                    LocationAndRulesEngine.handleLocationSample(context.applicationContext, loc)
                }
            }
        }
    }
}

class AslanBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appCtx = context.applicationContext
        AutomationRoutineManager.init(appCtx)
        LocationAndRulesEngine.init(appCtx)
        ChargeAnnouncementService.update(appCtx)
        AppLogger.info("Boot", "Cihaz yeniden açıldı: zamanlanmış görevler ve konum kuralları yeniden kuruldu.")
    }
}
