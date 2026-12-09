package com.lattice.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Build

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Converse from anywhere: tap to start talking to the desktop's focused Agent
 * Session, tap again to send. Active while listening; the subtitle is the
 * conversation's state. Unavailable unless the desktop speaks `conv`.
 * Hands-free (the app's switch, desktop cap `conv-hf`): tap starts the
 * conversation, tap again ends it; it keeps listening while locked.
 */
class ConverseTile : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watch: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        watch?.cancel()
        watch = scope.launch {
            combine(
                Conversation.gate, ConversationService.active, Conversation.state,
                ConversationService.handsFree,
            ) { g, a, s, hf -> Rendered(g, a, s, hf) }
                .collect { render(it) }
        }
    }

    override fun onStopListening() {
        watch?.cancel()
        watch = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (Conversation.gate.value != ConvProtocol.Gate.Ready) return
        // From the lock screen this would prompt an agent with tools on the
        // desktop for whoever holds the phone: unlock first (TileGuard).
        runUnlocked {
            if (Conversation.gate.value != ConvProtocol.Gate.Ready) return@runUnlocked
            val last = Prefs.of(this).getString(Prefs.KEY_LAST_PAGE, null)
            if (!ConversationService.active.value && Link.sessAvailable.value && last?.startsWith("s:") == true) {
                // The app on the last session page, in conversation mode. Through the
                // non-exported OpenActivity: tapping the tile IS the user's gesture.
                openApp(OpenActivity.intent(this, null, converse = true))
            } else {
                Conversation.target = null
                Conversation.toggle(this)
            }
        }
    }

    private fun openApp(i: Intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(i)
        }
    }

    private data class Rendered(
        val gate: ConvProtocol.Gate,
        val active: Boolean,
        val state: ConvProtocol.State,
        /** A hands-free conversation is running. */
        val hfRunning: Boolean,
    )

    private fun render(r: Rendered) {
        val (gate, active, state, hfRunning) = r
        val tile = qsTile ?: return
        tile.label = getString(R.string.converse_title)
        tile.state = when {
            gate != ConvProtocol.Gate.Ready -> Tile.STATE_UNAVAILABLE
            active -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.subtitle = when (gate) {
            ConvProtocol.Gate.NotLinked -> getString(R.string.not_linked)
            ConvProtocol.Gate.DesktopTooOld -> getString(R.string.conv_desktop_too_old)
            ConvProtocol.Gate.Ready -> when {
                // Hands-free: the live state; locked, its name only.
                hfRunning -> convStateText(this, if (isLocked) TileGuard.redact(state) else state)
                active -> getString(R.string.conv_tile_listening)
                // Locked: the state's name only (no transcript, no error text).
                isLocked -> convStateText(this, TileGuard.redact(state))
                else -> convStateText(this, state)
            }
        }
        tile.updateTile()
    }
}

/** The state line's words: "Listening", "Thinking · <transcript>", the error, "Ready". */
fun convStateText(ctx: android.content.Context, s: ConvProtocol.State): String = when (s) {
    ConvProtocol.State.Idle -> ctx.getString(R.string.conv_state_ready)
    ConvProtocol.State.Listening -> ctx.getString(R.string.conv_state_listening)
    ConvProtocol.State.Speaking -> ctx.getString(R.string.conv_state_speaking)
    is ConvProtocol.State.Thinking ->
        if (s.text.isBlank()) ctx.getString(R.string.conv_state_thinking)
        else ctx.getString(R.string.conv_state_thinking) + " · " + s.text
    is ConvProtocol.State.Error -> s.text.ifBlank { ctx.getString(R.string.conv_state_error) }
}
