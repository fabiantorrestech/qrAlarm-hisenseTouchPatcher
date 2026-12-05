package com.sweak.qralarm.core.storage.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.sweak.qralarm.core.storage.database.model.AlarmEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AlarmsDao {

    @Upsert
    suspend fun upsertAlarm(alarmEntity: AlarmEntity): Long

    // E-ink fork: one column only, so a row read earlier can't be written back over a ring start:
    @Query("UPDATE alarm SET isAlarmRunning = :running WHERE alarmId = :alarmId")
    suspend fun setAlarmRunning(alarmId: Long, running: Boolean)

    @Query("SELECT * FROM alarm")
    fun getAllAlarms(): Flow<List<AlarmEntity>>

    @Query("SELECT * FROM alarm WHERE alarmId = :alarmId")
    fun getAlarm(alarmId: Long): Flow<AlarmEntity?>

    @Query("DELETE FROM alarm WHERE alarmId = :alarmId")
    suspend fun deleteAlarm(alarmId: Long)

    @Query("DELETE FROM alarm")
    suspend fun deleteAllAlarms()

    @Query("SELECT alarmId FROM alarm")
    suspend fun getAllAlarmIds(): List<Long>
}