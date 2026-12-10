package com.kikcreate.wizbascule

import android.app.Activity
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast

/** Ouverte par le patch NFC : bascule la lampe puis se ferme aussitôt. */
class ToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ip = intent.data?.getQueryParameter("ip")
            ?: getSharedPreferences("wiz", MODE_PRIVATE).getString("ip", null)
        if (ip.isNullOrBlank()) {
            Toast.makeText(this, "Aucune lampe configurée : ouvre WiZ Bascule.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        Thread {
            val result = try { Wiz.toggle(ip) } catch (e: Exception) { null }
            runOnUiThread {
                val msg = when (result) {
                    true -> "Lumière allumée"
                    false -> "Lumière éteinte"
                    null -> "Lampe injoignable ($ip). Es-tu sur le même Wi-Fi ?"
                }
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                if (result != null) {
                    getSystemService(Vibrator::class.java)
                        ?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
                }
                finish()
                overridePendingTransition(0, 0)
            }
        }.start()
    }
}
