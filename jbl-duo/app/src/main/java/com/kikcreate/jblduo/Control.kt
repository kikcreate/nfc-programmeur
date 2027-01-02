package com.kikcreate.jblduo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.view.KeyEvent
import java.io.IOException

enum class Want { TOGGLE, ON, OFF }

/** [needsAudio] : les enceintes sont liées mais le téléphone n'est connecté à aucune. */
class Result(val text: String, val needsAudio: Boolean = false, val started: Boolean = false)

class Store(ctx: Context) {
    private val p = ctx.getSharedPreferences("jbl", Context.MODE_PRIVATE)
    fun tag(m: Model): Int? = p.getInt("tag_${m.name}", 0).takeIf { it != 0 }
    val ready get() = p.getBoolean("ready", false)
    var memory: Memory
        get() = Memory.valueOf(p.getString("memory", null) ?: Memory.OFF.name)
        set(v) = p.edit().putString("memory", v.name).apply()

    /** Vrai quand les canaux gauche et droite sont répartis sur les enceintes. */
    var stereo: Boolean
        get() = p.getBoolean("stereo", false)
        set(v) = p.edit().putBoolean("stereo", v).apply()

    /** Réglage choisi dans l'appli. */
    var sound: Sound
        get() = Sound.valueOf(p.getString("sound", null) ?: Sound.GO4_LEFT.name)
        set(v) = p.edit().putString("sound", v.name).remove("refused").apply()

    /** Enceintes qui ont refusé la stéréo ; null tant que le réglage n'a pas été essayé. */
    var refused: String?
        get() = p.getString("refused", null)
        set(v) = p.edit().putString("refused", v).apply()

    var playlist: String?
        get() = p.getString("playlist", null)
        set(v) = p.edit().putString("playlist", v).apply()

    fun choose(found: Collection<Found>) {
        val e = p.edit().remove("memory").remove("stereo").remove("refused").putBoolean("ready", true)
        for (f in found) e.putInt("tag_${f.advert.model.name}", f.advert.tag ?: 0)
        e.apply()
    }
}

fun permissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)

fun Context.allowed() = permissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

class Control(private val ctx: Context, private val say: (String) -> Unit) {
    private val store = Store(ctx)
    private val audio = ctx.getSystemService(AudioManager::class.java)

    fun outputs() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }.map { it.productName.toString() }

    private fun names(m: Collection<Model>) = m.joinToString(" et la ", "la ") { it.label }

    /** Bloquant. L'interruption du fil annule tout. */
    fun run(want: Want): Result {
        val scan = Scanner(ctx) { ad -> store.tag(ad.model).let { it == null || it == ad.tag } }
        val speakers = ArrayList<Speaker>()
        try {
            say("Je cherche tes enceintes…")
            scan.start()
            val began = System.currentTimeMillis()
            fun elapsed() = System.currentTimeMillis() - began
            while (scan.results().size < 2 && elapsed() < 5000) Thread.sleep(100)
            if (want == Want.OFF) {
                val seen = scan.results()
                scan.stop()
                if (seen.isEmpty()) {
                    store.memory = Memory.OFF
                    return Result("Tes enceintes sont déjà éteintes.")
                }
                seen.values.forEach { speakers += GattPipe.open(ctx, it) }
                return stop(speakers)
            }
            var waited = false
            while (scan.results().size < 2) {
                waited = true
                val missing = Model.entries - scan.results().keys
                if (elapsed() > 90_000) throw IOException("Je ne vois pas ${names(missing)}. Allume-la et rapproche-toi, puis retouche la puce.")
                say("Appuie sur le bouton d'allumage de ${names(missing)}.\nJe les lie dès qu'elles sont allumées.")
                Thread.sleep(300)
            }
            if (waited) Thread.sleep(1500) // Une enceinte qui démarre met un instant à répondre.
            val seen = scan.results()
            scan.stop()
            say("Connexion aux enceintes…")
            val go4 = GattPipe.open(ctx, seen.getValue(Model.GO4)).also { speakers += it }
            val go5 = GattPipe.open(ctx, seen.getValue(Model.GO5)).also { speakers += it }
            // Si on vient de les allumer, c'est forcément pour écouter.
            if (want == Want.TOGGLE && !waited && Duo.shouldStop(store.memory, go4.role(), go5.role())) return stop(speakers)
            return start(go4, go5)
        } finally {
            scan.stop()
            speakers.forEach { it.close() }
        }
    }

    private fun start(go4: Speaker, go5: Speaker): Result {
        say("J'attends que le son du téléphone arrive sur une enceinte…")
        for (i in 0 until 30) { if (outputs().isNotEmpty()) break; Thread.sleep(200) }
        // L'émettrice est celle qui reçoit la musique ; par défaut la Go 4, qui émet de façon plus fiable.
        val onGo5 = outputs().any { it.contains("go 5", true) || it.contains("go5", true) }
        say("Je lie la Go 4 et la Go 5…")
        val outcome = if (onGo5) Duo.link(go5, go4) else Duo.link(go4, go5)
        Journal.add("liaison : $outcome, son sur ${outputs()}")
        if (outcome == Outcome.REFUSED)
            throw IOException("Les enceintes ont refusé de se lier. Mets-les à jour dans l'appli JBL Portable, ferme-la, puis réessaie.")
        store.memory = if (outcome == Outcome.LINKED) Memory.ON else Memory.ASKED
        val sound = store.sound
        if (sound == Sound.SAME) {
            if (store.stereo) { say("Je remets le même son sur les deux…"); Duo.sound(go4, go5, sound); store.stereo = false }
        } else if (store.refused.isNullOrEmpty()) {
            say("Je règle la stéréo…")
            val no = Duo.sound(go4, go5, sound)
            store.stereo = no.isEmpty()
            store.refused = if (no.isEmpty()) "" else names(no)
            Journal.add("$sound : refus de $no")
            if (Model.GO5 in no) go5.probe()
        }
        val text = when {
            outcome == Outcome.ASKED -> "Liaison demandée. Lance ta musique pour vérifier."
            store.stereo -> "C'est parti ! ${sound.label}."
            sound != Sound.SAME -> "C'est parti ! Les deux jouent le même son : la stéréo est refusée par ${store.refused}."
            else -> "C'est parti ! Les deux enceintes jouent ensemble."
        }
        if (outputs().isEmpty())
            return Result("$text\nIl reste à connecter le téléphone à la Go 4 dans le Bluetooth.", true, true)
        return Result(text, started = true)
    }

    private fun stop(speakers: List<Speaker>): Result {
        say("J'arrête les enceintes…")
        if (audio.isMusicActive) audio.press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        val off = Duo.stop(speakers, store.stereo)
        store.memory = Memory.OFF
        store.stereo = false
        Journal.add("éteintes : $off")
        val still = speakers.map { it.model } - off
        return Result(
            if (still.isEmpty()) "Enceintes éteintes."
            else "Musique en pause, enceintes séparées.\nPour éteindre ${names(still)} tout de suite, utilise son bouton. Sinon, sans musique, l'enceinte finit par s'éteindre seule."
        )
    }
}
