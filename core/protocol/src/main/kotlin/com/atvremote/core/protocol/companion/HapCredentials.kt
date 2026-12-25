package com.atvremote.core.protocol.companion

import kotlinx.serialization.Serializable

@Serializable
data class HapCredentials(
    val atvId: String,
    val atvLtpkHex: String,
    val clientId: String,
    val clientLtskHex: String,
    val rpId: String,
)
