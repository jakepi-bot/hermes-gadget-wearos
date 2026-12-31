package dev.hermesgadget

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import okio.ByteString
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max

/**
 * Wear OS client for the Hermes Gadget protocol v1 (hermes-gadget.v1).
 * The gateway side is the existing `gadget` Hermes plugin; no Tailscale or Funnel.
 */
class GadgetClient(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onConnection(connected: Boolean, message: String)
        fun onWelcome(paired: Boolean, name: String?)
        fun onPairing(code: String, command: String, deviceId: String)
        fun onPaired()
        fun onUnpaired(reason: String?)
        fun onTurnStarted()
        fun onTranscript(text: String)
        fun onStatus(text: String)
        fun onReply(text: String, delta: Boolean, interim: Boolean)
        fun onTurnEnd(outcome: String)
        fun onNotice(text: String)
        fun onPrompt(id: String, title: String, text: String)
        fun onPromptClosed(id: String)
        fun onDisplay(title: String?, body: String?)
        fun onError(message: String)
        fun onRecordingChanged(recording: Boolean) {}
        fun onSpeakingChanged(speaking: Boolean) {}
    }

    private val prefs = context.getSharedPreferences("gadget", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    val deviceKey: ByteArray
    val deviceId: String

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    @Volatile private var open = false
    @Volatile private var connecting = false
    @Volatile private var recording = false
    @Volatile private var speaking = false
    private var heartbeatS = 20
    private var welcomeSeen = false

    // Device microphone -> server audio.
    private var audioRecord: AudioRecord? = null
    private var micThread: Thread? = null
    private var micStream = 0
    private var micId = ""
    private var micSeq = 0
    private var micStartMs = 0L
    @Volatile private var micBytes = 0L

    // Server audio -> speaker.
    private var audioTrack: AudioTrack? = null
    private var audioStream = -1
    private var audioRate = 16000
    private var audioWritten = 0L
    private var audioSession = 0

    init {
        val stored = prefs.getString("device_key", null)
        if (stored != null) {
            deviceKey = Base64.decode(stored, Base64.NO_WRAP)
        } else {
            deviceKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
            prefs.edit()
                .putString("device_key", Base64.encodeToString(deviceKey, Base64.NO_WRAP))
                .apply()
        }
        deviceId = "hg-" + sha256Hex(deviceKey).substring(0, 16)
        Log.i(TAG, "device $deviceId")
    }

    fun isOpen(): Boolean = open
    fun isConnecting(): Boolean = connecting
    fun isRecording(): Boolean = recording

    fun connect(url: String?) {
        if (open || connecting) return
        if (url == null || url.isBlank()) {
            ui { listener.onConnection(false, "No gateway configured") }
            return
        }
        connecting = true
        val req = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "hermes-gadget.v1")
            .build()
        webSocket = http.newWebSocket(req, socketListener)
    }

    fun disconnect() {
        val ws = webSocket
        webSocket = null
        open = false
        connecting = false
        welcomeSeen = false
        stopRecordingInternal(sendCancel = false)
        stopServerAudioNow()
        runCatching { ws?.close(1000, "bye") }
    }

    private val socketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            open = true
            connecting = false
            welcomeSeen = false
            Log.i(TAG, "ws open ${response.code}")
            sendHello()
            ui { listener.onConnection(true, "Connected") }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            runCatching { handleText(text) }
                .onFailure { Log.w(TAG, "handle text", it) }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            runCatching { handleBinary(bytes.toByteArray()) }
                .onFailure { Log.w(TAG, "handle binary", it) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "ws closing $code $reason")
            runCatching { webSocket.close(1000, null) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "ws closed $code $reason")
            dropped("Disconnected")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "ws failure: ${t.message}", t)
            dropped(t.message ?: "Connection failed")
        }
    }

    private fun dropped(message: String) {
        if (webSocket !== null) {
            webSocket = null
            open = false
            connecting = false
            welcomeSeen = false
            stopRecordingInternal(sendCancel = false)
            stopServerAudioNow()
            ui { listener.onConnection(false, message) }
        }
    }

    private fun sendHello() {
        val bm = context.getSystemService(BatteryManager::class.java)
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val caps = JSONObject()
            .put("display", JSONObject()
                .put("width", 466)
                .put("height", 466)
                .put("color", true)
                .put("charset", "latin1")
                .put("text_cols", 31)
                .put("text_rows", 12))
            .put("mic", JSONObject()
                .put("rate", 16000)
                .put("format", "pcm16"))
            .put("speaker", JSONObject()
                .put("rate", 16000)
                .put("format", "pcm16")
                .put("buffer_ms", 4096))
            .put("inputs", JSONArray().put("talk").put("cancel"))
            .put("talk_mode", "hold")
        val hello = JSONObject()
            .put("type", "hello")
            .put("proto", 1)
            .put("device_id", deviceId)
            .put("name", "Hermes Wear")
            .put("board", "wearos")
            .put("firmware", "0.4.0")
            .put("caps", caps)
        if (pct in 0..100) hello.put("sensors", JSONObject().put("battery_pct", pct))
        sendJson(hello)
        Log.i(TAG, "hello sent paired-connection")
    }

    private fun sendJson(o: JSONObject): Boolean {
        val ws = webSocket ?: return false
        if (!open) return false
        return ws.send(o.toString())
    }

    fun sendText(text: String) {
        if (text.isBlank()) return
        val id = "t" + SystemClock.elapsedRealtime()
        val ok = sendJson(JSONObject().put("type", "text").put("id", id).put("text", text.trim()))
        if (!ok) ui { listener.onError("Not connected") }
    }

    fun sendPromptReply(id: String, yes: Boolean) {
        sendJson(JSONObject()
            .put("type", "prompt.reply")
            .put("id", id)
            .put("answer", if (yes) "yes" else "no"))
    }

    fun cancelTurn() {
        sendJson(JSONObject().put("type", "cancel"))
    }

    private fun handleText(text: String) {
        val o = JSONObject(text)
        when (val type = o.optString("type")) {
            "challenge" -> handleChallenge(o)
            "welcome" -> {
                heartbeatS = o.optInt("heartbeat_s", 20)
                welcomeSeen = true
                val paired = o.optBoolean("paired", false)
                val name = o.optString("name", "").ifBlank { null }
                Log.i(TAG, "welcome paired=$paired profile=${o.optString("profile")}")
                ui { listener.onWelcome(paired, name) }
            }
            "pairing" -> {
                val code = o.optString("code")
                val command = o.optString("command", "hermes pairing approve gadget $code")
                Log.i(TAG, "pairing code=$code")
                ui { listener.onPairing(code, command, deviceId) }
            }
            "paired" -> {
                Log.i(TAG, "paired")
                ui { listener.onPaired() }
            }
            "unpaired" -> ui { listener.onUnpaired(o.optString("reason").ifBlank { null }) }
            "turn.start" -> ui { listener.onTurnStarted() }
            "transcript" -> ui { listener.onTranscript(o.optString("text")) }
            "status" -> ui { listener.onStatus(o.optString("text")) }
            "reply.delta" -> ui { listener.onReply(o.optString("text"), true, false) }
            "reply" -> ui {
                listener.onReply(
                    o.optString("text"),
                    false,
                    o.optBoolean("interim", false)
                )
            }
            "turn.end" -> ui { listener.onTurnEnd(o.optString("outcome", "success")) }
            "notice" -> ui { listener.onNotice(o.optString("text")) }
            "prompt" -> ui {
                listener.onPrompt(
                    o.optString("id"),
                    o.optString("title"),
                    o.optString("text")
                )
            }
            "prompt.close" -> ui { listener.onPromptClosed(o.optString("id")) }
            "display" -> ui {
                listener.onDisplay(
                    o.optString("title", "").ifBlank { null },
                    o.optString("body", "").ifBlank { null }
                )
            }
            "error" -> {
                val msg = o.optString("message").ifBlank { o.optString("code", "Protocol error") }
                Log.w(TAG, "server error ${o.optString("code")}: $msg")
                ui { listener.onError(msg) }
            }
            "ping" -> sendJson(JSONObject().put("type", "pong").put("ts", o.optLong("ts")))
            "pong" -> {}
            "audio.start" -> startServerAudio(o)
            "audio.end" -> if (o.optInt("stream", -1) == audioStream) endServerAudio(abort = false)
            "audio.abort" -> if (o.optInt("stream", -1) == audioStream) endServerAudio(abort = true)
            else -> Log.d(TAG, "ignored message type=$type")
        }
    }

    private fun handleChallenge(o: JSONObject) {
        val nonce = o.optString("nonce")
        val enrolled = o.optBoolean("enrolled", false)
        val auth = JSONObject().put("type", "auth")
        if (enrolled) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(deviceKey, "HmacSHA256"))
            val payload = "hermes-gadget/v1|$deviceId|$nonce".toByteArray(Charsets.UTF_8)
            auth.put("mac", Base64.encodeToString(mac.doFinal(payload), Base64.NO_WRAP))
        } else {
            auth.put("key", Base64.encodeToString(deviceKey, Base64.NO_WRAP))
        }
        sendJson(auth)
        Log.i(TAG, "auth sent enrolled=$enrolled")
    }

    // ---- microphone ----

    fun startRecording() {
        if (recording) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ui { listener.onError("Microphone permission required") }
            return
        }
        if (!open) {
            ui { listener.onError("Not connected") }
            return
        }
        stopServerAudioNow()
        val rec = createRecorder()
        if (rec == null) {
            ui { listener.onError("Microphone unavailable") }
            return
        }
        micStream = if (micStream >= 255) 1 else micStream + 1
        micSeq = 0
        micBytes = 0
        micId = "a" + SystemClock.elapsedRealtime()
        micStartMs = SystemClock.elapsedRealtime()
        runCatching { rec.startRecording() }.onFailure {
            runCatching { rec.release() }
            ui { listener.onError("Microphone failed: ${it.message}") }
            return
        }
        audioRecord = rec
        recording = true
        sendJson(JSONObject()
            .put("type", "audio.start")
            .put("id", micId)
            .put("stream", micStream)
            .put("rate", 16000)
            .put("format", "pcm16")
            .put("mode", "hold"))
        ui { listener.onRecordingChanged(true) }
        val stream = micStream
        val thread = Thread({
            val buf = ByteArray(1280) // 640 PCM16 samples = 40 ms at 16 kHz
            while (recording) {
                val n = try {
                    rec.read(buf, 0, buf.size)
                } catch (e: Exception) {
                    Log.w(TAG, "mic read", e)
                    break
                }
                if (n <= 0) {
                    if (!recording) break
                    continue
                }
                val frame = ByteArray(4 + n)
                frame[0] = 0x01
                frame[1] = (stream and 0xff).toByte()
                frame[2] = (micSeq and 0xff).toByte()
                frame[3] = ((micSeq shr 8) and 0xff).toByte()
                System.arraycopy(buf, 0, frame, 4, n)
                micSeq = (micSeq + 1) and 0xffff
                micBytes += n
                val ws = webSocket
                if (ws != null && open) {
                    runCatching { ws.send(ByteString.of(*frame)) }
                }
            }
        }, "gadget-mic")
        micThread = thread
        thread.start()
    }

    fun stopRecording(sendCancel: Boolean = false) {
        if (!recording) return
        val dur = (SystemClock.elapsedRealtime() - micStartMs).toInt().coerceAtLeast(0)
        val stream = micStream
        val id = micId
        stopRecordingInternal(sendCancel = false)
        if (!open) return
        if (sendCancel || dur < 350) {
            sendJson(JSONObject()
                .put("type", "audio.cancel")
                .put("id", id)
                .put("stream", stream)
                .put("reason", "too short"))
        } else {
            sendJson(JSONObject()
                .put("type", "audio.end")
                .put("id", id)
                .put("stream", stream)
                .put("duration_ms", dur))
        }
    }

    private fun stopRecordingInternal(sendCancel: Boolean) {
        if (!recording) return
        recording = false
        val rec = audioRecord
        audioRecord = null
        runCatching { rec?.stop() }
        val t = micThread
        micThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(350) }
        }
        runCatching { rec?.release() }
        ui { listener.onRecordingChanged(false) }
    }

    private fun createRecorder(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(
            16000,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (min <= 0) return null
        val bufSize = max(min, 5120)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            val rec = try {
                AudioRecord(
                    source,
                    16000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord source=$source", e)
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
            runCatching { rec?.release() }
        }
        return null
    }

    // ---- speaker ----

    private fun startServerAudio(o: JSONObject) {
        val stream = o.optInt("stream", -1)
        val rate = o.optInt("rate", 16000)
        val format = o.optString("format", "pcm16")
        if (stream < 0 || rate !in 8000..48000) return
        if (format != "pcm16") {
            Log.w(TAG, "unsupported reply audio format $format")
            return
        }
        stopServerAudioNow()
        val min = AudioTrack.getMinBufferSize(
            rate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (min <= 0) return
        val bufSize = max(min, max(rate, 16000) * 2) // about one second
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack build", e)
            null
        }
        if (track == null) return
        audioSession += 1
        audioStream = stream
        audioRate = rate
        audioWritten = 0
        audioTrack = track
        runCatching { track.play() }
        speaking = true
        ui { listener.onSpeakingChanged(true) }
    }

    private fun handleBinary(bytes: ByteArray) {
        if (bytes.size <= 4) return
        val channel = bytes[0].toInt() and 0xff
        val stream = bytes[1].toInt() and 0xff
        if (channel != 0x01) return
        if (stream != audioStream) return
        val track = audioTrack ?: return
        val payload = bytes.copyOfRange(4, bytes.size)
        val n = try {
            track.write(payload, 0, payload.size, AudioTrack.WRITE_NON_BLOCKING)
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack write", e)
            -1
        }
        if (n > 0) audioWritten += n
    }

    private fun endServerAudio(abort: Boolean) {
        val track = audioTrack ?: return
        val stream = audioStream
        audioStream = -1
        audioTrack = null
        if (abort) {
            runCatching { track.pause(); track.flush(); track.stop(); track.release() }
            speaking = false
            ui { listener.onSpeakingChanged(false) }
            return
        }
        val session = audioSession
        val rate = audioRate
        val written = audioWritten
        val head = runCatching { track.playbackHeadPosition.toLong() }.getOrDefault(0L)
        val remainingFrames = (written / 2L - head).coerceAtLeast(0L)
        val delayMs = ((remainingFrames * 1000L) / rate + 180L).coerceIn(180L, 4500L)
        Log.d(TAG, "audio end stream=$stream delay=${delayMs}ms")
        main.postDelayed({
            runCatching { track.stop(); track.release() }
            if (session == audioSession) {
                speaking = false
                ui { listener.onSpeakingChanged(false) }
            }
        }, delayMs)
    }

    private fun stopServerAudioNow() {
        audioSession += 1
        audioStream = -1
        val track = audioTrack
        audioTrack = null
        if (track != null) {
            runCatching { track.pause(); track.flush(); track.stop(); track.release() }
        }
        if (speaking) {
            speaking = false
            ui { listener.onSpeakingChanged(false) }
        }
    }

    private fun ui(block: () -> Unit) {
        main.post(block)
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        return d.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    companion object {
        const val TAG = "HermesGadget"
    }
}
