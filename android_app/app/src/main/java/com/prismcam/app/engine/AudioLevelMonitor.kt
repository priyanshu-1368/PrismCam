package com.prismcam.app.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

data class AudioMeterState(
    val level: Float = 0f,
    val bars: List<Float> = List(BAR_COUNT) { 0.08f }
) {
    companion object {
        const val BAR_COUNT = 24
    }
}

class AudioLevelMonitor(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null
    @Volatile
    private var muted: Boolean = false

    private val _state = MutableStateFlow(AudioMeterState())
    val state: StateFlow<AudioMeterState> = _state.asStateFlow()

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (isMuted) {
            _state.value = AudioMeterState(
                level = 0f,
                bars = List(AudioMeterState.BAR_COUNT) { 0.06f }
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (monitorJob?.isActive == true) return
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            _state.value = AudioMeterState()
            return
        }

        monitorJob = scope.launch {
            val sampleRate = 16_000
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
            if (minBuffer <= 0) return@launch

            val bufferSize = maxOf(minBuffer, 1024)
            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelConfig,
                    encoding,
                    bufferSize
                )
            } catch (_: Exception) {
                return@launch
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@launch
            }

            val samples = ShortArray(512)
            val bars = ArrayDeque<Float>(AudioMeterState.BAR_COUNT)
            repeat(AudioMeterState.BAR_COUNT) { bars.addLast(0.08f) }

            try {
                recorder.startRecording()
                while (isActive) {
                    if (muted) {
                        for (i in bars.indices) {
                            bars[i] = 0.06f
                        }
                        _state.value = AudioMeterState(level = 0f, bars = bars.toList())
                        delay(80L)
                        continue
                    }

                    val read = recorder.read(samples, 0, samples.size)
                    if (read > 0) {
                        var sumSquares = 0.0
                        for (i in 0 until read) {
                            val normalized = samples[i] / 32768.0
                            sumSquares += normalized * normalized
                        }
                        val rms = sqrt(sumSquares / read).toFloat()
                        val boosted = (rms * 5.2f).coerceIn(0.06f, 1.0f)

                        bars.removeFirst()
                        bars.addLast(boosted)
                        _state.value = AudioMeterState(
                            level = boosted,
                            bars = bars.toList()
                        )
                    }
                    delay(45L)
                }
            } catch (_: Exception) {
                // Recorder stopped or interrupted
            } finally {
                try {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                } catch (_: Exception) {
                    // Ignored
                }
                recorder.release()
            }
        }
    }

    fun stop() {
        monitorJob?.cancel()
        monitorJob = null
        _state.value = AudioMeterState()
    }

    fun release() {
        stop()
        scope.cancel()
    }
}
