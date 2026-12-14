package com.sparkkeeper.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.sparkkeeper.android.douyin.DEFAULT_GREETING
import com.sparkkeeper.android.douyin.MAX_CUSTOM_MESSAGE_LENGTH
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray

private val Context.sparkDataStore: DataStore<Preferences> by preferencesDataStore(name = "spark_settings")

data class SparkSettings(
    val scheduleEnabled: Boolean = false,
    val sendStartHour: Int = 21, // 0..23 Beijing time; window is [hour:00, (hour+1)%24:00)
    val customMessages: List<String> = listOf(DEFAULT_GREETING),
    val randomMessageMode: Boolean = false,
    val lastSyncAtMillis: Long = 0L,
    val lastRunSummary: String = "",
    val lastRunAtMillis: Long = 0L,
    val lastScheduledRunDate: String = "",
) {
    val windowLabel: String
        get() {
            val start = "%02d:00".format(sendStartHour.coerceIn(0, 23))
            val end = "%02d:00".format((sendStartHour.coerceIn(0, 23) + 1) % 24)
            return "$start – $end"
        }

    fun pickMessage(indexSeed: Int): String {
        val valid = customMessages.map { it.trim() }.filter { it.isNotEmpty() }
        if (valid.isEmpty()) return DEFAULT_GREETING
        if (!randomMessageMode || valid.size == 1) return valid.first()
        val idx = ((indexSeed % valid.size) + valid.size) % valid.size
        return valid[idx]
    }
}

class SettingsStore(private val context: Context) {
    private object Keys {
        val SCHEDULE_ENABLED = booleanPreferencesKey("schedule_enabled")
        val SEND_START_HOUR = intPreferencesKey("send_start_hour")
        val CUSTOM_MESSAGES = stringPreferencesKey("custom_messages_json")
        val RANDOM_MESSAGE_MODE = booleanPreferencesKey("random_message_mode")
        val LAST_SYNC_AT = longPreferencesKey("last_sync_at")
        val LAST_RUN_SUMMARY = stringPreferencesKey("last_run_summary")
        val LAST_RUN_AT = longPreferencesKey("last_run_at")
        val LAST_SCHEDULED_DATE = stringPreferencesKey("last_scheduled_run_date")
    }

    val settingsFlow: Flow<SparkSettings> = context.sparkDataStore.data.map { prefs ->
        SparkSettings(
            scheduleEnabled = prefs[Keys.SCHEDULE_ENABLED] ?: false,
            sendStartHour = (prefs[Keys.SEND_START_HOUR] ?: 21).coerceIn(0, 23),
            customMessages = parseMessages(prefs[Keys.CUSTOM_MESSAGES]),
            randomMessageMode = prefs[Keys.RANDOM_MESSAGE_MODE] ?: false,
            lastSyncAtMillis = prefs[Keys.LAST_SYNC_AT] ?: 0L,
            lastRunSummary = prefs[Keys.LAST_RUN_SUMMARY] ?: "",
            lastRunAtMillis = prefs[Keys.LAST_RUN_AT] ?: 0L,
            lastScheduledRunDate = prefs[Keys.LAST_SCHEDULED_DATE] ?: "",
        )
    }

    suspend fun current(): SparkSettings = settingsFlow.first()

    suspend fun updateSchedule(enabled: Boolean, startHour: Int) {
        context.sparkDataStore.edit { prefs ->
            prefs[Keys.SCHEDULE_ENABLED] = enabled
            prefs[Keys.SEND_START_HOUR] = startHour.coerceIn(0, 23)
        }
    }

    suspend fun updateMessages(messages: List<String>, randomMode: Boolean) {
        val cleaned = messages
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= MAX_CUSTOM_MESSAGE_LENGTH }
            .distinct()
            .take(20)
            .ifEmpty { listOf(DEFAULT_GREETING) }
        val arr = JSONArray()
        cleaned.forEach { arr.put(it) }
        context.sparkDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_MESSAGES] = arr.toString()
            prefs[Keys.RANDOM_MESSAGE_MODE] = randomMode
        }
    }

    suspend fun recordSync(nowMillis: Long = System.currentTimeMillis()) {
        context.sparkDataStore.edit { prefs ->
            prefs[Keys.LAST_SYNC_AT] = nowMillis
        }
    }

    suspend fun recordRun(summary: String, scheduledDate: String? = null, nowMillis: Long = System.currentTimeMillis()) {
        context.sparkDataStore.edit { prefs ->
            prefs[Keys.LAST_RUN_SUMMARY] = summary
            prefs[Keys.LAST_RUN_AT] = nowMillis
            if (!scheduledDate.isNullOrBlank()) {
                prefs[Keys.LAST_SCHEDULED_DATE] = scheduledDate
            }
        }
    }

    private fun parseMessages(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return listOf(DEFAULT_GREETING)
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "").trim()
                    if (item.isNotEmpty()) add(item)
                }
            }.ifEmpty { listOf(DEFAULT_GREETING) }
        } catch (_: Exception) {
            listOf(DEFAULT_GREETING)
        }
    }
}
