package com.lattice.app

import android.content.ComponentName
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * NotificationListenerService that observes all active MediaSessions on the
 * device — including ones playing to remote cast targets (KEF, Chromecast,
 * AirPlay). Used to drive the "music is playing on the phone" beacon when the
 * audio is not flowing through the phone's audio output (so
 * AudioPlaybackCaptureConfiguration would return silence).
 *
 * NOT a full notification interceptor — we only override the lifecycle hooks
 * to fetch a MediaSessionManager bound to our ComponentName (which the system
 * grants us when the user enables Notification Access).
 */
class MediaSessionListener : NotificationListenerService() {

    private var sessionManager: MediaSessionManager? = null
    private val controllerCallbacks = mutableMapOf<MediaController, MediaController.Callback>()

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            updateControllerCallbacks(controllers ?: emptyList())
            publishState(controllers ?: emptyList())
        }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        sessionManager = msm
        val component = ComponentName(this, MediaSessionListener::class.java)
        try {
            msm.addOnActiveSessionsChangedListener(sessionsChangedListener, component)
            val initial = msm.getActiveSessions(component)
            updateControllerCallbacks(initial)
            publishState(initial)
            Log.i(TAG, "MediaSessionListener connected — ${initial.size} active session(s)")
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification Access not granted: ${e.message}")
        }
    }

    override fun onListenerDisconnected() {
        sessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        clearControllerCallbacks()
        sessionManager = null
        activeController = null
        _state.value = State(isPlaying = false, sessionCount = 0, listenerConnected = false)
        super.onListenerDisconnected()
    }

    private fun updateControllerCallbacks(controllers: List<MediaController>) {
        // Unregister callbacks for controllers that disappeared.
        val current = controllers.toSet()
        val gone = controllerCallbacks.keys.filter { it !in current }
        for (c in gone) {
            controllerCallbacks.remove(c)?.let { c.unregisterCallback(it) }
        }
        // Register callbacks for new controllers.
        for (c in controllers) {
            if (controllerCallbacks.containsKey(c)) continue
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    // Re-derive from the live set — single source of truth.
                    publishState(sessionManager?.getActiveSessions(
                        ComponentName(this@MediaSessionListener, MediaSessionListener::class.java)
                    ) ?: emptyList())
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    // Seamless track changes within a playlist keep the state at
                    // PLAYING and only swap metadata, so onPlaybackStateChanged
                    // may never fire — without this the desktop sticks on the
                    // previous title/artist/art. Re-publish on every metadata swap.
                    publishState(sessionManager?.getActiveSessions(
                        ComponentName(this@MediaSessionListener, MediaSessionListener::class.java)
                    ) ?: emptyList())
                }

                override fun onSessionDestroyed() {
                    controllerCallbacks.remove(c)
                    publishState(sessionManager?.getActiveSessions(
                        ComponentName(this@MediaSessionListener, MediaSessionListener::class.java)
                    ) ?: emptyList())
                }
            }
            c.registerCallback(cb)
            controllerCallbacks[c] = cb
        }
    }

    private fun clearControllerCallbacks() {
        for ((controller, cb) in controllerCallbacks) {
            controller.unregisterCallback(cb)
        }
        controllerCallbacks.clear()
    }

    /** The track last published, and when (elapsedRealtime) it replaced another. */
    private var lastTrackKey: String? = null
    private var trackChangedAt = 0L

    private fun publishState(controllers: List<MediaController>) {
        val playing = controllers.any { c ->
            c.playbackState?.state == PlaybackState.STATE_PLAYING
        }

        // The command target and the source of now-playing metadata/volume:
        // what is playing, else what played last (SessionPick).
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastPlayed = prefs.getString(KEY_LAST_PLAYED, null)
        val active = controllers.getOrNull(SessionPick.pick(controllers.map { c ->
            SessionPick.Candidate(
                app = c.packageName ?: "",
                playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
                speech = c.playbackInfo?.audioAttributes?.contentType ==
                    AudioAttributes.CONTENT_TYPE_SPEECH,
            )
        }, lastPlayed))
        if (playing && active != null && active.packageName != lastPlayed) {
            prefs.edit().putString(KEY_LAST_PLAYED, active.packageName).apply()
        }
        activeController = active

        val md = active?.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val app = active?.packageName ?: ""

        // Album-art URI. Streaming apps (Spotify, YT Music, Tidal…) expose an
        // https:// CDN URL here that the desktop can load directly for full-res
        // cover art; local/offline sources give a content:// URI the desktop
        // can't resolve, so the desktop side only uses http(s) values.
        val artUri = md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
            ?: ""

        // Volume: a remote (cast) session reports its target's volume here, so
        // setVolumeTo() on this controller adjusts the KEF/Chromecast volume.
        val pi = active?.playbackInfo
        val maxVol = pi?.maxVolume ?: 0
        val curVol = pi?.currentVolume ?: 0
        val isRemote = pi?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE
        // VolumeProvider.VOLUME_CONTROL_FIXED == 0 means volume can't be changed.
        val controllable = pi != null && maxVol > 0 &&
            pi.volumeControl != android.media.VolumeProvider.VOLUME_CONTROL_FIXED
        val percent = if (maxVol > 0) ((curVol * 100) / maxVol).coerceIn(0, 100) else 0

        // Timing. PlaybackState's position is true at lastPositionUpdateTime
        // (elapsedRealtime); a player that never stamps it gets "now".
        val ps = active?.playbackState
        val activePlaying = ps?.state == PlaybackState.STATE_PLAYING
        val durMs = (md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0L)
        var rawPos = ps?.position ?: 0L
        var stamp = ps?.lastPositionUpdateTime ?: 0L
        // A position that predates the track it is reported for. Some players
        // (Tidal casting to another device, seen 2026-11-11) swap the metadata
        // on a track change and leave the PlaybackState of the PREVIOUS track
        // standing for minutes: run forward, that position is past the new
        // track's end, or simply wrong. When the state's stamp is older than
        // the moment this listener saw the track change, the new track is
        // taken to have started then, at 0 — which is what a track change is.
        // The first track seen after connecting has no such moment, so its
        // state is believed as it stands.
        val now = SystemClock.elapsedRealtime()
        val trackKey = "$app|$title|$artist|$durMs"
        if (trackKey != lastTrackKey) {
            trackChangedAt = if (lastTrackKey == null) 0L else now
            lastTrackKey = trackKey
        }
        if (trackChangedAt > 0 && stamp > 0 && stamp < trackChangedAt - 500) {
            Log.i(TAG, "position predates the track (state ${trackChangedAt - stamp} ms older); counting from the change")
            rawPos = 0L
            stamp = trackChangedAt
        }
        val timing = PlaybackClock.Timing(
            playing = activePlaying,
            durMs = durMs,
            posMs = if (rawPos == PlaybackState.PLAYBACK_POSITION_UNKNOWN) 0L else rawPos.coerceAtLeast(0L),
            atMs = if (stamp > 0) stamp else SystemClock.elapsedRealtime(),
            // Speed only matters while playing; pinning it to 0 otherwise keeps
            // a player that reports 0 or 1 when paused from looking like news.
            speed = if (!activePlaying) 0f else ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            canSeek = ps != null && durMs > 0 &&
                (ps.actions and PlaybackState.ACTION_SEEK_TO) != 0L,
        )

        val next = State(
            isPlaying = playing,
            sessionCount = controllers.size,
            listenerConnected = true,
            title = title,
            artist = artist,
            app = app,
            artUri = artUri,
            volumePercent = percent,
            volumeMax = maxVol,
            volumeControllable = controllable,
            volumeRemote = isRemote,
            timing = timing.takeIf { active != null },
        )
        // A player that re-announces its state every second with a position
        // that is exactly where the clock says it should be is not news: keep
        // the previous anchor so the State stays equal and nothing downstream
        // (the link loop, the UI) wakes up.
        val prev = _state.value
        val prevTiming = prev.timing
        val nextTiming = next.timing
        _state.value =
            if (prevTiming != null && nextTiming != null && next.copy(timing = prevTiming) == prev &&
                !PlaybackClock.changed(prevTiming, nextTiming)
            ) prev else next
    }

    data class State(
        val isPlaying: Boolean,
        val sessionCount: Int,
        val listenerConnected: Boolean,
        val title: String = "",
        val artist: String = "",
        val app: String = "",
        val artUri: String = "",
        val volumePercent: Int = 0,
        val volumeMax: Int = 0,
        val volumeControllable: Boolean = false,
        val volumeRemote: Boolean = false,
        /** Position/length/speed of the active session; null with no session. */
        val timing: PlaybackClock.Timing? = null,
    )

    companion object {
        private const val TAG = "MediaSessionListener"
        private const val PREFS = "media_sessions"
        private const val KEY_LAST_PLAYED = "last_played"

        // Reverse-command opcodes (must match phone-command sender + QML).
        const val CMD_SET_VOLUME = 1
        const val CMD_PLAY = 2
        const val CMD_PAUSE = 3
        const val CMD_PLAY_PAUSE = 4
        const val CMD_NEXT = 5
        const val CMD_PREV = 6
        // 7/8 are pause/resume-capture, handled by ControlChannelClient.
        /** Seek: arg = absolute position in ms. */
        const val CMD_SEEK = 9

        // The controller representing current playback — the command target.
        // Updated on every publishState; cleared on disconnect.
        @Volatile
        private var activeController: MediaController? = null

        private val mainHandler = Handler(Looper.getMainLooper())

        /**
         * Apply a desktop-originated command to the active MediaController.
         * setVolumeTo() on a remote (cast) session adjusts the cast target's
         * volume, which is exactly the KEF/Chromecast case. Posted to the main
         * looper since transport/volume calls expect a Looper thread.
         */
        fun applyCommand(cmd: Int, arg: Long) {
            val c = activeController ?: run {
                Log.w(TAG, "command $cmd ignored — no active controller")
                return
            }
            mainHandler.post {
                try {
                    when (cmd) {
                        CMD_SET_VOLUME -> {
                            val pi = c.playbackInfo
                            val max = pi?.maxVolume ?: 0
                            if (max > 0) {
                                // round(arg% * max)
                                val target = (arg.coerceIn(0L, 100L).toInt() * max + 50) / 100
                                c.setVolumeTo(target, 0)
                            }
                        }
                        CMD_PLAY -> c.transportControls.play()
                        CMD_PAUSE -> c.transportControls.pause()
                        CMD_PLAY_PAUSE ->
                            if (c.playbackState?.state == PlaybackState.STATE_PLAYING)
                                c.transportControls.pause()
                            else c.transportControls.play()
                        CMD_NEXT -> c.transportControls.skipToNext()
                        CMD_PREV -> c.transportControls.skipToPrevious()
                        CMD_SEEK -> {
                            val pos = arg.coerceAtLeast(0L)
                            Log.i(TAG, "seek to $pos ms on ${c.packageName}")
                            c.transportControls.seekTo(pos)
                        }
                        else -> Log.w(TAG, "unknown command opcode $cmd")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "applyCommand($cmd) failed: ${e.message}")
                }
            }
        }

        private val _state = MutableStateFlow(
            State(isPlaying = false, sessionCount = 0, listenerConnected = false)
        )
        val state: StateFlow<State> = _state.asStateFlow()

        /** Whether the user has granted Notification Access for this package. */
        fun isAccessGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val expected = ComponentName(context, MediaSessionListener::class.java).flattenToString()
            return flat.split(":").any { it == expected }
        }
    }
}
