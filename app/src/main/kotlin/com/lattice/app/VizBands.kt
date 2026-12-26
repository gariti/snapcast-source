package com.lattice.app

import org.jtransforms.fft.DoubleFFT_1D
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One Visualizer capture (8-bit unsigned mono, scaled so its own peak fills
 * the range) → the 45 log-spaced bands (0..100) of [SpectrumUdpSink].
 *
 * The scaling makes the bands independent of the phone's volume but also hides
 * how loud the moment is, so the measured RMS puts that back: a moment is as
 * tall as it is loud next to the loudest of the last while ([refDb], which
 * sinks slowly). High notes carry less energy than low ones in all music;
 * [TILT_DB] per octave evens that out, or the right-hand bars never move.
 */
class VizBands(private val sampleRateHz: Int, private val size: Int, private val numBands: Int = 45) {
    private val fft = DoubleFFT_1D(size.toLong())
    private val window = DoubleArray(size) { 0.5 * (1.0 - cos(2.0 * PI * it / (size - 1))) }
    private val buf = DoubleArray(size)
    private val low = IntArray(numBands)
    private val high = IntArray(numBands)
    private val tilt = DoubleArray(numBands)
    private var refDb = Double.NaN

    init {
        val lo = ln(40.0)
        val hi = ln(min(16000.0, sampleRateHz / 2.0 - 1.0))
        val binHz = sampleRateHz.toDouble() / size
        for (i in 0 until numBands) {
            val from = exp(lo + (hi - lo) * i / numBands)
            val to = exp(lo + (hi - lo) * (i + 1) / numBands)
            low[i] = max(1, (from / binHz).toInt()).coerceAtMost(size / 2 - 1)
            high[i] = max(low[i] + 1, (to / binHz).toInt()).coerceAtMost(size / 2)
            tilt[i] = TILT_DB * max(0.0, ln(from / 100.0) / ln(2.0))
        }
    }

    /** [rmsDb] is the real loudness of the moment, in dB below full scale. */
    fun of(wave: ByteArray, rmsDb: Double): SpectrumPipeline.Frame {
        if (rmsDb <= SILENCE_DB) return SpectrumPipeline.Frame(IntArray(numBands), 0, false)
        refDb = if (refDb.isNaN()) rmsDb else max(rmsDb, refDb - REF_FALL_DB)
        val moment = (rmsDb - refDb).coerceAtLeast(-RANGE_DB)

        for (i in 0 until size) buf[i] = ((wave[i].toInt() and 0xFF) - 128) / 128.0 * window[i]
        fft.realForward(buf)
        val out = IntArray(numBands) { b ->
            var peak = 0.0
            for (k in low[b] until high[b]) {
                val re = buf[2 * k]
                val im = buf[2 * k + 1]
                peak = max(peak, sqrt(re * re + im * im))
            }
            // A full-scale tone is 1: size/2 for the FFT, 0.5 for the window.
            val db = 20.0 * log10(max(peak * 4.0 / size, 1e-9)) + tilt[b] + moment
            ((db - TOP_DB + RANGE_DB) * 100.0 / RANGE_DB).toInt().coerceIn(0, 100)
        }
        return SpectrumPipeline.Frame(out, out.sum() / numBands, false)
    }

    companion object {
        const val SILENCE_DB = -80.0
        private const val TILT_DB = 2.5
        private const val TOP_DB = -8.0
        private const val RANGE_DB = 42.0
        /** Per frame, at 15 a second: about 1 dB a second. */
        private const val REF_FALL_DB = 0.07
    }
}
