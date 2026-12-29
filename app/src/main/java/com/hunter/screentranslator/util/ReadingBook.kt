package com.hunter.screentranslator.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** In access order, drop cold text and geometry first. Keep the visible page copyable. */
internal fun <T> trimDocumentPages(pages: LinkedHashMap<Int, T>, visible: Int,
    maxPages: Int, budget: Long, weight: (T) -> Long) {
    var bytes = pages.values.sumOf(weight)
    val entries = pages.entries.iterator()
    while ((pages.size > maxPages || bytes > budget) && entries.hasNext()) {
        val item = entries.next()
        if (item.key == visible) continue
        bytes -= weight(item.value)
        entries.remove()
    }
}

internal sealed class ReadingBook(val size: Int) {
    open fun close() = Unit

    sealed class Sheets(count: Int) : ReadingBook(count)

    sealed class Document(val file: File, count: Int) : Sheets(count) {
        override fun close() { file.delete() }
    }

    class Text(file: File, val leaves: List<EpubLeaf>) : Document(file, leaves.size) {
        // Only embed local raster images. Limit both decoded dimensions and the per-page payload.
        fun pictures(page: EpubLeaf): Map<String, String> {
            if (page.images.isEmpty()) return emptyMap()
            return java.util.zip.ZipFile(file).use { zip ->
                var remaining = 3_000_000L
                var pixels = 8_000_000L
                buildMap {
                    for (name in page.images.distinct()) {
                        val item = zip.getEntry(name) ?: continue
                        val copies = page.images.count { it == name }
                        if (item.size !in 1..remaining / copies) continue
                        val bytes = ByteArray(item.size.toInt())
                        zip.getInputStream(item).use { java.io.DataInputStream(it).readFully(bytes) }
                        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        val mime = options.outMimeType
                        if (mime !in listOf("image/png", "image/jpeg", "image/webp", "image/gif")) continue
                        val area = options.outWidth.toLong() * options.outHeight
                        if (area !in 1..pixels / copies) continue
                        remaining -= item.size * copies
                        pixels -= area * copies
                        put(name, "data:$mime;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                    }
                }
            }
        }
    }

    class Images(private val ctx: Context, private val images: List<Uri>) : ReadingBook(images.size) {
        suspend fun page(index: Int, source: String): List<String> {
            val bitmap = requireNotNull(decodeOcrPhoto(ctx, images[index]))
            try {
                currentCoroutineContext().ensureActive()
                val rows = withContext(NonCancellable + Dispatchers.Default) {
                    OcrEngine.recognizeReading(bitmap, source)
                }
                currentCoroutineContext().ensureActive()
                return PageText.blocks(rows.joinToString("\n") { it.text })
            } finally {
                bitmap.recycle()
            }
        }
    }

    class Comics(private val ctx: Context, private val images: List<Uri>) : Sheets(images.size) {
        fun render(index: Int) = requireNotNull(decodeOcrPhoto(ctx, images[index]))

        suspend fun bubbles(bitmap: Bitmap, source: String): List<OcrEngine.Line> {
            // Finish using the bitmap before a cancelled batch releases the off-screen page.
            val rows = withContext(NonCancellable + Dispatchers.Default) {
                ComicOcr.read(bitmap, source, strict = true)
            }
            currentCoroutineContext().ensureActive()
            return comicReadingOrder(positionBubbles(bitmap, rows), source)
        }
    }

    class Pdf(file: File, count: Int) : Document(file, count) {
        fun render(index: Int): Bitmap = renderer(file).use { pdf ->
            pdf.openPage(index).use { page ->
                val scale = 2200f / maxOf(page.width, page.height).coerceAtLeast(1)
                val bmp = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1),
                    (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, Rect(0, 0, bmp.width, bmp.height), null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    }

    companion object {
        private fun renderer(file: File): PdfRenderer {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            return try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
        }

        suspend fun open(ctx: Context, uri: Uri): ReadingBook {
            val file = File.createTempFile("reading-", ".tmp", ctx.cacheDir)
            var keep = false
            try {
                requireNotNull(ctx.contentResolver.openInputStream(uri)).use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= 128L * 1024 * 1024) { "文件超过 128 MB" }
                            out.write(buf, 0, n)
                        }
                    }
                }
                if (file.inputStream().use { it.read() } == 'P'.code) {
                    val leaves = EpubBook.pages(file)
                    keep = true
                    return Text(file, leaves)
                }
                val count = renderer(file).use { it.pageCount }
                require(count > 0)
                keep = true
                return Pdf(file, count)
            } finally {
                if (!keep) file.delete()
            }
        }
    }
}
