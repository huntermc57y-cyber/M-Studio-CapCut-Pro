package com.prince.mstudiopro

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

class AutoEditService : Service() {

    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private val CHANNEL_ID = "m_studio_capcut_pro"

    private val client = OkHttpClient.Builder()
        .connectTimeout(90, TimeUnit.SECONDS)
        .readTimeout(240, TimeUnit.SECONDS)
        .writeTimeout(240, TimeUnit.SECONDS)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val videoUriStr = intent?.getStringExtra("VIDEO_URI") ?: return START_NOT_STICKY
        val musicUriStr = intent.getStringExtra("MUSIC_URI")
        val refUriList = intent.getStringArrayListExtra("REF_URIS") ?: arrayListOf()
        val userPrompt = intent.getStringExtra("PROMPT") ?: "High-energy beat-sync edit"
        val apiKey = intent.getStringExtra("API_KEY") ?: ""
        val manualPlanJson = intent.getStringExtra("MANUAL_PLAN_JSON")
        val aspectRatio = intent.getStringExtra("ASPECT_RATIO") ?: "ORIGINAL"

        startForeground(101, buildProgressNotification("Preparing project..."))

        serviceScope.launch {
            try {
                val workDir = File(cacheDir, "capcut_pro_${System.currentTimeMillis()}").apply { mkdirs() }
                val rawVideoFile = copyUriToFile(Uri.parse(videoUriStr), File(workDir, "raw_input.mp4"))
                val musicFile = musicUriStr?.let { copyUriToFile(Uri.parse(it), File(workDir, "bgm.mp3")) }

                val vaultItems = SfxVaultManager.getAllVaultItems(this@AutoEditService)
                val vaultNamesList = vaultItems.map { it.name }

                val clipPlans: List<EditClipPlan> = if (!manualPlanJson.isNullOrEmpty()) {
                    updateProgress("Exporting your timeline...")
                    parseClipPlanJson(manualPlanJson)
                } else {
                    updateProgress("Creating fast proxy for Gemini...")
                    val fastProxy = createFastProxyVideo(rawVideoFile, workDir)

                    updateProgress("Uploading video to Gemini...")
                    val mainFileUri = uploadToGeminiFiles(fastProxy, "video/mp4", apiKey)

                    val refGeminiUris = mutableListOf<Pair<String, String>>()
                    refUriList.take(2).forEachIndexed { idx, rUriStr ->
                        val rUri = Uri.parse(rUriStr)
                        val mime = contentResolver.getType(rUri) ?: "image/jpeg"
                        if (mime.startsWith("video")) {
                            updateProgress("Uploading style video ${idx + 1}...")
                            val rFile = copyUriToFile(rUri, File(workDir, "ref_$idx.mp4"))
                            val rProxy = createFastProxyVideo(rFile, workDir, "ref_proxy_$idx.mp4")
                            refGeminiUris.add(Pair(uploadToGeminiFiles(rProxy, "video/mp4", apiKey), "video/mp4"))
                        } else {
                            updateProgress("Uploading style image ${idx + 1}...")
                            val rFile = copyUriToFile(rUri, File(workDir, "ref_$idx.jpg"))
                            refGeminiUris.add(Pair(uploadToGeminiFiles(rFile, mime, apiKey), mime))
                        }
                    }

                    val musicGeminiUri = if (musicFile != null) {
                        updateProgress("Analyzing audio beats...")
                        uploadToGeminiFiles(musicFile, "audio/mpeg", apiKey)
                    } else null

                    updateProgress("Gemini directing cuts, FX & SFX Vault...")
                    val aiJson = requestGeminiDirectorPlan(
                        mainVideoUri = mainFileUri,
                        refMediaList = refGeminiUris,
                        musicUri = musicGeminiUri,
                        vaultSfxNames = vaultNamesList,
                        prompt = userPrompt,
                        apiKey = apiKey
                    )
                    parseClipPlanJson(aiJson)
                }

                updateProgress("Rendering ${clipPlans.size} clips in HD...")
                val finalRenderedFile = renderTimelineWithFfmpeg(
                    rawVideo = rawVideoFile,
                    musicFile = musicFile,
                    plans = clipPlans,
                    aspectRatio = aspectRatio,
                    workDir = workDir
                )

                val savedUri = saveVideoToGallery(finalRenderedFile)
                showCompletionNotification(savedUri)

                val doneIntent = Intent("com.prince.mstudiopro.EDIT_COMPLETE").apply {
                    setPackage(packageName)
                    putExtra("OUTPUT_URI", savedUri.toString())
                    putExtra("PLAN_JSON", plansToJson(clipPlans))
                }
                sendBroadcast(doneIntent)

                workDir.deleteRecursively()
                stopSelf()
            } catch (e: Exception) {
                e.printStackTrace()
                val errMsg = e.message ?: "Error occurred"
                showErrorNotification(errMsg)
                val errIntent = Intent("com.prince.mstudiopro.EDIT_ERROR").apply {
                    setPackage(packageName)
                    putExtra("ERROR_MSG", errMsg)
                }
                sendBroadcast(errIntent)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun createFastProxyVideo(input: File, workDir: File, outName: String = "proxy.mp4"): File {
        val out = File(workDir, outName)
        val cmd = "-y -i \"${input.absolutePath}\" -vf \"scale=480:-2,fps=24\" -c:v libx264 -preset ultrafast -crf 30 -an \"${out.absolutePath}\""
        val session = FFmpegKit.execute(cmd)
        return if (ReturnCode.isSuccess(session.returnCode) && out.exists() && out.length() > 1000) out else input
    }

    private fun copyUriToFile(uri: Uri, destFile: File): File {
        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output -> input.copyTo(output) }
        } ?: throw Exception("Cannot read selected file")
        return destFile
    }

    private fun uploadToGeminiFiles(file: File, mimeType: String, apiKey: String): String {
        val uploadUrl = "https://generativelanguage.googleapis.com/upload/v1beta/files?uploadType=multipart&key=$apiKey"
        val metadataJson = """{"file": {"display_name": "${file.name}"}}"""

        val requestBody = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(
                Headers.headersOf("Content-Type", "application/json; charset=UTF-8"),
                metadataJson.toRequestBody("application/json".toMediaType())
            )
            .addPart(
                Headers.headersOf("Content-Type", mimeType),
                file.asRequestBody(mimeType.toMediaType())
            )
            .build()

        val request = Request.Builder().url(uploadUrl).post(requestBody).build()
        val response = client.newCall(request).execute()
        val respStr = response.body?.string() ?: ""

        if (!response.isSuccessful) {
            throw Exception("Upload Error (${response.code}): ${respStr.take(100)}")
        }

        val fileObj = JSONObject(respStr).getJSONObject("file")
        val fileUri = fileObj.getString("uri")
        val fileName = fileObj.getString("name")

        var state = fileObj.optString("state", "PROCESSING")
        var retries = 0
        while (state == "PROCESSING" && retries < 30) {
            Thread.sleep(2000)
            val checkReq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/$fileName?key=$apiKey")
                .get()
                .build()
            val checkResp = client.newCall(checkReq).execute()
            val checkStr = checkResp.body?.string() ?: "{}"
            state = JSONObject(checkStr).optString("state", "ACTIVE")
            retries++
        }
        return fileUri
    }

    private fun requestGeminiDirectorPlan(
        mainVideoUri: String,
        refMediaList: List<Pair<String, String>>,
        musicUri: String?,
        vaultSfxNames: List<String>,
        prompt: String,
        apiKey: String
    ): String {
        val modelsToTry = listOf(
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-2.0-flash-lite",
            "gemini-1.5-flash-latest"
        )

        val partsArray = JSONArray()
        partsArray.put(JSONObject().apply {
            put("file_data", JSONObject().apply {
                put("mime_type", "video/mp4")
                put("file_uri", mainVideoUri)
            })
        })

        for ((rUri, rMime) in refMediaList) {
            partsArray.put(JSONObject().apply {
                put("file_data", JSONObject().apply {
                    put("mime_type", rMime)
                    put("file_uri", rUri)
                })
            })
        }

        if (musicUri != null) {
            partsArray.put(JSONObject().apply {
                put("file_data", JSONObject().apply {
                    put("mime_type", "audio/mpeg")
                    put("file_uri", musicUri)
                })
            })
        }

        val vaultListText = if (vaultSfxNames.isEmpty()) "None" else vaultSfxNames.joinToString(", ")

        val directorPrompt = """
            You are an expert CapCut Pro & Phonk/Anime/Gaming video editor.
            Understand the user's Hindi/Hinglish/English instruction carefully: "$prompt".
            Analyze the video action and audio beats, then generate 6 to 12 tight millisecond cuts.
            Available SFX files inside user's SFX Vault (Godam): [$vaultListText].
            When a punch, hit, eye zoom, click, or transition occurs, pick the matching SFX name from the Vault list above (or "" if none fits).
            Return ONLY a valid JSON array (no markdown) where each item is:
            {"start": 0.00, "end": 1.45, "effect": "zoom_shake", "speed": 1.0, "vault_sfx": "punch", "reason": "Beat drop"}
            Allowed effects: "zoom_in", "shake", "flash", "zoom_shake", "dark_phonk", "none".
            Allowed speed: 0.5 (slow-mo) to 1.5 (fast).
        """.trimIndent()

        partsArray.put(JSONObject().apply { put("text", directorPrompt) })

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply { put("parts", partsArray) }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.35)
                put("response_mime_type", "application/json")
            })
        }

        var lastError = "Model unavailable"
        for (model in modelsToTry) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val resp = client.newCall(req).execute()
            val bodyStr = resp.body?.string() ?: ""

            if (resp.isSuccessful) {
                val text = JSONObject(bodyStr)
                    .getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                return text.replace("```json", "").replace("```", "").trim()
            } else {
                lastError = "$model (${resp.code})"
                if (resp.code != 404) {
                    throw Exception("Gemini Error (${resp.code}): ${bodyStr.take(100)}")
                }
            }
        }
        throw Exception("Gemini Error: $lastError")
    }

    private fun parseClipPlanJson(jsonStr: String): List<EditClipPlan> {
        val list = mutableListOf<EditClipPlan>()
        val clean = jsonStr.substringAfter("[").substringBeforeLast("]")
        val arr = JSONArray("[$clean]")
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val s = obj.optDouble("start", 0.0)
            val e = obj.optDouble("end", s + 1.2)
            if (e > s + 0.12) {
                list.add(
                    EditClipPlan(
                        startSec = s,
                        endSec = e,
                        effect = obj.optString("effect", "zoom_in"),
                        speed = obj.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                        vaultSfxName = obj.optString("vault_sfx", ""),
                        reason = obj.optString("reason", "Cut")
                    )
                )
            }
        }
        if (list.isEmpty()) {
            list.add(EditClipPlan(0.0, 2.0, "zoom_shake", 1.0f, "", "Intro"))
        }
        return list
    }

    private fun renderTimelineWithFfmpeg(
        rawVideo: File,
        musicFile: File?,
        plans: List<EditClipPlan>,
        aspectRatio: String,
        workDir: File
    ): File {
        val clipFiles = mutableListOf<File>()
        val scheduledSfxList = mutableListOf<Pair<File, Long>>()
        var accumulatedTimelineMs = 0L

        val ratioFilter = when (aspectRatio) {
            "9:16" -> "crop=ih*9/16:ih:(iw-ih*9/16)/2:0"
            "16:9" -> "crop=iw:iw*9/16:0:(ih-iw*9/16)/2"
            "1:1" -> "crop=min(iw\\,ih):min(iw\\,ih):(iw-min(iw\\,ih))/2:(ih-min(iw\\,ih))/2"
            else -> ""
        }

        plans.forEachIndexed { index, plan ->
            val rawDur = plan.endSec - plan.startSec
            val outClip = File(workDir, "seg_$index.mp4")

            val filters = mutableListOf<String>()
            if (ratioFilter.isNotEmpty()) filters.add(ratioFilter)
            val fx = buildVideoFilter(plan.effect)
            if (fx.isNotEmpty()) filters.add(fx)
            if (plan.speed != 1.0f) {
                val pts = String.format(Locale.US, "%.2f", 1.0f / plan.speed)
                filters.add("setpts=$pts*PTS")
            }
            filters.add("fps=30")

            val vfChain = filters.joinToString(",")
            val startFmt = String.format(Locale.US, "%.3f", plan.startSec)
            val durFmt = String.format(Locale.US, "%.3f", rawDur)

            val cmd = "-y -ss $startFmt -t $durFmt -i \"${rawVideo.absolutePath}\" -vf \"$vfChain\" -c:v libx264 -preset ultrafast -crf 23 -an \"${outClip.absolutePath}\""
            val session = FFmpegKit.execute(cmd)

            if (ReturnCode.isSuccess(session.returnCode) && outClip.exists()) {
                clipFiles.add(outClip)
                val sfxFile = SfxVaultManager.getVaultFileByName(this, plan.vaultSfxName)
                if (sfxFile != null && sfxFile.exists()) {
                    scheduledSfxList.add(Pair(sfxFile, accumulatedTimelineMs))
                }
                val actualClipMs = ((rawDur / plan.speed) * 1000).toLong()
                accumulatedTimelineMs += actualClipMs
            }
        }

        if (clipFiles.isEmpty()) throw Exception("Failed to render clips")

        val listFile = File(workDir, "concat.txt")
        listFile.writeText(clipFiles.joinToString("\n") { "file '${it.absolutePath}'" })

        val mergedSilent = File(workDir, "merged_silent.mp4")
        FFmpegKit.execute("-y -f concat -safe 0 -i \"${listFile.absolutePath}\" -c copy \"${mergedSilent.absolutePath}\"")

        val outputFile = File(workDir, "CapCut_Pro_Final.mp4")
        val activeSfx = scheduledSfxList.take(10)

        if (musicFile != null && activeSfx.isNotEmpty()) {
            val inputs = StringBuilder("-y -i \"${mergedSilent.absolutePath}\" -i \"${musicFile.absolutePath}\" ")
            val filterComplex = StringBuilder("[1:a]volume=0.85[bgm];")
            val mixLabels = StringBuilder("[bgm]")

            activeSfx.forEachIndexed { idx, (sfxFile, delayMs) ->
                inputs.append("-i \"${sfxFile.absolutePath}\" ")
                val inputIdx = idx + 2
                filterComplex.append("[$inputIdx:a]adelay=${delayMs}|${delayMs},volume=1.35[sfx$idx];")
                mixLabels.append("[sfx$idx]")
            }

            val total = activeSfx.size + 1
            filterComplex.append("${mixLabels}amix=inputs=$total:duration=first:dropout_transition=0[aout]")
            FFmpegKit.execute("$inputs -filter_complex \"$filterComplex\" -map 0:v -map \"[aout]\" -c:v copy -c:a aac -shortest \"${outputFile.absolutePath}\"")
        } else if (musicFile != null) {
            FFmpegKit.execute("-y -i \"${mergedSilent.absolutePath}\" -i \"${musicFile.absolutePath}\" -map 0:v -map 1:a -c:v copy -c:a aac -shortest \"${outputFile.absolutePath}\"")
        } else if (activeSfx.isNotEmpty()) {
            val inputs = StringBuilder("-y -i \"${mergedSilent.absolutePath}\" ")
            val filterComplex = StringBuilder()
            val mixLabels = StringBuilder()

            activeSfx.forEachIndexed { idx, (sfxFile, delayMs) ->
                inputs.append("-i \"${sfxFile.absolutePath}\" ")
                val inputIdx = idx + 1
                filterComplex.append("[$inputIdx:a]adelay=${delayMs}|${delayMs},volume=1.35[sfx$idx];")
                mixLabels.append("[sfx$idx]")
            }

            filterComplex.append("${mixLabels}amix=inputs=${activeSfx.size}:duration=longest[aout]")
            FFmpegKit.execute("$inputs -filter_complex \"$filterComplex\" -map 0:v -map \"[aout]\" -c:v copy -c:a aac -shortest \"${outputFile.absolutePath}\"")
        } else {
            mergedSilent.copyTo(outputFile, overwrite = true)
        }

        return outputFile
    }

    private fun buildVideoFilter(effect: String): String {
        return when (effect) {
            "zoom_in" -> "zoompan=z='min(zoom+0.015,1.35)':d=1:x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':s=1280x720"
            "shake" -> "crop=iw*0.90:ih*0.90:(iw*0.05)*sin(n*1.8):(ih*0.05)*cos(n*2.2)"
            "flash" -> "eq=brightness='if(lt(n,4),0.55,0.0)':contrast=1.25"
            "zoom_shake" -> "crop=iw*0.86:ih*0.86:(iw*0.07)*sin(n*2.0):(ih*0.07)*cos(n*2.4),eq=contrast=1.2"
            "dark_phonk" -> "eq=contrast=1.35:saturation=0.75:brightness=-0.05"
            else -> ""
        }
    }

    private fun saveVideoToGallery(file: File): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "M_Studio_CapCut_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/M-Studio-Pro")
            }
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("Failed to save to gallery")

        contentResolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { input -> input.copyTo(out) }
        }
        return uri
    }

    private fun plansToJson(plans: List<EditClipPlan>): String {
        val arr = JSONArray()
        for (p in plans) {
            arr.put(JSONObject().apply {
                put("start", p.startSec)
                put("end", p.endSec)
                put("effect", p.effect)
                put("speed", p.speed)
                put("vault_sfx", p.vaultSfxName)
                put("reason", p.reason)
            })
        }
        return arr.toString()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "M Studio Pro Editor",
                NotificationManager.IMPORTANCE_HIGH
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(text: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("M • STUDIO PRO")
            .setContentText(text)
            .setOngoing(true)
            .build()

    private fun updateProgress(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(101, buildProgressNotification(text))
    }

    private fun showCompletionNotification(outputUri: Uri) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("OPEN_RESULT_URI", outputUri.toString())
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Export Complete (1080P)")
            .setContentText("Tap to preview or tap timeline clips to edit.")
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(102, notification)
    }

    private fun showErrorNotification(msg: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Edit Failed")
            .setContentText(msg)
            .setAutoCancel(true)
            .build()

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(103, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceJob.cancel()
    }
}
