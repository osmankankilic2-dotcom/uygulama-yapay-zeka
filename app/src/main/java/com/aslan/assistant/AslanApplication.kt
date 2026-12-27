package com.aslan.assistant

import android.app.Application
import com.aslan.assistant.agent.AgentLoopController
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.EndpointRepository
import com.aslan.assistant.llm.SecureKeyStore
import com.aslan.assistant.speech.SpeechController
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.launch

class AslanApplication : Application() {
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            com.aslan.assistant.llm.SharedHttpClient.baseClient.connectionPool.evictAll()
            com.aslan.assistant.llm.PublicLiveCatalogFallback.clearCache()
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        SecureKeyStore.init(this)
        SettingsStore.init(this)
        com.aslan.assistant.llm.UbuntuCore.app = this
        com.aslan.assistant.service.GoogleReadAccess.app = this
        EndpointRepository.init(this)
        com.aslan.assistant.agent.SkillMemoryEngine.init(this)
        com.aslan.assistant.service.AslanTerminalEngine.init(this)
        com.aslan.assistant.service.AutomationRoutineManager.init(this)
        com.aslan.assistant.service.LocationAndRulesEngine.init(this)
        ErrorNotifier.init(this)
        ServiceStateHolder.refreshServiceStatus(this)

        // Pre-warm TLS connection to active LLM & detect local OpenCode/OpenClaw agents immediately on startup!
        com.aslan.assistant.agent.SpeculativePreExecutor.prewarmActiveLlm()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            val termCfg = SettingsStore.terminalSettings.value
            if (termCfg.openCodeAgentEnabled) {
                com.aslan.assistant.service.AslanTerminalEngine.probeLocalAgents(
                    context = applicationContext,
                    openCodeUrl = termCfg.openCodeServerUrl,
                    openClawUrl = termCfg.openClawGatewayUrl
                )
            }
        }

        // Wire global trigger callbacks to live foreground AssistActivity and AgentLoopController
        ServiceStateHolder.onListeningRequested = { ctx, source ->
            com.aslan.assistant.trigger.AssistActivity.launch(ctx, source)
        }
        ServiceStateHolder.onSessionStopped = {
            SpeechController.stopListening()
            AgentLoopController.cancelInternal()
        }

        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            AppLogger.error(
                tag = "Crash",
                message = "Beklenmeyen çökme (${thread.name}): ${throwable::class.java.simpleName}",
                throwable = throwable
            )
            previousHandler?.uncaughtException(thread, throwable)
        }

        AppLogger.info("App", "Aslan AI Asistan başlatıldı (v${BuildConfig.VERSION_NAME}).")
    }
}
