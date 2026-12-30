package com.kikcreate.telecommandetv

import android.content.Context

/** La TV choisie, gardée sur le téléphone. */
object Store {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("tv", Context.MODE_PRIVATE)

    fun load(c: Context): SamsungTv? {
        val p = prefs(c)
        val ip = p.getString("ip", "").orEmpty()
        if (ip.isEmpty()) return null
        return SamsungTv(
            ip, p.getString("mac", "").orEmpty(), p.getString("id", "").orEmpty(),
            p.getString("token", "").orEmpty()
        ) { save(c, it) }
    }

    fun save(c: Context, tv: SamsungTv) = prefs(c).edit()
        .putString("ip", tv.ip).putString("mac", tv.mac).putString("id", tv.id).putString("token", tv.token)
        .apply()

    fun name(c: Context) = prefs(c).getString("name", "").orEmpty()
    fun setName(c: Context, name: String) = prefs(c).edit().putString("name", name).apply()
}

/** Ce qu'un patch peut déclencher. Le patch ne contient que l'action, jamais l'adresse ni le code de la TV. */
class PatchAction(val key: String, val label: String) {
    val uri get() = "tvsamsung://go?a=$key"

    companion object {
        val all = listOf(
            PatchAction("on", "Allumer la TV"),
            PatchAction("toggle", "Allumer ou éteindre la TV"),
            PatchAction("off", "Éteindre la TV"),
        ) + TvApp.values().map { PatchAction(it.key, "Allumer et ouvrir ${it.label}") }

        fun of(key: String?) = all.firstOrNull { it.key == key }
    }
}

/** Phrase à afficher quand une commande échoue. */
fun explain(e: Exception): String = when (e) {
    is RefusedException -> "La TV n'a pas autorisé le téléphone. Réessaie et choisis « Autoriser » sur l'écran de la TV."
    is CancelledException -> "Annulé."
    else -> if (e.message?.endsWith("ne s'allume pas") == true || e.message?.endsWith("ne s'ouvre pas") == true) e.message + "."
    else "TV injoignable. Vérifie qu'elle est allumée et sur le même Wi-Fi que le téléphone."
}
