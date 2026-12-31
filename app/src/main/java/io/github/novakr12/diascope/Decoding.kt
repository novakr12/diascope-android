package io.github.novakr12.diascope

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val LARGEST_THUMBNAIL_SIDE = 4_096

fun covering(width: Int, height: Int): (Int, Int) -> Float =
    { fullWidth, fullHeight -> max(width.toFloat() / fullWidth, height.toFloat() / fullHeight) }

fun fitting(width: Int, height: Int): (Int, Int) -> Float =
    { fullWidth, fullHeight -> min(width.toFloat() / fullWidth, height.toFloat() / fullHeight) }

// Cap dimensions before decoding; use ImageDecoder + hardware bitmaps on API 28+ and sampled BitmapFactory below.
fun decodeBytes(content: ByteArray, scaleOf: (Int, Int) -> Float): Bitmap {
    val checkedScale = { width: Int, height: Int ->
        if (max(width, height) > LARGEST_THUMBNAIL_SIDE) throw IOException("The picture is too large")
        scaleOf(width, height)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return decode(ImageDecoder.createSource(ByteBuffer.wrap(content)), checkedScale)
    }
    return decodeSampled(checkedScale) { BitmapFactory.decodeByteArray(content, 0, content.size, it) }
}

@RequiresApi(Build.VERSION_CODES.P)
fun decode(source: ImageDecoder.Source, scaleOf: (Int, Int) -> Float): Bitmap =
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val scale = scaleOf(info.size.width, info.size.height).coerceAtMost(1f)
        decoder.setTargetSize(
            max((info.size.width * scale).roundToInt(), 1),
            max((info.size.height * scale).roundToInt(), 1),
        )
        decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
    }

// Rewind the descriptor after reading EXIF and after the bounds pass since both advance the OS offset.
fun decodeUpright(file: FileDescriptor, scaleOf: (Int, Int) -> Float): Bitmap {
    val orientation = orientationOf(file)
    rewind(file)
    val decoded = decodeSampled(scaleOf) {
        BitmapFactory.decodeFileDescriptor(file, null, it).also { rewind(file) }
    }
    if (orientation == ExifInterface.ORIENTATION_NORMAL) return decoded
    val matrix = uprightMatrix(orientation, decoded.width, decoded.height)
    return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
}

private fun decodeSampled(
    scaleOf: (Int, Int) -> Float,
    decode: (BitmapFactory.Options) -> Bitmap?,
): Bitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(options)
    if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Not a picture")
    val shrink = 1 / scaleOf(options.outWidth, options.outHeight).coerceIn(0.001f, 1f)
    options.inSampleSize = Integer.highestOneBit(shrink.toInt())
    options.inJustDecodeBounds = false
    options.inPreferredConfig = Bitmap.Config.HARDWARE
    return decode(options) ?: throw IOException("The picture is damaged")
}

private fun rewind(file: FileDescriptor) = Os.lseek(file, 0, OsConstants.SEEK_SET)

private fun orientationOf(file: FileDescriptor): Int {
    rewind(file)
    return try {
        ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)
            .takeIf { it in ExifInterface.ORIENTATION_NORMAL..ExifInterface.ORIENTATION_ROTATE_270 }
            ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }
}

fun uprightMatrix(orientation: Int, width: Int, height: Int): Matrix {
    val w = width.toFloat()
    val h = height.toFloat()
    val values = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> floatArrayOf(-1f, 0f, w, 0f, 1f, 0f)
        ExifInterface.ORIENTATION_ROTATE_180 -> floatArrayOf(-1f, 0f, w, 0f, -1f, h)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> floatArrayOf(1f, 0f, 0f, 0f, -1f, h)
        ExifInterface.ORIENTATION_TRANSPOSE -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f)
        ExifInterface.ORIENTATION_ROTATE_90 -> floatArrayOf(0f, -1f, h, 1f, 0f, 0f)
        ExifInterface.ORIENTATION_TRANSVERSE -> floatArrayOf(0f, -1f, h, -1f, 0f, w)
        ExifInterface.ORIENTATION_ROTATE_270 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, w)
        else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
    }
    return Matrix().apply { setValues(values + floatArrayOf(0f, 0f, 1f)) }
}

class SharpPart(
    val bitmap: Bitmap,
    val area: RectF,
    val toPhoto: Matrix,
    val shownWidth: Float,
    val isFullSize: Boolean,
)

class SharpSource(private val file: ParcelFileDescriptor) : Closeable {
    private val decoder = openDecoder()
    private val toUpright: Matrix
    private val toRaw = Matrix()
    val width: Int
    val height: Int

    init {
        val orientation = orientationOf(file.fileDescriptor)
        toUpright = uprightMatrix(orientation, decoder.width, decoder.height)
        toUpright.invert(toRaw)
        val isTurned = orientation >= ExifInterface.ORIENTATION_TRANSPOSE
        width = if (isTurned) decoder.height else decoder.width
        height = if (isTurned) decoder.width else decoder.height
    }

    private fun openDecoder(): BitmapRegionDecoder = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(file)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(file.fileDescriptor, false)
        }
    } catch (problem: IOException) {
        file.close()
        throw problem
    }

    fun isShapedLike(picture: Bitmap) =
        abs(width.toFloat() / height * picture.height / picture.width - 1) < 0.03f

    fun decode(area: RectF, shownWidth: Float): SharpPart {
        val shrink = width / shownWidth / sqrt(2f)
        val sample = if (shrink <= 1) 1 else Integer.highestOneBit(shrink.toInt()) * 2
        val part = RectF(area.left * width, area.top * height, area.right * width, area.bottom * height)
        toRaw.mapRect(part)
        val raw = Rect()
        part.roundOut(raw)
        if (!raw.intersect(0, 0, decoder.width, decoder.height)) throw IOException("Nothing to show")
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.HARDWARE
        }
        val bitmap = decoder.decodeRegion(raw, options) ?: throw IOException("The picture is damaged")
        val toPhoto = Matrix().apply {
            setScale(raw.width().toFloat() / bitmap.width, raw.height().toFloat() / bitmap.height)
            postTranslate(raw.left.toFloat(), raw.top.toFloat())
            postConcat(toUpright)
            postScale(1f / width, 1f / height)
        }
        return SharpPart(bitmap, area, toPhoto, shownWidth, sample == 1)
    }

    override fun close() {
        decoder.recycle()
        file.close()
    }
}
