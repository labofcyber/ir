package com.maddy
import android.content.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

@Composable fun ColumnScope.BleScreen(store: Store, allow: () -> Unit) {
    val context = LocalContext.current
    val bt = remember { Bt.get(context, store) }
    val scope = remember { MainScope() }
    val status by Bus.bt.collectAsState()
    val found by BtLog.found.collectAsState()
    val gatt by BtLog.gatt.collectAsState()
    val logs by BtLog.lines.collectAsState()
    var mac by remember { mutableStateOf(store.get("mac")) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Text("Status: $status\nSelected: ${store.get("bleName")} $mac")
        Row {
            TextButton({ allow(); scope.launch { bt.scan() } }) { Text("Scan") }
            TextButton({ scope.launch { bt.connect() } }) { Text("Connect") }
            TextButton({ scope.launch { bt.close() } }) { Text("Disconnect") }
        }
        TextButton({ scope.launch { BtLog.add("PING: " + bt.send("PING")) } }) { Text("Send PING") }
        found.entries.sortedByDescending { it.value == "FARMINGROBOT" }.forEach { (address, name) ->
            OutlinedButton({
                mac = address; store.set("mac", address); store.set("bleName", name)
                scope.launch { bt.close() }
            }) { Text("$name\n$address") }
        }
        Text(gatt, style = MaterialTheme.typography.bodySmall)
        TextButton({
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("ble", "$status\n$gatt\n" + logs.joinToString("\n")))
        }) { Text("Copy diagnostics") }
        logs.takeLast(30).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
