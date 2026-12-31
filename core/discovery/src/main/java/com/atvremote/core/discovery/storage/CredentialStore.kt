package com.atvremote.core.discovery.storage

import android.content.Context
import android.util.Log
import com.atvremote.core.discovery.model.PairedAppleTv
import com.atvremote.core.protocol.companion.HapCredentials
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface PairedDeviceStore {
    val pairedDevices: StateFlow<List<PairedAppleTv>>
    suspend fun save(device: PairedAppleTv)
    suspend fun remove(id: String)
    suspend fun updateEndpoint(id: String, host: String, port: Int)
    suspend fun updatePinnedRemote(id: String, bleAddress: String?, remoteName: String?)
    suspend fun updateAirPlayConfig(id: String, airplayPort: Int?, credentials: HapCredentials?)
    suspend fun markLastConnected(id: String)
}

class AndroidKeystorePairedDeviceStore(
    context: Context,
    private val crypto: KeystoreCrypto = KeystoreCrypto(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) : PairedDeviceStore {

    private val storageFile = File(context.applicationContext.filesDir, STORAGE_FILE_NAME)
    private val mutex = Mutex()
    private val _pairedDevices = MutableStateFlow(loadInitialDevices())

    override val pairedDevices: StateFlow<List<PairedAppleTv>> = _pairedDevices.asStateFlow()

    override suspend fun save(device: PairedAppleTv) {
        mutate { current ->
            upsertPairedDevice(current, device)
        }
    }

    override suspend fun remove(id: String) {
        mutate { current ->
            val updated = current.filterNot { it.id == id }
            if (updated.size == current.size) current else updated
        }
    }

    override suspend fun updateEndpoint(id: String, host: String, port: Int) {
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                if (existing.host == host && existing.port == port) {
                    existing
                } else {
                    existing.copy(host = host, port = port)
                }
            }
        }
    }

    override suspend fun updatePinnedRemote(id: String, bleAddress: String?, remoteName: String?) {
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                if (existing.pinnedRemoteBleAddress == bleAddress && existing.pinnedRemoteName == remoteName) {
                    existing
                } else {
                    existing.copy(
                        pinnedRemoteBleAddress = bleAddress,
                        pinnedRemoteName = remoteName,
                    )
                }
            }
        }
    }

    override suspend fun updateAirPlayConfig(
        id: String,
        airplayPort: Int?,
        credentials: HapCredentials?,
    ) {
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                if (existing.airplayPort == airplayPort && existing.airplayCredentials == credentials) {
                    existing
                } else {
                    existing.copy(
                        airplayPort = airplayPort,
                        airplayCredentials = credentials,
                    )
                }
            }
        }
    }

    override suspend fun markLastConnected(id: String) {
        val now = clock()
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                existing.copy(lastConnectedEpochMs = now)
            }
        }
    }

    private suspend fun mutate(transform: (List<PairedAppleTv>) -> List<PairedAppleTv>) {
        withContext(ioDispatcher) {
            mutex.withLock {
                val current = _pairedDevices.value
                val next = transform(current).sortedForDisplay()
                if (next == current) return@withLock

                val plaintext = encodePairedDevices(next).toByteArray(Charsets.UTF_8)
                val encrypted = crypto.encrypt(plaintext)
                writeFileAtomically(storageFile, encrypted)
                _pairedDevices.value = next
            }
        }
    }

    private fun loadInitialDevices(): List<PairedAppleTv> {
        if (!storageFile.exists()) return emptyList()
        return try {
            val encrypted = storageFile.readBytes()
            val json = crypto.decrypt(encrypted).toString(Charsets.UTF_8)
            decodePairedDevices(json).sortedForDisplay()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read paired Apple TV credentials; starting empty", e)
            emptyList()
        }
    }

    companion object {
        const val STORAGE_FILE_NAME = "paired_apple_tvs.enc"
        private const val TAG = "PairedDeviceStore"
    }
}

class InMemoryPairedDeviceStore(
    initial: List<PairedAppleTv> = emptyList(),
    private val clock: () -> Long = System::currentTimeMillis,
) : PairedDeviceStore {

    private val mutex = Mutex()
    private val _pairedDevices = MutableStateFlow(
        initial
            .fold(emptyList<PairedAppleTv>()) { acc, device -> upsertPairedDevice(acc, device) }
            .sortedForDisplay()
    )

    override val pairedDevices: StateFlow<List<PairedAppleTv>> = _pairedDevices.asStateFlow()

    override suspend fun save(device: PairedAppleTv) {
        mutate { current -> upsertPairedDevice(current, device) }
    }

    override suspend fun remove(id: String) {
        mutate { current ->
            val updated = current.filterNot { it.id == id }
            if (updated.size == current.size) current else updated
        }
    }

    override suspend fun updateEndpoint(id: String, host: String, port: Int) {
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                existing.copy(host = host, port = port)
            }
        }
    }

    override suspend fun updatePinnedRemote(id: String, bleAddress: String?, remoteName: String?) {
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                existing.copy(
                    pinnedRemoteBleAddress = bleAddress,
                    pinnedRemoteName = remoteName,
                )
            }
        }
    }

    override suspend fun updateAirPlayConfig(
        id: String,
        airplayPort: Int?,
        credentials: HapCredentials?,
    ) {
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                if (existing.airplayPort == airplayPort && existing.airplayCredentials == credentials) {
                    existing
                } else {
                    existing.copy(
                        airplayPort = airplayPort,
                        airplayCredentials = credentials,
                    )
                }
            }
        }
    }

    override suspend fun markLastConnected(id: String) {
        val now = clock()
        mutate { current ->
            updatePairedDevice(current, id) { existing ->
                existing.copy(lastConnectedEpochMs = now)
            }
        }
    }

    private suspend fun mutate(transform: (List<PairedAppleTv>) -> List<PairedAppleTv>) {
        mutex.withLock {
            val current = _pairedDevices.value
            val next = transform(current).sortedForDisplay()
            if (next != current) {
                _pairedDevices.value = next
            }
        }
    }
}

internal val pairedDevicesJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal fun encodePairedDevices(devices: List<PairedAppleTv>): String =
    pairedDevicesJson.encodeToString(devices)

internal fun decodePairedDevices(rawJson: String): List<PairedAppleTv> =
    pairedDevicesJson.decodeFromString(rawJson)

internal fun upsertPairedDevice(
    devices: List<PairedAppleTv>,
    device: PairedAppleTv,
): List<PairedAppleTv> {
    val withoutExisting = devices.filterNot { it.id == device.id }
    return withoutExisting + device
}

internal fun updatePairedDevice(
    devices: List<PairedAppleTv>,
    id: String,
    transform: (PairedAppleTv) -> PairedAppleTv,
): List<PairedAppleTv> {
    var changed = false
    val updated = devices.map { device ->
        if (device.id == id) {
            val next = transform(device)
            if (next != device) changed = true
            next
        } else {
            device
        }
    }
    return if (changed) updated else devices
}

internal fun List<PairedAppleTv>.sortedForDisplay(): List<PairedAppleTv> =
    sortedWith(
        compareByDescending<PairedAppleTv> { it.lastConnectedEpochMs }
            .thenByDescending { it.pairedAtEpochMs }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            .thenBy { it.id }
    )

internal fun writeFileAtomically(target: File, data: ByteArray) {
    val parent = target.parentFile ?: throw IOException("Target file has no parent directory: $target")
    if (!parent.exists() && !parent.mkdirs()) {
        throw IOException("Unable to create parent directory: $parent")
    }
    val tempFile = File.createTempFile(target.name, ".tmp", parent)
    var moved = false
    try {
        FileOutputStream(tempFile).use { fos ->
            fos.write(data)
            fos.fd.sync()
        }
        try {
            Files.move(
                tempFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            moved = true
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tempFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            moved = true
        }
    } finally {
        if (!moved && tempFile.exists()) {
            tempFile.delete()
        }
    }
}
