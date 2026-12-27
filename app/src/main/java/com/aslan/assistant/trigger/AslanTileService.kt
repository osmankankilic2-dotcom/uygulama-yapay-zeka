package com.aslan.assistant.trigger

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aslan.assistant.data.AppLogger
import com.aslan.assistant.data.ServiceStateHolder
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.util.ErrorNotifier

class AslanTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (!SettingsStore.triggerSettings.value.quickTileEnabled) {
            ErrorNotifier.reportError(
                tag = "QuickTile",
                userMessage = "Hızlı Ayarlar karosu tetiklemesi ayarlarda kapalı."
            )
            refreshTile()
            return
        }

        val active = ServiceStateHolder.runState.value.isActiveSession
        val action = if (active) TriggerAction.STOP else TriggerAction.START
        AppLogger.info("QuickTile", "Hızlı Ayarlar karosuna dokunuldu -> ${action.displayLabel}")
        ServiceStateHolder.dispatchTriggerAction(
            context = applicationContext,
            action = action,
            source = "Hızlı Ayarlar karosu"
        )
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val runState = ServiceStateHolder.runState.value
        val enabled = SettingsStore.triggerSettings.value.quickTileEnabled
        tile.state = when {
            !enabled -> Tile.STATE_UNAVAILABLE
            runState.isActiveSession -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "Aslan AI"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = runState.displayLabel
        }
        tile.updateTile()
    }
}
