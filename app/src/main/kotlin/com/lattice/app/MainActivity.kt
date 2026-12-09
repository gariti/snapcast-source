package com.lattice.app

import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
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
import kotlinx.coroutines.withTimeoutOrNull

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

class MainActivity : ComponentActivity() {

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

        // The canvas runs under the status bar; the rail, the title strip and
        // the sheets each take the insets they need. targetSdk 35 forces this
        // on Android 15 regardless — calling it makes 14 behave the same way
        // instead of silently resizing the window underneath us.
        enableEdgeToEdge()

        // Notifications are asked for under More › Desktop, with the reason on
        // screen ("so the desktop can ask for your fingerprint"), not here.

        // QR device flow: a lattice://pair deep link (scanned with the stock
        // camera) lands here on cold start. Must run BEFORE the prefs reads
        // below so the freshly stored code/host seed the UI's initial values.
        handlePairIntent(intent)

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

        state = appState
        takeOpenRequest(intent)

        setContent {
            com.lattice.app.lx.LxTheme {
                LatticeApp(appState)
            }
        }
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
        // Warm path: app already open when the QR was scanned. Store + verify,
        // then recreate so the Compose fields re-seed from the new prefs.
        if (handlePairIntent(intent)) { recreate(); return }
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
        val session = intent?.getStringExtra(EXTRA_SESSION)
        if (!session.isNullOrBlank()) st.openRequest = SessionLogic.OpenRequest(session, converse = false, trusted = false)
        clearExtras(intent)
    }

    private fun clearExtras(intent: Intent?) {
        if (intent?.extras == null) return
        setIntent(Intent(this, MainActivity::class.java))
    }


    /**
     * QR device flow: parse lattice://pair?v=1&code=…&host=<magicdns>&lan=<ip>
     * (rendered by the desktop pairing script). Synchronously
     * stores the pairing code + a provisional host, then asynchronously proves
     * each candidate host via the 4905 HMAC challenge-response and keeps the
     * first that answers — tailnet name preferred, LAN fallback. Returns true
     * if the intent was a pair link.
     */
    private fun handlePairIntent(intent: Intent?): Boolean {
        val uri = intent?.data ?: return false
        if (uri.scheme != "lattice" || uri.host != "pair") return false

        val code = PairingCrypto.normalize(uri.getQueryParameter("code") ?: "")
        if (code.isEmpty()) {
            _pairStatus.value = getString(R.string.qr_missing_code)
            return true
        }
        val tsHost = uri.getQueryParameter("host")?.trim() ?: ""
        // `lan` may be a comma-separated list (multi-homed desktop, e.g.
        // wired + wifi) — try each in order.
        val lanHosts = (uri.getQueryParameter("lan") ?: "")
            .split(',').map { it.trim() }.filter { it.isNotBlank() }
        val vrfyPort = uri.getQueryParameter("vrfy")?.toIntOrNull() ?: DEFAULT_VRFY_PORT

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val provisional = tsHost.ifBlank { lanHosts.firstOrNull() ?: "" }
        prefs.edit().apply {
            putString(KEY_PSK, code)
            if (provisional.isNotBlank()) putString(KEY_HOST, provisional)
            apply()
        }
        // Keep the LAN addresses too, don't just verify and discard them: the
        // control channel races them against the tailnet name on every
        // reconnect, which is what keeps the link alive at home when the tunnel
        // drops. The primary stays the tailnet name — it is the one that also
        // works away from home.
        LinkHosts.storeLan(this, lanHosts)
        _pairStatus.value = getString(R.string.qr_verifying)

        val appCtx = applicationContext
        val candidates = (listOf(tsHost) + lanHosts).filter { it.isNotBlank() }.distinct()
        // Process-level scope: survives the recreate() on the warm path.
        pairScope.launch {
            var chosen: String? = null
            for (c in candidates) {
                if (PairingVerifier.verify(c, vrfyPort, code)) {
                    chosen = c
                    break
                }
            }
            if (chosen != null) {
                // Only fall back to storing the LAN winner as the primary when
                // there is no tailnet name at all. Otherwise the tailnet name
                // stays primary even if it didn't answer just now (the tunnel
                // may simply be down) — it is the address that works away from
                // home, and the LAN winner is already a raced candidate.
                if (tsHost.isBlank()) prefs.edit().putString(KEY_HOST, chosen).apply()
                val via = if (chosen == tsHost) "Tailscale" else "LAN"
                _pairStatus.value = appCtx.getString(R.string.qr_paired, Names.host(chosen), via)
                // Bounce the beacon so it picks up the new host + code now.
                if (MediaSessionListener.isAccessGranted(appCtx)) {
                    MediaSessionBeaconService.stop(appCtx)
                    MediaSessionBeaconService.start(appCtx)
                }
            } else if (provisional.isNotBlank()) {
                _pairStatus.value = appCtx.getString(R.string.qr_no_answer, Names.host(provisional))
            } else {
                _pairStatus.value = appCtx.getString(R.string.qr_no_host)
            }
        }
        return true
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

        // Latest QR-pairing outcome, shown by DiscoveryCard.
        private val _pairStatus = MutableStateFlow<String?>(null)
        val pairStatus: StateFlow<String?> = _pairStatus.asStateFlow()
    }
}
