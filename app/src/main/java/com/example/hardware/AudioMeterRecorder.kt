package com.example.hardware

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

class AudioMeterRecorder(
    private val onAudioLevels: (leftDb: Float, rightDb: Float) -> Unit
) {
    private var meterJob: Job? = null

    @SuppressLint("MissingPermission")
    fun startMetering(scope: CoroutineScope, hasAudioPermission: Boolean) {
        if (!hasAudioPermission) return
        stopMetering()
        meterJob = scope.launch(Dispatchers.IO) {
            val sampleRate = 48000
            val channelConfig = AudioFormat.CHANNEL_IN_STEREO
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) return@launch

            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.UNPROCESSED,
                    sampleRate,
                    channelConfig,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrElse {
                runCatching {
                    AudioRecord(
                        MediaRecorder.AudioSource.CAMCORDER,
                        sampleRate,
                        channelConfig,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                }.getOrNull()
            } ?: return@launch

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@launch
            }

            val buffer = ShortArray(minBuf / 2)
            runCatching {
                recorder.startRecording()
                while (isActive) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 1) {
                        var sumL = 0.0
                        var sumR = 0.0
                        var count = 0
                        var i = 0
                        while (i + 1 < read) {
                            val l = buffer[i].toDouble() / 32768.0
                            val r = buffer[i + 1].toDouble() / 32768.0
                            sumL += l * l
                            sumR += r * r
                            count++
                            i += 2
                        }
                        if (count > 0) {
                            val rmsL = sqrt(sumL / count).coerceAtLeast(1e-6)
                            val rmsR = sqrt(sumR / count).coerceAtLeast(1e-6)
                            val dbL = (20.0 * log10(rmsL)).toFloat().coerceIn(-60f, 0f)
                            val dbR = (20.0 * log10(rmsR)).toFloat().coerceIn(-60f, 0f)
                            onAudioLevels(dbL, dbR)
                        }
                    }
                }
            }
            runCatching {
                recorder.stop()
                recorder.release()
            }
        }
    }

    fun stopMetering() {
        meterJob?.cancel()
        meterJob = null
        onAudioLevels(-60f, -60f)
    }
}
