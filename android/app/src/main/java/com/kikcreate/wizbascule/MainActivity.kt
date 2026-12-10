package com.kikcreate.wizbascule

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("wiz", MODE_PRIVATE) }
    private var nfc: NfcAdapter? = null
    private var writing = false

    private lateinit var status: TextView
    private lateinit var ipField: EditText
    private lateinit var lamps: LinearLayout
    private lateinit var writeBtn: Button

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nfc = NfcAdapter.getDefaultAdapter(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(32))
        }
        fun label(text: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
            this.text = text
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(14), 0, dp(4))
        }

        root.addView(label("Un patch NFC pour allumer et éteindre ta lampe WiZ.", 17f))
        status = label("", 16f, true).apply { setTextColor(Color.rgb(10, 92, 255)) }
        root.addView(status)

        root.addView(label("1. Choisis ta lampe", 18f, true))
        root.addView(label("Dans l'appli WiZ, active d'abord Paramètres → Paramètres de sécurité → « Autoriser la communication locale ». Ton téléphone doit être sur le même Wi-Fi que la lampe."))
        root.addView(Button(this).apply {
            text = "Rechercher mes lampes"
            setOnClickListener { discover() }
        })
        lamps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(lamps)
        root.addView(label("Adresse IP de la lampe"))
        ipField = EditText(this).apply {
            hint = "192.168.1.42"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString("ip", ""))
        }
        root.addView(ipField)

        root.addView(label("2. Teste", 18f, true))
        root.addView(Button(this).apply {
            text = "Basculer la lampe maintenant"
            setOnClickListener { test() }
        })

        root.addView(label("3. Programme le patch", 18f, true))
        root.addView(label("Après ça, toucher le patch avec ton téléphone déverrouillé allume ou éteint la lampe, même si l'appli est fermée."))
        writeBtn = Button(this).apply {
            text = "Écrire sur un patch"
            setOnClickListener { if (writing) stopWriting("Annulé.") else startWriting() }
        }
        root.addView(writeBtn)

        setContentView(ScrollView(this).apply { addView(root) })

        status.text = when {
            nfc == null -> "Ce téléphone n'a pas de NFC."
            nfc?.isEnabled == false -> "Active le NFC dans les réglages du téléphone."
            prefs.getString("ip", "").isNullOrBlank() -> "Commence par rechercher ta lampe."
            else -> "Prêt."
        }
    }

    private fun currentIp(): String? {
        val ip = ipField.text.toString().trim()
        if (!Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(ip)) {
            status.text = "Adresse IP invalide."
            return null
        }
        prefs.edit().putString("ip", ip).apply()
        return ip
    }

    private fun discover() {
        status.text = "Recherche des lampes sur le Wi-Fi…"
        lamps.removeAllViews()
        Thread {
            val found = try { Wiz.discover() } catch (e: Exception) { emptyList() }
            runOnUiThread {
                if (found.isEmpty()) {
                    status.text = "Aucune lampe trouvée. Vérifie la communication locale dans WiZ et ton Wi-Fi."
                    return@runOnUiThread
                }
                status.text = "${found.size} lampe(s) trouvée(s). Touche la tienne."
                for (l in found) {
                    lamps.addView(Button(this).apply {
                        text = "${l.ip}  ·  ${if (l.on) "allumée" else "éteinte"}  ·  ${l.mac}"
                        isAllCaps = false
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setOnClickListener {
                            ipField.setText(l.ip)
                            prefs.edit().putString("ip", l.ip).apply()
                            status.text = "Lampe ${l.ip} choisie. Teste-la, elle va clignoter."
                            Thread {
                                // Petit clignotement pour reconnaître la lampe.
                                Wiz.set(l.ip, !l.on); Thread.sleep(700); Wiz.set(l.ip, l.on)
                            }.start()
                        }
                    })
                }
            }
        }.start()
    }

    private fun test() {
        val ip = currentIp() ?: return
        status.text = "Envoi à $ip…"
        Thread {
            val r = try { Wiz.toggle(ip) } catch (e: Exception) { null }
            runOnUiThread {
                status.text = when (r) {
                    true -> "Allumée. Ça marche !"
                    false -> "Éteinte. Ça marche !"
                    null -> "La lampe ne répond pas. Vérifie l'IP, le Wi-Fi et la communication locale dans WiZ."
                }
            }
        }.start()
    }

    private fun startWriting() {
        val adapter = nfc ?: return run { status.text = "Ce téléphone n'a pas de NFC." }
        if (!adapter.isEnabled) { status.text = "Active le NFC dans les réglages du téléphone."; return }
        val ip = currentIp() ?: return
        writing = true
        writeBtn.text = "Annuler"
        status.text = "Approche un patch du dos du téléphone…"
        val msg = NdefMessage(
            NdefRecord.createUri(Wiz.tagUri(ip)),
            NdefRecord.createApplicationRecord(packageName)
        )
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
            NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
        adapter.enableReaderMode(this, { tag -> onTag(tag, msg) }, flags, null)
    }

    private fun onTag(tag: Tag, msg: NdefMessage) {
        val result = try {
            val ndef = Ndef.get(tag)
            if (ndef != null) {
                ndef.connect()
                when {
                    !ndef.isWritable -> "Ce patch est verrouillé, impossible d'écrire."
                    ndef.maxSize < msg.byteArrayLength -> "Patch trop petit (${ndef.maxSize} octets)."
                    else -> { ndef.writeNdefMessage(msg); null }
                }.also { ndef.close() }
            } else {
                val f = NdefFormatable.get(tag) ?: return fail("Ce patch n'est pas compatible NDEF.")
                f.connect(); f.format(msg); f.close(); null
            }
        } catch (e: Exception) {
            "Contact perdu, réessaie sans bouger le téléphone."
        }
        if (result != null) return fail(result)
        runOnUiThread { stopWriting("Patch programmé ! Touche-le pour basculer la lampe.") }
    }

    private fun fail(msg: String) {
        runOnUiThread { status.text = msg + " Approche un autre patch ou annule." }
    }

    private fun stopWriting(msg: String) {
        writing = false
        writeBtn.text = "Écrire sur un patch"
        status.text = msg
        nfc?.disableReaderMode(this)
    }

    override fun onPause() {
        super.onPause()
        if (writing) stopWriting("Écriture interrompue.")
    }
}
