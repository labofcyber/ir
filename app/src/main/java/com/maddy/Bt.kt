package com.maddy
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import java.util.UUID

/** HC-05 over Bluetooth Classic SPP. The mutex stops a disconnect from cutting off a transmission. */
@SuppressLint("MissingPermission")
class Bt(context: Context, private val store: Store) {
    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    private val lock = Mutex()
    private var socket: BluetoothSocket? = null
    private var lastSent = "" to 0L

    private fun open(): Boolean {
        if (socket?.isConnected == true) return true
        return try {
            val s = adapter.getRemoteDevice(store.get("mac"))
                .createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
            socket = s
            s.connect()
            Bus.bt.value = "Connected"; true
        } catch (e: Exception) { drop(); false }
    }
    private fun drop() { runCatching { socket?.close() }; socket = null; Bus.bt.value = "Disconnected" }

    suspend fun connect() = withContext(Dispatchers.IO) { lock.withLock { Bus.bt.value = "Connecting"; open() } }
    suspend fun close() = withContext(Dispatchers.IO) { lock.withLock { drop() } }
    suspend fun send(signal: String): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            if (lastSent.first == signal && now - lastSent.second < 1500) return@withLock "Ignored duplicate; already sent."
            if (!open()) return@withLock "Failed: could not connect to HC-05."
            try {
                val end = when (store.get("ending", "LF")) { "CRLF" -> "\r\n"; "NONE" -> ""; else -> "\n" }
                steps(signal).forEachIndexed { i, s ->
                    if (i > 0) delay(700)
                    socket!!.outputStream.apply { write((s + end).toByteArray()); flush() }
                }
                lastSent = signal to now
                "Sent."
            } catch (e: Exception) { drop(); "Failed: transmission error." }
        }
    }
}
