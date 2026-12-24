package app.musedesk.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.security.KeyStore
import java.security.MessageDigest

private val Context.dataStore by preferencesDataStore("musedesk")

object DeskJson {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(state: DeskState): String = json.encodeToString(state)
    fun decode(raw: String?): DeskState =
        (raw?.let { runCatching { json.decodeFromString<DeskState>(it) }.getOrNull() } ?: DeskState())
            .let { state -> state.copy(accounts = AccountName.repaired(state.accounts)) }

    /** Berkas cadangan; melempar bila bukan cadangan MuseDesk, supaya data yang ada tidak tertimpa kosong. */
    fun import(raw: String): DeskState {
        require("accounts" in json.parseToJsonElement(raw).jsonObject) { "bukan cadangan MuseDesk" }
        json.decodeFromString<DeskState>(raw)
        return decode(raw)
    }
}

class DeskStore(private val context: Context) {
    private val key = stringPreferencesKey("state_v1")

    // Parse JSON (berisi avatar base64) di luar main thread, dan hanya saat isinya berubah.
    val state: Flow<DeskState> = context.dataStore.data
        .map { it[key] }
        .distinctUntilChanged()
        .map { DeskJson.decode(it) }
        .flowOn(Dispatchers.Default)

    suspend fun current(): DeskState = state.first()

    /**
     * WebDAV sudah tidak ada: buang alamat dan password terenkripsinya yang masih tersimpan,
     * beserta kuncinya di Android Keystore. Kolom lain tidak disentuh.
     */
    suspend fun dropWebDav() {
        if (context.dataStore.data.first()[key]?.contains("\"webdav") == true) update { it }
        withContext(Dispatchers.IO) {
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("musedesk-secret-box") }
        }
    }

    suspend fun update(transform: (DeskState) -> DeskState) {
        context.dataStore.edit { prefs ->
            val next = transform(DeskJson.decode(prefs[key]))
            prefs[key] = DeskJson.encode(next)
        }
    }
}

fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

fun pinHash(pin: String): String = sha256("musedesk-pin:$pin")
