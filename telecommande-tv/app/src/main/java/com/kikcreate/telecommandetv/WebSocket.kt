package com.kikcreate.telecommandetv

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Client WebSocket minimal (RFC 6455), pour ne dépendre d'aucune bibliothèque. */
class WebSocket(ip: String, port: Int, tls: Boolean, path: String, connectMs: Int, readMs: Int) : Closeable {
    private val socket: Socket
    private val input: DataInputStream
    @Volatile var closed = false
        private set

    init {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(ip, port), connectMs)
            plain.soTimeout = readMs
            plain.tcpNoDelay = true
            socket = if (tls) localTls.socketFactory.createSocket(plain, ip, port, true) else plain
            input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { random.nextBytes(it) })
            val request = "GET $path HTTP/1.1\r\nHost: $ip:$port\r\nUpgrade: websocket\r\n" +
                "Connection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
            socket.getOutputStream().apply { write(request.toByteArray()); flush() }
            val first = readLine()
            if (!first.contains(" 101")) throw IOException("Réponse inattendue de la TV : $first")
            while (readLine().isNotEmpty()) { /* en-têtes ignorés */ }
        } catch (e: Exception) {
            plain.close()
            throw e
        }
    }

    fun setReadTimeout(ms: Int) { socket.soTimeout = ms }

    private fun readLine(): String {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) throw EOFException()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    fun send(text: String) = frame(1, text.toByteArray())

    @Synchronized
    private fun frame(opcode: Int, data: ByteArray) {
        if (closed) throw IOException("Connexion fermée")
        val out = ByteArrayOutputStream()
        out.write(0x80 or opcode)
        when {
            data.size < 126 -> out.write(0x80 or data.size)
            data.size < 65536 -> { out.write(0x80 or 126); out.write(data.size shr 8); out.write(data.size and 255) }
            else -> throw IOException("Message trop long")
        }
        val mask = ByteArray(4).also { random.nextBytes(it) }
        out.write(mask)
        for (i in data.indices) out.write(data[i].toInt() xor mask[i % 4].toInt())
        socket.getOutputStream().apply { write(out.toByteArray()); flush() }
    }

    /** Attend le prochain message. Répond aux pings au passage. */
    fun read(): String {
        val message = ByteArrayOutputStream()
        while (true) {
            val b0 = input.readUnsignedByte()
            val b1 = input.readUnsignedByte()
            var len = (b1 and 127).toLong()
            if (len == 126L) len = input.readUnsignedShort().toLong()
            else if (len == 127L) len = input.readLong()
            if (len < 0 || len > 8_000_000) throw IOException("Message trop long")
            val mask = if (b1 and 128 != 0) ByteArray(4).also { input.readFully(it) } else null
            val data = ByteArray(len.toInt()).also { input.readFully(it) }
            if (mask != null) for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (b0 and 15) {
                0, 1, 2 -> {
                    message.write(data)
                    if (b0 and 128 != 0) return String(message.toByteArray())
                }
                8 -> { close(); throw EOFException("Connexion fermée par la TV") }
                9 -> frame(10, data)
            }
        }
    }

    override fun close() {
        closed = true
        try { socket.close() } catch (_: IOException) { }
    }

    companion object {
        private val random = SecureRandom()

        /**
         * Les TV Samsung présentent un certificat auto-signé, impossible à vérifier.
         * Ce contexte ne sert que pour parler à la TV, sur le réseau local.
         */
        private val localTls: SSLContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            }), random)
        }
    }
}
