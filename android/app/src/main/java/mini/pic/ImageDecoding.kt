package mini.pic

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class DetailRequest(
    val token: Long,
    val sourceRect: Rect,
    val sample: Int,
)

data class ImageMetadata(
    val width: Int,
    val height: Int,
    val orientation: Int = ExifInterface.ORIENTATION_NORMAL,
)

internal class ImageDecoderHelper(
    private val resources: Resources,
    private val openImageStream: (Uri) -> InputStream?,
    private val contentResolver: android.content.ContentResolver,
    private val onMemoryPressure: () -> Unit = {},
) {
    fun readImageMetadata(uri: Uri): ImageMetadata {
        val filePath = if (uri.scheme == "file") uri.path else null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (filePath != null && File(filePath).isFile) {
                BitmapFactory.decodeFile(filePath, bounds)
                val orientation = try {
                    ExifInterface(filePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                    )
                } catch (_: Exception) {
                    ExifInterface.ORIENTATION_NORMAL
                }
                ImageMetadata(bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1), orientation)
            } else {
                openImageStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, bounds)
                    val orientation = try {
                        openImageStream(uri)?.use { stream ->
                            ExifInterface(stream).getAttributeInt(
                                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                            )
                        } ?: ExifInterface.ORIENTATION_NORMAL
                    } catch (_: Exception) {
                        ExifInterface.ORIENTATION_NORMAL
                    }
                    ImageMetadata(bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1), orientation)
                } ?: ImageMetadata(1, 1)
            }
        } catch (_: Exception) {
            ImageMetadata(1, 1)
        }
    }

    fun decodeRegion(uri: Uri, requested: Rect, sample: Int): Bitmap? {
        val stream = openImageStream(uri) ?: return null
        var decoder: BitmapRegionDecoder? = null
        return try {
            @Suppress("DEPRECATION")
            decoder = if (Build.VERSION.SDK_INT >= 31) {
                BitmapRegionDecoder.newInstance(stream)
            } else {
                BitmapRegionDecoder.newInstance(stream, false)
            }
            val current = decoder ?: return null
            val source = Rect(
                requested.left.coerceIn(0, current.width - 1),
                requested.top.coerceIn(0, current.height - 1),
                requested.right.coerceIn(1, current.width),
                requested.bottom.coerceIn(1, current.height),
            )
            if (source.width() <= 0 || source.height() <= 0) null else {
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample.coerceAtLeast(1)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                current.decodeRegion(source, options)
            }
        } catch (_: OutOfMemoryError) {
            onMemoryPressure()
            null
        } catch (_: Exception) {
            null
        } finally {
            try { decoder?.recycle() } catch (_: Exception) {}
            try { stream.close() } catch (_: Exception) {}
        }
    }

    fun decodeDrawable(
        uri: Uri,
        maxWidth: Int,
        maxHeight: Int,
        orientation: Int,
        preferSoftwareWithinBytes: Long = 0L,
    ): Drawable? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val filePath = if (uri.scheme == "file") uri.path else null
            val source = if (filePath != null) {
                ImageDecoder.createSource(File(filePath))
            } else {
                ImageDecoder.createSource(contentResolver, uri)
            }
            ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                val target = fittedPreviewSize(info.size.width, info.size.height, maxWidth, maxHeight)
                if (target.first != info.size.width || target.second != info.size.height) {
                    decoder.setTargetSize(target.first, target.second)
                }
                if (!info.isAnimated && preferSoftwareWithinBytes > 0L &&
                    target.first.toLong() * target.second * 4L <= preferSoftwareWithinBytes
                ) {
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                }
                decoder.isMutableRequired = false
            }
        } else {
            decodeLegacyPreview(uri, maxWidth, maxHeight, orientation)
        }
    } catch (_: OutOfMemoryError) {
        onMemoryPressure()
        null
    } catch (_: Exception) {
        null
    }

    fun decodeLegacyPreview(uri: Uri, width: Int, height: Int, orientation: Int): Drawable? {
        val bitmap = decodeSampled(uri, width, height) ?: return null
        return BitmapDrawable(resources, applyOrientation(bitmap, orientation))
    }

    fun decodeCoverBitmap(path: String, maxWidth: Int, maxHeight: Int): Bitmap? {
        val uri = Uri.fromFile(File(path))
        val metadata = readImageMetadata(uri)
        val raw = decodeSampledWithKnownSize(uri, metadata.width, metadata.height, maxWidth, maxHeight) ?: return null
        return applyOrientation(raw, metadata.orientation)
    }

    fun decodeMangaBitmap(pic: Pic, targetWidth: Int): Bitmap? {
        val uri = Uri.fromFile(File(pic.path))
        val metadata = readImageMetadata(uri)
        if (metadata.width <= 0 || metadata.height <= 0) return null
        val orientedSource = orientedSize(metadata.width, metadata.height, metadata.orientation)
        val targetHeight = max(1, (targetWidth.toFloat() * orientedSource.second / orientedSource.first).roundToInt())
        val sample = bitmapSampleSize(metadata.width, metadata.height, targetWidth, targetHeight, 2_000_000)
        val raw = decodeSampledWithSample(uri, sample) ?: return null
        return applyOrientation(raw, metadata.orientation)
    }

    fun decodeSampled(uri: Uri, width: Int, height: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            openImageStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        } catch (_: Exception) {
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return decodeSampledWithKnownSize(uri, bounds.outWidth, bounds.outHeight, width, height)
    }

    private fun decodeSampledWithKnownSize(
        uri: Uri,
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        if (sourceWidth <= 0 || sourceHeight <= 0) return null
        val sample = bitmapSampleSize(sourceWidth, sourceHeight, targetWidth, targetHeight)
        return decodeSampledWithSample(uri, sample)
    }

    private fun decodeSampledWithSample(uri: Uri, sample: Int): Bitmap? = try {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample.coerceAtLeast(1)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        openImageStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    } catch (_: OutOfMemoryError) {
        onMemoryPressure()
        null
    } catch (_: Exception) {
        null
    }

    private fun applyOrientation(raw: Bitmap, orientation: Int): Bitmap {
        if (orientation !in 2..8) return raw
        val orientedBitmap = orientedSize(raw.width, raw.height, orientation)
        val pixels = orientedBitmap.first.toLong() * orientedBitmap.second.toLong()
        if (orientedBitmap.first <= 0 || orientedBitmap.second <= 0 || pixels > MAX_PREVIEW_BITMAP_PIXELS) {
            return raw
        }
        val source = floatArrayOf(
            0f, 0f, raw.width.toFloat(), 0f,
            raw.width.toFloat(), raw.height.toFloat(), 0f, raw.height.toFloat(),
        )
        val target = FloatArray(8)
        for (index in 0 until 4) {
            val point = mapRawPointToOriented(
                source[index * 2], source[index * 2 + 1], raw.width.toFloat(), raw.height.toFloat(), orientation
            )
            target[index * 2] = point.first
            target[index * 2 + 1] = point.second
        }
        val matrix = Matrix()
        if (!matrix.setPolyToPoly(source, 0, target, 0, 4)) return raw
        return try {
            val result = Bitmap.createBitmap(orientedBitmap.first, orientedBitmap.second, Bitmap.Config.ARGB_8888)
            Canvas(result).drawBitmap(raw, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            raw.recycle()
            result
        } catch (_: OutOfMemoryError) {
            onMemoryPressure()
            raw
        }
    }
}
