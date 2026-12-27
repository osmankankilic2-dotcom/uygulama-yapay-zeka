package com.aslan.assistant.agent

import com.aslan.assistant.llm.ModelJob
import com.aslan.assistant.llm.forJob
import android.content.Context
import android.view.KeyEvent
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.AssistantRunState
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.DefaultSystemPrompt
import com.aslan.assistant.llm.LlmMessage
import com.aslan.assistant.llm.LlmProvider
import com.aslan.assistant.llm.LlmProviderFactory
import com.aslan.assistant.llm.LlmRequest
import com.aslan.assistant.service.AccessibilityAction
import com.aslan.assistant.service.AslanTerminalEngine
import com.aslan.assistant.service.TerminalExecutionTarget
import com.aslan.assistant.service.AslanAccessibilityService
import com.aslan.assistant.service.AslanNotificationListenerService
import com.aslan.assistant.service.AutomationRoutineManager
import com.aslan.assistant.service.BatteryHealthAnalyzer
import com.aslan.assistant.service.CompactScreenFormatter
import com.aslan.assistant.service.DeviceHardwareController
import com.aslan.assistant.service.DeviceRingerController
import com.aslan.assistant.service.GoogleWorkspaceTools
import com.aslan.assistant.service.HotspotAndDataLimitMonitor
import com.aslan.assistant.service.LocationAndRulesEngine
import com.aslan.assistant.service.LocationTriggerEvent
import com.aslan.assistant.service.ProductivityTools
import com.aslan.assistant.service.RoutineActionType
import com.aslan.assistant.service.ScreenReadStatus
import com.aslan.assistant.service.ScreenSnapshot
import com.aslan.assistant.service.ScrollDirection
import com.aslan.assistant.service.SmsReader
import com.aslan.assistant.speech.StepNarrationMode
import com.aslan.assistant.trigger.TriggerStopWords
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AgentStepRecord(
    val stepNumber: Int,
    val thought: String,
    val actionSummary: String,
    val resultSummary: String,
    val screenChanged: Boolean
)

data class PendingUserPrompt(
    val message: String,
    val isConfirmation: Boolean,
    val isSensitiveAppPause: Boolean = false,
    val voiceReply: Boolean = false,
    val ruleKey: String? = null
)

object AgentLoopController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null

    @Volatile
    private var userResponseDeferred: CompletableDeferred<String?>? = null

    private val _currentGoal = MutableStateFlow<String?>(null)
    val currentGoal: StateFlow<String?> = _currentGoal.asStateFlow()

    private val _recentSteps = MutableStateFlow<List<AgentStepRecord>>(emptyList())
    val recentSteps: StateFlow<List<AgentStepRecord>> = _recentSteps.asStateFlow()

    private val _pendingPrompt = MutableStateFlow<PendingUserPrompt?>(null)
    val pendingPrompt: StateFlow<PendingUserPrompt?> = _pendingPrompt.asStateFlow()

    private val _lastSummary = MutableStateFlow<String?>(null)
    val lastSummary: StateFlow<String?> = _lastSummary.asStateFlow()

    fun startGoal(
        context: Context,
        goal: String,
        providerOverride: LlmProvider? = null,
        terminalTarget: TerminalExecutionTarget? = null,
        onCompleted: ((String) -> Unit)? = null
    ) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isBlank()) {
            ErrorNotifier.reportError("Agent", "Boş komut çalıştırılamaz.")
            return
        }

        if (SettingsStore.triggerSettings.value.voiceStopEnabled && TriggerStopWords.isStopCommand(cleanGoal)) {
            stop(context)
            return
        }

        cancelInternal()
        _currentGoal.value = cleanGoal
        _recentSteps.value = emptyList()
        _pendingPrompt.value = null
        _lastSummary.value = null

        val appContext = context.applicationContext
        val service = AslanAccessibilityService.getInstance()?.takeIf { SettingsStore.securitySettings.value.allowScreenUiControl }
        val selected = terminalTarget ?: SettingsStore.terminalSettings.value.selectedTarget
        val batteryAlert = if (terminalTarget == null) com.aslan.assistant.service.BatteryAlerts.parse(cleanGoal) else null
        val pref = if (terminalTarget == null) AssistantPreferences.parse(cleanGoal) else null
        val requestedTerminal = if (pref != null) null else CommandIntent.selectedTarget(cleanGoal, selected) ?: terminalTarget
        val contact = if (requestedTerminal == null && providerOverride == null) ContactDialogue.parse(cleanGoal) else null
        val startingPackage = service?.takeIf { requestedTerminal == null && contact == null && pref == null && batteryAlert == null }?.captureScreen(includeSelfApp = false)?.packageName
            ?.takeIf { it.isNotBlank() && it != appContext.packageName && it != "com.android.systemui" && it != "bilinmiyor" }

        activeJob = scope.launch {
            try {
                if (pref != null || batteryAlert != null) {
                    val policy = SettingsStore.securitySettings.value
                    val ask = !policy.effectiveScreenFullAutonomous &&
                        (policy.screenControlPermissionLevel == ControlPermissionLevel.ASK_EVERY_STEP ||
                            (pref?.key == "auto_read_notifications" && pref.value == "true"))
                    val allowed = !ask || askUserAndWait(appContext,
                        PendingUserPrompt("Bu ayarı değiştireyim mi?\n$cleanGoal", true, voiceReply = true)) == "APPROVED"
                    val result = when {
                        !allowed -> "Ayar değişmedi."
                        batteryAlert != null -> com.aslan.assistant.service.BatteryAlerts.save(appContext, batteryAlert)
                        else -> AssistantPreferences.applyChange(appContext, requireNotNull(pref))
                    }
                    finishWithMessage(appContext, result, onCompleted)
                    return@launch
                }
                if (requestedTerminal != null) {
                    ServiceStateHolder.startSession(appContext, AssistantRunState.RUNNING,
                        "Terminal işlemi • ${requestedTerminal.displayLabel}")
                    val output = runTerminalGoal(appContext, cleanGoal, requestedTerminal, providerOverride)
                    finishWithMessage(appContext, output, onCompleted)
                    return@launch
                }
                var effectiveGoal = cleanGoal
                if (providerOverride == null) {
                    if (contact != null) {
                        val filled = ContactDialogue.complete(contact) { question ->
                            askUserAndWait(appContext, PendingUserPrompt(question, false, voiceReply = true))
                        }
                        if (filled == null) {
                            finishWithMessage(appContext, "İşlem iptal edildi. Arama veya gönderim yapılmadı.", onCompleted)
                            return@launch
                        }
                        effectiveGoal = filled
                    }
                    val policy = SettingsStore.securitySettings.value
                    val everyStep = !policy.effectiveScreenFullAutonomous &&
                        policy.screenControlPermissionLevel == ControlPermissionLevel.ASK_EVERY_STEP
                    val fastResult = FastCommandRouter.tryHandle(appContext, effectiveGoal, service,
                        confirmEachPhoneAction = if (everyStep) { action ->
                            askUserAndWait(appContext, PendingUserPrompt("Bu adım uygulansın mı?\n$action", true, voiceReply = contact != null)) == "APPROVED"
                        } else null)
                    when (val fast = fastResult) {
                        is FastRouteResult.Completed -> {
                            AppLogger.info("FastPath", "Yerel işlem tamamlandı.")
                            _recentSteps.value = listOf(
                                AgentStepRecord(1, "Yerel hızlı komut", cleanGoal, fast.message, true)
                            )
                            finishWithMessage(appContext, fast.message, onCompleted = onCompleted)
                            return@launch
                        }
                        is FastRouteResult.ConfirmTerminal -> {
                            val reply = askUserAndWait(appContext, PendingUserPrompt(fast.prompt, true, ruleKey = fast.ruleKey))
                            val message = if (reply == "APPROVED") {
                                com.aslan.assistant.service.AslanTerminalEngine.runCommand(appContext, fast.command, fast.target)
                                    .report(fast.command)
                            } else "Terminal komutu iptal edildi."
                            finishWithMessage(appContext, message, onCompleted)
                            return@launch
                        }
                        is FastRouteResult.ConfirmSms -> {
                            val reply = askUserAndWait(appContext, PendingUserPrompt("Bu SMS’i göndereyim mi?\n${fast.command}", true, voiceReply = true))
                            val message = if (reply == "APPROVED") {
                                com.aslan.assistant.service.ContactReminder.sendSmsNow(appContext, fast.command, approved = true)
                                    ?: "SMS komutu anlaşılamadı."
                            } else "SMS gönderimi iptal edildi."
                            finishWithMessage(appContext, message, onCompleted)
                            return@launch
                        }
                        is FastRouteResult.ConfirmCall -> {
                            val sec = SettingsStore.securitySettings.value
                            val callRule = "call:${fast.contact.phoneNumber.filter(Char::isDigit)}"
                            val alreadyAllowed = sec.effectiveScreenFullAutonomous ||
                                (sec.screenControlPermissionLevel != ControlPermissionLevel.ASK_EVERY_STEP && callRule in sec.alwaysAllowedRules)
                            val approved = if (alreadyAllowed) {
                                true
                            } else {
                                val reply = askUserAndWait(
                                    context = appContext,
                                    prompt = PendingUserPrompt(
                                        message = fast.promptMessage,
                                        isConfirmation = true,
                                        ruleKey = callRule, voiceReply = true
                                    )
                                )
                                reply == "APPROVED"
                            }
                            if (approved) {
                                val (_, callMsg) = com.aslan.assistant.service.PhoneAndContactsManager.placeCall(
                                    appContext,
                                    fast.contact.phoneNumber
                                )
                                finishWithMessage(appContext, callMsg, onCompleted = onCompleted)
                            } else {
                                finishWithMessage(appContext, "Arama iptal edildi.", onCompleted = onCompleted)
                            }
                            return@launch
                        }
                        is FastRouteResult.AppPreOpenedContinueToLlm -> {
                            _recentSteps.value = listOf(
                                AgentStepRecord(0, "Hızlı ön işlem", "fast_pre", fast.openedAppMessage, true)
                            )
                            effectiveGoal = fast.remainingGoal
                            delay(160L)
                        }
                        FastRouteResult.DelegateToLlm -> if (contact != null) {
                            finishWithMessage(appContext, "Kişiyi veya işlemi doğrulayamadım. Arama veya gönderim yapılmadı.", onCompleted)
                            return@launch
                        }
                    }

                    // Zero-LLM Procedural Skill Replay (<1s for any previously learned or built-in workflow!)
                    val secNow = SettingsStore.securitySettings.value
                    val liveSvc = AslanAccessibilityService.getInstance()
                    if (secNow.allowScreenUiControl && liveSvc != null &&
                        secNow.screenControlPermissionLevel != ControlPermissionLevel.ASK_EVERY_STEP
                    ) {
                        val skillMatch = SkillMemoryEngine.matchSkill(effectiveGoal, startingPackage)
                        if (skillMatch != null) {
                            ServiceStateHolder.startSession(
                                context = appContext,
                                initialState = AssistantRunState.RUNNING,
                                detail = "Hızlı hafıza yürütülüyor: ${skillMatch.skill.sampleGoal}"
                            )
                            when (val replay = SkillMemoryEngine.replayMatchedSkill(appContext, liveSvc, skillMatch, effectiveGoal)) {
                                is SkillReplayOutcome.Completed -> {
                                    _recentSteps.value = listOf(
                                        AgentStepRecord(1, "Öğrenilen hızlı beceri", skillMatch.skill.intentTemplate, replay.summary, true)
                                    )
                                    finishWithMessage(appContext, replay.summary, onCompleted = onCompleted)
                                    return@launch
                                }
                                is SkillReplayOutcome.PartialHandoffToLlm -> {
                                    _recentSteps.value = listOf(
                                        AgentStepRecord(0, "Hızlı hafıza kısmi adım", skillMatch.skill.intentTemplate, replay.completedSummary, true)
                                    )
                                    effectiveGoal = replay.remainingGoal
                                }
                                SkillReplayOutcome.NotApplicable -> Unit
                            }
                        }
                    }
                }

                val boundService = AslanAccessibilityService.getInstance()
                ServiceStateHolder.startSession(
                    context = appContext,
                    initialState = AssistantRunState.RUNNING,
                    detail = "Komut işleniyor: $cleanGoal"
                )
                runLoop(appContext, boundService, effectiveGoal, providerOverride, startingPackage, onCompleted)
            } catch (_: CancellationException) {
                AppLogger.info("Agent", "Ajan döngüsü iptal edildi.")
            } catch (err: Throwable) {
                val msg = "Ajan beklenmeyen bir hatayla durdu: ${err.message ?: err::class.java.simpleName}"
                ErrorNotifier.reportError(tag = "Agent", userMessage = msg, throwable = err)
                onCompleted?.invoke(msg)
            }
        }
    }

    fun submitUserConfirmation(approved: Boolean) {
        val deferred = userResponseDeferred
        _pendingPrompt.value = null
        deferred?.complete(if (approved) "APPROVED" else "REJECTED")
    }

    fun submitUserAlwaysAllow() {
        val ruleKey = _pendingPrompt.value?.ruleKey
        if (!ruleKey.isNullOrBlank()) {
            SettingsStore.updateSecuritySettings { sec ->
                if (ruleKey in sec.alwaysAllowedRules) sec
                else sec.copy(alwaysAllowedRules = sec.alwaysAllowedRules + ruleKey)
            }
            AppLogger.info("Security", "Her zaman izin kuralı kaydedildi: $ruleKey")
        }
        submitUserConfirmation(approved = true)
    }

    fun submitUserReply(reply: String) {
        val deferred = userResponseDeferred
        _pendingPrompt.value = null
        deferred?.complete(reply.trim())
    }

    fun stop(context: Context? = null) {
        cancelInternal()
        if (context != null) {
            ServiceStateHolder.stopSession(context, announce = true)
        }
    }

    fun cancelInternal() {
        userResponseDeferred?.complete(null)
        userResponseDeferred = null
        _pendingPrompt.value = null
        activeJob?.cancel()
        activeJob = null
    }

    private suspend fun runTerminalGoal(
        context: Context, input: String, target: TerminalExecutionTarget, providerOverride: LlmProvider?
    ): String {
        val cfg = SettingsStore.terminalSettings.value
        if (!cfg.terminalEnabled || !cfg.allowAgentTerminalExecution)
            return "Terminal ajanı kapalı. Ayarlar → Terminal ve OpenCode bölümünden açabilirsiniz."
        if (target == TerminalExecutionTarget.UBUNTU && !com.aslan.assistant.service.UbuntuTerminal.installed(context))
            return "Ubuntu henüz kurulu değil. Terminal ekranında Ubuntu • Yerleşik seçeneğine dokunarak kurun."
        val body = CommandIntent.terminalBody(input)
        val direct = TerminalAgent.inspection(body, target) ?: CommandIntent.literalCommand(input) ?: TerminalAgent.explicitShell(body)
        val settings = SettingsStore.llmSettings.value.forJob(ModelJob.AGENT)
        return TerminalAgent.run(body, target, direct,
            provider = { providerOverride ?: LlmProviderFactory.createActiveProvider(settings) },
            timeoutSec = settings.stepTimeoutSec,
            ask = { question ->
                askUserAndWait(context, PendingUserPrompt(question, false))?.takeUnless { it == "REJECTED" }
            },
            execute = execute@{ cmd ->
                val confirmation = RiskGuard.checkTerminalConfirmationNeeded(cmd, SettingsStore.securitySettings.value)
                if (confirmation != null) {
                    val title = target.displayLabel + "\n" + com.aslan.assistant.service.commandPurpose(cmd)
                    val prompt = PendingUserPrompt(title + "\n" + confirmation.first, true, ruleKey = confirmation.second)
                    if (askUserAndWait(context, prompt) != "APPROVED") return@execute null
                }
                if (!SettingsStore.terminalSettings.value.allowAgentTerminalExecution) return@execute null
                ServiceStateHolder.updateRunState(AssistantRunState.RUNNING, "${target.displayLabel} • ${cmd.take(55)}", context)
                val result = AslanTerminalEngine.runCommand(context, cmd, target)
                _recentSteps.value = _recentSteps.value + AgentStepRecord(_recentSteps.value.size + 1,
                    com.aslan.assistant.service.commandPurpose(cmd), "run_terminal", result.report(cmd), result.success)
                result
            })
    }

    private suspend fun runLoop(
        context: Context,
        service: AslanAccessibilityService?,
        goal: String,
        providerOverride: LlmProvider?,
        startingPackage: String?,
        onCompleted: ((String) -> Unit)?
    ) {
        val llmSettings = SettingsStore.llmSettings.value
        val agentSettings = llmSettings.forJob(ModelJob.AGENT)
        val visionSettings = llmSettings.forJob(ModelJob.VISION)
        val provider = providerOverride ?: LlmProviderFactory.createActiveProvider(agentSettings)
        val visualProvider by lazy { providerOverride ?: LlmProviderFactory.createActiveProvider(visionSettings) }
        val initialSec = SettingsStore.securitySettings.value
        val termCfg = SettingsStore.terminalSettings.value
        val extraDirectives = buildString {
            append(
                "\nNATIVE INSTANT TOOLS (ALWAYS prefer these over clicking menus — 1 step, <20 ms):\n" +
                    "- schedule_routine (time:\"HH:MM\", routine_action:\"silent|vibrate|normal|mute_media|notify|task\", text, repeat_daily)\n" +
                    "- list_routines | delete_routine | save_place | add_location_rule | list_location_rules | delete_location_rule | current_location\n" +
                    "- set_ringer (\"silent|vibrate|normal|mute_media\") | media_control (\"play|pause|next|previous\") | hotspot_limit (\"start|stop|status|open_settings\", x:MB)\n" +
                    "- set_battery_alert (x:percent 1..100, direction:\"low\" when falling or \"high\" when rising, text:exact phrase to speak). Use for future battery-level speech. Do not claim success without this tool.\n" +
                    "- read_notifications | clear_notifications | read_sms | battery_status | flashlight (\"on|off\") | set_alarm (time) | set_timer (x:sec)\n" +
                    "- open_settings_panel (app:\"wifi|internet|bluetooth|location|display|sound|battery|hotspot|volume|nfc|apps\")\n" +
                    "- google_tool (text:\"gmail_read|gmail_send|gmail_open|drive_list|drive_open|youtube_summary|youtube_search|photos_open\", query, message)\n" +
                    "- update_setting (text:\"silence_sec|allow_cross_app|return_to_previous_app|allow_screenshot|auto_read_notifications|auto_web_research\", query)\n" +
                    "- web_search (query)\n"
            )
            if (termCfg.terminalEnabled && termCfg.allowAgentTerminalExecution) {
                append("Selected terminal: ${termCfg.selectedTarget.displayLabel}. Use this unless the user names another. Omit direction for selected terminal.\n")
                append("- run_terminal (text:\"<linux/shell cmd>\", direction:\"shell|termux|ubuntu\" optional) — runs built-in Linux shell (ls, cat, fetch <url>, download <url> <file>, sysinfo) or Termux/Ubuntu!\n")
            }
            append(
                "- batch (steps: up to 6 deterministic UI actions in ONE turn!) + optional \"finish_message\":\"<Turkish summary>\" to finish IMMEDIATELY after the batch/action succeeds without wasting an extra turn!\n" +
                    "- type supports \"submit\":true to type AND press Enter/Search in ONE action!\n"
            )
            if (!initialSec.allowScreenUiControl) {
                append("\nSCREEN UI CONTROL DISABLED BY USER: Do NOT output click/type/scroll/swipe/tap_xy! Use ONLY native tools, run_terminal, web_search, or finish.")
            } else if (service == null) {
                append("\nNOTE: Accessibility is OFF; use native tools / run_terminal / web_search, or tell user via finish to enable Accessibility.")
            }
            if (!llmSettings.allowCrossAppNavigation) {
                append("\nAPP STAY MODE: Do NOT call open_app or home.")
            }
            append(
                "\nSPEED RULES:\n" +
                    "1. Shortest path: native tool / run_terminal > Settings panel > batch (2-6 steps) + finish_message > single tap.\n" +
                    "2. Use `rid=...`, `[hint:...]`, and `APP_MEMORY` clues to spot icons and inputs accurately on turn 1.\n" +
                    "3. Whenever a single action or batch completes the goal deterministically, include `\"finish_message\":\"<short Turkish summary>\"` to finish in 1 turn!"
            )
        }
        val baseInstructions = DefaultSystemPrompt.buildEffectivePrompt(
            basePrompt = llmSettings.systemPrompt,
            screenLanguage = llmSettings.screenLanguage,
            speechLanguage = llmSettings.speechLanguage
        )
        val approvalRule = DefaultSystemPrompt.VERBATIM_PROMPT.lineSequence()
            .firstOrNull { it.startsWith("7. Before any irreversible") }
        fun instructions(policy: SecuritySettings): String {
            val base = if (policy.effectiveScreenFullAutonomous && approvalRule != null)
                baseInstructions.replace(approvalRule, "7. Return the requested concrete screen action directly. The app handles approvals.")
            else baseInstructions
            val policyPrompt = if (policy.effectiveScreenFullAutonomous)
                base.replace("10. If the screen is blocked or unreadable (secure window, system dialog), say so with ask_user.",
                    "10. Use open_app or native tools without screen data. If reading is essential and unavailable, finish with a short explanation.")
            else base
            return policyPrompt + extraDirectives + "\nNever ask for permission to read or navigate an available screen. Ask only for missing input. If Android access is unavailable, finish with instructions. After an approval return the concrete action, never another approval request."
        }

        service?.resetStuckTracking()
        val maxSteps = llmSettings.maxSteps.coerceIn(1, 50)
        val history = ArrayList<AgentStepRecord>()
        val recordedForLearning = ArrayList<RecordedExecutionStep>()
        val evidence = ActionEvidence()
        var retriedWithoutAction = false
        var previousSnapshot: ScreenSnapshot? = null
        var cachedNextSnapshot: ScreenSnapshot? = null
        var lastActionSig: String? = null
        var lastScreenHash: String? = null
        var repeatCount = 0
        var confirmedActionSig: String? = null
        val sessionConfirmedCategories = HashSet<String>()
        var userGuidanceNote: String? = null
        var pendingApprovalScreen: Pair<String?, String>? = null
        var approvalRetries = 0
        val allowedSensitivePackages = HashSet<String>()

        AppLogger.info("Agent", "Görev başladı (${provider.providerName}).")

        for (step in 1..maxSteps) {
            waitWhilePaused()
            if (!ServiceStateHolder.runState.value.isActiveSession) return

            val secSettings = SettingsStore.securitySettings.value
            val canTouchScreen = service != null && secSettings.allowScreenUiControl

            // Reuse afterSnapshot from previous action to eliminate duplicate tree traversals!
            val snapshot: ScreenSnapshot = if (canTouchScreen) {
                cachedNextSnapshot?.also { cachedNextSnapshot = null }
                    ?: service.captureScreen(includeSelfApp = false)
            } else {
                ScreenSnapshot(
                    capturedAtMs = System.currentTimeMillis(),
                    packageName = if (!secSettings.allowScreenUiControl) "ui_control_disabled" else "accessibility_off",
                    status = ScreenReadStatus.SERVICE_DISCONNECTED,
                    nodes = emptyList(),
                    compactText = if (!secSettings.allowScreenUiControl) {
                        "(Ekran dokunma kontrolü ayarlardan kapatıldı — yerel araçlar ve terminal kullanılabilir)"
                    } else {
                        "(Erişilebilirlik kapalı — yalnızca yerel/sistem/terminal araçları kullanılabilir)"
                    },
                    screenHash = "no_a11y",
                    hasPasswordFields = false
                )
            }

            // Sensitive app guard (banking, password managers) — skipped in Full Authority Mode
            if (canTouchScreen && RiskGuard.isSensitiveApp(snapshot.packageName, secSettings) &&
                snapshot.packageName !in allowedSensitivePackages
            ) {
                val promptMsg = "Hassas uygulama algılandı (${snapshot.packageName}). Güvenliğiniz için duraklatıldı. Devam etmemi onaylıyor musunuz?"
                val reply = askUserAndWait(
                    context = context,
                    prompt = PendingUserPrompt(
                        message = promptMsg,
                        isConfirmation = true,
                        isSensitiveAppPause = true,
                        ruleKey = "app:${snapshot.packageName}"
                    )
                )
                if (reply == "APPROVED") {
                    allowedSensitivePackages.add(snapshot.packageName)
                    AppLogger.info("Security", "Kullanıcı hassas uygulamada devam onayı verdi: ${snapshot.packageName}")
                    userGuidanceNote = "App access approved. Inspect the current screen and continue the goal."
                    continue
                } else {
                    finishWithMessage(context, "Hassas uygulama koruması nedeniyle işlem durduruldu.", onCompleted = onCompleted)
                    return
                }
            }

            // Build token-efficient delta screen text + mask PII
            val rawScreen = CompactScreenFormatter.formatDeltaOrFull(previousSnapshot, snapshot)
            val safeScreen = SensitiveDataMasker.mask(rawScreen, enabled = secSettings.maskSensitiveData)

            val recentSix = history.takeLast(6)
            val recentBlock = if (recentSix.isEmpty()) {
                "(none)"
            } else {
                recentSix.joinToString("\n") {
                    "#${it.stepNumber} ${it.actionSummary} -> ${it.resultSummary} (changed=${it.screenChanged})"
                }
            }

            val appMemHint = SkillMemoryEngine.buildAppMemoryHint(snapshot.packageName)
            val warningBlock = buildString {
                if (appMemHint != null) append("\nAPP_MEMORY: $appMemHint")
                snapshot.warningMessage?.let { append("\nSCREEN_WARNING: $it") }
                if (snapshot.status == ScreenReadStatus.BLOCKED_OR_SECURE) {
                    append("\nNo screen nodes. This does not establish FLAG_SECURE. Use open_app for launch requests.")
                }
                if (userGuidanceNote != null) {
                    append("\nTOOL_OR_USER_NOTE: $userGuidanceNote")
                    userGuidanceNote = null
                }
            }

            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm (EEE)", Locale("tr", "TR")).format(Date())
            val userPrompt = buildString {
                append("NOW: ").append(nowStr).append('\n')
                append("USER_GOAL: ").append(SensitiveDataMasker.mask(goal, secSettings.maskSensitiveData)).append('\n')
                append("APP: ").append(snapshot.packageName).append('\n')
                append("SCREEN:\n").append(safeScreen).append('\n')
                append("RECENT_STEPS:\n").append(recentBlock)
                append(warningBlock)
            }

            // Optional RAM-only screenshot (never written to storage, zeroed right after request!)
            val screenshotBytes = if (canTouchScreen && SettingsStore.allowScreenshot.value &&
                !snapshot.hasPasswordFields && snapshot.status != ScreenReadStatus.BLOCKED_OR_SECURE) {
                val shot = service.performAction(AccessibilityAction.TakeScreenshot(enabledByUser = true))
                if (shot.success) shot.screenshotJpegBytes else null
            } else null

            ServiceStateHolder.updateRunState(
                AssistantRunState.RUNNING,
                "Adım $step/$maxSteps: planlanıyor...",
                context
            )

            val decisionResult = try {
                requestValidDecision(
                    provider = if (screenshotBytes != null) visualProvider else provider,
                    systemPrompt = instructions(secSettings),
                    userPrompt = userPrompt,
                    temperature = llmSettings.temperature,
                    timeoutSec = llmSettings.stepTimeoutSec.coerceIn(15, 90),
                    screenshotBytes = screenshotBytes
                )
            } finally {
                screenshotBytes?.fill(0)
            }

            if (decisionResult.decision == null) {
                val errMsg = decisionResult.errorMessage
                    ?: "Model geçerli bir eylem döndüremedi. İşlem durduruldu."
                ErrorNotifier.reportError(tag = "Agent", userMessage = errMsg)
                com.aslan.assistant.service.AssistantForegroundService.postResultFeedback(
                    context = context,
                    title = "Aslan AI — İşlem Durdu",
                    message = errMsg
                )
                ServiceStateHolder.stopSession(context, announce = false)
                onCompleted?.invoke(errMsg)
                return
            }
            val decision = decisionResult.decision

            AppLogger.info("Agent", "Adım $step karar: ${decision.action} (${decision.thought})")

            // Handle finish — and automatically LEARN this workflow for zero-LLM replay next time!
            if (decision.action == "finish") {
                val needsAction = CommandIntent.isAction(goal) || Regex("""(?i)\b(aç|ac|gir|çık|çıkış yap|git|yaz|gönder|bas|dokun|tıkla|kapat|başlat|ara|kaydır|dön|sil|açar mısın|yazar mısın)\b""").containsMatchIn(goal)
                if (needsAction && evidence.last == null && !retriedWithoutAction && step < maxSteps) {
                    retriedWithoutAction = true
                    userGuidanceNote = "No action ran. Return a concrete action for the goal. Do not claim success."
                    continue
                }
                val msg = evidence.last ?: if (needsAction || Regex("""\b(yaptim|actim|yazdim|gonderdim|tamamlandi|acildi|yazildi|gonderildi|tamamladim|girdim|ciktim)\b""")
                    .containsMatchIn(com.aslan.assistant.service.AppMatchEngine.normalize(decision.message.orEmpty()))) "İstenen işlem uygulanmadı."
                    else decision.message?.takeIf { it.isNotBlank() } ?: "Sonuç doğrulanamadı."
                if (evidence.canLearn && recordedForLearning.isNotEmpty() && providerOverride == null) {
                    SkillMemoryEngine.learnFromCompletedRun(goal, recordedForLearning)
                }
                maybeReturnToStartingApp(context, llmSettings, startingPackage, snapshot.packageName)
                finishWithMessage(context, msg, onCompleted = onCompleted)
                return
            }

            // ==================== NATIVE INSTANT TOOLS (ZERO SCREEN CLICKS!) ====================
            val nativeToolOutcome = tryExecuteNativeTool(
                context = context,
                decision = decision,
                goal = goal,
                secSettings = secSettings,
                sessionConfirmedCategories = sessionConfirmedCategories
            )
            if (nativeToolOutcome != null) {
                evidence.native(nativeToolOutcome.summary)
                if (nativeToolOutcome.abortedByUser) {
                    finishWithMessage(context, nativeToolOutcome.summary, onCompleted = onCompleted)
                    return
                }
                history.add(
                    AgentStepRecord(
                        stepNumber = step,
                        thought = decision.thought.ifBlank { decision.action },
                        actionSummary = decision.action,
                        resultSummary = nativeToolOutcome.summary,
                        screenChanged = nativeToolOutcome.success
                    )
                )
                _recentSteps.value = history.toList()
                val singleTurnFinish = decision.finishMessage?.takeIf { it.isNotBlank() && nativeToolOutcome.success }
                if (nativeToolOutcome.finishImmediately || singleTurnFinish != null) {
                    finishWithMessage(context, nativeToolOutcome.summary, onCompleted = onCompleted)
                    return
                }
                userGuidanceNote = "Native tool '${decision.action}' result (ok=${nativeToolOutcome.success}): ${nativeToolOutcome.summary}. If USER_GOAL is now complete, call finish with a concise Turkish summary."
                continue
            }

            if (decision.action != "ask_user") approvalRetries = 0
            if (decision.action == "ask_user") {
                val rawMsg = decision.message?.takeIf { it.isNotBlank() }
                    ?: "Devam etmek için yardımınız gerekiyor."
                val isConfirm = RiskGuard.isApprovalQuestion(rawMsg)
                if (secSettings.effectiveScreenFullAutonomous &&
                    RiskGuard.isScreenHelp(rawMsg)) {
                    if (snapshot.status == ScreenReadStatus.BLOCKED_OR_SECURE &&
                        snapshot.packageName != context.packageName && approvalRetries == 0) {
                        approvalRetries++
                        delay(300)
                        cachedNextSnapshot = null
                        userGuidanceNote = "Screen refreshed. Use a native action if possible, otherwise finish."
                        continue
                    }
                    finishWithMessage(context, "Ekran içeriği alınamadığı için bu adım tamamlanamadı.", onCompleted)
                    return
                }
                val cleanMsg = rawMsg.trim().replaceFirst(Regex("(?i)^confirm\\s*:"), "").trim()
                val screen = snapshot.packageName to snapshot.screenHash.toString()
                if (!isConfirm || screen != pendingApprovalScreen) approvalRetries = 0
                pendingApprovalScreen = screen
                if (isConfirm && ++approvalRetries > 2) {
                    finishWithMessage(context, "Model işlem göndermek yerine onayı tekrarladı. Bu adım uygulanmadı.", onCompleted = onCompleted)
                    return
                }
                val ruleKey = if (isConfirm) RiskGuard.buildRuleKey(snapshot.packageName, "confirm", cleanMsg) else null

                val routineAction = rawMsg.trim().startsWith("CONFIRM:", true) &&
                    secSettings.screenControlPermissionLevel == ControlPermissionLevel.CRITICAL_ONLY &&
                    !RiskGuard.isCriticalScreenAction(cleanMsg)
                if (isConfirm && (secSettings.effectiveScreenFullAutonomous || routineAction ||
                        (ruleKey != null && (ruleKey in secSettings.alwaysAllowedRules || ruleKey in sessionConfirmedCategories)))
                ) {
                    AppLogger.info("Security", "Onay otomatik geçildi (Tam Yetki / önceden onaylı): $cleanMsg")
                    userGuidanceNote = "User ALREADY CONFIRMED: $cleanMsg. Execute immediately without asking again."
                    continue
                }

                val reply = askUserAndWait(
                    context = context,
                    prompt = PendingUserPrompt(cleanMsg, isConfirmation = isConfirm, ruleKey = ruleKey)
                )
                if (reply == null || reply == "REJECTED") {
                    finishWithMessage(context, "İşlem kullanıcı tarafından iptal edildi.", onCompleted = onCompleted)
                    return
                }
                if (isConfirm && reply == "APPROVED" && ruleKey != null) {
                    sessionConfirmedCategories.add(ruleKey)
                }
                userGuidanceNote = if (isConfirm && reply == "APPROVED") {
                    "User explicitly CONFIRMED: $cleanMsg. Proceed with that action now and do not ask again for this category."
                } else {
                    "User replied: $reply"
                }
                continue
            }

            // Remaining actions require BOTH allowScreenUiControl AND Accessibility Service
            if (!secSettings.allowScreenUiControl) {
                val msg = "Ekran/telefon dokunma kontrolü Ayarlar > Güvenlik bölümünden kapatılmış. Açmak için 'Modelin Ekran Kontrolü' anahtarını etkinleştirin."
                finishWithMessage(context, msg, onCompleted = onCompleted)
                return
            }
            if (service == null) {
                val msg = "Bu işlem ekrana dokunma gerektiriyor ancak Erişilebilirlik servisi kapalı. Lütfen Ayarlar → Arama ve SMS bölümünden Erişilebilirlik servisini açın."
                ErrorNotifier.reportError("Agent", msg)
                finishWithMessage(context, msg, onCompleted = onCompleted)
                return
            }

            // Ultra-fast multi-action batch execution (up to 6 sequential UI actions in ONE LLM turn!)
            if (decision.action == "batch" && decision.steps.isNotEmpty()) {
                val batchResults = ArrayList<String>()
                var anyChanged = false
                var allSucceeded = true
                var currentSnap = snapshot
                var abortedForUserHelp = false

                for ((idx, sub) in decision.steps.withIndex()) {
                    waitWhilePaused()
                    if (!ServiceStateHolder.runState.value.isActiveSession) return

                    if (!llmSettings.allowCrossAppNavigation && sub.action in setOf("open_app", "home")) {
                        userGuidanceNote = "Cross-app navigation is DISABLED by user settings; batch stopped before '${sub.action}'."
                        allSucceeded = false
                        break
                    }

                    if (sub.action == "open_settings_panel") {
                        if (!secSettings.effectiveScreenFullAutonomous &&
                            secSettings.screenControlPermissionLevel == ControlPermissionLevel.ASK_EVERY_STEP &&
                            askUserAndWait(context, PendingUserPrompt("Android ayarları açılsın mı?", true)) != "APPROVED"
                        ) {
                            finishWithMessage(context, "Ayarları açma işlemi iptal edildi.", onCompleted = onCompleted)
                            return
                        }
                        val (opened, pMsg) = FastCommandRouter.openSettingsPanel(context, sub.app ?: sub.text ?: "settings")
                        evidence.screen(sub.action, opened, false, pMsg)
                        if (!opened) { allSucceeded = false; break }
                        recordedForLearning.add(RecordedExecutionStep(sub, currentSnap, null, true))
                        delay(260L)
                        currentSnap = service.captureScreen(includeSelfApp = false)
                        anyChanged = true
                        batchResults.add("open_settings_panel=$pMsg")
                        continue
                    }

                    val subConfirm = RiskGuard.checkConfirmationNeeded(
                        decision = sub,
                        snapshot = currentSnap,
                        settings = secSettings,
                        alreadyConfirmedSignature = confirmedActionSig,
                        sessionConfirmedCategories = sessionConfirmedCategories
                    )
                    if (subConfirm != null) {
                        val (confirmPrompt, ruleKey) = subConfirm
                        val reply = askUserAndWait(
                            context = context,
                            prompt = PendingUserPrompt(confirmPrompt, isConfirmation = true, ruleKey = ruleKey)
                        )
                        if (reply != "APPROVED") {
                            finishWithMessage(context, "Riskli işlem onaylanmadığı için durduruldu.", onCompleted = onCompleted)
                            return
                        }
                        confirmedActionSig = "${sub.action}:${sub.nodeId}:${sub.text.orEmpty().take(30)}"
                        if (secSettings.screenControlPermissionLevel != ControlPermissionLevel.ASK_EVERY_STEP)
                            sessionConfirmedCategories.add(ruleKey)
                    }

                    val mapped = mapDecisionToAction(sub) ?: run { allSucceeded = false; break }
                    val targetNode = sub.nodeId?.let { id -> currentSnap.nodes.firstOrNull { it.id == id } }
                    val postDelay = if (sub.action == "open_app") 320L else 80L
                    ServiceStateHolder.updateRunState(
                        AssistantRunState.RUNNING,
                        "Hızlı adım $step.${idx + 1}: ${sub.thought.ifBlank { sub.action }}",
                        context
                    )
                    val res = service.performAction(mapped, includeSelfApp = false, postActionDelayMs = postDelay)
                    evidence.screen(sub.action, res.success, res.screenChanged, res.message)
                    recordedForLearning.add(RecordedExecutionStep(sub, currentSnap, targetNode, res.success))
                    if (res.screenChanged) anyChanged = true
                    res.afterSnapshot?.let { currentSnap = it }
                    batchResults.add("${mapped.signatureKey()}=${if (res.success) "OK" else res.message}")

                    if (res.requiresUserHelp) {
                        if (secSettings.effectiveScreenFullAutonomous) {
                            finishWithMessage(context, res.message, onCompleted)
                            return
                        }
                        val helpMsg = res.message + " Bu adımı elle tamamladıktan sonra İzin Ver'e dokunun."
                        val reply = askUserAndWait(context, PendingUserPrompt(helpMsg, isConfirmation = true))
                        if (reply != "APPROVED") {
                            finishWithMessage(context, "Kullanıcı yardımı iptal edildi, asistan durduruldu.", onCompleted = onCompleted)
                            return
                        }
                        userGuidanceNote = "User manually handled protected step inside batch. Re-read screen."
                        abortedForUserHelp = true
                        allSucceeded = false
                        break
                    }
                    if (!res.success) {
                        allSucceeded = false
                        break
                    }
                }

                previousSnapshot = snapshot
                cachedNextSnapshot = if (!abortedForUserHelp) currentSnap else null
                history.add(
                    AgentStepRecord(
                        stepNumber = step,
                        thought = decision.thought.ifBlank { "Toplu hızlı adım" },
                        actionSummary = "batch(${decision.steps.size})",
                        resultSummary = batchResults.joinToString("; "),
                        screenChanged = anyChanged
                    )
                )
                _recentSteps.value = history.toList()
                // Single-turn completion: skip wasted trailing LLM call if batch succeeded with finish_message!
                val batchDoneMsg = decision.finishMessage?.takeIf { it.isNotBlank() && allSucceeded && !abortedForUserHelp }
                if (batchDoneMsg != null) {
                    if (evidence.canLearn && recordedForLearning.isNotEmpty() && providerOverride == null) {
                        SkillMemoryEngine.learnFromCompletedRun(goal, recordedForLearning)
                    }
                    maybeReturnToStartingApp(context, llmSettings, startingPackage, currentSnap.packageName)
                    finishWithMessage(context, evidence.last ?: "Sonuç doğrulanamadı.", onCompleted = onCompleted)
                    return
                }
                if (!abortedForUserHelp) {
                    repeatCount = 0
                }
                continue
            }

            // Cross-app navigation guard when user chose to stay inside the current app
            if (!llmSettings.allowCrossAppNavigation &&
                decision.action in setOf("open_app", "home")
            ) {
                userGuidanceNote = "Cross-app navigation is DISABLED by user settings. Do not leave '${snapshot.packageName}'. Finish or explain via ask_user."
                continue
            }

            // RiskGuard check before executing sensitive actions (skipped if Full Authority or already approved)
            val confirmCheck = RiskGuard.checkConfirmationNeeded(
                decision = decision,
                snapshot = snapshot,
                settings = secSettings,
                alreadyConfirmedSignature = confirmedActionSig,
                sessionConfirmedCategories = sessionConfirmedCategories
            )
            if (confirmCheck != null) {
                val (confirmPrompt, ruleKey) = confirmCheck
                val reply = askUserAndWait(
                    context = context,
                    prompt = PendingUserPrompt(confirmPrompt, isConfirmation = true, ruleKey = ruleKey)
                )
                if (reply != "APPROVED") {
                    finishWithMessage(context, "Riskli işlem onaylanmadığı için durduruldu.", onCompleted = onCompleted)
                    return
                }
                confirmedActionSig = "${decision.action}:${decision.nodeId}:${decision.text.orEmpty().take(30)}"
                if (secSettings.screenControlPermissionLevel != ControlPermissionLevel.ASK_EVERY_STEP)
                    sessionConfirmedCategories.add(ruleKey)
            }

            val mappedAction = mapDecisionToAction(decision)
            if (mappedAction == null) {
                userGuidanceNote = "Previous action '${decision.action}' missed required parameters; provide valid parameters."
                continue
            }

            // Fast repeat detection: inject pivot hint at 2x, pause at 3x
            val sig = mappedAction.signatureKey()
            if (sig == lastActionSig && snapshot.screenHash == lastScreenHash) {
                repeatCount++
            } else {
                repeatCount = 1
                lastActionSig = sig
                lastScreenHash = snapshot.screenHash
            }
            if (repeatCount == 2) {
                userGuidanceNote = "WARNING: '$sig' already ran on this identical screen without changing it. Try a DIFFERENT node, button, Settings panel, back, or finish!"
            }
            if (repeatCount >= 3) {
                if (secSettings.screenControlPermissionLevel != ControlPermissionLevel.ASK_EVERY_STEP || secSettings.effectiveScreenFullAutonomous) {
                    if (repeatCount > 3) {
                        finishWithMessage(context, "Aynı işlem ekranı değiştirmediği için görev durduruldu.", onCompleted = onCompleted)
                        return
                    }
                    userGuidanceNote = "Previous action '$sig' stuck 3 times on same screen. Choose a different action or finish."
                    continue
                }
                val stuckMsg = "Aynı eylem ($sig) aynı ekranda 3 kez sonuç vermedi. Farklı yol denememi ister misiniz?"
                AppLogger.warn("Agent", stuckMsg)
                val reply = askUserAndWait(
                    context = context,
                    prompt = PendingUserPrompt(stuckMsg, isConfirmation = true)
                )
                if (reply != "APPROVED") {
                    finishWithMessage(context, "Takılma nedeniyle işlem durduruldu.", onCompleted = onCompleted)
                    return
                }
                repeatCount = 0
                userGuidanceNote = "Previous action '$sig' repeated 3 times with no screen change. You MUST try a different approach (scroll, back, or another node)."
                continue
            }

            narrateStep(step, decision)
            ServiceStateHolder.updateRunState(
                AssistantRunState.RUNNING,
                "Adım $step/$maxSteps: ${decision.thought.ifBlank { decision.action }}",
                context
            )

            val targetNode = decision.nodeId?.let { id -> snapshot.nodes.firstOrNull { it.id == id } }
            val execResult = service.performAction(mappedAction, includeSelfApp = false)
            evidence.screen(decision.action, execResult.success, execResult.screenChanged, execResult.message)
            recordedForLearning.add(RecordedExecutionStep(decision, snapshot, targetNode, execResult.success))
            previousSnapshot = snapshot
            cachedNextSnapshot = execResult.afterSnapshot

            val rec = AgentStepRecord(
                stepNumber = step,
                thought = decision.thought,
                actionSummary = sig,
                resultSummary = execResult.message,
                screenChanged = execResult.screenChanged
            )
            history.add(rec)
            _recentSteps.value = history.toList()

            if (execResult.requiresUserHelp) {
                if (secSettings.effectiveScreenFullAutonomous) {
                    finishWithMessage(context, execResult.message, onCompleted)
                    return
                }
                cachedNextSnapshot = null
                val helpMsg = execResult.message + " Bu adımı elle tamamladıktan sonra İzin Ver'e dokunun."
                val reply = askUserAndWait(
                    context = context,
                    prompt = PendingUserPrompt(helpMsg, isConfirmation = true)
                )
                if (reply != "APPROVED") {
                    finishWithMessage(context, "Kullanıcı yardımı iptal edildi, asistan durduruldu.", onCompleted = onCompleted)
                    return
                }
                userGuidanceNote = "User manually handled the protected/secure step. Re-read screen and continue."
            } else if (execResult.success && !decision.finishMessage.isNullOrBlank()) {
                if (evidence.canLearn && recordedForLearning.isNotEmpty() && providerOverride == null) {
                    SkillMemoryEngine.learnFromCompletedRun(goal, recordedForLearning)
                }
                maybeReturnToStartingApp(context, llmSettings, startingPackage, execResult.afterSnapshot?.packageName)
                finishWithMessage(context, evidence.last ?: "Sonuç doğrulanamadı.", onCompleted = onCompleted)
                return
            }
        }

        finishWithMessage(context, "Maksimum adım sınırına ($maxSteps) ulaşıldı; görev durduruldu.", onCompleted = onCompleted)
    }

    private data class NativeToolOutcome(
        val success: Boolean,
        val summary: String,
        val finishImmediately: Boolean = false,
        val abortedByUser: Boolean = false
    )

    private suspend fun tryExecuteNativeTool(
        context: Context,
        decision: AgentDecision,
        goal: String,
        secSettings: SecuritySettings,
        sessionConfirmedCategories: MutableSet<String>
    ): NativeToolOutcome? {
        val everyStep = !secSettings.effectiveScreenFullAutonomous &&
            secSettings.screenControlPermissionLevel == ControlPermissionLevel.ASK_EVERY_STEP
        val critical = !secSettings.effectiveScreenFullAutonomous && decision.action in
            setOf("delete_routine", "delete_location_rule")
        val nativeActions = setOf(
            "schedule_routine", "list_routines", "delete_routine", "save_place", "add_location_rule",
            "list_location_rules", "delete_location_rule", "current_location", "open_settings_panel",
            "google_tool", "update_setting", "web_search", "record_audio", "vision", "notification",
            "flashlight", "volume", "alarm", "timer"
        )
        val googleSend = decision.action == "google_tool" && decision.text?.startsWith("gmail_send", true) == true
        if ((everyStep && decision.action in nativeActions && !googleSend) || critical) {
            val note = when (decision.action) {
                "delete_routine" -> "Zamanlanmış görev silinsin mi?"
                "delete_location_rule" -> "Konum kuralı silinsin mi?"
                else -> "Bu adım uygulansın mı?\n" + decision.thought.ifBlank { decision.action }
            }
            if (askUserAndWait(context, PendingUserPrompt(note, true)) != "APPROVED") {
                return NativeToolOutcome(false, "İşlem iptal edildi.", abortedByUser = true)
            }
        }
        return when (decision.action) {
            "set_battery_alert" -> {
                val n = decision.x
                val dir = decision.direction
                val phrase = decision.text?.trim()?.takeIf { it.isNotEmpty() }
                if (!com.aslan.assistant.service.BatteryAlerts.looksLikeRequest(goal) || n == null || n !in 1..100 ||
                    dir !in setOf("low","high") || (phrase?.length ?: 0) > 200)
                    return NativeToolOutcome(false,"Yüzdeyi ve cümleyi belirtin. Örnek • Pilim yüzde 20’ye düşünce şarja tak de.",finishImmediately=true)
                val low = dir == "low"
                val proposal = com.aslan.assistant.service.BatteryAlerts.Request(low,n,phrase)
                val label = if (low) "düşünce" else "yükselince"
                if (!secSettings.effectiveScreenFullAutonomous && askUserAndWait(context,PendingUserPrompt(
                    "Pil %$n seviyesine $label uyarı kaydedeyim mi? ${phrase.orEmpty()}", true, voiceReply=true)) != "APPROVED")
                    return NativeToolOutcome(false,"Pil ayarı değişmedi.",abortedByUser=true)
                return NativeToolOutcome(true,com.aslan.assistant.service.BatteryAlerts.save(context,proposal),finishImmediately=true)
            }
            "run_terminal" -> {
                val termCfg = SettingsStore.terminalSettings.value
                if (!termCfg.terminalEnabled || !termCfg.allowAgentTerminalExecution) {
                    return NativeToolOutcome(
                        false,
                        "Modelin terminal kullanımı Ayarlar → Terminal ve OpenCode bölümünden kapatılmış.", finishImmediately = true
                    )
                }
                val cmd = (decision.text ?: decision.query ?: "").trim()
                if (!TerminalAgent.validModelCommand(cmd)) {
                    return NativeToolOutcome(false, "Geçerli bir terminal komutu alınamadı.",finishImmediately=true)
                }
                val dirHint = decision.direction?.trim()?.lowercase().orEmpty()
                val target = when {
                    dirHint.contains("ubuntu") && !dirHint.contains("termux") -> com.aslan.assistant.service.TerminalExecutionTarget.UBUNTU
                    dirHint.contains("ubuntu") -> com.aslan.assistant.service.TerminalExecutionTarget.TERMUX_UBUNTU
                    dirHint.contains("termux") -> com.aslan.assistant.service.TerminalExecutionTarget.TERMUX
                    dirHint == "shell" -> TerminalExecutionTarget.EMBEDDED_SHELL
                    termCfg.preferTermuxWhenAvailable && com.aslan.assistant.service.AslanTerminalEngine.envStatus.value.termuxRunPermissionGranted ->
                        if (termCfg.preferUbuntuProotInTermux) com.aslan.assistant.service.TerminalExecutionTarget.TERMUX_UBUNTU
                        else com.aslan.assistant.service.TerminalExecutionTarget.TERMUX
                    else -> termCfg.selectedTarget
                }
                val confirm = RiskGuard.checkTerminalConfirmationNeeded(cmd, secSettings, sessionConfirmedCategories)
                if (confirm != null) {
                    val (promptMsg, ruleKey) = confirm
                    val reply = askUserAndWait(context, PendingUserPrompt(target.displayLabel + "\n" + com.aslan.assistant.service.commandPurpose(cmd) + "\n" + promptMsg, isConfirmation = true, ruleKey = ruleKey))
                    if (reply != "APPROVED") {
                        return NativeToolOutcome(false, "Terminal komutu kullanıcı tarafından iptal edildi.", abortedByUser = true)
                    }
                    sessionConfirmedCategories.add(ruleKey)
                }
                ServiceStateHolder.updateRunState(AssistantRunState.RUNNING, "Terminal: ${cmd.take(45)}", context)
                val res = com.aslan.assistant.service.AslanTerminalEngine.runCommand(context, cmd, target = target)
                NativeToolOutcome(res.success, decision.thought.take(180) + "\n" + res.report(cmd), finishImmediately = !res.success)
            }
            "clear_notifications" -> {
                val (ok, msg) = AslanNotificationListenerService.clearAllNotifications()
                NativeToolOutcome(ok, msg, finishImmediately = false)
            }
            "read_notifications" -> {
                val msg = if (!AslanNotificationListenerService.isPermissionGranted(context)) {
                    "Bildirim erişimi kapalı. Ayarlar → Arama ve SMS bölümünden açabilirsiniz."
                } else {
                    AslanNotificationListenerService.summarizeRecentForSpeech(6)
                }
                NativeToolOutcome(true, msg)
            }
            "read_sms" -> {
                val (ok, msg) = SmsReader.readRecentInboxSummary(context, 6)
                NativeToolOutcome(ok, msg)
            }
            "battery_status" -> {
                val msg = BatteryHealthAnalyzer.inspect(context).toSpokenReport()
                NativeToolOutcome(true, msg)
            }
            "current_location" -> {
                val (ok, msg) = LocationAndRulesEngine.describeCurrentLocation(context)
                NativeToolOutcome(ok, msg)
            }
            "web_search" -> {
                val q = (decision.query ?: decision.text ?: goal).trim()
                ServiceStateHolder.updateRunState(AssistantRunState.RUNNING, "Web'de araştırılıyor: $q", context)
                val bundle = WebResearchEngine.searchAndGather(q, deepFetchPages = true)
                NativeToolOutcome(true, bundle.toPromptContext(maxChars = 2400))
            }
            "schedule_routine" -> {
                val rawTime = (decision.time ?: decision.text ?: "").trim()
                val parts = rawTime.split(':', '.')
                val h = parts.getOrNull(0)?.filter(Char::isDigit)?.toIntOrNull()
                val m = parts.getOrNull(1)?.filter(Char::isDigit)?.toIntOrNull() ?: 0
                if (h == null || h !in 0..23 || m !in 0..59) {
                    NativeToolOutcome(false, "Geçersiz saat biçimi ('$rawTime'). SS:DD kullanın (örn. 22:00).")
                } else {
                    val actType = parseRoutineActionKey(decision.routineAction ?: decision.text ?: "")
                    val payload = (decision.message ?: decision.text ?: actType.displayLabel).trim()
                    AutomationRoutineManager.addRoutine(
                        context = context,
                        title = payload.take(36),
                        hour = h,
                        minute = m,
                        actionType = actType,
                        payload = payload,
                        repeatDaily = decision.repeatDaily
                    )
                    val rep = if (decision.repeatDaily) " (her gün)" else ""
                    NativeToolOutcome(
                        true,
                        "Saat %02d:%02d%s için zamanlanmış kural kuruldu (%s): %s".format(h, m, rep, actType.displayLabel, payload)
                    )
                }
            }
            "list_routines" -> {
                val list = AutomationRoutineManager.routines.value
                val msg = if (list.isEmpty()) "Kayıtlı zamanlanmış kural yok."
                else list.joinToString("; ") { "%02d:%02d %s (%s)".format(it.hour, it.minute, it.title, it.actionType.displayLabel) }
                NativeToolOutcome(true, msg)
            }
            "delete_routine" -> {
                val q = (decision.text ?: decision.query ?: "all").trim().lowercase()
                val list = AutomationRoutineManager.routines.value
                val toDelete = if (q == "all" || q == "tümü" || q == "hepsi" || q.isBlank()) list
                else list.filter { it.title.lowercase().contains(q) || "%02d:%02d".format(it.hour, it.minute).contains(q) }
                toDelete.forEach { AutomationRoutineManager.deleteRoutine(context, it.id) }
                NativeToolOutcome(true, "${toDelete.size} zamanlanmış kural silindi.")
            }
            "save_place" -> {
                val name = (decision.text ?: "Konum").trim().ifBlank { "Konum" }
                val addr = decision.query?.trim().orEmpty()
                if (addr.isNotBlank()) {
                    val geo = LocationAndRulesEngine.geocodePlaceName(addr)
                    if (geo != null) {
                        val saved = LocationAndRulesEngine.addOrUpdatePlace(name, geo.first, geo.second, geo.third)
                        NativeToolOutcome(true, "'${saved.name}' adresten kaydedildi (${geo.third}).")
                    } else {
                        NativeToolOutcome(false, "'$addr' adresi haritada bulunamadı.")
                    }
                } else {
                    val (ok, msg) = LocationAndRulesEngine.saveCurrentLocationAsPlace(context, name)
                    NativeToolOutcome(ok, msg)
                }
            }
            "add_location_rule" -> {
                val placeName = (decision.text ?: decision.query ?: "").trim()
                if (placeName.isBlank()) {
                    NativeToolOutcome(false, "Konum adı belirtilmedi.")
                } else {
                    var place = LocationAndRulesEngine.findPlaceByName(placeName)
                    if (place == null) {
                        val geo = LocationAndRulesEngine.geocodePlaceName(placeName)
                        if (geo != null) {
                            place = LocationAndRulesEngine.addOrUpdatePlace(placeName, geo.first, geo.second, geo.third)
                        }
                    }
                    if (place == null) {
                        NativeToolOutcome(false, "'$placeName' konumu kayıtlı değil ve haritada bulunamadı.")
                    } else {
                        val trigger = if (decision.direction?.lowercase()?.contains("exit") == true ||
                            decision.direction?.lowercase()?.contains("cik") == true
                        ) LocationTriggerEvent.EXIT else LocationTriggerEvent.ENTER
                        val actType = parseRoutineActionKey(decision.routineAction ?: decision.message ?: "")
                        LocationAndRulesEngine.addLocationRule(
                            context = context,
                            place = place,
                            triggerEvent = trigger,
                            actionType = actType,
                            payload = decision.message.orEmpty()
                        )
                        NativeToolOutcome(true, "Konum kuralı eklendi: ${place.name} (${trigger.displayLabel}) -> ${actType.displayLabel}")
                    }
                }
            }
            "list_location_rules" -> {
                val places = LocationAndRulesEngine.places.value
                val rules = LocationAndRulesEngine.rules.value
                val msg = "Kayıtlı yerler (${places.size}): ${places.joinToString(", ") { it.name }}. Kurallar (${rules.size}): " +
                    rules.joinToString("; ") { "${it.placeName} (${it.triggerEvent.displayLabel}) -> ${it.actionType.displayLabel}" }
                NativeToolOutcome(true, msg)
            }
            "delete_location_rule" -> {
                val q = (decision.text ?: decision.query ?: "all").trim().lowercase()
                val rules = LocationAndRulesEngine.rules.value
                val toDel = if (q == "all" || q == "hepsi" || q == "tümü" || q.isBlank()) rules
                else rules.filter { it.placeName.lowercase().contains(q) }
                toDel.forEach { LocationAndRulesEngine.deleteLocationRule(context, it.id) }
                NativeToolOutcome(true, "${toDel.size} konum kuralı silindi.")
            }
            "set_ringer" -> {
                val mode = (decision.text ?: decision.routineAction ?: "").trim().lowercase()
                val (ok, msg) = when {
                    mode.contains("silent") || mode.contains("sessiz") -> DeviceRingerController.setSilentMode(context)
                    mode.contains("vibrate") || mode.contains("titres") -> DeviceRingerController.setVibrateMode(context)
                    mode.contains("mute") || mode.contains("medya") -> DeviceRingerController.muteMedia(context)
                    else -> DeviceRingerController.setNormalMode(context)
                }
                NativeToolOutcome(ok, msg)
            }
            "media_control" -> {
                val cmd = (decision.text ?: "").trim().lowercase()
                val (code, label) = when {
                    cmd.contains("pause") || cmd.contains("stop") || cmd.contains("dur") -> KeyEvent.KEYCODE_MEDIA_PAUSE to "Medya duraklatıldı."
                    cmd.contains("next") || cmd.contains("ileri") || cmd.contains("sonra") -> KeyEvent.KEYCODE_MEDIA_NEXT to "Sonraki parçaya geçildi."
                    cmd.contains("prev") || cmd.contains("once") || cmd.contains("geri") -> KeyEvent.KEYCODE_MEDIA_PREVIOUS to "Önceki parçaya dönüldü."
                    else -> KeyEvent.KEYCODE_MEDIA_PLAY to "Medya devam ettirildi."
                }
                val (ok, msg) = DeviceRingerController.dispatchBackgroundMediaKey(context, code, label)
                NativeToolOutcome(ok, msg)
            }
            "hotspot_limit" -> {
                val cmd = (decision.text ?: "start").trim().lowercase()
                val (ok, msg) = when {
                    cmd.contains("stop") || cmd.contains("durdur") -> true to HotspotAndDataLimitMonitor.stopMonitoring()
                    cmd.contains("status") || cmd.contains("durum") -> true to HotspotAndDataLimitMonitor.snapshot.value.statusNote
                    cmd.contains("open") || cmd.contains("ayar") -> HotspotAndDataLimitMonitor.openHotspotSettings(context)
                    else -> HotspotAndDataLimitMonitor.startMonitoring(context, customLimitMb = decision.x?.coerceIn(10, 50_000))
                }
                NativeToolOutcome(ok, msg)
            }
            "flashlight" -> {
                val on = (decision.text ?: "on").trim().lowercase() !in setOf("off", "kapat", "false", "0")
                val (ok, msg) = DeviceHardwareController.setFlashlight(context, on)
                NativeToolOutcome(ok, msg)
            }
            "set_alarm" -> {
                val parts = (decision.time ?: decision.text ?: "").trim().split(':', '.')
                val h = parts.getOrNull(0)?.filter(Char::isDigit)?.toIntOrNull()
                val m = parts.getOrNull(1)?.filter(Char::isDigit)?.toIntOrNull() ?: 0
                if (h == null || h !in 0..23 || m !in 0..59) {
                    NativeToolOutcome(false, "Alarm için geçerli saat (SS:DD) belirtin.")
                } else {
                    val (ok, msg) = DeviceHardwareController.setAlarm(context, h, m)
                    NativeToolOutcome(ok, msg)
                }
            }
            "set_timer" -> {
                val secs = (decision.x ?: 60).coerceIn(5, 86_400)
                val (ok, msg) = DeviceHardwareController.setTimer(context, secs)
                NativeToolOutcome(ok, msg)
            }
            "open_settings_panel" -> {
                val panel = decision.app ?: decision.text ?: "settings"
                val (ok, msg) = FastCommandRouter.openSettingsPanel(context, panel)
                delay(300L)
                NativeToolOutcome(ok, msg)
            }
            "google_tool" -> {
                val op = (decision.text ?: "").trim().lowercase()
                when (op) {
                    "gmail_read" -> {
                        val (ok, msg) = GoogleWorkspaceTools.fetchRecentGmailSummary(5)
                        NativeToolOutcome(ok, msg)
                    }
                    "gmail_send" -> {
                        val to = (decision.query ?: "").trim()
                        val body = (decision.message ?: "").trim()
                        val subject = decision.app?.takeIf { it.isNotBlank() } ?: "Aslan AI Mesajı"
                        val ruleKey = "cat:gmail:send_share"
                        val needConfirm = !secSettings.effectiveScreenFullAutonomous &&
                            ruleKey !in secSettings.alwaysAllowedRules &&
                            ruleKey !in sessionConfirmedCategories
                        if (needConfirm) {
                            val reply = askUserAndWait(
                                context,
                                PendingUserPrompt("'$to' adresine e-posta göndermemi onaylıyor musunuz? ($subject)", true, ruleKey = ruleKey)
                            )
                            if (reply != "APPROVED") {
                                return NativeToolOutcome(false, "E-posta gönderimi iptal edildi.", abortedByUser = true)
                            }
                            sessionConfirmedCategories.add(ruleKey)
                        }
                        val (ok, msg) = GoogleWorkspaceTools.sendGmailViaApiOrIntent(context, to, subject, body)
                        NativeToolOutcome(ok, msg)
                    }
                    "gmail_open" -> {
                        val (ok, msg) = GoogleWorkspaceTools.openGmailApp(context)
                        NativeToolOutcome(ok, msg)
                    }
                    "drive_list" -> {
                        val (ok, msg) = GoogleWorkspaceTools.fetchDriveFilesSpokenSummary(context, 6)
                        NativeToolOutcome(ok, msg)
                    }
                    "drive_open" -> {
                        val (ok, msg) = GoogleWorkspaceTools.openGoogleDriveApp(context)
                        NativeToolOutcome(ok, msg)
                    }
                    "youtube_summary" -> {
                        val (ok, msg) = GoogleWorkspaceTools.fetchYouTubeChannelSummary(decision.query)
                        NativeToolOutcome(ok, msg)
                    }
                    "youtube_search" -> {
                        val (ok, msg) = ProductivityTools.openYouTubeSearch(context, decision.query ?: decision.message ?: goal)
                        NativeToolOutcome(ok, msg)
                    }
                    "photos_open" -> {
                        val (ok, msg) = GoogleWorkspaceTools.openGooglePhotosApp(context)
                        NativeToolOutcome(ok, msg)
                    }
                    else -> NativeToolOutcome(false, "Bilinmeyen google_tool işlemi: $op")
                }
            }
            "update_setting" -> {
                // Safe user-requested preference toggles ONLY — NEVER lets LLM enable fullAuthorityAutonomousMode!
                val key = (decision.text ?: "").trim().lowercase()
                val rawVal = (decision.query ?: decision.message ?: "").trim().lowercase()
                val boolVal = rawVal in setOf("true", "1", "on", "ac", "aç", "evet")
                when (key) {
                    "silence_sec" -> {
                        val sec = rawVal.filter(Char::isDigit).toIntOrNull()?.coerceIn(3, 15) ?: 6
                        SettingsStore.updateSpeechSettings { it.copy(completeSilenceMs = sec * 1000L) }
                        NativeToolOutcome(true, "Sessizlik bekleme süresi $sec saniye olarak ayarlandı.")
                    }
                    "allow_cross_app" -> {
                        SettingsStore.updateLlmSettings { it.copy(allowCrossAppNavigation = boolVal) }
                        NativeToolOutcome(true, "Uygulamalar arası geçiş ${if (boolVal) "açıldı" else "kapatıldı"}.")
                    }
                    "return_to_previous_app" -> {
                        SettingsStore.updateLlmSettings { it.copy(returnToPreviousAppAfterTask = boolVal) }
                        NativeToolOutcome(true, "Görev bitince önceki uygulamaya dönme ${if (boolVal) "açıldı" else "kapatıldı"}.")
                    }
                    "allow_screenshot" -> {
                        SettingsStore.setAllowScreenshot(boolVal)
                        NativeToolOutcome(true, "RAM ekran görüntüsü gönderimi ${if (boolVal) "açıldı" else "kapatıldı"}.")
                    }
                    "auto_read_notifications" -> {
                        SettingsStore.updateCapabilitySettings { it.copy(autoReadIncomingNotifications = boolVal) }
                        NativeToolOutcome(true, "Gelen bildirimleri otomatik okuma ${if (boolVal) "açıldı" else "kapatıldı"}.")
                    }
                    "auto_web_research" -> {
                        SettingsStore.updateLlmSettings { it.copy(autoWebResearchEnabled = boolVal) }
                        NativeToolOutcome(true, "Otomatik derin web araştırması ${if (boolVal) "açıldı" else "kapatıldı"}.")
                    }
                    else -> NativeToolOutcome(false, "Bu ayar sesli araçla değiştirilemez (güvenlik kuralları Ayarlar ekranından elle değiştirilir): $key")
                }
            }
            else -> null
        }
    }

    private fun parseRoutineActionKey(raw: String): RoutineActionType {
        val n = raw.trim().lowercase()
        return when {
            n == "silent" || n.contains("sessiz") -> RoutineActionType.SILENT_MODE
            n == "vibrate" || n.contains("titres") -> RoutineActionType.VIBRATE_MODE
            n == "normal" || n.contains("normale") -> RoutineActionType.NORMAL_RING_MODE
            n == "mute_media" || n.contains("medya") -> RoutineActionType.MUTE_MEDIA
            n == "notify" || n.contains("bildir") || n.contains("hatirlat") -> RoutineActionType.NOTIFY_AND_SPEAK
            else -> FastCommandRouter.detectRoutineActionType(raw)
        }
    }

    private suspend fun maybeReturnToStartingApp(
        context: Context,
        llmSettings: com.aslan.assistant.llm.LlmSettings,
        startingPackage: String?,
        currentPackage: String?
    ) {
        if (!llmSettings.returnToPreviousAppAfterTask) return
        if (startingPackage.isNullOrBlank() || startingPackage == currentPackage) return
        runCatching {
            val res = com.aslan.assistant.service.AppLauncher.launchByNameOrPackage(context, startingPackage)
            if (res.success) {
                AppLogger.info("Agent", "Görev bitti, önceki uygulamaya dönüldü: $startingPackage")
            }
        }
    }

    private data class DecisionAttemptResult(
        val decision: AgentDecision?,
        val errorMessage: String?
    )

    private suspend fun requestValidDecision(
        provider: LlmProvider,
        systemPrompt: String,
        userPrompt: String,
        temperature: Float,
        timeoutSec: Int,
        screenshotBytes: ByteArray?
    ): DecisionAttemptResult {
        val messages = mutableListOf(LlmMessage("user", userPrompt))
        var lastError: String? = null
        for (attempt in 1..3) {
            val response = try {
                provider.complete(
                    LlmRequest(
                        systemPrompt = systemPrompt,
                        messages = messages,
                        temperature = temperature,
                        maxTokens = 480,
                        timeoutSec = timeoutSec,
                        screenshotJpegBytes = screenshotBytes,
                        fastMode = true,
                        expectJsonObject = true
                    )
                )
            } catch (err: Throwable) {
                val detail = err.message ?: err::class.java.simpleName
                return DecisionAttemptResult(
                    decision = null,
                    errorMessage = "Model bağlantısı/yanıtı başarısız (${provider.providerName}): $detail"
                )
            }

            when (val parsed = JsonActionParser.parse(response.content)) {
                is ActionParseResult.Success -> {
                    if (parsed.wasRepaired) {
                        AppLogger.warn("Agent", "Model JSON çıktısı otomatik onarıldı (deneme $attempt).")
                    }
                    return DecisionAttemptResult(parsed.decision, null)
                }
                is ActionParseResult.Failure -> {
                    lastError = "Model JSON formatına uymadı (deneme $attempt/3): ${parsed.rawOutput.take(100)}"
                    AppLogger.warn("Agent", lastError)
                    messages.add(LlmMessage("assistant", response.content.take(300)))
                    messages.add(
                        LlmMessage(
                            "user",
                            "Your output was not valid JSON matching the schema (${parsed.reason}). Output ONLY one valid JSON object with no markdown or extra text."
                        )
                    )
                }
            }
        }
        return DecisionAttemptResult(null, lastError ?: "Model 3 denemede geçerli JSON döndürmedi.")
    }

    private fun mapDecisionToAction(decision: AgentDecision): AccessibilityAction? {
        return when (decision.action) {
            "click" -> decision.nodeId?.let { AccessibilityAction.Click(it) }
            "long_click" -> decision.nodeId?.let { AccessibilityAction.LongClick(it) }
            "type" -> {
                val id = decision.nodeId ?: return null
                AccessibilityAction.Type(id, decision.text.orEmpty(), submit = decision.submit)
            }
            "scroll" -> AccessibilityAction.Scroll(decision.nodeId, ScrollDirection.fromString(decision.direction))
            "swipe" -> AccessibilityAction.Swipe(ScrollDirection.fromString(decision.direction))
            "tap_xy" -> {
                val x = decision.x ?: return null
                val y = decision.y ?: return null
                AccessibilityAction.TapXy(x, y)
            }
            "back" -> AccessibilityAction.Back
            "home" -> AccessibilityAction.Home
            "recents" -> AccessibilityAction.Recents
            "notifications" -> AccessibilityAction.Notifications
            "quick_settings" -> AccessibilityAction.QuickSettings
            "open_app" -> decision.app?.takeIf { it.isNotBlank() }?.let { AccessibilityAction.OpenApp(it) }
            "wait" -> AccessibilityAction.Wait(800L)
            else -> null
        }
    }

    private suspend fun askUserAndWait(context: Context, prompt: PendingUserPrompt): String? {
        val deferred = CompletableDeferred<String?>()
        userResponseDeferred = deferred
        _pendingPrompt.value = prompt
        ServiceStateHolder.updateRunState(AssistantRunState.PAUSED, prompt.message, context)
        AppLogger.info("Agent", "Kullanıcıdan yanıt bekleniyor.")
        val live = prompt.voiceReply && AslanLiveController.state.value.phase == LivePhase.ACTING
        if (live) AslanLiveController.speakPrompt(context, prompt) else ErrorNotifier.speakInfo(prompt.message)
        val answer = try {
            if (live) kotlinx.coroutines.withTimeoutOrNull(35_000L) { deferred.await() } else deferred.await()
        } finally {
            if (live) AslanLiveController.endPrompt(prompt)
            if (userResponseDeferred === deferred) {
                userResponseDeferred = null
                _pendingPrompt.value = null
            }
        }
        if (answer != null && answer != "REJECTED") {
            ServiceStateHolder.updateRunState(AssistantRunState.RUNNING, "Devam ediliyor...", context)
        }
        return answer
    }

    private suspend fun waitWhilePaused() {
        while (ServiceStateHolder.runState.value == AssistantRunState.PAUSED) {
            delay(200L)
        }
    }

    private fun narrateStep(step: Int, decision: AgentDecision) {
        when (SettingsStore.speechSettings.value.stepNarrationMode) {
            StepNarrationMode.OFF -> Unit
            StepNarrationMode.BRIEF -> {
                val shortMsg = when (decision.action) {
                    "open_app" -> "${decision.app.orEmpty()} açılıyor."
                    "click" -> "Tıklanıyor."
                    "type" -> "Yazılıyor."
                    "scroll", "swipe" -> "Kaydırılıyor."
                    "back" -> "Geri gidiliyor."
                    "home" -> "Ana ekrana dönülüyor."
                    else -> null
                }
                if (shortMsg != null) ErrorNotifier.speakInfo(shortMsg)
            }
            StepNarrationMode.DETAILED -> {
                val detail = decision.thought.ifBlank { decision.action }
                ErrorNotifier.speakInfo("Adım $step: $detail")
            }
        }
    }

    private fun finishWithMessage(
        context: Context,
        message: String,
        onCompleted: ((String) -> Unit)? = null
    ) {
        _lastSummary.value = message
        AppLogger.info("Agent", "İşlem sonuçlandı.")
        ServiceStateHolder.stopSession(context, announce = false)
        com.aslan.assistant.service.AssistantForegroundService.postResultFeedback(
            context = context,
            title = "Aslan AI — İşlem Tamamlandı",
            message = message
        )
        if (!AslanLiveController.isLiveActive.value) {
            ErrorNotifier.speakInfo(message)
        }
        onCompleted?.invoke(message)
    }
}
