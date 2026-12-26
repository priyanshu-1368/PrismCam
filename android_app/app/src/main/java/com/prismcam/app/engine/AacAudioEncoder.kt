package com.prismcam.app.engine

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-demand AAC-LC encoder for DroidCam /v2/audio endpoint.
 * - Uses Microphone (44.1 kHz mono) ONLY when user unmutes Mic.
 * - Uses AudioPlaybackCaptureConfiguration (44.1 kHz stereo) during Screen Share on API 29+.
 */
class AacAudioEncoder(
    private val onConfigReady: (configBytes: ByteArray) -> Unit,
    private val onEncodedAudio: (bytes: ByteArray, ptsUs: Long) -> Unit
) {
    private var recorder: AudioRecord? = null
    private var encoder: MediaCodec? = null
    private var inputThread: Thread? = null
    private var outputThread: Thread? = null
    private val running = AtomicBoolean(false)

    @Volatile
    var audioConfig: ByteArray? = null
        private set

    fun isRunning(): Boolean = running.get()

    @SuppressLint("MissingPermission")
    fun start(mediaProjection: MediaProjection? = null, useDeviceAudio: Boolean = false) {
        if (running.get()) return
        try {
            val deviceAudio = useDeviceAudio && mediaProjection != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            val channelMask = if (deviceAudio) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            val channels = if (deviceAudio) 2 else 1
            val sampleRate = 44100
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
            val bufSize = maxOf(minBuf, 4096)

            val rec = if (deviceAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(cfg)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(channelMask)
                            .build()
                    )
                    .setBufferSizeInBytes(bufSize)
                    .build()
            } else {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
            }

            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return
            }

            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufSize * 2)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()

            recorder = rec
            encoder = enc
            audioConfig = null
            running.set(true)
            rec.startRecording()

            inputThread = Thread({
                val pcm = ByteArray(bufSize)
                while (running.get()) {
                    val read = try { rec.read(pcm, 0, pcm.size) } catch (_: Exception) { break }
                    if (read <= 0) continue
                    val idx = try { enc.dequeueInputBuffer(10_000L) } catch (_: Exception) { break }
                    if (idx >= 0) {
                        val inBuf = enc.getInputBuffer(idx) ?: continue
                        inBuf.clear()
                        inBuf.put(pcm, 0, read)
                        try {
                            enc.queueInputBuffer(idx, 0, read, System.nanoTime() / 1000L, 0)
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
            }, "PrismCam-AacIn").apply { isDaemon = true; start() }

            outputThread = Thread({
                val info = MediaCodec.BufferInfo()
                while (running.get()) {
                    val idx = try { enc.dequeueOutputBuffer(info, 10_000L) } catch (_: Exception) { break }
                    if (idx >= 0) {
                        try {
                            val outBuf = enc.getOutputBuffer(idx)
                            if (outBuf != null && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val bytes = ByteArray(info.size)
                                outBuf.get(bytes)
                                if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                    audioConfig = bytes
                                    onConfigReady(bytes)
                                } else {
                                    onEncodedAudio(bytes, info.presentationTimeUs)
                                }
                            }
                        } finally {
                            try { enc.releaseOutputBuffer(idx, false) } catch (_: Exception) {}
                        }
                    }
                }
            }, "PrismCam-AacOut").apply { isDaemon = true; start() }

            Log.i(TAG, "Started AAC audio encoder (${if (deviceAudio) "device stereo" else "mic mono"})")
        } catch (e: Exception) {
            Log.w(TAG, "AAC audio encoder start warning: ${e.message}")
            stop()
        }
    }

    fun stop() {
        running.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { inputThread?.interrupt(); inputThread?.join(250) } catch (_: Exception) {}
        inputThread = null
        try { outputThread?.interrupt(); outputThread?.join(250) } catch (_: Exception) {}
        outputThread = null
        try { encoder?.stop(); encoder?.release() } catch (_: Exception) {}
        encoder = null
        audioConfig = null
    }

    companion object {
        private const val TAG = "AacAudioEncoder"
    }
}
