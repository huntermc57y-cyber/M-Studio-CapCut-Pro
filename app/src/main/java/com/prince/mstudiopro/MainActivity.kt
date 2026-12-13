package com.prince.mstudiopro

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var videoView: VideoView
    private lateinit var emptyPlaceholder: LinearLayout
    private lateinit var processingOverlay: LinearLayout
    private lateinit var tvStatusOverlay: TextView
    private lateinit var tvTimeDisplay: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnResolutionTag: TextView
    private lateinit var tvMusicTrack: TextView
    private lateinit var tvVaultStatus: TextView
    private lateinit var tvTimelineEmpty: TextView
    private lateinit var timelineTrackContainer: LinearLayout
    private lateinit var clipInspectorBar: LinearLayout
    private lateinit var tvSelectedClipLabel: TextView
    private lateinit var btnClipFx: TextView
    private lateinit var btnClipSpeed: TextView
    private lateinit var btnClipVaultSfx: TextView
    private lateinit var geminiAiPanel: LinearLayout
    private lateinit var tvAttachedRefBadge: TextView
    private lateinit var etAiPrompt: EditText

    private var rawMainVideoUri: Uri? = null
    private var currentPreviewUri: Uri? = null
    private var selectedMusicUri: Uri? = null
    private val attachedRefUris = ArrayList<String>()
    private var currentAspectRatio = "ORIGINAL"

    private val interactiveClips = mutableListOf<EditClipPlan>()
    private var selectedClipIndex = -1
    private val availableEffects = listOf("none", "zoom_in", "shake", "flash", "zoom_shake", "dark_phonk")
    private val availableSpeeds = listOf(1.0f, 0.5f, 0.75f, 1.25f, 1.5f)
    private val availableRatios = listOf("ORIGINAL", "9:16", "16:9", "1:1")

    private val timerHandler = Handler(Looper.getMainLooper())

    private val pickMainVideo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            rawMainVideoUri = uri
            currentPreviewUri = uri
            emptyPlaceholder.visibility = View.GONE
            loadVideoIntoPlayer(uri)

            interactiveClips.clear()
            interactiveClips.add(EditClipPlan(0.0, 2.5, "none", 1.0f, "none", "", "Clip 1"))
            selectedClipIndex = 0
            refreshCapCutTimeline()
            updateClipInspector()
        }
    }

    private val pickMusic = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            selectedMusicUri = uri
            tvMusicTrack.text = "🎵 Audio Track Added ✔"
        }
    }

    private val pickRefMedia = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            attachedRefUris.clear()
            uris.take(2).forEach { attachedRefUris.add(it.toString()) }
            tvAttachedRefBadge.text = "${attachedRefUris.size} Ref Attached ✔"
        }
    }

    private val pickSfxForVault = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            askVaultSfxNameDialog(uri)
        }
    }

    private val voiceRecognizerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spokenText = matches?.firstOrNull() ?: ""
            if (spokenText.isNotEmpty()) {
                val existing = etAiPrompt.text.toString().trim()
                etAiPrompt.setText(if (existing.isEmpty()) spokenText else "$existing $spokenText")
                etAiPrompt.setSelection(etAiPrompt.text.length)
            }
        }
    }

    private val editReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            processingOverlay.visibility = View.GONE
            when (intent?.action) {
                "com.prince.mstudiopro.EDIT_COMPLETE" -> {
                    val outUriStr = intent.getStringExtra("OUTPUT_URI")
                    val planJson = intent.getStringExtra("PLAN_JSON")
                    if (outUriStr != null) {
                        val outUri = Uri.parse(outUriStr)
                        currentPreviewUri = outUri
                        loadVideoIntoPlayer(outUri)
                    }
                    if (!planJson.isNullOrEmpty()) {
                        loadClipsFromJson(planJson)
                    }
                    Toast.makeText(this@MainActivity, "Exported to Gallery!", Toast.LENGTH_LONG).show()
                }
                "com.prince.mstudiopro.EDIT_ERROR" -> {
                    val err = intent.getStringExtra("ERROR_MSG") ?: "Error occurred"
                    Toast.makeText(this@MainActivity, "Failed: $err", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        requestAppPermissions()
        setupListeners()
        refreshVaultStatusText()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent) {
        val resultUriStr = intent.getStringExtra("OPEN_RESULT_URI")
        if (!resultUriStr.isNullOrEmpty()) {
            val uri = Uri.parse(resultUriStr)
            currentPreviewUri = uri
            emptyPlaceholder.visibility = View.GONE
            loadVideoIntoPlayer(uri)
        }
    }

    private fun initViews() {
        videoView = findViewById(R.id.videoView)
        emptyPlaceholder = findViewById(R.id.emptyPlaceholder)
        processingOverlay = findViewById(R.id.processingOverlay)
        tvStatusOverlay = findViewById(R.id.tvStatusOverlay)
        tvTimeDisplay = findViewById(R.id.tvTimeDisplay)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnResolutionTag = findViewById(R.id.btnResolutionTag)
        tvMusicTrack = findViewById(R.id.tvMusicTrack)
        tvVaultStatus = findViewById(R.id.tvVaultStatus)
        tvTimelineEmpty = findViewById(R.id.tvTimelineEmpty)
        timelineTrackContainer = findViewById(R.id.timelineTrackContainer)
        clipInspectorBar = findViewById(R.id.clipInspectorBar)
        tvSelectedClipLabel = findViewById(R.id.tvSelectedClipLabel)
        btnClipFx = findViewById(R.id.btnClipFx)
        btnClipSpeed = findViewById(R.id.btnClipSpeed)
        btnClipVaultSfx = findViewById(R.id.btnClipVaultSfx)
        geminiAiPanel = findViewById(R.id.geminiAiPanel)
        tvAttachedRefBadge = findViewById(R.id.tvAttachedRefBadge)
        etAiPrompt = findViewById(R.id.etAiPrompt)
    }

    private fun setupListeners() {
        emptyPlaceholder.setOnClickListener { pickMainVideo.launch("video/*") }
        findViewById<TextView>(R.id.btnChangeVideo).setOnClickListener { pickMainVideo.launch("video/*") }
        findViewById<TextView>(R.id.btnCloseProject).setOnClickListener {
            rawMainVideoUri = null
            currentPreviewUri = null
            interactiveClips.clear()
            selectedClipIndex = -1
            emptyPlaceholder.visibility = View.VISIBLE
            refreshCapCutTimeline()
            updateClipInspector()
        }

        findViewById<TextView>(R.id.btnApiKey).setOnClickListener { showApiKeyDialog() }
        btnResolutionTag.setOnClickListener {
            btnResolutionTag.text = if (btnResolutionTag.text.contains("1080P")) "720P ▾" else "1080P ▾"
        }

        // Music & SFX Vault Strips
        findViewById<LinearLayout>(R.id.btnSelectMusic).setOnClickListener { showAudioMenuDialog() }
        findViewById<LinearLayout>(R.id.btnOpenVaultStrip).setOnClickListener { showSfxVaultDialog() }

        // Play / Pause
        btnPlayPause.setOnClickListener {
            if (currentPreviewUri == null) return@setOnClickListener
            if (videoView.isPlaying) {
                videoView.pause()
                btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
            } else {
                videoView.start()
                btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
                startTimeUpdater()
            }
        }

        // Export Button
        findViewById<Button>(R.id.btnExport).setOnClickListener {
            if (rawMainVideoUri == null || interactiveClips.isEmpty()) {
                Toast.makeText(this, "Select a video first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startEditingService(useManualPlan = true)
        }

        // Bottom CapCut Toolbar Dock
        findViewById<TextView>(R.id.dockSplit).setOnClickListener { splitAtCurrentPlayhead() }
        findViewById<TextView>(R.id.dockAudio).setOnClickListener { showAudioMenuDialog() }
        findViewById<TextView>(R.id.dockEffects).setOnClickListener { cycleSelectedClipEffect() }
        findViewById<TextView>(R.id.dockFilters).setOnClickListener {
            if (selectedClipIndex in interactiveClips.indices) {
                interactiveClips[selectedClipIndex].effect = "dark_phonk"
                refreshCapCutTimeline()
                updateClipInspector()
                Toast.makeText(this, "Dark Phonk Filter Applied", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<TextView>(R.id.dockSpeed).setOnClickListener { cycleSelectedClipSpeed() }
        findViewById<TextView>(R.id.dockVault).setOnClickListener { showSfxVaultDialog() }
        findViewById<TextView>(R.id.dockRatio).setOnClickListener {
            val nextIdx = (availableRatios.indexOf(currentAspectRatio) + 1) % availableRatios.size
            currentAspectRatio = availableRatios[nextIdx]
            Toast.makeText(this, "Aspect Ratio: $currentAspectRatio", Toast.LENGTH_SHORT).show()
        }

        // Open / Close Gemini AI Director Panel
        findViewById<TextView>(R.id.dockAiEdit).setOnClickListener {
            geminiAiPanel.visibility = if (geminiAiPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        findViewById<TextView>(R.id.btnCloseAiPanel).setOnClickListener {
            geminiAiPanel.visibility = View.GONE
        }

        // Gemini Chat Bar Controls: [+] Attach | [Mic] Voice | [Send]
        findViewById<TextView>(R.id.btnAttachMedia).setOnClickListener {
            pickRefMedia.launch("*/*")
        }
        findViewById<TextView>(R.id.btnVoiceMic).setOnClickListener {
            startVoiceInput()
        }
        findViewById<TextView>(R.id.btnSendToGemini).setOnClickListener {
            startEditingService(useManualPlan = false)
        }

        // Clip Inspector Controls
        btnClipFx.setOnClickListener { cycleSelectedClipEffect() }
        btnClipSpeed.setOnClickListener { cycleSelectedClipSpeed() }
        btnClipVaultSfx.setOnClickListener { assignVaultSfxToSelectedClip() }
        findViewById<TextView>(R.id.btnClipDelete).setOnClickListener {
            if (selectedClipIndex in interactiveClips.indices) {
                interactiveClips.removeAt(selectedClipIndex)
                selectedClipIndex = if (interactiveClips.isNotEmpty()) 0 else -1
                refreshCapCutTimeline()
                updateClipInspector()
            }
        }
    }

    private fun startVoiceInput() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "बोलो क्या एडिट करना है...")
            }
            voiceRecognizerLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Voice input not supported on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun splitAtCurrentPlayhead() {
        if (rawMainVideoUri == null) {
            Toast.makeText(this, "Load a video first", Toast.LENGTH_SHORT).show()
            return
        }
        val currentSec = videoView.currentPosition / 1000.0
        interactiveClips.add(EditClipPlan(currentSec, currentSec + 1.5, "zoom_shake", 1.0f, "none", "", "Split"))
        selectedClipIndex = interactiveClips.lastIndex
        refreshCapCutTimeline()
        updateClipInspector()
    }

    private fun cycleSelectedClipEffect() {
        if (selectedClipIndex !in interactiveClips.indices) {
            Toast.makeText(this, "Tap a clip on timeline first", Toast.LENGTH_SHORT).show()
            return
        }
        val clip = interactiveClips[selectedClipIndex]
        val nextIdx = (availableEffects.indexOf(clip.effect) + 1) % availableEffects.size
        clip.effect = availableEffects[nextIdx]
        refreshCapCutTimeline()
        updateClipInspector()
    }

    private fun cycleSelectedClipSpeed() {
        if (selectedClipIndex !in interactiveClips.indices) return
        val clip = interactiveClips[selectedClipIndex]
        val nextIdx = (availableSpeeds.indexOf(clip.speed) + 1) % availableSpeeds.size
        clip.speed = availableSpeeds[nextIdx]
        refreshCapCutTimeline()
        updateClipInspector()
    }

    private fun assignVaultSfxToSelectedClip() {
        if (selectedClipIndex !in interactiveClips.indices) return
        val items = SfxVaultManager.getAllVaultItems(this)
        if (items.isEmpty()) {
            Toast.makeText(this, "SFX गोदाम खाली है! पहले SFX डालें", Toast.LENGTH_SHORT).show()
            showSfxVaultDialog()
            return
        }
        val names = (listOf("None (Remove SFX)") + items.map { it.name }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select SFX from गोदाम (Vault)")
            .setItems(names) { _, which ->
                interactiveClips[selectedClipIndex].vaultSfxName = if (which == 0) "" else items[which - 1].name
                refreshCapCutTimeline()
                updateClipInspector()
            }
            .show()
    }

    private fun showAudioMenuDialog() {
        val options = arrayOf(
            "🎵 Pick Song / Phonk from Phone",
            "🔍 Search Song Name (Find & Download)"
        )
        AlertDialog.Builder(this)
            .setTitle("Audio & BGM")
            .setItems(options) { _, which ->
                if (which == 0) {
                    pickMusic.launch("audio/*")
                } else {
                    val input = EditText(this).apply { hint = "Song name or paste share link..." }
                    AlertDialog.Builder(this)
                        .setTitle("Song Finder")
                        .setMessage("Enter song name or paste link to search MP3:")
                        .setView(input)
                        .setPositiveButton("Search") { _, _ ->
                            val q = Uri.encode("${input.text} mp3 audio")
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")))
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .show()
    }

    private fun showSfxVaultDialog() {
        val items = SfxVaultManager.getAllVaultItems(this)
        val displayList = if (items.isEmpty()) {
            arrayOf("📦 गोदाम अभी खाली है — नीचे '+ Add SFX' दबाएं")
        } else {
            items.map { "🔊 ${it.name}.mp3   (Tap to Delete)" }.toTypedArray()
        }

        AlertDialog.Builder(this)
            .setTitle("📦 SFX गोदाम (Gemini Asset Vault)")
            .setItems(displayList) { _, which ->
                if (items.isNotEmpty()) {
                    val target = items[which].name
                    SfxVaultManager.deleteVaultItem(this, target)
                    refreshVaultStatusText()
                    Toast.makeText(this, "Removed $target from Vault", Toast.LENGTH_SHORT).show()
                }
            }
            .setPositiveButton("+ Add SFX to गोदाम") { _, _ ->
                pickSfxForVault.launch("audio/*")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun askVaultSfxNameDialog(uri: Uri) {
        val input = EditText(this).apply {
            hint = "Name (e.g. punch, sharingan, whoosh, click)"
            setPadding(40, 30, 40, 30)
        }
        AlertDialog.Builder(this)
            .setTitle("Name this SFX")
            .setMessage("Gemini will pick it by this name when editing:")
            .setView(input)
            .setPositiveButton("Save to गोदाम") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "sfx_${System.currentTimeMillis() % 1000}" }
                val saved = SfxVaultManager.saveSfxToVault(this, uri, name)
                refreshVaultStatusText()
                Toast.makeText(this, "Saved '${saved.name}' to गोदाम ✔", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshVaultStatusText() {
        val count = SfxVaultManager.getAllVaultItems(this).size
        tvVaultStatus.text = if (count == 0) {
            "📦 SFX गोदाम (Vault): Empty — Tap to add SFX"
        } else {
            val names = SfxVaultManager.getAllVaultItems(this).take(4).joinToString(", ") { it.name }
            "📦 SFX गोदाम ($count Ready): $names"
        }
    }

    private fun loadVideoIntoPlayer(uri: Uri) {
        videoView.setVideoURI(uri)
        videoView.setOnPreparedListener { mp ->
            mp.isLooping = true
            videoView.start()
            btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
            startTimeUpdater()
        }
    }

    private fun loadClipsFromJson(jsonStr: String) {
        interactiveClips.clear()
        val arr = JSONArray(jsonStr)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            interactiveClips.add(
                EditClipPlan(
                    startSec = o.getDouble("start"),
                    endSec = o.getDouble("end"),
                    effect = o.optString("effect", "none"),
                    speed = o.optDouble("speed", 1.0).toFloat(),
                    vaultSfxName = o.optString("vault_sfx", ""),
                    reason = o.optString("reason", "Cut")
                )
            )
        }
        selectedClipIndex = if (interactiveClips.isNotEmpty()) 0 else -1
        refreshCapCutTimeline()
        updateClipInspector()
    }

    private fun refreshCapCutTimeline() {
        timelineTrackContainer.removeAllViews()
        if (interactiveClips.isEmpty()) {
            timelineTrackContainer.addView(tvTimelineEmpty)
            return
        }

        interactiveClips.forEachIndexed { i, clip ->
            val isSelected = (i == selectedClipIndex)
            val clipBox = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(145, 50)
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(if (isSelected) Color.parseColor("#004D59") else Color.parseColor("#1D2230"))
                setPadding(10, 0, 10, 0)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    selectedClipIndex = i
                    refreshCapCutTimeline()
                    updateClipInspector()
                }
            }

            val sfxTag = if (clip.vaultSfxName.isNotEmpty()) " 🔊${clip.vaultSfxName}" else ""
            val topLine = TextView(this).apply {
                text = String.format(Locale.US, "%.1f-%.1fs (%sx)", clip.startSec, clip.endSec, clip.speed)
                setTextColor(Color.WHITE)
                textSize = 10f
                maxLines = 1
            }

            val botLine = TextView(this).apply {
                text = "${clip.effect.uppercase(Locale.US)}$sfxTag"
                setTextColor(if (isSelected) Color.parseColor("#00E5FF") else Color.parseColor("#FFD54F"))
                textSize = 9f
                maxLines = 1
            }

            clipBox.addView(topLine)
            clipBox.addView(botLine)
            timelineTrackContainer.addView(clipBox)

            // CapCut white transition square between clips
            if (i < interactiveClips.lastIndex) {
                val transBtn = TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(22, 22).apply {
                        marginStart = 3
                        marginEnd = 3
                    }
                    text = "⧓"
                    textSize = 11f
                    setTextColor(Color.BLACK)
                    setBackgroundColor(Color.WHITE)
                    gravity = Gravity.CENTER
                }
                timelineTrackContainer.addView(transBtn)
            }
        }
    }

    private fun updateClipInspector() {
        if (selectedClipIndex !in interactiveClips.indices) {
            clipInspectorBar.visibility = View.GONE
            return
        }
        val clip = interactiveClips[selectedClipIndex]
        clipInspectorBar.visibility = View.VISIBLE
        tvSelectedClipLabel.text = "Clip #${selectedClipIndex + 1}"
        btnClipFx.text = "FX: ${clip.effect.uppercase(Locale.US)}"
        btnClipSpeed.text = "${clip.speed}x"
        btnClipVaultSfx.text = if (clip.vaultSfxName.isEmpty()) "📦 SFX" else "🔊 ${clip.vaultSfxName}"
    }

    private fun startEditingService(useManualPlan: Boolean) {
        val uri = rawMainVideoUri
        if (uri == null) {
            Toast.makeText(this, "Tap 'New project' to select a video first", Toast.LENGTH_SHORT).show()
            return
        }

        val prefs = getSharedPreferences("m_studio_capcut_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "") ?: ""
        if (!useManualPlan && apiKey.isEmpty()) {
            Toast.makeText(this, "Tap '🔑 Key' at top right first", Toast.LENGTH_LONG).show()
            showApiKeyDialog()
            return
        }

        val prompt = etAiPrompt.text.toString().trim().ifEmpty {
            "High-energy Phonk beat-sync edit with fast millisecond cuts, zoom_shake, flash drops, and matching SFX from vault."
        }

        geminiAiPanel.visibility = View.GONE
        processingOverlay.visibility = View.VISIBLE
        tvStatusOverlay.text = if (useManualPlan) {
            "Exporting ${btnResolutionTag.text.toString().replace(" ▾", "")} Video..."
        } else {
            "Gemini AI Watching Video & Syncing Beats..."
        }

        val serviceIntent = Intent(this, AutoEditService::class.java).apply {
            putExtra("VIDEO_URI", uri.toString())
            putExtra("MUSIC_URI", selectedMusicUri?.toString())
            putStringArrayListExtra("REF_URIS", attachedRefUris)
            putExtra("PROMPT", prompt)
            putExtra("API_KEY", apiKey)
            putExtra("ASPECT_RATIO", currentAspectRatio)
            if (useManualPlan) {
                putExtra("MANUAL_PLAN_JSON", serializeCurrentClips())
            }
        }
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun serializeCurrentClips(): String {
        val arr = JSONArray()
        for (c in interactiveClips) {
            arr.put(JSONObject().apply {
                put("start", c.startSec)
                put("end", c.endSec)
                put("effect", c.effect)
                put("speed", c.speed)
                put("vault_sfx", c.vaultSfxName)
                put("reason",
                     c.reason)
            })
        }
        return arr.toString()
    }

    private fun showApiKeyDialog() {
        val prefs = getSharedPreferences("m_studio_capcut_prefs", Context.MODE_PRIVATE)
        val input = EditText(this).apply {
            hint = "Paste Gemini API Key (AIza...)"
            setText(prefs.getString("gemini_api_key", ""))
            setPadding(40, 30, 40, 30)
        }

        AlertDialog.Builder(this)
            .setTitle("Gemini API Key")
            .setMessage("Paste your free Google AI Studio key.")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("gemini_api_key", input.text.toString().trim()).apply()
                Toast.makeText(this, "API Key Saved ✔", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startTimeUpdater() {
        timerHandler.removeCallbacksAndMessages(null)
        timerHandler.post(object : Runnable {
            override fun run() {
                if (currentPreviewUri != null && videoView.isPlaying) {
                    tvTimeDisplay.text = "${formatMs(videoView.currentPosition)} / ${formatMs(videoView.duration)}"
                    timerHandler.postDelayed(this, 400)
                }
            }
        })
    }

    private fun formatMs(ms: Int): String {
        val totalSec = ms / 1000
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", min, sec)
    }

    private fun requestAppPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.READ_MEDIA_IMAGES)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 200)
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter().apply {
            addAction("com.prince.mstudiopro.EDIT_COMPLETE")
            addAction("com.prince.mstudiopro.EDIT_ERROR")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(editReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(editReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(editReceiver)
        timerHandler.removeCallbacksAndMessages(null)
    }
}
