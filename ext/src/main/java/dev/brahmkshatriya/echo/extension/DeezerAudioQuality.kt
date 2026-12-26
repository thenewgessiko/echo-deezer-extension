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
    val sizeKeys = listOf("FILESIZE_FLAC", "FILESIZE_FLAC_24")
    enum class Evidence { PROVIDER, HTTP, PROVIDER_AND_HTTP, CONFLICT, UNKNOWN }
    data class Decision(val format: AudioQuality, val evidence: Evidence)

    enum class Availability { AVAILABLE, UNAVAILABLE, UNKNOWN }
    data class FlacAvailability(val status: Availability, val quality: AudioQuality? = null)

    private fun size(extras: Map<String, String>, key: String): Long? =
        extras[key]?.trim()?.toLongOrNull()?.takeIf { it >= 0L }

    /**
     * Missing or invalid sizes are UNKNOWN, never evidence of unavailability.
     * Positive size is catalog evidence only, not proof of playback rights or decoder format.
     */
    fun flacAvailability(extras: Map<String, String>, hiResEnabled: Boolean): FlacAvailability {
        val standard = size(extras, "FILESIZE_FLAC")
        val hiRes = size(extras, "FILESIZE_FLAC_24")
        return when {
            hiResEnabled && hiRes != null && hiRes > 0L ->
                FlacAvailability(Availability.AVAILABLE, AudioQuality.FLAC_HI_RES)
            standard != null && standard > 0L ->
                FlacAvailability(Availability.AVAILABLE, AudioQuality.FLAC)
            standard == 0L && (!hiResEnabled || hiRes == 0L) ->
                FlacAvailability(Availability.UNAVAILABLE)
            else -> FlacAvailability(Availability.UNKNOWN)
        }
    }

    fun flacChoice(extras: Map<String, String>, hiResEnabled: Boolean): AudioQuality? =
        flacAvailability(extras, hiResEnabled).quality

    /** Extract only size fields from the track's own metadata, not fallback-track metadata. */
    fun metadataSizes(data: JsonObject): Map<String, String> = buildMap {
        sizeKeys.forEach { key ->
            val value = (data[key] as? JsonPrimitive)?.content?.trim()?.toLongOrNull()
            if (value != null && value >= 0L) put(key, value.toString())
        }
    }

    /**
     * The account's existing pageTrack response may contain a DATA/data wrapper.
     * Match the requested track ID and do not traverse unrelated recommendation/fallback objects.
     */
    fun detailSizes(response: JsonObject, trackId: String): Map<String, String> {
        if (trackId.isBlank()) return emptyMap()
        fun inspect(node: JsonObject, depth: Int): Map<String, String> {
            if (depth > 4) return emptyMap()
            val id = (node["SNG_ID"] as? JsonPrimitive)?.content
            if (id == trackId) {
                val sizes = metadataSizes(node)
                if (sizes.isNotEmpty()) return sizes
            }
            for (key in listOf("results", "DATA", "data", "SONG", "TRACK")) {
                when (val child = node[key]) {
                    is JsonObject -> {
                        val sizes = inspect(child, depth + 1)
                        if (sizes.isNotEmpty()) return sizes
                    }
                    is JsonArray -> {
                        for (item in child) {
                            if (item !is JsonObject) continue
                            val sizes = inspect(item, depth + 1)
                            if (sizes.isNotEmpty()) return sizes
                        }
                    }
                    else -> Unit
                }
            }
            return emptyMap()
        }
        return inspect(response, 0)
    }

    /** MP3 options and their order are identical to the v1.0.0 stable. */
    fun standardChoices(flac: AudioQuality?): List<String> =
        if (flac != null) listOf("flac", "320", "128") else listOf("320", "128")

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
        "${quality.label} (${if (italian) "richiesta" else "request"})"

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
