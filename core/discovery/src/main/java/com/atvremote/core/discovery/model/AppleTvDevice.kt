package com.atvremote.core.discovery.model

import com.atvremote.core.protocol.companion.HapCredentials
import kotlinx.serialization.Serializable

data class DiscoveredAppleTv(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val model: String?,
    val rapportVersion: String?,
    val bluetoothAddress: String?,
    val macAddress: String?,
    val isAppleTvModel: Boolean,
)

@Serializable
data class PairedAppleTv(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val model: String?,
    val credentials: HapCredentials,
    val pairedAtEpochMs: Long,
    val lastConnectedEpochMs: Long,
    val pinnedRemoteBleAddress: String? = null,
    val pinnedRemoteName: String? = null,
    val airplayPort: Int? = null,
    val airplayCredentials: HapCredentials? = null,
)
