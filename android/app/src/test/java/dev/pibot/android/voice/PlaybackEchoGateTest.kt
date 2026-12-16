package dev.pibot.android.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PlaybackEchoGateTest {
    private fun pcm(values: List<Int>): ByteArray = ByteBuffer.allocate(values.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach { putShort(it.toShort()) } }.array()

    @Test fun delayedAttenuatedInvertedEchoDoesNotTriggerInterruption() {
        val gate = PlaybackEchoGate()
        val random = Random(4)
        val speaker = List(18000) { random.nextInt(-8000, 8000) }
        gate.playback(pcm(speaker), 0)
        for (i in 0..5) {
            val echo = pcm(speaker.drop(10531 + i * 640).take(640).map { -it / 3 + random.nextInt(-150, 150) })
            val decision = gate.mic(echo, i < 4, i * 40L)
            assertFalse(decision.interrupt)
            assertArrayEquals(ByteArray(1280), decision.pcm)
        }
    }

    @Test fun doubleTalkInterruptsWithFirstSyllableAndQuietSpeechPassesAfterPlayback() {
        val gate = PlaybackEchoGate()
        val random = Random(6)
        val speaker = List(4000) { random.nextInt(-5000, 5000) }
        gate.playback(pcm(speaker), 0)
        val mixed = pcm(speaker.take(1280).map { it / 5 + random.nextInt(-4000, 4000) })
        assertTrue(gate.mic(mixed.copyOf(1280), true, 40).pcm.isEmpty())
        val second = gate.mic(mixed.copyOfRange(1280, 2560), true, 80)
        assertTrue(second.interrupt)
        assertArrayEquals(mixed, second.pcm)
        val quiet = pcm(List(640) { 20 })
        assertArrayEquals(quiet, gate.mic(quiet, false, 900).pcm)
    }

    @Test fun speakerProtectionBlocksDistortedOutputAndTailWithoutBlockingNextTurn() {
        val gate = PlaybackEchoGate()
        val loud = pcm(List(640) { if (it % 3 == 0) -16000 else 16000 })
        for (i in 0..20) {
            val result = gate.mic(loud, i <= 11, i * 40L, protectSpeaker = true)
            assertFalse(result.interrupt)
            assertArrayEquals(ByteArray(1280), result.pcm)
        }
        assertArrayEquals(loud, gate.mic(loud, false, 840, protectSpeaker = true).pcm)
    }

    @Test fun mutingDiscardsBufferedSpeech() {
        val gate = PlaybackEchoGate()
        gate.mic(pcm(List(640) { 1500 }), true, 100)
        gate.reset()
        assertArrayEquals(ByteArray(1280), gate.mic(ByteArray(1280), false, 101).pcm)
    }
}
