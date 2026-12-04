package com.audiomaster.studio.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {

    @Query("SELECT * FROM audio_projects ORDER BY updatedAtMs DESC")
    fun observeAllProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM audio_projects WHERE id = :id LIMIT 1")
    suspend fun getProjectById(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: ProjectEntity)

    @Query("DELETE FROM audio_projects WHERE id = :id")
    suspend fun deleteProjectById(id: String)

    @Query("SELECT * FROM edit_history WHERE projectId = :projectId ORDER BY sequenceIndex ASC")
    suspend fun getHistoryForProject(projectId: String): List<EditHistoryEntity>

    @Query("DELETE FROM edit_history WHERE projectId = :projectId")
    suspend fun clearHistoryForProject(projectId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistoryEntries(entries: List<EditHistoryEntity>)

    @Transaction
    suspend fun replaceHistoryForProject(projectId: String, entries: List<EditHistoryEntity>) {
        clearHistoryForProject(projectId)
        if (entries.isNotEmpty()) {
            insertHistoryEntries(entries)
        }
    }
}
