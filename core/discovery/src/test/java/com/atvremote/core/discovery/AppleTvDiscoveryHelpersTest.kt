package com.atvremote.core.discovery

import com.atvremote.core.discovery.model.DiscoveredAppleTv
import com.atvremote.core.discovery.nsd.SafeNsdCallbackExecutor
import com.atvremote.core.discovery.nsd.computeStableDeviceId
import com.atvremote.core.discovery.nsd.filterAndSort
import com.atvremote.core.discovery.nsd.pickPreferredHostAddress
import java.net.InetAddress
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AppleTvDiscoveryHelpersTest {

    @Test
    fun prefersNonLinkLocalIpv4OverIpv6AndLoopback() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val ipv6 = InetAddress.getByName("2001:db8::10")
        val linkLocalV4 = InetAddress.getByName("169.254.1.2")
        val lanV4 = InetAddress.getByName("192.168.1.42")

        assertEquals("192.168.1.42", pickPreferredHostAddress(listOf(loopback, ipv6, linkLocalV4, lanV4)))
        assertEquals("169.254.1.2", pickPreferredHostAddress(listOf(ipv6, linkLocalV4)))
        assertEquals("2001:db8:0:0:0:0:0:10", pickPreferredHostAddress(listOf(loopback, ipv6)))
        assertEquals("127.0.0.1", pickPreferredHostAddress(listOf(loopback)))
        assertNull(pickPreferredHostAddress(emptyList()))
    }

    @Test
    fun computesStableDeviceIdFromMacOrEndpointOrServiceName() {
        assertEquals(
            "aabbccddeeff",
            computeStableDeviceId("AA:BB:CC:DD:EE:FF", "192.168.1.10", 49152, "Living Room"),
        )
        assertEquals(
            "aabbccddeeff",
            computeStableDeviceId("aa-bb-cc-dd-ee-ff", "192.168.1.11", 49153, "Living Room"),
        )
        // Short placeholder rpMac values like "0" should fall back to host:port.
        assertEquals(
            "192.168.1.10:49152",
            computeStableDeviceId("0", "192.168.1.10", 49152, "Living Room"),
        )
        assertEquals(
            "living room",
            computeStableDeviceId(null, "", 0, "  Living Room  "),
        )
    }

    @Test
    fun filtersAndSortsAppleTvModelsFirstThenAlphabetically() {
        val devices = listOf(
            DiscoveredAppleTv("1", "Mac Studio", "192.168.1.5", 49152, "Mac14,13", null, null, null, false),
            DiscoveredAppleTv("2", "living room", "192.168.1.6", 49152, "AppleTV14,1", null, null, null, true),
            DiscoveredAppleTv("3", "Bedroom", "192.168.1.7", 49152, "AppleTV11,1", null, null, null, true),
        )

        val appleTvOnly = devices.filterAndSort(includeNonAppleTv = false)
        assertEquals(listOf("Bedroom", "living room"), appleTvOnly.map { it.name })

        val allDevices = devices.filterAndSort(includeNonAppleTv = true)
        assertEquals(listOf("Bedroom", "living room", "Mac Studio"), allDevices.map { it.name })
    }

    @Test
    fun safeNsdCallbackExecutorRunsWhenOpenAndDropsWhenClosed() {
        val isClosed = AtomicBoolean(false)
        val delegateCalls = AtomicInteger(0)
        val executed = AtomicInteger(0)
        val delegate = Executor { runnable ->
            delegateCalls.incrementAndGet()
            runnable.run()
        }
        val safeExecutor = SafeNsdCallbackExecutor(delegate, isClosed)

        safeExecutor.execute { executed.incrementAndGet() }
        assertEquals(1, delegateCalls.get())
        assertEquals(1, executed.get())

        isClosed.set(true)
        safeExecutor.execute { executed.incrementAndGet() }
        assertEquals(1, delegateCalls.get())
        assertEquals(1, executed.get())
    }

    @Test
    fun safeNsdCallbackExecutorSwallowsRejectedExecutionAndTaskErrors() {
        val isClosed = AtomicBoolean(false)
        val rejectingDelegate = Executor { throw RejectedExecutionException("executor shut down") }
        val rejectingExecutor = SafeNsdCallbackExecutor(rejectingDelegate, isClosed)
        rejectingExecutor.execute { /* should not throw */ }

        val ran = AtomicBoolean(false)
        val directExecutor = SafeNsdCallbackExecutor(Executor { it.run() }, isClosed)
        directExecutor.execute {
            ran.set(true)
            throw IllegalStateException("callback failure")
        }
        assertEquals(true, ran.get())
        assertFalse(isClosed.get())
    }
}
