package com.kikcreate.jblduo

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private var nfc: NfcAdapter? = null
    private var writing = false
    private var searching = false
    private lateinit var status: TextView
    private lateinit var writeBtn: Button
    private lateinit var scroll: ScrollView
    private lateinit var playlist: EditText

    private fun say(text: String) {
        status.text = text
        scroll.smoothScrollTo(0, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nfc = NfcAdapter.getDefaultAdapter(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(32))
        }
        fun label(text: String, size: Float = 15f, bold: Boolean = false) = TextView(this).apply {
            this.text = text
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(4))
            root.addView(this)
        }
        fun button(text: String, click: () -> Unit) = Button(this).apply {
            this.text = text
            isAllCaps = false
            setOnClickListener { click() }
            root.addView(this)
        }

        label("Une puce NFC pour ta Go 4 et ta Go 5.", 17f)
        status = label("", 16f, true).apply { setTextColor(Color.rgb(200, 50, 10)) }

        label("1. Trouve tes enceintes", 18f, true)
        label("Connecte d'abord ton téléphone à la Go 4 dans le Bluetooth. Allume les deux enceintes, pose-les près de toi et ferme l'appli JBL Portable.")
        button("Rechercher mes enceintes") { search() }

        label("2. Teste", 18f, true)
        button("Lier les deux enceintes") { launch(Want.ON) }
        button("Arrêter") { launch(Want.OFF) }

        label("3. Règle le son", 18f, true)
        label("Ton choix s'applique tout de suite. La Go 4 et la Go 5 sont deux modèles différents : si l'une refuse la stéréo, l'appli te le dit et remet le même son partout.")
        root.addView(RadioGroup(this).apply {
            for (s in Sound.entries) addView(RadioButton(this@MainActivity).apply {
                text = s.label
                textSize = 15f
                id = s.ordinal + 1
                setPadding(dp(6), dp(10), 0, dp(10))
                setOnClickListener {
                    Store(this@MainActivity).sound = s
                    if (Store(this@MainActivity).ready) launch(Want.ON)
                }
            })
            check(Store(this@MainActivity).sound.ordinal + 1)
        })

        label("4. Choisis ta playlist Spotify", 18f, true)
        label("Dans Spotify, ouvre la playlist, puis Partager → Plus → JBL Duo. Tu peux aussi coller son lien ici. Vide le champ pour ne rien lancer.")
        playlist = EditText(this).apply {
            hint = "https://open.spotify.com/playlist/…"
            textSize = 15f
            setSingleLine()
            setText(Store(this@MainActivity).playlist ?: "")
            root.addView(this)
        }
        button("Enregistrer la playlist") { savePlaylist(playlist.text.toString()) }
        button("Écouter la playlist") {
            val uri = Store(this).playlist
            if (uri == null) say("Enregistre d'abord une playlist.")
            else if (!Spotify.play(this, uri)) say("Spotify n'est pas installé.")
        }

        label("5. Programme la puce", 18f, true)
        label("Ensuite, touche la puce avec le téléphone déverrouillé : une fois pour lier les enceintes et lancer la playlist, une fois pour tout arrêter. Une puce déjà programmée reste valable.")
        writeBtn = button("Écrire sur une puce") { if (writing) stopWriting("Annulé.") else startWriting() }

        label("Un souci ?", 18f, true)
        label("Refais le test, puis copie le diagnostic et envoie-le à Claude.")
        button("Copier le diagnostic") {
            val s = Store(this)
            val text = "JBL Duo ${packageManager.getPackageInfo(packageName, 0).versionName}, Android ${Build.VERSION.RELEASE}, " +
                "${Build.MODEL}, mémoire ${s.memory}, son ${s.sound}, stéréo ${s.stereo}, refus ${s.refused}\n${Journal.text()}"
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("JBL Duo", text))
            say("Diagnostic copié.")
        }
        scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        status.text = when {
            nfc == null -> "Ce téléphone n'a pas de NFC."
            nfc?.isEnabled == false -> "Active le NFC dans les réglages du téléphone."
            !Store(this).ready -> "Commence par rechercher tes enceintes."
            else -> "Prêt."
        }
        if (savedInstanceState == null) shared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)
    }

    private fun shared(i: Intent) {
        if (i.action == Intent.ACTION_SEND) savePlaylist(i.getStringExtra(Intent.EXTRA_TEXT) ?: "")
    }

    private fun savePlaylist(text: String) {
        val uri = Spotify.uri(text)
        if (uri == null && text.isNotBlank())
            return say("Je ne reconnais pas ce lien. Dans Spotify, utilise Partager → Copier le lien.")
        Store(this).playlist = uri
        playlist.setText(uri ?: "")
        say(if (uri == null) "La puce ne lancera plus Spotify." else "Playlist enregistrée. La puce la lancera.")
    }

    private fun launch(want: Want) {
        if (!Store(this).ready) { say("Recherche d'abord tes enceintes."); return }
        startActivity(Intent(this, PatchActivity::class.java).putExtra(PatchActivity.WANT, want.name))
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        if (allowed()) return search()
        say("Sans l'accès aux appareils à proximité, l'appli ne voit pas tes enceintes. Autorise-le dans les réglages.")
        if (permissions().none { shouldShowRequestPermissionRationale(it) })
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun search() {
        if (!allowed()) return requestPermissions(permissions(), 1)
        if (searching) return
        searching = true
        say("Recherche en cours…")
        Thread {
            val text = try {
                val scan = Scanner(applicationContext) { true }
                try {
                    scan.start()
                    val end = System.currentTimeMillis() + 15_000
                    while (scan.results().size < 2 && System.currentTimeMillis() < end) Thread.sleep(200)
                    Thread.sleep(2000) // Laisse la plus proche passer devant celle d'un voisin.
                    val found = scan.results()
                    val missing = Model.entries - found.keys
                    if (missing.isEmpty()) {
                        Store(this).choose(found.values)
                        "Go 4 et Go 5 trouvées. Passe au test."
                    } else "Je ne vois pas ${missing.joinToString(" ni ") { "la " + it.label }}. Vérifie qu'elle est allumée et que l'appli JBL Portable est fermée." +
                        if (Build.VERSION.SDK_INT < 31) " Active aussi la localisation du téléphone." else ""
                } finally { scan.stop() }
            } catch (e: Exception) { e.message ?: "La recherche a échoué." }
            runOnUiThread { searching = false; say(text) }
        }.start()
    }

    private fun startWriting() {
        val adapter = nfc ?: return run { say("Ce téléphone n'a pas de NFC.") }
        if (!adapter.isEnabled) { say("Active le NFC dans les réglages du téléphone."); return }
        writing = true
        writeBtn.text = "Annuler"
        say("Approche la puce du dos du téléphone…")
        val msg = NdefMessage(
            NdefRecord.createUri("jblduo://toggle"),
            NdefRecord.createApplicationRecord(packageName)
        )
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V or
            NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
        adapter.enableReaderMode(this, { tag -> onTag(tag, msg) }, flags, null)
    }

    private fun onTag(tag: Tag, msg: NdefMessage) {
        val error = try {
            val ndef = Ndef.get(tag)
            if (ndef != null) ndef.use {
                it.connect()
                when {
                    !it.isWritable -> "Cette puce est verrouillée, impossible d'écrire."
                    it.maxSize < msg.byteArrayLength -> "Puce trop petite (${it.maxSize} octets)."
                    else -> { it.writeNdefMessage(msg); null }
                }
            } else {
                val f = NdefFormatable.get(tag)
                if (f == null) "Cette puce n'est pas compatible."
                else f.use { it.connect(); it.format(msg); null }
            }
        } catch (e: Exception) {
            "Contact perdu, réessaie sans bouger le téléphone."
        }
        runOnUiThread {
            if (error != null) say("$error Approche une autre puce ou annule.")
            else stopWriting("Puce programmée ! Éloigne le téléphone, puis touche-la.")
        }
    }

    private fun stopWriting(msg: String) {
        writing = false
        writeBtn.text = "Écrire sur une puce"
        say(msg)
        // Petit délai : sinon la puce encore sous le téléphone se déclenche tout de suite.
        writeBtn.postDelayed({ if (!writing && !isDestroyed) nfc?.disableReaderMode(this) }, 2000)
    }

    override fun onPause() {
        super.onPause()
        if (writing) stopWriting("Écriture interrompue.")
    }
}
