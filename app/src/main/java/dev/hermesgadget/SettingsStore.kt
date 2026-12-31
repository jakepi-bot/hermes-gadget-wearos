package dev.hermesgadget

import android.content.SharedPreferences

/** A saved gateway configuration (host + port). */
data class GadgetSettings(val host: String, val port: Int) {
    val isConfigured: Boolean get() = host.isNotBlank()

    /** WebSocket endpoint the gadget plugin listens on, e.g. ws://host:8765/gadget */
    fun url(path: String = SettingsFormat.PATH): String? =
        if (!isConfigured) null else SettingsFormat.buildUrl(host, port, path)

    fun hostPort(): String = "$host:$port"
}

/** Pure, JVM-testable formatting rules for the setup screen. */
object SettingsFormat {
    const val DEFAULT_PORT = 8765
    const val PATH = "/gadget"

    /**
     * Normalise user input into a bare host name. Accepts a bare host, `host:port`,
     * or a full URL such as `ws://host:8765/gadget`; returns the lowercase host,
     * or "" when the input cannot be a host.
     */
    fun normalizeHost(raw: String): String {
        var s = raw.trim().lowercase()
        if (s.isEmpty()) return ""
        s = s.substringAfter("://", s)               // strip ws:// http:// etc
        var authority = s.substringBefore('/').substringBefore('?').substringBefore('#')
        authority = authority.substringAfterLast('@') // strip userinfo
        if (authority.startsWith("[")) {              // [ipv6] literal
            val end = authority.indexOf(']')
            if (end < 0) return ""
            authority = authority.substring(1, end)
        } else if (authority.count { it == ':' } == 1) {
            authority = authority.substringBefore(':')
        }
        authority = authority.trim().trimEnd('.')
        if (authority.isEmpty()) return ""
        if (!authority.all { it.isLetterOrDigit() || it in ".-_" }) return ""
        return authority
    }

    /** Parse a port; blank -> default, invalid/out-of-range -> null. */
    fun parsePort(raw: String, default: Int = DEFAULT_PORT): Int? {
        val t = raw.trim()
        if (t.isEmpty()) return default
        val n = t.toIntOrNull() ?: return null
        return if (n in 1..65535) n else null
    }

    /** Parse `host`, `host:port`, or a full gateway URL into settings. Null if unusable. */
    fun parseGatewayInput(raw: String, fallbackPort: Int = DEFAULT_PORT): GadgetSettings? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        val afterScheme = s.substringAfter("://", s)
        var authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        authority = authority.substringAfterLast('@')
        var portPart: String? = null
        if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end < 0) return null
            portPart = authority.substring(end + 1).removePrefix(":").ifEmpty { null }
        } else if (authority.count { it == ':' } == 1) {
            portPart = authority.substringAfter(':')
            authority = authority.substringBefore(':')
        }
        val host = normalizeHost(authority)
        if (host.isEmpty()) return null
        val port = if (portPart != null) parsePort(portPart, -1) ?: return null else fallbackPort
        if (port !in 1..65535) return null
        return GadgetSettings(host, port)
    }

    /** Build ws://host:port/gadget; null when host or port is unusable. */
    fun buildUrl(host: String, port: Int, path: String = PATH): String? {
        val h = normalizeHost(host)
        if (h.isEmpty()) return null
        if (port !in 1..65535) return null
        val p = if (path.startsWith("/")) path else "/$path"
        return "ws://$h:$port$p"
    }
}

/** Persistence abstraction so saved-value logic is unit-testable on the JVM. */
interface SettingsStore {
    fun load(): GadgetSettings?
    fun save(settings: GadgetSettings)
    fun reset()
}

/** Android SharedPreferences-backed store. */
class SharedSettingsStore(private val prefs: SharedPreferences) : SettingsStore {
    override fun load(): GadgetSettings? {
        val host = prefs.getString(KEY_HOST, null) ?: return null
        val h = SettingsFormat.normalizeHost(host)
        if (h.isEmpty()) return null
        val portRaw = prefs.getString(KEY_PORT, null)
        val port = SettingsFormat.parsePort(portRaw ?: "", SettingsFormat.DEFAULT_PORT)
            ?: SettingsFormat.DEFAULT_PORT
        return GadgetSettings(h, port)
    }

    override fun save(settings: GadgetSettings) {
        prefs.edit()
            .putString(KEY_HOST, settings.host)
            .putString(KEY_PORT, settings.port.toString())
            .apply()
    }

    override fun reset() {
        prefs.edit().remove(KEY_HOST).remove(KEY_PORT).apply()
    }

    companion object {
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
    }
}

/** In-memory store for tests and previews. */
class MapSettingsStore : SettingsStore {
    val map = mutableMapOf<String, String>()
    override fun load(): GadgetSettings? {
        val host = map["host"] ?: return null
        val h = SettingsFormat.normalizeHost(host)
        if (h.isEmpty()) return null
        val port = SettingsFormat.parsePort(map["port"] ?: "", SettingsFormat.DEFAULT_PORT)
            ?: SettingsFormat.DEFAULT_PORT
        return GadgetSettings(h, port)
    }
    override fun save(settings: GadgetSettings) {
        map["host"] = settings.host
        map["port"] = settings.port.toString()
    }
    override fun reset() {
        map.remove("host")
        map.remove("port")
    }
}
