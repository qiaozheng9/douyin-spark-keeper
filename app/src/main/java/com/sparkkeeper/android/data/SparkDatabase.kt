package com.sparkkeeper.android.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.sparkkeeper.android.douyin.DouyinConversation
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val uid: String,
    val accountUid: String,
    val nickname: String,
    val alias: String,
    val selected: Boolean,
    val streakDays: Int,
    val streakActive: Boolean,
    val streakState: Int,
    val streakValidUntilSec: Long,
    val conversationType: Int,
    val inboxType: Int,
    val conversationId: String,
    val conversationShortId: String,
    val ticket: String,
    val updatedAtMillis: Long,
) {
    val displayName: String
        get() = alias.ifBlank { nickname.ifBlank { if (conversationType == 2) "未命名群聊" else uid } }

    val isGroup: Boolean get() = conversationType == 2
    val isRecoverable: Boolean get() = streakActive && streakState == 3

    fun toDouyinConversation(): DouyinConversation = DouyinConversation(
        uid = uid,
        conversationId = conversationId,
        conversationShortId = conversationShortId,
        ticket = ticket,
        name = nickname,
        streakDays = streakDays,
        conversationType = conversationType,
        streakActive = streakActive,
        streakValidUntilSec = streakValidUntilSec,
        inboxType = inboxType,
        streakState = streakState,
    )
}

/**
 * Immutable per-day send reservation table.
 * Enforces the safety bottom line: at most 1 message per friend/group per Beijing calendar day.
 * Survives logout/re-login and log clearing so quota cannot be reset to spam.
 */
@Entity(
    tableName = "daily_quotas",
    primaryKeys = ["accountUid", "friendUid", "runDate"],
)
data class DailyQuotaEntity(
    val accountUid: String,
    val friendUid: String,
    val runDate: String, // YYYY-MM-DD in Asia/Shanghai
    val reservedAtMillis: Long,
)

@Entity(tableName = "send_logs")
data class SendLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val runDate: String,
    val trigger: String, // "manual" or "scheduled"
    val friendUid: String,
    val friendName: String,
    val message: String,
    val status: String, // "sent", "failed", "skipped", "uncertain"
    val detail: String,
    val serverMessageId: String = "",
    val createdAtMillis: Long,
)

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations WHERE accountUid = :accountUid ORDER BY streakActive DESC, selected DESC, streakDays DESC, nickname ASC")
    fun observeByAccount(accountUid: String): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE accountUid = :accountUid")
    suspend fun getAllByAccount(accountUid: String): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE accountUid = :accountUid AND selected = 1 ORDER BY streakDays DESC, nickname ASC")
    suspend fun getSelectedByAccount(accountUid: String): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE uid = :uid LIMIT 1")
    suspend fun getByUid(uid: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ConversationEntity>)

    @Query("UPDATE conversations SET selected = :selected WHERE uid = :uid")
    suspend fun updateSelected(uid: String, selected: Boolean)

    @Query("UPDATE conversations SET alias = :alias WHERE uid = :uid")
    suspend fun updateAlias(uid: String, alias: String)

    @Query("DELETE FROM conversations WHERE accountUid = :accountUid AND uid NOT IN (:keepUids)")
    suspend fun deleteRemoved(accountUid: String, keepUids: List<String>)

    @Query("DELETE FROM conversations WHERE accountUid = :accountUid")
    suspend fun clearByAccount(accountUid: String)

    @Query("DELETE FROM conversations")
    suspend fun clearAll()
}

@Dao
interface DailyQuotaDao {
    /**
     * Atomically reserves today's single send slot.
     * Returns -1L if the slot was already reserved today (blocks duplicate sends).
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun reserve(quota: DailyQuotaEntity): Long

    @Query("SELECT friendUid FROM daily_quotas WHERE accountUid = :accountUid AND runDate = :runDate")
    fun observeSentFriendUids(accountUid: String, runDate: String): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM daily_quotas WHERE accountUid = :accountUid AND runDate = :runDate")
    suspend fun countForDate(accountUid: String, runDate: String): Int

    @Query("DELETE FROM daily_quotas WHERE runDate < :beforeDate")
    suspend fun pruneOlderThan(beforeDate: String)
}

@Dao
interface SendLogDao {
    @Query("SELECT * FROM send_logs ORDER BY createdAtMillis DESC LIMIT 300")
    fun observeRecent(): Flow<List<SendLogEntity>>

    @Insert
    suspend fun insert(log: SendLogEntity)

    @Query("DELETE FROM send_logs")
    suspend fun clearLogs()
}

@Database(
    entities = [ConversationEntity::class, DailyQuotaEntity::class, SendLogEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class SparkDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun dailyQuotaDao(): DailyQuotaDao
    abstract fun sendLogDao(): SendLogDao

    companion object {
        @Volatile
        private var instance: SparkDatabase? = null

        fun getInstance(context: Context): SparkDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SparkDatabase::class.java,
                    "spark_keeper.db",
                ).build().also { instance = it }
            }
        }
    }
}
