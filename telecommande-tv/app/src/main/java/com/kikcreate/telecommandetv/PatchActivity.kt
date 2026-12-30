package com.kikcreate.telecommandetv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

/** Petite fenêtre ouverte par un patch : exécute l'action, puis se ferme. */
class PatchActivity : Activity() {
    private lateinit var label: TextView
    private lateinit var spinner: ProgressBar
    private var cancel = AtomicBoolean()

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
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = (280 * d).toInt()
            setPadding(pad, pad, pad, pad)
            addView(spinner)
            addView(label)
            addView(Button(this@PatchActivity).apply {
                text = "Fermer"
                setOnClickListener { finish() }
            })
        })
        run(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        run(intent)
    }

    private fun run(intent: Intent) {
        cancel.set(true)
        val mine = AtomicBoolean().also { cancel = it }
        val action = PatchAction.of(intent.data?.getQueryParameter("a"))
        val tv = Store.load(this)
        if (action == null || tv == null) {
            val msg = if (action == null) "Ce patch n'est pas reconnu." else "Choisis d'abord ta TV dans l'appli."
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        spinner.visibility = ProgressBar.VISIBLE
        label.text = action.label + "…"
        Thread {
            var ok = true
            val msg = try {
                val app = TvApp.of(action.key)
                when {
                    app != null -> {
                        val booted = tv.powerOn(mine::get)
                        say(mine, "Ouverture de ${app.label}…")
                        if (tv.launch(app, booted, mine::get)) "${app.label} est ouvert" else "Commande envoyée à la TV"
                    }
                    action.key == "off" -> if (tv.powerOff()) "TV éteinte" else "La TV est déjà éteinte"
                    action.key == "toggle" -> if (tv.toggle(mine::get)) "TV allumée" else "TV éteinte"
                    else -> if (tv.powerOn(mine::get)) "TV allumée" else "La TV est déjà allumée"
                }
            } catch (e: Exception) {
                ok = false
                explain(e)
            } finally {
                tv.disconnect()
            }
            runOnUiThread {
                if (mine.get()) return@runOnUiThread
                if (ok) {
                    Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    spinner.visibility = ProgressBar.GONE
                    label.text = msg
                }
            }
        }.start()
    }

    private fun say(mine: AtomicBoolean, text: String) = runOnUiThread { if (!mine.get()) label.text = text }

    override fun onDestroy() {
        cancel.set(true)
        super.onDestroy()
    }
}
