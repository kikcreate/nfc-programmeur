package com.kikcreate.jblduo

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast

/** Petite fenêtre ouverte par la puce : allume et lie, ou arrête, puis se ferme. */
class PatchActivity : Activity() {
    private lateinit var label: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var bluetooth: Button
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    private var waitsForAudio = false
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setFinishOnTouchOutside(false)
        val d = resources.displayMetrics.density
        val pad = (24 * d).toInt()
        spinner = ProgressBar(this)
        label = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, pad / 2)
        }
        bluetooth = Button(this).apply {
            text = "Ouvrir le Bluetooth"
            visibility = View.GONE
            setOnClickListener { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = (300 * d).toInt()
            setPadding(pad, pad, pad, pad)
            addView(spinner)
            addView(label)
            addView(bluetooth)
            addView(Button(this@PatchActivity).apply {
                text = "Fermer"
                setOnClickListener { finish() }
            })
        })
        run(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        run(intent)
    }

    private fun run(intent: Intent) {
        // Un téléphone resté posé sur la puce ne doit pas tout arrêter aussitôt.
        if (worker?.isAlive == true) return
        if (SystemClock.elapsedRealtime() - lastEnd < 5000 && !intent.hasExtra(WANT)) {
            if (label.text.isEmpty()) finish()
            return
        }
        if (!allowed() || !Store(this).ready) {
            Toast.makeText(this, "Choisis d'abord tes enceintes dans l'appli.", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        main.removeCallbacksAndMessages(null)
        waitsForAudio = false
        spinner.visibility = View.VISIBLE
        bluetooth.visibility = View.GONE
        val want = Want.valueOf(intent.getStringExtra(WANT) ?: Want.TOGGLE.name)
        worker = Thread {
            try {
                val r = Control(applicationContext) { s -> main.post { label.text = s } }.run(want)
                main.post {
                    done(r.text, r.needsAudio, !r.needsAudio)
                    if (want == Want.TOGGLE && r.started) {
                        if (r.needsAudio) { waitsForAudio = true; checkAudio() } else play()
                    }
                }
            } catch (e: InterruptedException) { // Fenêtre fermée : rien à afficher.
            } catch (e: Exception) {
                Journal.add("échec : $e")
                main.post { done(e.message ?: "Quelque chose a échoué.", false, false) }
            }
        }.also { it.start() }
    }

    private fun done(text: String, audio: Boolean, close: Boolean) {
        lastEnd = SystemClock.elapsedRealtime()
        spinner.visibility = View.GONE
        bluetooth.visibility = if (audio) View.VISIBLE else View.GONE
        label.text = text
        if (close) main.postDelayed({ finish() }, if (text.length > 60) 7000 else 3000)
    }

    /** Lance la playlist choisie. */
    private fun play() {
        val uri = Store(this).playlist ?: return
        if (Spotify.play(this, uri)) finish()
        else { main.removeCallbacksAndMessages(null); label.text = "Enceintes liées, mais Spotify n'est pas installé." }
    }

    /** Dès que le téléphone est connecté à une enceinte, la musique part. */
    private fun checkAudio() {
        if (!waitsForAudio || !resumed) return
        if (Control(applicationContext) {}.outputs().isEmpty()) { main.postDelayed({ checkAudio() }, 1000); return }
        waitsForAudio = false
        bluetooth.visibility = View.GONE
        label.text = "C'est parti !"
        main.postDelayed({ finish() }, 3000)
        play()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        checkAudio()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        worker?.interrupt()
        super.onDestroy()
    }

    companion object {
        const val WANT = "want"
        private var lastEnd = -60_000L
    }
}
