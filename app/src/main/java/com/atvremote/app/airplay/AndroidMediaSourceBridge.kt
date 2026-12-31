package com.atvremote.app.airplay

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.atvremote.core.airplay.ByteArrayMediaSource
import com.atvremote.core.airplay.MediaContentSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

interface LocalMediaBridge {
    suspend fun createMediaSource(uriString: String, displayName: String, mimeType: String): MediaContentSource
    suspend fun loadPhotoAsJpeg(uriString: String, maxDimensionPx: Int = 3840, quality: Int = 90): ByteArray
    fun resolveDisplayInfo(uriString: String, fallbackMime: String?): Pair<String, String>
}

class AndroidLocalMediaBridge(
    context: Context,
) : LocalMediaBridge {

    private val contentResolver: ContentResolver = context.applicationContext.contentResolver

    override fun resolveDisplayInfo(uriString: String, fallbackMime: String?): Pair<String, String> {
        val uri = Uri.parse(uriString)
        var queriedName: String? = null
        try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        queriedName = cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to URI segment.
        }

        val resolvedName = queriedName
            ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "media"

        val resolverMime = try {
            contentResolver.getType(uri)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }

        val resolvedMime = resolverMime
            ?: fallbackMime?.trim()?.takeIf { it.isNotEmpty() }
            ?: guessMimeTypeFromName(resolvedName)
            ?: "application/octet-stream"

        return resolvedName to resolvedMime
    }

    override suspend fun createMediaSource(
        uriString: String,
        displayName: String,
        mimeType: String,
    ): MediaContentSource = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        var knownSize = queryContentSize(uri)

        val pfd = try {
            contentResolver.openFileDescriptor(uri, "r")
        } catch (_: Exception) {
            null
        }

        if (pfd != null) {
            pfd.use { descriptor ->
                if (knownSize <= 0L) {
                    val statSize = descriptor.statSize
                    if (statSize > 0L) {
                        knownSize = statSize
                    }
                }
                if (knownSize > 0L) {
                    return@withContext SeekableUriMediaSource(
                        contentResolver = contentResolver,
                        uri = uri,
                        displayName = displayName,
                        mimeType = mimeType,
                        contentLength = knownSize,
                    )
                }
            }
        }

        val bytes = contentResolver.openInputStream(uri)?.use { stream ->
            readBoundedBytes(stream, MAX_IN_MEMORY_MEDIA_BYTES)
        } ?: throw IOException("Unable to open media stream for $uriString")

        ByteArrayMediaSource(
            displayName = displayName,
            mimeType = mimeType,
            bytes = bytes,
        )
    }

    override suspend fun loadPhotoAsJpeg(
        uriString: String,
        maxDimensionPx: Int,
        quality: Int,
    ): ByteArray = withContext(Dispatchers.IO) {
        val uri = Uri.parse(uriString)
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: throw IOException("Unable to open photo stream for $uriString")

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Unsupported or unreadable image format")
        }

        val maxEdge = maxOf(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        if (maxDimensionPx > 0 && maxEdge > maxDimensionPx) {
            while ((maxEdge / sampleSize) > maxDimensionPx) {
                sampleSize *= 2
            }
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        }
        val decoded = contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IOException("Unable to decode photo for $uriString")

        val outputBitmap = if (maxDimensionPx > 0 && maxOf(decoded.width, decoded.height) > maxDimensionPx) {
            val scale = maxDimensionPx.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
            val targetW = maxOf(1, (decoded.width * scale).toInt())
            val targetH = maxOf(1, (decoded.height * scale).toInt())
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) {
                decoded.recycle()
            }
            scaled
        } else {
            decoded
        }

        try {
            val out = ByteArrayOutputStream()
            val ok = outputBitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), out)
            if (!ok) {
                throw IOException("Failed to compress photo as JPEG")
            }
            out.toByteArray()
        } finally {
            outputBitmap.recycle()
        }
    }

    private fun queryContentSize(uri: Uri): Long {
        return try {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        cursor.getLong(idx)
                    } else {
                        -1L
                    }
                } else {
                    -1L
                }
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IOException("Media file exceeds ${maxBytes / (1024 * 1024)} MB limit when size metadata is unavailable")
            }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun guessMimeTypeFromName(name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            else -> null
        }
    }

    private class SeekableUriMediaSource(
        private val contentResolver: ContentResolver,
        private val uri: Uri,
        override val displayName: String,
        override val mimeType: String,
        override val contentLength: Long,
    ) : MediaContentSource {

        override fun openStream(offset: Long): InputStream {
            require(offset in 0L..contentLength) {
                "Offset $offset out of bounds for length $contentLength"
            }
            val pfd = contentResolver.openFileDescriptor(uri, "r")
                ?: throw IOException("Unable to open file descriptor for $uri")
            return try {
                val fis = FileInputStream(pfd.fileDescriptor)
                if (offset > 0L) {
                    try {
                        fis.channel.position(offset)
                    } catch (_: IOException) {
                        skipFully(fis, offset)
                    }
                }
                ParcelFdInputStream(fis, pfd)
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
        }

        private fun skipFully(stream: InputStream, bytesToSkip: Long) {
            var remaining = bytesToSkip
            val scratch = ByteArray(8192)
            while (remaining > 0L) {
                val skipped = stream.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    val read = stream.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                    if (read < 0) {
                        throw IOException("Unexpected EOF while seeking to offset $bytesToSkip")
                    }
                    remaining -= read.toLong()
                }
            }
        }
    }

    private class ParcelFdInputStream(
        private val delegate: FileInputStream,
        private val pfd: ParcelFileDescriptor,
    ) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray): Int = delegate.read(b)
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
        override fun skip(n: Long): Long = delegate.skip(n)
        override fun available(): Int = delegate.available()

        override fun close() {
            var firstError: IOException? = null
            try {
                delegate.close()
            } catch (e: IOException) {
                firstError = e
            }
            try {
                pfd.close()
            } catch (e: IOException) {
                if (firstError == null) firstError = e
            }
            if (firstError != null) throw firstError
        }
    }

    companion object {
        private const val MAX_IN_MEMORY_MEDIA_BYTES = 64 * 1024 * 1024
    }
}
