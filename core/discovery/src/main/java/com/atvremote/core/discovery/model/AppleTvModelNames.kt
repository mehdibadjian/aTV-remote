package com.atvremote.core.discovery.model

object AppleTvModelNames {
    private val knownModels: Map<String, String> = mapOf(
        "appletv14,1" to "Apple TV 4K (3rd gen)",
        "appletv11,1" to "Apple TV 4K (2nd gen)",
        "appletv6,2" to "Apple TV 4K (1st gen)",
        "appletv5,3" to "Apple TV HD",
        "appletv3,2" to "Apple TV (3rd gen)",
        "appletv3,1" to "Apple TV (3rd gen)",
        "appletv2,1" to "Apple TV (2nd gen)",
        "appletv1,1" to "Apple TV (1st gen)",
    )

    fun friendlyName(model: String?): String {
        val trimmed = model?.trim()
        if (trimmed.isNullOrEmpty()) {
            return "Apple TV"
        }
        knownModels[trimmed.lowercase()]?.let { return it }
        return if (trimmed.startsWith("AppleTV", ignoreCase = true)) {
            "Apple TV ($trimmed)"
        } else {
            trimmed
        }
    }
}
