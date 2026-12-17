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

    fun pause() = track.pause()
    fun resume() = track.play()

    fun release() {
        runCatching { track.stop() }
        track.release()
    }
}
