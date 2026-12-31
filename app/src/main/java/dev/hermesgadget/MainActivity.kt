package dev.hermesgadget

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.roundToInt

/** Wear OS client for the Hermes Gadget plugin: official pixel-face UI, hold to talk, read, hear replies. */
class MainActivity : Activity() {
    private lateinit var client: GadgetClient
    private lateinit var face: HermesFaceView
    private lateinit var typePanel: LinearLayout
    private lateinit var typeEdit: EditText

    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false
    private var connected = false
    private var paired = false
    private var recording = false
    private var thinking = false
    private var speaking = false
    private var promptId: String? = null
    private var promptActive = false
    private var noticeText: String? = null
    private var serverStatus = ""
    private var connectionMessage = "Connecting…"

    private var settingsStore: SettingsStore? = null
    private lateinit var setupPanel: LinearLayout
    private lateinit var hostField: EditText
    private lateinit var portField: EditText
    private lateinit var statusTextView: TextView
    private lateinit var testStatus: TextView

    private var replyBody = ""
    private var promptTitle = ""
    private var promptBody = ""
    private var pairHeadline = "Pairing"
    private var pairLine = "Connecting to Hermes"
    private var pairCommand = ""
    private var pairWaiting = "waiting for approval"

    private val bg = Color.parseColor("#080C10")
    private val ink = Color.parseColor("#EFEFF7")
    private val muted = Color.parseColor("#8492A5")
    private val amber = Color.parseColor("#F7B239")
    private val border = Color.parseColor("#313C4A")
    private val fieldBg = Color.parseColor("#10161E")
    private val greenBtn = Color.parseColor("#185D39")
    private val redBtn = Color.parseColor("#7B2C29")

    private val clearNotice = Runnable {
        noticeText = null
        updateStatus()
    }
    private val reconnect = Runnable {
        if (resumed && !connected && !client.isOpen() && !client.isConnecting()) {
            connectionMessage = "Connecting…"
            updateStatus()
            val url = settingsStore?.load()?.url()
            client.connect(url)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int = 0, strokeDp: Float = 1.5f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != 0) setStroke(dp(strokeDp.roundToInt()).coerceAtLeast(1), strokeColor)
        }

    private fun monoButton(label: String, fill: Int, weight: Float): Button = Button(this).apply {
        text = label
        textSize = 15f
        typeface = Typeface.MONOSPACE
        isAllCaps = false
        includeFontPadding = false
        gravity = Gravity.CENTER
        setTextColor(ink)
        background = rounded(fill, 8)
        elevation = 0f
        stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(0, dp(48), weight)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.BLACK

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        face = HermesFaceView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            listener = object : HermesFaceView.Listener {
                override fun onTalkStart() = startTalk()
                override fun onTalkEnd() {
                    if (client.isRecording()) client.stopRecording(false)
                }
                override fun onTalkCancel() {
                    if (client.isRecording()) client.stopRecording(true)
                }
                override fun onTap() {
                    if (connected && paired && !promptActive && !recording && !client.isRecording()) {
                        showTypePanel()
                    }
                }
                override fun onStopTurn() {
                    if (connected && paired) {
                        client.cancelTurn()
                        thinking = false
                        speaking = false
                        serverStatus = ""
                        updateStatus()
                    }
                }
                override fun onPromptAnswer(yes: Boolean) = answerPrompt(yes)
                override fun onOpenSettings() = showSetup()
            }
        }

        // Optional typed-message panel; tap the face to open it.
        typePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            setPadding(dp(20), dp(24), dp(20), dp(24))
            visibility = View.GONE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val typeTitle = PixelLabelView(this, "ASK HERMES", 3, amber).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        typePanel.addView(typeTitle)
        typeEdit = EditText(this).apply {
            hint = "Type a message"
            setHintTextColor(muted)
            setTextColor(ink)
            textSize = 16f
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            isSingleLine = true
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            background = rounded(fieldBg, 10, border, 1.5f)
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
            )
            setOnEditorActionListener { _, actionId, event ->
                val done = actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER)
                if (done) {
                    sendTypedFromPanel()
                    true
                } else {
                    false
                }
            }
        }
        typePanel.addView(typeEdit)
        val typeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        typeRow.addView(monoButton("Send", greenBtn, 1f).apply {
            setOnClickListener { sendTypedFromPanel() }
        })
        typeRow.addView(monoButton("Cancel", redBtn, 1f).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(8) }
            setOnClickListener { hideTypePanel() }
        })
        typePanel.addView(typeRow)

        root.addView(face)
        root.addView(typePanel)

        // --- SETUP SCREEN (shown on first run when no gateway host is saved) ---
        settingsStore = SharedSettingsStore(getSharedPreferences("gadget_settings", Context.MODE_PRIVATE))
        val store = settingsStore as SharedSettingsStore
        val savedSettings = store.load()
        setupPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(bg)
            setPadding(dp(20), dp(24), dp(20), dp(24))
            visibility = if (savedSettings != null && savedSettings.isConfigured) View.GONE else View.VISIBLE
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val setupTitle = PixelLabelView(this, "SETUP", 3, amber).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        hostField = EditText(this).apply {
            hint = "Gateway host (e.g. hermes.local)"
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT
        }
        portField = EditText(this).apply {
            hint = "Gateway port (default 8765)"
            textSize = 16f
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        statusTextView = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
        }
        testStatus = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
        }
        savedSettings?.let {
            hostField.setText(it.host)
            portField.setText(it.port.toString())
            statusTextView.text = "Saved: ${it.host}:${it.port}"
        }
        setupPanel.addView(setupTitle)
        setupPanel.addView(hostField)
        setupPanel.addView(portField)
        setupPanel.addView(statusTextView)
        setupPanel.addView(testStatus)
        val setupRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        setupRow.addView(monoButton("Test", greenBtn, 1f).apply { setOnClickListener { testConnection() } })
        setupRow.addView(monoButton("Save", greenBtn, 1f).apply { setOnClickListener { saveSettings() } })
        setupRow.addView(monoButton("Reset", redBtn, 1f).apply { setOnClickListener { resetSettings() } })
        setupRow.addView(monoButton("Close", muted, 1f).apply { setOnClickListener { hideSetup() } })
        setupPanel.addView(setupRow)
        root.addView(setupPanel)
        setContentView(root)
        window.decorView.defaultFocusHighlightEnabled = false

        client = GadgetClient(this, object : GadgetClient.Listener {
            override fun onConnection(connected: Boolean, message: String) {
                this@MainActivity.connected = connected
                connectionMessage = if (connected) "Connecting…" else "Offline: $message"
                if (!connected) {
                    recording = false
                    speaking = false
                    thinking = false
                }
                updateStatus()
                if (!connected) scheduleReconnect()
            }

            override fun onWelcome(paired: Boolean, name: String?) {
                this@MainActivity.paired = paired
                connectionMessage = "Connected"
                if (paired) {
                    if (replyBody.isBlank()) replyBody = ""
                } else {
                    pairHeadline = "Pairing"
                    pairLine = "Connecting to Hermes"
                    pairCommand = ""
                    pairWaiting = "waiting for approval"
                }
                updateStatus()
            }

            override fun onPairing(code: String, command: String, deviceId: String) {
                Log.i(TAG, "pairing code shown")
                paired = false
                pairHeadline = "Pairing code $code"
                pairLine = "On the Hermes host, run:"
                pairCommand = command
                pairWaiting = "waiting for approval"
                updateStatus()
            }

            override fun onPaired() {
                paired = true
                updateStatus()
            }

            override fun onUnpaired(reason: String?) {
                paired = false
                pairHeadline = "Pairing revoked"
                pairLine = if (reason == "routed") {
                    "This watch is routed to another profile."
                } else {
                    "Approve this device again on Hermes."
                }
                pairCommand = ""
                pairWaiting = "waiting for approval"
                updateStatus()
            }

            override fun onTurnStarted() {
                thinking = true
                serverStatus = ""
                replyBody = ""
                updateStatus()
            }

            override fun onTranscript(text: String) {
                // Official face has no transcript line; the reply/thinking screens carry the state.
            }

            override fun onStatus(text: String) {
                serverStatus = text
                updateStatus()
            }

            override fun onReply(text: String, delta: Boolean, interim: Boolean) {
                if (text.isNotEmpty()) {
                    replyBody = text
                    thinking = false
                }
                updateStatus()
            }

            override fun onTurnEnd(outcome: String) {
                thinking = false
                serverStatus = ""
                if (outcome == "failure" && replyBody.isBlank()) {
                    noticeText = "Turn failed"
                    handler.removeCallbacks(clearNotice)
                    handler.postDelayed(clearNotice, 5000)
                }
                updateStatus()
            }

            override fun onNotice(text: String) {
                showNotice(text)
            }

            override fun onPrompt(id: String, title: String, text: String) {
                promptId = id
                promptActive = true
                promptTitle = title.ifBlank { "Allow this command?" }
                promptBody = text
                typePanel.visibility = View.GONE
                updateStatus()
            }

            override fun onPromptClosed(id: String) {
                if (promptId == id) clearPrompt()
            }

            override fun onDisplay(title: String?, body: String?) {
                val parts = listOfNotNull(title, body).filter { it.isNotBlank() }
                if (parts.isNotEmpty()) {
                    replyBody = parts.joinToString("\n\n")
                    thinking = false
                    updateStatus()
                }
            }

            override fun onError(message: String) {
                Log.w(TAG, "error: $message")
                showNotice(message)
            }

            override fun onRecordingChanged(recording: Boolean) {
                this@MainActivity.recording = recording
                if (recording) thinking = false else thinking = true
                updateStatus()
            }

            override fun onSpeakingChanged(speaking: Boolean) {
                this@MainActivity.speaking = speaking
                if (speaking) thinking = false
                updateStatus()
            }
        })

        updateStatus()
    }

    private fun updateStatus() {
        face.online = connected
        face.offlineText = connectionMessage
        face.notice = noticeText
        face.detail = serverStatus
        face.replyBody = replyBody
        face.promptTitle = promptTitle
        face.promptBody = promptBody
        face.pairHeadline = pairHeadline
        face.pairLine = pairLine
        face.pairCommand = pairCommand
        face.pairWaiting = pairWaiting

        val target = when {
            !connected -> HermesFaceView.Mode.READY
            !paired -> HermesFaceView.Mode.PAIRING
            promptActive -> HermesFaceView.Mode.PROMPT
            recording -> HermesFaceView.Mode.LISTENING
            speaking -> HermesFaceView.Mode.SPEAKING
            thinking -> HermesFaceView.Mode.THINKING
            replyBody.isNotBlank() -> HermesFaceView.Mode.REPLY
            else -> HermesFaceView.Mode.READY
        }
        face.mode = target
    }

    private fun startTalk() {
        if (!connected || !paired || promptActive) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 101)
            showNotice("Microphone permission required")
            return
        }
        if (typePanel.visibility == View.VISIBLE) hideTypePanel()
        client.startRecording()
    }

    private fun showTypePanel() {
        if (!connected || !paired || promptActive) return
        typePanel.visibility = View.VISIBLE
        typeEdit.setText("")
        typeEdit.requestFocus()
        handler.postDelayed({
            val imm = getSystemService(InputMethodManager::class.java)
            imm?.showSoftInput(typeEdit, InputMethodManager.SHOW_IMPLICIT)
        }, 200)
    }

    private fun hideTypePanel() {
        typePanel.visibility = View.GONE
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(typeEdit.windowToken, 0)
        typeEdit.clearFocus()
    }

    private fun showSetup() {
        setupPanel.visibility = View.VISIBLE
        val saved = settingsStore?.load()
        hostField.setText(saved?.host ?: "")
        portField.setText((saved?.port ?: SettingsFormat.DEFAULT_PORT).toString())
        statusTextView.text = "Configured gateway"
        testStatus.text = ""
    }

    private fun hideSetup() {
        setupPanel.visibility = View.GONE
    }

    private fun saveSettings() {
        val host = SettingsFormat.normalizeHost(hostField.text.toString())
        val port = SettingsFormat.parsePort(portField.text.toString(), SettingsFormat.DEFAULT_PORT) ?: SettingsFormat.DEFAULT_PORT
        if (host.isEmpty()) { statusTextView.text = "Enter a gateway host"; return }
        settingsStore?.save(GadgetSettings(host, port))
        statusTextView.text = "Saved: $host:$port"
        testStatus.text = "Saved — connecting"
        hideSetup()
        applySettingsAndConnect()
    }

    private fun resetSettings() {
        settingsStore?.reset()
        hostField.setText("")
        portField.setText(SettingsFormat.DEFAULT_PORT.toString())
        statusTextView.text = "Reset — enter host and port"
        testStatus.text = ""
        client.disconnect()
    }

    private fun testConnection() {
        val host = SettingsFormat.normalizeHost(hostField.text.toString())
        val port = SettingsFormat.parsePort(portField.text.toString(), SettingsFormat.DEFAULT_PORT) ?: SettingsFormat.DEFAULT_PORT
        if (host.isEmpty()) { testStatus.text = "Enter a gateway host"; return }
        testStatus.text = "Testing $host:$port…"
        Thread {
            var ok = false
            var msg = ""
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), 3000)
                ok = true
            } catch (t: Throwable) { msg = t.message ?: "failed" }
            finally { runCatching { socket.close() } }
            handler.post {
                testStatus.text = if (ok) "OK: $host:$port reachable" else "Fail: $msg"
            }
        }.start()
    }

    private fun applySettingsAndConnect() {
        settingsStore?.load()?.let { client.connect(it.url()) }
    }

    private fun sendTypedFromPanel() {
        val text = typeEdit.text.toString().trim()
        if (text.isEmpty()) return
        hideTypePanel()
        sendTyped(text)
    }

    private fun sendTyped(text: String) {
        if (!connected || !paired) {
            showNotice("Not connected")
            return
        }
        replyBody = ""
        thinking = true
        client.sendText(text)
        updateStatus()
    }

    private fun answerPrompt(yes: Boolean) {
        val id = promptId ?: return
        client.sendPromptReply(id, yes)
        clearPrompt()
        replyBody = ""
        thinking = true
        updateStatus()
    }

    private fun clearPrompt() {
        promptId = null
        promptActive = false
        promptTitle = ""
        promptBody = ""
        updateStatus()
    }

    private fun showNotice(text: String) {
        if (text.isBlank()) return
        noticeText = text
        handler.removeCallbacks(clearNotice)
        handler.postDelayed(clearNotice, 5000)
        updateStatus()
    }

    private fun scheduleReconnect() {
        handler.removeCallbacks(reconnect)
        if (resumed) handler.postDelayed(reconnect, 3000)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        connectionMessage = "Connecting…"
        updateStatus()
        val url = settingsStore?.load()?.url()
        client.connect(url)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(reconnect)
        client.disconnect()
        connected = false
        recording = false
        speaking = false
        thinking = false
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(reconnect)
        handler.removeCallbacks(clearNotice)
        client.disconnect()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            showNotice(if (granted) "Microphone ready — hold to talk" else "Microphone permission denied")
        }
    }

    companion object {
        private const val TAG = "HermesGadget"
    }
}
