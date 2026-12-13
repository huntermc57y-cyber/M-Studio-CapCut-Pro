package com.prince.mstudiopro

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

object SfxVaultManager {

    private fun getVaultDir(context: Context): File {
        val dir = File(context.filesDir, "sfx_vault")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun saveSfxToVault(context: Context, uri: Uri, customName: String): VaultSfxItem {
        val cleanName = customName.trim()
            .replace(Regex("[^a-zA-Z0-9_\\- ]"), "")
            .replace(" ", "_")
            .ifEmpty { "sfx_${System.currentTimeMillis()}" }

        val destFile = File(getVaultDir(context), "$cleanName.mp3")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        } ?: throw Exception("Failed to read audio file")

        return VaultSfxItem(cleanName, destFile.absolutePath)
    }

    fun getAllVaultItems(context: Context): List<VaultSfxItem> {
        val files = getVaultDir(context).listFiles() ?: return emptyList()
        return files.filter { it.isFile && it.length() > 0 }
            .sortedBy { it.nameWithoutExtension }
            .map { VaultSfxItem(it.nameWithoutExtension, it.absolutePath) }
    }

    fun getVaultFileByName(context: Context, name: String): File? {
        if (name.isBlank()) return null
        val target = name.substringBeforeLast(".").trim()
        val exact = File(getVaultDir(context), "$target.mp3")
        if (exact.exists()) return exact
        return getVaultDir(context).listFiles()?.firstOrNull {
            it.nameWithoutExtension.equals(target, ignoreCase = true) ||
            it.nameWithoutExtension.contains(target, ignoreCase = true)
        }
    }

    fun deleteVaultItem(context: Context, name: String) {
        val file = File(getVaultDir(context), "$name.mp3")
        if (file.exists()) file.delete()
    }
}
