package com.atvremote.core.discovery.nsd

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.atvremote.core.discovery.model.DiscoveredAppleTv
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

interface AppleTvDiscovery {
    fun discoverDevices(includeNonAppleTv: Boolean = false): Flow<List<DiscoveredAppleTv>>
}

class AndroidNsdAppleTvDiscovery(
    context: Context,
) : AppleTvDiscovery {

    private val appContext = context.applicationContext

    override fun discoverDevices(includeNonAppleTv: Boolean): Flow<List<DiscoveredAppleTv>> = callbackFlow {
        val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsdManager == null) {
            Log.w(TAG, "NsdManager is unavailable on this device")
            trySend(emptyList())
            close()
            return@callbackFlow
        }

        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock(MULTICAST_LOCK_TAG)?.apply {
            setReferenceCounted(false)
        }
        try {
            multicastLock?.acquire()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire MulticastLock; missing CHANGE_WIFI_MULTICAST_STATE?", e)
        }

        val stateLock = Any()
        val discoveredById = LinkedHashMap<String, DiscoveredAppleTv>()
        val serviceKeyToId = HashMap<String, String>()
        val activeServiceKeys = ConcurrentHashMap.newKeySet<String>()
        val isClosed = AtomicBoolean(false)
        val callbackLock = Any()

        fun emitSnapshot() {
            if (isClosed.get()) return
            val sorted = synchronized(stateLock) {
                discoveredById.values.toList()
            }.filterAndSort(includeNonAppleTv)
            trySend(sorted)
        }

        fun upsertDevice(serviceKey: String, device: DiscoveredAppleTv) {
            if (isClosed.get()) return
            synchronized(stateLock) {
                val previousId = serviceKeyToId.put(serviceKey, device.id)
                if (previousId != null && previousId != device.id) {
                    val stillReferenced = serviceKeyToId.values.any { it == previousId }
                    if (!stillReferenced) {
                        discoveredById.remove(previousId)
                    }
                }
                discoveredById[device.id] = device
            }
            emitSnapshot()
        }

        fun removeByServiceKey(serviceKey: String) {
            if (isClosed.get()) return
            val removed = synchronized(stateLock) {
                val id = serviceKeyToId.remove(serviceKey) ?: return@synchronized false
                val stillReferenced = serviceKeyToId.values.any { it == id }
                if (!stillReferenced) {
                    discoveredById.remove(id) != null
                } else {
                    false
                }
            }
            if (removed) {
                emitSnapshot()
            }
        }

        // API 34+ concurrent ServiceInfoCallback state.
        // Never shut down an Executor handed to NsdManager; asynchronous Binder replies
        // can arrive after unregisterServiceInfoCallback() returns.
        val serviceInfoCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()
        val callbackExecutor: Executor? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            SafeNsdCallbackExecutor(Dispatchers.IO.asExecutor(), isClosed)
        } else {
            null
        }

        // API 26-33 serialized resolveService queue to prevent FAILURE_ALREADY_ACTIVE.
        val resolveChannel: Channel<NsdServiceInfo>? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Channel(capacity = RESOLVE_QUEUE_CAPACITY, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        } else {
            null
        }

        val resolverJob = resolveChannel?.let { channel ->
            launch {
                for (service in channel) {
                    if (isClosed.get()) break
                    val serviceName = service.serviceName ?: continue
                    val serviceKey = normalizeServiceKey(serviceName)
                    if (!activeServiceKeys.contains(serviceKey)) continue
                    val resolved = resolveServiceCompat(nsdManager, service) ?: continue
                    if (isClosed.get() || !activeServiceKeys.contains(serviceKey)) continue
                    val device = buildDiscoveredDevice(resolved, useHostAddressesApi = false) ?: continue
                    upsertDevice(serviceKey, device)
                }
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                Log.d(TAG, "Started NSD discovery for $serviceType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (isClosed.get()) return
                val serviceName = serviceInfo.serviceName ?: return
                val serviceKey = normalizeServiceKey(serviceName)
                activeServiceKeys.add(serviceKey)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val executor = callbackExecutor ?: return
                    val callback = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                            if (isClosed.get()) return
                            Log.w(TAG, "ServiceInfoCallback registration failed for $serviceName: error=$errorCode")
                            serviceInfoCallbacks.remove(serviceKey, this)
                        }

                        override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                            if (isClosed.get()) return
                            if (!activeServiceKeys.contains(serviceKey)) return
                            val device = buildDiscoveredDevice(updatedInfo, useHostAddressesApi = true) ?: return
                            upsertDevice(serviceKey, device)
                        }

                        override fun onServiceLost() {
                            if (isClosed.get()) return
                            activeServiceKeys.remove(serviceKey)
                            removeByServiceKey(serviceKey)
                        }

                        override fun onServiceInfoCallbackUnregistered() {
                            if (isClosed.get()) return
                            serviceInfoCallbacks.remove(serviceKey, this)
                        }
                    }

                    val previousToUnregister = synchronized(callbackLock) {
                        if (isClosed.get()) return
                        val previous = serviceInfoCallbacks.put(serviceKey, callback)
                        try {
                            nsdManager.registerServiceInfoCallback(serviceInfo, executor, callback)
                        } catch (e: Exception) {
                            Log.w(TAG, "Exception registering ServiceInfoCallback for $serviceName", e)
                            serviceInfoCallbacks.remove(serviceKey, callback)
                        }
                        previous
                    }
                    if (previousToUnregister != null) {
                        runCatching { nsdManager.unregisterServiceInfoCallback(previousToUnregister) }
                    }
                } else {
                    resolveChannel?.trySend(serviceInfo)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (isClosed.get()) return
                val serviceName = serviceInfo.serviceName ?: return
                val serviceKey = normalizeServiceKey(serviceName)
                activeServiceKeys.remove(serviceKey)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val callbackToUnregister = synchronized(callbackLock) {
                        serviceInfoCallbacks.remove(serviceKey)
                    }
                    callbackToUnregister?.let { callback ->
                        runCatching { nsdManager.unregisterServiceInfoCallback(callback) }
                    }
                }
                removeByServiceKey(serviceKey)
            }

            override fun onDiscoveryStopped(serviceType: String) {
                Log.d(TAG, "Stopped NSD discovery for $serviceType")
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e(TAG, "Failed to start NSD discovery for $serviceType: error=$errorCode")
                close(IllegalStateException("NSD start discovery failed for $serviceType (errorCode=$errorCode)"))
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Failed to stop NSD discovery for $serviceType: error=$errorCode")
            }
        }

        trySend(emptyList())

        var discoveryStarted = false
        try {
            nsdManager.discoverServices(
                COMPANION_LINK_SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                discoveryListener,
            )
            discoveryStarted = true
        } catch (e: Exception) {
            Log.e(TAG, "Exception starting NSD discovery", e)
            close(e)
        }

        awaitClose {
            val callbacksToUnregister = synchronized(callbackLock) {
                isClosed.set(true)
                val callbacks = serviceInfoCallbacks.values.toList()
                serviceInfoCallbacks.clear()
                callbacks
            }

            resolveChannel?.close()
            resolverJob?.cancel()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                callbacksToUnregister.forEach { callback ->
                    runCatching { nsdManager.unregisterServiceInfoCallback(callback) }
                }
            }

            if (discoveryStarted) {
                runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
            }
            runCatching {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            }
        }
    }

    private suspend fun resolveServiceCompat(
        nsdManager: NsdManager,
        serviceInfo: NsdServiceInfo,
    ): NsdServiceInfo? {
        repeat(MAX_RESOLVE_ATTEMPTS) { attempt ->
            val result = resolveOnceCompat(nsdManager, serviceInfo)
            when (result) {
                is ResolveResult.Success -> return result.info
                is ResolveResult.Failed -> {
                    if (result.errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && attempt + 1 < MAX_RESOLVE_ATTEMPTS) {
                        delay(RETRY_DELAY_MS)
                    } else {
                        return null
                    }
                }
                ResolveResult.Timeout -> return null
            }
        }
        return null
    }

    private suspend fun resolveOnceCompat(
        nsdManager: NsdManager,
        serviceInfo: NsdServiceInfo,
    ): ResolveResult = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : NsdManager.ResolveListener {
                override fun onResolveFailed(failedInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "Failed to resolve ${failedInfo.serviceName}: error=$errorCode")
                    if (continuation.isActive) {
                        continuation.resume(ResolveResult.Failed(errorCode))
                    }
                }

                override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                    if (continuation.isActive) {
                        continuation.resume(ResolveResult.Success(resolvedInfo))
                    }
                }
            }

            try {
                @Suppress("DEPRECATION")
                nsdManager.resolveService(serviceInfo, listener)
            } catch (e: Exception) {
                Log.w(TAG, "Exception starting resolveService for ${serviceInfo.serviceName}", e)
                if (continuation.isActive) {
                    continuation.resume(ResolveResult.Failed(NsdManager.FAILURE_INTERNAL_ERROR))
                }
            }
        }
    } ?: ResolveResult.Timeout

    private fun buildDiscoveredDevice(
        serviceInfo: NsdServiceInfo,
        useHostAddressesApi: Boolean,
    ): DiscoveredAppleTv? {
        val rawName = serviceInfo.serviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val port = serviceInfo.port
        if (port <= 0) return null

        val addresses: List<InetAddress> = if (useHostAddressesApi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            serviceInfo.hostAddresses
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(serviceInfo.host)
        }
        val host = pickPreferredHostAddress(addresses) ?: return null

        val txtAttributes: Map<String, ByteArray?> = runCatching {
            @Suppress("UNCHECKED_CAST")
            serviceInfo.attributes as Map<String, ByteArray?>
        }.getOrDefault(emptyMap())
        val txt = TxtRecordParser.parse(txtAttributes)

        val stableId = computeStableDeviceId(
            macAddress = txt.macAddress,
            host = host,
            port = port,
            serviceName = rawName,
        )

        return DiscoveredAppleTv(
            id = stableId,
            name = rawName,
            host = host,
            port = port,
            model = txt.model,
            rapportVersion = txt.rapportVersion,
            bluetoothAddress = txt.bluetoothAddress,
            macAddress = txt.macAddress,
            isAppleTvModel = txt.isAppleTvModel,
        )
    }

    private sealed interface ResolveResult {
        data class Success(val info: NsdServiceInfo) : ResolveResult
        data class Failed(val errorCode: Int) : ResolveResult
        data object Timeout : ResolveResult
    }

    companion object {
        const val COMPANION_LINK_SERVICE_TYPE = "_companion-link._tcp."
        private const val MULTICAST_LOCK_TAG = "atv-remote-mdns"
        private const val TAG = "AndroidNsdDiscovery"
        private const val RESOLVE_QUEUE_CAPACITY = 64
        private const val RESOLVE_TIMEOUT_MS = 10_000L
        private const val MAX_RESOLVE_ATTEMPTS = 2
        private const val RETRY_DELAY_MS = 200L
    }
}

internal fun normalizeServiceKey(serviceName: String): String =
    serviceName.trim().lowercase(Locale.ROOT)

internal fun pickPreferredHostAddress(addresses: List<InetAddress>): String? {
    if (addresses.isEmpty()) return null
    val nonLoopback = addresses.filterNot { it.isLoopbackAddress }
    val candidates = nonLoopback.ifEmpty { addresses }
    val preferred = candidates.firstOrNull { it is Inet4Address && !it.isLinkLocalAddress }
        ?: candidates.firstOrNull { it is Inet4Address }
        ?: candidates.firstOrNull { it is Inet6Address && !it.isLinkLocalAddress }
        ?: candidates.firstOrNull()
    return preferred?.hostAddress?.takeIf { it.isNotBlank() }
}

internal fun computeStableDeviceId(
    macAddress: String?,
    host: String,
    port: Int,
    serviceName: String,
): String {
    val normalizedMac = macAddress
        ?.lowercase(Locale.ROOT)
        ?.filter { it.isLetterOrDigit() }
        .orEmpty()
    // Rapport TXT records may contain short placeholder values like "0" for rpMac;
    // only treat rpMac as a unique hardware ID when it is long enough to be an address.
    if (normalizedMac.length >= 6) {
        return normalizedMac
    }
    val trimmedHost = host.trim().lowercase(Locale.ROOT)
    if (trimmedHost.isNotEmpty() && port > 0) {
        return "$trimmedHost:$port"
    }
    return normalizeServiceKey(serviceName)
}

internal fun List<DiscoveredAppleTv>.filterAndSort(
    includeNonAppleTv: Boolean,
): List<DiscoveredAppleTv> =
    filter { includeNonAppleTv || it.isAppleTvModel }
        .sortedWith(
            compareByDescending<DiscoveredAppleTv> { it.isAppleTvModel }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                .thenBy { it.id }
        )

internal class SafeNsdCallbackExecutor(
    private val delegate: Executor,
    private val isClosed: AtomicBoolean,
) : Executor {
    override fun execute(command: Runnable) {
        if (isClosed.get()) return
        try {
            delegate.execute {
                if (!isClosed.get()) {
                    try {
                        command.run()
                    } catch (_: Throwable) {
                        // Never allow NSD callback errors to crash background threads.
                    }
                }
            }
        } catch (_: Throwable) {
            // Never allow RejectedExecutionException or scheduling errors to kill NsdManager's HandlerThread.
        }
    }
}
