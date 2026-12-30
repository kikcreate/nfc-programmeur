package com.kikcreate.telecommandetv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    private var tv: SamsungTv? = null
    private var nfc: NfcAdapter? = null
    private var writing: AlertDialog? = null

    private val io = Executors.newSingleThreadExecutor()
    private val pending = AtomicInteger()

    private lateinit var title: TextView
    private lateinit var status: TextView

    private val bg = Color.rgb(16, 19, 26)
    private val surface = Color.rgb(36, 42, 56)
    private val accent = Color.rgb(46, 107, 230)
    private val danger = Color.rgb(196, 43, 56)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // --- Écran ---

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nfc = NfcAdapter.getDefaultAdapter(this)
        tv = Store.load(this)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(32))
        }
        title = text("", 20f, bold = true)
        status = text("", 15f).apply { setTextColor(Color.rgb(170, 190, 225)); minLines = 2 }
        root.addView(title)
        root.addView(status)

        root.addView(row(
            button("Marche / Arrêt", danger) { power() },
            button("Source") { key("KEY_SOURCE") },
            button("Changer de TV") { chooseTv() },
        ))

        root.addView(row(space(), repeatKey("▲", "Haut", "KEY_UP"), space()))
        root.addView(row(
            repeatKey("◀", "Gauche", "KEY_LEFT"),
            button("OK", accent) { key("KEY_ENTER") },
            repeatKey("▶", "Droite", "KEY_RIGHT"),
        ))
        root.addView(row(space(), repeatKey("▼", "Bas", "KEY_DOWN"), space()))
        root.addView(row(
            button("Retour") { key("KEY_RETURN") },
            button("Accueil") { key("KEY_HOME") },
            button("Clavier") { typeText() },
        ))
        root.addView(row(
            repeatKey("Vol −", "Baisser le volume", "KEY_VOLDOWN"),
            button("Muet") { key("KEY_MUTE") },
            repeatKey("Vol +", "Monter le volume", "KEY_VOLUP"),
        ))
        root.addView(row(
            button("Ch −") { key("KEY_CHDOWN") },
            button("Chiffres") { digits() },
            button("Ch +") { key("KEY_CHUP") },
        ))
        root.addView(row(
            button("Lecture") { key("KEY_PLAY") },
            button("Pause") { key("KEY_PAUSE") },
        ))

        root.addView(text("Applis", 18f, bold = true))
        TvApp.values().toList().chunked(3).forEach { apps ->
            root.addView(row(*apps.map { a -> button(a.label, a.color.toInt()) { launch(a) } }.toTypedArray()))
        }

        root.addView(text("Patch NFC", 18f, bold = true))
        root.addView(text("Choisis une action, puis approche un patch. Ensuite, il suffit de le toucher avec le téléphone déverrouillé.", 15f))
        root.addView(row(button("Programmer un patch", accent) { choosePatch() }))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(root)
        })
        showTv()
        if (tv == null) status.text = "Allume ta TV avec sa télécommande, puis touche « Changer de TV » pour la connecter."
    }

    private fun showTv() {
        title.text = if (tv == null) "Aucune TV connectée" else Store.name(this).ifEmpty { "TV Samsung" }
        if (tv != null) status.text = "Prête."
    }

    private fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(Color.WHITE)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(4), dp(if (bold) 16 else 4), dp(4), dp(4))
    }

    private fun space() = View(this)

    private fun row(vararg views: View) = LinearLayout(this).apply {
        for (v in views) addView(v, LinearLayout.LayoutParams(0, dp(60), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
    }

    private fun button(label: String, color: Int = surface, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        isClickable = true
        isFocusable = true
        val shape = GradientDrawable().apply { setColor(color); cornerRadius = dp(16).toFloat() }
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(90, 255, 255, 255)), shape, null)
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            action()
        }
    }

    /** Touche qui se répète tant qu'on reste appuyé. */
    @SuppressLint("ClickableViewAccessibility")
    private fun repeatKey(label: String, description: String, key: String): View {
        val b = button(label) { key(key) }
        b.contentDescription = description
        val again = object : Runnable {
            override fun run() { key(key); b.postDelayed(this, 180) }
        }
        b.setOnLongClickListener { b.post(again); true }
        b.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) b.removeCallbacks(again)
            false
        }
        return b
    }

    // --- Commandes ---

    /** Exécute une commande à la suite des autres, sans bloquer l'écran. */
    private fun command(waitText: String?, block: (SamsungTv) -> String) {
        val t = tv ?: return chooseTv()
        if (pending.get() > 3) return
        pending.incrementAndGet()
        if (waitText != null) status.text = waitText
        io.execute {
            val msg = try { block(t) } catch (e: Exception) { explain(e) }
            pending.decrementAndGet()
            runOnUiThread { if (tv === t && !isDestroyed) status.text = msg }
        }
    }

    private fun key(key: String) =
        command(if (tv?.token.isNullOrEmpty()) PAIRING else null) { it.key(key); "Prête." }

    private fun power() = command("Un instant…") { if (it.toggle()) "TV allumée." else "TV éteinte." }

    private fun launch(app: TvApp) = command("Ouverture de ${app.label}…") {
        val booted = it.powerOn()
        if (it.launch(app, booted)) "${app.label} est ouvert." else "Commande envoyée à la TV."
    }

    private fun digits() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(8)) }
        for (line in listOf("123", "456", "789")) {
            box.addView(row(*line.map { c -> button("$c") { key("KEY_$c") } }.toTypedArray()))
        }
        box.addView(row(space(), button("0") { key("KEY_0") }, button("OK", accent) { key("KEY_ENTER") }))
        AlertDialog.Builder(this).setView(box).setNegativeButton("Fermer", null).show()
    }

    private fun typeText() {
        val field = EditText(this).apply { hint = "Ex. : nom d'un film" }
        AlertDialog.Builder(this)
            .setTitle("Écrire sur la TV")
            .setMessage("Ouvre d'abord un champ de recherche sur la TV.")
            .setView(field)
            .setPositiveButton("Envoyer") { _, _ ->
                val s = field.text.toString()
                if (s.isNotEmpty()) command(null) { it.text(s); "Texte envoyé." }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    // --- Choix de la TV ---

    private fun chooseTv() {
        status.text = "Recherche des TV sur le Wi-Fi…"
        Thread {
            val found = try { SamsungTv.scan() } catch (e: Exception) { emptyList() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                status.text = if (found.isEmpty())
                    "Aucune TV trouvée. Allume-la et vérifie qu'elle est sur le même Wi-Fi que le téléphone."
                else "${found.size} TV trouvée(s)."
                val names = found.map { "${it.name}\n${it.model} · ${it.ip}" } + "Entrer l'adresse IP à la main"
                AlertDialog.Builder(this)
                    .setTitle(if (found.isEmpty()) "Aucune TV trouvée" else "Choisis ta TV")
                    .setItems(names.toTypedArray()) { _, i -> if (i < found.size) pair(found[i]) else manualIp() }
                    .setNegativeButton("Annuler", null)
                    .show()
            }
        }.start()
    }

    private fun manualIp() {
        val field = EditText(this).apply {
            hint = "192.168.1.42"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this)
            .setTitle("Adresse IP de la TV")
            .setMessage("Sur la TV : Paramètres, Réseau, État du réseau, Paramètres IP.")
            .setView(field)
            .setPositiveButton("Connecter") { _, _ ->
                val ip = field.text.toString().trim()
                if (!Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(ip)) { status.text = "Adresse IP invalide."; return@setPositiveButton }
                status.text = "Connexion à $ip…"
                Thread {
                    val info = SamsungTv.info(ip, 3000)
                    runOnUiThread {
                        if (info == null) status.text = "Pas de TV Samsung allumée à l'adresse $ip." else pair(info)
                    }
                }.start()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun pair(info: TvInfo) {
        if (info.tooOld) {
            status.text = "Cette TV (${info.model}) date de 2014 ou 2015. Elle utilise un autre système, que l'appli ne gère pas encore."
            return
        }
        val old = tv
        // On garde l'autorisation si c'est la même TV.
        val token = if (old != null && old.id.isNotEmpty() && old.id == info.id) old.token else ""
        old?.let { o -> Thread { o.disconnect() }.start() }
        val app = applicationContext
        val t = SamsungTv(info.ip, info.mac, info.id, token) { Store.save(app, it) }
        Store.save(this, t)
        Store.setName(this, listOf(info.name, info.model).filter { it.isNotEmpty() }.joinToString(" · "))
        tv = t
        showTv()
        command(PAIRING) {
            it.connect()
            if (it.mac.isEmpty()) "Connectée, mais la TV n'a pas donné son adresse MAC : l'allumage risque de ne pas marcher."
            else "Connectée. Essaie les touches."
        }
    }

    // --- Patchs NFC ---

    private fun choosePatch() {
        if (tv == null) { status.text = "Connecte d'abord ta TV."; return chooseTv() }
        val adapter = nfc ?: return run { status.text = "Ce téléphone n'a pas de NFC." }
        if (!adapter.isEnabled) { status.text = "Active le NFC dans les réglages du téléphone."; return }
        val actions = PatchAction.all
        AlertDialog.Builder(this)
            .setTitle("Que doit faire le patch ?")
            .setItems(actions.map { it.label }.toTypedArray()) { _, i -> startWriting(adapter, actions[i]) }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun startWriting(adapter: NfcAdapter, action: PatchAction) {
        val msg = NdefMessage(NdefRecord.createUri(action.uri), NdefRecord.createApplicationRecord(packageName))
        val dialog = AlertDialog.Builder(this)
            .setTitle(action.label)
            .setMessage(APPROACH)
            .setNegativeButton("Annuler", null)
            .setOnDismissListener { stopWriting() }
            .show()
        writing = dialog
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
        adapter.enableReaderMode(this, { tag ->
            val error = write(tag, msg)
            runOnUiThread {
                if (writing !== dialog) return@runOnUiThread
                if (error != null) dialog.setMessage("$error\n\n$APPROACH")
                else {
                    status.text = "Patch programmé : ${action.label.lowercase()}."
                    dialog.setMessage("C'est fait ! Éloigne le patch, ferme cette fenêtre, puis touche-le pour essayer.")
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text = "Fermer"
                }
            }
        }, flags, null)
    }

    /** Renvoie null si tout va bien, sinon la raison de l'échec. */
    private fun write(tag: Tag, msg: NdefMessage): String? = try {
        val ndef = Ndef.get(tag)
        if (ndef != null) ndef.use {
            it.connect()
            when {
                !it.isWritable -> "Ce patch est verrouillé, impossible d'écrire dessus."
                it.maxSize < msg.byteArrayLength -> "Ce patch est trop petit (${it.maxSize} octets)."
                else -> { it.writeNdefMessage(msg); null }
            }
        } else {
            val f = NdefFormatable.get(tag)
            if (f == null) "Ce patch n'est pas compatible." else f.use { it.connect(); it.format(msg); null }
        }
    } catch (e: Exception) {
        "Contact perdu, réessaie sans bouger le téléphone."
    }

    private fun stopWriting() {
        writing = null
        if (!isDestroyed) nfc?.disableReaderMode(this)
    }

    override fun onPause() {
        writing?.dismiss()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        tv?.let { t -> io.execute { t.disconnect() } }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val PAIRING = "Regarde la TV : choisis « Autoriser » dans le message affiché."
        const val APPROACH = "Approche un patch du dos du téléphone et ne bouge plus."
    }
}
