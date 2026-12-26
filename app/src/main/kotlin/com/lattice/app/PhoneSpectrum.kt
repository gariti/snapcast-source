package com.lattice.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The spectrum of what this phone plays, measured here and sent to the desk
 * (UDP, the frames of [SpectrumUdpSink]) for the visualizer in its taskbar.
 *
 * Android's Visualizer on the output mix needs the microphone permission and
 * no screen-capture question, unlike [AudioCaptureService], which wins while
 * it runs. Nothing is recorded or sent but 45 band heights.
 *
 * It costs battery, so it runs only while all of these hold: the desk asked
 * within [LEASE_MS] (it repeats itself each minute while it draws the bands),
 * the link is up, and something plays through this phone itself (a cast plays
 * elsewhere: there is nothing here to measure).
 */
object PhoneSpectrum {
    private const val TAG = "PhoneSpectrum"
    private const val LEASE_MS = 90_000L
    private const val FRAME_MS = 66L
    /** Silence this long is not sent any more: the desk then sees no stream. */
    private const val SILENT_FRAMES = 30

    private val wanted = MutableStateFlow(false)
    @Volatile private var wantedUntil = 0L

    /** The desk draws the bands: measure for the next [LEASE_MS]. */
    fun want() {
        wantedUntil = SystemClock.elapsedRealtime() + LEASE_MS
        wanted.value = true
    }

    fun drop() { wanted.value = false }

    fun attach(context: Context, link: ControlChannelClient, scope: CoroutineScope): Job {
        val app = context.applicationContext
        return scope.launch(Dispatchers.IO) {
            combine(wanted, link.state, MediaSessionListener.state, AudioCaptureService.state) { w, l, m, c ->
                w && l is ControlChannelClient.LinkState.Connected && m.isPlaying && !m.volumeRemote &&
                    (c is ConnectionState.Idle || c is ConnectionState.Failed)
            }.distinctUntilChanged().collectLatest { on ->
                val host = link.linkedHost
                if (on && host != null) measure(app, host)
            }
        }
    }

    private suspend fun measure(context: Context, host: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "no microphone permission: the desk gets no spectrum")
            return drop()
        }
        var viz: Visualizer? = null
        var sink: SpectrumUdpSink? = null
        try {
            // Refused (RuntimeException) or not enabled: the desk's next ask,
            // a minute on, tries again.
            val v = Visualizer(0).also { viz = it }
            v.enabled = false
            val range = Visualizer.getCaptureSizeRange()
            v.captureSize = 1024.coerceIn(range[0], range[1])
            v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            v.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            check(v.setEnabled(true) == Visualizer.SUCCESS) { "not enabled" }
            val wave = ByteArray(v.captureSize)
            val bands = VizBands(v.samplingRate / 1000, wave.size)
            val out = SpectrumUdpSink(host, SPECTRUM_PORT).also { sink = it }
            val loud = Visualizer.MeasurementPeakRms()
            Log.i(TAG, "measuring: ${v.samplingRate / 1000} Hz, ${wave.size} samples, to $host")
            var silent = 0
            var said = false
            while (SystemClock.elapsedRealtime() < wantedUntil) {
                if (v.getWaveForm(wave) == Visualizer.SUCCESS && v.getMeasurementPeakRms(loud) == Visualizer.SUCCESS) {
                    val frame = bands.of(wave, loud.mRms / 100.0)
                    silent = if (frame.level == 0) silent + 1 else 0
                    if (silent <= SILENT_FRAMES) out.send(frame)
                    if (!said && frame.level > 0) {
                        said = true
                        Log.i(TAG, "sound: level ${frame.level}, rms ${loud.mRms / 100} dB")
                    }
                }
                delay(FRAME_MS)
            }
            drop()
        } catch (e: RuntimeException) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "the phone's sound cannot be measured: ${e.message}")
            drop()
        } finally {
            runCatching { viz?.enabled = false }
            runCatching { viz?.release() }
            sink?.close()
            Log.i(TAG, "stopped")
        }
    }
}
