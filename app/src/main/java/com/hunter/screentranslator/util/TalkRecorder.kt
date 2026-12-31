package com.hunter.screentranslator.util

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One short turn. Keep 16 kHz mono PCM in memory and release the mic before inference. */
internal class TalkRecorder {
    @Volatile private var finished = false
    fun finish() { finished = true }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    suspend fun capture(): ByteArray = withContext(Dispatchers.IO) {
        val rate = 16000
        val mono = AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.ENCODING_PCM_16BIT
        val buffer = AudioRecord.getMinBufferSize(rate, mono, format)
        check(buffer > 0) { "设备不支持 16 kHz 录音" }
        val mic = AudioRecord(MediaRecorder.AudioSource.MIC, rate, mono, format, maxOf(buffer, 8192))
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "麦克风不可用" }
            ensureActive()
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "无法启动麦克风" }
            val audio = ByteArray(20 * rate * 2)
            var size = 0
            while (size < audio.size && !finished) {
                ensureActive()
                val read = mic.read(audio, size, minOf(1600, audio.size - size))
                check(read > 0) { "录音中断" }
                size += read
            }
            audio.copyOf(size)
        } finally {
            try {
                if (mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) mic.stop()
            } finally {
                mic.release()
            }
        }
    }
}
