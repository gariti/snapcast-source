package com.lattice.app

import android.app.Notification
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.lattice.app.features.FlavorFeatures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the phone's link to the desk (the control
 * channel: sessions, desktop auth, dictation, agent notifications) and, when
 * Notification access is granted, tells the desk about the phone's media
 * state. It runs whenever the phone is paired ([ensure], [LinkGate]); the grant
 * gates only the media half: without it MediaSessionListener is never bound, so
 * its state stays "nothing playing", and the music desk's link is not opened.
 * Independent of AudioCaptureService — works for cast playback where audio
 * never touches the phone's audio path.
 *
 * Transport: the slink control channel (ControlChannelClient, TCP 4906) —
 * authenticated, EVENT-DRIVEN: media / now-playing changes are pushed only when
 * they change; presence is the connection itself, so there is NO periodic
 * beacon and no idle radio chatter at all. While the link is down nothing is
 * sent; the first frames after it comes back carry the current state.
 * (The legacy UDP beacons on 4902 / 4903 were retired in 1.2.0, audit R36.)
 *
 * Reads host + pairing code from MainActivity's SharedPreferences.
 */
class MediaSessionBeaconService : LifecycleService() {

    private var link: ControlChannelClient? = null
    /** The music desk's media-only link ([MusicDesk]), or null when there is none. */
    private var musicLink: ControlChannelClient? = null
    private var beaconJob: Job? = null
    private var commandListener: CommandUdpListener? = null
    private var commandJob: Job? = null
    private var host: String = ""

    override fun onCreate() {
        super.onCreate()
        host = readHostPref()
        // Ensure the notification channel exists. AudioCaptureService normally
        // creates it, but on the boot-start path (BootReceiver) that service has
        // never run, and startForeground() on a missing channel fails.
        ensureNotificationChannel()
    }

    private fun ensureNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (mgr.getNotificationChannel(AudioCaptureService.CHANNEL_ID) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    AudioCaptureService.CHANNEL_ID,
                    "Lattice",
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        startInForeground()

        if (host.isBlank()) {
            Log.w(TAG, "No host configured; beacon idle")
            _serviceState.value = ServiceState.Idle("No host configured")
            return START_STICKY
        }

        // The one transport: the authenticated control channel. Fail-closed
        // without a pairing code or a device pairing (the client refuses to
        // run unauthenticated).
        if (link == null) {
            Log.i(TAG, "flavor=${FlavorFeatures.flavor} push=${FlavorFeatures.pushBackend}")
            // Every known address, raced — the link must survive Tailscale
            // dropping while at home, where the LAN address still works.
            val linkHosts = LinkHosts.all(this)
            Log.i(TAG, "link candidates: ${linkHosts.joinToString(", ")}")
            link = ControlChannelClient(
                context = this,
                scope = lifecycleScope,
                hosts = linkHosts,
                port = ControlChannelClient.PORT_DEFAULT,
                normalizedPsk = readPskPref(),
                // A device-paired desk (v=2 link) signs with this phone's own
                // key instead; the PSK is then empty and unused.
                device = DevicePairing.credential(this),
            ).also {
                it.start()
                // The UI and the dictation / listen services talk to the
                // desktop through this same client.
                ControlChannelClient.publish(it)
                com.lattice.app.lx.ThemeStore.init(this)
                Link.attach(it, lifecycleScope)
                // Desktop auth challenges ride the same link.
                DesktopAuth.attach(this, it, lifecycleScope)
                // So do agents asking for the human (desktop `phone-notify`).
                AgentNotifications.attach(this, it, lifecycleScope)
                // Conversation mode: push-to-talk out, the spoken reply in.
                Conversation.attach(this, it, lifecycleScope)
                AudioRouteMonitor.attach(this, it, lifecycleScope)
                // The desk's visualizer: the bands of what plays here.
                PhoneSpectrum.attach(this, it, lifecycleScope)
            }
        }

        // The music desk: a second, media-only link (MusicDesk). Never to the
        // paired desk itself: two links to one phone-link would evict each
        // other on every reconnect.
        // Media only, so it needs Notification access; granted later, the next
        // resume comes through here again and opens it.
        if (musicLink == null && MediaSessionListener.isAccessGranted(this)) {
            val music = MusicDesk.get(this)
            if (music != null && music.host != host && music.host !in LinkHosts.all(this)) {
                Log.i(TAG, "music desk candidates: ${music.hosts.joinToString(", ")}")
                musicLink = ControlChannelClient(
                    context = this,
                    scope = lifecycleScope,
                    hosts = music.hosts,
                    port = ControlChannelClient.PORT_DEFAULT,
                    normalizedPsk = music.code,
                    mediaOnly = true,
                ).also {
                    it.start()
                    MusicDesk.publish(it)
                }
            }
        }

        // Reverse command channel (desktop -> phone): bind once, run for the
        // service's lifetime. Independent of host config (we listen on all ifaces).
        if (commandJob?.isActive != true) {
            // Only the configured desktop host may send us control commands.
            val listener = CommandUdpListener(COMMAND_PORT, host).also { commandListener = it }
            commandJob = lifecycleScope.launch(Dispatchers.IO) { listener.listen() }
        }

        if (beaconJob?.isActive != true) {
            beaconJob = lifecycleScope.launch(Dispatchers.IO) {
                _serviceState.value = ServiceState.Running(host)
                while (isActive) {
                    val s = MediaSessionListener.state.value
                    val lk = link
                    val linkState = lk?.state?.value ?: ControlChannelClient.LinkState.Disconnected
                    val linked = linkState is ControlChannelClient.LinkState.Connected

                    if (linked && lk != null) {
                        // Push deltas (the client dedupes; the desktop derives
                        // presence from the connection itself).
                        lk.sendMedia(s.isPlaying, s.sessionCount)
                        lk.sendNowPlaying(s)
                    }
                    val ml = musicLink
                    val musicState = ml?.state?.value ?: ControlChannelClient.LinkState.Disconnected
                    if (ml != null && musicState is ControlChannelClient.LinkState.Connected) {
                        ml.sendMedia(s.isPlaying, s.sessionCount)
                        ml.sendNowPlaying(s)
                    }
                    // Repaint the UI only when something user-visible changed.
                    val current = _serviceState.value
                    if (current is ServiceState.Running) {
                        val next = current.copy(
                            lastIsPlaying = s.isPlaying,
                            lastSessionCount = s.sessionCount,
                            listenerConnected = s.listenerConnected,
                            linkConnected = linked,
                        )
                        if (next != current) _serviceState.value = next
                    }
                    // Fully event-driven: sleep until the media state OR the
                    // link state changes. Zero idle traffic, zero wakeups.
                    val cur = Triple(s, linkState, musicState)
                    val down = kotlinx.coroutines.flow.flowOf<ControlChannelClient.LinkState>(ControlChannelClient.LinkState.Disconnected)
                    combine(MediaSessionListener.state, lk?.state ?: down, ml?.state ?: down) { a, b, c -> Triple(a, b, c) }
                        .first { it != cur }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        beaconJob?.cancel()
        beaconJob = null
        ControlChannelClient.publish(null)
        Link.detach()
        Conversation.detach()
        link?.stop()
        link = null
        MusicDesk.publish(null)
        musicLink?.stop()
        musicLink = null
        commandListener?.close()
        commandListener = null
        commandJob?.cancel()
        commandJob = null
        _serviceState.value = ServiceState.Idle("Stopped")
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    /**
     * The single primary host — still what the command listener (UDP 4904)
     * accepts commands from. Only the control channel races the full candidate
     * list (see LinkHosts): the UDP path is unauthenticated, so "whichever
     * address answers" is not a question it may safely ask.
     */
    private fun readHostPref(): String = LinkHosts.primary(this)

    private fun readPskPref(): String {
        val prefs = getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        return PairingCrypto.normalize(prefs.getString(PairingCrypto.PREFS_KEY_PSK, "") ?: "")
    }

    /** The Link notification, from the real state: linked or not. */
    private fun linkNotification(): Notification {
        val linked = ControlChannelClient.current.value?.sessionReady == true
        val host = Prefs.of(this).getString(Prefs.KEY_HOST, "") ?: ""
        return Notifications.link(this, linked, host)
    }

    /** Keep it honest: re-post when the link comes or goes. */
    private fun watchLinkNotification() {
        lifecycleScope.launch {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            Link.client.flatMapLatest { c ->
                if (c == null) kotlinx.coroutines.flow.flowOf(false)
                else combine(c.state, c.bridgeUp) { _, _ -> c.sessionReady }
            }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, linkNotification()) }
                }
        }
    }

    private fun startInForeground() {
        val notif: Notification = linkNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
        if (!watching) { watching = true; watchLinkNotification() }
    }
    private var watching = false

    sealed class ServiceState {
        data class Idle(val reason: String) : ServiceState()
        data class Running(
            val host: String,
            val lastIsPlaying: Boolean = false,
            val lastSessionCount: Int = 0,
            val listenerConnected: Boolean = false,
            /** True while the slink control channel is authenticated + up. */
            val linkConnected: Boolean = false,
        ) : ServiceState()
    }

    companion object {
        private const val TAG = "MediaSessionBeacon"
        const val COMMAND_PORT = 4904      // desktop -> phone, control commands
        const val NOTIF_ID = 43

        private val _serviceState = MutableStateFlow<ServiceState>(ServiceState.Idle("Not started"))
        val serviceState: StateFlow<ServiceState> = _serviceState.asStateFlow()

        /** Whether there is a link to run: the paired desk's, or the music desk's ([LinkGate]). */
        private fun wanted(context: Context, access: Boolean): Boolean =
            LinkGate.desk(
                LinkHosts.primary(context),
                Prefs.of(context).getString(Prefs.KEY_PSK, "").orEmpty(),
                DevicePairing.get(context) != null,
            ) || LinkGate.musicDesk(MusicDesk.get(context) != null, access)

        /** Start the link if there is a desk to link to; logs why when it does not. Safe to call repeatedly. */
        fun ensure(context: Context, why: String) {
            val access = MediaSessionListener.isAccessGranted(context)
            if (!wanted(context, access)) { Log.i(TAG, "ensure($why): not paired, link not started"); return }
            Log.i(TAG, "ensure($why): starting link (notification access ${if (access) "granted" else "not granted: media off"})")
            start(context)
        }

        /** Bounce the link onto a new pairing / host (or end it after an unpair). */
        fun restart(context: Context, why: String) {
            stop(context)
            // Another pairing, or none: the last one's pictures go.
            kotlin.concurrent.thread(name = "pictures-check") { Pictures.check(context.applicationContext); FileCache.check(context.applicationContext) }
            ensure(context, why)
        }

        private fun start(context: Context) {
            val i = Intent(context, MediaSessionBeaconService::class.java)
            // A pairing check can outlive the app being in front, and Android 12+
            // then refuses the start (an IllegalStateException). The next resume
            // starts it.
            try {
                context.startForegroundService(i)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "start refused: ${e.message}")
            }
        }

        private fun stop(context: Context) {
            context.stopService(Intent(context, MediaSessionBeaconService::class.java))
        }
    }
}
