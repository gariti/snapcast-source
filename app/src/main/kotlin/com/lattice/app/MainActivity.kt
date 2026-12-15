package com.lattice.app

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.lattice.app.lx.StatusTone

private const val PREFS_NAME = Prefs.FILE
private const val KEY_SLOT = "slot_index"
private const val KEY_HOST = "host"
private const val KEY_PARTY_MODE = "party_mode"
private const val KEY_PSK = PairingCrypto.PREFS_KEY_PSK

val SLOT_PORTS = listOf(4953, 4954, 4955, 4956)
const val VIZ_PORT = 4900           // legacy TCP PCM viz path (snapcast-viz-tap)
const val SPECTRUM_PORT = 4901      // Solo Listening UDP spectrum (phone-spectrum-tap)

// Default target: the desktop's Tailscale MagicDNS name. The link rides the
// tailnet (WireGuard-encrypted + device-authenticated) from anywhere; same-LAN
// plain IP remains a manual opt-in by simply typing the LAN IP here instead.
const val DEFAULT_HOST = "nixos-1.tailb7f992.ts.net"

fun portToSlot(port: Int): Int? {
    val idx = SLOT_PORTS.indexOf(port)
    return if (idx >= 0) idx + 1 else null
}

// A FragmentActivity (a ComponentActivity) because BiometricPrompt needs one:
// enrolling the desktop-auth key signs its proof of possession in place.
class MainActivity : FragmentActivity() {

    private var pendingHost: String = ""
    private var pendingPort: Int = SLOT_PORTS[0]
    private var pendingMode: String = "party"

    /** Lives between onResume and onPause; see [armUnlockPrompt]. */
    private var unlockWatch: Job? = null
    /** The last unlock challenge this activity raised the prompt for. */
    private var lastAutoPrompted: String? = null

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, AudioCaptureService::class.java).apply {
                putExtra("resultCode", result.resultCode)
                putExtra("data", data)
                putExtra("host", pendingHost)
                putExtra("port", pendingPort)
                putExtra("mode", pendingMode)
            }
            startForegroundService(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MusicDesk.load(this)

        // The canvas runs under the status bar; the rail, the title strip and
        // the sheets each take the insets they need. targetSdk 35 forces this
        // on Android 15 regardless — calling it makes 14 behave the same way
        // instead of silently resizing the window underneath us.
        enableEdgeToEdge()

        // Notifications are asked for under More › Desktop, with the reason on
        // screen ("so the desktop can ask for your fingerprint"), not here.

        // QR device flow: a lattice://pair deep link (scanned with the stock
        // camera) lands here on cold start. It only STAGES a pairing; the ask
        // drawn by LatticeApp applies it. Not on a restore or a launch from
        // Recents: those carry the original link again and must not re-ask.
        val fromHistory = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) stagePairIntent(intent) else dropPairIntent(intent)

        com.lattice.app.lx.ThemeStore.init(this)
        Drafts.load(this, Link.sessions)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val initialSlotIdx = prefs.getInt(KEY_SLOT, 0).coerceIn(0, SLOT_PORTS.size - 1)
        val initialHost = prefs.getString(KEY_HOST, DEFAULT_HOST) ?: DEFAULT_HOST
        val initialPartyMode = prefs.getBoolean(KEY_PARTY_MODE, false)
        val initialPsk = prefs.getString(KEY_PSK, "") ?: ""
        val initialTermZoom = prefs.getFloat(Prefs.KEY_TERM_ZOOM, 1f).coerceIn(TERM_ZOOM_MIN, TERM_ZOOM_MAX)

        // Persist the default host on first launch so MediaSessionBeaconService
        // (which reads prefs directly, not the in-memory UI state) can find it.
        if (!prefs.contains(KEY_HOST)) {
            prefs.edit().putString(KEY_HOST, initialHost).apply()
        }

        val appState = AppState(
            host = initialHost, slotIndex = initialSlotIdx, partyMode = initialPartyMode, psk = initialPsk,
            termZoom = initialTermZoom,
            dialBandDp = prefs.getInt(Prefs.KEY_DIAL_BAND_DP, Prefs.DEFAULT_DIAL_BAND_DP).coerceIn(120, 200),
            dialPosition = prefs.getInt(Prefs.KEY_DIAL_POSITION, Prefs.DEFAULT_DIAL_POSITION).coerceIn(30, 70),
            dialRight = prefs.getString(Prefs.KEY_DIAL_EDGE, "right") != "left",
            lastPage = prefs.getString(Prefs.KEY_LAST_PAGE, null),
            onHostChange = { host -> prefs.edit().putString(KEY_HOST, host).apply() },
            onSlotChange = { idx -> prefs.edit().putInt(KEY_SLOT, idx).apply() },
            onPartyModeChange = { enabled -> prefs.edit().putBoolean(KEY_PARTY_MODE, enabled).apply() },
            // Store the canonical (normalized) code so the HMAC key matches the
            // desktop byte-for-byte.
            onPskChange = { psk -> prefs.edit().putString(KEY_PSK, PairingCrypto.normalize(psk)).apply() },
            onTermZoomChange = { z -> prefs.edit().putFloat(Prefs.KEY_TERM_ZOOM, z).apply() },
            onDialChange = { band, pos, right ->
                prefs.edit().putInt(Prefs.KEY_DIAL_BAND_DP, band).putInt(Prefs.KEY_DIAL_POSITION, pos)
                    .putString(Prefs.KEY_DIAL_EDGE, if (right) "right" else "left").apply()
            },
            onLastPageChange = { p -> prefs.edit().putString(Prefs.KEY_LAST_PAGE, p).apply() },
            onStartCapture = ::startCapture,
            onStopCapture = ::stopCapture,
        )

        appState.deviceHk = DevicePairing.get(this)?.hk ?: ""
        state = appState
        com.lattice.app.todo.Todos.init(this)
        takeOpenRequest(intent)

        setContent {
            com.lattice.app.lx.LxTheme {
                LatticeApp(appState)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        PairGate.onForeground(System.currentTimeMillis())
        // Todo: refresh when the app opens (one fetch; the widget redraws from it).
        com.lattice.app.todo.TodoStore.syncSoon(clearStruck = true)
    }

    override fun onStop() {
        super.onStop()
        PairGate.onBackground(System.currentTimeMillis())
    }

    override fun onResume() {
        super.onResume()
        // Auto-start the cast-detection beacon whenever host is set AND
        // Notification Access is granted. Stays running until the user revokes
        // either condition; safe to call repeatedly (startForegroundService is
        // idempotent on the same component).
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val host = prefs.getString(KEY_HOST, "") ?: ""
        if (host.isNotBlank() && MediaSessionListener.isAccessGranted(this)) {
            MediaSessionBeaconService.start(this)
        }
        // A trusted request whose activity was already on top (no new intent).
        OpenGate.take()?.let { r -> state?.openRequest = r }
        armUnlockPrompt()
        foreground = true
    }

    override fun onPause() {
        super.onPause()
        foreground = false
        unlockWatch?.cancel()
        unlockWatch = null
    }

    /**
     * The desktop's lock screen no longer buzzes the phone (see
     * [DesktopAuth.dispatch]); opening the app is the gesture instead. If the
     * desktop is locked, hand straight over to the fingerprint.
     *
     * The window exists because of a cold start: the control channel belongs to
     * MediaSessionBeaconService and the `authq` usually lands a second or two
     * after the UI does, so a one-shot read at onResume would miss it. Watching
     * rather than polling also means an unlock that starts while you are already
     * looking at the app is picked up.
     *
     * [lastAutoPrompted] is what stops a loop: backing out of the prompt returns
     * here, onResume runs again, and the challenge is still open — but it is the
     * same id, so it is not raised a second time. A fresh one (the desktop
     * re-arms roughly once a minute) is a different id and does count.
     */
    private fun armUnlockPrompt() {
        unlockWatch?.cancel()
        unlockWatch = lifecycleScope.launch {
            val c = withTimeoutOrNull(UNLOCK_WATCH_MS) {
                DesktopAuth.pending
                    .map { DesktopAuth.openUnlock() }
                    .firstOrNull { it != null && it.id != lastAutoPrompted }
            } ?: return@launch
            lastAutoPrompted = c.id
            startActivity(AuthPromptActivity.intent(this@MainActivity, c.id))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Warm path: app already open when the QR was scanned. Stage it; the
        // ask applies it through AppState, so nothing needs a recreate.
        if (stagePairIntent(intent)) return
        takeOpenRequest(intent)
    }

    private var state: AppState? = null

    /**
     * A deep link into a session's page. The trusted one comes from
     * [OpenActivity] (not exported) through [OpenGate]; extras on THIS
     * (exported) activity's intent come from anyone, so they are marked
     * untrusted and may only navigate to a session that exists
     * ([SessionLogic.open]). The extras are cleared so a recreate does not
     * replay them.
     */
    private fun takeOpenRequest(intent: Intent?) {
        val st = state ?: return
        OpenGate.take()?.let { st.openRequest = it; clearExtras(intent); return }
        // The todo widget's rows (navigation only: any app may send this).
        intent?.getStringExtra(com.lattice.app.todo.Todos.EXTRA)?.let { st.todoFocus = it.take(64); clearExtras(intent); return }
        val session = intent?.getStringExtra(EXTRA_SESSION)
        if (!session.isNullOrBlank()) st.openRequest = SessionLogic.OpenRequest(session, converse = false, trusted = false)
        clearExtras(intent)
    }

    private fun clearExtras(intent: Intent?) {
        if (intent?.extras == null) return
        setIntent(Intent(this, MainActivity::class.java))
    }


    /**
     * A lattice://pair link, from ANY app or web page (the filter is exported
     * and BROWSABLE). It never writes the pairing: [PairLinks.decide] judges it
     * against what is stored, a refusal or a no-op becomes the status line, and
     * an acceptable link is STAGED in [PairGate] for LatticeApp's ask. The
     * intent is replaced either way so a recreate does not replay it. Returns
     * true if the intent was a pair link.
     */
    private fun stagePairIntent(intent: Intent?): Boolean {
        val uri = intent?.data ?: return false
        if (uri.scheme != "lattice" || uri.host != "pair") return false
        dropPairIntent(intent)
        // A stale ask goes first, whichever of onStart / onNewIntent runs first.
        PairGate.onForeground(System.currentTimeMillis())
        // An ask is up: this link is not judged, staged or allowed to touch it.
        if (PairGate.busy) {
            setPairStatus(getString(R.string.qr_second_link_ignored), StatusTone.Warn)
            return true
        }
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = stored(this, prefs.getString(KEY_PSK, "") ?: "", prefs.getString(KEY_HOST, "") ?: "")
        when (val d = PairLinks.decide(intent.dataString, stored, AndroidDialler)) {
            is PairLinks.Decision.Refuse -> setPairStatus(refusal(d), StatusTone.Error)
            is PairLinks.Decision.NoOp -> setPairStatus(getString(R.string.qr_already_paired, d.host), StatusTone.Ok)
            is PairLinks.Decision.ConfirmFirst, is PairLinks.Decision.ConfirmReplace ->
                if (PairGate.stage(d) == null) setPairStatus(getString(R.string.qr_second_link_ignored), StatusTone.Warn)
        }
        PairGate.notice.value = true
        return true
    }

    private fun refusal(d: PairLinks.Decision.Refuse): String = when (d.reason) {
        PairLinks.Reason.MissingCode -> getString(R.string.qr_missing_code)
        PairLinks.Reason.BadCode -> getString(R.string.qr_bad_code)
        PairLinks.Reason.NoHost -> getString(R.string.qr_refused_no_host)
        PairLinks.Reason.BadHost -> getString(R.string.qr_bad_host)
        PairLinks.Reason.BadPort -> getString(R.string.qr_bad_port)
        PairLinks.Reason.BadHostKey -> getString(R.string.qr_bad_host_key)
        PairLinks.Reason.NotPairLink -> getString(R.string.qr_bad_link)
    }

    private fun dropPairIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "lattice") setIntent(Intent(this, MainActivity::class.java))
    }

    private fun startCapture(host: String, port: Int, mode: String) {
        pendingHost = host
        pendingPort = port
        pendingMode = mode
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun stopCapture() {
        stopService(Intent(this, AudioCaptureService::class.java))
    }

    companion object {
        const val DEFAULT_VRFY_PORT = 4905
        /** Open this session's page ("<b>/<s>" or its name). From anyone: navigation only. */
        const val EXTRA_SESSION = "com.lattice.app.SESSION"

        /** How long after opening the app an `unlock` challenge still counts as
         *  "you opened the app to unlock the desktop". */
        private const val UNLOCK_WATCH_MS = 20_000L

        private val pairScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Whether the app is in front: a Say result goes to the canvas then, to a notification otherwise. */
        @Volatile var foreground = false
            private set

        // Latest QR-pairing outcome, shown by the pairing card and the first-run card.
        private val _pairStatus = MutableStateFlow<Pair<String, StatusTone>?>(null)
        val pairStatus: StateFlow<Pair<String, StatusTone>?> = _pairStatus.asStateFlow()
        fun setPairStatus(text: String, tone: StatusTone) { _pairStatus.value = text to tone }

        /**
         * The person said yes to a staged link: store the code + the
         * provisional host through [app] (prefs and the UI at once), keep the
         * LAN addresses, then prove each candidate via the 4905 HMAC
         * challenge-response — tailnet name preferred, LAN fallback.
         */
        fun applyPairLink(ctx: Context, app: AppState, link: PairLinks.Link) {
            val appCtx = ctx.applicationContext
            if (link.devicePaired) return applyDevicePairLink(appCtx, app, link)
            // The music desk becoming THE desk: one link to it, not two.
            if (MusicDesk.get(appCtx)?.host == link.host) MusicDesk.forget(appCtx)
            // A shared code replaces a device pairing (and its key).
            if (app.deviceHk.isNotEmpty() || DevicePairing.get(appCtx) != null) { DevicePairing.forget(appCtx); app.deviceHk = "" }
            app.psk = link.code; app.onPskChange(link.code)
            app.host = link.host; app.onHostChange(link.host)
            // Keep the LAN addresses too, don't just verify and discard them: the
            // control channel races them against the tailnet name on every
            // reconnect, which is what keeps the link alive at home when the tunnel
            // drops. The primary stays the tailnet name — it is the one that also
            // works away from home.
            LinkHosts.storeLan(appCtx, link.lan)
            setPairStatus(appCtx.getString(R.string.qr_verifying), StatusTone.Info)
            // Process-level scope: survives a recreate.
            pairScope.launch {
                var chosen: String? = null
                for (c in link.candidates) {
                    if (PairingVerifier.verify(c, link.vrfyPort, link.code)) { chosen = c; break }
                }
                if (chosen != null) {
                    // Only fall back to storing the LAN winner as the primary when
                    // there is no tailnet name at all. Otherwise the tailnet name
                    // stays primary even if it didn't answer just now (the tunnel
                    // may simply be down) — it is the address that works away from
                    // home, and the LAN winner is already a raced candidate.
                    if (link.tailnetHost.isEmpty() && chosen != link.host) {
                        withContext(Dispatchers.Main) { app.host = chosen; app.onHostChange(chosen) }
                    }
                    val via = if (chosen == link.tailnetHost) "Tailscale" else "LAN"
                    setPairStatus(appCtx.getString(R.string.qr_paired, Names.host(chosen), via), StatusTone.Ok)
                } else {
                    setPairStatus(appCtx.getString(R.string.qr_no_answer, Names.host(link.host)), StatusTone.Warn)
                }
                // Bounce the beacon either way: it picks up the new host + code
                // now, and the link to the old desktop ends as the ask said.
                if (MediaSessionListener.isAccessGranted(appCtx)) {
                    MediaSessionBeaconService.stop(appCtx)
                    MediaSessionBeaconService.start(appCtx)
                }
            }
        }

        /**
         * The person said yes to a v=2 link: make (or reuse) this phone's key
         * for that desk, store the device pairing with its one-time code, and
         * bounce the beacon. No 4905 check: there is no shared code to prove;
         * the 4906 handshake proves the pinned host key instead, and the link
         * reports the outcome (paired, or why the desk refused).
         * Nothing changes if the key cannot be made.
         */
        private fun applyDevicePairLink(appCtx: Context, app: AppState, link: PairLinks.Link) {
            setPairStatus(appCtx.getString(R.string.qr_device_key), StatusTone.Info)
            pairScope.launch {
                val made = runCatching { DevicePairing.store(appCtx, link) }
                if (made.isFailure) {
                    android.util.Log.w("Pairing", "device key failed", made.exceptionOrNull())
                    setPairStatus(appCtx.getString(R.string.qr_device_key_failed), StatusTone.Error)
                    return@launch
                }
                withContext(Dispatchers.Main) {
                    if (MusicDesk.get(appCtx)?.host == link.host) MusicDesk.forget(appCtx)
                    app.psk = ""; app.onPskChange("")
                    app.deviceHk = link.hk
                    app.host = link.host; app.onHostChange(link.host)
                    LinkHosts.storeLan(appCtx, link.lan)
                }
                setPairStatus(appCtx.getString(R.string.qr_device_checking, Names.host(link.host)), StatusTone.Info)
                if (MediaSessionListener.isAccessGranted(appCtx)) {
                    MediaSessionBeaconService.stop(appCtx)
                    MediaSessionBeaconService.start(appCtx)
                }
            }
        }

        /** What is stored now, for [PairLinks.decide]: the PSK or the device pairing, and the music desk. */
        fun stored(ctx: Context, psk: String, host: String): PairLinks.Stored {
            val dev = DevicePairing.get(ctx)
            return PairLinks.Stored(psk, host, LinkHosts.lan(ctx), MusicDesk.stored(ctx), dev?.hk ?: "", dev?.otc ?: "")
        }

        /**
         * The person chose Add: keep the paired desk, and send the music to
         * [link]'s desk as well (a second, media-only link; see [MusicDesk]).
         * The code is proved on 4905 first, for the status line only: like a
         * pairing, it is stored either way (the tunnel may just be down).
         */
        fun applyMusicDesk(ctx: Context, link: PairLinks.Link) {
            val appCtx = ctx.applicationContext
            MusicDesk.store(appCtx, link)
            setPairStatus(appCtx.getString(R.string.qr_verifying), StatusTone.Info)
            pairScope.launch {
                val chosen = link.candidates.firstOrNull { PairingVerifier.verify(it, link.vrfyPort, link.code) }
                if (chosen != null) {
                    val via = if (chosen == link.tailnetHost) "Tailscale" else "LAN"
                    setPairStatus(appCtx.getString(R.string.music_desk_added, Names.host(link.host), via), StatusTone.Ok)
                } else {
                    setPairStatus(appCtx.getString(R.string.qr_no_answer, Names.host(link.host)), StatusTone.Warn)
                }
                // Bounce the beacon: it opens the music desk's link now.
                if (MediaSessionListener.isAccessGranted(appCtx)) {
                    MediaSessionBeaconService.stop(appCtx)
                    MediaSessionBeaconService.start(appCtx)
                }
            }
        }
    }
}
