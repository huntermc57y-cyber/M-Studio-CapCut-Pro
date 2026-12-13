package com.prince.mstudiopro

data class EditClipPlan(
    var startSec: Double,
    var endSec: Double,
    var effect: String = "none",
    var speed: Float = 1.0f,
    var transition: String = "none",
    var vaultSfxName: String = "",
    var reason: String = "Clip"
)

data class VaultSfxItem(
    val name: String,
    val filePath: String
)

data class SavedProject(
    val id: String,
    val title: String,
    val videoPath: String,
    val musicPath: String?,
    val aspectRatio: String,
    val updatedAt: Long,
    val clips: MutableList<EditClipPlan>
)
