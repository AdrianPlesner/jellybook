package dk.azp.jellybook.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dk.azp.jellybook.data.reading.ReaderSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** The reader's look and behaviour, kept on the device. */
class ReaderSettingsStore(context: Context) {

    private val dataStore = context.jellybookDataStore

    val settings: Flow<ReaderSettings> = dataStore.data.map { decode(it[KEY]) }

    suspend fun current(): ReaderSettings = settings.first()

    suspend fun update(transform: (ReaderSettings) -> ReaderSettings) {
        dataStore.edit { prefs -> prefs[KEY] = storeJson.encodeToString(ReaderSettings.serializer(), transform(decode(prefs[KEY]))) }
    }

    private fun decode(raw: String?): ReaderSettings {
        if (raw.isNullOrBlank()) return ReaderSettings()
        return runCatching { storeJson.decodeFromString(ReaderSettings.serializer(), raw) }.getOrDefault(ReaderSettings())
    }

    private companion object {
        val KEY = stringPreferencesKey("reader_settings_json")
    }
}
