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
import android.os.SystemClock
import android.graphics.PixelFormat
import com.hunter.screentranslator.overlay.VideoSubtitleView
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import com.hunter.screentranslator.api.TranslatorFactory
import com.hunter.screentranslator.api.WhisperClient
import com.hunter.screentranslator.api.TinyAsr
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
    // Rendezvous: recognize the next clip during translation, without another backlog.
    fun <R : Any> pipeline(recognize: suspend (T) -> R?) = flow {
        for (clip in channel) recognize(clip)?.let { emit(it) }
    }.buffer(0)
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

    private data class Segment(val pcm: ByteArray, val end: Long, val captured: Long, val pause: Long)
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
    private var label: VideoSubtitleView? = null
    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }
    private val hide = Runnable {
        label?.visibility = android.view.View.INVISIBLE
        currentRaw = ""
        currentResult = ""
    }
    private var currentRaw = ""
    private var currentResult = ""
    private val appearance = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in setOf("bilingual", "bottom", "subtitle.style", "subtitle.size")) {
            label?.let { view ->
                val params = view.layoutParams as WindowManager.LayoutParams
                params.gravity = Gravity.CENTER_HORIZONTAL or (if (Experience.bottom) Gravity.BOTTOM else Gravity.TOP)
                params.y = captionInset(resources.configuration)
                wm.updateViewLayout(view, params)
                if (view.visibility == android.view.View.VISIBLE && currentRaw.isNotEmpty()) {
                    view.show(currentRaw, currentResult, Experience.bilingual)
                } else {
                    view.removeCallbacks(hide)
                    view.show(getString(R.string.video_sample_source), getString(R.string.video_sample_target), Experience.bilingual)
                    view.visibility = android.view.View.VISIBLE
                    view.postDelayed(hide, 1900)
                }
            }
        }
    }
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() { if (!ending) stopSelf() }
    }

    override fun onBind(intent: Intent?) = null

    private fun captionInset(config: android.content.res.Configuration): Int {
        val compact = Experience.bottom && config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        return ((if (compact) 12 else 48) * resources.displayMetrics.density).toInt()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        label?.let { view ->
            val params = view.layoutParams as WindowManager.LayoutParams
            params.y = captionInset(newConfig)
            wm.updateViewLayout(view, params)
        }
    }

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
            check(Settings.canDrawOverlays(this) && LiveTranslateService.state.value.phase == LiveTranslateService.Phase.STOPPED)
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
            OverlayService.captionStateChanged()
            val tiny = App.prefs.useTinyAsr
            capture(record, tiny)
            transcribe(tiny)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.v2_caption_error, Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun display() {
        val text = VideoSubtitleView(this).apply {
            show("", getString(R.string.v2_caption_wait), false)
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT).apply {
            alpha = 0.78f
            gravity = Gravity.CENTER_HORIZONTAL or (if (Experience.bottom) Gravity.BOTTOM else Gravity.TOP)
            y = captionInset(resources.configuration)
        }
        wm.addView(text, params)
        label = text
        Experience.store.registerOnSharedPreferenceChangeListener(appearance)
        text.postDelayed(hide, 3500)
    }

    private fun render(raw: String, result: String, duration: Long) {
        currentRaw = raw
        currentResult = result
        label?.apply {
            removeCallbacks(hide)
            show(raw, result, Experience.bilingual)
            visibility = android.view.View.VISIBLE
            postDelayed(hide, duration)
        }
    }

    private fun capture(record: AudioRecord, tiny: Boolean) = jobs.launch {
        var bytes = 0L
        var flushing = false
        var tail: Segment? = null
        lateinit var split: AudioSegmenter
        split = AudioSegmenter.captions(RATE, tiny) {
            val retained = split.retainedBytes
            val segment = Segment(it, (bytes - retained) * 500 / RATE,
                SystemClock.elapsedRealtime() - retained * 500L / RATE, split.trailingSilenceMs)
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

    private data class Line(val start: Long, val end: Long, val raw: String, val spokenAt: Long) {
        fun age() = SystemClock.elapsedRealtime() - spokenAt
    }

    private fun transcribe(tiny: Boolean) = jobs.launch {
        val p = App.prefs
        val whisper = if (tiny) null else WhisperClient(p.asrBaseUrl, p.asrApiKey, p.asrModel)
        val src = Experience.subtitleSource(tiny)
        val dst = Experience.subtitleTarget
        var failures = 0
        var consecutiveTimeouts = 0
        val timing = CaptionTiming()
        val history = CaptionHistory()
        val continuity = CaptionContinuity(RATE)
        if (tiny) {
            // Load while the first phrase is being captured.
            try { TinyAsr.warmUp(applicationContext, src) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return@launch fail() }
        }
        var recognitionErrors = 0
        val lines = audio.pipeline { clip ->
            val pcm = if (tiny) continuity.input(clip.pcm, clip.end) else clip.pcm
            val raw = try {
                val text = if (whisper == null) TinyAsr.recognize(applicationContext, src, pcm)
                else whisper.transcribe(WavUtils.pcmToWav(clip.pcm), src.takeUnless { it == "auto" }
                    ?.substringBefore('-')).getOrThrow().trim()
                recognitionErrors = 0
                if (tiny && text.isBlank()) continuity.rememberEmpty(clip.pcm, clip.end, clip.pause)
                text
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (++recognitionErrors >= 3) {
                    fail()
                    throw CancellationException("ASR unavailable")
                }
                ""
            }
            if (raw.isBlank()) null else Line(clip.end - pcm.size * 500L / RATE,
                clip.end - clip.pause, raw, clip.captured - clip.pause)
        }.flowOn(Dispatchers.IO)
        withContext(Dispatchers.Main) {
            val display = CaptionDisplay(this, timing)
            lines.translateCaptions { line, secondary ->
                ensureActive()
                val raw = line.raw
                val cue = checkNotNull(track.add(line.start, line.end, captionText(raw, "", true)))
                timing.received(line.end)
                val preview = launch {
                    delay(timing.previewDelay(SystemClock.elapsedRealtime(), secondary))
                    delay(timing.previewWait(line.end, line.age()))
                    if (!ending && !display.waiting && Experience.bilingual &&
                        timing.preview(line.end, line.age(), SystemClock.elapsedRealtime())) {
                        render(raw, "", 3200)
                    }
                }
                val requested = SystemClock.elapsedRealtime()
                val engine = if (Experience.captionContext && Experience.contextual) p.engine else ""
                val previous = history.previous(engine, line.start)
                val result = try {
                    if (src == dst) raw
                    else captionRequest(secondary, if (ending) 15000L else 5000L) {
                        com.hunter.screentranslator.util.TranslationMemory.find(raw, src, dst)
                            ?: TranslatorFactory.caption(engine, previous).translate(raw, dst, sourceLang = src).getOrThrow().trim()
                    }
                } catch (e: CancellationException) {
                    ensureActive()
                    null
                } catch (_: Exception) {
                    ""
                } finally {
                    preview.cancel()
                }
                ensureActive()
                if (engine == p.engine && Experience.captionContext) history.complete(engine, line.end, raw, result)
                track.complete(cue, captionText(raw, result.orEmpty(), Experience.bilingual))
                val now = SystemClock.elapsedRealtime()
                if (ending) {
                    timing.discard(line.end)
                } else {
                    if (!result.isNullOrBlank()) timing.response(now - requested)
                    display.submit(line.end, line.end - line.start, line::age, SystemClock::elapsedRealtime) {
                        if (!ending) render(raw, result.orEmpty(), it)
                    }
                }
                // Occasional timeouts retain source text and should not terminate a long video.
                consecutiveTimeouts = if (result == null) consecutiveTimeouts + 1 else 0
                if (consecutiveTimeouts == 2 && !ending) {
                    Toast.makeText(this@CaptionService, R.string.caption_slow, Toast.LENGTH_SHORT).show()
                }
                if (result != null) failures = if (result.isBlank()) failures + 1 else 0
                if (failures >= 3) fail()
            }
        }
        if (ending) withContext(Dispatchers.Main) { stopSelf() }
    }

    private suspend fun fail() = withContext(Dispatchers.Main) {
        Toast.makeText(this@CaptionService, R.string.v2_caption_fail, Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    override fun onDestroy() {
        Experience.store.unregisterOnSharedPreferenceChangeListener(appearance)
        state.value = false
        OverlayService.captionStateChanged()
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
