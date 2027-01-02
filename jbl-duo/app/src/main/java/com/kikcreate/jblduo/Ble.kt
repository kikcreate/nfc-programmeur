@file:Suppress("DEPRECATION")

package com.kikcreate.jblduo

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Historique des échanges, à copier si quelque chose ne marche pas. */
object Journal {
    private val lines = ArrayDeque<String>()
    private val t0 = System.currentTimeMillis()

    @Synchronized fun add(s: String) {
        lines += "%.1f %s".format((System.currentTimeMillis() - t0) / 1000.0, s)
        while (lines.size > 400) lines.removeFirst()
    }

    @Synchronized fun text() = lines.joinToString("\n")
}

class Found(val device: BluetoothDevice, val advert: Advert, val rssi: Int)

/** Cherche les enceintes en continu jusqu'à stop(). */
@SuppressLint("MissingPermission")
class Scanner(ctx: Context, private val accept: (Advert) -> Boolean) : ScanCallback() {
    private val ble = ctx.getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeScanner
        ?: throw IOException("Active le Bluetooth du téléphone.")
    private val seen = ConcurrentHashMap<Model, Found>()
    @Volatile private var error = 0

    fun start() = ble.startScan(
        null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), this
    )

    fun stop() { try { ble.stopScan(this) } catch (_: Exception) {} }

    fun results(): Map<Model, Found> {
        if (error != 0) throw IOException("La recherche Bluetooth a échoué (erreur $error). Attends 30 secondes et réessaie.")
        return HashMap(seen)
    }

    override fun onScanFailed(errorCode: Int) { error = errorCode }

    override fun onScanResult(type: Int, r: ScanResult) {
        val rec = r.scanRecord ?: return
        val ad = Advert.ofManufacturer(rec.getManufacturerSpecificData(0x0057))
            ?: Advert.ofService(rec.getServiceData(FDDF)) ?: return
        if (!accept(ad)) return
        val old = seen[ad.model]
        if (old == null) Journal.add("vue ${ad.model.label} tag=${ad.tag} rssi=${r.rssi}")
        // La plus proche l'emporte, et une même enceinte garde son adresse la plus récente.
        if (old == null || old.advert.tag == null || old.advert.tag == ad.tag || r.rssi > old.rssi) {
            if (ad.tag != null || old?.advert?.tag == null) seen[ad.model] = Found(r.device, ad, r.rssi)
        }
    }

    private companion object {
        val FDDF: ParcelUuid = ParcelUuid.fromString("0000fddf-0000-1000-8000-00805f9b34fb")
    }
}

/** Liaison GATT bloquante : à utiliser hors du fil principal. */
@SuppressLint("MissingPermission")
class GattPipe private constructor(private val name: String) : BluetoothGattCallback(), Pipe {
    private val events = LinkedBlockingQueue<String>()
    private val rx = LinkedBlockingQueue<ByteArray>()
    private var gatt: BluetoothGatt? = null
    private lateinit var tx: BluetoothGattCharacteristic
    @Volatile override var open = false
        private set

    private fun await(event: String, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (true) {
            val e = events.poll(maxOf(0, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS) ?: return false
            if (e == event) return true
            if (e == "closed") return false
        }
    }

    private fun connect(ctx: Context, device: BluetoothDevice): Boolean {
        val g = device.connectGatt(ctx, false, this, BluetoothDevice.TRANSPORT_LE) ?: return false
        gatt = g
        if (!await("connected", 8000)) return false
        if (g.requestMtu(517)) await("mtu", 3000)
        if (!g.discoverServices() || !await("services", 8000)) return false
        val all = g.services.flatMap { it.characteristics }
        val reply = all.firstOrNull { it.uuid == REPLY }
        val command = all.firstOrNull { it.uuid == COMMAND }
        if (reply == null || command == null) { Journal.add("$name : service de commande absent"); return false }
        tx = command
        g.setCharacteristicNotification(reply, true)
        reply.getDescriptor(CCCD)?.let {
            it.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (!g.writeDescriptor(it) || !await("descriptor", 4000)) return false
        }
        Thread.sleep(200) // Les premières commandes se perdent parfois juste après l'abonnement.
        Journal.add("$name : connectée")
        return open
    }

    override fun send(b: ByteArray) {
        val g = gatt
        if (!open || g == null) return
        Journal.add("$name > ${b.hex()}")
        events.clear()
        if (!open) return
        // Une écriture avec accusé fait raccrocher certaines enceintes.
        tx.writeType = if (tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        tx.value = b
        if (g.writeCharacteristic(tx)) await("written", 1500) else Journal.add("$name : envoi refusé")
    }

    override fun collect(quiet: Long, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val end = System.currentTimeMillis() + max
        var wait = max
        while (open || rx.isNotEmpty()) {
            val b = rx.poll(maxOf(0, wait), TimeUnit.MILLISECONDS) ?: break
            out.write(b)
            wait = minOf(quiet, end - System.currentTimeMillis())
        }
        return out.toByteArray()
    }

    override fun pause(ms: Long) = Thread.sleep(ms)

    override fun close() {
        open = false
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
        if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            open = true
            events += "connected"
        } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
            Journal.add("$name : liaison coupée ($status)")
            open = false
            events += "closed"
        }
    }

    override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { events += "mtu" }
    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events += "services" }
    override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { events += "descriptor" }
    override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { events += "written" }

    @Deprecated("Ancienne forme, appelée par toutes les versions d'Android")
    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        val v = c.value?.clone() ?: return
        Journal.add("$name < ${v.hex()}")
        rx += v
    }

    companion object {
        private fun pipe(n: Int) = UUID.fromString("65786365-6c70-6f69-6e74-2e636f6d000$n")
        private val REPLY = pipe(1)
        private val COMMAND = pipe(2)
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun open(ctx: Context, f: Found): Speaker {
            val label = f.advert.model.label
            repeat(3) {
                val p = GattPipe(label)
                try {
                    if (p.connect(ctx, f.device)) return Speaker(f.advert.model, p)
                } catch (e: InterruptedException) {
                    p.close()
                    throw e
                }
                p.close()
                Thread.sleep(500)
            }
            throw IOException("La $label est allumée mais refuse la connexion. Ferme l'appli JBL Portable et réessaie.")
        }
    }
}
