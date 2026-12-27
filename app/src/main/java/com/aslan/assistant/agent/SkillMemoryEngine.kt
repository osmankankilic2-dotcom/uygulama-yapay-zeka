package com.aslan.assistant.agent

import android.content.Context
import android.content.SharedPreferences
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.service.AccessibilityAction
import com.aslan.assistant.service.AppLauncher
import com.aslan.assistant.service.AppMatchEngine
import com.aslan.assistant.service.AslanAccessibilityService
import com.aslan.assistant.service.ScreenNode
import com.aslan.assistant.service.ScreenSnapshot
import com.aslan.assistant.service.ScrollDirection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.min

/**
 * Semantic selector for a UI element that stays valid even when dynamic node IDs change
 * between runs or screen layouts shift slightly.
 */
@Serializable
data class LearnedUiSelector(
    val viewId: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val hintText: String? = null,
    val className: String? = null,
    val isEditable: Boolean = false
)

/**
 * One replayable step inside a learned skill/workflow.
 * Supports parameterized placeholders like `{{ARG1}}` inside `text` so a skill learned on
 * "Instagram'da kedi ara" instantly replays on "Instagram'da futbol ara" with ZERO LLM calls!
 */
@Serializable
data class LearnedStep(
    val action: String, // "open_app", "open_settings_panel", "click", "long_click", "type", "scroll", "back", "home"
    val app: String? = null,
    val expectedPackage: String? = null,
    val selector: LearnedUiSelector? = null,
    val textTemplate: String? = null,
    val submit: Boolean = false,
    val direction: String? = null,
    val sensitive: Boolean = false
)

@Serializable
data class LearnedSkill(
    val id: String,
    val intentTemplate: String, // normalized template e.g. "instagramda {{ARG1}} ara"
    val sampleGoal: String,
    val targetAppPackage: String = "",
    val targetAppName: String = "",
    val steps: List<LearnedStep>,
    val successCount: Int = 1,
    val failureCount: Int = 0,
    val lastUsedAtMs: Long = System.currentTimeMillis(),
    val isBuiltIn: Boolean = false
)

/**
 * Per-app landmark memory: remembers key resource IDs & button labels (search bar, send button,
 * back, compose, etc.) discovered during earlier runs so even BRAND-NEW tasks in that app
 * finish in 1-2 turns instead of 5-6 turns!
 */
@Serializable
data class AppUiLandmark(
    val packageName: String,
    val roleLabel: String, // e.g. "click:Ara", "type:search_src_text"
    val selector: LearnedUiSelector,
    val seenCount: Int = 1
)

data class RecordedExecutionStep(
    val decision: AgentDecision,
    val beforeSnapshot: ScreenSnapshot,
    val targetNode: ScreenNode?,
    val succeeded: Boolean
)

data class SkillMatch(
    val skill: LearnedSkill,
    val boundArgs: Map<String, String>,
    val score: Double
)

sealed interface SkillReplayOutcome {
    data class Completed(val summary: String, val stepsExecuted: Int, val skillName: String) : SkillReplayOutcome
    data class PartialHandoffToLlm(val completedSummary: String, val remainingGoal: String, val stepsExecuted: Int) : SkillReplayOutcome
    data object NotApplicable : SkillReplayOutcome
}

/**
 * Procedural Learning & Predictive Replay Engine ("Öğrenen Hızlı Hafıza"):
 * - Records successful UI workflows into semantic, parameterized recipes.
 * - Replays known workflows directly through Accessibility in milliseconds (ZERO LLM calls!).
 * - Self-heals gracefully: if an app updates its UI and a selector misses, hands off the live
 *   screen state cleanly to the LLM agent loop, which completes the task and updates the recipe.
 * - Accumulates per-app UI landmarks to accelerate brand-new tasks in previously visited apps.
 */
object SkillMemoryEngine {
    private const val PREFS_NAME = "aslan_skill_memory"
    private const val KEY_SKILLS_JSON = "learned_skills_json"
    private const val KEY_LANDMARKS_JSON = "app_landmarks_json"
    private const val MAX_USER_SKILLS = 80
    private const val MAX_LANDMARKS_PER_APP = 14
    private const val MAX_TOTAL_LANDMARKS = 200

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        prettyPrint = false
    }

    private var prefs: SharedPreferences? = null

    private val _skills = MutableStateFlow<List<LearnedSkill>>(emptyList())
    val skills: StateFlow<List<LearnedSkill>> = _skills.asStateFlow()

    private val _landmarks = MutableStateFlow<List<AppUiLandmark>>(emptyList())
    val landmarks: StateFlow<List<AppUiLandmark>> = _landmarks.asStateFlow()

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp
        val loadedSkills = sp.getString(KEY_SKILLS_JSON, null)?.let { raw ->
            runCatching { json.decodeFromString<List<LearnedSkill>>(raw) }.getOrNull()
        }.orEmpty()
        val loadedLandmarks = sp.getString(KEY_LANDMARKS_JSON, null)?.let { raw ->
            runCatching { json.decodeFromString<List<AppUiLandmark>>(raw) }.getOrNull()
        }.orEmpty()

        _skills.value = mergeWithBuiltInPlaybooks(loadedSkills)
        _landmarks.value = loadedLandmarks
    }

    /** Test-friendly pure initializer without Android Context. */
    internal fun resetForUnitTests(initialSkills: List<LearnedSkill> = emptyList()) {
        prefs = null
        _skills.value = mergeWithBuiltInPlaybooks(initialSkills)
        _landmarks.value = emptyList()
    }

    fun deleteSkill(skillId: String) {
        val next = _skills.value.filterNot { it.id == skillId && !it.isBuiltIn }
        persistSkills(next)
    }

    fun clearUserLearnedMemory() {
        persistSkills(builtInPlaybooks())
        persistLandmarks(emptyList())
        AppLogger.info("SkillMemory", "Kullanıcı tarafından öğrenilen beceri hafızası temizlendi.")
    }

    /**
     * Extracts stable semantic selectors from a completed LLM run and learns/updates a reusable
     * parameterized skill + per-app UI landmarks.
     */
    fun learnFromCompletedRun(
        goal: String,
        recordedSteps: List<RecordedExecutionStep>
    ): LearnedSkill? {
        val cleanGoal = goal.trim()
        if (cleanGoal.length < 4) return null
        val successful = recordedSteps.filter { it.succeeded }
        if (successful.isEmpty() || successful.size > 12) return null

        // Never memorize sensitive password/payment flows
        if (successful.any { it.beforeSnapshot.hasPasswordFields || it.targetNode?.isPassword == true }) {
            return null
        }

        val normGoal = normalizeForMatching(cleanGoal).removePrefix("lutfen ")
        var templateGoal = normGoal
        val argValues = LinkedHashMap<String, String>() // argValueNorm -> "{{ARGn}}"
        var nextArgIdx = 1

        // Parameterize typed text that appears inside the user's goal
        val learnedSteps = ArrayList<LearnedStep>()
        var mainPkg = ""
        var mainApp = ""

        for (rec in successful) {
            val d = rec.decision
            val act = d.action
            if (act !in LEARNABLE_ACTIONS) continue
            val snapPkg = rec.beforeSnapshot.packageName
            if (act != "open_app" && mainPkg.isBlank() && snapPkg.isNotBlank() && snapPkg != "bilinmiyor" && snapPkg != "accessibility_off") {
                mainPkg = snapPkg
            }
            if (act == "open_app" && !d.app.isNullOrBlank()) {
                mainApp = d.app.trim()
                learnedSteps.add(LearnedStep(action = "open_app", app = mainApp))
                continue
            }
            if (act == "open_settings_panel") {
                learnedSteps.add(LearnedStep(action = "open_settings_panel", app = d.app ?: d.text))
                continue
            }
            if (act in setOf("back", "home")) {
                learnedSteps.add(LearnedStep(action = act))
                continue
            }
            if (act == "scroll") {
                learnedSteps.add(
                    LearnedStep(
                        action = "scroll",
                        expectedPackage = snapPkg,
                        direction = d.direction ?: "down"
                    )
                )
                continue
            }

            val node = rec.targetNode ?: continue
            val selector = buildSelector(node) ?: continue

            // Also accumulate app UI landmark for future first-run acceleration!
            if (snapPkg.isNotBlank() && snapPkg != "bilinmiyor") {
                val roleHint = (selector.viewId ?: selector.contentDescription ?: selector.text ?: selector.hintText)
                    ?.take(28)
                if (!roleHint.isNullOrBlank()) {
                    recordLandmark(snapPkg, "$act:$roleHint", selector)
                }
            }

            if (act == "type") {
                val typed = d.text.orEmpty().trim()
                if (typed.isBlank()) return null
                val typedNorm = normalizeForMatching(typed).ifBlank { return null }
                val token = if (typedNorm.length >= 2 && templateGoal.contains(typedNorm)) {
                    argValues.getOrPut(typedNorm) {
                        val t = "{{ARG${nextArgIdx++}}}"
                        templateGoal = templateGoal.replaceFirst(typedNorm, t)
                        t
                    }
                } else {
                    typed
                }
                learnedSteps.add(
                    LearnedStep(
                        action = "type",
                        expectedPackage = snapPkg,
                        selector = selector,
                        textTemplate = token,
                        submit = d.submit
                    )
                )
            } else if (act == "click" || act == "long_click") {
                val labelNorm = normalizeForMatching(
                    listOfNotNull(node.text, node.contentDescription).joinToString(" ")
                )
                val isSensitive = SENSITIVE_UI_WORDS.any { labelNorm.contains(it) }
                learnedSteps.add(
                    LearnedStep(
                        action = act,
                        expectedPackage = snapPkg,
                        selector = selector,
                        sensitive = isSensitive
                    )
                )
            }
        }

        if (learnedSteps.isEmpty()) return null
        // Collapse duplicate consecutive open_app steps
        val compactSteps = learnedSteps.fold(mutableListOf<LearnedStep>()) { acc, st ->
            if (acc.lastOrNull() != st) acc.add(st)
            acc
        }

        val current = _skills.value.toMutableList()
        val existingIdx = current.indexOfFirst { !it.isBuiltIn && it.intentTemplate == templateGoal }
        val skill = if (existingIdx >= 0) {
            val prev = current[existingIdx]
            prev.copy(
                sampleGoal = cleanGoal,
                targetAppPackage = mainPkg.ifBlank { prev.targetAppPackage },
                targetAppName = mainApp.ifBlank { prev.targetAppName },
                steps = compactSteps,
                successCount = prev.successCount + 1,
                failureCount = 0,
                lastUsedAtMs = System.currentTimeMillis()
            ).also { current[existingIdx] = it }
        } else {
            LearnedSkill(
                id = "skill_${System.currentTimeMillis()}_${templateGoal.hashCode().toUInt()}",
                intentTemplate = templateGoal,
                sampleGoal = cleanGoal,
                targetAppPackage = mainPkg,
                targetAppName = mainApp,
                steps = compactSteps,
                successCount = 1,
                failureCount = 0,
                lastUsedAtMs = System.currentTimeMillis(),
                isBuiltIn = false
            ).also { current.add(0, it) }
        }

        val builtIns = current.filter { it.isBuiltIn }
        val userSkills = current.filterNot { it.isBuiltIn }
            .sortedByDescending { it.successCount * 1_000_000L + (it.lastUsedAtMs / 1000L) }
            .take(MAX_USER_SKILLS)

        persistSkills(userSkills + builtIns)
        AppLogger.info("SkillMemory", "Yeni beceri öğrenildi (${compactSteps.size} adım): '$templateGoal'")
        return skill
    }

    /**
     * Pure, unit-tested matcher that finds the best learned or built-in skill for a goal
     * and extracts any slot arguments (`{{ARG1}}`, etc.).
     */
    fun matchSkill(rawGoal: String, currentPackage: String? = null): SkillMatch? {
        val normGoal = normalizeForMatching(rawGoal).removePrefix("lutfen ")
        if (normGoal.length < 3) return null

        var best: SkillMatch? = null
        for (skill in _skills.value) {
            // Skip heavily failing user skills (auto-decay)
            if (!skill.isBuiltIn && skill.failureCount >= 3 && skill.failureCount > skill.successCount) continue

            val candidate = scoreSkillAgainstGoal(skill, normGoal, rawGoal.trim(), currentPackage)
            if (candidate != null && (best == null || candidate.score > best.score)) {
                best = candidate
            }
        }
        return best?.takeIf { it.score >= 0.76 }
    }

    private fun scoreSkillAgainstGoal(
        skill: LearnedSkill,
        normGoal: String,
        rawGoal: String,
        currentPackage: String?
    ): SkillMatch? {
        val tpl = skill.intentTemplate
        // 1. Exact template match (no slots)
        if (!tpl.contains("{{ARG")) {
            if (tpl == normGoal) {
                val boost = if (!skill.isBuiltIn) 0.04 else 0.0
                return SkillMatch(skill, emptyMap(), 1.0 + boost)
            }
            if (skill.steps.any { it.sensitive || it.submit || it.action == "type" }) return null
            val sim = tokenOverlapSimilarity(tpl, normGoal)
            if (sim >= 0.85) {
                val pkgBonus = if (!currentPackage.isNullOrBlank() && currentPackage == skill.targetAppPackage) 0.05 else 0.0
                return SkillMatch(skill, emptyMap(), sim + pkgBonus)
            }
            return null
        }

        // 2. Parameterized regex match: convert "{{ARG1}}" into capturing group "(.+?)"
        val slotNames = ArrayList<String>()
        val regexPattern = buildString {
            append("^")
            var cursor = 0
            val slotRegex = Regex("""\{\{(ARG\d+)\}\}""")
            for (m in slotRegex.findAll(tpl)) {
                append(Regex.escape(tpl.substring(cursor, m.range.first)))
                append("(.+?)")
                slotNames.add(m.groupValues[1])
                cursor = m.range.last + 1
            }
            append(Regex.escape(tpl.substring(cursor)))
            append("$")
        }
        val match = runCatching { Regex(regexPattern).matchEntire(normGoal) }.getOrNull() ?: return null

        // Recover original-cased argument substring from rawGoal when possible
        val bound = LinkedHashMap<String, String>()
        slotNames.forEachIndexed { idx, name ->
            val capturedNorm = match.groupValues.getOrNull(idx + 1)?.trim().orEmpty()
            if (capturedNorm.isBlank()) return null
            bound[name] = recoverOriginalCasing(rawGoal, capturedNorm)
        }
        val userPriorityBonus = if (!skill.isBuiltIn) 0.05 else 0.0
        val trustBonus = min(skill.successCount, 5) * 0.01
        return SkillMatch(skill, bound, 0.90 + userPriorityBonus + trustBonus)
    }

    /**
     * Replays a matched skill step-by-step directly through Accessibility (ZERO LLM calls!).
     * If a step fails because an app changed layout, gracefully hands off the live state to the LLM.
     */
    suspend fun replayMatchedSkill(
        context: Context,
        service: AslanAccessibilityService,
        match: SkillMatch,
        originalGoal: String
    ): SkillReplayOutcome {
        val skill = match.skill
        val sec = SettingsStore.securitySettings.value
        val allowCrossApp = SettingsStore.llmSettings.value.allowCrossAppNavigation
        val completedDescriptions = ArrayList<String>()
        var executed = 0

        AppLogger.info("SkillReplay", "Hızlı hafıza becerisi yürütülüyor: '${skill.intentTemplate}' (${skill.steps.size} adım)")

        for ((idx, step) in skill.steps.withIndex()) {
            // Safety guard: never auto-click sensitive actions if Full Authority Mode is OFF
            if (step.sensitive && !sec.effectiveScreenFullAutonomous) {
                return SkillReplayOutcome.PartialHandoffToLlm(
                    completedSummary = "Hassas adıma kadar hızlıca hazırlandı (${completedDescriptions.joinToString(" -> ")}).",
                    remainingGoal = "$originalGoal (Ön adımlar zaten tamamlandı: ${completedDescriptions.joinToString(", ")}. Son hassas adım için kullanıcı onayı isteyip tamamla.)",
                    stepsExecuted = executed
                )
            }

            when (step.action) {
                "open_app" -> {
                    val appName = step.app?.takeIf { it.isNotBlank() } ?: continue
                    if (!allowCrossApp) return SkillReplayOutcome.NotApplicable
                    if (!SpeculativePreExecutor.wasRecentlyPreOpened(appName)) {
                        val currentSnap = service.captureScreen(includeSelfApp = false)
                        val alreadyInApp = skill.targetAppPackage.isNotBlank() &&
                            currentSnap.packageName.equals(skill.targetAppPackage, ignoreCase = true)
                        if (!alreadyInApp) {
                            val res = AppLauncher.launchByNameOrPackage(context, appName)
                            if (!res.success) {
                                recordReplayResult(skill.id, success = false)
                                return SkillReplayOutcome.NotApplicable
                            }
                            delay(340L)
                        }
                    }
                    executed++
                    completedDescriptions.add("$appName açıldı")
                }

                "open_settings_panel" -> {
                    val panel = step.app ?: "settings"
                    val (ok, msg) = FastCommandRouter.openSettingsPanel(context, panel)
                    if (!ok) {
                        recordReplayResult(skill.id, success = false)
                        return SkillReplayOutcome.NotApplicable
                    }
                    delay(260L)
                    executed++
                    completedDescriptions.add(msg)
                }

                "back" -> {
                    service.performAction(AccessibilityAction.Back, postActionDelayMs = 80L)
                    executed++
                    completedDescriptions.add("Geri")
                }

                "home" -> {
                    if (!allowCrossApp) return SkillReplayOutcome.NotApplicable
                    service.performAction(AccessibilityAction.Home, postActionDelayMs = 80L)
                    executed++
                    completedDescriptions.add("Ana ekran")
                }

                "scroll" -> {
                    val dir = ScrollDirection.fromString(step.direction)
                    service.performAction(AccessibilityAction.Scroll(null, dir), postActionDelayMs = 100L)
                    executed++
                    completedDescriptions.add("Kaydırıldı (${dir.displayLabel})")
                }

                "click", "long_click", "type" -> {
                    val selector = step.selector ?: break
                    val matchedNode = waitForMatchingNode(service, selector, step.expectedPackage, maxAttempts = 6)
                    if (matchedNode == null) {
                        recordReplayResult(skill.id, success = false)
                        AppLogger.warn("SkillReplay", "Adım ${idx + 1} öğesi bulunamadı; LLM'e devrediliyor.")
                        return if (executed > 0) {
                            SkillReplayOutcome.PartialHandoffToLlm(
                                completedSummary = completedDescriptions.joinToString(" -> "),
                                remainingGoal = "$originalGoal (İlk $executed adım hızlı hafıza ile yapıldı: ${completedDescriptions.joinToString(", ")}. Kalan kısmı mevcut ekrandan tamamla.)",
                                stepsExecuted = executed
                            )
                        } else {
                            SkillReplayOutcome.NotApplicable
                        }
                    }
                    if (matchedNode.isPassword) {
                        return SkillReplayOutcome.NotApplicable
                    }

                    val action = when (step.action) {
                        "click" -> AccessibilityAction.Click(matchedNode.id)
                        "long_click" -> AccessibilityAction.LongClick(matchedNode.id)
                        "type" -> {
                            val resolvedText = substituteSlots(step.textTemplate.orEmpty(), match.boundArgs)
                            AccessibilityAction.Type(matchedNode.id, resolvedText, submit = step.submit)
                        }
                        else -> break
                    }

                    val res = service.performAction(action, includeSelfApp = false, postActionDelayMs = 95L)
                    if (!res.success || res.requiresUserHelp) {
                        recordReplayResult(skill.id, success = false)
                        return if (executed > 0) {
                            SkillReplayOutcome.PartialHandoffToLlm(
                                completedSummary = completedDescriptions.joinToString(" -> "),
                                remainingGoal = "$originalGoal (Hızlı hafıza adım ${idx + 1}'de durdu: ${res.message}. Mevcut ekrandan devam et.)",
                                stepsExecuted = executed
                            )
                        } else {
                            SkillReplayOutcome.NotApplicable
                        }
                    }
                    executed++
                    completedDescriptions.add(
                        when (step.action) {
                            "type" -> "'${substituteSlots(step.textTemplate.orEmpty(), match.boundArgs)}' yazıldı"
                            else -> selector.text ?: selector.contentDescription ?: selector.viewId ?: "tıklandı"
                        }
                    )
                }
            }
        }

        if (executed == 0) return SkillReplayOutcome.NotApplicable
        recordReplayResult(skill.id, success = true)
        val summary = buildString {
            append("Hafızadan $executed adım denendi. Sonuç ayrıca doğrulanmadı. ")
            append(completedDescriptions.takeLast(3).joinToString(", "))
            append(".")
        }
        AppLogger.info("SkillReplay", summary)
        return SkillReplayOutcome.Completed(summary, executed, skill.sampleGoal)
    }

    /**
     * Returns a compact 1-line hint of remembered UI landmarks for the current app package
     * so even BRAND-NEW tasks in that app execute in 1-2 turns!
     */
    fun buildAppMemoryHint(packageName: String): String? {
        if (packageName.isBlank() || packageName == "bilinmiyor") return null
        val appMarks = _landmarks.value
            .filter { it.packageName.equals(packageName, ignoreCase = true) }
            .sortedByDescending { it.seenCount }
            .take(6)
        if (appMarks.isEmpty()) return null
        return appMarks.joinToString(" | ") { lm ->
            val sel = lm.selector.viewId?.let { "rid=$it" }
                ?: lm.selector.contentDescription?.let { "desc=\"$it\"" }
                ?: lm.selector.text?.let { "txt=\"$it\"" }
                ?: lm.roleLabel
            "${lm.roleLabel}($sel)"
        }
    }

    private suspend fun waitForMatchingNode(
        service: AslanAccessibilityService,
        selector: LearnedUiSelector,
        expectedPackage: String?,
        maxAttempts: Int
    ): ScreenNode? {
        repeat(maxAttempts) { attempt ->
            val snap = service.captureScreen(includeSelfApp = false)
            if (expectedPackage.isNullOrBlank() || expectedPackage == snap.packageName) {
                findBestNodeForSelector(snap.nodes, selector)?.let { return it }
            }
            if (attempt < maxAttempts - 1) {
                delay(if (attempt == 0) 140L else 220L)
            }
        }
        return null
    }

    /** Pure, unit-tested semantic selector matcher against a live node list. */
    internal fun findBestNodeForSelector(nodes: List<ScreenNode>, selector: LearnedUiSelector): ScreenNode? {
        var bestNode: ScreenNode? = null
        var bestScore = 0
        for (n in nodes) {
            if (n.isPassword) continue
            var score = 0
            if (!selector.viewId.isNullOrBlank() && !n.viewId.isNullOrBlank()) {
                if (n.viewId.equals(selector.viewId, ignoreCase = true)) score += 100
                else if (n.viewId.contains(selector.viewId, ignoreCase = true)) score += 50
            }
            if (!selector.text.isNullOrBlank() && !n.text.isNullOrBlank()) {
                if (n.text.equals(selector.text, ignoreCase = true)) score += 70
                else if (n.text.contains(selector.text, ignoreCase = true)) score += 35
            }
            if (!selector.contentDescription.isNullOrBlank() && !n.contentDescription.isNullOrBlank()) {
                if (n.contentDescription.equals(selector.contentDescription, ignoreCase = true)) score += 70
                else if (n.contentDescription.contains(selector.contentDescription, ignoreCase = true)) score += 35
            }
            if (!selector.hintText.isNullOrBlank() && !n.hintText.isNullOrBlank()) {
                if (n.hintText.equals(selector.hintText, ignoreCase = true)) score += 55
                else if (n.hintText.contains(selector.hintText, ignoreCase = true)) score += 25
            }
            if (selector.isEditable && n.isEditable) score += 25
            if (selector.isEditable && !n.isEditable && score < 100) score -= 40
            if (!selector.className.isNullOrBlank() && n.className == selector.className) score += 10

            if (score >= 60 && score > bestScore) {
                bestScore = score
                bestNode = n
            }
        }
        return bestNode
    }

    internal fun substituteSlots(template: String, boundArgs: Map<String, String>): String {
        var out = template
        for ((k, v) in boundArgs) {
            out = out.replace("{{$k}}", v)
        }
        return out
    }

    internal fun normalizeForMatching(raw: String): String {
        return AppMatchEngine.normalize(raw)
            .replace(Regex("""['"`.,!?]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun recoverOriginalCasing(rawGoal: String, capturedNorm: String): String {
        val rawTokens = rawGoal.trim().split(Regex("""\s+"""))
        val normTokens = capturedNorm.split(' ').filter { it.isNotBlank() }
        if (normTokens.isEmpty() || rawTokens.size < normTokens.size) return capturedNorm
        for (start in 0..(rawTokens.size - normTokens.size)) {
            val slice = rawTokens.subList(start, start + normTokens.size)
            val sliceNorm = normalizeForMatching(slice.joinToString(" "))
            if (sliceNorm == capturedNorm) {
                return slice.joinToString(" ").trim('"', '\'', '.', ',', '!', '?')
            }
        }
        return capturedNorm
    }

    private fun tokenOverlapSimilarity(a: String, b: String): Double {
        val sa = a.split(' ').filter { it.length >= 2 }.toSet()
        val sb = b.split(' ').filter { it.length >= 2 }.toSet()
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        val inter = sa.intersect(sb).size.toDouble()
        val union = sa.union(sb).size.toDouble()
        return inter / union
    }

    private fun buildSelector(node: ScreenNode): LearnedUiSelector? {
        val vid = node.viewId?.takeIf { it.isNotBlank() }
        val txt = node.text?.takeIf { it.isNotBlank() && it.length <= 48 }
        val desc = node.contentDescription?.takeIf { it.isNotBlank() && it.length <= 48 }
        val hint = node.hintText?.takeIf { it.isNotBlank() && it.length <= 48 }
        if (vid == null && txt == null && desc == null && hint == null && !node.isEditable) return null
        return LearnedUiSelector(
            viewId = vid,
            text = txt,
            contentDescription = desc,
            hintText = hint,
            className = node.className,
            isEditable = node.isEditable
        )
    }

    private fun recordLandmark(pkg: String, roleLabel: String, selector: LearnedUiSelector) {
        val current = _landmarks.value.toMutableList()
        val idx = current.indexOfFirst {
            it.packageName.equals(pkg, ignoreCase = true) && it.roleLabel.equals(roleLabel, ignoreCase = true)
        }
        if (idx >= 0) {
            current[idx] = current[idx].copy(selector = selector, seenCount = current[idx].seenCount + 1)
        } else {
            current.add(AppUiLandmark(pkg, roleLabel, selector, 1))
        }
        val trimmed = current
            .groupBy { it.packageName }
            .values
            .flatMap { group -> group.sortedByDescending { it.seenCount }.take(MAX_LANDMARKS_PER_APP) }
            .sortedByDescending { it.seenCount }
            .take(MAX_TOTAL_LANDMARKS)
        persistLandmarks(trimmed)
    }

    private fun recordReplayResult(skillId: String, success: Boolean) {
        val updated = _skills.value.map { s ->
            if (s.id != skillId) s
            else if (success) s.copy(successCount = s.successCount + 1, failureCount = 0, lastUsedAtMs = System.currentTimeMillis())
            else s.copy(failureCount = s.failureCount + 1)
        }
        persistSkills(updated)
    }

    private fun persistSkills(list: List<LearnedSkill>) {
        _skills.value = list
        prefs?.edit()?.putString(KEY_SKILLS_JSON, json.encodeToString(list.filterNot { it.isBuiltIn }))?.apply()
    }

    private fun persistLandmarks(list: List<AppUiLandmark>) {
        _landmarks.value = list
        prefs?.edit()?.putString(KEY_LANDMARKS_JSON, json.encodeToString(list))?.apply()
    }

    private fun mergeWithBuiltInPlaybooks(userSkills: List<LearnedSkill>): List<LearnedSkill> {
        val userTemplates = userSkills.map { it.intentTemplate }.toSet()
        val builtins = builtInPlaybooks().filterNot { it.intentTemplate in userTemplates }
        return userSkills + builtins
    }

    /**
     * Pre-seeded everyday Android UI playbooks so even FIRST-TIME runs on popular apps are lightning fast!
     */
    private fun builtInPlaybooks(): List<LearnedSkill> = listOf(
        LearnedSkill(
            id = "builtin_instagram_search",
            intentTemplate = "instagramda {{ARG1}} ara",
            sampleGoal = "Instagram'da doğa videoları ara",
            targetAppPackage = "com.instagram.android",
            targetAppName = "Instagram",
            steps = listOf(
                LearnedStep(action = "open_app", app = "Instagram"),
                LearnedStep(
                    action = "click",
                    expectedPackage = "com.instagram.android",
                    selector = LearnedUiSelector(viewId = "search_tab", contentDescription = "Ara")
                ),
                LearnedStep(
                    action = "click",
                    expectedPackage = "com.instagram.android",
                    selector = LearnedUiSelector(viewId = "action_bar_search_edit_text", hintText = "Ara", isEditable = true)
                ),
                LearnedStep(
                    action = "type",
                    expectedPackage = "com.instagram.android",
                    selector = LearnedUiSelector(viewId = "action_bar_search_edit_text", hintText = "Ara", isEditable = true),
                    textTemplate = "{{ARG1}}",
                    submit = true
                )
            ),
            isBuiltIn = true
        ),
        LearnedSkill(
            id = "builtin_instagram_search_spaced",
            intentTemplate = "instagram da {{ARG1}} ara",
            sampleGoal = "Instagram da müzik ara",
            targetAppPackage = "com.instagram.android",
            targetAppName = "Instagram",
            steps = listOf(
                LearnedStep(action = "open_app", app = "Instagram"),
                LearnedStep(
                    action = "click",
                    expectedPackage = "com.instagram.android",
                    selector = LearnedUiSelector(viewId = "search_tab", contentDescription = "Ara")
                ),
                LearnedStep(
                    action = "click",
                    expectedPackage = "com.instagram.android",
                    selector = LearnedUiSelector(viewId = "action_bar_search_edit_text", hintText = "Ara", isEditable = true)
                ),
                LearnedStep(
                    action = "type",
                    expectedPackage = "com.instagram.android",
                    selector = LearnedUiSelector(viewId = "action_bar_search_edit_text", hintText = "Ara", isEditable = true),
                    textTemplate = "{{ARG1}}",
                    submit = true
                )
            ),
            isBuiltIn = true
        ),
        LearnedSkill(
            id = "builtin_playstore_search",
            intentTemplate = "play storeda {{ARG1}} ara",
            sampleGoal = "Play Store'da hesap makinesi ara",
            targetAppPackage = "com.android.vending",
            targetAppName = "Play Store",
            steps = listOf(
                LearnedStep(action = "open_app", app = "Play Store"),
                LearnedStep(
                    action = "click",
                    expectedPackage = "com.android.vending",
                    selector = LearnedUiSelector(viewId = "search_bar_hint", contentDescription = "Uygulama ve oyun arayın")
                ),
                LearnedStep(
                    action = "type",
                    expectedPackage = "com.android.vending",
                    selector = LearnedUiSelector(viewId = "search_box_text_input", isEditable = true),
                    textTemplate = "{{ARG1}}",
                    submit = true
                )
            ),
            isBuiltIn = true
        )
    )

    private val LEARNABLE_ACTIONS = setOf(
        "open_app", "open_settings_panel", "click", "long_click", "type", "scroll", "back", "home"
    )

    private val SENSITIVE_UI_WORDS = listOf(
        "gonder", "send", "sil", "delete", "kaldir", "remove", "ode", "pay", "satin al",
        "buy", "onayla", "confirm", "paylas", "share", "yayinla", "post", "transfer"
    )
}
