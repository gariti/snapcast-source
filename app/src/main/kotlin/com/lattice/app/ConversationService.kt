package com.lattice.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One conversation take: the phone's BUILT-IN microphone, 16 kHz mono s16 in
 * 100 ms `dicta` frames, between `conv start` and `conv stop` / `cancel`.
 *
 * The built-in mic is asked for by device (setPreferredDevice), never by
 * routing: no SCO, no communication mode, so a Bluetooth headset keeps
 * playing music (and the reply) on A2DP. A take is capped at 5 minutes, like
 * dictation.
 *
 * Hands-free ([EXTRA_HANDS_FREE]): `conv start mode:"handsfree"`, then the mic
 * streams until `end` (the button, the tile, the notification's Stop, the
 * switch) or the desktop's `ended`. No length cap (the desktop ends it after
 * 3 quiet minutes). It keeps listening while the phone is locked; the
 * notification shows the live state, and only its name on the lock screen.
 * The echo canceller and noise suppressor go on, since the mic is open while
 * the reply plays.
 */
class ConversationService : LifecycleService() {

    private var job: Job? = null
    private var stateWatch: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> { finish(cancel = false, tell = true); return START_NOT_STICKY }
            ACTION_CANCEL -> { finish(cancel = true, tell = true); return START_NOT_STICKY }
            ACTION_DROP -> { finish(cancel = true, tell = false); return START_NOT_STICKY }
            ACTION_END -> { finish(cancel = false, tell = true); return START_NOT_STICKY }
        }
        if (job?.isActive == true) return START_NOT_STICKY

        val hf = intent?.getBooleanExtra(EXTRA_HANDS_FREE, false) == true
        // A foreground service started with startForegroundService must go
        // foreground even when it is about to refuse.
        startInForeground(hf, Conversation.state.value)
        val refuse = when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "no RECORD_AUDIO permission"
            DictationService.active.value -> "dictation is using the microphone"
            Conversation.gate.value != ConvProtocol.Gate.Ready -> "desktop not ready for conversation (${Conversation.gate.value})"
            hf && !Conversation.handsFreeAvailable.value -> "desktop does not speak conv-hf"
            else -> null
        }
        if (refuse != null || !Conversation.beginTake(hf)) {
            Log.w(TAG, "not starting: ${refuse ?: "send failed"}")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        _handsFree.value = hf
        _active.value = true
        job = lifecycleScope.launch(Dispatchers.IO) { record(hf) }
        if (hf) {
            // The notification follows the conversation: listening / thinking / speaking.
            stateWatch = lifecycleScope.launch {
                Conversation.state.collect { st ->
                    if (_handsFree.value) {
                        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                            .notify(NOTIF_ID, notification(true, st))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun builtinMic(): AudioDeviceInfo? =
        (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    private fun record(handsFree: Boolean) {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, FRAME_BYTES * 4),
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "AudioRecord refused: ${e.message}")
            lifecycleScope.launch { finish(cancel = true, tell = true) }
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "AudioRecord failed to initialize")
            rec.release()
            lifecycleScope.launch { finish(cancel = true, tell = true) }
            return
        }
        val mic = builtinMic()
        if (mic == null || !rec.setPreferredDevice(mic)) Log.w(TAG, "built-in mic not selectable; using the default input")
        // Hands-free hears the reply it is playing: cancel the echo, keep the noise down.
        val effects = if (handsFree) listOfNotNull(
            effect("echo canceller", AcousticEchoCanceler.isAvailable()) { AcousticEchoCanceler.create(rec.audioSessionId) },
            effect("noise suppressor", NoiseSuppressor.isAvailable()) { NoiseSuppressor.create(rec.audioSessionId) },
        ) else emptyList()
        rec.startRecording()
        val buf = ByteArray(FRAME_BYTES)
        val started = System.currentTimeMillis()
        try {
            while (lifecycleScope.isActive && job?.isActive == true) {
                var got = 0
                while (got < FRAME_BYTES) {
                    val n = rec.read(buf, got, FRAME_BYTES - got)
                    if (n <= 0) return
                    got += n
                }
                if (job?.isActive != true) return
                levelFlow.value = DictationService.rms(buf)
                Conversation.takeAudio(buf.copyOf())
                if (!handsFree && System.currentTimeMillis() - started > MAX_MS) {
                    Log.i(TAG, "take hit the length cap")
                    lifecycleScope.launch { finish(cancel = false, tell = true) }
                    return
                }
            }
        } finally {
            levelFlow.value = 0f
            runCatching { rec.stop() }
            effects.forEach { runCatching { it.release() } }
            rec.release()
        }
    }

    /** Create and enable one audio effect on the recorder's session; logs what it got. */
    private fun effect(name: String, available: Boolean, make: () -> AudioEffect?): AudioEffect? {
        if (!available) { Log.i(TAG, "$name: not available on this phone"); return null }
        val fx = runCatching { make() }.getOrNull()
        if (fx == null) { Log.w(TAG, "$name: could not be created"); return null }
        val ok = runCatching { fx.setEnabled(true) == AudioEffect.SUCCESS && fx.enabled }.getOrDefault(false)
        Log.i(TAG, "$name: ${if (ok) "enabled" else "NOT enabled"}")
        return fx
    }

    /**
     * [tell] = false when the link is gone or the desktop ended it: there is no
     * one to send `stop` / `end` to. Hands-free sends `end` for any told finish.
     */
    private fun finish(cancel: Boolean, tell: Boolean) {
        val wasRecording = job != null
        val hf = _handsFree.value
        job?.cancel()
        job = null
        stateWatch?.cancel()
        stateWatch = null
        if (wasRecording && tell) {
            if (hf) Conversation.endHandsFree() else Conversation.endTake(cancel)
        }
        _handsFree.value = false
        _active.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        job?.cancel()
        stateWatch?.cancel()
        _handsFree.value = false
        _active.value = false
        super.onDestroy()
    }

    private fun svc(code: Int, action: String) = PendingIntent.getService(
        this, code, Intent(this, ConversationService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Push-to-talk: "listening", with send / discard. Hands-free: "Hands-free
     * is listening", the live state as its text, ONE action, Stop. Private:
     * the lock screen gets a public version with the title and the state's
     * name only (no transcript, no error, no session).
     */
    private fun notification(handsFree: Boolean, state: ConvProtocol.State): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        Notifications.ensureChannels(this)
        fun base() = Notification.Builder(this, Notifications.CH_SAY)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setColor(Notifications.accent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (!handsFree) {
            return base()
                .setContentTitle(getString(R.string.notif_conv_listening))
                .setContentText(getString(R.string.notif_conv_body))
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, getString(R.string.conv_send), svc(1, ACTION_STOP)).build())
                .addAction(Notification.Action.Builder(null, getString(R.string.discard), svc(2, ACTION_CANCEL)).build())
                .build()
        }
        val title = getString(R.string.notif_conv_hf_title)
        val public = base()
            .setContentTitle(title)
            .setContentText(convStateText(this, TileGuard.redact(state)))
            .build()
        return base()
            .setContentTitle(title)
            .setContentText(convStateText(this, state))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .addAction(Notification.Action.Builder(null, getString(R.string.conv_hf_stop), svc(3, ACTION_END)).build())
            .build()
    }

    private fun startInForeground(handsFree: Boolean, state: ConvProtocol.State) {
        val n = notification(handsFree, state)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    companion object {
        private const val TAG = "ConversationTake"
        const val NOTIF_ID = 46
        const val ACTION_START = "com.lattice.app.CONV_START"
        const val ACTION_STOP = "com.lattice.app.CONV_STOP"
        const val ACTION_CANCEL = "com.lattice.app.CONV_CANCEL"
        /** End the take without telling the desktop (the link is gone). */
        const val ACTION_DROP = "com.lattice.app.CONV_DROP"
        /** End the hands-free conversation and tell the desktop (`conv end`). */
        const val ACTION_END = "com.lattice.app.CONV_END"
        /** ACTION_START extra: a hands-free conversation instead of a push-to-talk take. */
        const val EXTRA_HANDS_FREE = "hands_free"
        private const val RATE = 16_000
        /** 100 ms of 16 kHz mono s16 = 3200 bytes. */
        private const val FRAME_BYTES = RATE / 10 * 2
        private const val MAX_MS = 300_000L

        private val _active = MutableStateFlow(false)
        /** True while the microphone is open for a conversation take. */
        val active: StateFlow<Boolean> = _active.asStateFlow()

        private val levelFlow = MutableStateFlow(0f)
        /** RMS of the last 100 ms of the take, 0..1 (the strip's meter); 0 when the mic is closed. */
        val level: StateFlow<Float> = levelFlow.asStateFlow()

        private val _handsFree = MutableStateFlow(false)
        /** True while the open take is a hands-free conversation. */
        val handsFree: StateFlow<Boolean> = _handsFree.asStateFlow()
    }
}
