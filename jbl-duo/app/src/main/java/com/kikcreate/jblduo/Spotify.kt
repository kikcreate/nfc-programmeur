package com.kikcreate.jblduo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent

fun AudioManager.press(key: Int) {
    for (a in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) dispatchMediaKeyEvent(KeyEvent(a, key))
}

object Spotify {
    private const val APP = "com.spotify.music"
    private val LINK = Regex(
        """(?:open\.spotify\.com/(?:intl-[\w-]+/)?|spotify:)(?:user[/:][^/:\s]+[/:])?(playlist|album|artist|track)[/:]([A-Za-z0-9]{22})"""
    )

    /** Adresse Spotify contenue dans un lien ou un texte partagé, ou null. */
    fun uri(text: String?): String? =
        LINK.find(text ?: "")?.let { "spotify:${it.groupValues[1]}:${it.groupValues[2]}" }

    /** Ouvre et lance la lecture. Faux si Spotify n'est pas installé. */
    fun play(ctx: Context, uri: String): Boolean {
        // « :play » n'est pas documenté par Spotify, mais lance la lecture directement.
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("$uri:play")).setPackage(APP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(i) } catch (e: ActivityNotFoundException) { return false }
        Journal.add("Spotify : $uri")
        val audio = ctx.applicationContext.getSystemService(AudioManager::class.java)
        Thread {
            for (n in 0 until 20) { Thread.sleep(500); if (audio.isMusicActive) return@Thread }
            Journal.add("Spotify ne joue pas encore : touche lecture envoyée")
            audio.press(KeyEvent.KEYCODE_MEDIA_PLAY)
        }.start()
        return true
    }
}
