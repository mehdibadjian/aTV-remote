package com.atvremote.core.airplay

import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Lightweight UDP NTP-style timing responder required during AirPlay 2 RTSP SETUP.
 */
class AirPlayTimingServer : Closeable {
    private val lock = Any()
    private val running = AtomicBoolean(false)

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var workerThread: Thread? = null

    val port: Int
        get() = socket?.localPort ?: 0

    fun start(bindAddress: InetAddress? = null): Int = synchronized(lock) {
        socket?.let { existing ->
            if (!existing.isClosed) return@synchronized existing.localPort
        }
        val datagramSocket = if (bindAddress != null && !bindAddress.isAnyLocalAddress) {
            DatagramSocket(0, bindAddress)
        } else {
            DatagramSocket(0)
        }
        socket = datagramSocket
        running.set(true)
        workerThread = thread(start = true, isDaemon = true, name = "AirPlayTimingServer") {
            val buf = ByteArray(128)
            while (running.get() && !datagramSocket.isClosed) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    datagramSocket.receive(packet)
                    if (packet.length < TIMING_PACKET_LENGTH) continue
                    val req = buf.copyOfRange(0, packet.length)
                    val reply = buildTimingReply(req, System.currentTimeMillis())
                    val outPacket = DatagramPacket(reply, reply.size, packet.address, packet.port)
                    datagramSocket.send(outPacket)
                } catch (_: Exception) {
                    if (!running.get() || datagramSocket.isClosed) break
                }
            }
        }
        datagramSocket.localPort
    }

    override fun close() {
        val sock: DatagramSocket?
        val threadToJoin: Thread?
        synchronized(lock) {
            running.set(false)
            sock = socket
            socket = null
            threadToJoin = workerThread
            workerThread = null
        }
        try {
            sock?.close()
        } catch (_: Exception) {
        }
        threadToJoin?.join(500)
    }

    companion object {
        const val TIMING_PACKET_LENGTH = 32
        private const val NTP_EPOCH_OFFSET_SECONDS = 2_208_988_800L

        internal fun buildTimingReply(
            request: ByteArray,
            nowMillis: Long,
            extraMicros: Long = 0L,
        ): ByteArray {
            require(request.size >= TIMING_PACKET_LENGTH) {
                "Timing request too short: ${request.size} bytes"
            }
            val resp = ByteArray(TIMING_PACKET_LENGTH)
            resp[0] = request[0]
            resp[1] = (0x53 or 0x80).toByte()
            resp[2] = 0x00
            resp[3] = 0x07
            // bytes 4..7 remain zero padding
            System.arraycopy(request, 24, resp, 8, 8)

            val totalMicros = nowMillis * 1_000L + extraMicros
            val seconds = Math.floorDiv(totalMicros, 1_000_000L) + NTP_EPOCH_OFFSET_SECONDS
            val micros = Math.floorMod(totalMicros, 1_000_000L)
            val frac = (micros shl 32) / 1_000_000L

            writeBeUint32(resp, 16, seconds)
            writeBeUint32(resp, 20, frac)
            writeBeUint32(resp, 24, seconds)
            writeBeUint32(resp, 28, frac)
            return resp
        }

        private fun writeBeUint32(target: ByteArray, offset: Int, value: Long) {
            target[offset] = ((value ushr 24) and 0xFFL).toByte()
            target[offset + 1] = ((value ushr 16) and 0xFFL).toByte()
            target[offset + 2] = ((value ushr 8) and 0xFFL).toByte()
            target[offset + 3] = (value and 0xFFL).toByte()
        }
    }
}
