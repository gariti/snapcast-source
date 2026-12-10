package com.lattice.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.LinkedBlockingQueue

/**
 * Conversation mode, the phone side: push-to-talk into the focused Agent
 * Session on the desktop, and the desktop's spoken reply played here.
 *
 * The take is [ConversationService] (a microphone foreground service, the
 * built-in mic so a Bluetooth headset stays on A2DP); the reply is [Player]
 * (an AudioTrack fed from a queue on its own thread, so the link's reader
 * never waits on the speaker). The wire logic is [ConvProtocol].
 *
 * Hands-free (desktop cap `conv-hf`, the persisted switch [handsFree]): the
 * same button is a tap toggle, the mic stays open for the whole conversation
 * (also while the phone is locked), and the desktop decides where a take ends.
 *
 * Every conv / dicta frame goes through ONE ordered sender, so `hush` always
 * reaches the desktop before the `start` that follows it, and `start` before
 * the first audio.
 */
object Conversation {
    private const val TAG = "Conversation"
    /** How long the low-latency Wi-Fi lock outlives an idle / error state. */
    private const val WIFI_GRACE_MS = 5_000L

    // The APPLICATION context (attach takes applicationContext): no Activity leaks.
    @SuppressLint("StaticFieldLeak")
    private var app: Context? = null
    private var client: ControlChannelClient? = null
    private var jobs: List<Job> = emptyList()
    private var outbox: Channel<Map<String, Any?>>? = null
    private val utterances = ConvProtocol.Utterances()
    private var player: Player? = null

    private val _gate = MutableStateFlow(ConvProtocol.Gate.NotLinked)
    /** Whether the control may be shown and the tile may be active. */
    val gate: StateFlow<ConvProtocol.Gate> = _gate.asStateFlow()

    private val _handsFreeAvailable = MutableStateFlow(false)
    /** The desktop speaks hands-free (gate Ready + cap `conv-hf`): the switch is shown. */
    val handsFreeAvailable: StateFlow<Boolean> = _handsFreeAvailable.asStateFlow()

    private val _handsFree = MutableStateFlow(false)
    /** The user's switch (persisted). Only means anything while [handsFreeAvailable]. */
    val handsFree: StateFlow<Boolean> = _handsFree.asStateFlow()

    /** Would the button / tile start a hands-free conversation right now? */
    fun handsFreeMode(): Boolean = _handsFreeAvailable.value && _handsFree.value

    private val _state = MutableStateFlow<ConvProtocol.State>(ConvProtocol.State.Idle)
    /** What the desktop last said the conversation is doing. */
    val state: StateFlow<ConvProtocol.State> = _state.asStateFlow()

    private val _speaking = MutableStateFlow(false)
    /** True while a reply is coming out of this phone's speaker. */
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private var wifiLock: WifiManager.WifiLock? = null
    private var wifiRelease: Job? = null
    /** Lets the lock go after [ConvProtocol.WIFI_QUIET_MS] with no conv frame either way. */
    private var wifiQuiet: Job? = null
    /** elapsedRealtime of the last conv / say / saya / dicta frame, in or out. */
    @Volatile private var lastFrameAt = 0L
    private var scope: CoroutineScope? = null

    fun attach(context: Context, c: ControlChannelClient, s: CoroutineScope) {
        detach()
        val ctx = context.applicationContext
        app = ctx
        client = c
        scope = s
        _handsFree.value = Prefs.of(ctx).getBoolean(Prefs.KEY_CONV_HANDS_FREE, false)
        player = Player(ctx).also { it.start() }
        val box = Channel<Map<String, Any?>>(Channel.UNLIMITED)
        outbox = box
        jobs = listOf(
            s.launch(Dispatchers.IO) { for (m in box) c.send(m) },
            s.launch(Dispatchers.Default) {
                combine(c.state, c.bridgeUp) { st, up ->
                    val conn = st as? ControlChannelClient.LinkState.Connected
                    val caps = conn?.caps ?: emptySet()
                    val g = ConvProtocol.gate(conn != null, conn?.proto ?: 0L, up, caps)
                    g to ConvProtocol.handsFreeAvailable(g, caps)
                }.collect { (g, hf) ->
                    val was = _gate.value
                    _gate.value = g
                    _handsFreeAvailable.value = hf
                    if (g != ConvProtocol.Gate.Ready && was == ConvProtocol.Gate.Ready) {
                        Log.i(TAG, "link gone ($g): ending the conversation here")
                        endLocally()
                    } else if (!hf && ConversationService.handsFree.value) {
                        Log.i(TAG, "desktop no longer speaks conv-hf: ending hands-free here")
                        endLocally()
                    }
                }
            },
            s.launch(Dispatchers.Default) {
                c.messages.collect { msg ->
                    val t = msg["t"]
                    if (t != "conv" && t != "say" && t != "saya") return@collect
                    lastFrameAt = SystemClock.elapsedRealtime()
                    if (t == "conv" && msg["op"] == "invite") { onInvite(msg); return@collect }
                    for (e in synchronized(utterances) { utterances.handle(msg) }) on(e)
                }
            },
        )
    }

    fun detach() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        outbox?.close()
        outbox = null
        endLocally()
        player?.quit()
        player = null
        client = null
        _gate.value = ConvProtocol.Gate.NotLinked
        _handsFreeAvailable.value = false
    }

    private fun on(e: ConvProtocol.Event) {
        when (e) {
            is ConvProtocol.Event.StateChanged -> {
                _state.value = e.state
                if (e.state is ConvProtocol.State.Idle || e.state is ConvProtocol.State.Error) scheduleWifiRelease()
                else cancelWifiRelease()
            }
            is ConvProtocol.Event.Begin -> player?.begin(e.id)
            is ConvProtocol.Event.Audio -> player?.data(e.pcm)
            is ConvProtocol.Event.End -> player?.end(e.id)
            is ConvProtocol.Event.Barge -> {
                // Utterances already forgot the current id; silence what is queued. No hush back.
                Log.i(TAG, "barge: the desktop heard the user over the reply")
                player?.stopNow()
            }
            is ConvProtocol.Event.Ended -> {
                Log.i(TAG, "hands-free ended on the desktop (${e.reason})")
                // the desk ended it, or withdrew an invite not yet answered
                withdrawInvite()
                // Close the mic, tell no one; the player keeps going for the goodbye / summary.
                dropTake()
                if (_state.value is ConvProtocol.State.Listening) _state.value = ConvProtocol.State.Idle
                scheduleWifiRelease()
            }
        }
    }

    /** Queue one frame for the desktop — only ever while the gate is open. */
    private fun send(msg: Map<String, Any?>): Boolean {
        if (_gate.value != ConvProtocol.Gate.Ready) return false
        return (outbox?.trySend(msg)?.isSuccess == true).also { if (it) lastFrameAt = SystemClock.elapsedRealtime() }
    }

    // ---- the take (called by ConversationService) -----------------------------

    /**
     * Push-to-talk down: barge in on a reply if one is playing, then start.
     * Hands-free: start without a hush (the desktop barges on speech itself).
     */
    internal fun beginTake(handsFree: Boolean): Boolean {
        if (_gate.value != ConvProtocol.Gate.Ready) return false
        if (handsFree && !_handsFreeAvailable.value) return false
        if (!handsFree && (_speaking.value || _state.value is ConvProtocol.State.Speaking)) hush()
        acquireWifi()
        val hint = ConvProtocol.sessionHint(Link.desk.value.windows)
        val to = target
        Log.i(TAG, "conv start${if (handsFree) " hands-free" else ""} (session: ${to?.let { "${it.b}/${it.s}" } ?: "hint ${hint ?: "none"}"})")
        _state.value = ConvProtocol.State.Listening
        return send(ConvProtocol.startFrame(hint, handsFree, to?.b, to?.s))
    }

    internal fun takeAudio(pcm: ByteArray) { send(ConvProtocol.audioFrame(pcm)) }

    internal fun endTake(cancel: Boolean) {
        send(ConvProtocol.opFrame(if (cancel) "cancel" else "stop"))
        if (cancel) {
            _state.value = ConvProtocol.State.Idle
            scheduleWifiRelease()
        }
    }

    /** Hands-free off from this side: tell the desktop; the mic is already closed. */
    internal fun endHandsFree() {
        if (_handsFreeAvailable.value) send(ConvProtocol.endFrame())
        _state.value = ConvProtocol.State.Idle
        scheduleWifiRelease()
    }

    /** Stop the desktop speaking and silence this phone now. */
    fun hush() {
        synchronized(utterances) { utterances.hush() }
        player?.stopNow()
        send(ConvProtocol.opFrame("hush"))
    }

    // ---- verbs for the tile and the button ------------------------------------

    /**
     * The Agent Session a conversation started from a session page belongs to
     * (cap `sess`): `conv start` names it outright. Null = the desk's focused
     * session (the tile with no page, as before).
     */
    @Volatile var target: SessProtocol.Key? = null

    /** A session page's waveform: converse with [key], hands-free when the desk speaks it. */
    fun talkTo(context: Context, key: SessProtocol.Key) {
        target = key
        talk(context)
    }

    /** Press (or, hands-free, the Start tap): start a take. No-op unless the gate is open. */
    fun talk(context: Context) {
        if (_gate.value != ConvProtocol.Gate.Ready || ConversationService.active.value) return
        val a = context.applicationContext
        a.startForegroundService(
            Intent(a, ConversationService::class.java)
                .setAction(ConversationService.ACTION_START)
                .putExtra(ConversationService.EXTRA_HANDS_FREE, handsFreeMode())
        )
    }

    /** End the hands-free conversation (the End tap, the tile, the switch). */
    fun end(context: Context) {
        val a = context.applicationContext
        runCatching {
            a.startService(Intent(a, ConversationService::class.java).setAction(ConversationService.ACTION_END))
        }.onFailure { Log.w(TAG, "end: ${it.message}") }
    }

    /** The Hands-free switch. Persisted; flipping it while a hands-free conversation runs ends it. */
    fun setHandsFree(context: Context, on: Boolean) {
        if (_handsFree.value == on) return
        _handsFree.value = on
        Prefs.of(context).edit().putBoolean(Prefs.KEY_CONV_HANDS_FREE, on).apply()
        Log.i(TAG, "hands-free switch ${if (on) "on" else "off"}")
        if (ConversationService.handsFree.value) end(context)
    }

    /** Release: send the take (or throw it away). */
    fun release(context: Context, cancel: Boolean) {
        val a = context.applicationContext
        // Sent even when the take is not marked active yet: a press released
        // before the service came up must still cancel it (intents arrive in order).
        runCatching {
            a.startService(
                Intent(a, ConversationService::class.java)
                    .setAction(if (cancel) ConversationService.ACTION_CANCEL else ConversationService.ACTION_STOP)
            )
        }.onFailure { Log.w(TAG, "release: ${it.message}") }
    }

    /** The tile's tap (and the hands-free button): start; send the take; or end hands-free. */
    fun toggle(context: Context) {
        when {
            ConversationService.handsFree.value -> end(context)
            ConversationService.active.value -> release(context, cancel = false)
            else -> talk(context)
        }
    }

    /** Close the mic without sending anything (the desktop ended it, or the link is gone). */
    private fun dropTake() {
        app?.let { a -> if (ConversationService.active.value) a.startService(Intent(a, ConversationService::class.java).setAction(ConversationService.ACTION_DROP)) }
    }

    /** Link lost or service gone: drop the take, the reply and the Wi-Fi lock, send nothing. */
    private fun endLocally() {
        dropTake()
        synchronized(utterances) { utterances.reset() }
        player?.stopNow()
        _state.value = ConvProtocol.State.Idle
        cancelWifiRelease()
        releaseWifi()
    }

    // ---- started from the desk (cap `conv-invite`) ------------------------------

    /** The invite the heads-up is showing (one at a time; a new one replaces it). */
    @Volatile private var invite: ConvProtocol.Invite? = null

    /** An activity of ours is in front (not merely a foreground service): Android lets it open the mic. */
    private fun inFront(): Boolean {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun onInvite(msg: Map<String, Any?>) {
        val a = app ?: return
        val inv = ConvProtocol.parseInvite(msg) ?: run { Log.w(TAG, "invite: not a well-formed invite; ignored"); return }
        val mic = androidx.core.content.ContextCompat.checkSelfPermission(a, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val front = inFront()
        val d = ConvProtocol.decideInvite(
            inv, _gate.value, _handsFreeAvailable.value, mic, DictationService.active.value,
            front, ConversationService.active.value, ConversationService.handsFree.value, target,
        )
        Log.i(TAG, "invite ${inv.mode} ${inv.b}/${inv.s} (in front: $front): $d")
        when (d) {
            is ConvProtocol.InviteDecision.Refuse -> send(ConvProtocol.inviteAnswer(inv, "refused", d.reason))
            ConvProtocol.InviteDecision.AlreadyOn -> send(ConvProtocol.inviteAnswer(inv, "started"))
            ConvProtocol.InviteDecision.Start -> {
                withdrawInvite()
                startInvited(a, inv)
            }
            ConvProtocol.InviteDecision.Ask -> {
                invite = inv
                if (InviteNotice.show(a, inv, sessionTitle(inv))) send(ConvProtocol.inviteAnswer(inv, "waiting"))
                else {
                    invite = null
                    send(ConvProtocol.inviteAnswer(inv, "refused", "notifications are off"))
                }
            }
        }
    }

    private fun sessionTitle(inv: ConvProtocol.Invite): String =
        Link.sessions.brokers.value.firstOrNull { it.b == inv.b }?.sessions
            ?.firstOrNull { it.name == inv.s }?.title?.takeIf { it.isNotBlank() } ?: inv.s

    /** Open the mic for [inv] and tell the desk. The caller has the app in front. */
    private fun startInvited(context: Context, inv: ConvProtocol.Invite) {
        val a = context.applicationContext
        target = inv.key
        send(ConvProtocol.inviteAnswer(inv, "started"))
        a.startForegroundService(
            Intent(a, ConversationService::class.java)
                .setAction(ConversationService.ACTION_START)
                .putExtra(ConversationService.EXTRA_HANDS_FREE, inv.handsFree)
        )
    }

    /**
     * The heads-up's Start, from [InviteActivity] (in front, so the mic may
     * open). A conversation already on (another session) ends first: the
     * desk asked for this one.
     */
    internal fun acceptInvite(context: Context) {
        val inv = invite ?: run { Log.i(TAG, "invite Start: nothing pending (withdrawn or expired)"); return }
        invite = null
        InviteNotice.cancel(context)
        if (_gate.value != ConvProtocol.Gate.Ready) { Log.w(TAG, "invite Start: link gone"); return }
        if (!ConversationService.active.value) { startInvited(context, inv); return }
        Log.i(TAG, "invite Start: moving the conversation to ${inv.b}/${inv.s}")
        if (ConversationService.handsFree.value) end(context) else release(context, cancel = true)
        scope?.launch {
            // the service stops on the main thread; start the new one after it has
            var waited = 0
            while (ConversationService.active.value && waited < 2_000) { delay(50); waited += 50 }
            startInvited(context, inv)
        }
    }

    /** Not now (the heads-up's ×, or swiped away). */
    internal fun declineInvite(context: Context) {
        val inv = invite ?: return
        invite = null
        InviteNotice.cancel(context)
        Log.i(TAG, "invite declined")
        send(ConvProtocol.inviteAnswer(inv, "refused", "declined"))
    }

    /** The desk withdrew it (or ended the conversation): the heads-up goes, nothing is sent. */
    private fun withdrawInvite() {
        if (invite == null) return
        invite = null
        app?.let { InviteNotice.cancel(it) }
    }

    // ---- Wi-Fi: low latency for the life of a conversation ------------------

    @SuppressLint("WakelockTimeout")
    @Synchronized private fun acquireWifi() {
        cancelWifiRelease()
        val a = app ?: return
        val lock = wifiLock ?: runCatching {
            (a.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "lattice:conversation")
                .apply { setReferenceCounted(false) }
        }.getOrNull()?.also { wifiLock = it } ?: return
        if (!lock.isHeld) runCatching { lock.acquire() }.onFailure { Log.w(TAG, "wifi lock: ${it.message}") }
        lastFrameAt = SystemClock.elapsedRealtime()
        if (wifiQuiet?.isActive != true) {
            wifiQuiet = scope?.launch {
                while (true) {
                    val left = ConvProtocol.wifiQuietLeft(lastFrameAt, SystemClock.elapsedRealtime())
                    if (left <= 0) {
                        Log.i(TAG, "no conv frames for ${ConvProtocol.WIFI_QUIET_MS / 1000} s: releasing the Wi-Fi lock")
                        releaseWifi()
                        break
                    }
                    delay(left)
                }
            }
        }
    }

    @Synchronized private fun releaseWifi() {
        wifiQuiet?.cancel()
        wifiQuiet = null
        wifiLock?.let { if (it.isHeld) runCatching { it.release() } }
    }

    @Synchronized private fun scheduleWifiRelease() {
        cancelWifiRelease()
        val s = scope ?: return releaseWifi()
        wifiRelease = s.launch {
            delay(WIFI_GRACE_MS)
            if (!ConversationService.active.value && !_speaking.value) releaseWifi()
        }
    }

    @Synchronized private fun cancelWifiRelease() {
        wifiRelease?.cancel()
        wifiRelease = null
    }

    // ---- the reply's speaker ---------------------------------------------------

    /**
     * Plays s16le 24 kHz mono utterances. The network side only enqueues; the
     * writing, the drain and the audio focus live on this thread. A [stopNow]
     * bumps the generation, so anything queued before it is dropped unplayed.
     */
    private class Player(ctx: Context) {
        private sealed class Cmd(val gen: Int) {
            class Begin(gen: Int) : Cmd(gen)
            class Data(gen: Int, val pcm: ByteArray) : Cmd(gen)
            class End(gen: Int) : Cmd(gen)
            class Release(gen: Int) : Cmd(gen)
            class Quit : Cmd(-1)
        }

        private val queue = LinkedBlockingQueue<Cmd>()
        @Volatile private var gen = 0
        private val lock = Any()
        private var track: AudioTrack? = null
        private var written = 0L
        private var focus: AudioFocusRequest? = null
        private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        private val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        private var thread: Thread? = null

        fun start() {
            thread = Thread({ loop() }, "conv-player").apply { isDaemon = true; start() }
        }

        fun begin(@Suppress("UNUSED_PARAMETER") id: Long) { queue.put(Cmd.Begin(gen)) }
        fun data(pcm: ByteArray) { queue.put(Cmd.Data(gen, pcm)) }
        fun end(@Suppress("UNUSED_PARAMETER") id: Long) { queue.put(Cmd.End(gen)) }

        fun stopNow() {
            gen++
            queue.clear()
            synchronized(lock) { track?.let { runCatching { it.pause(); it.flush() } } }
            queue.put(Cmd.Release(gen))
        }

        fun quit() {
            stopNow()
            queue.put(Cmd.Quit())
        }

        private fun loop() {
            while (true) {
                val c = try { queue.take() } catch (_: InterruptedException) { return }
                if (c is Cmd.Quit) { teardown(); return }
                if (c is Cmd.Release) { teardown(); continue }
                if (c.gen != gen) continue
                try {
                    when (c) {
                        is Cmd.Begin -> open()
                        is Cmd.Data -> {
                            val t = synchronized(lock) { track } ?: open() ?: continue
                            val n = t.write(c.pcm, 0, c.pcm.size, AudioTrack.WRITE_BLOCKING)
                            if (n > 0) written += n / 2
                        }
                        is Cmd.End -> {
                            drain(c.gen)
                            // Another utterance already queued (an earcon then the
                            // summary): keep the track and the focus for it.
                            if (queue.peek() !is Cmd.Begin) teardown()
                        }
                        else -> {}
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "player: ${e.message}")
                    teardown()
                }
            }
        }

        private fun open(): AudioTrack? {
            synchronized(lock) { track }?.let { return it }
            val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(min, FRAME_BYTES * 3))
                .build()
            if (t.state != AudioTrack.STATE_INITIALIZED) { t.release(); return null }
            // Full transient focus, not MAY_DUCK: the music PAUSES while a reply
            // plays and resumes after (the user, 2026-12-09: ducked music under
            // the reply sounded worse and cut in and out). Focus is kept across
            // back-to-back utterances (Cmd.End above), so one reply is one pause.
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        // A call or another app took the speaker: stop, and stop the desktop too.
                        Log.i(TAG, "audio focus lost ($change): hush")
                        Conversation.hush()
                    }
                }
                .build()
            audio.requestAudioFocus(req)
            focus = req
            written = 0L
            t.play()
            synchronized(lock) { track = t }
            _speaking.value = true
            return t
        }

        /** Wait until what was written has come out of the speaker (bounded). */
        private fun drain(g: Int) {
            val t = synchronized(lock) { track } ?: return
            val deadline = System.currentTimeMillis() + (written * 1000 / RATE) + 1_000
            while (g == gen && System.currentTimeMillis() < deadline) {
                val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                if (head >= written) break
                Thread.sleep(20)
            }
        }

        private fun teardown() {
            val t = synchronized(lock) { track.also { track = null } }
            t?.let { runCatching { it.stop() }; it.release() }
            focus?.let { audio.abandonAudioFocusRequest(it) }
            focus = null
            written = 0L
            if (_speaking.value) {
                _speaking.value = false
                // The reply is done here; let the Wi-Fi lock follow the desktop's state.
                val st = _state.value
                if (st is ConvProtocol.State.Idle || st is ConvProtocol.State.Error) scheduleWifiRelease()
            }
        }

        companion object {
            const val RATE = 24_000
            /** 100 ms of 24 kHz mono s16. */
            const val FRAME_BYTES = RATE / 10 * 2
        }
    }
}

/**
 * The heads-up "Talk to <session> here?" with two icon buttons: × (not now)
 * and the waveform (Start, rightmost). Icons with their names as content
 * descriptions, no words on buttons. Start opens [InviteActivity]: a tap on
 * a notification that opens an activity puts the app in front (Android 14
 * starts a microphone foreground service only then) and, on a locked phone,
 * asks for the unlock first, as the tile does.
 */
internal object InviteNotice {
    const val NOTIF_ID = 47
    const val CH_INVITE = "conv-invite"
    /** A little under the desk's 90 s: the heads-up never outlives the desk's wait. */
    private const val TTL_MS = 85_000L

    fun show(context: Context, inv: ConvProtocol.Invite, title: String): Boolean {
        val mgr = context.getSystemService(android.app.NotificationManager::class.java)
        if (!mgr.areNotificationsEnabled()) return false
        if (mgr.getNotificationChannel(CH_INVITE) == null) mgr.createNotificationChannel(
            android.app.NotificationChannel(
                CH_INVITE, context.getString(R.string.notif_channel_conv_invite), android.app.NotificationManager.IMPORTANCE_HIGH,
            ).apply { setShowBadge(false) }
        )
        if (mgr.getNotificationChannel(CH_INVITE)?.importance == android.app.NotificationManager.IMPORTANCE_NONE) return false
        val flags = android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        val start = android.app.PendingIntent.getActivity(
            context, 40, Intent(context, InviteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags,
        )
        val decline = android.app.PendingIntent.getBroadcast(
            context, 41, Intent(context, InviteDeclineReceiver::class.java), flags,
        )
        val label = context.getString(R.string.conv_invite_title, title)
        fun view() = android.widget.RemoteViews(context.packageName, R.layout.notif_conv_invite).apply {
            setTextViewText(R.id.invite_title, label)
            setOnClickPendingIntent(R.id.invite_start, start)
            setOnClickPendingIntent(R.id.invite_decline, decline)
            setContentDescription(R.id.invite_start, context.getString(R.string.conv_invite_start_a11y))
            setContentDescription(R.id.invite_decline, context.getString(R.string.conv_invite_decline_a11y))
            setInt(R.id.invite_start, "setColorFilter", Notifications.accent)
        }
        val public = android.app.Notification.Builder(context, CH_INVITE)
            .setSmallIcon(R.drawable.ic_stat_waveform)
            .setContentTitle(context.getString(R.string.conv_invite_public))
            .build()
        val n = android.app.Notification.Builder(context, CH_INVITE)
            .setSmallIcon(R.drawable.ic_stat_waveform)
            .setColor(Notifications.accent)
            .setContentTitle(label)
            .setStyle(android.app.Notification.DecoratedCustomViewStyle())
            .setCustomContentView(view())
            .setCustomHeadsUpContentView(view())
            .setCategory(android.app.Notification.CATEGORY_CALL)
            .setVisibility(android.app.Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setDeleteIntent(decline)
            .setTimeoutAfter(TTL_MS)
            .setAutoCancel(true)
            .build()
        return runCatching { mgr.notify(NOTIF_ID, n); true }.getOrElse { Log.w("Conversation", "invite notice: ${it.message}"); false }
    }

    fun cancel(context: Context) {
        context.getSystemService(android.app.NotificationManager::class.java).cancel(NOTIF_ID)
    }
}

/** The heads-up's Start. Not exported, no UI: in front for a moment, opens the mic, gone. */
class InviteActivity : android.app.Activity() {
    override fun onResume() {
        super.onResume()
        // onResume, not onCreate: the app counts as in front once it is resumed.
        Conversation.acceptInvite(this)
        finish()
    }
}

/** The heads-up's × and its swipe-away: "not now" to the desk. */
class InviteDeclineReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Conversation.declineInvite(context)
    }
}
