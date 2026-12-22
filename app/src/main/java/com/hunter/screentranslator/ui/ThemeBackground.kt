package com.hunter.screentranslator.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import androidx.exifinterface.media.ExifInterface
import com.hunter.screentranslator.App
import com.hunter.screentranslator.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

internal class BackgroundDrawable(context: Context, image: Bitmap) : BitmapDrawable(context.resources, image) {
    private val transform = Matrix()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val scale = maxOf(bounds.width().toFloat() / bitmap.width, bounds.height().toFloat() / bitmap.height)
        transform.setScale(scale, scale)
        transform.postTranslate(bounds.exactCenterX() - bitmap.width * scale / 2,
            bounds.exactCenterY() - bitmap.height * scale / 2)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawBitmap(bitmap, transform, paint)
    }
}

internal enum class BackgroundPreset(val key: Int, val picture: Int, val title: Int) {
    RIVER(1, R.drawable.theme_river, R.string.theme_river),
    MOON(2, R.drawable.theme_moon, R.string.theme_moon),
    BLOSSOM(3, R.drawable.theme_blossom, R.string.theme_blossom);

    fun decode(sample: Int = 1): Bitmap = BitmapFactory.decodeResource(
        App.instance.resources, picture, BitmapFactory.Options().apply { inSampleSize = sample }
    ) ?: throw IOException()
}

internal const val DEFAULT_TRANSPARENCY = 70
private const val DISABLED = 255

// 没有配置时使用青山渡。用户主动关闭背景时保留独立标记。
internal fun backgroundHeader(input: InputStream?): Pair<Int, Int>? {
    if (input == null) return DEFAULT_TRANSPARENCY to BackgroundPreset.RIVER.key
    val percent = input.read()
    if (percent == DISABLED) return null
    val key = input.read()
    if (percent !in 0..100 || key < 0) throw IOException()
    return percent to key
}

internal fun backgroundBytes(percent: Int?, key: Int) =
    if (percent == null) byteArrayOf(DISABLED.toByte()) else byteArrayOf(percent.toByte(), key.toByte())

internal data class ThemeBackground(val image: Bitmap, val transparency: Int, val preset: BackgroundPreset? = null) {
    fun drawable(context: Context) = BackgroundDrawable(context, image).apply {
        alpha = backgroundAlpha(transparency)
    }

    companion object {
        private val file by lazy { AtomicFile(File(App.instance.noBackupFilesDir, "theme-background")) }
        private var cached = WeakReference<Bitmap>(null)
        private var savedTransparency = 0
        private var savedPreset: BackgroundPreset? = null
        private var empty = false

        // 前两字节保存透明度和预设编号。仅自选图片（编号 0）追加像素数据。
        suspend fun load(): ThemeBackground? = withContext(Dispatchers.IO) {
            synchronized(this@Companion) {
                if (empty) return@synchronized null
                cached.get()?.let { return@synchronized ThemeBackground(it, savedTransparency, savedPreset) }
                try {
                    val source = try {
                        file.openRead()
                    } catch (e: FileNotFoundException) {
                        if (file.baseFile.exists()) throw e
                        null
                    }
                    source.use { input ->
                        val header = backgroundHeader(input)
                        if (header == null) {
                            empty = true
                            return@synchronized null
                        }
                        val (percent, key) = header
                        val preset = BackgroundPreset.entries.find { it.key == key }
                        val bitmap = if (key == 0) BitmapFactory.decodeStream(input?.buffered()) else preset?.decode()
                        if (bitmap == null) return@synchronized null
                        savedPreset = preset
                        savedTransparency = percent
                        cached = WeakReference(bitmap)
                        ThemeBackground(bitmap, percent, preset)
                    }
                } catch (_: IOException) {
                    null
                }
            }
        }

        suspend fun save(value: ThemeBackground?) = withContext(Dispatchers.IO) {
            synchronized(this@Companion) {
                val stream = file.startWrite()
                try {
                    stream.write(backgroundBytes(value?.transparency, value?.preset?.key ?: 0))
                    if (value != null && value.preset == null && !value.image.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                        throw IOException()
                    }
                    file.finishWrite(stream)
                } catch (error: Exception) {
                    file.failWrite(stream)
                    throw error
                }
                savedTransparency = value?.transparency ?: 0
                savedPreset = value?.preset
                cached = WeakReference(value?.image)
                empty = value == null
            }
        }

        suspend fun decode(uri: Uri): Bitmap = withContext(Dispatchers.IO) {
            val resolver = App.instance.contentResolver
            if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val (width, height) = backgroundSize(info.size.width, info.size.height)
                    decoder.setTargetSize(width, height)
                }
            } else {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                fun read() = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                read()
                val side = maxOf(options.outWidth, options.outHeight)
                if (side <= 0) throw IOException()
                options.inSampleSize = 1
                while (side / options.inSampleSize > MAX_SIDE) options.inSampleSize *= 2
                options.inJustDecodeBounds = false
                val bitmap = read() ?: throw IOException()
                val exif = runCatching {
                    resolver.openInputStream(uri)?.use {
                        ExifInterface(it)
                    }
                }.getOrNull()
                val matrix = Matrix().apply {
                    if (exif?.isFlipped == true) setScale(-1f, 1f)
                    postRotate(exif?.rotationDegrees?.toFloat() ?: 0f)
                }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            }
        }
    }
}

internal fun backgroundAlpha(transparency: Int) =
    ((100 - transparency.coerceIn(0, 100)) * 255 / 100f).roundToInt()

private const val MAX_SIDE = 2048

internal fun backgroundSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val side = maxOf(width, height)
    if (side <= MAX_SIDE) return width to height
    fun fit(value: Int) = (value.toLong() * MAX_SIDE / side).toInt().coerceAtLeast(1)
    return fit(width) to fit(height)
}
