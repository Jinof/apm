package com.jinof.apm

import org.junit.Assert.*
import org.junit.Test

class EndpointPolicyTest {
    @Test fun pickerDeduplicatesExactNamesWithCurrentThenHistoryThenProfiles() {
        val profiles = ApiProfiles(listOf("Home", "Work", " Home ", "Work", "").mapIndexed { index, name ->
            ApiProfile(index.toString(), "test", InferenceConfig(wifiSsid = name))
        }, "0")
        val choices = wifiChoices("Home", listOf("Cafe", "Home", "home", "Cafe", ""), profiles)
        assertEquals(listOf("Home", "Cafe", "home", "Work", " Home "), choices.keys.toList())
        assertEquals(WifiSource.CURRENT, choices["Home"])
        assertEquals(WifiSource.RECENT, choices["Cafe"])
        assertEquals(WifiSource.PROFILE, choices["Work"])
        assertEquals(WifiSource.PROFILE, wifiChoices(null, emptyList(), profiles)["Home"])
        assertTrue(wifiChoices(null, emptyList(), ApiProfiles.single()).isEmpty())
    }

    @Test fun recentlyConnectedNetworksAreUniqueNewestFirstAndBounded() {
        var recent = emptyList<String>()
        repeat(25) { recent = recentWifiNames("Wi-Fi $it", recent) }
        assertEquals((24 downTo 5).map { "Wi-Fi $it" }, recent)
        assertEquals(listOf("Wi-Fi 8") + recent.filterNot { it == "Wi-Fi 8" }, recentWifiNames("Wi-Fi 8", recent))
    }

    @Test fun wifiRuleRequiresAnExactReadableNameAndKeepsTheTaskSnapshot() {
        val saved = EndpointPolicy.validate(InferenceConfig(" https://away.example/proxy/ ", "vision", true,
            "key", concurrency = 3, mergeCount = 2, protocol = ApiProtocol.MESSAGES,
            wifiSsid = " 家中 Wi-Fi ", lanEndpoint = " http://192.168.1.7:3000/gateway/v1/ "))
        val running = saved.forWifi(wifiName("\" 家中 Wi-Fi \""))
        assertEquals(saved.copy(endpoint = "http://192.168.1.7:3000/gateway/v1"), running)
        for (name in listOf(null, "", "\"\"", "<unknown ssid>", "\"<unknown ssid>\"", "0x", "家中 Wi-Fi",
            " 家中 Wi-fi ", " 家中 Wi-Fi 2 ", " 家中 ")) {
            assertSame(saved, saved.forWifi(wifiName(name)))
        }
        assertEquals("https://away.example/proxy", saved.endpoint)
        assertEquals("http://192.168.1.7:3000/gateway/v1", running.versionedBase)
        assertEquals("0x", wifiName("\"0x\""))
        assertEquals("a\"b", wifiName("\"a\"b\""))
        assertNull(wifiName("<unknown ssid>"))
        assertFalse(running.toString().contains(saved.wifiSsid))
        assertFalse(running.toString().contains(saved.lanEndpoint))
        assertFalse(InferenceConfig().usesLan(""))
        assertThrows(IllegalArgumentException::class.java) {
            EndpointPolicy.validate(running.copy(allowRemote = false))
        }
    }

    @Test fun bothAddressesMustBeValidEvenIfOnlyOneWouldBeSelected() {
        val rule = InferenceConfig("https://away.example", wifiSsid = "xxx", lanEndpoint = "https://server.local")
        for (address in listOf("", " ", "ftp://host", "https://name:pass@host", "http://host?secret",
            "http://host#frag", "http://host:65536", "http://host/../v1")) {
            assertThrows(IllegalArgumentException::class.java) { EndpointPolicy.validateAddress(rule.copy(endpoint = address)) }
            assertThrows(IllegalArgumentException::class.java) { EndpointPolicy.validateAddress(rule.copy(lanEndpoint = address)) }
        }
        for (name in listOf("", " ", "a\nb", "家".repeat(11))) {
            assertThrows(IllegalArgumentException::class.java) { EndpointPolicy.validateAddress(rule.copy(wifiSsid = name)) }
        }
        val plain = rule.copy(wifiSsid = "", lanEndpoint = "")
        assertEquals(plain, EndpointPolicy.validateAddress(plain).forWifi("xxx"))
    }

    @Test fun mergeCountDefaultsToOneAndIsBoundedIndependentlyOfConcurrency() {
        assertEquals(1, InferenceConfig().mergeCount)
        for (count in listOf(0, 9, -1)) assertThrows(IllegalArgumentException::class.java) {
            EndpointPolicy.validate(InferenceConfig("http://localhost/v1", "model", true, mergeCount = count))
        }
        val c = EndpointPolicy.validate(InferenceConfig("http://localhost/v1", "model", true, concurrency = 2, mergeCount = 8))
        assertEquals(2, c.concurrency); assertEquals(8, c.mergeCount)
    }

    @Test fun concurrencyDefaultsToEightAndRejectsOutOfRange() {
        assertEquals(8, InferenceConfig().concurrency)
        for (value in listOf(0, 9, -1)) {
            assertThrows(IllegalArgumentException::class.java) {
                EndpointPolicy.validate(InferenceConfig("http://localhost/v1", "model", true, concurrency = value))
            }
        }
        for (value in listOf(1, 2, 8)) {
            assertEquals(value, EndpointPolicy.validate(
                InferenceConfig("http://localhost/v1", "model", true, concurrency = value)).concurrency)
        }
    }

    @Test fun bypassesProxyOnlyForLocalAddresses() {
        fun local(host: String) = EndpointPolicy.isLocalNetwork(InferenceConfig("http://$host/v1"))
        for (host in listOf("localhost", "127.0.0.1", "[::1]", "pc.local", "192.168.0.3", "10.0.0.1", "172.31.0.2", "169.254.0.2"))
            assertTrue(host, local(host))
        for (host in listOf("127.0.0.1.example.com", "172.32.0.2", "api.example.com", "192.0.2.1"))
            assertFalse(host, local(host))
    }

    @Test fun defaultIsUnconfiguredAndCannotSendRequests() {
        val config = InferenceConfig()
        assertEquals("", config.endpoint)
        assertEquals("", config.modelName)
        assertFalse(config.allowRemote)
        assertThrows(IllegalArgumentException::class.java) { EndpointPolicy.validate(config) }
    }

    @Test fun everyEndpointRequiresConsentIncludingLoopback() {
        for (endpoint in listOf("http://127.0.0.1:11434/v1", "http://192.0.2.2:8094/v1", "https://api.example.com/v1")) {
            assertThrows(IllegalArgumentException::class.java) {
                EndpointPolicy.validate(InferenceConfig(endpoint, "vision", false))
            }
        }
    }

    @Test fun normalizesBaseUrlAndKeepsConsentAndSecret() {
        val config = EndpointPolicy.validate(InferenceConfig(" https://api.example.com/v1/ ", " vision ", true, "private-key"))
        assertEquals("https://api.example.com/v1", config.endpoint)
        assertEquals("vision", config.modelName)
        assertTrue(config.allowRemote)
        assertEquals("private-key", config.apiKey)
        assertFalse(config.toString().contains("private-key"))
        assertFalse(config.toString().contains("api.example.com"))
    }

    @Test fun rejectsEmbeddedCredentialsFragmentsAndHeaderInjection() {
        for (endpoint in listOf("https://user:secret@example.com/v1", "https://example.com/v1?key=secret", "https://example.com/v1#secret", "https://example.com:70000/v1", "https://example.com/../v1")) {
            assertThrows(IllegalArgumentException::class.java) { EndpointPolicy.validate(InferenceConfig(endpoint, "vision", true)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            EndpointPolicy.validate(InferenceConfig("https://example.com/v1", "vision", true, "key\r\nOther: value"))
        }
    }

    @Test fun migratesOnlyTheLegacyEndpointPathWithoutChangingHost() {
        assertEquals("http://192.0.2.2:11434/v1", SettingsStore.migratedEndpoint("http://192.0.2.2:11434/"))
        assertEquals("https://models.example.com/old/v1", SettingsStore.migratedEndpoint("https://models.example.com/old"))
        assertEquals("https://models.example.com/old/v1", SettingsStore.migratedEndpoint("https://models.example.com/old/v1/"))
        assertEquals("", SettingsStore.migratedEndpoint("https://user:secret@example.com"))
    }
}
