package com.audiomaster.studio.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "audio_projects")
data class ProjectEntity(
    @PrimaryKey
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val durationMs: Long,
    val sampleRate: Int,
    val bitDepth: Int,
    val channels: Int,
    val sourceWavPath: String,
    val albumArtPath: String?,
    val integratedLufs: Float,
    val truePeakDbtp: Float,
    val waveformPeaksCsv: String,
    val timelineJson: String,
    val dspChainJson: String
)

@Entity(
    tableName = "edit_history",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class EditHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val projectId: String,
    val sequenceIndex: Int,
    val actionLabel: String,
    val timelineJson: String,
    val dspChainJson: String,
    val timestampMs: Long
)
