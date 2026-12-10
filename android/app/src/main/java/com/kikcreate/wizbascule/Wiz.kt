package com.kikcreate.wizbascule

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/** Pilotage local des ampoules WiZ (UDP, port 38899). */
object Wiz {
    const val PORT = 38899
    private const val GET = """{"method":"getPilot","params":{}}"""

    /** Envoie une commande et attend la réponse. Réessaie car l'UDP peut perdre des paquets. */
    fun send(ip: String, json: String, tries: Int = 4, timeoutMs: Int = 700): JSONObject? {
        val data = json.toByteArray()
        DatagramSocket().use { s ->
            s.soTimeout = timeoutMs
            val addr = InetAddress.getByName(ip)
            repeat(tries) {
                try {
                    s.send(DatagramPacket(data, data.size, addr, PORT))
                    val buf = ByteArray(2048)
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    return JSONObject(String(buf, 0, p.length))
                } catch (_: SocketTimeoutException) {
                }
            }
        }
        return null
    }

    /** Lit l'état allumé/éteint, ou null si la lampe ne répond pas. */
    fun state(ip: String): Boolean? =
        send(ip, GET)?.optJSONObject("result")?.optBoolean("state")

    fun set(ip: String, on: Boolean): Boolean =
        send(ip, """{"method":"setPilot","params":{"state":$on}}""")?.has("result") == true

    /** Inverse l'état. Renvoie le nouvel état, ou null en cas d'échec. */
    fun toggle(ip: String): Boolean? {
        val on = state(ip) ?: return null
        return if (set(ip, !on)) !on else null
    }

    data class Lamp(val ip: String, val mac: String, val on: Boolean)

    /** Cherche les lampes WiZ du réseau en envoyant getPilot à tout le réseau. */
    fun discover(waitMs: Int = 2500): List<Lamp> {
        val found = LinkedHashMap<String, Lamp>()
        DatagramSocket().use { s ->
            s.broadcast = true
            s.soTimeout = 300
            val data = GET.toByteArray()
            val bcast = InetAddress.getByName("255.255.255.255")
            val end = System.currentTimeMillis() + waitMs
            var nextSend = 0L
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextSend) {
                    s.send(DatagramPacket(data, data.size, bcast, PORT))
                    nextSend = System.currentTimeMillis() + 800
                }
                try {
                    val buf = ByteArray(2048)
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    val r = JSONObject(String(buf, 0, p.length)).optJSONObject("result") ?: continue
                    val ip = p.address.hostAddress ?: continue
                    found[ip] = Lamp(ip, r.optString("mac"), r.optBoolean("state"))
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                }
            }
        }
        return found.values.toList()
    }

    fun tagUri(ip: String) = "wizbascule://toggle?ip=$ip"
}
