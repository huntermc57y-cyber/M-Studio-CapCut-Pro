package com.prince.mstudiopro

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

object ProjectManager {

    private fun getProjectsDir(context: Context): File {
        val dir = File(context.filesDir, "saved_projects")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun copyMediaToProjectStorage(context: Context, uri: Uri, prefix: String): String {
        val dest = File(getProjectsDir(context), "${prefix}_${System.currentTimeMillis()}.mp4")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        } ?: throw Exception("Unable to read media")
        return dest.absolutePath
    }

    fun saveProject(context: Context, project: SavedProject) {
        val file = File(getProjectsDir(context), "${project.id}.json")
        val json = JSONObject().apply {
            put("id", project.id)
            put("title", project.title)
            put("videoPath", project.videoPath)
            put("musicPath", project.musicPath ?: "")
            put("aspectRatio", project.aspectRatio)
            put("updatedAt", project.updatedAt)
            val arr = JSONArray()
            for (c in project.clips) {
                arr.put(JSONObject().apply {
                    put("start", c.startSec)
                    put("end", c.endSec)
                    put("effect", c.effect)
                    put("speed", c.speed)
                    put("transition", c.transition)
                    put("vault_sfx", c.vaultSfxName)
                    put("reason", c.reason)
                })
            }
            put("clips", arr)
        }
        file.writeText(json.toString())
    }

    fun loadAllProjects(context: Context): List<SavedProject> {
        val files = getProjectsDir(context).listFiles { f -> f.extension == "json" } ?: return emptyList()
        val list = mutableListOf<SavedProject>()
        for (f in files) {
            try {
                val obj = JSONObject(f.readText())
                val videoPath = obj.getString("videoPath")
                if (!File(videoPath).exists()) continue
                val arr = obj.getJSONArray("clips")
                val clips = mutableListOf<EditClipPlan>()
                for (i in 0 until arr.length()) {
                    val c = arr.getJSONObject(i)
                    clips.add(
                        EditClipPlan(
                            startSec = c.getDouble("start"),
                            endSec = c.getDouble("end"),
                            effect = c.optString("effect", "none"),
                            speed = c.optDouble("speed", 1.0).toFloat(),
                            transition = c.optString("transition", "none"),
                            vaultSfxName = c.optString("vault_sfx", ""),
                            reason = c.optString("reason", "Clip")
                        )
                    )
                }
                val mPath = obj.optString("musicPath", "")
                list.add(
                    SavedProject(
                        id = obj.getString("id"),
                        title = obj.getString("title"),
                        videoPath = videoPath,
                        musicPath = mPath.ifEmpty { null },
                        aspectRatio = obj.optString("aspectRatio", "ORIGINAL"),
                        updatedAt = obj.optLong("updatedAt", f.lastModified()),
                        clips = clips
                    )
                )
            } catch (_: Exception) { }
        }
        return list.sortedByDescending { it.updatedAt }
    }

    fun deleteProject(context: Context, projectId: String) {
        val jsonFile = File(getProjectsDir(context), "$projectId.json")
        if (jsonFile.exists()) {
            try {
                val obj = JSONObject(jsonFile.readText())
                val vPath = obj.optString("videoPath", "")
                if (vPath.isNotEmpty()) File(vPath).delete()
            } catch (_: Exception) { }
            jsonFile.delete()
        }
    }

    fun extractThumbnailAt(videoPath: String, timeSec: Double): Bitmap? {
        return try {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(videoPath)
            val bmp = retriever.getFrameAtTime((timeSec * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            retriever.release()
            bmp
        } catch (_: Exception) {
            null
        }
    }
}
