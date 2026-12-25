package com.wetrace.app.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaServerTest {
    @Test
    fun normalizeBaseUrlAddsSchemeAndTrims() {
        assertEquals("", MediaServerConfig.normalizeBaseUrl("   "))
        assertEquals("http://192.168.1.10:8080", MediaServerConfig.normalizeBaseUrl(" 192.168.1.10:8080/ "))
        assertEquals("https://media.example.com", MediaServerConfig.normalizeBaseUrl("https://media.example.com///"))
        assertEquals("http://10.0.2.2:8080", MediaServerConfig.normalizeBaseUrl("http://10.0.2.2:8080"))
    }

    @Test
    fun isValidBaseUrlChecksSchemeAndHost() {
        assertTrue(MediaServerConfig.isValidBaseUrl("192.168.1.10:8080"))
        assertTrue(MediaServerConfig.isValidBaseUrl("https://media.example.com"))
        assertTrue(MediaServerConfig.isValidBaseUrl("http://localhost:8080"))
        assertFalse(MediaServerConfig.isValidBaseUrl(""))
        assertFalse(MediaServerConfig.isValidBaseUrl("ftp://example.com"))
        assertFalse(MediaServerConfig.isValidBaseUrl("http://"))
        assertFalse(MediaServerConfig.isValidBaseUrl("not a url"))
    }

    @Test
    fun isActiveRequiresEnabledAndValidUrl() {
        assertFalse(MediaServerConfig().isActive)
        assertFalse(MediaServerConfig(baseUrl = "http://192.168.1.10:8080", enabled = false).isActive)
        assertFalse(MediaServerConfig(baseUrl = "bad url", enabled = true).isActive)
        assertTrue(MediaServerConfig(baseUrl = "192.168.1.10:8080", enabled = true).isActive)
    }

    @Test
    fun normalizedTrimsTokenAndBaseUrl() {
        val config = MediaServerConfig(baseUrl = " 192.168.1.10:8080/ ", token = " secret ", enabled = true).normalized()
        assertEquals("http://192.168.1.10:8080", config.baseUrl)
        assertEquals("secret", config.token)
    }

    @Test
    fun displayHostIncludesPortWhenPresent() {
        assertEquals("192.168.1.10:8080", MediaServerConfig(baseUrl = "192.168.1.10:8080").displayHost)
        assertEquals("media.example.com", MediaServerConfig(baseUrl = "https://media.example.com/base").displayHost)
    }

    @Test
    fun defaultServerIsDisabledAndEmpty() {
        val config = MediaServerConfig.DEFAULT
        assertFalse(config.isActive)
        assertEquals("", config.baseUrl)
        assertEquals("", config.token)
        assertFalse(config.enabled)
        assertEquals(config, config.normalized())
    }

    @Test
    fun hashHelpersMatchKnownDigests() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            RemoteMediaUploader.sha256Hex("abc".toByteArray()),
        )
        assertEquals("900150983cd24fb0d6963f7d28e17f72", RemoteMediaUploader.md5Hex("abc"))
    }
}
