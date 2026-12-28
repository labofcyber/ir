package com.maddy
import android.annotation.SuppressLint
import android.bluetooth.*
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
    @Synchronized fun add(s: String) { Log.i("MADDY-BT", s); lines.value = (lines.value + s).takeLast(80) }
}

/** HC-05 over Classic SPP. One shared instance, so Test and the assistant never compete for the socket. */
@SuppressLint("MissingPermission")
class Bt private constructor(private val context: Context, private val store: Store) {
    companion object {
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private var one: Bt? = null
        @Synchronized fun get(c: Context, s: Store) = one ?: Bt(c.applicationContext, s).also { one = it }
    }
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java).adapter
    private val lock = Mutex()
    @Volatile private var socket: BluetoothSocket? = null
    private var lastSent = "" to 0L

    private fun problem(): String? {
        if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            return "Nearby devices permission is not allowed."
        if (adapter == null || !adapter.isEnabled) return "Bluetooth is off."
        if (!BluetoothAdapter.checkBluetoothAddress(store.get("mac"))) return "No device selected. Tap your HC-05 in Settings."
        return null
    }

    private fun open(): Boolean {
        if (socket?.isConnected == true) return true
        problem()?.let { BtLog.add("FAILED: $it"); return false }
        val d = adapter!!.getRemoteDevice(store.get("mac"))
        val type = when (d.type) { 1 -> "Classic"; 2 -> "BLE only (SPP cannot work)"; 3 -> "Dual"; else -> "Unknown" }
        BtLog.add("Device: ${d.name} ${d.address}, type $type, paired ${d.bondState == BluetoothDevice.BOND_BONDED}")
        BtLog.add("SPP UUID: $SPP")
        val methods = listOf<Pair<String, () -> BluetoothSocket>>(
            "secure SPP" to { d.createRfcommSocketToServiceRecord(SPP) },
            "insecure SPP" to { d.createInsecureRfcommSocketToServiceRecord(SPP) },
            "channel 1 fallback" to { d.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType).invoke(d, 1) as BluetoothSocket })
        for ((name, make) in methods) {
            var s: BluetoothSocket? = null
            try {
                BtLog.add("Trying $name...")
                s = make()
                s.connect()
                socket = s
                Bus.bt.value = "Connected"; BtLog.add("CONNECTED using $name")
                watch(s)
                return true
            } catch (e: Exception) {
                BtLog.add("$name failed: ${e.javaClass.simpleName}: ${e.message}")
                runCatching { s?.close() }
                Thread.sleep(500)
            }
        }
        Bus.bt.value = "Disconnected"
        return false
    }

    /** Keeps reading the input stream: logs Arduino replies and notices a lost link. */
    private fun watch(s: BluetoothSocket) = Thread {
        try {
            val buf = ByteArray(128)
            while (true) {
                val n = s.inputStream.read(buf)
                if (n < 0) break
                BtLog.add("RX: ${String(buf, 0, n).trim()}")
            }
        } catch (_: Exception) {}
        if (socket === s) { BtLog.add("Link lost"); drop() }
    }.start()

    private fun drop() { val s = socket; socket = null; runCatching { s?.close() }; Bus.bt.value = "Disconnected" }

    suspend fun connect() = withContext(Dispatchers.IO) { lock.withLock {
        if (socket?.isConnected != true) Bus.bt.value = "Connecting"
        open()
    } }
    suspend fun close() = withContext(Dispatchers.IO) { lock.withLock { if (socket != null) BtLog.add("Disconnected by app"); drop() } }
    suspend fun send(signal: String): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            if (lastSent.first == signal && now - lastSent.second < 1500) return@withLock "Ignored duplicate; already sent."
            if (!open()) return@withLock "Failed: " + (problem() ?: "could not connect. See the Bluetooth log in Settings.")
            try {
                val end = when (store.get("ending", "LF")) { "CRLF" -> "\r\n"; "NONE" -> ""; else -> "\n" }
                steps(signal).forEachIndexed { i, part ->
                    if (i > 0) delay(700)
                    socket!!.outputStream.apply { write((part + end).toByteArray()); flush() }
                    BtLog.add("TX: $part")
                }
                lastSent = signal to now
                "Sent."
            } catch (e: Exception) {
                BtLog.add("TX failed: ${e.javaClass.simpleName}: ${e.message}"); drop(); "Failed: transmission error."
            }
        }
    }
}
