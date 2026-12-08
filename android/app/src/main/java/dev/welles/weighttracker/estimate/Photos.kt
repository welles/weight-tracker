package dev.welles.weighttracker.estimate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The API reads images at about 1600 px at most; larger photos only cost upload time. */
const val PHOTO_MAX_SIDE = 1568
const val PHOTO_QUALITY = 85
const val MAX_PHOTOS = 3

/** Width and height scaled down so that the longer side is at most [maxSide]; smaller images keep their size. */
fun scaledSize(width: Int, height: Int, maxSide: Int = PHOTO_MAX_SIDE): Pair<Int, Int> {
    require(width > 0 && height > 0) { "Empty image" }
    val longer = max(width, height)
    if (longer <= maxSide) return width to height
    val factor = maxSide.toDouble() / longer
    return (width * factor).roundToInt().coerceAtLeast(1) to (height * factor).roundToInt().coerceAtLeast(1)
}

/**
 * Reads a photo (camera or gallery), turns it upright (ImageDecoder applies the EXIF orientation), scales it down and
 * encodes it as JPEG.
 */
suspend fun loadScaledJpeg(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val (w, h) = scaledSize(info.size.width, info.size.height)
        decoder.setTargetSize(w, h)
        // Software bitmaps can be compressed; transparent PNGs get a white background below.
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val opaque = if (bitmap.hasAlpha()) {
        createBitmap(bitmap.width, bitmap.height).applyCanvas {
            drawColor(Color.WHITE)
            drawBitmap(bitmap, 0f, 0f, null)
        }.also { bitmap.recycle() }
    } else bitmap
    ByteArrayOutputStream().use { out ->
        opaque.compress(Bitmap.CompressFormat.JPEG, PHOTO_QUALITY, out)
        opaque.recycle()
        out.toByteArray()
    }
}

/** The estimate's files in the cache: what the camera app writes, and the scaled photos for a restored estimate. */
private fun photoDir(context: Context): File = File(context.cacheDir, "photos").apply { mkdirs() }

/** A fresh file in the cache for the camera app to write a photo into. */
fun newCameraFile(context: Context): File = File(photoDir(context), "camera-${System.nanoTime()}.jpg")

/** Keeps a scaled photo in the cache, so that the estimate still has it after Android ended the app. */
suspend fun savePhoto(context: Context, jpeg: ByteArray): File = withContext(Dispatchers.IO) {
    File(photoDir(context), "photo-${System.nanoTime()}.jpg").apply { writeBytes(jpeg) }
}

/**
 * Deletes the files left by estimates that never ended (the app was ended and not restored). Only on a fresh start:
 * a restored activity may bring back an estimate that still uses its files.
 */
fun sweepPhotos(context: Context) {
    photoDir(context).listFiles()?.forEach(File::delete)
}
