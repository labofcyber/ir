package com.maddy
import android.app.*
import android.content.Intent
import android.os.*
import android.speech.*
import android.speech.RecognitionListener
import android.speech.tts.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.*
import org.vosk.*
import org.vosk.android.*
import java.util.Locale
import org.vosk.android.RecognitionListener as WakeListener

object Bus {
    val state = MutableStateFlow("OFF")
    val bt = MutableStateFlow("Disconnected")
    val chat = MutableStateFlow(listOf<String>())
    fun log(s: String) { chat.value = (chat.value + s).takeLast(50) }
}

class AssistantService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: Store
    private lateinit var bt: Bt
    private lateinit var brain: Brain
    private lateinit var tts: TextToSpeech
    private var model: Model? = null
    private var wake: SpeechService? = null
    private var stt: SpeechRecognizer? = null
    private var turn: Job? = null
    private var idle: Job? = null
    private var last = 0L
    private var hearing = false

    override fun onBind(i: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        store = Store(this); bt = Bt.get(this, store)
        brain = Brain(store) { d, c -> store.find(d, c)?.let { bt.send(it.signal) } ?: "Not configured." }
        tts = TextToSpeech(this) {}
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { scope.launch { if (Bus.state.value == "SPEAKING") listen() } }
            @Deprecated("") override fun onError(id: String?) = onDone(id)
        })
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("m", "MADDY", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "m").setContentTitle("MADDY is on")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build())
        Bus.state.value = "LOADING"
        StorageService.unpack(this, "model-en-us", "model",
            { model = it; if (Bus.state.value == "LOADING") startWake() },
            { Bus.log("Wake model missing: see README. Tap the orb to talk.") })
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        when (i?.action) {
            "STOP" -> stopSelf()
            "CONNECT" -> scope.launch { if (!bt.connect()) Bus.log("Could not connect to Bluetooth") }
            "DISCONNECT" -> scope.launch { bt.close() }
            "TALK" -> { turn?.cancel(); tts.stop(); if (idle?.isActive == true) listen() else wakeUp() }
            "TEXT" -> { begin(); handle(i.getStringExtra("text").orEmpty()) }
        }
        return START_NOT_STICKY
    }

    private fun startWake() {
        stopWake()
        Bus.state.value = "SLEEPING"
        val m = model ?: return
        if (!store.on("wakeOn")) return
        try {
            val rec = Recognizer(m, 16000f, JSONArray(listOf(store.wake, "[unk]")).toString())
            wake = SpeechService(rec, 16000f).also { it.startListening(object : WakeListener {
                fun check(json: String?) {
                    val o = JSONObject(json ?: return)
                    if (Bus.state.value == "SLEEPING" && (o.optString("partial") + o.optString("text")).contains(store.wake)) wakeUp()
                }
                override fun onPartialResult(h: String?) = check(h)
                override fun onResult(h: String?) = check(h)
                override fun onFinalResult(h: String?) {}
                override fun onError(e: Exception?) { Bus.log("Microphone error") }
                override fun onTimeout() {}
            }) }
        } catch (e: Exception) { Bus.log("Wake detection failed: ${e.message}") }
    }
    private fun stopWake() { wake?.stop(); wake?.shutdown(); wake = null }

    private fun begin() {
        stopWake()
        last = SystemClock.elapsedRealtime()
        if (idle?.isActive == true) return
        Bus.state.value = "CONNECTING"
        if (store.on("autoConnect")) scope.launch { bt.connect() }
        idle = scope.launch {
            while (isActive) {
                delay(500)
                if (Bus.state.value == "LISTENING" && !hearing && SystemClock.elapsedRealtime() - last > store.timeoutMs) sleep()
            }
        }
    }
    private fun wakeUp() { begin(); speak("Yes, I'm listening.") }

    private fun speak(text: String) {
        Bus.log("MADDY: $text")
        store.set("chat", JSONArray(Bus.chat.value).toString())
        stt?.destroy(); stt = null
        Bus.state.value = "SPEAKING"
        tts.language = Locale.forLanguageTag(store.get("lang", "en-IN"))
        tts.setSpeechRate(store.get("rate", "1.0").toFloatOrNull() ?: 1f)
        if (!store.on("voice") || tts.speak(text.take(3900), TextToSpeech.QUEUE_FLUSH, null, "r") != TextToSpeech.SUCCESS) listen()
    }

    private fun listen() {
        stt?.destroy()
        hearing = false
        if (Bus.state.value != "LISTENING") last = SystemClock.elapsedRealtime()
        Bus.state.value = "LISTENING"
        stt = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onBeginningOfSpeech() { hearing = true }
                override fun onResults(b: Bundle) {
                    val t = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (t.isNullOrBlank()) retry() else handle(t)
                }
                override fun onError(e: Int) = retry()
                fun retry() {
                    hearing = false
                    turn = scope.launch { delay(400); if (Bus.state.value == "LISTENING") listen() }
                }
                override fun onReadyForSpeech(p: Bundle?) {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(b: Bundle?) {}
                override fun onEvent(t: Int, b: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, store.get("lang", "en-IN")))
        }
    }

    private fun handle(text: String) {
        turn?.cancel(); tts.stop(); stt?.destroy(); stt = null
        Bus.log("You: $text")
        if (isGoodbye(text)) return sleep()
        Bus.state.value = "THINKING"
        turn = scope.launch {
            val hits = store.match(text)
            val reply = when {
                isTimeQuestion(text) -> "It's " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())
                hits.size == 1 -> bt.send(hits[0].signal).let { if (it == "Sent.") "${hits[0].name}, sent." else it }
                hits.size > 1 -> "Which one: ${hits.joinToString(" or ") { it.device }}? Please say the command with the device name."
                else -> brain.ask(text)
            }
            speak(reply)
        }
    }

    private fun sleep() {
        idle?.cancel(); turn?.cancel(); tts.stop(); stt?.destroy(); stt = null; brain.reset()
        Bus.state.value = "DISCONNECTING"
        scope.launch {
            if (store.on("autoDisconnect")) bt.close()
            if (Bus.state.value == "DISCONNECTING") startWake()
        }
    }

    override fun onDestroy() {
        stopWake(); stt?.destroy(); tts.shutdown(); scope.cancel()
        CoroutineScope(Dispatchers.IO).launch { bt.close() }
        Bus.state.value = "OFF"
        super.onDestroy()
    }
}
