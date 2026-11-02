package com.cardashcam.app.ui.player

import android.media.MediaPlayer
import android.view.SurfaceHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Immutable UI state for the video playback screen.
 */
data class VideoPlayerUiState(
    val isPreparing: Boolean = true,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isCompleted: Boolean = false,
    val errorMessage: String? = null,
    val isControlsVisible: Boolean = true
) {
    val progress: Float
        get() = if (durationMs > 0) (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Encapsulated playback controller and state holder using Android's native [MediaPlayer].
 * Handles hardware video decoding, background state progress tracking, and safe error recovery.
 */
class VideoPlayerStateHolder(
    private val filePath: String,
    private val coroutineScope: CoroutineScope,
    private val mediaPlayerFactory: () -> MediaPlayer = { MediaPlayer() }
) {

    private val _uiState = MutableStateFlow(VideoPlayerUiState())
    val uiState: StateFlow<VideoPlayerUiState> = _uiState.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var surfaceHolder: SurfaceHolder? = null
    private var isPrepared = false

    fun attachSurface(holder: SurfaceHolder) {
        this.surfaceHolder = holder
        if (mediaPlayer == null) {
            initializePlayer()
        } else {
            try {
                mediaPlayer?.setDisplay(holder)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Failed to attach display surface: ${e.message}") }
            }
        }
    }

    fun detachSurface() {
        this.surfaceHolder = null
        try {
            mediaPlayer?.setDisplay(null)
        } catch (ignored: Exception) {
        }
    }

    private fun initializePlayer() {
        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) {
            _uiState.update {
                it.copy(
                    isPreparing = false,
                    errorMessage = "Recording file cannot be found or is empty."
                )
            }
            return
        }

        try {
            val player = mediaPlayerFactory()
            mediaPlayer = player

            surfaceHolder?.let { player.setDisplay(it) }

            player.setDataSource(file.absolutePath)
            player.setOnPreparedListener { mp ->
                isPrepared = true
                val duration = mp.duration.toLong().coerceAtLeast(0L)
                _uiState.update {
                    it.copy(
                        isPreparing = false,
                        durationMs = duration,
                        errorMessage = null
                    )
                }
                play()
            }

            player.setOnCompletionListener {
                _uiState.update {
                    it.copy(
                        isPlaying = false,
                        isCompleted = true,
                        currentPositionMs = it.durationMs
                    )
                }
                stopProgressTicker()
            }

            player.setOnErrorListener { _, what, extra ->
                _uiState.update {
                    it.copy(
                        isPreparing = false,
                        isPlaying = false,
                        errorMessage = "Playback failed (Error code $what, extra $extra). File may be corrupted."
                    )
                }
                stopProgressTicker()
                true
            }

            player.prepareAsync()
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isPreparing = false,
                    errorMessage = "Error initializing player: ${e.message ?: "Unknown error"}"
                )
            }
        }
    }

    fun play() {
        val player = mediaPlayer ?: return
        if (!isPrepared) return

        try {
            if (_uiState.value.isCompleted) {
                player.seekTo(0)
                _uiState.update { it.copy(isCompleted = false, currentPositionMs = 0L) }
            }
            player.start()
            _uiState.update { it.copy(isPlaying = true) }
            startProgressTicker()
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = "Playback error: ${e.message}") }
        }
    }

    fun pause() {
        val player = mediaPlayer ?: return
        if (!isPrepared) return

        try {
            if (player.isPlaying) {
                player.pause()
            }
            _uiState.update { it.copy(isPlaying = false) }
            stopProgressTicker()
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = "Pause error: ${e.message}") }
        }
    }

    fun togglePlayPause() {
        if (_uiState.value.isPlaying) {
            pause()
        } else {
            play()
        }
    }

    fun seekTo(positionMs: Long) {
        val player = mediaPlayer ?: return
        if (!isPrepared) return

        val clamped = positionMs.coerceIn(0L, _uiState.value.durationMs)
        try {
            player.seekTo(clamped.toInt())
            _uiState.update {
                it.copy(
                    currentPositionMs = clamped,
                    isCompleted = clamped >= it.durationMs
                )
            }
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = "Seek error: ${e.message}") }
        }
    }

    fun toggleControlsVisibility() {
        _uiState.update { it.copy(isControlsVisible = !it.isControlsVisible) }
    }

    private fun startProgressTicker() {
        stopProgressTicker()
        progressJob = coroutineScope.launch {
            while (isActive) {
                val player = mediaPlayer
                if (player != null && isPrepared) {
                    try {
                        val current = player.currentPosition.toLong()
                        _uiState.update { it.copy(currentPositionMs = current) }
                    } catch (ignored: Exception) {
                    }
                }
                delay(250L)
            }
        }
    }

    private fun stopProgressTicker() {
        progressJob?.cancel()
        progressJob = null
    }

    fun release() {
        stopProgressTicker()
        isPrepared = false
        try {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.stop()
                }
                player.reset()
                player.release()
            }
        } catch (ignored: Exception) {
        } finally {
            mediaPlayer = null
        }
    }
}
