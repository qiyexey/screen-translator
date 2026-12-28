package com.hunter.screentranslator.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface

// Limit decoded pixel count while retaining detail in narrow, tall comics.
internal fun photoSample(width: Int, height: Int): Int {
    require(width > 0 && height > 0)
    var sample = 1
    while (maxOf(width, height) / sample > 4096 ||
        width.toLong() * height / sample / sample > 5_000_000L) sample *= 2
    return sample
}

internal fun decodeOcrPhoto(ctx: Context, uri: Uri): Bitmap? = runCatching {
    val resolver = ctx.contentResolver
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    fun decode() = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    decode()
    opts.inSampleSize = photoSample(opts.outWidth, opts.outHeight)
    opts.inJustDecodeBounds = false
    val exif = runCatching {
        resolver.openInputStream(uri)?.use { ExifInterface(it) }
    }.getOrNull()
    val image = decode() ?: return@runCatching null
    val matrix = Matrix().apply {
        if (exif?.isFlipped == true) setScale(-1f, 1f)
        postRotate(exif?.rotationDegrees?.toFloat() ?: 0f)
    }
    if (matrix.isIdentity) image else {
        Bitmap.createBitmap(image, 0, 0, image.width, image.height, matrix, true).also {
            if (it !== image) image.recycle()
        }
    }
}.getOrNull()
