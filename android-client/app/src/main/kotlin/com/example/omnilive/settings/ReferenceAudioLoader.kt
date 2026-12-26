package com.example.omnilive.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.example.omnilive.model.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ReferenceAudioPayload(val bytes: ByteArray, val mimeType: String, val fileName: String)

object ReferenceAudioLoader {
    const val MAX_BYTES = 10 * 1024 * 1024

    /** Reads only sanitized in-page audio locations with a streaming size cap. */
    suspend fun readAudio(context: Context, uriString: String, mimeHint: String = ""): ReferenceAudioPayload = withContext(Dispatchers.IO) {
        require(uriString.startsWith("content://")) { "Choose reference audio again with the document picker." }
        val uri = Uri.parse(uriString)
        val fileName = displayName(context, uri)
        val resolvedMime = resolveMime(context.contentResolver.getType(uri), mimeHint, fileName)
        val bytes = ByteArrayOutputStreamUse()
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(16_384)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                if (bytes.size() + read > MAX_BYTES) {
                    throw IllegalArgumentException("Reference audio must not exceed 10 MiB.")
                }
                bytes.write(buffer, read)
            }
        } ?: throw IllegalArgumentException("Cannot open the selected reference audio. Choose it again with the picker.")
        require(bytes.size() > 0) { "Selected reference audio file is empty." }
        ReferenceAudioPayload(bytes.toByteArray(), resolvedMime, fileName)
    }

    /** Reads only sanitized in-page audio locations; takes effect in the next session's first update. */
    suspend fun dataUri(context: Context, settings: AppSettings): String? = withContext(Dispatchers.IO) {
        if (settings.referenceAudioUri.isBlank()) return@withContext null
        val payload = readAudio(context, settings.referenceAudioUri, settings.referenceAudioMime)
        "data:${payload.mimeType};base64,${Base64.encodeToString(payload.bytes, Base64.NO_WRAP)}"
    }

    fun displayName(context: Context, uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
        return queried ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "reference.wav"
    }

    private fun resolveMime(contentType: String?, hint: String, fileName: String): String {
        contentType?.lowercase()?.takeIf { it.startsWith("audio/") }?.let { return it }
        hint.lowercase().takeIf { it.startsWith("audio/") }?.let { return it }
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "webm" -> "audio/webm"
            else -> "audio/wav"
        }
    }
}

private class ByteArrayOutputStreamUse {
    private val output = java.io.ByteArrayOutputStream()
    fun write(buffer: ByteArray, count: Int) = output.write(buffer, 0, count)
    fun size(): Int = output.size()
    fun toByteArray(): ByteArray = output.toByteArray()
}
