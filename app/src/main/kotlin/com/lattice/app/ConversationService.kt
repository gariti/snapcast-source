package com.lattice.app

import android.Manifest
import android.app.Notification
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
 */
class ConversationService : LifecycleService() {

    private var job: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> { finish(cancel = false, tell = true); return START_NOT_STICKY }
            ACTION_CANCEL -> { finish(cancel = true, tell = true); return START_NOT_STICKY }
            ACTION_DROP -> { finish(cancel = true, tell = false); return START_NOT_STICKY }
        }
        if (job?.isActive == true) return START_NOT_STICKY

        // A foreground service started with startForegroundService must go
        // foreground even when it is about to refuse.
        startInForeground()
        val refuse = when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> "no RECORD_AUDIO permission"
            DictationService.active.value -> "dictation is using the microphone"
            Conversation.gate.value != ConvProtocol.Gate.Ready -> "desktop not ready for conversation (${Conversation.gate.value})"
            else -> null
        }
        if (refuse != null || !Conversation.beginTake()) {
            Log.w(TAG, "not starting: ${refuse ?: "send failed"}")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        _active.value = true
        job = lifecycleScope.launch(Dispatchers.IO) { record() }
        return START_NOT_STICKY
    }

    private fun builtinMic(): AudioDeviceInfo? =
        (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    private fun record() {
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
                Conversation.takeAudio(buf.copyOf())
                if (System.currentTimeMillis() - started > MAX_MS) {
                    Log.i(TAG, "take hit the length cap")
                    lifecycleScope.launch { finish(cancel = false, tell = true) }
                    return
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }

    /** [tell] = false when the link is gone: there is no one to send `stop` to. */
    private fun finish(cancel: Boolean, tell: Boolean) {
        val wasRecording = job != null
        job?.cancel()
        job = null
        if (wasRecording && tell) Conversation.endTake(cancel)
        _active.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        job?.cancel()
        _active.value = false
        super.onDestroy()
    }

    private fun startInForeground() {
        fun svc(code: Int, action: String) = PendingIntent.getService(
            this, code, Intent(this, ConversationService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        Notifications.ensureChannels(this)
        val n = Notification.Builder(this, Notifications.CH_SAY)
            .setContentTitle(getString(R.string.notif_conv_listening))
            .setContentText(getString(R.string.notif_conv_body))
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setColor(Notifications.accent)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.conv_send), svc(1, ACTION_STOP)).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.discard), svc(2, ACTION_CANCEL)).build())
            .build()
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
        private const val RATE = 16_000
        /** 100 ms of 16 kHz mono s16 = 3200 bytes. */
        private const val FRAME_BYTES = RATE / 10 * 2
        private const val MAX_MS = 300_000L

        private val _active = MutableStateFlow(false)
        /** True while the microphone is open for a conversation take. */
        val active: StateFlow<Boolean> = _active.asStateFlow()
    }
}
