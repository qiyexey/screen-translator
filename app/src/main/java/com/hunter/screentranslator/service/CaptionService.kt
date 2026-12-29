package com.hunter.screentranslator.service

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.api.WhisperClient
import com.hunter.screentranslator.util.Experience
import com.hunter.screentranslator.util.SubtitleTrack
import com.hunter.screentranslator.util.captionText
import com.hunter.screentranslator.util.WavUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Single producer. Live audio favours freshness, the final segment waits for room. */
internal class CaptionQueue<T : Any>(private val dropped: () -> Unit) {
    private val channel = Channel<T>(2)
    operator fun iterator() = channel.iterator()
    fun offer(value: T) {
        val first = channel.trySend(value)
        if (first.isSuccess || first.isClosed) return
        if (channel.tryReceive().isSuccess) dropped()
        channel.trySend(value)
    }
    suspend fun finish(tail: T?) {
        if (tail != null) channel.send(tail)
        channel.close()
    }
    fun cancel() = channel.cancel()
}

class CaptionService : Service() {
    companion object {
        private val state = kotlinx.coroutines.flow.MutableStateFlow(false)
        internal val observing: kotlinx.coroutines.flow.StateFlow<Boolean> = state
        val running get() = state.value
        internal val track = SubtitleTrack()
        internal val draining = kotlinx.coroutines.flow.MutableStateFlow(false)
        internal val skipped = kotlinx.coroutines.flow.MutableStateFlow(0)
        private const val RATE = 16000
        private const val CHANNEL = "live_subtitle"
    }

    private data class Segment(val pcm: ByteArray, val end: Long)
    private val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var ending = false
    private val audio = CaptionQueue<Segment> {
        jobs.launch(Dispatchers.Main) {
            val count = skipped.value + 1
            skipped.value = count
            if (count == 1) Toast.makeText(this@CaptionService,
                getString(R.string.caption_dropped, count), Toast.LENGTH_SHORT).show()
        }
    }
    private var projection: MediaProjection? = null
    private var input: AudioRecord? = null
    private var label: TextView? = null
    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private val hide = Runnable { label?.visibility = android.view.View.INVISIBLE }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { if (!ending) stopSelf() }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "end" || intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent.action == "drain") {
            if (!running) stopSelf()
            else if (!ending) {
                ending = true
                draining.value = true
                runCatching { input?.stop() }
                runCatching { projection?.stop() }
            }
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        if (intent.action !in setOf("playback", "mic")) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val internal = intent.action == "playback"
            val stop = PendingIntent.getService(this, 0, Intent(this, CaptionService::class.java).setAction("end"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val open = PendingIntent.getActivity(this, 1,
                Intent(this, com.hunter.screentranslator.ui.CenterActivity::class.java).putExtra("tab", 1),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val title = getString(R.string.v2_captions)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW))
            val note = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(title).setContentText(getString(R.string.v2_caption_on))
                .setOngoing(true).setContentIntent(open).addAction(0, getString(R.string.v2_stop), stop).build()
            when {
                internal && Build.VERSION.SDK_INT >= 29 ->
                    startForeground(2040, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                !internal && Build.VERSION.SDK_INT >= 30 ->
                    startForeground(2040, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                Build.VERSION.SDK_INT == 29 -> startForeground(2040, note, 0)
                else -> startForeground(2040, note)
            }
            check(Settings.canDrawOverlays(this) && !LiveTranslateService.isRunning())
            check(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            val format = AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val builder = AudioRecord.Builder().setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(8192, AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT) * 2))
            if (internal) {
                if (Build.VERSION.SDK_INT < 29) error("Playback capture unavailable")
                val data = requireNotNull(IntentCompat.getParcelableExtra(intent, "grant", Intent::class.java))
                val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val mp = requireNotNull(manager.getMediaProjection(Activity.RESULT_OK, data))
                projection = mp
                mp.registerCallback(callback, Handler(Looper.getMainLooper()))
                builder.setAudioPlaybackCaptureConfig(AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build())
            } else builder.setAudioSource(MediaRecorder.AudioSource.MIC)
            val record = builder.build()
            input = record
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            display()
            track.clear()
            skipped.value = 0
            state.value = true
            capture(record)
            transcribe()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.v2_caption_error, Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun display() {
        val d = resources.displayMetrics.density
        val text = TextView(this).apply {
            setText(R.string.v2_caption_wait)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            textSize = 17f
            maxLines = 5
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((14*d).toInt(), (8*d).toInt(), (14*d).toInt(), (8*d).toInt())
            background = GradientDrawable().apply { cornerRadius = 12*d; setColor(0xED101822.toInt()) }
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply {
            alpha = 0.78f
            gravity = Gravity.CENTER_HORIZONTAL or (if (Experience.bottom) Gravity.BOTTOM else Gravity.TOP)
            y = (48 * d).toInt()
        }
        wm.addView(text, params)
        label = text
        text.postDelayed(hide, 4500)
    }

    private fun capture(record: AudioRecord) = jobs.launch {
        var bytes = 0L
        var flushing = false
        var tail: Segment? = null
        val split = AudioSegmenter(RATE, 4500) {
            val segment = Segment(it, bytes * 500 / RATE)
            if (flushing) tail = segment else audio.offer(segment)
        }
        val buf = ByteArray(1280)
        try {
            while (isActive && !ending) {
                val n = record.read(buf, 0, buf.size)
                check(n > 0)
                bytes += n
                split.feed(buf, n)
            }
        } catch (_: Exception) {
            if (isActive && !ending) withContext(Dispatchers.Main) {
                Toast.makeText(this@CaptionService, R.string.v2_caption_error, Toast.LENGTH_SHORT).show()
                stopSelf()
            }
        }
        if (isActive && ending) {
            flushing = true
            split.flush()
            audio.finish(tail)
        }
    }

    private fun transcribe() = jobs.launch {
        val p = App.prefs
        val whisper = WhisperClient(p.asrBaseUrl, p.asrApiKey, p.asrModel)
        val src = p.sourceLang
        val dst = p.targetLang
        var failures = 0
        for (clip in audio) {
            try {
                val raw = whisper.transcribe(WavUtils.pcmToWav(clip.pcm), src.takeUnless { it == "auto" }
                    ?.substringBefore('-')).getOrThrow().trim()
                if (raw.isBlank()) continue
                ensureActive()
                val result = try {
                    TranslatorFactory.current().translate(raw, dst, sourceLang = src).getOrThrow()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ""
                }
                ensureActive()
                val shown = captionText(raw, result, Experience.bilingual)
                withContext(Dispatchers.Main) {
                    track.add(clip.end - clip.pcm.size * 500L / RATE, clip.end, shown)
                    label?.apply {
                        removeCallbacks(hide)
                        text = shown
                        visibility = android.view.View.VISIBLE
                        postDelayed(hide, 6000)
                    }
                }
                if (result.isBlank()) {
                    if (++failures >= 3) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@CaptionService, R.string.v2_caption_fail, Toast.LENGTH_SHORT).show()
                            stopSelf()
                        }
                        return@launch
                    }
                } else failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@CaptionService, R.string.v2_caption_fail, Toast.LENGTH_SHORT).show()
                    if (++failures >= 3) stopSelf()
                }
                if (failures >= 3) return@launch
            }
        }
        if (ending) withContext(Dispatchers.Main) { stopSelf() }
    }

    override fun onDestroy() {
        state.value = false
        draining.value = false
        jobs.cancel()
        audio.cancel()
        runCatching { input?.stop() }
        runCatching { input?.release() }
        runCatching { projection?.unregisterCallback(callback) }
        runCatching { projection?.stop() }
        label?.let { it.removeCallbacks(hide); runCatching { wm.removeView(it) } }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
