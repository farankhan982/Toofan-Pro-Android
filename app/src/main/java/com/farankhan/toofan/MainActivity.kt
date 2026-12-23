package com.farankhan.toofan

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), ToofanBus.Listener {

    private lateinit var prefs: ToofanPrefs
    private lateinit var orbView: ToofanOrbView
    private lateinit var tvOrbState: TextView
    private lateinit var tvSubtitleStatus: TextView
    private lateinit var tvTelemetryLeft: TextView
    private lateinit var tvTelemetryRight: TextView
    private lateinit var btnQuickVoice: TextView
    private lateinit var btnHandsFreeToggle: TextView
    private lateinit var btnSettings: TextView
    private lateinit var btnVision: TextView
    private lateinit var rvChat: RecyclerView
    private lateinit var etCommand: EditText
    private lateinit var btnSend: TextView
    private lateinit var btnMic: TextView
    private lateinit var btnStopVoice: TextView
    private lateinit var quickChipsContainer: LinearLayout

    private val chatAdapter = ChatAdapter()
    private val visionExecutor = Executors.newSingleThreadExecutor()
    private val REQ_CORE_PERMS = 8001
    private var pendingVisionPrompt: String = ""

    private val cameraVisionLauncher = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
        if (bitmap == null) {
            Toast.makeText(this, "Camera capture cancelled", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val prompt = pendingVisionPrompt
        pendingVisionPrompt = ""
        ToofanBus.postMessage(MessageRole.ACTION, "👁 Analyzing Camera Image with Gemini Vision...")
        ToofanBus.postState(OrbState.THINKING, "VISION ANALYZING...")
        visionExecutor.execute {
            val analysis = ToofanVision.analyzeBitmap(prefs, bitmap, prompt)
            runOnUiThread {
                sendSpeakTextToService(analysis)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = ToofanPrefs(this)
        bindViews()
        setupChatRecycler()
        setupQuickActionChips()
        setupClickListeners()
        updateTopPillsAndTelemetry()

        requestCorePermissionsIfNeeded()
        startToofanService()
    }

    override fun onResume() {
        super.onResume()
        ToofanBus.register(this)
        chatAdapter.setItems(ToofanBus.getHistorySnapshot())
        if (chatAdapter.itemCount > 0) rvChat.scrollToPosition(chatAdapter.itemCount - 1)
        onOrbStateChanged(ToofanBus.currentState, ToofanBus.currentLabel)
        updateTopPillsAndTelemetry()
    }

    override fun onPause() {
        ToofanBus.unregister(this)
        super.onPause()
    }

    override fun onDestroy() {
        visionExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun bindViews() {
        orbView = findViewById(R.id.toofanOrb)
        tvOrbState = findViewById(R.id.tvOrbState)
        tvSubtitleStatus = findViewById(R.id.tvSubtitleStatus)
        tvTelemetryLeft = findViewById(R.id.tvTelemetryLeft)
        tvTelemetryRight = findViewById(R.id.tvTelemetryRight)
        btnQuickVoice = findViewById(R.id.btnQuickVoice)
        btnHandsFreeToggle = findViewById(R.id.btnHandsFreeToggle)
        btnSettings = findViewById(R.id.btnSettings)
        btnVision = findViewById(R.id.btnVision)
        rvChat = findViewById(R.id.rvChat)
        etCommand = findViewById(R.id.etCommand)
        btnSend = findViewById(R.id.btnSend)
        btnMic = findViewById(R.id.btnMic)
        btnStopVoice = findViewById(R.id.btnStopVoice)
        quickChipsContainer = findViewById(R.id.quickChipsContainer)
    }

    private fun setupChatRecycler() {
        rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChat.adapter = chatAdapter
    }

    private fun setupQuickActionChips() {
        val chips = listOf(
            "👁 Vision" to "__VISION__",
            "☀️ Morning" to "good morning",
            "📚 Study" to "study mode",
            "🌙 Night" to "night mode",
            "🌤️ Weather" to "aaj ka weather batao",
            "📰 News" to "aaj ki taza news sunao",
            "🔦 Torch" to "torch toggle karo",
            "🎵 Music" to "play Arijit Singh song",
            "🗺️ Maps" to "navigate to nearest petrol pump"
        )
        quickChipsContainer.removeAllViews()
        for ((label, command) in chips) {
            val tv = TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 12f
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_pill_chip)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    if (command == "__VISION__") launchCameraVision("")
                    else sendTextToService(command)
                }
            }
            quickChipsContainer.addView(tv)
        }
    }

    private fun setupClickListeners() {
        val triggerMic: (View) -> Unit = {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestCorePermissionsIfNeeded()
                Toast.makeText(this, "Mic permission allow karo pehle", Toast.LENGTH_SHORT).show()
            } else {
                sendActionToService(ToofanService.ACTION_START_LISTEN)
            }
        }
        orbView.setOnClickListener(triggerMic)
        btnMic.setOnClickListener(triggerMic)

        btnVision.setOnClickListener { launchCameraVision(etCommand.text?.toString()?.trim() ?: "") }

        btnStopVoice.setOnClickListener { sendActionToService(ToofanService.ACTION_STOP_SPEAKING) }

        btnHandsFreeToggle.setOnClickListener {
            sendActionToService(ToofanService.ACTION_TOGGLE_HANDS_FREE)
        }

        btnQuickVoice.setOnClickListener {
            prefs.voiceGender = if (prefs.voiceGender == "female") "male" else "female"
            updateTopPillsAndTelemetry()
            sendActionToService(ToofanService.ACTION_REFRESH_VOICE)
            val label = if (prefs.voiceGender == "female") "Swara (Female HD)" else "Madhur (Male HD)"
            Toast.makeText(this, "Voice switched to $label", Toast.LENGTH_SHORT).show()
        }

        btnSettings.setOnClickListener { showControlCenterDialog() }
        btnSend.setOnClickListener { submitTypedCommand() }
        etCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitTypedCommand()
                true
            } else false
        }
    }

    private fun launchCameraVision(prompt: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), REQ_CORE_PERMS)
            Toast.makeText(this, "Camera permission allow karke dobara tap karo", Toast.LENGTH_SHORT).show()
            return
        }
        pendingVisionPrompt = prompt
        cameraVisionLauncher.launch(null)
    }

    private fun submitTypedCommand() {
        val text = etCommand.text?.toString()?.trim() ?: ""
        if (text.isEmpty()) return
        etCommand.setText("")
        sendTextToService(text)
    }

    private fun startToofanService() {
        val intent = Intent(this, ToofanService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    private fun sendActionToService(action: String) {
        val intent = Intent(this, ToofanService::class.java).apply { this.action = action }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    private fun sendTextToService(text: String) {
        val intent = Intent(this, ToofanService::class.java).apply {
            action = ToofanService.ACTION_PROCESS_TEXT
            putExtra(ToofanService.EXTRA_TEXT, text)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    private fun sendSpeakTextToService(text: String) {
        val intent = Intent(this, ToofanService::class.java).apply {
            action = ToofanService.ACTION_SPEAK_TEXT
            putExtra(ToofanService.EXTRA_TEXT, text)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    private fun requestCorePermissionsIfNeeded() {
        val needed = ArrayList<String>()
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        for (p in perms) {
            if (ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED) needed.add(p)
        }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQ_CORE_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        updateTopPillsAndTelemetry()
        if (prefs.handsFreeEnabled) sendActionToService(ToofanService.ACTION_RESUME_MIC)
    }

    private fun isBatteryUnrestricted(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun getBatteryPct(): Int {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val l = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val s = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (l >= 0 && s > 0) (l * 100 / s) else -1
    }

    private fun updateTopPillsAndTelemetry() {
        val isFemale = prefs.voiceGender == "female"
        btnQuickVoice.text = if (isFemale) "🎙 Swara" else "🎙 Madhur"

        val live = prefs.handsFreeEnabled
        btnHandsFreeToggle.text = if (live) "● LIVE" else "⏸ OFF"
        btnHandsFreeToggle.setTextColor(Color.parseColor(if (live) "#10B981" else "#F59E0B"))

        val hasContacts = ToofanContacts.hasReadPermission(this)
        val hasCall = ToofanContacts.hasCallPermission(this)
        val engine = if (prefs.useEdgeNeuralVoice) "Neural HD" else "System TTS"
        if (hasContacts && hasCall) {
            tvSubtitleStatus.text = "● $engine · Always-On Core Ready"
            tvSubtitleStatus.setTextColor(Color.parseColor("#10B981"))
        } else {
            tvSubtitleStatus.text = "● $engine · Tap ⚙ for Contacts/Calls"
            tvSubtitleStatus.setTextColor(Color.parseColor("#F59E0B"))
        }

        val bgState = if (live) "BG LISTEN: ON" else "BG LISTEN: PAUSED"
        val bat = getBatteryPct()
        val batStr = if (bat >= 0) "BAT $bat%" else "BAT --"
        tvTelemetryLeft.text = "$bgState  ·  $batStr  ·  VISION READY"
        tvTelemetryRight.text = if (isBatteryUnrestricted()) "BG OK" else "TAP ⚙ BG"
    }

    // --- ToofanBus Callbacks ---
    override fun onOrbStateChanged(state: OrbState, label: String) {
        orbView.setOrbState(state)
        tvOrbState.text = label
        btnStopVoice.visibility = if (state == OrbState.SPEAKING) View.VISIBLE else View.GONE
    }

    override fun onAudioLevel(rmsdB: Float) { orbView.setAudioLevel(rmsdB) }

    override fun onChatMessage(message: ChatMessage) {
        chatAdapter.addItem(message)
        rvChat.smoothScrollToPosition(chatAdapter.itemCount - 1)
    }

    override fun onVoiceMetaChanged(gender: String, engineName: String) { updateTopPillsAndTelemetry() }

    override fun onHandsFreeChanged(enabled: Boolean) { updateTopPillsAndTelemetry() }

    override fun onRequestCameraVision(prompt: String) { launchCameraVision(prompt) }

    // =========================================================================
    // DARK-GOLD GLASSMORPHIC CONTROL CENTER
    // =========================================================================
    private fun showControlCenterDialog() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val rootCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = makeRoundedBg("#0E0B14", "#44FFB703", 24f)
        }

        rootCard.addView(TextView(this).apply {
            text = "⚡ TOOFAN ULTRA CONTROL CENTER"
            setTextColor(Color.parseColor("#FFB703"))
            textSize = 15f
            paint.isFakeBoldText = true
            letterSpacing = 0.08f
        })
        rootCard.addView(TextView(this).apply {
            text = "Always-On Background Core · Vision AI · Private Contacts"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            setPadding(0, dp(2), 0, dp(12))
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(470))
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        rootCard.addView(scroll)

        // SECTION 1: HANDS-FREE & VOICE STUDIO
        val voiceCard = makeSectionCard("HANDS-FREE & VOICE STUDIO")
        val swHandsFree = Switch(this).apply {
            text = "Always-On Background Listening (Zero Tap)"
            isChecked = prefs.handsFreeEnabled
            setTextColor(Color.parseColor("#34D399"))
            textSize = 12.5f
            setPadding(0, dp(2), 0, dp(8))
        }
        voiceCard.addView(swHandsFree)

        var selectedGender = prefs.voiceGender
        val genderRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnMale = TextView(this).apply {
            text = "🎙 Madhur (Male)"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        }
        val btnFemale = TextView(this).apply {
            text = "🎙 Swara (Female)"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun refreshGenderPills() {
            val m = selectedGender == "male"
            btnMale.background = makeRoundedBg(if (m) "#FFB703" else "#1D192B", if (m) "#FFB703" else "#33FFFFFF", 50f)
            btnMale.setTextColor(if (m) Color.parseColor("#0A0810") else Color.parseColor("#E2E8F0"))
            btnFemale.background = makeRoundedBg(if (!m) "#FFB703" else "#1D192B", if (!m) "#FFB703" else "#33FFFFFF", 50f)
            btnFemale.setTextColor(if (!m) Color.parseColor("#0A0810") else Color.parseColor("#E2E8F0"))
        }
        btnMale.setOnClickListener { selectedGender = "male"; refreshGenderPills() }
        btnFemale.setOnClickListener { selectedGender = "female"; refreshGenderPills() }
        refreshGenderPills()
        genderRow.addView(btnMale)
        genderRow.addView(btnFemale)
        voiceCard.addView(genderRow)

        val swEdgeNeural = Switch(this).apply {
            text = "Microsoft Edge Neural HD (Auto-fallback offline)"
            isChecked = prefs.useEdgeNeuralVoice
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            setPadding(0, dp(10), 0, dp(4))
        }
        val swVoiceReply = Switch(this).apply {
            text = "Speak Replies Aloud"
            isChecked = prefs.voiceReplyEnabled
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            setPadding(0, dp(4), 0, 0)
        }
        voiceCard.addView(swEdgeNeural)
        voiceCard.addView(swVoiceReply)
        content.addView(voiceCard)

        // SECTION 2: PERMISSIONS & BACKGROUND SURVIVAL
        val permCard = makeSectionCard("PERMISSIONS & BACKGROUND ACCESS")

        val bgOk = isBatteryUnrestricted()
        permCard.addView(makePermRowButton(if (bgOk) "✓ Background Battery Unrestricted" else "Allow Unrestricted Background Battery", bgOk) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            dialog.dismiss()
        })

        val contactCount = ToofanContacts.getPhonebookCount(this)
        val contactsOk = ToofanContacts.hasReadPermission(this) && ToofanContacts.hasWritePermission(this)
        val contactsLabel = if (contactsOk) "✓ Contacts Granted ($contactCount phonebook contacts)" else "Enable Contacts (Read + Write)"
        permCard.addView(makePermRowButton(contactsLabel, contactsOk) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS), REQ_CORE_PERMS)
            dialog.dismiss()
        })

        val callOk = ToofanContacts.hasCallPermission(this)
        permCard.addView(makePermRowButton(if (callOk) "✓ Direct Phone Calls Granted" else "Enable Direct Phone Calls", callOk) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CALL_PHONE), REQ_CORE_PERMS)
            dialog.dismiss()
        })

        val brightOk = Settings.System.canWrite(this)
        permCard.addView(makePermRowButton(if (brightOk) "✓ Brightness Control Granted" else "Enable Brightness Control", brightOk) {
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            dialog.dismiss()
        })

        val overlayOk = Settings.canDrawOverlays(this)
        permCard.addView(makePermRowButton(if (overlayOk) "✓ Overlay (Background Launch) Granted" else "Enable Overlay Permission", overlayOk) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            dialog.dismiss()
        })
        content.addView(permCard)

        // SECTION 3: USER PROFILE
        val profileCard = makeSectionCard("USER PROFILE")
        val etName = makeStyledEdit("Your Name (e.g. Faran)", prefs.userName, false)
        val etCity = makeStyledEdit("Default City (e.g. Ambala)", prefs.defaultCity, false)
        profileCard.addView(etName)
        profileCard.addView(etCity)

        var selectedLang = prefs.replyLanguage
        val langRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, 0) }
        val langViews = ArrayList<Pair<String, TextView>>()
        fun refreshLangPills() {
            for ((code, tv) in langViews) {
                val active = code == selectedLang
                tv.background = makeRoundedBg(if (active) "#FFB703" else "#1D192B", if (active) "#FFB703" else "#33FFFFFF", 50f)
                tv.setTextColor(if (active) Color.parseColor("#0A0810") else Color.parseColor("#CBD5E1"))
            }
        }
        for ((code, label) in listOf("hinglish" to "Hinglish", "hindi" to "Hindi", "english" to "English")) {
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
                setOnClickListener { selectedLang = code; refreshLangPills() }
            }
            langViews.add(code to tv)
            langRow.addView(tv)
        }
        refreshLangPills()
        profileCard.addView(langRow)
        content.addView(profileCard)

        // SECTION 4: API KEYS VAULT
        val apiCard = makeSectionCard("AI BRAIN & VISION KEYS")
        val etGemini = makeStyledEdit("Gemini API Key (Brain + Camera Vision)", prefs.geminiApiKey, true)
        val etGroq = makeStyledEdit("Groq API Key (Backup)", prefs.groqApiKey, true)
        apiCard.addView(etGemini)
        apiCard.addView(etGroq)
        content.addView(apiCard)

        // SECTION 5: MEMORY
        val memCard = makeSectionCard("BRAIN MEMORY (${prefs.getMemories().size} FACTS · ${prefs.getShortcuts().size} SHORTCUTS)")
        memCard.addView(TextView(this).apply {
            text = "🗑 Clear Chat Conversation Memory"
            setTextColor(Color.parseColor("#FCA5A5"))
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = makeRoundedBg("#2A1215", "#55EF4444", 12f)
            setOnClickListener {
                ToofanBrain.clearMemory(this@MainActivity)
                ToofanBus.clearChatHistory()
                chatAdapter.setItems(emptyList())
                Toast.makeText(this@MainActivity, "Chat memory cleared", Toast.LENGTH_SHORT).show()
            }
        })
        content.addView(memCard)

        // FOOTER
        val footer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
        footer.addView(TextView(this).apply {
            text = "Close"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = makeRoundedBg("#1B1826", "#33FFFFFF", 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            setOnClickListener { dialog.dismiss() }
        })
        footer.addView(TextView(this).apply {
            text = "Save Settings"
            setTextColor(Color.parseColor("#0A0810"))
            textSize = 13.5f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = makeRoundedBg("#FFB703", "#FFB703", 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f)
            setOnClickListener {
                prefs.userName = etName.text.toString()
                prefs.defaultCity = etCity.text.toString()
                prefs.replyLanguage = selectedLang
                prefs.voiceGender = selectedGender
                prefs.handsFreeEnabled = swHandsFree.isChecked
                prefs.useEdgeNeuralVoice = swEdgeNeural.isChecked
                prefs.voiceReplyEnabled = swVoiceReply.isChecked
                prefs.geminiApiKey = etGemini.text.toString()
                prefs.groqApiKey = etGroq.text.toString()
                updateTopPillsAndTelemetry()
                sendActionToService(ToofanService.ACTION_REFRESH_VOICE)
                Toast.makeText(this@MainActivity, "Toofan Ultra settings saved!", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        })
        rootCard.addView(footer)

        dialog.setContentView(rootCard)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun makeSectionCard(title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(12))
        background = makeRoundedBg("#171422", "#26FFFFFF", 16f)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        addView(TextView(this@MainActivity).apply {
            text = title
            setTextColor(Color.parseColor("#FFB703"))
            textSize = 10.5f
            paint.isFakeBoldText = true
            letterSpacing = 0.08f
            setPadding(0, 0, 0, dp(8))
        })
    }

    private fun makeStyledEdit(hint: String, initial: String, isSecret: Boolean): EditText = EditText(this).apply {
        this.hint = hint
        setText(initial)
        setTextColor(Color.parseColor("#F8FAFC"))
        setHintTextColor(Color.parseColor("#64748B"))
        textSize = 13f
        inputType = if (isSecret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = makeRoundedBg("#0E0C16", "#2EFFFFFF", 10f)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
    }

    private fun makePermRowButton(label: String, granted: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(if (granted) Color.parseColor("#34D399") else Color.parseColor("#FBBF24"))
        textSize = 12f
        paint.isFakeBoldText = !granted
        setPadding(dp(12), dp(9), dp(12), dp(9))
        background = makeRoundedBg(if (granted) "#10241D" else "#241B0D", if (granted) "#4410B981" else "#66F59E0B", 10f)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) }
        setOnClickListener { onClick() }
    }

    private fun makeRoundedBg(fillHex: String, strokeHex: String, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        setColor(Color.parseColor(fillHex))
        setStroke(dp(1), Color.parseColor(strokeHex))
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    inner class ChatAdapter : RecyclerView.Adapter<ChatAdapter.Holder>() {
        private val items = ArrayList<ChatMessage>()
        fun setItems(list: List<ChatMessage>) { items.clear(); items.addAll(list); notifyDataSetChanged() }
        fun addItem(msg: ChatMessage) { items.add(msg); notifyItemInserted(items.size - 1) }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_chat_message, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val msg = items[position]
            holder.tvMessage.text = msg.text
            holder.tvTime.text = msg.timestamp
            when (msg.role) {
                MessageRole.USER -> {
                    holder.rowRoot.gravity = Gravity.END
                    holder.bubble.setBackgroundResource(R.drawable.bg_bubble_user)
                    holder.tvSender.text = prefs.userName.uppercase()
                    holder.tvSender.setTextColor(Color.parseColor("#FFB703"))
                    holder.tvSender.visibility = View.VISIBLE
                }
                MessageRole.AI -> {
                    holder.rowRoot.gravity = Gravity.START
                    holder.bubble.setBackgroundResource(R.drawable.bg_bubble_ai)
                    holder.tvSender.text = "TOOFAN ULTRA"
                    holder.tvSender.setTextColor(Color.parseColor("#00E5FF"))
                    holder.tvSender.visibility = View.VISIBLE
                }
                MessageRole.ACTION -> {
                    holder.rowRoot.gravity = Gravity.CENTER_HORIZONTAL
                    holder.bubble.setBackgroundResource(R.drawable.bg_bubble_action)
                    holder.tvSender.visibility = View.GONE
                }
            }
        }

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val rowRoot: LinearLayout = view.findViewById(R.id.rowRoot)
            val bubble: LinearLayout = view.findViewById(R.id.bubbleContainer)
            val tvSender: TextView = view.findViewById(R.id.tvSenderBadge)
            val tvMessage: TextView = view.findViewById(R.id.tvMessageText)
            val tvTime: TextView = view.findViewById(R.id.tvTimestamp)
        }
    }
}
