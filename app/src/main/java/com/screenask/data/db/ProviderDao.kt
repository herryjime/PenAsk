package com.screenask.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * 供应商与模型配置数据访问接口
 */
@Dao
interface ProviderDao {

    @Transaction
    @Query("SELECT * FROM providers ORDER BY sortOrder ASC, id ASC")
    fun observeProvidersWithModels(): Flow<List<ProviderWithModels>>

    @Transaction
    @Query("SELECT * FROM providers ORDER BY sortOrder ASC, id ASC")
    suspend fun getProvidersWithModelsOnce(): List<ProviderWithModels>

    @Query("SELECT * FROM providers WHERE id = :providerId LIMIT 1")
    suspend fun getProviderById(providerId: Long): ProviderEntity?

    @Query("SELECT * FROM models WHERE id = :modelDbId LIMIT 1")
    suspend fun getModelById(modelDbId: Long): ModelEntity?

    @Query("SELECT COUNT(*) FROM providers")
    suspend fun countProviders(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProvider(provider: ProviderEntity): Long

    @Update
    suspend fun updateProvider(provider: ProviderEntity)

    @Delete
    suspend fun deleteProvider(provider: ProviderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertModel(model: ModelEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertModels(models: List<ModelEntity>)

    @Update
    suspend fun updateModel(model: ModelEntity)

    @Delete
    suspend fun deleteModel(model: ModelEntity)
}
