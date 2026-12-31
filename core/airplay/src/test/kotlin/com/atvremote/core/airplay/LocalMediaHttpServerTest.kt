package com.atvremote.core.airplay

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocalMediaHttpServerTest {
    @Test
    fun `serves full GET, HEAD, single ranges, 416, 404, and 405`(): Unit = runBlocking {
        val payload = ByteArray(100) { it.toByte() }
        LocalMediaHttpServer(bindAddress = "127.0.0.1").use { server ->
            val port = server.start()
            val token = server.register(ByteArrayMediaSource("test video.mp4", "video/mp4", payload))
            val url = server.buildUrl("127.0.0.1", token)
            assertTrue(url.startsWith("http://127.0.0.1:$port/media/$token/"))
            val path = url.substringAfter("http://127.0.0.1:$port")

            // Full GET
            httpRequest("127.0.0.1", port, "GET", path).also { resp ->
                assertEquals(200, resp.statusCode)
                assertEquals("bytes", resp.header("Accept-Ranges"))
                assertEquals("video/mp4", resp.header("Content-Type"))
                assertEquals("100", resp.header("Content-Length"))
                assertContentEquals(payload, resp.body)
            }

            // HEAD
            httpRequest("127.0.0.1", port, "HEAD", path).also { resp ->
                assertEquals(200, resp.statusCode)
                assertEquals("100", resp.header("Content-Length"))
                assertEquals(0, resp.body.size)
            }

            // Closed range: bytes=10-29
            httpRequest("127.0.0.1", port, "GET", path, mapOf("Range" to "bytes=10-29")).also { resp ->
                assertEquals(206, resp.statusCode)
                assertEquals("bytes 10-29/100", resp.header("Content-Range"))
                assertEquals("20", resp.header("Content-Length"))
                assertContentEquals(payload.copyOfRange(10, 30), resp.body)
            }

            // Open-ended range: bytes=80-
            httpRequest("127.0.0.1", port, "GET", path, mapOf("Range" to "bytes=80-")).also { resp ->
                assertEquals(206, resp.statusCode)
                assertEquals("bytes 80-99/100", resp.header("Content-Range"))
                assertEquals("20", resp.header("Content-Length"))
                assertContentEquals(payload.copyOfRange(80, 100), resp.body)
            }

            // Suffix range: bytes=-16
            httpRequest("127.0.0.1", port, "GET", path, mapOf("Range" to "bytes=-16")).also { resp ->
                assertEquals(206, resp.statusCode)
                assertEquals("bytes 84-99/100", resp.header("Content-Range"))
                assertEquals("16", resp.header("Content-Length"))
                assertContentEquals(payload.copyOfRange(84, 100), resp.body)
            }

            // 416 Range Not Satisfiable
            httpRequest("127.0.0.1", port, "GET", path, mapOf("Range" to "bytes=100-120")).also { resp ->
                assertEquals(416, resp.statusCode)
                assertEquals("bytes */100", resp.header("Content-Range"))
            }

            // 404 Not Found
            httpRequest("127.0.0.1", port, "GET", "/media/unknown/file.mp4").also { resp ->
                assertEquals(404, resp.statusCode)
            }

            // 405 Method Not Allowed
            httpRequest("127.0.0.1", port, "POST", path).also { resp ->
                assertEquals(405, resp.statusCode)
            }
        }
    }

    private suspend fun httpRequest(
        host: String,
        port: Int,
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
    ): AirPlayHttpResponse {
        val conn = AirPlayHttpConnection()
        conn.connect(host, port)
        return try {
            conn.request(method, path, headers = headers + ("Connection" to "close"))
        } finally {
            conn.closeAsync()
        }
    }
}
