package com.fadevt.kismetcompanion.data

import com.fadevt.kismetcompanion.db.AppDatabase
import com.fadevt.kismetcompanion.db.SessionEntity

class SessionRepository(private val db: AppDatabase) {

    suspend fun start(kismetHost: String?): Long {
        return db.sessionDao().insert(
            SessionEntity(
                startedAt = System.currentTimeMillis() / 1000,
                endedAt = null,
                label = null,
                kismetHost = kismetHost,
            )
        )
    }

    suspend fun end(sessionId: Long) {
        db.sessionDao().end(sessionId, System.currentTimeMillis() / 1000)
    }
}
