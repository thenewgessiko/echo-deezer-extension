package dev.brahmkshatriya.echo.extension

import java.util.Locale

/** Interpret only explicit format metadata; never infer quality from catalog file sizes or URLs. */
internal object DeezerAudioQuality {
    enum class FlacAvailability { CONFIRMED, UNAVAILABLE, UNVERIFIED }

    enum class Format(val label: String?, val rank: Int?) {
        FLAC("FLAC", 9),
        MP3_320("320kbps", 6),
        MP3_128("128kbps", 3),
        MP3_MISC("MP3", 0),
        MPEG("MPEG", null),
        UNKNOWN(null, null)
    }

    private fun parse(value: String?): Format = when (value?.trim()?.uppercase(Locale.ROOT)) {
        "FLAC", "FLAC_24", "AUDIO/FLAC", "AUDIO/X-FLAC" -> Format.FLAC
        "MP3_320" -> Format.MP3_320
        "MP3_128" -> Format.MP3_128
        "MP3_MISC" -> Format.MP3_MISC
        "MP3", "MPEG", "AUDIO/MPEG", "AUDIO/MP3" -> Format.MPEG
        else -> Format.UNKNOWN
    }

    fun reportedFormat(vararg declarations: String?): Format {
        val known = declarations.map(::parse).filter { it != Format.UNKNOWN }
        // A contradictory response is not evidence that the audio is lossless.
        val lossy = known.filter { it != Format.FLAC }
        val specificLossy = lossy.filter { it != Format.MPEG }.distinct()
        return when {
            specificLossy.size > 1 -> Format.MPEG
            specificLossy.size == 1 -> specificLossy.first()
            lossy.isNotEmpty() -> Format.MPEG
            known.contains(Format.FLAC) -> Format.FLAC
            else -> Format.UNKNOWN
        }
    }

    fun next(requested: String): String? = when (requested) {
        "flac" -> "320"
        "320" -> "128"
        else -> null
    }

    fun options(availability: FlacAvailability): List<String> =
        if (availability == FlacAvailability.UNAVAILABLE) listOf("320", "128")
        else listOf("flac", "320", "128")

    fun serverTitle(requested: String, availability: FlacAvailability): String =
        if (requested == "flac" && availability == FlacAvailability.UNVERIFIED)
            "FLAC (requested)"
        else title(requested)

    fun accepts(requested: String, format: Format): Boolean =
        when (requested) {
            "flac" -> format == Format.FLAC || format == Format.UNKNOWN
            "320" -> format != Format.MP3_128
            else -> true
        }

    fun rank(requested: String): Int = when (requested) {
        "flac" -> 9
        "320" -> 6
        "128" -> 3
        else -> 0
    }

    fun title(requested: String): String = when (requested) {
        "flac" -> "FLAC"
        "320" -> "320kbps"
        "128" -> "128kbps"
        "mp3" -> "MP3"
        else -> "UNKNOWN"
    }

    fun sourceTitle(requested: String, format: Format): String =
        format.label ?: "${title(requested)} (requested)"
}
