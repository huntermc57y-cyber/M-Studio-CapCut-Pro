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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var homeScreenContainer: LinearLayout
    private lateinit var editorScreenContainer: LinearLayout
    private lateinit var savedProjectsListContainer: LinearLayout
    private lateinit var tvProjectCount: TextView
    private lateinit var tvEditorProjectTitle: TextView

    private lateinit var videoView: VideoView
    private lateinit var processingOverlay: LinearLayout
    private lateinit var tvStatusOverlay: TextView
    private lateinit var tvTimeDisplay: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnResolutionTag: TextView
    private lateinit var tvMusicTrack: TextView
    private lateinit var tvVaultStatus: TextView
    private lateinit var timelineTrackContainer: LinearLayout
    private lateinit var clipInspectorBar: LinearLayout
    private lateinit var tvSelectedClipLabel: TextView
    private lateinit var btnClipFx: TextView
    private lateinit var btnClipSpeed: TextView
    private lateinit var btnClipVaultSfx: TextView
    private lateinit var geminiAiPanel: LinearLayout
    private lateinit var tvAttachedRefBadge: TextView
    private lateinit var etAiPrompt: EditText

    private var activeProject: SavedProject? = null
    private var currentPreviewUri: Uri? = null
    private val attachedRefUris = ArrayList<String>()
    private var selectedClipIndex = -1

    private val availableEffects = listOf("none", "zoom_in", "shake", "flash", "zoom_shake", "dark_phonk")
    private val availableSpeeds = listOf(1.0f, 0.5f, 0.75f, 1.25f, 1.5f)
    private val availableRatios = listOf("ORIGINAL", "9:16", "16:9", "1:1")
    private val timerHandler = Handler(Looper.getMainLooper())

    private val pickMainVideo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val copiedVideoPath = ProjectManager.copyMediaToProjectStorage(this, uri, "vid")
                val id = "proj_${System.currentTimeMillis()}"
                val title = "Project ${SimpleDateFormat("dd MMM HH:mm", Locale.US).format(Date())}"
                val newProj = SavedProject(
                    id = id,
                    title = title,
                    videoPath = copiedVideoPath,
                    musicPath = null,
                    aspectRatio = "ORIGINAL",
                    updatedAt = System.currentTimeMillis(),
                    clips = mutableListOf(EditClipPlan(0.0, 2.5, "none", 1.0f, "none", "", "Clip 1"))
                )
                ProjectManager.saveProject(this, newProj)
                openProjectInEditor(newProj)
            } catch (e: Exception) {
                Toast.makeText(this, "Error loading video: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val pickMusic = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val proj = activeProject ?: return@registerForActivityResult
        if (uri != null) {
            try {
                val copiedMusicPath = ProjectManager.copyMediaToProjectStorage(this, uri, "bgm")
                val updated = proj.copy(musicPath = copiedMusicPath, updatedAt = System.currentTimeMillis())
                activeProject = updated
                ProjectManager.saveProject(this, updated)
                tvMusicTrack.text = "🎵  Audio Track Added ✔"
            } catch (e: Exception) {
                Toast.makeText(this, "Audio error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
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
        if (uri != null) askVaultSfxNameDialog(uri)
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
                        autoSaveCurrentProject()
                    }
                    Toast.makeText(this@MainActivity, "Exported & Saved!", Toast.LENGTH_LONG).show()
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
        refreshHomeProjectsList()
        refreshVaultStatusText()
    }

    private fun initViews() {
        homeScreenContainer = findViewById(R.id.homeScreenContainer)
        editorScreenContainer = findViewById(R.id.editorScreenContainer)
        savedProjectsListContainer = findViewById(R.id.savedProjectsListContainer)
        tvProjectCount = findViewById(R.id.tvProjectCount)
        tvEditorProjectTitle = findViewById(R.id.tvEditorProjectTitle)

        videoView = findViewById(R.id.videoView)
        processingOverlay = findViewById(R.id.processingOverlay)
        tvStatusOverlay = findViewById(R.id.tvStatusOverlay)
        tvTimeDisplay = findViewById(R.id.tvTimeDisplay)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnResolutionTag = findViewById(R.id.btnResolutionTag)
        tvMusicTrack = findViewById(R.id.tvMusicTrack)
        tvVaultStatus = findViewById(R.id.tvVaultStatus)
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

    private fun refreshHomeProjectsList() {
        val projects = ProjectManager.loadAllProjects(this)
        tvProjectCount.text = "${projects.size} projects"
        savedProjectsListContainer.removeAllViews()

        if (projects.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "No saved projects yet.\nTap '+ New project' above to start editing."
                setTextColor(Color.parseColor("#607D8B"))
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, 80, 0, 0)
            }
            savedProjectsListContainer.addView(emptyTv)
            return
        }

        for (proj in projects) {
            val row = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14 }
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_pill_button)
                setPadding(16, 16, 16, 16)
                setOnClickListener { openProjectInEditor(proj) }
            }

            val thumbView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(120, 120)
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#1D2230"))
                val bmp = ProjectManager.extractThumbnailAt(proj.videoPath, 0.2)
                if (bmp != null) setImageBitmap(bmp)
            }

            val infoCol = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = 20
                }
                orientation = LinearLayout.VERTICAL
            }

            val titleTv = TextView(this).apply {
                text = proj.title
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }

            val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).format(Date(proj.updatedAt))
            val subTv = TextView(this).apply {
                text = "$dateStr  •  ${proj.clips.size} clips"
                setTextColor(Color.parseColor("#90A4AE"))
                textSize = 11f
            }

            infoCol.addView(titleTv)
            infoCol.addView(subTv)

            val delBtn = TextView(this).apply {
                text = "🗑️"
                textSize = 16f
                setPadding(16, 16, 16, 16)
                setOnClickListener {
                    ProjectManager.deleteProject(this@MainActivity, proj.id)
                    refreshHomeProjectsList()
                }
            }

            row.addView(thumbView)
            row.addView(infoCol)
            row.addView(delBtn)
            savedProjectsListContainer.addView(row)
        }
    }

    private fun openProjectInEditor(project: SavedProject) {
        activeProject = project
        homeScreenContainer.visibility = View.GONE
        editorScreenContainer.visibility = View.VISIBLE
        tvEditorProjectTitle.text = project.title
        tvMusicTrack.text = if (!project.musicPath.isNullOrEmpty()) "🎵  Audio Track Saved ✔" else "🎵  + Add audio"

        val vidUri = Uri.fromFile(File(project.videoPath))
        currentPreviewUri = vidUri
        loadVideoIntoPlayer(vidUri)

        selectedClipIndex = if (project.clips.isNotEmpty()) 0 else -1
        refreshCapCutFilmstripTimeline()
        updateClipInspector()
    }

    private fun autoSaveCurrentProject() {
        val proj = activeProject ?: return
        val updated = proj.copy(updatedAt = System.currentTimeMillis())
        activeProject = updated
        ProjectManager.saveProject(this, updated)
    }
        private fun setupListeners() {
        // Home Screen Buttons
        findViewById<LinearLayout>(R.id.btnCreateNewProject).setOnClickListener {
            pickMainVideo.launch("video/*")
        }
        findViewById<TextView>(R.id.btnHomeApiKey).setOnClickListener { showApiKeyDialog() }
        findViewById<TextView>(R.id.btnHomeVault).setOnClickListener { showSfxVaultDialog() }

        // Editor Top Bar: X (Save & Return to Home Screen)
        findViewById<TextView>(R.id.btnCloseProject).setOnClickListener {
            autoSaveCurrentProject()
            if (videoView.isPlaying) videoView.pause()
            editorScreenContainer.visibility = View.GONE
            homeScreenContainer.visibility = View.VISIBLE
            refreshHomeProjectsList()
            Toast.makeText(this, "Project Saved ✔", Toast.LENGTH_SHORT).show()
        }

        findViewById<TextView>(R.id.btnApiKey).setOnClickListener { showApiKeyDialog() }
        btnResolutionTag.setOnClickListener {
            btnResolutionTag.text = if (btnResolutionTag.text.contains("1080P")) "720P ▾" else "1080P ▾"
        }

        // Music & SFX Vault Tracks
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
        findViewById<TextView>(R.id.btnExport).setOnClickListener {
            startEditingService(useManualPlan = true)
        }

        // Bottom CapCut Toolbar Dock
        findViewById<TextView>(R.id.dockSplit).setOnClickListener { splitAtCurrentPlayhead() }
        findViewById<TextView>(R.id.dockAudio).setOnClickListener { showAudioMenuDialog() }
        findViewById<TextView>(R.id.dockEffects).setOnClickListener { cycleSelectedClipEffect() }
        findViewById<TextView>(R.id.dockFilters).setOnClickListener {
            val clips = activeProject?.clips ?: return@setOnClickListener
            if (selectedClipIndex in clips.indices) {
                clips[selectedClipIndex].effect = "dark_phonk"
                autoSaveCurrentProject()
                refreshCapCutFilmstripTimeline()
                updateClipInspector()
                Toast.makeText(this, "Dark Phonk Filter Applied", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<TextView>(R.id.dockSpeed).setOnClickListener { cycleSelectedClipSpeed() }
        findViewById<TextView>(R.id.dockVault).setOnClickListener { showSfxVaultDialog() }
        findViewById<TextView>(R.id.dockRatio).setOnClickListener {
            val proj = activeProject ?: return@setOnClickListener
            val nextIdx = (availableRatios.indexOf(proj.aspectRatio) + 1) % availableRatios.size
            val newRatio = availableRatios[nextIdx]
            activeProject = proj.copy(aspectRatio = newRatio)
            autoSaveCurrentProject()
            Toast.makeText(this, "Ratio: $newRatio", Toast.LENGTH_SHORT).show()
        }

        // Open / Close Gemini AI Director Panel
        findViewById<TextView>(R.id.dockAiEdit).setOnClickListener {
            geminiAiPanel.visibility = if (geminiAiPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        findViewById<TextView>(R.id.btnCloseAiPanel).setOnClickListener {
            geminiAiPanel.visibility = View.GONE
        }

        // Gemini Chat Bar: [+] Attach | [Mic] Voice | [Send]
        findViewById<TextView>(R.id.btnAttachMedia).setOnClickListener { pickRefMedia.launch("*/*") }
        findViewById<TextView>(R.id.btnVoiceMic).setOnClickListener { startVoiceInput() }
        findViewById<TextView>(R.id.btnSendToGemini).setOnClickListener {
            startEditingService(useManualPlan = false)
        }

        // Clip Inspector Controls
        btnClipFx.setOnClickListener { cycleSelectedClipEffect() }
        btnClipSpeed.setOnClickListener { cycleSelectedClipSpeed() }
        btnClipVaultSfx.setOnClickListener { assignVaultSfxToSelectedClip() }
        findViewById<TextView>(R.id.btnClipDelete).setOnClickListener {
            val clips = activeProject?.clips ?: return@setOnClickListener
            if (selectedClipIndex in clips.indices) {
                clips.removeAt(selectedClipIndex)
                selectedClipIndex = if (clips.isNotEmpty()) 0 else -1
                autoSaveCurrentProject()
                refreshCapCutFilmstripTimeline()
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
        } catch (_: Exception) {
            Toast.makeText(this, "Voice input unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun splitAtCurrentPlayhead() {
        val clips = activeProject?.clips ?: return
        val currentSec = videoView.currentPosition / 1000.0
        clips.add(EditClipPlan(currentSec, currentSec + 1.5, "zoom_shake", 1.0f, "none", "", "Split"))
        selectedClipIndex = clips.lastIndex
        autoSaveCurrentProject()
        refreshCapCutFilmstripTimeline()
        updateClipInspector()
    }

    private fun cycleSelectedClipEffect() {
        val clips = activeProject?.clips ?: return
        if (selectedClipIndex !in clips.indices) return
        val clip = clips[selectedClipIndex]
        val nextIdx = (availableEffects.indexOf(clip.effect) + 1) % availableEffects.size
        clip.effect = availableEffects[nextIdx]
        autoSaveCurrentProject()
        refreshCapCutFilmstripTimeline()
        updateClipInspector()
    }

    private fun cycleSelectedClipSpeed() {
        val clips = activeProject?.clips ?: return
        if (selectedClipIndex !in clips.indices) return
        val clip = clips[selectedClipIndex]
        val nextIdx = (availableSpeeds.indexOf(clip.speed) + 1) % availableSpeeds.size
        clip.speed = availableSpeeds[nextIdx]
        autoSaveCurrentProject()
        refreshCapCutFilmstripTimeline()
        updateClipInspector()
    }

    private fun assignVaultSfxToSelectedClip() {
        val clips = activeProject?.clips ?: return
        if (selectedClipIndex !in clips.indices) return
        val items = SfxVaultManager.getAllVaultItems(this)
        if (items.isEmpty()) {
            showSfxVaultDialog()
            return
        }
        val names = (listOf("None (Remove SFX)") + items.map { it.name }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select SFX from गोदाम")
            .setItems(names) { _, which ->
                clips[selectedClipIndex].vaultSfxName = if (which == 0) "" else items[which - 1].name
                autoSaveCurrentProject()
                refreshCapCutFilmstripTimeline()
                updateClipInspector()
            }
            .show()
    }

    private fun showAudioMenuDialog() {
        val options = arrayOf("🎵 Pick Song / Phonk from Phone", "🔍 Search Song Name")
        AlertDialog.Builder(this)
            .setTitle("Audio & BGM")
            .setItems(options) { _, which ->
                if (which == 0) {
                    pickMusic.launch("audio/*")
                } else {
                    val input = EditText(this).apply { hint = "Song name..." }
                    AlertDialog.Builder(this)
                        .setTitle("Song Finder")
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
            .setTitle("📦 SFX गोदाम (Vault)")
            .setItems(displayList) { _, which ->
                if (items.isNotEmpty()) {
                    SfxVaultManager.deleteVaultItem(this, items[which].name)
                    refreshVaultStatusText()
                }
            }
            .setPositiveButton("+ Add SFX") { _, _ -> pickSfxForVault.launch("audio/*") }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun askVaultSfxNameDialog(uri: Uri) {
        val input = EditText(this).apply { hint = "e.g. punch, sharingan, whoosh" }
        AlertDialog.Builder(this)
            .setTitle("Name this SFX")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "sfx_${System.currentTimeMillis() % 1000}" }
                SfxVaultManager.saveSfxToVault(this, uri, name)
                refreshVaultStatusText()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshVaultStatusText() {
        val items = SfxVaultManager.getAllVaultItems(this)
        tvVaultStatus.text = if (items.isEmpty()) {
            "📦  SFX गोदाम (Empty — Tap to add)"
        } else {
            "📦  SFX गोदाम (${items.size}): ${items.take(3).joinToString(", ") { it.name }}"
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
        val clips = activeProject?.clips ?: return
        clips.clear()
        val arr = JSONArray(jsonStr)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            clips.add(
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
        selectedClipIndex = if (clips.isNotEmpty()) 0 else -1
        refreshCapCutFilmstripTimeline()
        updateClipInspector()
    }

    private fun refreshCapCutFilmstripTimeline() {
        timelineTrackContainer.removeAllViews()
        val proj = activeProject ?: return
        val clips = proj.clips

        clips.forEachIndexed { i, clip ->
            val isSelected = (i == selectedClipIndex)
            val clipFrame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(150, 56)
                setBackgroundColor(if (isSelected) Color.WHITE else Color.parseColor("#2A3040"))
                setPadding(if (isSelected) 3 else 1, if (isSelected) 3 else 1, if (isSelected) 3 else 1, if (isSelected) 3 else 1)
                setOnClickListener {
                    selectedClipIndex = i
                    refreshCapCutFilmstripTimeline()
                    updateClipInspector()
                }
            }

            // Real Video Frame Thumbnail inside Timeline Strip
            val thumbImg = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                val bmp = ProjectManager.extractThumbnailAt(proj.videoPath, clip.startSec)
                if (bmp != null) setImageBitmap(bmp) else setBackgroundColor(Color.parseColor("#1D2230"))
            }

            val badgeOverlay = TextView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                )
                setBackgroundColor(Color.parseColor("#99000000"))
                val sfxBadge = if (clip.vaultSfxName.isNotEmpty()) " 🔊${clip.vaultSfxName}" else ""
                text = " ${clip.speed}x • ${clip.effect}$sfxBadge"
                setTextColor(Color.WHITE)
                textSize = 9f
                maxLines = 1
            }

            clipFrame.addView(thumbImg)
            clipFrame.addView(badgeOverlay)
            timelineTrackContainer.addView(clipFrame)

            // CapCut White Transition Box between Clips
            if (i < clips.lastIndex) {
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
        val clips = activeProject?.clips
        if (clips == null || selectedClipIndex !in clips.indices) {
            clipInspectorBar.visibility = View.GONE
            return
        }
        val clip = clips[selectedClipIndex]
        clipInspectorBar.visibility = View.VISIBLE
        tvSelectedClipLabel.text = "Clip #${selectedClipIndex + 1}"
        btnClipFx.text = "FX: ${clip.effect.uppercase(Locale.US)}"
        btnClipSpeed.text = "${clip.speed}x"
        btnClipVaultSfx.text = if (clip.vaultSfxName.isEmpty()) "📦 SFX" else "🔊 ${clip.vaultSfxName}"
    }

    private fun startEditingService(useManualPlan: Boolean) {
        val proj = activeProject ?: return
        val prefs = getSharedPreferences("m_studio_capcut_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "") ?: ""
        if (!useManualPlan && apiKey.isEmpty()) {
            Toast.makeText(this, "Tap '🔑 Key' first", Toast.LENGTH_LONG).show()
            showApiKeyDialog()
            return
        }

        val prompt = etAiPrompt.text.toString().trim().ifEmpty {
            "High-energy beat-sync edit with fast cuts, zoom_shake, flash drops, and matching SFX from vault."
        }

        geminiAiPanel.visibility = View.GONE
        processingOverlay.visibility = View.VISIBLE
        tvStatusOverlay.text = if (useManualPlan) "Exporting Video..." else "Gemini AI Directing..."

        val serviceIntent = Intent(this, AutoEditService::class.java).apply {
            putExtra("VIDEO_PATH", proj.videoPath)
            putExtra("MUSIC_PATH", proj.musicPath)
            putStringArrayListExtra("REF_URIS", attachedRefUris)
            putExtra("PROMPT", prompt)
            putExtra("API_KEY", apiKey)
            putExtra("ASPECT_RATIO", proj.aspectRatio)
            if (useManualPlan) {
                putExtra("MANUAL_PLAN_JSON", serializeCurrentClips())
            }
        }
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun serializeCurrentClips(): String {
        val arr = JSONArray()
        val clips = activeProject?.clips ?: return "[]"
        for (c in clips) {
            arr.put(JSONObject().apply {
                put("start", c.startSec)
                put("end", c.endSec)
                put("effect", c.effect)
                put("speed", c.speed)
                put("vault_sfx", c.vaultSfxName)
                put("reason", c.reason)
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
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("gemini_api_key", input.text.toString().trim()).apply()
                Toast.makeText(this, "Key Saved ✔", Toast.LENGTH_SHORT).show()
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
        return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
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
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 200)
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
        autoSaveCurrentProject()
        unregisterReceiver(editReceiver)
        timerHandler.removeCallbacksAndMessages(null)
    }
}
