package com.chaskifood.app.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * Shared JPEG re-encoding (same algorithm as the store/product images: max 1200 px, quality 82). Re-encoding a picked
 * image always produces a real JPEG within the 5 MB Storage limit and drops EXIF metadata such as GPS. The older
 * ManageStoresScreen keeps its private copy (out of this scope; it could reuse this class later).
 */
interface ImageEncoder { fun encode(uri: Uri): ByteArray? }

class JpegEncoder @Inject constructor(@ApplicationContext private val context: Context) : ImageEncoder {
    override fun encode(uri: Uri): ByteArray? = encode(uri, 1200, 82)

    fun encode(uri: Uri, maxDimension: Int, quality: Int): ByteArray? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else {
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimension * 2) sample *= 2
            val bitmap = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
            if (bitmap == null) null else {
                val scale = minOf(1f, maxDimension.toFloat() / maxOf(bitmap.width, bitmap.height))
                val resized = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(),
                    (bitmap.height * scale).toInt(), true) else bitmap
                try {
                    ByteArrayOutputStream().also { resized.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                        .takeIf { it.size <= MAX_JPEG_BYTES }
                } finally {
                    if (resized !== bitmap) resized.recycle()
                    bitmap.recycle()
                }
            }
        }
    } catch (_: Exception) { null }

    companion object { const val MAX_JPEG_BYTES = 5 * 1024 * 1024 }
}

@dagger.Module @dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
abstract class MediaModule { @dagger.Binds abstract fun bindEncoder(impl: JpegEncoder): ImageEncoder }
