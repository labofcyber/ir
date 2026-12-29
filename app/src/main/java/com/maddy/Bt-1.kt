package com.maddy
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.*
import java.util.UUID

object BtLog {
    val lines = MutableStateFlow(listOf<String>())
    val found = MutableStateFlow(mapOf<String, String>()) // address to name
    val gatt = MutableStateFlow("Not discovered yet")
    @Synchronized fun add(s: String) { Log.i("MADDY-BLE", s); lines.value = (lines.value + s).takeLast(80) }
}

/** BLE GATT link. One shared instance; the mutex keeps one GATT operation in flight. */
@SuppressLint("MissingPermission")
class Bt private constructor(private val context: Context, private val store: Store) {
    companion object {
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private var one: Bt? = null
        @Synchronized fun get(c: Context, s: Store) = one ?: Bt(c.applicationContext, s).also { one = it }
    }
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java).adapter
    private val lock = Mutex()
    @Volatile private var link: BluetoothGatt? = null
    @Volatile private var tx: BluetoothGattCharacteristic? = null
    @Volatile private var waiting: Pair<String, CompletableDeferred<Int>>? = null
    private var chunk = 20
    private var lastSent = "" to 0L

    private fun allowed(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun done(key: String, status: Int) { waiting?.let { if (it.first == key) it.second.complete(status) } }
    /** Starts one GATT operation and waits for its callback. Null means refused or timed out. */
    private suspend fun op(key: String, ms: Long, start: () -> Boolean): Int? {
        val d = CompletableDeferred<Int>(); waiting = key to d
        return if (start()) withTimeoutOrNull(ms) { d.await() } else null
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) {
            if (g !== link) return
            if (state == BluetoothProfile.STATE_CONNECTED && status == 0) done("connect", 0)
            else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                BtLog.add("Disconnected, GATT status $status")
                waiting?.second?.complete(-1); drop()
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { if (status == 0) chunk = mtu - 3; done("mtu", status) }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = done("services", status)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = done("notify", status)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = done("write", status)
        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") if (Build.VERSION.SDK_INT < 33) c.value?.let { BtLog.add("RX: ${String(it).trim()}") }
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            BtLog.add("RX: ${String(value).trim()}")
        }
    }

    private val scanner = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val name = r.scanRecord?.deviceName ?: r.device.name ?: return
            if (BtLog.found.value[r.device.address] != name) BtLog.found.value += (r.device.address to name)
        }
        override fun onScanFailed(code: Int) { BtLog.add("Scan failed, code $code") }
    }
    suspend fun scan() {
        val need = if (Build.VERSION.SDK_INT >= 31) android.Manifest.permission.BLUETOOTH_SCAN else android.Manifest.permission.ACCESS_FINE_LOCATION
        val le = adapter?.bluetoothLeScanner
        if (!allowed(need) || le == null) return BtLog.add("Cannot scan: allow the permission and turn Bluetooth on.")
        BtLog.found.value = emptyMap(); BtLog.add("Scanning for 10 seconds (Android 11 and older also need Location on)")
        le.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanner)
        try { delay(10000) } finally { runCatching { le.stopScan(scanner) }; BtLog.add("Scan finished") }
    }

    private fun drop() {
        val g = link; link = null; tx = null
        runCatching { g?.disconnect(); g?.close() }
        Bus.bt.value = "Disconnected"
    }
    private fun fail(why: String): Boolean { BtLog.add("FAILED: $why"); drop(); return false }

    private fun describe(g: BluetoothGatt) = g.services.joinToString("\n") { s ->
        "Service ${s.uuid}" + s.characteristics.joinToString("") { c ->
            val p = listOf(2 to "read", 8 to "write", 4 to "write-no-response", 16 to "notify", 32 to "indicate")
                .filter { c.properties and it.first != 0 }.joinToString { it.second }
            "\n  ${c.uuid}\n    $p"
        }
    }

    private suspend fun open(): Boolean {
        if (link != null && tx != null) return true
        if (Build.VERSION.SDK_INT >= 31 && !allowed(android.Manifest.permission.BLUETOOTH_CONNECT)) return fail("Nearby devices permission is not allowed")
        if (adapter?.isEnabled != true) return fail("Bluetooth is off")
        val mac = store.get("mac")
        if (!BluetoothAdapter.checkBluetoothAddress(mac)) return fail("No device selected. Scan on the BLE tab")
        Bus.bt.value = "Connecting"
        repeat(2) { attempt ->
            drop(); Bus.bt.value = "Connecting"; chunk = 20
            BtLog.add("Connecting to ${store.get("bleName")} $mac, BLE GATT, attempt ${attempt + 1}")
            val d = CompletableDeferred<Int>(); waiting = "connect" to d
            link = adapter.getRemoteDevice(mac).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (withTimeoutOrNull(10000) { d.await() } == 0) return setup(link ?: return fail("Link lost"))
            delay(600)
        }
        return fail("Could not connect. Is the module powered, in range and not connected to another app or browser?")
    }

    private suspend fun setup(g: BluetoothGatt): Boolean {
        op("mtu", 3000) { g.requestMtu(247) }
        if (op("services", 10000) { g.discoverServices() } != 0) return fail("Service discovery failed")
        BtLog.gatt.value = describe(g)
        fun id(key: String, short: String) = runCatching { UUID.fromString(store.get(key, "0000$short-0000-1000-8000-00805f9b34fb")) }.getOrNull()
        val service = id("service", "ffe0")?.let { g.getService(it) } ?: return fail("Configured service not found. See discovered services")
        val write = id("write", "ffe1")?.let { service.getCharacteristic(it) } ?: return fail("Write characteristic not found")
        if (write.properties and (4 or 8) == 0) return fail("Characteristic is not writable")
        val notify = id("notify", "ffe1")?.let { service.getCharacteristic(it) }
        val cccd = notify?.getDescriptor(CCCD)
        if (notify != null && cccd != null && notify.properties and (16 or 32) != 0) {
            g.setCharacteristicNotification(notify, true)
            val v = if (notify.properties and 16 != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            @Suppress("DEPRECATION")
            val status = op("notify", 3000) {
                if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, v) == 0
                else { cccd.value = v; g.writeDescriptor(cccd) }
            }
            BtLog.add(if (status == 0) "Notifications on" else "Notifications could not be enabled")
        } else BtLog.add("Notifications not supported")
        if (link !== g) return fail("Link lost during setup")
        tx = write; Bus.bt.value = "Connected"; BtLog.add("CONNECTED, up to $chunk bytes per write")
        return true
    }

    @Suppress("DEPRECATION")
    private suspend fun write(data: ByteArray): Boolean {
        for (start in data.indices step chunk) {
            val g = link ?: return false
            val c = tx ?: return false
            val part = data.copyOfRange(start, minOf(start + chunk, data.size))
            // Same preference as the website: without response when supported
            val type = if (c.properties and 4 != 0) 1 else 2
            val status = op("write", 3000) {
                if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, part, type) == 0
                else { c.writeType = type; c.value = part; g.writeCharacteristic(c) }
            }
            if (status != 0) { BtLog.add("Write status: ${status ?: "refused or timed out"}"); return false }
        }
        return true
    }

    suspend fun connect() = withContext(Dispatchers.IO) { lock.withLock { open() } }
    suspend fun close() = withContext(Dispatchers.IO) { lock.withLock { if (link != null) BtLog.add("Disconnected by app"); drop() } }
    suspend fun send(signal: String): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            if (lastSent.first == signal && now - lastSent.second < 1500) return@withLock "Ignored duplicate; already sent."
            if (!open()) return@withLock "Failed: could not connect. See the BLE tab."
            for ((i, part) in steps(signal).withIndex()) {
                if (i > 0) delay(700)
                if (!write((part.trimEnd('\r', '\n') + "\n").toByteArray())) { drop(); return@withLock "Failed: transmission error." }
                BtLog.add("TX: $part")
            }
            lastSent = signal to now
            "Sent."
        }
    }
}
