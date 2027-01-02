package com.kikcreate.jblduo

import org.junit.Assert.*
import org.junit.Test

/** Deux fausses enceintes qui partagent la même « antenne » Auracast. */
private class Air { var sender: Fake? = null }

private class Fake(
    val model: Model, val air: Air,
    val channels: Boolean = false, val canPowerOff: Boolean = false, val silentRole: Boolean = false
) : Pipe {
    var role = Role.ALONE
    var ch = 0
    private var reply = ByteArray(0)
    override var open = true
    override fun collect(quiet: Long, max: Long) = reply.also { reply = ByteArray(0) }
    override fun pause(ms: Long) {}
    override fun close() { open = false }

    private fun mode(on: Boolean) {
        if (!on) { if (air.sender === this) air.sender = null; role = Role.ALONE }
        else if (role == Role.ALONE) {
            role = if (air.sender == null) Role.SENDER else Role.RECEIVER
            if (role == Role.SENDER) air.sender = this
        }
    }

    override fun send(b: ByteArray) {
        val h = b.hex()
        val shown = if (silentRole) Role.ALONE else role
        reply = when {
            h == "AA 03 01 04" -> { if (canPowerOff) open = false; bytes() }
            h.startsWith("AA 15 03 00 46") && channels -> { ch = b.last().toInt(); bytes(0xAA, 0, 2, 0x15, 0) }
            h == "AA 13 02 00 46" && channels -> bytes(0xAA, 0x12, 3, 0, 0x46, ch)
            model.p4 && h.startsWith("00 DD 02 00 01 00 05 00 04 20 01 00") -> {
                mode(b.last().toInt() == 1); bytes(0, 0xDD, 2, 0, 1, 0, 2, 0, 0, 0)
            }
            model.p4 && h == "00 DD 01 00 01 00 02 00 03 2C" ->
                bytes(0, 0xDD, 1, 0, 1, 0, 7, 0, 0, 0, 3, 0x2C, 1, 0, intArrayOf(0, 2, 1)[shown.ordinal])
            !model.p4 && h.startsWith("AA 6A 01") -> {
                mode(b.last().toInt() == 2); bytes(0xAA, 0x6B, 1, b.last().toInt(), 0, 0, 0xAA, 0x16, 1, shown.ordinal)
            }
            !model.p4 && h == "AA 17 00" -> bytes(0xAA, 0x16, 1, shown.ordinal)
            else -> bytes()
        }
    }
}

class JblTest {
    private val air = Air()
    private fun pair(f4: Fake = Fake(Model.GO4, air), f5: Fake = Fake(Model.GO5, air)) =
        Triple(f4 to f5, Speaker(Model.GO4, f4), Speaker(Model.GO5, f5))

    @Test fun tramesConnues() {
        assertEquals("AA 6A 01 02", Aa.packet(0x6A, 2).hex())
        assertEquals("00 DD 02 00 01 00 05 00 04 20 01 00 01", P4.set(P4.AURACAST, 1).hex())
        val f = Aa.parse(bytes(0xAA, 0x16, 1, 2, 0, 0, 0xAA, 0x6B, 1, 2))
        assertEquals(listOf(0x16, 0x6B), f.map { it.cmd })
        assertTrue(Aa.parse(bytes(0xAA, 0x12, 9, 1)).isEmpty())
    }

    @Test fun annonces() {
        val go4 = bytes(0xE4, 0x20, 0x16, 0xB6, 0x56, 0xEB, 0x30, 0x12, 0x0B, 0x00)
        assertEquals(Advert(Model.GO4, 0x1230), Advert.ofManufacturer(go4))
        val court = ByteArray(14).also { bytes(0x68, 0x21, 1, 0, 0, 0xF0, 0x57).copyInto(it) }
        assertEquals(Advert(Model.GO5, 0x57F0), Advert.ofService(court))
        val long = ByteArray(16).also { bytes(0x68, 0x21, 1, 0x40, 0, 0, 0, 0xF0, 0x57).copyInto(it) }
        assertEquals(Advert(Model.GO5, 0x57F0), Advert.ofService(long))
        assertNull(Advert.ofManufacturer(bytes(0x07, 0x21, 0)))
        assertNull(Advert.ofService(null))
    }

    @Test fun lieDansLesDeuxSens() {
        val (f, go4, go5) = pair()
        assertEquals(Outcome.LINKED, Duo.link(go4, go5))
        assertEquals(Role.SENDER, f.first.role)
        assertEquals(Role.RECEIVER, f.second.role)
        Duo.stop(listOf(go4, go5), false)
        assertEquals(Role.ALONE, f.first.role)
        assertEquals(Outcome.LINKED, Duo.link(go5, go4))
        assertEquals(Role.SENDER, f.second.role)
    }

    @Test fun repareDeuxEmettrices() {
        val (f, go4, go5) = pair()
        f.first.role = Role.SENDER
        f.second.role = Role.SENDER
        air.sender = f.second
        assertEquals(Outcome.LINKED, Duo.link(go4, go5))
        assertEquals(Role.RECEIVER, f.second.role)
    }

    @Test fun roleJamaisConfirme() {
        val (_, go4, go5) = pair(Fake(Model.GO4, air, silentRole = true), Fake(Model.GO5, air, silentRole = true))
        assertEquals(Outcome.ASKED, Duo.link(go4, go5))
    }

    @Test fun enceinteMuette() {
        val mute = object : Pipe {
            override val open = true
            override fun send(b: ByteArray) {}
            override fun collect(quiet: Long, max: Long) = ByteArray(0)
            override fun pause(ms: Long) {}
            override fun close() {}
        }
        assertEquals(Outcome.REFUSED, Duo.link(Speaker(Model.GO4, mute), Speaker(Model.GO5, Fake(Model.GO5, air))))
    }

    @Test fun stereoSeulementSiLesDeuxAcceptent() {
        val (f, go4, go5) = pair(f4 = Fake(Model.GO4, air, channels = true))
        assertEquals(setOf(Model.GO5), Duo.sound(go4, go5, Sound.GO4_LEFT))
        assertEquals(0, f.first.ch)
        val (g, a, b) = pair(Fake(Model.GO4, air, channels = true), Fake(Model.GO5, air, channels = true))
        assertTrue(Duo.sound(a, b, Sound.GO4_LEFT).isEmpty())
        assertEquals(1 to 2, g.first.ch to g.second.ch)
        assertTrue(Duo.sound(a, b, Sound.GO5_LEFT).isEmpty())
        assertEquals(2 to 1, g.first.ch to g.second.ch)
        Duo.stop(listOf(a, b), true)
        assertEquals(0 to 0, g.first.ch to g.second.ch)
    }

    @Test fun extinctionDiteSeulementSiVraie() {
        val (_, go4, go5) = pair(f4 = Fake(Model.GO4, air, canPowerOff = true))
        assertEquals(setOf(Model.GO4), Duo.stop(listOf(go4, go5), false))
    }

    @Test fun liensSpotify() {
        val id = "37i9dQZF1DWWMOmoXKqHTD"
        val uri = "spotify:playlist:$id"
        for (t in listOf(uri, "https://open.spotify.com/playlist/$id?si=abc", "Écoute ça https://open.spotify.com/intl-fr/playlist/$id",
            "spotify:user:spotify:playlist:$id")) assertEquals(uri, Spotify.uri(t))
        assertEquals("spotify:album:$id", Spotify.uri("https://open.spotify.com/album/$id"))
        for (t in listOf(null, "", "https://example.com/playlist/$id", "https://open.spotify.com/playlist/court")) assertNull(Spotify.uri(t))
    }

    @Test fun bascule() {
        assertFalse(Duo.shouldStop(Memory.OFF, Role.SENDER, Role.RECEIVER))
        assertTrue(Duo.shouldStop(Memory.ON, Role.SENDER, Role.RECEIVER))
        assertFalse(Duo.shouldStop(Memory.ON, Role.ALONE, Role.ALONE))
        assertTrue(Duo.shouldStop(Memory.ASKED, Role.ALONE, Role.ALONE))
    }
}
