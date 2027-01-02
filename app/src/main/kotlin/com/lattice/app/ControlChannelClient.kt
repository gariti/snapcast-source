package com.lattice.app

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The phone side of the "slink" control channel — ONE length-prefixed CBOR TCP
 * connection to the desktop's phone-link daemon (port 4906) that replaces the
 * legacy control-plane UDP zoo (4902 beacon / 4903 now-playing, both gone since
 * 1.2.0; 4904 commands).
 *
 * Framing: 4-byte big-endian length + definite-length CBOR map with text
 * keys; the "t" key is the message type. The cap is 4096 until a proto-2
 * session is authenticated, then 256 KiB. Unknown types are ignored on both
 * sides (version tolerance).
 *
 * Handshake (mutual auth on the QR-pairing PSK — see PairingCrypto):
 *   1. we send    {t:"hello", proto:1, device, app, caps, nonce(16B)}
 *   2. they send  {t:"hello", proto, caps, nonce(16B),
 *                  proof=HMAC(psk, "slink-srv"||our nonce)}   — we VERIFY
 *   3. we send    {t:"auth",  proof=HMAC(psk, "slink-cli"||their nonce)}
 *   4. they send  {t:"ready"}
 *
 * A device-paired desk (a v=2 pair link) skips the PSK entirely: proto 3, the
 * desk proves its pinned key, the phone signs with its own keystore key
 * ([DeviceProto], [DeviceCredential]). After `ready` it is proto 2 exactly.
 *
 * Presence on the desktop is derived from THIS connection being up — there is
 * no periodic beacon. Media / now-playing changes are pushed as events (send*
 * methods, deduped per connection); a dead desktop is noticed via send failure
 * or read EOF and the client reconnects with capped exponential backoff, cut
 * short by any network change (see NetworkMonitor) so a VPN or Wi-Fi coming
 * back re-dials at once instead of sitting out the rest of a 5-minute sleep.
 *
 * Reconnects RACE every known address of the desktop (see [LinkHosts] and
 * [connectFirstOf]) instead of trusting one: tailnet name and LAN IP are dialled
 * together and whichever completes the handshake first wins. So the link
 * survives the tunnel dropping while at home, survives leaving the house on
 * cellular, and needs no notion of "which network am I on" — it re-decides on
 * every reconnect.
 *
 * Battery notes: zero idle traffic from the app (the desktop's kernel-level
 * TCP keepalive probes are answered by OUR kernel without waking us). While
 * the phone deep-dozes, probes go unanswered and the desktop correctly marks
 * the phone absent.
 *
 * Fail-closed: no PSK and no device pairing -> we never connect (the channel
 * would be unauthenticated).
 */
class ControlChannelClient(
    context: Context,
    private val scope: CoroutineScope,
    hosts: List<String>,
    private val port: Int,
    private val normalizedPsk: String,
    /**
     * The music desk's link ([MusicDesk]): offers proto 1 and only
     * [MusicDesk.CAPS], and acts on media commands alone.
     */
    private val mediaOnly: Boolean = false,
    /**
     * Set when the desk is device-paired ([DevicePairing]): the proto-3
     * handshake replaces the PSK one, and [normalizedPsk] is ignored.
     */
    private val device: DeviceCredential? = null,
) {
    /** This phone's key for a device-paired desk. Every call may touch the keystore (blocking). */
    interface DeviceCredential {
        /** The desk's pinned key id. */
        val hk: String
        /** This phone's device key id. */
        val kid: String
        /** The one-time code while it is still pending (first link after scanning), else null. */
        fun pendingCode(): String?
        fun publicKey(): ByteArray
        fun sign(payload: ByteArray): ByteArray
        /** The desk said ready on [host]; [usedCode] when this link spent the one-time code. */
        fun onReady(host: String, usedCode: Boolean)
        fun onRefused(refusal: DeviceProto.Refusal, host: String)
    }

    private val deviceMode = device != null && !mediaOnly
    private val myProto: Long = if (mediaOnly) 1L else if (deviceMode) DeviceProto.PROTO else PROTO_VERSION
    private val myCaps: List<String> = if (mediaOnly) MusicDesk.CAPS else CLIENT_CAPS

    // Application context: the reference is held for the life of the reconnect
    // loop, which is longer than any single onStartCommand.
    private val appContext = context.applicationContext

    /** Every address the desktop may answer on, in head-start order. */
    private val hosts = hosts.map { it.trim() }.filter { it.isNotBlank() }.distinct()

    /**
     * The address that last completed a handshake, tried first on the next
     * reconnect so the usual case ends the race before a second socket opens.
     * Deliberately in-memory and deliberately cleared on any network change —
     * after a route change it is precisely the address most likely to be wrong.
     */
    @Volatile
    private var lastGood: String? = null

    /** The desk address that answered; null before the first link. */
    val linkedHost: String? get() = lastGood

    sealed class LinkState {
        data object Disconnected : LinkState()
        data object Connecting : LinkState()
        data class Connected(val proto: Long, val caps: Set<String>) : LinkState()
    }

    private val _state = MutableStateFlow<LinkState>(LinkState.Disconnected)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private var job: Job? = null

    // Guarded by writeMutex: the socket writer + last-sent dedupe state.
    private val writeMutex = Mutex()
    private var output: DataOutputStream? = null
    private var lastMedia: Pair<Boolean, Int>? = null
    private var lastNp: List<Any?>? = null
    /** Timing of the last np frame SENT, at its send time; see [PlaybackClock]. */
    private var lastNpTiming: PlaybackClock.Timing? = null

    /** Last resolved artwork, keyed by the URI it came from. */
    private var artCache: ArtCacheEntry? = null

    /**
     * One [resolveArt] result. A FAILURE is remembered too — re-reading a
     * provider that just refused us on every now-playing tick would be the
     * stall the cache exists to prevent — but only until [ART_RETRY_MS], so a
     * transient miss cannot disable cover art for the life of the process.
     */
    private class ArtCacheEntry(val uri: String, val art: ArtLoader.Art?, val atMs: Long)

    /** Art keys already shipped on THIS connection; cleared on disconnect. */
    private val sentArtKeys = mutableSetOf<String>()

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) { runLoop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        closeSocket()
        _state.value = LinkState.Disconnected
    }

    /** Push a media state change. No-op (true) when unchanged or disconnected. */
    suspend fun sendMedia(isPlaying: Boolean, sessionCount: Int): Boolean {
        if (_state.value !is LinkState.Connected) return false
        return writeMutex.withLock {
            val key = Pair(isPlaying, sessionCount)
            if (lastMedia == key) return@withLock true
            val ok = writeFrameLocked(
                mapOf("t" to "media", "playing" to isPlaying, "sessions" to sessionCount.toLong())
            )
            if (ok) lastMedia = key
            ok
        }
    }

    /** Push a now-playing change. Deduped on the visible fields. */
    suspend fun sendNowPlaying(s: MediaSessionListener.State): Boolean {
        if (_state.value !is LinkState.Connected) return false

        // Resolve device-local artwork BEFORE taking the write lock: reading the
        // provider and possibly re-encoding a JPEG is slow, and stalling every
        // other frame behind it would make the link look wedged. Remote (http)
        // art resolves to null here — the desktop fetches those URLs itself.
        val art = resolveArt(s.artUri)

        return writeMutex.withLock {
            val key = listOf(
                s.isPlaying, s.title, s.artist, s.app, s.artUri,
                s.volumePercent, s.volumeControllable, s.volumeRemote,
            )
            // Position as of NOW (the desktop stamps the frame on receipt).
            val timing = (s.timing ?: NO_TIMING).let {
                PlaybackClock.at(it, SystemClock.elapsedRealtime())
            }
            if (lastNp == key && !PlaybackClock.changed(lastNpTiming, timing)) return@withLock true
            val ok = writeFrameLocked(
                mapOf(
                    "t" to "np",
                    "playing" to s.isPlaying,
                    "title" to s.title.take(MAX_STR),
                    "artist" to s.artist.take(MAX_STR),
                    "app" to s.app.take(MAX_STR),
                    "art" to s.artUri.take(MAX_URL),
                    // Content hash of the blob that follows. The desktop keys its
                    // art cache on this, so an unchanged cover costs one string.
                    "artkey" to (art?.key ?: ""),
                    "vol" to s.volumePercent.coerceIn(0, 100).toLong(),
                    "ctl" to s.volumeControllable,
                    "remote" to s.volumeRemote,
                    // Older daemons ignore these four keys.
                    "dur" to timing.durMs,
                    "pos" to timing.posMs,
                    "spd" to timing.speed.toDouble(),
                    "seek" to timing.canSeek,
                )
            )
            if (ok) {
                lastNp = key
                lastNpTiming = timing
            }
            // Ship the bytes after the np frame so the desktop already knows which
            // key it is waiting for. Once per key per connection — the desktop
            // caches to disk, and a reconnect re-sends (cheap, and far simpler
            // than negotiating what the other side still has).
            if (ok && art != null && sentArtKeys.add(art.key)) {
                if (!sendArtLocked(art)) sentArtKeys.remove(art.key)
            }
            ok
        }
    }

    /**
     * Load artwork for [uri], reusing the last result when the URI is unchanged.
     * Without this cache every now-playing tick (position, volume…) would re-read
     * and re-hash the same cover.
     */
    private fun resolveArt(uri: String): ArtLoader.Art? {
        if (!ArtLoader.isLocal(uri)) return null
        val now = SystemClock.elapsedRealtime()
        artCache?.let { hit ->
            // A hit is good forever; a miss only until the retry window closes.
            // Podcast Addict writes its artwork cache asynchronously, so the
            // first read of a URI for a freshly-opened episode can legitimately
            // fail microseconds before the file appears.
            if (hit.uri == uri && (hit.art != null || now - hit.atMs < ART_RETRY_MS)) {
                return hit.art
            }
        }
        val art = ArtLoader.load(appContext, uri)
        if (art == null) Log.w(TAG, "no artwork for $uri (retrying in ${ART_RETRY_MS}ms)")
        artCache = ArtCacheEntry(uri, art, now)
        return art
    }

    /**
     * Send artwork as `{t:"art", key, i, n, d}` chunks. Caller must hold the write
     * lock. Chunked rather than sent whole because MAX_FRAME is a deliberate
     * anti-DoS bound on both ends — raising it for one bulk payload would weaken
     * every other frame's guarantee.
     */
    private fun sendArtLocked(art: ArtLoader.Art): Boolean {
        val total = (art.bytes.size + ART_CHUNK - 1) / ART_CHUNK
        if (total <= 0 || total > ART_MAX_CHUNKS) {
            Log.w(TAG, "art ${art.key} needs $total chunks, refusing")
            return false
        }
        for (i in 0 until total) {
            val from = i * ART_CHUNK
            val to = minOf(from + ART_CHUNK, art.bytes.size)
            val ok = writeFrameLocked(
                mapOf(
                    "t" to "art",
                    "key" to art.key,
                    "i" to i.toLong(),
                    "n" to total.toLong(),
                    "d" to art.bytes.copyOfRange(from, to),
                )
            )
            if (!ok) {
                Log.w(TAG, "art ${art.key} send failed at chunk $i/$total")
                return false
            }
        }
        Log.i(TAG, "sent art ${art.key} (${art.bytes.size}B in $total chunks)")
        return true
    }

    // ---- connection loop --------------------------------------------------

    private suspend fun runLoop() {
        if (normalizedPsk.isEmpty() && !deviceMode) {
            Log.w(TAG, "no pairing code and no device pairing — control channel disabled (fail closed)")
            _state.value = LinkState.Disconnected
            return
        }
        if (hosts.isEmpty()) {
            Log.w(TAG, "no desktop address configured — control channel disabled")
            _state.value = LinkState.Disconnected
            return
        }
        // Wake on network changes as well as on the timer. Without this the loop
        // is blind to the one event that most often makes a dead route work —
        // the VPN carrying the desktop coming back up — and sits out the rest of
        // a backoff that may already be at its 5-minute ceiling.
        val network = NetworkMonitor.subscribe(appContext)
        try {
            var backoffMs = INITIAL_BACKOFF_MS
            while (scope.isActive && job?.isActive == true) {
                _state.value = LinkState.Connecting
                val connectedAt = System.currentTimeMillis()
                // Anything that changed before this attempt is already baked into
                // it; only a change from here on justifies cutting the wait short.
                network.drainPending()
                var forgotten = false
                try {
                    runSession(connectFirstOf(candidates()))
                } catch (e: DeviceProto.DeskRefused) {
                    Log.w(TAG, "desk refused this phone: ${e.message}")
                    forgotten = e.refusal == DeviceProto.Refusal.UnknownDevice
                } catch (e: Exception) {
                    Log.i(TAG, "link down: ${e.message}")
                } finally {
                    closeSocket()
                    _state.value = LinkState.Disconnected
                }
                if (forgotten) {
                    // The desk no longer knows this phone's key: only a new
                    // pairing code helps (scanning one restarts this client).
                    // Ask again rarely, and not on every network change.
                    delay(FORGOTTEN_BACKOFF_MS)
                    backoffMs = MAX_BACKOFF_MS
                    continue
                }
                // A connection that lived a while proves the path works — reset
                // backoff so a blip reconnects fast. Repeated instant failures
                // back off up to 5 min (radio-friendly while out of reach).
                backoffMs =
                    if (System.currentTimeMillis() - connectedAt > STABLE_CONNECTION_MS)
                        INITIAL_BACKOFF_MS
                    else (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
                if (network.awaitChange(backoffMs)) {
                    // New route: the old backoff was measuring a path that no
                    // longer exists, so start over from the short interval — and
                    // re-race blind, since the winner of the last race was picked
                    // on a network we may no longer be on.
                    Log.i(TAG, "network changed — retrying link now")
                    lastGood = null
                    backoffMs = INITIAL_BACKOFF_MS
                }
            }
        } finally {
            network.close()
        }
    }

    /** A handshaken, authenticated connection to one specific address. */
    private class Session(
        val host: String,
        val socket: Socket,
        val input: DataInputStream,
        val output: DataOutputStream,
        val proto: Long,
        val caps: Set<String>,
        /** The desk's hello nonce on this connection; see [linkNonce]. */
        val linkNonce: ByteArray,
    )

    /** Dial order: whatever worked last, then the configured addresses. */
    private fun candidates(): List<String> {
        val good = lastGood
        return if (good == null || hosts.firstOrNull() == good) hosts
        else listOf(good) + hosts.filter { it != good }
    }

    /**
     * Happy eyeballs: dial every candidate address and keep the first that
     * completes the FULL handshake, then abort the rest.
     *
     * Racing is what makes the link independent of which network the phone is
     * on. At home with the tunnel down the LAN address wins; on cellular the LAN
     * addresses fail (usually instantly, ENETUNREACH) and the tailnet name wins;
     * with everything up, whichever is quicker wins and the answer costs nothing
     * to be wrong about, because it is re-decided on the next reconnect.
     *
     * The race is decided on the HANDSHAKE, never on the TCP connect. Someone
     * else on the LAN — or a device that inherited the desktop's old DHCP lease —
     * can accept a connection instantly and would win a connect-only race,
     * costing us the real desktop's link. It cannot produce the PSK proof, so
     * here it just loses. (This is also why the PCM path in TcpStreamer is NOT
     * raced: it has no handshake, so "first to accept" is all a race could ever
     * mean there, and that is not a safe thing to hand a microphone stream to.)
     *
     * Staggering means the head candidate usually finishes before the second
     * socket is even opened, so the common case still costs exactly one dial.
     */
    private suspend fun connectFirstOf(candidates: List<String>): Session = coroutineScope {
        val opened = CopyOnWriteArrayList<Socket>()
        // Set BEFORE the sweep below, so a socket created concurrently with the
        // sweep is closed by whichever of the two observes the other.
        val decided = AtomicBoolean(false)
        val results = Channel<Result<Session>>(Channel.UNLIMITED)

        candidates.forEachIndexed { i, candidate ->
            launch(Dispatchers.IO) {
                if (i > 0) delay(i * CANDIDATE_STAGGER_MS)
                results.send(runCatching { openSession(candidate, opened, decided) })
            }
        }

        var winner: Session? = null
        var refused: DeviceProto.DeskRefused? = null
        val failures = mutableListOf<String>()
        try {
            var pending = candidates.size
            while (pending > 0 && winner == null) {
                pending--
                results.receive()
                    .onSuccess { winner = it }
                    .onFailure {
                        failures += it.message ?: it.toString()
                        if (it is DeviceProto.DeskRefused && refused == null) refused = it
                    }
            }
        } finally {
            // Also runs when the whole client is being torn down mid-race, in
            // which case there is no winner and every socket is a loser.
            decided.set(true)
            coroutineContext.cancelChildren()
            // Closing a loser's socket is what actually unblocks it — it may be
            // parked in a blocking connect or read, which coroutine cancellation
            // cannot touch, but which Socket.close() is documented to break with
            // a SocketException. Without this the scope would not join until the
            // losers timed out, delaying the WINNER's link by up to 10 s.
            val kept = winner?.socket
            opened.forEach { if (it !== kept) runCatching { it.close() } }
        }

        winner ?: throw (refused ?: Exception("no address answered — ${failures.joinToString("; ")}"))
    }

    /**
     * Blocking connect + mutual-auth handshake against ONE address. Returns only
     * when the desktop has proven it holds the PSK and sent "ready".
     */
    private fun openSession(
        candidate: String,
        opened: MutableList<Socket>,
        decided: AtomicBoolean,
    ): Session {
        val sock = Socket()
        opened.add(sock)
        if (decided.get()) {
            // Another candidate won while this socket was being created.
            runCatching { sock.close() }
            throw Exception("$candidate: race already decided")
        }
        try {
            sock.connect(InetSocketAddress(candidate, port), CONNECT_TIMEOUT_MS)
            sock.tcpNoDelay = true
            sock.keepAlive = true
            val input = DataInputStream(sock.getInputStream().buffered())
            val out = DataOutputStream(sock.getOutputStream().buffered())

            // -- handshake (read timeout armed so a black-holed TCP path can't
            //    hang us forever; disarmed afterwards — post-handshake reads
            //    legitimately idle for hours) --
            sock.soTimeout = HANDSHAKE_TIMEOUT_MS
            val myNonce = ByteArray(NONCE_LEN).also { SecureRandom().nextBytes(it) }
            if (deviceMode) return deviceHandshake(candidate, sock, input, out, myNonce, device!!)
            writeFrameTo(out, mapOf(
                "t" to "hello",
                "proto" to myProto,
                "device" to deviceName(),
                "app" to BuildConfig.VERSION_NAME,
                "caps" to myCaps,
                "nonce" to myNonce,
            ))
            val hello = readFrame(input, MAX_FRAME_V1)
            if (hello["t"] != "hello") throw Exception("expected hello, got ${hello["t"]}")
            val proto = minOf(hello["proto"] as? Long ?: 0L, myProto)
            if (proto < 1) throw Exception("no common protocol version")
            val theirNonce = hello["nonce"] as? ByteArray ?: throw Exception("hello missing nonce")
            val proof = hello["proof"] as? ByteArray ?: throw Exception("hello missing proof")
            // Verify the DESKTOP knows the PSK before trusting anything it says
            // (DNS/mDNS spoofers and strangers on the LAN fail here).
            if (!PairingCrypto.constantTimeEquals(proof, hmac(DOMAIN_SRV, myNonce))) {
                throw Exception("desktop failed PSK proof — refusing link")
            }
            writeFrameTo(out, mapOf("t" to "auth", "proof" to hmac(DOMAIN_CLI, theirNonce)))
            val ready = readFrame(input, MAX_FRAME_V1)
            if (ready["t"] != "ready") throw Exception("auth rejected (${ready["t"]}/${ready["err"]})")
            sock.soTimeout = 0

            @Suppress("UNCHECKED_CAST")
            val caps = (hello["caps"] as? List<Any?>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
            return Session(candidate, sock, input, out, proto, caps, theirNonce)
        } catch (e: DeviceProto.DeskRefused) {
            runCatching { sock.close() }
            throw DeviceProto.DeskRefused(e.refusal, "$candidate: ${e.message}")
        } catch (e: Exception) {
            runCatching { sock.close() }
            // Keep the address in the message: the failure that matters is
            // usually "which one of them died, and how".
            throw Exception("$candidate: ${e.message}")
        }
    }

    /**
     * The proto-3 handshake ([DeviceProto.handshake]) on a connected socket:
     * the desk proves the key [dev] pins BEFORE anything is signed, the
     * one-time code leaves the phone, or any `bye` is believed. Returns on `ready`.
     */
    private fun deviceHandshake(
        candidate: String, sock: Socket, input: DataInputStream, out: DataOutputStream,
        myNonce: ByteArray, dev: DeviceCredential,
    ): Session {
        val linked = DeviceProto.handshake(
            dev, candidate, myNonce, deviceName(), BuildConfig.VERSION_NAME, myCaps,
            send = { writeFrameTo(out, it) },
            recv = { readFrame(input, MAX_FRAME_V1) },
        )
        sock.soTimeout = 0
        return Session(candidate, sock, input, out, linked.proto, linked.caps, linked.serverNonce)
    }

    /** Install the winning session and pump it until EOF/error. */
    private suspend fun runSession(session: Session) {
        writeMutex.withLock {
            socket = session.socket
            output = session.output
            currentNonce = session.linkNonce
            lastMedia = null
            lastNp = null
            lastNpTiming = null
            // The desktop's art cache is per-run, and a fresh daemon has an empty
            // one — so treat every connection as needing the blob re-sent. The
            // artCache (URI -> bytes) survives; only the "already shipped" set
            // resets, so this costs a re-send, not a re-decode.
            sentArtKeys.clear()
        }
        lastGood = session.host
        maxFrame = maxFrameFor(session.proto)
        _bridgeUp.value = false
        _state.value = LinkState.Connected(session.proto, session.caps)
        Log.i(TAG, "linked to ${session.host}:$port proto=${session.proto} caps=${session.caps}")

        // Resume/reconnect refresh: the desktop keeps whatever we last
        // pushed, so a wake with no track change would leave it showing the
        // OLD song. Dedup was just cleared above, so proactively re-push the
        // current media + now-playing snapshot — the desktop syncs
        // immediately instead of waiting for the next track change.
        val snap = MediaSessionListener.state.value
        sendMedia(snap.isPlaying, snap.sessionCount)
        sendNowPlaying(snap)

        val input = session.input
        // -- read loop: dispatch desktop->phone commands until EOF/error --
        while (true) {
            val msg = readFrame(input)
            when (msg["t"]) {
                "cmd" -> {
                    val cmd = (msg["cmd"] as? Long)?.toInt() ?: continue
                    // Full-width: seek's arg is a position in ms (hours of it).
                    val arg = (msg["arg"] as? Long) ?: 0L
                    if (cmd == MediaSessionListener.CMD_SEEK) Log.i(TAG, "cmd seek arg=$arg ms")
                    else Log.d(TAG, "cmd=$cmd arg=$arg")
                    when {
                        // The music desk steers the player, never the capture.
                        mediaOnly && (cmd == CMD_PAUSE_CAPTURE || cmd == CMD_RESUME_CAPTURE) ->
                            Log.i(TAG, "music desk: capture cmd $cmd ignored")
                        cmd == CMD_PAUSE_CAPTURE -> {
                            AudioCaptureService.setPaused(true)
                            PhoneSpectrum.drop()
                        }
                        cmd == CMD_RESUME_CAPTURE -> {
                            AudioCaptureService.setPaused(false)
                            PhoneSpectrum.want()
                        }
                        else -> MediaSessionListener.applyCommand(cmd, arg)
                    }
                }
                "ping" -> writeMutex.withLock {
                    writeFrameLocked(mapOf("t" to "pong", "n" to (msg["n"] as? Long ?: 0L)))
                }
                "bye" -> throw EOFException("desktop sent bye")
                "bridge" -> {
                    val up = msg["up"] as? Boolean ?: false
                    Log.i(TAG, "desktop bridge ${if (up) "up" else "down"}")
                    _bridgeUp.value = up
                }
                // Everything the user-session bridge sends: desk / actr / dictr
                // / pcm / listen / term / sess / theme / …. Consumers collect
                // [messages]; a slow one loses old frames, never the link.
                else -> messages.tryEmit(msg)
            }
        }
    }

    // ---- proto 2: the session-class channel ----------------------------------

    /** Frames from the desktop's lattice-link bridge, newest wins on overflow. */
    val messages = MutableSharedFlow<Map<String, Any?>>(
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val _bridgeUp = MutableStateFlow(false)
    /** True while the desktop reports its user-session bridge attached. */
    val bridgeUp: StateFlow<Boolean> = _bridgeUp.asStateFlow()

    /** Whether session-class messages can be sent at all (proto 2 + bridge). */
    val sessionReady: Boolean
        get() = (_state.value as? LinkState.Connected)?.proto?.let { it >= 2 } == true && _bridgeUp.value

    /**
     * Send one session-class message. Returns false when the link is down or
     * proto 1 (the desktop would ignore it anyway). Serialized with every other
     * writer on the socket.
     */
    suspend fun send(msg: Map<String, Any?>): Boolean {
        val st = _state.value as? LinkState.Connected ?: return false
        if (st.proto < 2) return false
        // A screen may call this from the UI thread, where a socket write throws and drops the link.
        return withContext(Dispatchers.IO) { writeMutex.withLock { writeFrameLocked(msg) } }
    }

    /**
     * Fire-and-forget variant for input events: they arrive from the UI thread
     * many times a second and must never block it.
     */
    fun post(msg: Map<String, Any?>) {
        scope.launch(Dispatchers.IO) { send(msg) }
    }

    // ---- plumbing ---------------------------------------------------------

    @Volatile
    private var socket: Socket? = null

    /** Set with [output] under [writeMutex]; cleared with it in [closeSocket]. */
    @Volatile
    private var currentNonce: ByteArray? = null

    /**
     * The 16-byte `nonce` the desk sent in its `hello` on the CURRENT
     * connection (PSK and proto-3 handshakes alike), or null while there is
     * none. New every connection: `authe`'s proof of possession signs it
     * ([EnrolProof]) and so is only good on this link.
     */
    val linkNonce: ByteArray? get() = currentNonce?.copyOf()

    /**
     * Send [msg] only if the link is still the one whose [linkNonce] was
     * [nonce]: a frame bound to one connection must never go out on the next.
     * Checked under the write lock, where the socket is swapped. [done] gets
     * whether it was written (off the main thread).
     */
    fun postOnLink(nonce: ByteArray, msg: Map<String, Any?>, done: (Boolean) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val st = _state.value as? LinkState.Connected
            val ok = st != null && st.proto >= 2 && writeMutex.withLock {
                currentNonce?.contentEquals(nonce) == true && writeFrameLocked(msg)
            }
            done(ok)
        }
    }

    private fun closeSocket() {
        val s = socket
        socket = null
        output = null
        currentNonce = null
        runCatching { s?.close() }
    }

    private fun hmac(domain: ByteArray, nonce: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(normalizedPsk.toByteArray(Charsets.US_ASCII), "HmacSHA256"))
        mac.update(domain)
        return mac.doFinal(nonce)
    }

    /** Must hold [writeMutex]. Returns false (and kills the socket) on failure. */
    private fun writeFrameLocked(msg: Map<String, Any?>): Boolean {
        val out = output ?: return false
        return try {
            writeFrameTo(out, msg)
            true
        } catch (e: Exception) {
            Log.w(TAG, "write failed: ${e.message}")
            closeSocket() // read loop will notice and reconnect
            false
        }
    }

    /** Frame cap of the CURRENT link (4 KiB until a proto-2 session is up). */
    @Volatile
    private var maxFrame = MAX_FRAME_V1

    private fun writeFrameTo(out: DataOutputStream, msg: Map<String, Any?>, max: Int = maxFrame) {
        val body = CborLite.encode(msg)
        if (body.size > max) throw Exception("frame too large (${body.size} > $max)")
        out.writeInt(body.size)
        out.write(body)
        out.flush()
    }

    private fun readFrame(input: DataInputStream, max: Int = maxFrame): Map<String, Any?> {
        val len = input.readInt()
        if (len <= 0 || len > max) throw Exception("bad frame length $len (cap $max)")
        val body = ByteArray(len)
        input.readFully(body)
        return CborLite.decodeMap(body)
    }

    private fun deviceName(): String =
        "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(64)

    companion object {
        private const val TAG = "ControlChannel"
        const val PORT_DEFAULT = 4906
        /**
         * Proto 2 (Lattice, 2026-09-13): same handshake and messages, plus a
         * 256 KiB frame cap once authenticated and the session-class message
         * types the desktop's lattice-link bridge serves (desk/act/input/dict/
         * listen/term/sess/…). Effective proto is min(both), so an older desktop
         * keeps the 4 KiB cap and never sees them.
         *
         * A PSK-paired desk is still offered 2. A device-paired desk is offered
         * [DeviceProto.PROTO] (3): the proto-3 handshake, then proto 2 exactly,
         * so every `proto >= 2` gate holds for it unchanged.
         */
        const val PROTO_VERSION = 2L
        /** Cap before authentication and for the whole of a proto-1 link. */
        private const val MAX_FRAME_V1 = 4096
        /** Cap once a proto-2 link is up (session replays, terminal screens, PCM). */
        private const val MAX_FRAME_V2 = 256 * 1024
        private fun maxFrameFor(proto: Long) = if (proto >= 2) MAX_FRAME_V2 else MAX_FRAME_V1
        private const val NONCE_LEN = 16
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        // Head start for each earlier candidate in the race. Long enough that a
        // working first address usually wins before the next socket opens, short
        // enough to be invisible when it doesn't.
        private const val CANDIDATE_STAGGER_MS = 250L
        private const val MAX_STR = 200
        // Art URLs run longer than titles but must stay well under MAX_FRAME.
        private const val MAX_URL = 1024
        private const val INITIAL_BACKOFF_MS = 5_000L
        private const val MAX_BACKOFF_MS = 300_000L
        /** After `unknown-device`: the desk forgot this phone; a new code is the fix, so ask rarely. */
        private const val FORGOTTEN_BACKOFF_MS = 30 * 60_000L
        private const val STABLE_CONNECTION_MS = 60_000L
        private val DOMAIN_SRV = "slink-srv".toByteArray(Charsets.US_ASCII)
        private val DOMAIN_CLI = "slink-cli".toByteArray(Charsets.US_ASCII)
        // Capabilities this app version speaks. The custom link is flavor-
        // INDEPENDENT — both foss and play ship exactly these.
        private val CLIENT_CAPS = listOf(
            "media", "np", "cmd", "spectrum-udp", "pcm-party", "art",
            "audio", "desk", "act", "input", "dict", "listen",
            // Terminal mode: reading and typing into a dispatched agent's tmux
            // session instead of mirroring a picture of its window.
            "term",
            // Desktop auth: authq/authc in, authr/authe out (DesktopAuth).
            "auth",
            // Agent requests: notify in, notifya out (AgentNotifications).
            "notify",
            // np carries dur/pos/spd/seek; cmd opcode 9 seeks (arg = ms).
            "seek",
            // Conversation mode: conv out, say/saya/conv-state in (Conversation).
            "conv",
            // Hands-free conversation: mode:"handsfree" / end out, barge / ended in.
            "conv-hf",
            // The desk may start a conversation here: invite in, invite answers out.
            "conv-invite",
            // Agent Sessions: sess out, sessr/sesse in (SessProtocol, Sessions).
            "sess",
            // A session's pictures whole, not only previews (Pictures).
            "sess-pic",
            // A file of any type with a message, in pieces (FileSend).
            "sess-file",
            // The desk's shared folders, read only: files out, filesr in (FileLink).
            "files",
            // The desk's live theme: theme in (lx/ThemeStore). Nothing goes out.
            "theme",
        )
        /** Timing for "no session": not playing, nothing known. */
        private val NO_TIMING = PlaybackClock.Timing(
            playing = false, durMs = 0L, posMs = 0L, atMs = 0L, speed = 0f, canSeek = false,
        )

        /**
         * The live client, for the UI and the dictation / listen services. Set
         * by MediaSessionBeaconService for the life of its link loop.
         */
        private val _current = MutableStateFlow<ControlChannelClient?>(null)
        val current: StateFlow<ControlChannelClient?> = _current.asStateFlow()
        fun publish(client: ControlChannelClient?) { _current.value = client }

        /**
         * Art chunk payload. Must leave room for the frame's other keys inside
         * MAX_FRAME — the map overhead ("t"/"key"/"i"/"n"/"d" plus the 16-char
         * key) is well under 100 bytes, so 3072 has ample margin.
         */
        private const val ART_CHUNK = 3072

        /** Ceiling on chunks per cover; ART_CHUNK * this bounds the transfer. */
        private const val ART_MAX_CHUNKS = 512

        /**
         * How long a FAILED art load is trusted before we read the provider
         * again. Long enough that a stubborn URI costs one read per interval
         * rather than one per now-playing tick; short enough that a cover that
         * appears a moment after playback starts still reaches the desktop.
         */
        private const val ART_RETRY_MS = 15_000L

        // Mirror CommandUdpListener's capture-gating opcodes.
        private const val CMD_PAUSE_CAPTURE = 7
        private const val CMD_RESUME_CAPTURE = 8
    }
}
