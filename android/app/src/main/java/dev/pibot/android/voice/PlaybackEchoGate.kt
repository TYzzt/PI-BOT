package dev.pibot.android.voice

import kotlin.math.sqrt

/**
 * Residual speaker echo after Android's hardware AEC. Compare the mic to recent
 * 16 kHz playback at different delays, independently of gain and polarity.
 * Keep a short onset buffer so a person can interrupt without losing a syllable.
 */
internal class PlaybackEchoGate {
    data class Decision(val pcm: ByteArray, val interrupt: Boolean = false)

    private val history = IntArray(16384)
    private val mask = history.lastIndex
    private var head = 0
    private var used = 0
    private var lastOutput = -10000L
    private var nearUntil = -1L
    private var onset: ByteArray? = null

    @Synchronized fun playback(pcm: ByteArray, now: Long) {
        if (now - lastOutput > 1100) used = 0
        lastOutput = now
        for (i in 0 until pcm.size / 2) {
            history[head] = sample(pcm, i)
            head = (head + 1) and mask
        }
        used = minOf(history.size, used + pcm.size / 2)
    }

    @Synchronized fun reset() {
        onset = null
        nearUntil = -1L
        used = 0
        lastOutput = -10000L
    }

    @Synchronized fun mic(pcm: ByteArray, playing: Boolean, now: Long, protectSpeaker: Boolean = false): Decision {
        // A device may apply nonlinear speaker processing, leaving no usable correlation.
        // In protected mode never forward speaker output, even during the onset grace period.
        if (protectSpeaker && (playing || now - lastOutput <= 360)) {
            if (playing) lastOutput = now
            onset = null
            nearUntil = -1L
            return Decision(ByteArray(pcm.size))
        }
        if (playing) lastOutput = now
        if (now < nearUntil || (!playing && now - lastOutput > 260)) {
            val output = onset?.plus(pcm) ?: pcm
            onset = null
            return Decision(output)
        }
        val n = pcm.size / 2
        var energy = 0.0
        for (i in 0 until n step 8) {
            val v = sample(pcm, i).toDouble()
            energy += v * v
        }
        val rms = sqrt(energy / maxOf(1, (n + 7) / 8))
        if (rms < 420 || resemblesPlayback(pcm, n, energy)) {
            onset = null
            return Decision(ByteArray(pcm.size))
        }
        val first = onset
        if (first == null) {
            onset = pcm
            return Decision(ByteArray(0))
        }
        onset = null
        nearUntil = now + 450
        return Decision(first + pcm, interrupt = playing)
    }

    private fun resemblesPlayback(pcm: ByteArray, n: Int, energy: Double): Boolean {
        if (n < 320 || used < n) return false
        // Examine every sample offset. Each comparison uses 1/8 of the samples.
        val mic = IntArray((n + 7) / 8) { sample(pcm, it * 8) }
        for (delay in 0..(used - n)) {
            var cross = 0.0
            var refEnergy = 0.0
            var index = head - n - delay
            for (i in mic.indices) {
                val ref = history[index and mask].toDouble()
                cross += mic[i] * ref
                refEnergy += ref * ref
                index += 8
            }
            if (refEnergy > 0 && cross * cross > 0.36 * energy * refEnergy) return true
        }
        return false
    }

    private fun sample(bytes: ByteArray, index: Int): Int =
        (bytes[index * 2].toInt() and 255) or (bytes[index * 2 + 1].toInt() shl 8)
}
