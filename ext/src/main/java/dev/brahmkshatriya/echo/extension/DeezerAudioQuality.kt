package dev.brahmkshatriya.echo.extension

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

/** Format metadata only: no URL inspection, network probing or audio processing. */
internal enum class AudioQuality(val rank: Int, val label: String, val family: String) {
    UNKNOWN(0, "Audio", "unknown"),
    MPEG(1, "MPEG", "mpeg"),
    MP3_128(3, "MP3 128 kbps", "mpeg"),
    MP3_320(6, "MP3 320 kbps", "mpeg"),
    FLAC(9, "FLAC", "flac"),
    FLAC_HI_RES(10, "FLAC Hi-Res", "flac");

    companion object {
        fun fromProvider(value: String?): AudioQuality = when (value?.trim()?.uppercase(Locale.ROOT)) {
            "FLAC_24" -> FLAC_HI_RES
            "FLAC" -> FLAC
            "MP3_320" -> MP3_320
            "MP3_128" -> MP3_128
            "MP3_MISC", "MP3", "MPEG" -> MPEG
            else -> UNKNOWN
        }

        fun fromMime(value: String?): AudioQuality = when (value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
            "audio/flac", "audio/x-flac" -> FLAC
            "audio/mpeg", "audio/mp3", "audio/x-mp3" -> MPEG
            else -> UNKNOWN
        }

        fun fromStored(value: String?): AudioQuality =
            entries.firstOrNull { it.name == value } ?: UNKNOWN
    }
}

internal object DeezerAudioQuality {
    const val REQUESTED = "deezer_requested_format"
    const val REPORTED = "deezer_reported_format"
    val sizeKeys = listOf("FILESIZE_FLAC", "FILESIZE_FLAC_24", "FILESIZE_MP3_320", "FILESIZE_MP3_128")
    data class Choice(val request: String, val quality: AudioQuality)
    enum class Evidence { PROVIDER, HTTP, PROVIDER_AND_HTTP, CONFLICT, UNKNOWN }
    data class Decision(val format: AudioQuality, val evidence: Evidence)

    private fun hasSize(extras: Map<String, String>, key: String) =
        (extras[key]?.toLongOrNull() ?: 0L) > 0L

    /**
     * Catalog metadata is a necessary signal, not proof of available playback rights
     * or of the decoded format. Unknown lossless/high-bitrate choices are hidden.
     */
    fun choices(extras: Map<String, String>, hiResEnabled: Boolean): List<Choice> {
        if (hasSize(extras, "FILESIZE_MP3_MISC")) return listOf(Choice("mp3", AudioQuality.MPEG))
        return buildList {
            if (hiResEnabled && hasSize(extras, "FILESIZE_FLAC_24")) {
                add(Choice("flac", AudioQuality.FLAC_HI_RES))
            } else if (hasSize(extras, "FILESIZE_FLAC")) {
                add(Choice("flac", AudioQuality.FLAC))
            }
            if (hasSize(extras, "FILESIZE_MP3_320")) add(Choice("320", AudioQuality.MP3_320))
            if (hasSize(extras, "FILESIZE_MP3_128")) add(Choice("128", AudioQuality.MP3_128))
            // Retain a neutral standard-audio choice when the catalog omits quality metadata.
            if (isEmpty()) add(Choice("128", AudioQuality.UNKNOWN))
        }
    }

    /** Inspect precisely the media object that the existing resolver already selects. */
    fun reportedFormat(json: JsonObject): AudioQuality {
        val data = (json["data"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return AudioQuality.UNKNOWN
        val media = (data["media"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return AudioQuality.UNKNOWN
        return AudioQuality.fromProvider((media["format"] as? JsonPrimitive)?.content)
    }

    fun decide(reported: AudioQuality, mime: String?): Decision {
        val http = AudioQuality.fromMime(mime)
        return when {
            http == AudioQuality.UNKNOWN && reported == AudioQuality.UNKNOWN -> Decision(AudioQuality.UNKNOWN, Evidence.UNKNOWN)
            http == AudioQuality.UNKNOWN -> Decision(reported, Evidence.PROVIDER)
            reported == AudioQuality.UNKNOWN -> Decision(http, Evidence.HTTP)
            reported.family != http.family -> Decision(http, Evidence.CONFLICT)
            else -> Decision(reported, Evidence.PROVIDER_AND_HTTP)
        }
    }

    /** Count a known downgrade, never infer a downgrade from missing evidence alone. */
    fun fallback(requested: AudioQuality, result: AudioQuality): Boolean {
        if (requested == AudioQuality.UNKNOWN || result == AudioQuality.UNKNOWN) return false
        if (requested.family == "flac" && result.family == "mpeg") return true
        if (requested == AudioQuality.FLAC_HI_RES && result == AudioQuality.FLAC) return true
        return requested == AudioQuality.MP3_320 && result == AudioQuality.MP3_128
    }

    fun requestTitle(quality: AudioQuality, italian: Boolean): String =
        if (quality == AudioQuality.UNKNOWN) {
            "Audio (auto)"
        } else "${quality.label} (${if (italian) "richiesta" else "request"})"

    fun sourceTitle(decision: Decision, italian: Boolean): String {
        if (decision.format == AudioQuality.UNKNOWN)
            return if (italian) "Formato non confermato" else "Unconfirmed format"
        val evidence = when (decision.evidence) {
            Evidence.CONFLICT -> if (italian) "HTTP, formato discordante" else "HTTP, format mismatch"
            Evidence.HTTP -> "HTTP"
            Evidence.PROVIDER_AND_HTTP -> "API/HTTP"
            Evidence.PROVIDER -> "API"
            Evidence.UNKNOWN -> if (italian) "non confermato" else "unconfirmed"
        }
        // Bitrate and bit depth are provider declarations, not decoder measurements.
        return "${decision.format.label} ($evidence)"
    }
}
