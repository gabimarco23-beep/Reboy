package com.reboy.emulator

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/** Sortie son des moteurs : stéréo 16 bits à 48 kHz. */
class AudioOutput {
    private val sampleRate = 48_000
    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
        )
        .setBufferSizeInBytes(
            AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 2,
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()

    init {
        track.play()
    }

    fun setVolume(volume: Float) {
        track.setVolume(volume.coerceIn(0f, 1f))
    }

    fun write(samples: ShortArray) {
        track.write(samples, 0, samples.size, AudioTrack.WRITE_NON_BLOCKING)
    }

    /**
     * Écrit tout le son, en attendant la place si besoin (au plus [maxWaitMs]).
     * Le fil d'émulation se cale ainsi sur l'horloge du son : pas de craquements.
     */
    fun writePaced(samples: ShortArray, maxWaitMs: Long = 60) {
        var offset = 0
        val deadline = System.nanoTime() + maxWaitMs * 1_000_000
        while (offset < samples.size) {
            val n = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)
            if (n < 0) return
            offset += n
            if (offset < samples.size) {
                if (System.nanoTime() > deadline) return
                Thread.sleep(1)
            }
        }
    }

    fun pause() = track.pause()
    fun resume() = track.play()

    fun release() {
        runCatching { track.stop() }
        track.release()
    }
}
