package com.aslan.assistant.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

@Serializable
data class AgentDecision(
    val thought: String = "",
    val action: String,
    @SerialName("node_id") val nodeId: Int? = null,
    val text: String? = null,
    val direction: String? = null,
    val x: Int? = null,
    val y: Int? = null,
    val app: String? = null,
    val query: String? = null,
    val message: String? = null,
    @SerialName("finish_message") val finishMessage: String? = null,
    val submit: Boolean = false,
    val time: String? = null,
    @SerialName("repeat_daily") val repeatDaily: Boolean = false,
    @SerialName("routine_action") val routineAction: String? = null,
    val steps: List<AgentDecision> = emptyList()
)

sealed interface ActionParseResult {
    data class Success(val decision: AgentDecision, val wasRepaired: Boolean) : ActionParseResult
    data class Failure(val reason: String, val rawOutput: String) : ActionParseResult
}

object JsonActionParser {
    private val validActions = setOf(
        // UI & Navigation actions
        "click", "long_click", "type", "scroll", "swipe", "tap_xy",
        "back", "home", "recents", "notifications", "quick_settings",
        "open_app", "open_settings_panel", "wait", "batch",
        // Native instant phone/automation/terminal tools (zero screen clicks!)
        "run_terminal",
        "clear_notifications", "read_notifications", "read_sms", "web_search",
        "schedule_routine", "list_routines", "delete_routine",
        "save_place", "add_location_rule", "list_location_rules", "delete_location_rule", "current_location",
        "set_ringer", "media_control", "hotspot_limit", "flashlight",
        "battery_status", "set_battery_alert", "set_alarm", "set_timer", "google_tool", "update_setting",
        // Dialog & completion
        "ask_user", "finish"
    )

    private val batchableSubActions = setOf(
        "click", "long_click", "type", "scroll", "swipe", "tap_xy",
        "back", "home", "recents", "notifications", "quick_settings",
        "open_app", "open_settings_panel", "wait"
    )

    private const val MAX_BATCH_STEPS = 6

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun parse(rawOutput: String): ActionParseResult {
        val trimmed = com.aslan.assistant.llm.visibleReply(rawOutput)
        if (trimmed.isBlank()) {
            return ActionParseResult.Failure("Model boş yanıt döndürdü.", rawOutput)
        }

        // First attempt: direct parse
        tryParseJsonObject(trimmed)?.let { return ActionParseResult.Success(it, wasRepaired = false) }

        // Repair pipeline: strip code fences, extract balanced {...}, normalize smart quotes & trailing commas
        val repairedCandidate = repairJsonText(trimmed)
        if (repairedCandidate != null) {
            tryParseJsonObject(repairedCandidate)?.let {
                if (it.action == "run_terminal" && !trimmed.startsWith("{") && !trimmed.startsWith("~~~"))
                    return ActionParseResult.Failure("Komut metni yalın JSON olmalı.", "")
                return ActionParseResult.Success(it, wasRepaired = true)
            }
        }

        return ActionParseResult.Failure(
            reason = "Model çıktısı geçerli JSON eylem şemasına uymuyor.",
            rawOutput = trimmed.take(300)
        )
    }

    private fun tryParseJsonObject(candidate: String): AgentDecision? {
        return runCatching {
            val element = lenientJson.parseToJsonElement(candidate)
            val obj = element.jsonObject
            extractDecision(obj, allowBatch = true)
        }.getOrNull()
    }

    private fun extractDecision(obj: JsonObject, allowBatch: Boolean): AgentDecision? {
        fun readInt(vararg keys: String): Int? {
            for (k in keys) {
                val p = obj[k] as? JsonPrimitive ?: continue
                p.intOrNull?.let { return it }
                p.contentOrNull?.trim()?.toIntOrNull()?.let { return it }
            }
            return null
        }

        fun readString(vararg keys: String): String? {
            for (k in keys) {
                val p = obj[k] as? JsonPrimitive ?: continue
                val s = p.contentOrNull
                if (s != null) return s
            }
            return null
        }

        fun readBool(vararg keys: String): Boolean {
            for (k in keys) {
                val p = obj[k] as? JsonPrimitive ?: continue
                p.booleanOrNull?.let { return it }
                val s = p.contentOrNull?.trim()?.lowercase()
                if (s == "true" || s == "1") return true
                if (s == "false" || s == "0") return false
            }
            return false
        }

        val rawAction = (obj["action"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        val rawStepsArr = if (allowBatch) obj["steps"] as? JsonArray else null

        if (allowBatch && rawStepsArr != null && rawStepsArr.isNotEmpty() &&
            (rawAction == null || rawAction == "batch")
        ) {
            val subSteps = rawStepsArr.mapNotNull { el ->
                val subObj = el as? JsonObject ?: return@mapNotNull null
                val parsed = extractDecision(subObj, allowBatch = false) ?: return@mapNotNull null
                if (parsed.action in batchableSubActions) parsed else null
            }.take(MAX_BATCH_STEPS)

            if (subSteps.isNotEmpty()) {
                return AgentDecision(
                    thought = readString("thought").orEmpty(),
                    action = "batch",
                    finishMessage = readString("finish_message", "done_message", "finishMessage"),
                    steps = subSteps
                )
            }
        }

        if (rawAction == null || rawAction !in validActions || rawAction == "batch") return null

        return AgentDecision(
            thought = readString("thought").orEmpty(),
            action = rawAction,
            nodeId = readInt("node_id", "nodeId", "id"),
            text = readString("text", "value", "name", "place", "setting", "command", "cmd"),
            direction = readString("direction", "event", "trigger", "target"),
            x = readInt("x", "mb", "seconds", "minutes"),
            y = readInt("y"),
            app = readString("app", "panel"),
            query = readString("query", "q", "to", "address", "channel"),
            message = readString("message", "body", "subject", "payload"),
            finishMessage = readString("finish_message", "done_message", "finishMessage"),
            submit = readBool("submit", "enter", "press_enter"),
            time = readString("time", "saat"),
            repeatDaily = readBool("repeat_daily", "repeatDaily", "daily"),
            routineAction = readString("routine_action", "routineAction", "mode")
        )
    }

    private fun repairJsonText(raw: String): String? {
        var text = raw
            .replace("\u201C", "\"")
            .replace("\u201D", "\"")
            .replace("\u2018", "'")
            .replace("\u2019", "'")

        val fenceRegex = Regex("""```(?:json)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE)
        fenceRegex.find(text)?.let { match ->
            text = match.groupValues[1].trim()
        }

        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        var end = -1
        for (i in start until text.length) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\' && inString) {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
            }
        }

        var snippet = if (end > start) {
            text.substring(start, end + 1)
        } else {
            text.substring(start).trimEnd(',', ' ', '\n', '\r') + "}"
        }

        snippet = snippet.replace(Regex(""",\s*([}\]])"""), "$1")
        snippet = snippet.replace("\r\n", " ").replace('\n', ' ')
        return snippet
    }
}
