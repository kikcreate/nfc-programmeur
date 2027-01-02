package com.kikcreate.jblduo

/*
 * Protocole Bluetooth LE des enceintes JBL portables, sans aucune dépendance Android.
 * Non officiel : reconstitué par des projets open source (aura-voice, essayé sur une Go 4 et une Go 5,
 * JBLControl, openjbl, SoundCtrl, partybox-wake).
 *   Go 4 : trames AA | commande | longueur | données
 *   Go 5 : trames 00 DD | commande u16 | nb paquets | index | longueur u16 | données (petit-boutiste)
 */

enum class Model(val label: String, val ids: Set<Int>, val p4: Boolean) {
    GO4("Go 4", setOf(0x20E4, 0x210A), false),
    GO5("Go 5", setOf(0x2168), true);

    companion object {
        fun of(id: Int) = entries.firstOrNull { id in it.ids }
    }
}

enum class Role { ALONE, SENDER, RECEIVER }

fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
fun ByteArray.hex() = joinToString(" ") { "%02X".format(it) }
private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)

/** Annonce d'une enceinte : son modèle et une empreinte qui reste la même quand son adresse change. */
data class Advert(val model: Model, val tag: Int?) {
    companion object {
        /** Données constructeur 0x0057 (Go 4). */
        fun ofManufacturer(d: ByteArray?): Advert? {
            if (d == null || d.size < 2) return null
            val m = Model.of(d.u16(0)) ?: return null
            return Advert(m, if (d.size >= 8) d.u16(6).takeIf { it != 0 } else null)
        }

        /** Données de service FDDF (Go 5). */
        fun ofService(d: ByteArray?): Advert? {
            if (d == null || d.size < 4) return null
            val m = Model.of(d.u16(0)) ?: return null
            val at = if (d.u8(3) and 0x40 != 0) 7 else 5
            return Advert(m, if (d.size >= at + 2) d.u16(at).takeIf { it != 0 } else null)
        }
    }
}

object Aa {
    class Frame(val cmd: Int, val data: ByteArray)

    fun packet(cmd: Int, vararg data: Int) = bytes(0xAA, cmd, data.size, *data)

    fun parse(b: ByteArray): List<Frame> {
        val out = ArrayList<Frame>()
        var i = 0
        while (i + 2 < b.size) {
            if (b.u8(i) != 0xAA) { i++; continue }
            val cmd = b.u8(i + 1)
            val long = cmd == 0x92 || cmd == 0x94 || cmd in 0x96..0x99
            if (long && i + 3 >= b.size) break
            val len = if (long) (b.u8(i + 2) shl 8) or b.u8(i + 3) else b.u8(i + 2)
            val start = i + if (long) 4 else 3
            if (start + len > b.size) { i++; continue }
            out += Frame(cmd, b.copyOfRange(start, start + len))
            i = start + len
        }
        return out
    }
}

object P4 {
    const val GET = 1
    const val SET = 2
    const val AURACAST = 0x2004
    const val ROLE = 0x2C03

    class Frame(val cmd: Int, val data: ByteArray)

    private fun packet(cmd: Int, d: ByteArray) =
        bytes(0x00, 0xDD, cmd and 0xFF, cmd shr 8, 1, 0, d.size and 0xFF, d.size shr 8) + d

    fun get(vararg features: Int) =
        packet(GET, features.fold(ByteArray(0)) { a, f -> a + bytes(f and 0xFF, f shr 8) })
    fun set(feature: Int, value: Int) = packet(SET, bytes(feature and 0xFF, feature shr 8, 1, 0, value))

    fun parse(b: ByteArray): List<Frame> {
        val out = ArrayList<Frame>()
        var i = 0
        while (i + 8 <= b.size) {
            val len = b.u16(i + 6)
            if (b.u8(i) > 1 || b.u8(i + 1) != 0xDD || i + 8 + len > b.size) { i++; continue }
            out += Frame(b.u16(i + 2), b.copyOfRange(i + 8, i + 8 + len))
            i += 8 + len
        }
        return out
    }

    /** Valeur d'un réglage dans une réponse GET : état u16, puis réglage u16 | longueur u16 | valeur. */
    fun value(d: ByteArray, feature: Int): ByteArray? {
        var i = 2
        while (i + 4 <= d.size) {
            val len = d.u16(i + 2)
            if (i + 4 + len > d.size) return null
            if (d.u16(i) == feature) return d.copyOfRange(i + 4, i + 4 + len)
            i += 4 + len
        }
        return null
    }
}

/** Liaison avec une enceinte. */
interface Pipe {
    val open: Boolean
    fun send(b: ByteArray)
    /** Attend une réponse au plus [max] ms, puis s'arrête après [quiet] ms de silence. */
    fun collect(quiet: Long, max: Long): ByteArray
    fun pause(ms: Long)
    fun close()
}

class Speaker(val model: Model, private val pipe: Pipe) {
    fun pause(ms: Long) = pipe.pause(ms)
    fun close() = pipe.close()

    private fun ask(b: ByteArray, quiet: Long = 400): ByteArray {
        pipe.collect(0, 0) // Oublie les notifications arrivées entre-temps.
        pipe.send(b)
        return pipe.collect(quiet, 1500)
    }

    /** Null quand l'enceinte ne répond pas. */
    fun role(): Role? {
        if (model.p4) {
            val v = P4.parse(ask(P4.get(P4.ROLE))).filter { it.cmd == P4.GET }
                .firstNotNullOfOrNull { P4.value(it.data, P4.ROLE) } ?: return null
            return when (v.firstOrNull()?.toInt()) {
                null -> null
                1 -> Role.RECEIVER
                2 -> Role.SENDER
                else -> Role.ALONE
            }
        }
        return when (Aa.parse(ask(Aa.packet(0x17))).lastOrNull { it.cmd == 0x16 }?.data?.firstOrNull()?.toInt()) {
            0 -> Role.ALONE
            1 -> Role.SENDER
            2 -> Role.RECEIVER
            else -> null
        }
    }

    /** Active ou coupe l'Auracast. Vrai si l'enceinte a accepté la demande. */
    fun auracast(on: Boolean): Boolean {
        repeat(2) {
            if (model.p4) {
                val ack = P4.parse(ask(P4.set(P4.AURACAST, if (on) 1 else 0))).firstOrNull { it.cmd == P4.SET }
                if (ack != null) return ack.data.size >= 2 && ack.data.u16(0) == 0
            } else {
                val r = Aa.parse(ask(Aa.packet(0x6A, if (on) 2 else 0), 450))
                if (r.any { it.cmd == 0x6B || it.cmd == 0x16 }) return true
                if (r.any { it.cmd == 0xEE }) return false
            }
            pause(300)
        }
        return false
    }

    /** 0 = les deux canaux, 1 = gauche, 2 = droite. Vrai seulement si l'enceinte confirme à la relecture. */
    fun channel(ch: Int): Boolean {
        ask(Aa.packet(0x15, 0, 0x46, ch))
        return Aa.parse(ask(Aa.packet(0x13, 0, 0x46))).any {
            it.cmd == 0x12 && it.data.contentEquals(bytes(0, 0x46, ch))
        }
    }

    /**
     * Lecture seule des réglages voisins de l'Auracast et du rôle, pour le diagnostic :
     * la commande de canal de la Go 5 n'est documentée nulle part.
     */
    fun probe() {
        if (!model.p4) return
        for (first in listOf(0x2000, 0x2010, 0x2C00, 0x2C10)) ask(P4.get(*IntArray(16) { first + it }))
    }

    /** Commandes de veille connues sur les PartyBox, jamais confirmées sur les Go. */
    fun wake() { ask(Aa.packet(0x03, 5)) }

    /** Vrai si l'enceinte a vraiment coupé la liaison, donc s'est éteinte. */
    fun powerOff(): Boolean {
        ask(Aa.packet(0x03, 4))
        repeat(16) {
            if (!pipe.open) return true
            pause(250)
        }
        return !pipe.open
    }
}

enum class Sound(val label: String, val go4: Int, val go5: Int) {
    GO4_LEFT("Stéréo : Go 4 à gauche, Go 5 à droite", 1, 2),
    GO5_LEFT("Stéréo : Go 5 à gauche, Go 4 à droite", 2, 1),
    SAME("Le même son sur les deux", 0, 0)
}

enum class Outcome { LINKED, ASKED, REFUSED }

/** Dernier état demandé par l'appli. */
enum class Memory { OFF, ON, ASKED }

object Duo {
    private fun linked(a: Role?, b: Role?) =
        (a == Role.SENDER && b == Role.RECEIVER) || (a == Role.RECEIVER && b == Role.SENDER)

    /** Vrai s'il faut éteindre, faux s'il faut allumer et lier. */
    fun shouldStop(memory: Memory, a: Role?, b: Role?) = when (memory) {
        Memory.OFF -> false
        Memory.ON -> linked(a, b)
        // Les enceintes avaient accepté sans confirmer leur rôle : on se fie à la mémoire.
        Memory.ASKED -> true
    }

    /** [sender] reçoit la musique du téléphone et la retransmet à [receiver]. */
    fun link(sender: Speaker, receiver: Speaker): Outcome {
        var accepted = false
        repeat(2) { attempt ->
            val s = sender.role()
            val r = receiver.role()
            if (linked(s, r)) return Outcome.LINKED
            if (attempt > 0) { sender.wake(); receiver.wake() }
            // Repartir de zéro évite deux émettrices en même temps.
            if (attempt > 0 || r != Role.ALONE) { receiver.auracast(false); receiver.pause(600) }
            if (attempt > 0 || s != Role.ALONE) { sender.auracast(false); sender.pause(600) }
            val okS = sender.auracast(true)
            sender.pause(600)
            val okR = okS && receiver.auracast(true)
            accepted = okS && okR
            if (accepted) repeat(8) {
                if (linked(sender.role(), receiver.role())) return Outcome.LINKED
                sender.pause(700)
            }
        }
        return if (accepted) Outcome.ASKED else Outcome.REFUSED
    }

    /** Répartit les canaux. Rend les enceintes qui refusent ; au moindre refus, tout revient en normal. */
    fun sound(go4: Speaker, go5: Speaker, s: Sound): Set<Model> {
        val refused = HashSet<Model>()
        if (!go4.channel(s.go4)) refused += Model.GO4
        if (!go5.channel(s.go5)) refused += Model.GO5
        if (s == Sound.SAME) return emptySet()
        if (refused.isNotEmpty()) { go4.channel(0); go5.channel(0) }
        return refused
    }

    /** Sépare puis tente d'éteindre. Rend les enceintes qui se sont vraiment éteintes. */
    fun stop(speakers: List<Speaker>, stereo: Boolean): Set<Model> {
        for (s in speakers.sortedByDescending { it.role() == Role.RECEIVER }) {
            s.auracast(false)
            if (stereo) s.channel(0)
            s.pause(600)
        }
        return speakers.filter { it.powerOff() }.map { it.model }.toSet()
    }
}
