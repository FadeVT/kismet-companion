package com.fadevt.kismetcompanion.data

import com.fadevt.kismetcompanion.db.AppDatabase
import com.fadevt.kismetcompanion.db.KismetServerEntity
import kotlinx.coroutines.flow.Flow

class KismetServerRepository(private val db: AppDatabase) {

    fun observeAll(): Flow<List<KismetServerEntity>> = db.kismetServerDao().observeAll()

    suspend fun snapshot(): List<KismetServerEntity> = db.kismetServerDao().all()

    suspend fun save(
        label: String,
        host: String,
        port: Int,
        useTls: Boolean,
        apiKey: String,
    ): Long = db.kismetServerDao().insert(
        KismetServerEntity(
            label = label.trim(),
            host = host.trim(),
            port = port,
            useTls = useTls,
            apiKey = apiKey.trim(),
            createdAt = System.currentTimeMillis() / 1000,
        )
    )

    suspend fun update(
        id: Long,
        label: String,
        host: String,
        port: Int,
        useTls: Boolean,
        apiKey: String,
    ) = db.kismetServerDao().update(
        KismetServerEntity(
            id = id,
            label = label.trim(),
            host = host.trim(),
            port = port,
            useTls = useTls,
            apiKey = apiKey.trim(),
            createdAt = System.currentTimeMillis() / 1000,
        )
    )

    suspend fun delete(id: Long) = db.kismetServerDao().delete(id)
}
