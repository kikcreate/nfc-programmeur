package com.kikcreate.telecommandetv

import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Ce que la TV dit d'elle-même sur http://IP:8001/api/v2/. */
data class TvInfo(
    val ip: String, val name: String, val model: String, val mac: String, val id: String,
    /** "on", "standby", ou "" si la TV ne le précise pas. */
    val power: String,
    val tokenAuth: Boolean,
    /** TV de 2014-2015, qui utilisent un autre protocole (chiffré, avec code PIN). */
    val tooOld: Boolean,
) {
    val isOn get() = power != "standby"
}

enum class TvApp(val key: String, val label: String, val color: Long, vararg val ids: String) {
    NETFLIX("netflix", "Netflix", 0xFFB20710, "3201907018807", "11101200001"),
    YOUTUBE("youtube", "YouTube", 0xFFCC0000, "111299001912"),
    PRIME("prime", "Prime Video", 0xFF0F6FA8, "3201910019365", "3201512006785"),
    DISNEY("disney", "Disney+", 0xFF113CCF, "3201901017640"),
    APPLETV("appletv", "Apple TV", 0xFF3A3A3C, "3201807016597"),
    SPOTIFY("spotify", "Spotify", 0xFF14803C, "3201606009684"),
    DEEZER("deezer", "Deezer", 0xFF7B2FBE, "3201608010191"),
    TWITCH("twitch", "Twitch", 0xFF6B35C9, "3202203026841"),
    PLEX("plex", "Plex", 0xFF8A6200, "3201512006963");

    companion object { fun of(key: String?) = values().firstOrNull { it.key == key } }
}

/** La TV a refusé, ou personne n'a accepté la demande affichée à l'écran. */
class RefusedException : IOException("Accès refusé par la TV")

/** L'utilisateur a annulé. */
class CancelledException : Exception()

/** Pilotage local d'une TV Samsung Tizen (2016 et après). Aucun appel Android ici. */
class SamsungTv(
    @Volatile var ip: String,
    @Volatile var mac: String = "",
    @Volatile var id: String = "",
    @Volatile var token: String = "",
    private val onChange: (SamsungTv) -> Unit = {},
) {
    @Volatile private var remote: WebSocket? = null

    // --- Télécommande ---

    /** Ouvre la connexion. La première fois, la TV demande d'autoriser le téléphone : on attend la réponse. */
    @Synchronized
    fun connect(): WebSocket {
        remote?.let { if (!it.closed) return it }
        val name = Base64.getEncoder().encodeToString("TelecommandeNFC".toByteArray())
        val path = "/api/v2/channels/samsung.remote.control?name=" + URLEncoder.encode(name, "UTF-8")
        val auth = if (token.isEmpty()) "" else "&token=" + URLEncoder.encode(token, "UTF-8")
        val ws = try {
            WebSocket(ip, TLS_PORT, true, path + auth, 2500, PAIRING_MS)
        } catch (e: SocketTimeoutException) {
            throw e
        } catch (e: IOException) {
            // Modèles de 2016 : pas de port sécurisé.
            WebSocket(ip, HTTP_PORT, false, path, 2500, PAIRING_MS)
        }
        try {
            while (true) {
                val msg = JSONObject(ws.read())
                when (msg.optString("event")) {
                    "ms.channel.connect" -> {
                        val newToken = msg.optJSONObject("data")?.optString("token").orEmpty()
                        if (newToken.isNotEmpty() && newToken != token) { token = newToken; onChange(this) }
                        break
                    }
                    "ms.channel.unauthorized", "ms.channel.timeOut" -> throw RefusedException()
                }
            }
        } catch (e: SocketTimeoutException) {
            ws.close()
            throw RefusedException()
        } catch (e: Exception) {
            ws.close()
            throw e
        }
        ws.setReadTimeout(0)
        // Vide les messages de la TV, répond à ses pings et repère la coupure.
        Thread {
            try { while (true) ws.read() } catch (_: Exception) { } finally { ws.close() }
        }.apply { isDaemon = true }.start()
        remote = ws
        return ws
    }

    fun disconnect() { remote?.close(); remote = null }

    private fun send(json: JSONObject) {
        val text = json.toString()
        try {
            connect().send(text)
        } catch (e: RefusedException) {
            throw e
        } catch (e: IOException) {
            // Connexion morte entre-temps : une seule nouvelle tentative.
            disconnect()
            connect().send(text)
        }
    }

    private fun control(vararg params: Pair<String, Any>) = send(
        JSONObject().put("method", "ms.remote.control")
            .put("params", JSONObject().apply { params.forEach { put(it.first, it.second) } })
    )

    fun key(key: String) =
        control("Cmd" to "Click", "DataOfCmd" to key, "Option" to "false", "TypeOfRemote" to "SendRemoteKey")

    private fun emit(event: String, to: String, data: JSONObject?) = send(
        JSONObject().put("method", "ms.channel.emit").put(
            "params", JSONObject().put("event", event).put("to", to).apply { if (data != null) put("data", data) }
        )
    )

    /** Écrit dans le champ de texte ouvert sur la TV. */
    fun text(text: String) {
        emit("custom.remote.textReceived", "broadcast", null)
        val b64 = Base64.getEncoder().encodeToString(text.toByteArray())
        control("Cmd" to b64, "DataOfCmd" to "base64", "TypeOfRemote" to "SendInputString")
    }

    // --- Allumer / éteindre ---

    /**
     * Allume la TV si besoin. Renvoie true si elle était éteinte.
     * N'envoie la touche marche/arrêt que si la TV se dit en veille, pour ne jamais l'éteindre par erreur.
     */
    fun powerOn(cancelled: () -> Boolean = { false }, timeoutMs: Long = 40_000): Boolean {
        info(ip)?.let { if (isMine(it) && it.isOn) return false }
        val start = System.currentTimeMillis()
        var standbySince = 0L
        var keySent = false
        var nextScan = start + 9_000
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (cancelled()) throw CancelledException()
            if (mac.isNotEmpty()) wake(mac, ip)
            pause(900)
            val now = System.currentTimeMillis()
            val state = info(ip, 900)?.takeIf { isMine(it) }
            if (state != null) {
                if (state.isOn) return true
                if (standbySince == 0L) standbySince = now
                if (!keySent && now - standbySince > 3_500) {
                    keySent = true
                    disconnect()
                    key("KEY_POWER")
                }
            } else if (now > nextScan && id.isNotEmpty()) {
                // La box a pu donner une autre adresse à la TV.
                scan().firstOrNull { it.id == id }?.let { ip = it.ip; onChange(this) }
                nextScan = System.currentTimeMillis() + 9_000
            }
        }
        throw IOException("La TV ne s'allume pas")
    }

    private fun isMine(i: TvInfo) = id.isEmpty() || i.id.isEmpty() || i.id == id

    /** Éteint la TV. Renvoie false si elle l'était déjà. */
    fun powerOff(): Boolean {
        val i = info(ip) ?: return false
        if (!isMine(i) || !i.isOn) return false
        key("KEY_POWER")
        return true
    }

    /** Inverse l'état. Renvoie true si la TV est maintenant allumée. */
    fun toggle(cancelled: () -> Boolean = { false }): Boolean {
        if (powerOff()) return false
        powerOn(cancelled)
        return true
    }

    // --- Applis ---

    /**
     * Ouvre une appli. Renvoie true si la TV confirme qu'elle est à l'écran,
     * false si la commande est partie mais que ce modèle ne permet pas de vérifier.
     */
    fun launch(app: TvApp, justBooted: Boolean, cancelled: () -> Boolean = { false }): Boolean {
        val end = System.currentTimeMillis() + if (justBooted) 45_000 else 20_000
        if (justBooted) pause(2_500)
        var round = 0
        var knownId: String? = null
        while (System.currentTimeMillis() < end) {
            if (cancelled()) throw CancelledException()
            if (knownId == null) knownId = app.ids.firstOrNull { visible(it) != null }
            // Au démarrage, la TV peut répondre avant de connaître ses applis : on patiente un peu.
            if (knownId == null && justBooted && round < 4) { round++; pause(1_500); continue }
            if (knownId == null) {
                for (appId in app.ids) for (method in 0..2) attempt(method, appId)
                return false
            }
            if (visible(knownId) != true) attempt(round % 3, knownId)
            round++
            for (i in 0 until 5) {
                pause(700)
                if (visible(knownId) == true) {
                    if (!justBooted) return true
                    // Après un démarrage, la TV remet parfois la dernière source par-dessus.
                    pause(3_000)
                    if (visible(knownId) == true) return true
                }
            }
        }
        throw IOException("${app.label} ne s'ouvre pas")
    }

    /** Selon l'année de la TV, une seule de ces trois commandes peut fonctionner. */
    private fun attempt(method: Int, appId: String) {
        try {
            when (method) {
                0 -> http(ip, "applications/$appId", "POST", 2500)
                1 -> WebSocket(ip, TLS_PORT, true, "/api/v2", 2000, 2500).use { ws ->
                    ws.read()
                    ws.send(
                        JSONObject().put("id", appId).put("method", "ms.application.start")
                            .put("params", JSONObject().put("id", appId)).toString()
                    )
                    ws.read()
                }
                else -> emit(
                    "ed.apps.launch", "host",
                    JSONObject().put("action_type", "DEEP_LINK").put("appId", appId).put("metaTag", "")
                )
            }
        } catch (e: RefusedException) {
            throw e
        } catch (_: Exception) {
            // On passera à la méthode suivante.
        }
    }

    /** true/false : à l'écran ou non. null : appli inconnue de la TV. */
    private fun visible(appId: String): Boolean? {
        val o = http(ip, "applications/$appId", "GET", 1500) ?: return null
        return if (o.has("visible")) o.optBoolean("visible") else null
    }

    companion object {
        const val HTTP_PORT = 8001
        const val TLS_PORT = 8002
        private const val PAIRING_MS = 35_000

        private fun pause(ms: Long) = Thread.sleep(ms)

        private fun http(ip: String, route: String, method: String, timeoutMs: Int): JSONObject? {
            val c = URL("http://$ip:$HTTP_PORT/api/v2/$route").openConnection() as HttpURLConnection
            return try {
                c.requestMethod = method
                c.connectTimeout = timeoutMs
                c.readTimeout = timeoutMs
                if (c.responseCode != 200) null
                else JSONObject(c.inputStream.bufferedReader().readText().ifBlank { "{}" })
            } catch (_: Exception) {
                null
            } finally {
                c.disconnect()
            }
        }

        fun info(ip: String, timeoutMs: Int = 1500): TvInfo? {
            val root = http(ip, "", "GET", timeoutMs) ?: return null
            val d = root.optJSONObject("device") ?: return null
            return TvInfo(
                ip = ip,
                name = d.optString("name").ifEmpty { root.optString("name", "TV Samsung") }.removePrefix("[TV] "),
                model = d.optString("modelName"),
                mac = d.optString("wifiMac").takeIf { macBytes(it) != null }.orEmpty(),
                id = d.optString("id").ifEmpty { root.optString("id") },
                power = d.optString("PowerState").lowercase(),
                tokenAuth = d.optString("TokenAuthSupport") == "true",
                tooOld = Regex("^1[45]_").containsMatchIn(d.optString("model")),
            )
        }

        fun macBytes(mac: String): ByteArray? {
            val hex = mac.replace(Regex("[:\\-\\s]"), "")
            if (!Regex("[0-9a-fA-F]{12}").matches(hex) || hex.all { it == '0' }) return null
            return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        /** Envoie le « paquet magique » Wake-on-LAN qui réveille la TV. */
        fun wake(mac: String, ip: String) {
            val m = macBytes(mac) ?: return
            val data = ByteArray(102) { if (it < 6) 0xFF.toByte() else m[(it - 6) % 6] }
            val targets = linkedSetOf("255.255.255.255", ip.substringBeforeLast('.') + ".255", ip)
            DatagramSocket().use { s ->
                s.broadcast = true
                for (t in targets) for (port in intArrayOf(9, 7)) try {
                    s.send(DatagramPacket(data, data.size, InetAddress.getByName(t), port))
                } catch (_: IOException) {
                }
            }
        }

        /** Adresses du téléphone sur le Wi-Fi (ou en Ethernet), jamais sur le réseau mobile. */
        private fun localAddresses(): List<String> =
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && Regex("^(wlan|eth|swlan|ap)").containsMatchIn(it.name) }
                .flatMap { it.inetAddresses.toList() }
                .filter { it is Inet4Address && it.isSiteLocalAddress }
                .mapNotNull { it.hostAddress }

        /** Cherche les TV Samsung allumées en interrogeant les 254 adresses du réseau. */
        fun scan(): List<TvInfo> {
            val hosts = localAddresses().map { it.substringBeforeLast('.') }.distinct()
                .flatMap { net -> (1..254).map { "$net.$it" } }
            if (hosts.isEmpty()) return emptyList()
            val pool = Executors.newFixedThreadPool(64)
            try {
                return pool.invokeAll(hosts.map { host ->
                    Callable {
                        val open = try {
                            Socket().use { it.connect(InetSocketAddress(host, HTTP_PORT), 700); true }
                        } catch (_: Exception) { false }
                        if (open) info(host, 2500) else null
                    }
                }).mapNotNull { try { it.get() } catch (_: Exception) { null } }
            } finally {
                pool.shutdownNow()
            }
        }
    }
}
