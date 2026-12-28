package com.maddy
import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    private val store by lazy { Store(this) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Bus.chat.value.isEmpty()) runCatching {
            val a = org.json.JSONArray(store.get("chat", "[]"))
            Bus.chat.value = List(a.length()) { a.getString(it) }
        }
        val wanted = mutableListOf(RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) wanted += BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33) wanted += POST_NOTIFICATIONS
        ask.launch(wanted.toTypedArray())
        setContent { MaterialTheme(darkColorScheme()) { Surface(Modifier.fillMaxSize()) {
            var tab by remember { mutableIntStateOf(0) }
            Column(Modifier.safeDrawingPadding().padding(16.dp)) {
                TabRow(tab) { listOf("MADDY", "Devices", "Settings").forEachIndexed { i, t ->
                    Tab(tab == i, { tab = i }, text = { Text(t) }) } }
                when (tab) { 0 -> Talk(); 1 -> Devices(); else -> Settings() }
            }
        } } }
    }

    private fun service(action: String, text: String = "") {
        if (checkSelfPermission(RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return toast("Allow the microphone first")
        startForegroundService(Intent(this, AssistantService::class.java).setAction(action).putExtra("text", text))
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Composable fun ColumnScope.Talk() {
        val state by Bus.state.collectAsState()
        val bt by Bus.bt.collectAsState()
        val chat by Bus.chat.collectAsState()
        var text by remember { mutableStateOf("") }
        val speed = when (state) { "THINKING" -> 350; "SPEAKING" -> 500; "LISTENING" -> 800; else -> 2200 }
        val size by key(speed) { rememberInfiniteTransition(label = "").animateFloat(
            0.8f, 1.1f, infiniteRepeatable(tween(speed), RepeatMode.Reverse), label = "") }
        Box(Modifier.padding(24.dp).size(150.dp).align(Alignment.CenterHorizontally).scale(size).clip(CircleShape)
            .background(Brush.linearGradient(listOf(Color(0xFF4285F4), Color(0xFFB455E8), Color(0xFFFF5C8A))))
            .clickable { service("TALK") })
        Text("$state · HC-05: $bt", Modifier.align(Alignment.CenterHorizontally))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState(), reverseScrolling = true)) {
            chat.forEach { Text(it, Modifier.padding(vertical = 4.dp)) }
        }
        TextButton({ Bus.chat.value = emptyList(); store.set("chat", "[]") }) { Text("Clear history") }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Type to MADDY") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ if (text.isNotBlank()) service("TEXT", text); text = "" }) { Text("Send") }
            Button({ service("START") }) { Text("Start wake") }
            OutlinedButton({ stopService(Intent(this@MainActivity, AssistantService::class.java)) }) { Text("Stop") }
        }
    }

    @Composable fun ColumnScope.Devices() {
        var list by remember { mutableStateOf(store.commands()) }
        var editing by remember { mutableStateOf<Command?>(null) }
        val f = remember { List(4) { mutableStateOf("") } }
        var json by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        val bt = remember { Bt.get(this@MainActivity, store) }
        fun update(n: List<Command>) { store.save(n); list = n }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            listOf("Device (e.g. Bedroom Fan)", "Command (e.g. Turn on fan)", "Signal (use ; to chain a scene)", "Other phrases, comma separated")
                .forEachIndexed { i, l -> OutlinedTextField(f[i].value, { f[i].value = it }, Modifier.fillMaxWidth(), label = { Text(l) }) }
            Button({
                val c = Command(f[0].value.trim(), f[1].value.trim(), f[2].value, f[3].value)
                if (c.device.isEmpty() || c.name.isEmpty() || c.signal.isEmpty()) toast("Fill device, command and signal")
                else {
                    update(list.filter { it != editing && !(it.device.equals(c.device, true) && it.name.equals(c.name, true)) } + c)
                    editing = null; f[1].value = ""; f[2].value = ""; f[3].value = ""
                }
            }) { Text(if (editing == null) "Add command" else "Save changes") }
            list.sortedBy { it.device }.forEach { c ->
                Text("${c.device}: ${c.name}\n${c.signal}", Modifier.padding(top = 12.dp))
                Row {
                    TextButton({ scope.launch { toast(bt.send(c.signal)) } }) { Text("Test") }
                    TextButton({ editing = c; listOf(c.device, c.name, c.signal, c.aliases).forEachIndexed { i, v -> f[i].value = v } }) { Text("Edit") }
                    TextButton({ update(list - c) }) { Text("Delete") }
                }
            }
            OutlinedTextField(json, { json = it }, Modifier.fillMaxWidth(), label = { Text("Export / import JSON") }, maxLines = 6)
            Row {
                TextButton({ json = store.export() }) { Text("Export") }
                TextButton({ runCatching { update(store.parse(json)) }.onFailure { toast("Invalid JSON") } }) { Text("Import (replaces)") }
            }
        }
    }
    @SuppressLint("MissingPermission")
    @Composable fun ColumnScope.Settings() {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            listOf(Triple("key", "Gemini API key", ""), Triple("model", "Gemini model", "gemini-3.8-flash"),
                Triple("wake", "Wake word", "maddy"), Triple("wakeOn", "Wake detection (on/off)", "on"),
                Triple("lang", "Language", "en-IN"), Triple("voice", "Voice replies (on/off)", "on"),
                Triple("rate", "Speaking speed", "1.0"), Triple("timeout", "Inactivity timeout (seconds)", "15"),
                Triple("autoConnect", "Connect on wake (on/off)", "on"), Triple("autoDisconnect", "Auto disconnect (on/off)", "on"),
                Triple("ending", "Line ending (LF/CRLF/NONE)", "LF")).forEach { (k, label, d) ->
                var v by remember { mutableStateOf(store.get(k, d)) }
                OutlinedTextField(v, { v = it; store.set(k, it.trim()) }, Modifier.fillMaxWidth(), label = { Text(label) },
                    visualTransformation = if (k == "key") androidx.compose.ui.text.input.PasswordVisualTransformation()
                        else androidx.compose.ui.text.input.VisualTransformation.None)
            }
            Row {
                TextButton({ MainScope().launch { Bt.get(this@MainActivity, store).connect() } }) { Text("Connect") }
                TextButton({ MainScope().launch { Bt.get(this@MainActivity, store).close() } }) { Text("Disconnect") }
            }
            val logs by BtLog.lines.collectAsState()
            val status by Bus.bt.collectAsState()
            var refresh by remember { mutableIntStateOf(0) }
            Text("Status: $status")
            Row {
                TextButton({ MainScope().launch { toast(Bt.get(this@MainActivity, store).send("PING")) } }) { Text("Send PING") }
                TextButton({ ask.launch(if (Build.VERSION.SDK_INT >= 31) arrayOf(BLUETOOTH_CONNECT) else emptyArray()); refresh++ }) { Text("Refresh list") }
                TextButton({ getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("log", logs.joinToString("\n"))) }) { Text("Copy log") }
            }
            logs.takeLast(15).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text("Tap your paired HC-05:", Modifier.padding(top = 12.dp))
            var mac by remember { mutableStateOf(store.get("mac")) }
            val devices = key(refresh) { runCatching { getSystemService(BluetoothManager::class.java).adapter.bondedDevices.toList() }.getOrDefault(emptyList()) }
            devices.forEach { d -> TextButton({ mac = d.address; store.set("mac", mac) }) {
                Text((if (mac == d.address) "✓ " else "") + (d.name ?: d.address)) } }
            TextButton({ startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }) { Text("Pair a new device") }
            TextButton({ startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) { Text("Battery settings") }
            Text("Restart wake (Stop, then Start) after changing wake settings.")
        }
    }
}
