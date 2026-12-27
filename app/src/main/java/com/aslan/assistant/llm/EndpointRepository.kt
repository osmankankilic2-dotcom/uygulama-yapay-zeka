package com.aslan.assistant.llm

import android.content.Context
import android.content.SharedPreferences
import com.aslan.assistant.data.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

object EndpointRepository {
    private const val PREFS_NAME = "aslan_endpoints"
    private const val KEY_ENDPOINTS_JSON = "endpoints_list_json"
    private const val KEY_PREFERRED_ID = "preferred_endpoint_id"
    private const val ASSET_FILE = "default_endpoints.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences

    private val _endpoints = MutableStateFlow<List<EndpointConfig>>(emptyList())
    val endpoints: StateFlow<List<EndpointConfig>> = _endpoints.asStateFlow()

    @Volatile
    private var preferredEndpointId: String? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        preferredEndpointId = prefs.getString(KEY_PREFERRED_ID, null)
        val stored = prefs.getString(KEY_ENDPOINTS_JSON, null)
        val loaded = if (!stored.isNullOrBlank()) {
            runCatching { json.decodeFromString<List<EndpointConfig>>(stored) }.getOrNull()
        } else null

        val list = if (loaded != null && loaded.isNotEmpty()) loaded else loadFromAssets(appContext)
        _endpoints.value = list.sortedBy { it.priority }
    }

    fun loadFromAssets(context: Context): List<EndpointConfig> {
        return runCatching {
            val raw = context.assets.open(ASSET_FILE).bufferedReader().use { it.readText() }
            json.decodeFromString<List<EndpointConfig>>(raw).sortedBy { it.priority }
        }.getOrElse { err ->
            AppLogger.error("Endpoints", "assets/$ASSET_FILE okunamadı", err)
            emptyList()
        }
    }

    fun resetToAssetDefaults() {
        val fresh = loadFromAssets(appContext)
        preferredEndpointId = null
        prefs.edit().remove(KEY_PREFERRED_ID).apply()
        saveAll(fresh)
        AppLogger.info("Endpoints", "Uç nokta listesi varsayılan dosyadan sıfırlandı (${fresh.size} giriş).")
    }

    fun addEndpoint(
        name: String,
        baseUrl: String,
        model: String,
        apiKeyRequired: Boolean,
        optionalApiKey: String?
    ): EndpointConfig {
        val nextPriority = (_endpoints.value.maxOfOrNull { it.priority } ?: 0) + 1
        val id = "user_${System.currentTimeMillis()}"
        val entry = EndpointConfig(
            id = id,
            name = name.trim().ifBlank { "Özel Uç Nokta $nextPriority" },
            baseUrl = baseUrl.trim(),
            model = model.trim(),
            apiFormat = "openai",
            apiKeyRequired = apiKeyRequired,
            headers = emptyMap(),
            enabled = true,
            priority = nextPriority,
            isUserAdded = true
        )
        if (!optionalApiKey.isNullOrBlank()) {
            check(SecureKeyStore.saveKey(SecureKeyStore.endpointKeySlot(id), optionalApiKey)) { "Anahtar kaydedilemedi." }
        }
        saveAll(_endpoints.value + entry)
        AppLogger.info("Endpoints", "Yeni uç nokta eklendi: ${entry.name}")
        return entry
    }

    fun updateEndpoint(updated: EndpointConfig) {
        val next = _endpoints.value.map { if (it.id == updated.id) updated else it }
        saveAll(next)
    }

    fun deleteEndpoint(id: String) {
        SecureKeyStore.deleteKey(SecureKeyStore.endpointKeySlot(id))
        val remaining = _endpoints.value
            .filterNot { it.id == id }
            .mapIndexed { idx, ep -> ep.copy(priority = idx + 1) }
        saveAll(remaining)
        AppLogger.info("Endpoints", "Uç nokta silindi: $id")
    }

    fun setEnabled(id: String, enabled: Boolean) {
        updateEndpoint(_endpoints.value.firstOrNull { it.id == id }?.copy(enabled = enabled) ?: return)
    }

    fun movePriority(id: String, moveUp: Boolean) {
        val list = _endpoints.value.sortedBy { it.priority }.toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        val swapIdx = if (moveUp) idx - 1 else idx + 1
        if (swapIdx !in list.indices) return
        val temp = list[idx]
        list[idx] = list[swapIdx]
        list[swapIdx] = temp
        val reindexed = list.mapIndexed { i, ep -> ep.copy(priority = i + 1) }
        saveAll(reindexed)
    }

    fun recordStatus(id: String, statusText: String, latencyMs: Long?) {
        val existing = _endpoints.value.firstOrNull { it.id == id } ?: return
        updateEndpoint(existing.copy(lastStatus = statusText, lastLatencyMs = latencyMs))
    }

    fun getPreferredEndpointId(): String? = preferredEndpointId

    fun setPreferredEndpointId(id: String) {
        preferredEndpointId = id
        if (::prefs.isInitialized) {
            prefs.edit().putString(KEY_PREFERRED_ID, id).apply()
        }
    }

    fun exportEndpointsJson(): String = json.encodeToString(_endpoints.value)

    fun importEndpointsJson(rawJson: String): Boolean {
        val parsed = runCatching { json.decodeFromString<List<EndpointConfig>>(rawJson) }.getOrNull()
            ?: return false
        if (parsed.isEmpty()) return false
        saveAll(parsed.sortedBy { it.priority })
        return true
    }

    private fun saveAll(list: List<EndpointConfig>) {
        val sorted = list.sortedBy { it.priority }
        _endpoints.value = sorted
        if (::prefs.isInitialized) {
            prefs.edit().putString(KEY_ENDPOINTS_JSON, json.encodeToString(sorted)).apply()
        }
    }
}

/**
 * Pure failover + 60-second circuit breaker coordinator for endpoint lists.
 * Remembers the last successful endpoint and tries it first before priority order.
 */
class EndpointFailoverManager(
    private val cooldownMs: Long = 60_000L,
    private val consecutiveFailuresToTrip: Int = 2,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class HealthState(
        val consecutiveFailures: Int = 0,
        val disabledUntilMs: Long = 0L
    )

    private val healthMap = ConcurrentHashMap<String, HealthState>()

    @Volatile
    private var lastSucceededId: String? = null

    fun setLastSucceeded(endpointId: String?) {
        lastSucceededId = endpointId
    }

    fun orderedCandidates(endpoints: List<EndpointConfig>): List<EndpointConfig> {
        val now = clockMs()
        val usable = endpoints
            .filter { it.enabled && !it.isPlaceholder() }
            .filter { ep ->
                val state = healthMap[ep.id]
                state == null || now >= state.disabledUntilMs
            }
            .sortedBy { it.priority }

        val preferredId = lastSucceededId
        if (preferredId != null) {
            val preferred = usable.firstOrNull { it.id == preferredId }
            if (preferred != null) {
                return listOf(preferred) + usable.filterNot { it.id == preferredId }
            }
        }
        return usable
    }

    fun recordSuccess(endpointId: String) {
        healthMap[endpointId] = HealthState(consecutiveFailures = 0, disabledUntilMs = 0L)
        lastSucceededId = endpointId
    }

    fun recordFailure(endpointId: String): Boolean {
        val prev = healthMap[endpointId] ?: HealthState()
        val nextCount = prev.consecutiveFailures + 1
        val tripped = nextCount >= consecutiveFailuresToTrip
        val disabledUntil = if (tripped) clockMs() + cooldownMs else 0L
        healthMap[endpointId] = HealthState(
            consecutiveFailures = if (tripped) 0 else nextCount,
            disabledUntilMs = disabledUntil
        )
        if (tripped && lastSucceededId == endpointId) {
            lastSucceededId = null
        }
        return tripped
    }

    fun isInCooldown(endpointId: String): Boolean {
        val state = healthMap[endpointId] ?: return false
        return clockMs() < state.disabledUntilMs
    }

    fun resetHealth() {
        healthMap.clear()
    }
}
