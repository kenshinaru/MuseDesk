package app.musedesk.chat

import app.musedesk.data.MediaItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Lampiran di event server, bentuknya direkam dari server asli (24 Des 2026):
 * kiriman user ada di metadata.attachments, kiriman Muse datang sebagai event `delta.presentation`
 * dengan data.images[] / data.videos[] / data.audio / data.file. Murni, tanpa jaringan.
 */
internal object MediaEvents {
    private val LISTS = listOf("images", "videos", "audios", "files")
    private val SINGLES = listOf("image", "video", "audio", "file")

    /** Lampiran yang dibawa satu payload; kosong bila memang bukan media. */
    fun read(payload: JsonObject?): List<MediaItem> {
        payload ?: return emptyList()
        val sent = ((payload["metadata"] as? JsonObject)?.get("attachments") as? JsonArray).rows()
        val data = payload["data"] as? JsonObject
        val shown = if (data == null || payload["kind"].str() !in SINGLES) emptyList()
        else LISTS.flatMap { (data[it] as? JsonArray).rows() } + SINGLES.mapNotNull { data[it] as? JsonObject }
        return (sent + shown).mapNotNull { item(it, payload["kind"].str()) }
    }

    private fun item(row: JsonObject, kind: String?): MediaItem? {
        val path = MediaItem.cleanPath(row["path"].str().orEmpty())
        val label = (row["filename"] ?: row["label"]).str().orEmpty()
        val name = path.ifBlank { null }?.let(MediaItem::nameIn)?.takeUnless { HASHED.matches(it) } ?: label
        if (path.isBlank() && name.isBlank()) return null
        val mime = (row["mime_type"] ?: row["mime"]).str().orEmpty()
        val gone = (row["missing"] as? JsonPrimitive)?.booleanOrNull == true
        return MediaItem(
            kind = if (mime.isBlank()) kind ?: MediaItem.FILE else MediaItem.kindOf(mime),
            name = name.ifBlank { label }, mime = mime, path = if (gone) "" else path,
            size = ((row["bytes_len"] ?: row["byte_len"]) as? JsonPrimitive)?.longOrNull ?: 0L
        )
    }

    /** Tulisan user tanpa penanda "[image:image/jpeg workspace/…]" yang ditempelkan server. */
    fun userText(payload: JsonObject?): String? {
        val meta = payload?.get("metadata") as? JsonObject ?: return null
        val parts = meta["parts"] as? JsonArray ?: return null
        if ((meta["attachments"] as? JsonArray).isNullOrEmpty()) return null
        return parts.rows().filter { it["type"].str() == "text" }.mapNotNull { it["text"].str() }.joinToString("\n")
    }

    /** Media besar disimpan server dengan nama sidik jari; nama aslinya ada di filename. */
    private val HASHED = Regex("[0-9a-f]{32,}(\\.\\w+)?")
    private fun JsonArray?.rows() = orEmpty().filterIsInstance<JsonObject>()
    private fun JsonElement?.str() = (this as? JsonPrimitive)?.contentOrNull
}
