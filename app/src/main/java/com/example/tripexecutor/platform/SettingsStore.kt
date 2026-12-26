package com.example.tripexecutor.platform

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore("settings")

@Serializable data class AppSettings(
    val activeDayId: String? = null,
    val defaultMap: String? = null,
    val defaultReminderMinutes: Int = 15,
    val remindersGloballyEnabled: Boolean = false,
    val aiProvider: String = "ALONG",
    val customAiEndpoint: String = "",
    val model: String = "",
)

@Singleton
class SettingsStore @Inject constructor(@ApplicationContext private val context: Context) {
    private object Keys {
        val activeDay = stringPreferencesKey("active_day")
        val defaultMap = stringPreferencesKey("default_map")
        val reminderMinutes = intPreferencesKey("reminder_minutes")
        val reminders = booleanPreferencesKey("reminders_enabled")
        val model = stringPreferencesKey("model")
        val aiProvider = stringPreferencesKey("ai_provider")
        val customEndpoint = stringPreferencesKey("custom_ai_endpoint")
    }
    val values: Flow<AppSettings> = context.dataStore.data.map { p -> AppSettings(p[Keys.activeDay], p[Keys.defaultMap], p[Keys.reminderMinutes] ?: 15,
        p[Keys.reminders] ?: false, "ALONG", "", "gpt-6.3-astra") }
    suspend fun setActiveDay(value: String?) = context.dataStore.edit { if (value == null) it.remove(Keys.activeDay) else it[Keys.activeDay] = value }
    suspend fun setDefaultMap(value: String?) = context.dataStore.edit { if (value == null) it.remove(Keys.defaultMap) else it[Keys.defaultMap] = value }
    suspend fun setReminderMinutes(value: Int) = context.dataStore.edit { it[Keys.reminderMinutes] = value.coerceIn(0, 1440) }
    suspend fun setReminders(value: Boolean) = context.dataStore.edit { it[Keys.reminders] = value }
    suspend fun setAi(provider: String, endpoint: String, model: String="") = context.dataStore.edit { it[Keys.aiProvider] = provider; it[Keys.customEndpoint] = endpoint; it[Keys.model]=model }
    suspend fun exportNonSensitive(): String = Json.encodeToString(values.first())
    suspend fun importNonSensitive(text: String) {
        val value = Json.decodeFromString<AppSettings>(text)
        context.dataStore.edit { p ->
            value.activeDayId?.let { p[Keys.activeDay] = it } ?: p.remove(Keys.activeDay)
            value.defaultMap?.let { p[Keys.defaultMap] = it } ?: p.remove(Keys.defaultMap)
            p[Keys.reminderMinutes] = value.defaultReminderMinutes.coerceIn(0, 1440)
            p[Keys.reminders] = value.remindersGloballyEnabled
            p[Keys.aiProvider] = value.aiProvider
            p[Keys.customEndpoint] = value.customAiEndpoint; p[Keys.model]=value.model
        }
    }
}
