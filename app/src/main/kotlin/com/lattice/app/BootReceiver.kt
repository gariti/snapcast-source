package com.lattice.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the desk link back up after a reboot, and with it the media beacon, so
 * background / cast playback is detected without the user opening the app.
 *
 * Why this exists: MediaSessionBeaconService was previously only started from
 * MainActivity.onResume(), so after a reboot (or the OS killing the app) the
 * desktop never saw "music is playing" until the app was foregrounded — the
 * whole light show (riri colour wash + CircleWave rings, both gated on
 * PhoneSpectrumService.mediaSessionPlaying) stayed dark until then.
 *
 * Starts whenever the phone is paired. The same service carries the desk link
 * (sessions, desktop auth, agent notifications), which needs no Notification
 * access; only its media half does, and that half idles without the grant.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) {
            return
        }

        MediaSessionBeaconService.ensure(context, "boot")
    }
}
