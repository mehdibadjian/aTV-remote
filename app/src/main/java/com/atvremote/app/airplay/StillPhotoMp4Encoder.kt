package com.atvremote.app.airplay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.view.Surface
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

/**
 * Encodes a still Bitmap into a short H.264 MP4 clip using Android's built-in
 * MediaCodec and MediaMuxer so modern Apple TV 4K receivers that reject legacy
 * PUT /photo with HTTP 501 can display photos over AirPlay 2 video playback.
 */
object StillPhotoMp4Encoder {
    private const val VIDEO_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val PRIMARY_WIDTH = 1920
    private const val PRIMARY_HEIGHT = 1080
    private const val PRIMARY_BITRATE = 4_000_000
    private const val FALLBACK_WIDTH = 1280
    private const val FALLBACK_HEIGHT = 720
    private const val FALLBACK_BITRATE = 2_500_000
    private const val FPS = 5
    private const val FRAME_COUNT = 50
    private const val I_FRAME_INTERVAL_SECONDS = 2
    private const val DEQUEUE_TIMEOUT_US = 10_000L
    private const val MAX_DRAIN_WAIT_MS = 10_000L

    fun encode(sourceBitmap: Bitmap, outputFile: File) {
        outputFile.parentFile?.mkdirs()
        try {
            encodeAtResolution(
                sourceBitmap = sourceBitmap,
                outputFile = outputFile,
                width = PRIMARY_WIDTH,
                height = PRIMARY_HEIGHT,
                bitrate = PRIMARY_BITRATE,
            )
        } catch (e: CancellationException) {
            outputFile.delete()
            throw e
        } catch (e: VirtualMachineError) {
            outputFile.delete()
            throw e
        } catch (firstError: Throwable) {
            outputFile.delete()
            try {
                encodeAtResolution(
                    sourceBitmap = sourceBitmap,
                    outputFile = outputFile,
                    width = FALLBACK_WIDTH,
                    height = FALLBACK_HEIGHT,
                    bitrate = FALLBACK_BITRATE,
                )
            } catch (e: CancellationException) {
                outputFile.delete()
                throw e
            } catch (e: VirtualMachineError) {
                outputFile.delete()
                throw e
            } catch (fallbackError: Throwable) {
                outputFile.delete()
                val io = IOException(
                    "Failed to encode still photo to MP4: ${fallbackError.message ?: firstError.message}",
                    fallbackError,
                )
                io.addSuppressed(firstError)
                throw io
            }
        }
    }

    private fun encodeAtResolution(
        sourceBitmap: Bitmap,
        outputFile: File,
        width: Int,
        height: Int,
        bitrate: Int,
    ) {
        val frameDurationUs = 1_000_000L / FPS
        val prepared = renderLetterboxedFrame(sourceBitmap, width, height)
        var codec: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var writtenFrames = 0L

        try {
            val format = MediaFormat.createVideoFormat(VIDEO_MIME, width, height).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                )
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SECONDS)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

            val encoder = MediaCodec.createEncoderByType(VIDEO_MIME)
            codec = encoder
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            inputSurface = surface
            encoder.start()

            val mediaMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mediaMuxer

            val bufferInfo = MediaCodec.BufferInfo()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            fun drain(endOfStream: Boolean): Boolean {
                val deadlineMs = System.currentTimeMillis() + MAX_DRAIN_WAIT_MS
                while (true) {
                    val outIndex = encoder.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                    when {
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream || System.currentTimeMillis() >= deadlineMs) {
                                return !endOfStream
                            }
                        }
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) {
                                throw IOException("Encoder output format changed after muxer started")
                            }
                            trackIndex = mediaMuxer.addTrack(encoder.outputFormat)
                            mediaMuxer.start()
                            muxerStarted = true
                        }
                        outIndex >= 0 -> {
                            val encodedData = encoder.getOutputBuffer(outIndex)
                                ?: throw IOException("Encoder returned null output buffer")
                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && bufferInfo.size > 0) {
                                if (!muxerStarted) {
                                    trackIndex = mediaMuxer.addTrack(encoder.outputFormat)
                                    mediaMuxer.start()
                                    muxerStarted = true
                                }
                                encodedData.position(bufferInfo.offset)
                                encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                bufferInfo.presentationTimeUs = writtenFrames * frameDurationUs
                                mediaMuxer.writeSampleData(trackIndex, encodedData, bufferInfo)
                                writtenFrames++
                            }
                            val sawEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            encoder.releaseOutputBuffer(outIndex, false)
                            if (sawEos) return true
                        }
                    }
                    if (!endOfStream && outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        return true
                    }
                }
            }

            repeat(FRAME_COUNT) {
                val canvas = surface.lockCanvas(null)
                    ?: throw IOException("Failed to lock MediaCodec input surface canvas")
                try {
                    canvas.drawBitmap(prepared, 0f, 0f, paint)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                drain(endOfStream = false)
                Thread.sleep(5L)
            }

            encoder.signalEndOfInputStream()
            val eosReached = drain(endOfStream = true)
            if (!eosReached || !muxerStarted || writtenFrames == 0L) {
                throw IOException("Incomplete MP4 encode (eos=$eosReached, muxerStarted=$muxerStarted, frames=$writtenFrames)")
            }
        } finally {
            try {
                if (muxerStarted) {
                    muxer?.stop()
                }
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                inputSurface?.release()
            } catch (_: Exception) {
            }
            prepared.recycle()
        }

        if (!outputFile.exists() || outputFile.length() <= 0L) {
            throw IOException("Encoded still-photo MP4 file is empty")
        }
    }

    private fun renderLetterboxedFrame(source: Bitmap, width: Int, height: Int): Bitmap {
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.BLACK)
        val coords = computeLetterboxRect(source.width, source.height, width, height)
        val dstRect = RectF(coords[0], coords[1], coords[2], coords[3])
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, dstRect, paint)
        return output
    }
}

internal fun computeLetterboxRect(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
): FloatArray {
    if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) {
        return floatArrayOf(0f, 0f, dstWidth.toFloat(), dstHeight.toFloat())
    }
    val scale = minOf(dstWidth.toFloat() / srcWidth.toFloat(), dstHeight.toFloat() / srcHeight.toFloat())
    val scaledW = srcWidth * scale
    val scaledH = srcHeight * scale
    val left = (dstWidth - scaledW) / 2f
    val top = (dstHeight - scaledH) / 2f
    return floatArrayOf(left, top, left + scaledW, top + scaledH)
}

internal fun buildStillPhotoMp4Name(displayName: String): String {
    val trimmed = displayName.trim().ifEmpty { "photo" }
    val base = trimmed.substringBeforeLast('.', missingDelimiterValue = trimmed).trim().ifEmpty { "photo" }
    return "$base.mp4"
}
