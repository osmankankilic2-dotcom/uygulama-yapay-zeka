package com.aslan.assistant.data

import android.content.Context
import com.aslan.assistant.service.AssistantForegroundService
import com.aslan.assistant.trigger.TriggerAction
import com.aslan.assistant.util.AccessibilityCheckUtil
import com.aslan.assistant.util.ErrorNotifier
import com.aslan.assistant.util.FeedbackController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

object ServiceStateHolder {
    private val errorIdGen = AtomicLong(1L)

    @Volatile
    private var serviceBound: Boolean = false

    @Volatile
    private var connectedAtMs: Long? = null

    @Volatile
    var onListeningRequested: ((Context, String) -> Unit)? = null

    @Volatile
    var onSessionStopped: (() -> Unit)? = null

    private val _serviceStatus = MutableStateFlow(ServiceStatus())
    val serviceStatus: StateFlow<ServiceStatus> = _serviceStatus.asStateFlow()

    private val _runState = MutableStateFlow(AssistantRunState.IDLE)
    val runState: StateFlow<AssistantRunState> = _runState.asStateFlow()

    private val _statusDetail = MutableStateFlow("Komut bekleniyor.")
    val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

    private val _lastError = MutableStateFlow<VisibleError?>(null)
    val lastError: StateFlow<VisibleError?> = _lastError.asStateFlow()

    fun isServiceBound(): Boolean = serviceBound

    fun markServiceConnected(context: Context) {
        serviceBound = true
        connectedAtMs = System.currentTimeMillis()
        refreshServiceStatus(context)
    }

    fun markServiceDisconnected(context: Context, reasonOverride: String? = null) {
        serviceBound = false
        connectedAtMs = null
        refreshServiceStatus(context, reasonOverride)
        if (_runState.value.isActiveSession) {
            _runState.value = AssistantRunState.IDLE
            _statusDetail.value = "Erişilebilirlik servisi kesildiği için oturum durduruldu."
            onSessionStopped?.invoke()
            AssistantForegroundService.stop(context)
        }
    }

    fun updateActivePackage(packageName: String) {
        val current = _serviceStatus.value
        if (current.activePackage != packageName) {
            _serviceStatus.value = current.copy(activePackage = packageName)
        }
    }

    fun updateRunState(state: AssistantRunState, detail: String, context: Context? = null) {
        _runState.value = state
        _statusDetail.value = detail
        if (context != null && state.isActiveSession) {
            AssistantForegroundService.startOrUpdate(
                context = context,
                runState = state,
                detail = detail,
                useMicrophoneType = state == AssistantRunState.LISTENING
            )
        }
    }

    fun refreshServiceStatus(context: Context, reasonOverride: String? = null) {
        val status = AccessibilityCheckUtil.inspectStatus(
            context = context,
            isBound = serviceBound,
            connectedAtMs = connectedAtMs,
            activePackage = _serviceStatus.value.activePackage,
            reasonOverride = reasonOverride
        )
        _serviceStatus.value = status
    }

    fun dispatchTriggerAction(context: Context, action: TriggerAction, source: String) {
        when (action) {
            TriggerAction.NONE -> Unit
            TriggerAction.START -> {
                clearError()
                _runState.value = AssistantRunState.LISTENING
                _statusDetail.value = "$source ile dinliyor..."
                AppLogger.info("Trigger", "Asistan başlatıldı ($source)")
                onListeningRequested?.invoke(context, source)
            }
            TriggerAction.PAUSE_RESUME -> {
                if (_runState.value.isActiveSession) {
                    togglePauseResume(context)
                } else {
                    dispatchTriggerAction(context, TriggerAction.START, source)
                }
            }
            TriggerAction.STOP -> {
                stopSession(context, announce = true)
            }
        }
    }

    fun startSession(
        context: Context,
        initialState: AssistantRunState = AssistantRunState.RUNNING,
        detail: String = "Asistan oturumu başlatıldı."
    ) {
        // Native tools and terminal sessions can start without screen access.
        // AgentLoopController checks the binding again before every UI action.
        if (!serviceBound) refreshServiceStatus(context)
        clearError()
        _runState.value = initialState
        _statusDetail.value = detail
        AppLogger.info("Session", "Oturum başladı (${initialState.displayLabel}): $detail")
        AssistantForegroundService.startOrUpdate(
            context = context,
            runState = initialState,
            detail = detail,
            useMicrophoneType = initialState == AssistantRunState.LISTENING
        )
    }

    fun togglePauseResume(context: Context) {
        when (_runState.value) {
            AssistantRunState.RUNNING, AssistantRunState.LISTENING -> {
                _runState.value = AssistantRunState.PAUSED
                _statusDetail.value = "Asistan duraklatıldı. Devam etmek için dokunun."
                AppLogger.info("Session", "Oturum duraklatıldı.")
                ErrorNotifier.speakInfo("Duraklatıldı.")
                AssistantForegroundService.startOrUpdate(
                    context = context,
                    runState = AssistantRunState.PAUSED,
                    detail = _statusDetail.value,
                    useMicrophoneType = false
                )
            }
            AssistantRunState.PAUSED -> {
                _runState.value = AssistantRunState.RUNNING
                _statusDetail.value = "Asistan devam ediyor."
                AppLogger.info("Session", "Oturum devam ediyor.")
                ErrorNotifier.speakInfo("Devam ediyorum.")
                AssistantForegroundService.startOrUpdate(
                    context = context,
                    runState = AssistantRunState.RUNNING,
                    detail = _statusDetail.value,
                    useMicrophoneType = false
                )
            }
            AssistantRunState.IDLE, AssistantRunState.ERROR -> {
                dispatchTriggerAction(context, TriggerAction.START, "Yüzen düğme")
            }
        }
    }

    fun stopSession(context: Context, announce: Boolean = true) {
        val wasActive = _runState.value.isActiveSession || _runState.value == AssistantRunState.ERROR
        _runState.value = AssistantRunState.IDLE
        if (!announce && com.aslan.assistant.agent.AslanLiveController.isLiveActive.value) {
            _statusDetail.value = "Aslan Canlı açık."
            AssistantForegroundService.startOrUpdate(context, AssistantRunState.LISTENING, "Aslan Canlı açık", useMicrophoneType = true)
            return
        }
        _statusDetail.value = "Asistan durduruldu."
        onSessionStopped?.invoke()
        AssistantForegroundService.stop(context)
        if (wasActive) {
            AppLogger.info("Session", "Oturum durduruldu.")
            if (announce) {
                ErrorNotifier.speakInfo("Durduruldu.")
            }
        }
    }

    fun setVisibleError(message: String, markSessionError: Boolean = false) {
        _lastError.value = VisibleError(
            id = errorIdGen.getAndIncrement(),
            message = message,
            timestampMs = System.currentTimeMillis()
        )
        if (markSessionError) {
            _runState.value = AssistantRunState.ERROR
            _statusDetail.value = message
        }
    }

    fun clearError() {
        _lastError.value = null
        if (_runState.value == AssistantRunState.ERROR) {
            _runState.value = AssistantRunState.IDLE
            _statusDetail.value = "Komut bekleniyor."
        }
    }
}
