package dev.pixel.capsule

import java.io.IOException
import org.json.JSONObject

data class Plug(val name: String, val origin: String)
data class PlugState(val on: Boolean, val watts: Double?)

/** One plug on the screen. With no confirmed state a tap only re-reads the device. */
class PlugSwitch(val plug: Plug, private val changed: () -> Unit) {
    var state: PlugState? = null
        private set
    var busy = false
        private set

    private fun request(work: () -> PlugState) {
        if (busy) return
        busy = true
        changed()
        Net.run(work) {
            state = it.getOrNull()
            busy = false
            changed()
        }
    }

    fun read() = request { Shelly.status(plug) }
    fun press() {
        val known = state ?: return read()
        request { Shelly.set(plug, !known.on) }
    }
}

object Shelly {
    // Commands go over plain HTTP, so only literal private IPv4 addresses are accepted.
    private fun local(host: String): Boolean {
        val parts = host.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 } || parts.joinToString(".") != host) return false
        return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) || (parts[0] == 192 && parts[1] == 168)
    }

    fun parse(line: String): Plug? {
        val name = line.substringBefore('=').trim()
        val host = line.substringAfter('=', "").trim()
        return if (name.isEmpty() || !local(host)) null else Plug(name, "http://$host")
    }

    fun plugs(text: String?) = text.orEmpty().lines().mapNotNull(::parse)

    private fun json(plug: Plug, path: String) = JSONObject(Net.get(plug.origin + path))
    private fun modern(plug: Plug) = json(plug, "/shelly").optInt("gen", 1) >= 2

    private fun read(plug: Plug, modern: Boolean): PlugState {
        if (!modern) return PlugState(json(plug, "/relay/0").getBoolean("ison"), null)
        val status = json(plug, "/rpc/Switch.GetStatus?id=0")
        return PlugState(status.getBoolean("output"),
            if (status.has("apower")) status.getDouble("apower") else null)
    }

    fun status(plug: Plug) = read(plug, modern(plug))

    /** The returned state is always read back from the device, never assumed from the command. */
    fun set(plug: Plug, on: Boolean): PlugState {
        val modern = modern(plug)
        Net.get(plug.origin + if (modern) "/rpc/Switch.Set?id=0&on=$on"
            else "/relay/0?turn=${if (on) "on" else "off"}")
        return read(plug, modern).also { if (it.on != on) throw IOException("Not confirmed") }
    }
}
