package com.panel.app.data.local.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.panel.app.data.model.PanelInstance
import kotlinx.coroutines.flow.Flow

@Dao
interface PanelDao {
    @Transaction
    suspend fun replaceAllTransactional(panels: List<PanelInstance>) {
        insertAll(panels)
    }

    @Query("SELECT * FROM panel_instances")
    fun getAllPanels(): Flow<List<PanelInstance>>

    @Query("SELECT * FROM panel_instances")
    suspend fun getAllPanelsOnce(): List<PanelInstance>

    @Query("SELECT * FROM panel_instances WHERE id = :id LIMIT 1")
    suspend fun getPanelById(id: String): PanelInstance?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPanel(panel: PanelInstance)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(panels: List<PanelInstance>)

    @Update
    suspend fun updatePanel(panel: PanelInstance)

    @Delete
    suspend fun deletePanel(panel: PanelInstance)

    @Query("DELETE FROM panel_instances WHERE id = :id")
    suspend fun deleteById(id: String)
}
