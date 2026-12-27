package com.aslan.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.IntentFilter
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.aslan.assistant.agent.AgentLoopController
import com.aslan.assistant.agent.AslanLiveController
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.overlay.ExternalApprovalOverlay
import com.aslan.assistant.overlay.FloatingButtonController
import com.aslan.assistant.overlay.LiveOverlayController
import com.aslan.assistant.trigger.ScreenLockReceiver
import com.aslan.assistant.trigger.TriggerAction
import com.aslan.assistant.trigger.VolumeKeyHandler
import com.aslan.assistant.util.ErrorNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class AslanAccessibilityService : AccessibilityService() {

    private var serviceScope: CoroutineScope? = null
    private var floatingButtonController: FloatingButtonController? = null
    private var externalApprovalOverlay: ExternalApprovalOverlay? = null
    private var liveOverlayController: LiveOverlayController? = null
    private var treeReader: ScreenTreeReader? = null
    private var actionExecutor: AccessibilityActionExecutor? = null
    private val volumeKeyHandler = VolumeKeyHandler()
    private var screenLockReceiver: ScreenLockReceiver? = null
    private val windowEventTicks = MutableSharedFlow<Long>(extraBufferCapacity = 16)
    private val windowEventSeq = java.util.concurrent.atomic.AtomicLong(0L)

    override fun onServiceConnected() {
        super.onServiceConnected()
        currentInstance = this

        // Programmatically reinforce key-event & window flags so OEMs/upgrades never drop them!
        runCatching {
            val info = serviceInfo
            if (info != null) {
                info.flags = info.flags or
                    AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                serviceInfo = info
            }
        }

        AppLogger.info("Accessibility", "AslanAccessibilityService bağlandı (tuş filtresi ve katmanlar aktif).")
        ServiceStateHolder.markServiceConnected(this)

        runCatching {
            val reader = ScreenTreeReader(this)
            treeReader = reader
            actionExecutor = AccessibilityActionExecutor(
                service = this,
                treeReader = reader,
                getEventSeq = { windowEventSeq.get() },
                awaitScreenChange = { sinceSeq, maxWaitMs -> awaitScreenChange(sinceSeq, maxWaitMs) }
            )

            val controller = FloatingButtonController(
                service = this,
                onTap = {
                    val triggers = SettingsStore.triggerSettings.value
                    val isActive = ServiceStateHolder.runState.value.isActiveSession
                    if (!isActive) {
                        if (triggers.floatingButtonStartEnabled) {
                            ServiceStateHolder.dispatchTriggerAction(this, TriggerAction.START, "Yüzen Nokta")
                        }
                    } else {
                        ServiceStateHolder.dispatchTriggerAction(this, triggers.floatingTapAction, "Yüzen Nokta")
                    }
                },
                onLongPress = {
                    val action = SettingsStore.triggerSettings.value.floatingLongPressAction
                    ServiceStateHolder.dispatchTriggerAction(this, action, "Yüzen Nokta Uzun Basma")
                }
            )
            floatingButtonController = controller

            val approvalOverlay = ExternalApprovalOverlay(
                service = this,
                onAllowOnce = { AgentLoopController.submitUserConfirmation(approved = true) },
                onAllowAlways = { AgentLoopController.submitUserAlwaysAllow() },
                onDeny = { AgentLoopController.submitUserConfirmation(approved = false) }
            )
            externalApprovalOverlay = approvalOverlay

            val liveOverlay = LiveOverlayController(
                service = this,
                onToggleExpanded = { AslanLiveController.toggleExpanded() },
                onToggleMute = { AslanLiveController.toggleMute(this) },
                onStopAction = { AslanLiveController.stopCurrentActionOnly(this) },
                onCloseLive = { AslanLiveController.stopLive(this, announce = true) }
            )
            liveOverlayController = liveOverlay

            val receiver = ScreenLockReceiver()
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenLockReceiver = receiver

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            serviceScope = scope
            scope.launch {
                combine(
                    ServiceStateHolder.runState,
                    SettingsStore.overlaySettings,
                    AslanLiveController.isLiveActive
                ) { runState, overlaySettings, liveActive ->
                    Triple(runState, overlaySettings, liveActive)
                }.collect { (runState, overlaySettings, liveActive) ->
                    // Hide small dot when Aslan Canlı already owns its bottom-right floating controller
                    if (liveActive) {
                        controller.hide()
                    } else {
                        controller.update(runState, overlaySettings)
                    }
                }
            }
            scope.launch {
                AgentLoopController.pendingPrompt.collect { prompt ->
                    approvalOverlay.update(prompt)
                }
            }
            scope.launch {
                AslanLiveController.state.collect { liveState ->
                    liveOverlay.update(liveState)
                }
            }
        }.onFailure { err ->
            ErrorNotifier.reportError(
                tag = "Accessibility",
                userMessage = "Erişilebilirlik servisi bağlandı ancak yardımcı bileşenler başlatılamadı.",
                throwable = err
            )
        }
    }

    suspend fun awaitScreenChange(sinceSeq: Long = windowEventSeq.get(), maxWaitMs: Long = 120L) {
        if (windowEventSeq.get() > sinceSeq) {
            delay(25L)
            return
        }
        val changed = withTimeoutOrNull(maxWaitMs) {
            windowEventTicks.first { it > sinceSeq }
        }
        if (changed != null) {
            delay(25L)
        }
    }

    fun captureScreen(includeSelfApp: Boolean = false): ScreenSnapshot {
        val reader = treeReader ?: ScreenTreeReader(this).also { treeReader = it }
        return reader.capture(includeSelfApp = includeSelfApp).snapshot
    }

    suspend fun performAction(
        action: AccessibilityAction,
        includeSelfApp: Boolean = false,
        postActionDelayMs: Long = 80L
    ): ActionExecutionResult {
        val reader = treeReader ?: ScreenTreeReader(this).also { treeReader = it }
        val executor = actionExecutor ?: AccessibilityActionExecutor(
            service = this,
            treeReader = reader,
            getEventSeq = { windowEventSeq.get() },
            awaitScreenChange = { sinceSeq, maxWaitMs -> awaitScreenChange(sinceSeq, maxWaitMs) }
        ).also { actionExecutor = it }
        return executor.execute(
            action = action,
            includeSelfApp = includeSelfApp,
            postActionDelayMs = postActionDelayMs
        )
    }

    fun resetStuckTracking() {
        actionExecutor?.resetStuckTracking()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == applicationContext.packageName) return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            ServiceStateHolder.updateActivePackage(pkg)
            windowEventTicks.tryEmit(windowEventSeq.incrementAndGet())
        } else if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            windowEventTicks.tryEmit(windowEventSeq.incrementAndGet())
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        if ((event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        ) {
            val keyName = if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) "SES_ARTIR" else "SES_AZALT"
            AppLogger.debug("KeyFilter", "Donanım tuşu algılandı: $keyName (aktif=${ServiceStateHolder.runState.value.isActiveSession})")
        }
        val decision = volumeKeyHandler.handleKeyEvent(
            keyCode = event.keyCode,
            keyAction = event.action,
            repeatCount = event.repeatCount,
            isSessionActive = ServiceStateHolder.runState.value.isActiveSession,
            settings = SettingsStore.triggerSettings.value
        )
        decision.action?.let { triggerAction ->
            val src = decision.reason ?: "Donanım tuşu"
            AppLogger.info("Trigger", "$src -> ${triggerAction.displayLabel}")
            ServiceStateHolder.dispatchTriggerAction(this, triggerAction, src)
        }
        return decision.consume
    }

    override fun onInterrupt() {
        AppLogger.warn("Accessibility", "AslanAccessibilityService sistem tarafından kesintiye uğratıldı.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AppLogger.warn("Accessibility", "AslanAccessibilityService bağlantısı kesildi (onUnbind).")
        tearDown("Erişilebilirlik servisi bağlantısı kesildi. Kullanmak için ayarlardan yeniden açın.")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AppLogger.info("Accessibility", "AslanAccessibilityService sonlandırıldı (onDestroy).")
        tearDown(null)
        super.onDestroy()
    }

    private fun tearDown(reasonOverride: String?) {
        if (currentInstance === this) {
            currentInstance = null
        }
        serviceScope?.cancel()
        serviceScope = null
        screenLockReceiver?.let { receiver ->
            try {
                unregisterReceiver(receiver)
            } catch (_: Throwable) {
            }
        }
        screenLockReceiver = null
        volumeKeyHandler.reset()
        externalApprovalOverlay?.hide()
        externalApprovalOverlay = null
        liveOverlayController?.hide()
        liveOverlayController = null
        floatingButtonController?.hide()
        floatingButtonController = null
        treeReader = null
        actionExecutor = null
        ServiceStateHolder.markServiceDisconnected(this, reasonOverride)
    }

    companion object {
        @Volatile
        private var currentInstance: AslanAccessibilityService? = null

        fun getInstance(): AslanAccessibilityService? = currentInstance
    }
}
