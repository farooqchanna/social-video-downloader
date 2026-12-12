package com.example.videodownloader.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "video_dl_settings")

/**
 * Stores the two things the blueprint asks us to persist:
 *
 *  - the "Auto download copied links" switch (F2, default **on**)
 *  - the last clipboard link we already handled, so we don't download it
 *    again every time the window regains focus (F2: "Save the last handled
 *    link so it is not downloaded twice").
 *
 * Backed by DataStore Preferences, as the tech stack table requires.
 */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val AUTO_DOWNLOAD = booleanPreferencesKey("auto_download_copied_links")
        val LAST_HANDLED_LINK = stringPreferencesKey("last_handled_link")
        val LAST_ENGINE_UPDATE = stringPreferencesKey("last_engine_update_iso")
        val LAST_ENGINE_UPDATE_MS = longPreferencesKey("last_engine_update_epoch_ms")
    }

    /** Default ON per blueprint F2. */
    val autoDownload: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.AUTO_DOWNLOAD] ?: true }

    suspend fun setAutoDownload(value: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_DOWNLOAD] = value }
    }

    val lastHandledLink: Flow<String?> =
        context.dataStore.data.map { it[Keys.LAST_HANDLED_LINK] }

    suspend fun setLastHandledLink(url: String) {
        context.dataStore.edit { it[Keys.LAST_HANDLED_LINK] = url }
    }

    /** "At most once a day" guard for engine updates (blueprint section 6). */
    val lastEngineUpdateIso: Flow<String?> =
        context.dataStore.data.map { it[Keys.LAST_ENGINE_UPDATE] }

    suspend fun markEngineUpdateNow(isoTimestamp: String) {
        context.dataStore.edit { it[Keys.LAST_ENGINE_UPDATE] = isoTimestamp }
    }

    val lastEngineUpdateEpochMs: Flow<Long> =
        context.dataStore.data.map { it[Keys.LAST_ENGINE_UPDATE_MS] ?: 0L }

    suspend fun markEngineUpdateEpochMs(epochMs: Long = System.currentTimeMillis()) {
        context.dataStore.edit {
            it[Keys.LAST_ENGINE_UPDATE_MS] = epochMs
            it[Keys.LAST_ENGINE_UPDATE] = epochMs.toString()
        }
    }

    /** Exposed for tests / inspection. */
    @Suppress("unused")
    private fun snapshot(p: Preferences): Map<String, Any?> = mapOf(
        "auto_download" to (p[Keys.AUTO_DOWNLOAD] ?: true),
        "last_handled_link" to p[Keys.LAST_HANDLED_LINK],
    )
}
