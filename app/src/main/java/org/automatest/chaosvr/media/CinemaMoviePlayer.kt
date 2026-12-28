// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import org.automatest.chaosvr.gl.ImuSensorDriver
import java.io.File

/**
 * Hardware-accelerated local movie player outputting directly onto ChaosVrGlRenderer's SurfaceTexture
 * for zero-buffering offline playback, paired with head-tracked multi-channel HRTF surround audio.
 */
class CinemaMoviePlayer(
    private val context: Context,
    private val imuDriver: ImuSensorDriver,
    private val onStateChanged: (playing: Boolean, title: String?, channels: Int) -> Unit,
) {
    private val surroundDecoder = SurroundAudioDecoder(context, imuDriver)
    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var currentTitle: String? = null
    private var usingHrtfAudio = false
    private var activeVideoSource: MediaDataSource? = null
    private var activeAudioSource: MediaDataSource? = null

    fun attachSurface(surface: Surface) {
        videoSurface = surface
        mediaPlayer?.setSurface(surface)
    }

    fun setRoomPreset(presetIndex: Int) {
        surroundDecoder.roomPresetIndex = presetIndex.coerceIn(0, 2)
    }

    fun openAndPlay(file: File? = null, uri: Uri? = null, title: String): Boolean {
        val surface = videoSurface ?: return false
        release()
        return try {
            val mp = MediaPlayer()
            when {
                file != null && file.isFile -> mp.setDataSource(file.absolutePath)
                uri != null -> mp.setDataSource(context, uri)
                else -> {
                    mp.release()
                    return false
                }
            }
            mp.setSurface(surface)
            mp.isLooping = true
            mp.setOnPreparedListener { prepared ->
                usingHrtfAudio = surroundDecoder.start(file, uri)
                if (usingHrtfAudio) {
                    prepared.setVolume(0f, 0f)
                } else {
                    // Fallback volume attenuation (~ -18 dB safe floor) when codec unavailable.
                    prepared.setVolume(0.12f, 0.12f)
                }
                prepared.start()
                currentTitle = title
                onStateChanged(true, title, surroundDecoder.channelCount())
            }
            mp.prepareAsync()
            mediaPlayer = mp
            true
        } catch (_: Throwable) {
            onStateChanged(false, null, 0)
            false
        }
    }

    /**
     * Streams video and multi-channel surround audio directly over a pinned TLSv1.3 MediaDataSource.
     */
    fun openAndPlayStream(dataSourceFactory: () -> MediaDataSource, title: String): Boolean {
        val surface = videoSurface ?: return false
        release()
        return try {
            val videoDs = dataSourceFactory()
            val audioDs = dataSourceFactory()
            activeVideoSource = videoDs
            activeAudioSource = audioDs
            val mp = MediaPlayer()
            mp.setDataSource(videoDs)
            mp.setSurface(surface)
            mp.isLooping = true
            mp.setOnPreparedListener { prepared ->
                usingHrtfAudio = surroundDecoder.startStream(audioDs)
                if (usingHrtfAudio) {
                    prepared.setVolume(0f, 0f)
                } else {
                    prepared.setVolume(0.12f, 0.12f)
                }
                prepared.start()
                currentTitle = title
                onStateChanged(true, title, surroundDecoder.channelCount())
            }
            mp.prepareAsync()
            mediaPlayer = mp
            true
        } catch (_: Throwable) {
            release()
            onStateChanged(false, null, 0)
            false
        }
    }

    fun togglePlayPause(): Boolean {
        val mp = mediaPlayer ?: return false
        return try {
            if (mp.isPlaying) {
                mp.pause()
                surroundDecoder.setPaused(true)
                onStateChanged(false, currentTitle, surroundDecoder.channelCount())
                false
            } else {
                mp.start()
                surroundDecoder.setPaused(false)
                onStateChanged(true, currentTitle, surroundDecoder.channelCount())
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun isPlaying(): Boolean = try {
        mediaPlayer?.isPlaying == true
    } catch (_: Throwable) {
        false
    }

    fun release() {
        surroundDecoder.stop()
        usingHrtfAudio = false
        try {
            mediaPlayer?.stop()
        } catch (_: Throwable) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Throwable) {
        }
        mediaPlayer = null
        try {
            activeVideoSource?.close()
        } catch (_: Throwable) {
        }
        try {
            activeAudioSource?.close()
        } catch (_: Throwable) {
        }
        activeVideoSource = null
        activeAudioSource = null
        currentTitle = null
    }
}
