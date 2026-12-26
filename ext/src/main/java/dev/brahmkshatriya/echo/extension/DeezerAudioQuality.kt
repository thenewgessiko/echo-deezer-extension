package dev.brahmkshatriya.echo.extension

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale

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

internal enum class QualityRequest(val key: String, val wanted: AudioQuality) {
    FLAC("flac", AudioQuality.FLAC),
    MP3_320("320", AudioQuality.MP3_320),
    MP3_128("128", AudioQuality.MP3_128),
    MISC("mp3", AudioQuality.MPEG);

    fun next(): QualityRequest? = when (this) {
        FLAC -> MP3_320
        MP3_320 -> MP3_128
        MP3_128, MISC -> null
    }

    companion object {
        fun fromKey(key: String) = entries.firstOrNull { it.key == key } ?: MP3_128
    }
}

/** Inspect only metadata already returned by playback resolution. No catalog filtering. */
internal object DeezerAudioQuality {
    const val REPORTED = "deezer_reported_format"
    enum class Evidence { PROVIDER, HTTP, PROVIDER_AND_HTTP, CONFLICT, UNKNOWN }
    data class Decision(val format: AudioQuality, val evidence: Evidence)
    data class Candidate<T>(val value: T, val decision: Decision)
    data class Selection<T>(val candidate: Candidate<T>, val attempt: QualityRequest)
    enum class AttemptOutcome { RESOLVED, UNAVAILABLE, LOWER_FORMAT }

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

    /**
     * Resolve formats along the existing stable preference chain, never try a higher request
     * after a lower preference or add a new acquisition mechanism.
     * If FLAC already returns 320, use that result. If it returns 128 or generic MPEG,
     * retain that usable result while trying the existing 320 option.
     * Unknown evidence is not a failure (FLAC must not disappear merely because metadata is missing).
     */
    suspend fun <T> select(
        initial: QualityRequest,
        resolve: suspend (QualityRequest) -> Candidate<T>,
        observe: (QualityRequest, AttemptOutcome) -> Unit = { _, _ -> }
    ): Selection<T> {
        var request: QualityRequest? = initial
        var retained: Selection<T>? = null
        var lastFailure: Exception? = null
        while (request != null) {
            val current = request
            retained?.let { available ->
                if (current == QualityRequest.MP3_128 &&
                    available.candidate.decision.format == AudioQuality.MP3_128) return available
            }
            val candidate = try {
                resolve(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
                observe(current, AttemptOutcome.UNAVAILABLE)
                request = current.next()
                continue
            }
            val selection = Selection(candidate, current)
            val actual = candidate.decision.format
            if (current == QualityRequest.FLAC &&
                (actual == AudioQuality.MP3_128 || actual == AudioQuality.MPEG)) {
                observe(current, AttemptOutcome.LOWER_FORMAT)
                retained = selection
                request = current.next()
                continue
            }
            // An explicit MP3 320 result from a FLAC request is already the desired first fallback.
            // Likewise a 128 result from a 320 request is already the second fallback.
            val lower = (current == QualityRequest.FLAC && actual == AudioQuality.MP3_320) ||
                (current == QualityRequest.MP3_320 && actual == AudioQuality.MP3_128)
            observe(current, if (lower) AttemptOutcome.LOWER_FORMAT else AttemptOutcome.RESOLVED)
            return selection
        }
        // Do not discard an already resolved lower-quality source if the other choices failed.
        return retained ?: throw IllegalStateException("Song not available", lastFailure)
    }

    fun isFallback(requested: QualityRequest, resolved: QualityRequest, actual: AudioQuality): Boolean =
        requested != resolved || (requested == QualityRequest.FLAC && actual.family == "mpeg") ||
            (requested == QualityRequest.MP3_320 && actual == AudioQuality.MP3_128)

    fun sourceTitle(decision: Decision, italian: Boolean): String {
        if (decision.format == AudioQuality.UNKNOWN)
            return if (italian) "Formato non confermato" else "Unconfirmed format"
        // A provider or HTTP declaration is not a decoder measurement.
        val evidence = when (decision.evidence) {
            Evidence.CONFLICT -> if (italian) "HTTP, formato discordante" else "HTTP, format mismatch"
            Evidence.HTTP -> "HTTP"
            Evidence.PROVIDER_AND_HTTP -> "API/HTTP"
            Evidence.PROVIDER -> "API"
            Evidence.UNKNOWN -> if (italian) "non confermato" else "unconfirmed"
        }
        return "${decision.format.label} ($evidence)"
    }
}
