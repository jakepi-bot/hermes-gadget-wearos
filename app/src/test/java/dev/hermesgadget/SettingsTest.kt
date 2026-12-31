package dev.hermesgadget

import org.junit.Test
import org.junit.Assert.*

/** JVM unit tests for setup-screen host/port parsing, ws URL building, and saved settings. */
class SettingsTest {

    @Test
    fun testNormalizeHostTrimsWhitespace() {
        assertEquals("hermes.local", SettingsFormat.normalizeHost(" hermes.local "))
        assertEquals("192.168.1.20", SettingsFormat.normalizeHost(" 192.168.1.20 "))
    }

    @Test
    fun testNormalizeHostStripsSchemes() {
        assertEquals("host", SettingsFormat.normalizeHost("ws://host:8765/gadget"))
        assertEquals("host", SettingsFormat.normalizeHost("wss://host:8765/gadget"))
        assertEquals("host", SettingsFormat.normalizeHost("http://host/gadget"))
        assertEquals("host", SettingsFormat.normalizeHost("https://host/path"))
    }

    @Test
    fun testNormalizeHostStripsPortAndPath() {
        assertEquals("my-host.local", SettingsFormat.normalizeHost("my-host.local:8765/gadget"))
        assertEquals("my-host", SettingsFormat.normalizeHost("my-host:9000"))
    }

    @Test
    fun testNormalizeHostRejectsInvalid() {
        assertTrue(SettingsFormat.normalizeHost("").isEmpty())
        assertTrue(SettingsFormat.normalizeHost("   ").isEmpty())
        assertTrue(SettingsFormat.normalizeHost("ws://").isEmpty())
        assertTrue(SettingsFormat.normalizeHost("bad:host:extra").isEmpty())
    }

    @Test
    fun testParsePortDefaultsAndValidates() {
        assertEquals(SettingsFormat.DEFAULT_PORT, SettingsFormat.parsePort("", SettingsFormat.DEFAULT_PORT))
        assertEquals(SettingsFormat.DEFAULT_PORT, SettingsFormat.parsePort("   ", SettingsFormat.DEFAULT_PORT))
        assertEquals(8765, SettingsFormat.parsePort("8765", SettingsFormat.DEFAULT_PORT))
        assertEquals(9000, SettingsFormat.parsePort("9000", SettingsFormat.DEFAULT_PORT))
        assertNull(SettingsFormat.parsePort("abc", SettingsFormat.DEFAULT_PORT))
        assertNull(SettingsFormat.parsePort("0", SettingsFormat.DEFAULT_PORT))
        assertNull(SettingsFormat.parsePort("-1", SettingsFormat.DEFAULT_PORT))
        assertNull(SettingsFormat.parsePort("70000", SettingsFormat.DEFAULT_PORT))
    }

    @Test
    fun testBuildUrlProducesWsEndpoint() {
        assertEquals("ws://hermes.local:8765/gadget", SettingsFormat.buildUrl("hermes.local", 8765))
        assertEquals("ws://192.168.1.20:9000/gadget", SettingsFormat.buildUrl("192.168.1.20", 9000))
        assertEquals("ws://host:8080/custom", SettingsFormat.buildUrl("host", 8080, "/custom"))
        assertEquals("ws://host:8080/custom", SettingsFormat.buildUrl("host", 8080, "custom"))
        assertNull(SettingsFormat.buildUrl("", 8765))
        assertNull(SettingsFormat.buildUrl("host", 0))
    }

    @Test
    fun testParseGatewayInputHandlesFullUrl() {
        val s = SettingsFormat.parseGatewayInput("ws://host:9000/gadget")
        assertNotNull(s)
        assertEquals("host", s!!.host)
        assertEquals(9000, s.port)

        val s2 = SettingsFormat.parseGatewayInput("host")
        assertNotNull(s2)
        assertEquals("host", s2!!.host)
        assertEquals(SettingsFormat.DEFAULT_PORT, s2.port)

        assertNull(SettingsFormat.parseGatewayInput(""))
        assertNull(SettingsFormat.parseGatewayInput("bad:host:extra"))
    }

    @Test
    fun testMapSettingsStoreSaveLoadReset() {
        val store = MapSettingsStore()
        store.save(GadgetSettings("myhost", 9000))
        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals("myhost", loaded!!.host)
        assertEquals(9000, loaded.port)

        store.reset()
        assertNull(store.load())
    }

    @Test
    fun testMapSettingsStoreLoadsNormalizedValues() {
        val store = MapSettingsStore()
        store.map["host"] = " ws://Example.Host:8765/gadget "
        store.map["port"] = "9000"
        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals("example.host", loaded!!.host)
        assertEquals(9000, loaded.port)
    }
}
