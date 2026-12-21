package app.drainwise.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import app.drainwise.domain.LevelSample
import app.drainwise.domain.Session
import app.drainwise.domain.SessionType
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "sessions", indices = [Index("startMillis")])
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val startMillis: Long,
    val startLevel: Int,
    val startChargeUah: Long?,
    val endMillis: Long?,
    val endLevel: Int?,
    val endChargeUah: Long?,
    val screenOnMs: Long?,
)

/** One row per battery % change (or plug change), tagged with its session and the screen-on time so far. */
@Entity(tableName = "samples", indices = [Index("atMillis"), Index("sessionId")])
data class SampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val atMillis: Long,
    val level: Int,
    val plugged: Boolean,
    val screenOnMs: Long,
    val currentRaw: Long?,
    val chargeUah: Long?,
    val tempDeciC: Int?,
    val voltageMv: Int?,
)

@Entity(tableName = "screen_events", indices = [Index("atMillis")])
data class ScreenEventEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val atMillis: Long, val screenOn: Boolean)

@Entity(tableName = "control_log")
data class ControlEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val atMillis: Long,
    val pkg: String,
    val kind: String,
    val active: Boolean,
)

@Entity(tableName = "alert_state")
data class AlertStateEntity(@PrimaryKey val alertKey: String, val lastAlertMillis: Long)

fun SessionEntity.toDomain() = Session(
    id, SessionType.valueOf(kind), startMillis, startLevel, startChargeUah, endMillis, endLevel, endChargeUah, screenOnMs,
)

fun Session.toEntity() = SessionEntity(
    id, type.name, startMillis, startLevel, startChargeUah, endMillis, endLevel, endChargeUah, screenOnMs,
)

fun SampleEntity.toDomain() = LevelSample(atMillis, level, plugged, screenOnMs)

@Dao
interface LedgerDao {
    @Query("SELECT * FROM sessions WHERE endMillis IS NULL ORDER BY startMillis DESC LIMIT 1")
    suspend fun openSession(): SessionEntity?

    /** The last battery run, finished or not. */
    @Query("SELECT * FROM sessions WHERE kind = 'DISCHARGE' ORDER BY startMillis DESC LIMIT 1")
    suspend fun lastRun(): SessionEntity?

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun session(id: Long): SessionEntity?

    @Query("SELECT * FROM sessions ORDER BY startMillis DESC")
    fun sessionsFlow(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY startMillis")
    suspend fun allSessions(): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE kind = :kind AND (endMillis IS NULL OR endMillis >= :since) ORDER BY startMillis")
    suspend fun sessionsSince(kind: String, since: Long): List<SessionEntity>

    @Insert suspend fun insertSession(s: SessionEntity): Long
    @Update suspend fun updateSession(s: SessionEntity)

    @Insert suspend fun insertSamples(list: List<SampleEntity>)

    @Query("SELECT * FROM samples WHERE sessionId = :sessionId ORDER BY atMillis")
    suspend fun samplesForSession(sessionId: Long): List<SampleEntity>

    @Query("SELECT * FROM samples WHERE atMillis BETWEEN :from AND :to ORDER BY atMillis")
    suspend fun samples(from: Long, to: Long): List<SampleEntity>

    @Query("SELECT * FROM samples WHERE atMillis >= :from ORDER BY atMillis")
    fun samplesFlow(from: Long): Flow<List<SampleEntity>>

    @Query("SELECT * FROM samples ORDER BY atMillis")
    suspend fun allSamples(): List<SampleEntity>

    @Query("SELECT * FROM samples ORDER BY atMillis DESC LIMIT 1")
    suspend fun lastSample(): SampleEntity?

    @Query("SELECT currentRaw FROM samples WHERE plugged = 0 AND currentRaw IS NOT NULL ORDER BY atMillis DESC LIMIT :n")
    suspend fun recentDischargeCurrents(n: Int): List<Long>

    @Query("DELETE FROM samples WHERE atMillis < :before")
    suspend fun pruneSamples(before: Long)

    @Insert suspend fun insertScreenEvent(e: ScreenEventEntity)

    @Query("SELECT * FROM screen_events WHERE atMillis BETWEEN :from AND :to ORDER BY atMillis")
    suspend fun screenEvents(from: Long, to: Long): List<ScreenEventEntity>

    @Query("DELETE FROM screen_events WHERE atMillis < :before")
    suspend fun pruneScreenEvents(before: Long)

    @Insert suspend fun insertControl(c: ControlEntity): Long

    @Query("UPDATE control_log SET active = 0 WHERE pkg = :pkg AND kind = :kind")
    suspend fun deactivateControl(pkg: String, kind: String)

    @Query("SELECT * FROM control_log WHERE active = 1 ORDER BY atMillis DESC")
    fun activeControls(): Flow<List<ControlEntity>>

    @Query("SELECT lastAlertMillis FROM alert_state WHERE alertKey = :key")
    suspend fun lastAlert(key: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setAlert(a: AlertStateEntity)
}

@Database(
    entities = [SessionEntity::class, SampleEntity::class, ScreenEventEntity::class, ControlEntity::class, AlertStateEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class LedgerDb : RoomDatabase() {
    abstract fun dao(): LedgerDao

    companion object {
        fun create(context: Context) =
            Room.databaseBuilder(context, LedgerDb::class.java, "ledger.db").build()
    }
}
