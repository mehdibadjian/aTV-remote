package com.atvremote.app.airplay

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import com.atvremote.core.airplay.ByteArrayMediaSource
import com.atvremote.core.airplay.MediaContentSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

interface LocalMediaBridge {
    suspend fun createMediaSource(uriString: String, displayName: String, mimeType: String): MediaContentSource
    suspend fun loadPhotoAsJpeg(uriString: String, maxDimensionPx: Int = 3840, quality: Int = 90): ByteArray
    suspend fun createStillPhotoVideoSource(uriString: String, displayName: String): MediaContentSource
    fun resolveDisplayInfo(uriString: String, fallbackMime: String?): Pair<String, String>
}

class AndroidLocalMediaBridge(
    context: Context,
) : LocalMediaBridge {

    private val appContext: Context = context.applicationContext
    private val contentResolver: ContentResolver = appContext.contentResolver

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
        val outputBitmap = decodePhotoBitmap(uri, uriString, maxDimensionPx)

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

    private val stillPhotoEncodeLocks = ConcurrentHashMap<String, Mutex>()

    override suspend fun createStillPhotoVideoSource(
        uriString: String,
        displayName: String,
    ): MediaContentSource = withContext(Dispatchers.IO) {
        val cacheDir = File(appContext.cacheDir, STILL_PHOTO_CACHE_DIR).apply { mkdirs() }
        val hash = sha256Hex(uriString)
        val lock = stillPhotoEncodeLocks.computeIfAbsent(hash) { Mutex() }
        val targetFile = File(cacheDir, "$hash.mp4")

        lock.withLock {
            if (targetFile.exists() && targetFile.length() > 0L) {
                targetFile.setLastModified(System.currentTimeMillis())
            } else {
                val uri = Uri.parse(uriString)
                val bitmap = decodePhotoBitmap(uri, uriString, STILL_PHOTO_MAX_DIMENSION_PX)
                val tempFile = File(cacheDir, "$hash-${System.nanoTime()}.tmp")
                try {
                    StillPhotoMp4Encoder.encode(bitmap, tempFile)
                    if (targetFile.exists()) {
                        targetFile.delete()
                    }
                    if (!tempFile.renameTo(targetFile)) {
                        tempFile.copyTo(targetFile, overwrite = true)
                        tempFile.delete()
                    }
                } catch (t: Throwable) {
                    tempFile.delete()
                    throw t
                } finally {
                    bitmap.recycle()
                }
                prunePhotoCache(cacheDir, keepFile = targetFile)
            }
        }

        FileMediaSource(
            file = targetFile,
            displayName = buildStillPhotoMp4Name(displayName),
            mimeType = "video/mp4",
        )
    }

    private fun decodePhotoBitmap(uri: Uri, uriString: String, maxDimensionPx: Int): Bitmap {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                decodeWithImageDecoder(uri, maxDimensionPx)
            } catch (e: CancellationException) {
                throw e
            } catch (e: VirtualMachineError) {
                throw e
            } catch (_: Throwable) {
                decodeWithBitmapFactory(uri, uriString, maxDimensionPx)
            }
        } else {
            decodeWithBitmapFactory(uri, uriString, maxDimensionPx)
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun prunePhotoCache(cacheDir: File, keepFile: File) {
        val cached = cacheDir.listFiles { file ->
            file.isFile && file.extension.equals("mp4", ignoreCase = true)
        }?.toList().orEmpty()
        if (cached.size <= MAX_CACHED_PHOTO_MP4S) return
        cached
            .filter { it.absolutePath != keepFile.absolutePath }
            .sortedBy { it.lastModified() }
            .take(cached.size - MAX_CACHED_PHOTO_MP4S)
            .forEach { runCatching { it.delete() } }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(uri: Uri, maxDimensionPx: Int): Bitmap {
        val source = ImageDecoder.createSource(contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (targetW, targetH) = computeTargetDimensions(
                width = info.size.width,
                height = info.size.height,
                maxDimensionPx = maxDimensionPx,
            )
            if (targetW != info.size.width || targetH != info.size.height) {
                decoder.setTargetSize(targetW, targetH)
            }
        }
    }

    private fun decodeWithBitmapFactory(
        uri: Uri,
        uriString: String,
        maxDimensionPx: Int,
    ): Bitmap {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        // BitmapFactory.decodeStream always returns null when inJustDecodeBounds is true,
        // so check stream availability before calling use() to avoid false stream-open errors.
        val boundsStream = contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open photo stream for $uriString")
        boundsStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Unsupported or unreadable image format")
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
        }
        val decodeStream = contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open photo stream for $uriString")
        val decoded = decodeStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IOException("Unable to decode photo for $uriString")

        val (targetW, targetH) = computeTargetDimensions(decoded.width, decoded.height, maxDimensionPx)
        return if (targetW != decoded.width || targetH != decoded.height) {
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) {
                decoded.recycle()
            }
            scaled
        } else {
            decoded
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

    private class FileMediaSource(
        private val file: File,
        override val displayName: String,
        override val mimeType: String,
    ) : MediaContentSource {
        override val contentLength: Long
            get() = file.length()

        override fun openStream(offset: Long): InputStream {
            val total = file.length()
            require(offset in 0L..total) {
                "Offset $offset out of bounds for length $total"
            }
            val fis = FileInputStream(file)
            return try {
                if (offset > 0L) {
                    fis.channel.position(offset)
                }
                fis
            } catch (t: Throwable) {
                runCatching { fis.close() }
                throw t
            }
        }
    }

    companion object {
        private const val MAX_IN_MEMORY_MEDIA_BYTES = 64 * 1024 * 1024
        private const val STILL_PHOTO_CACHE_DIR = "airplay_photos"
        private const val STILL_PHOTO_MAX_DIMENSION_PX = 1920
        private const val MAX_CACHED_PHOTO_MP4S = 12
    }
}

internal fun computeTargetDimensions(width: Int, height: Int, maxDimensionPx: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxDimensionPx <= 0) return width to height
    val maxEdge = maxOf(width, height)
    if (maxEdge <= maxDimensionPx) return width to height
    return if (width >= height) {
        val targetH = maxOf(1, ((height.toLong() * maxDimensionPx.toLong() + maxEdge / 2) / maxEdge).toInt())
        maxDimensionPx to targetH
    } else {
        val targetW = maxOf(1, ((width.toLong() * maxDimensionPx.toLong() + maxEdge / 2) / maxEdge).toInt())
        targetW to maxDimensionPx
    }
}

internal fun computeInSampleSize(width: Int, height: Int, maxDimensionPx: Int): Int {
    if (width <= 0 || height <= 0 || maxDimensionPx <= 0) return 1
    val maxEdge = maxOf(width, height)
    var sampleSize = 1
    while ((maxEdge / (sampleSize * 2)) >= maxDimensionPx) {
        sampleSize *= 2
    }
    return sampleSize
}
