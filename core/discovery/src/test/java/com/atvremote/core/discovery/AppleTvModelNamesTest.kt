package com.atvremote.core.discovery

import com.atvremote.core.discovery.model.AppleTvModelNames
import org.junit.Assert.assertEquals
import org.junit.Test

class AppleTvModelNamesTest {

    @Test
    fun mapsAllKnownAppleTvModels() {
        assertEquals("Apple TV 4K (3rd gen)", AppleTvModelNames.friendlyName("AppleTV14,1"))
        assertEquals("Apple TV 4K (2nd gen)", AppleTvModelNames.friendlyName("AppleTV11,1"))
        assertEquals("Apple TV 4K (1st gen)", AppleTvModelNames.friendlyName("AppleTV6,2"))
        assertEquals("Apple TV HD", AppleTvModelNames.friendlyName("AppleTV5,3"))
        assertEquals("Apple TV (3rd gen)", AppleTvModelNames.friendlyName("AppleTV3,2"))
        assertEquals("Apple TV (3rd gen)", AppleTvModelNames.friendlyName("AppleTV3,1"))
        assertEquals("Apple TV (2nd gen)", AppleTvModelNames.friendlyName("AppleTV2,1"))
        assertEquals("Apple TV (1st gen)", AppleTvModelNames.friendlyName("AppleTV1,1"))
    }

    @Test
    fun matchesCaseInsensitivelyAndTrimsWhitespace() {
        assertEquals("Apple TV 4K (3rd gen)", AppleTvModelNames.friendlyName("  appletv14,1  "))
        assertEquals("Apple TV HD", AppleTvModelNames.friendlyName("APPLETV5,3"))
    }

    @Test
    fun handlesUnknownAppleTvNonAppleTvAndNullModels() {
        assertEquals("Apple TV (AppleTV16,1)", AppleTvModelNames.friendlyName("AppleTV16,1"))
        assertEquals("Mac14,2", AppleTvModelNames.friendlyName("Mac14,2"))
        assertEquals("Apple TV", AppleTvModelNames.friendlyName(null))
        assertEquals("Apple TV", AppleTvModelNames.friendlyName(""))
        assertEquals("Apple TV", AppleTvModelNames.friendlyName("   "))
    }
}
