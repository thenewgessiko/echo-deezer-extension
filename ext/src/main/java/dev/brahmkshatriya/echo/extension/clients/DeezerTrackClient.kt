package dev.brahmkshatriya.echo.extension.clients

import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Streamable.Media.Companion.toMedia
import dev.brahmkshatriya.echo.common.models.Streamable.Source.Companion.toSource
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.extension.AudioStreamProvider
import dev.brahmkshatriya.echo.extension.DeezerApi
import dev.brahmkshatriya.echo.extension.DeezerAudioQuality
import dev.brahmkshatriya.echo.extension.DeezerAudioQuality.FlacAvailability
import dev.brahmkshatriya.echo.extension.DeezerExtension
import dev.brahmkshatriya.echo.extension.DeezerParser
import dev.brahmkshatriya.echo.extension.Utils
import dev.brahmkshatriya.echo.extension.Utils.asObject
import dev.brahmkshatriya.echo.extension.Utils.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import okhttp3.OkHttpClient
import java.util.concurrent.CancellationException

class DeezerTrackClient(private val deezerExtension: DeezerExtension, private val api: DeezerApi, private val parser: DeezerParser) {

    private val client by lazy { OkHttpClient() }

    private class QualityUnavailable : Exception()
    private data class MediaCandidate(val url: String, val format: DeezerAudioQuality.Format)
    private data class ResolvedQuality(val streamable: Streamable, val format: DeezerAudioQuality.Format)

    private fun extractMedia(json: JsonObject): MediaCandidate? {
        val data = json["data"]?.jsonArray?.firstOrNull()?.asObject() ?: return null
        val media = data["media"]?.jsonArray?.firstOrNull()?.asObject() ?: return null
        val source = media["sources"]?.jsonArray?.getOrNull(1)?.asObject()
            ?: media["sources"]?.jsonArray?.firstOrNull()?.asObject()
            ?: return null
        val url = source.str("url")?.takeIf { it.isNotBlank() } ?: return null
        return MediaCandidate(url, DeezerAudioQuality.reportedFormat(
            media.str("format"), source.str("format"),
            media.str("mime_type"), source.str("mime_type")
        ))
    }

    private fun requireMedia(json: JsonObject): MediaCandidate =
        extractMedia(json) ?: if ((json["data"] as? JsonArray)?.firstOrNull() is JsonObject)
            throw QualityUnavailable()
        else throw IllegalStateException("Media response unavailable")

    // Resolve only one requested quality, keeping the stable provider and track-alias behavior.
    // The caller, not this function, decides whether to try a lower quality.
    private suspend fun resolveSingleQuality(track: Track, quality: String): ResolvedQuality {
        val currentTrackId = track.id
        val mediaJson =
            if (quality != "128" && quality != "mp3") api.getMediaUrl(track, quality)
            else api.getMP3MediaUrl(track, quality == "128")
        val mjString = mediaJson.toString()
        if (mjString.contains("License token has no sufficient rights on requested media"))
            throw QualityUnavailable()
        val trackJsonData = mediaJson["data"]?.jsonArray?.firstOrNull()?.asObject()
        val mediaIsEmpty = trackJsonData?.get("media")?.jsonArray?.isEmpty() == true
        var resolvedQuality = quality

        val (candidate, fallbackTrack) = when {
            mjString.contains("Track token has no sufficient rights on requested media") || mediaIsEmpty -> {
                val fallBackId = track.extras["FALLBACK_ID"].orEmpty()
                if (fallBackId.isBlank()) throw QualityUnavailable()
                if (quality == "128") {
                    val fallbackObject = api.track(fallBackId)
                    val resultOj = fallbackObject["results"]?.asObject()!!
                    val fallBackTrack = parser.run { resultOj.toTrack() }
                    val fbMediaJson = api.getMP3MediaUrl(fallBackTrack, true)
                    requireMedia(fbMediaJson) to fallBackTrack
                } else {
                    val fallbackParsed = track.copy(id = fallBackId)
                    val fallbackMediaJson = api.getMediaUrl(fallbackParsed, quality)
                    requireMedia(fallbackMediaJson) to fallbackParsed
                }
            }

            mjString.contains("An error occurred while decoding track token") -> {
                // Do not jump directly from FLAC to 128 or label that response FLAC.
                if (DeezerAudioQuality.next(quality) != null) throw QualityUnavailable()
                val fallbackObject = api.track(currentTrackId)
                val resultOj = fallbackObject["results"]?.asObject()!!
                val fallBackTrack = parser.run { resultOj.toTrack() }
                val fbMediaJson = api.getMP3MediaUrl(fallBackTrack, true)
                resolvedQuality = "128"
                requireMedia(fbMediaJson) to fallBackTrack
            }

            else -> requireMedia(mediaJson) to null
        }

        if (!DeezerAudioQuality.accepts(resolvedQuality, candidate.format))
            throw QualityUnavailable()

        val keySourceId = fallbackTrack?.id ?: currentTrackId
        return ResolvedQuality(
            Streamable.server(
                id = candidate.url,
                quality = candidate.format.rank ?: DeezerAudioQuality.rank(resolvedQuality),
                title = DeezerAudioQuality.sourceTitle(resolvedQuality, candidate.format),
                extras = mapOf("key" to Utils.createBlowfishKey(keySourceId))
            ),
            candidate.format
        )
    }

    private suspend fun createStreamableForQuality(track: Track, quality: String): Streamable {
        return try {
            resolveSingleQuality(track, quality).streamable
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val next = DeezerAudioQuality.next(quality) ?: throw Exception("Song not available")
            createStreamableForQuality(track, next)
        }
    }

    // Echo chooses the server from loadTrack before invoking loadStreamableMedia.
    // A FLAC-only resolution uses the same provider as the stable. Never remove MP3 from the
    // menu, and do not equate transport failures or missing format metadata with no FLAC.
    private suspend fun checkFlac(track: Track): FlacAvailability = try {
        val resolved = resolveSingleQuality(track, "flac")
        if (resolved.format == DeezerAudioQuality.Format.FLAC) FlacAvailability.CONFIRMED
        else FlacAvailability.UNVERIFIED
    } catch (e: CancellationException) {
        throw e
    } catch (_: QualityUnavailable) {
        FlacAvailability.UNAVAILABLE
    } catch (_: Exception) {
        FlacAvailability.UNVERIFIED
    }

    suspend fun loadStreamableMedia(streamable: Streamable): Streamable.Media {
        deezerExtension.handleArlExpiration()
        val resolvedStreamable = if (streamable.id.startsWith(placeholderPrefix)) {
            val info = streamable.id.removePrefix(placeholderPrefix).split(":")
            val trackId = info[0]
            val quality = info.getOrNull(1) ?: "128"
            val newTrack = Track(
                id = trackId,
                title = quality,
                extras = mapOf(
                    "TRACK_TOKEN" to streamable.extras["TRACK_TOKEN"].orEmpty(),
                    "FALLBACK_ID" to streamable.extras["FALLBACK_ID"].orEmpty()
                )
            )
            createStreamableForQuality(newTrack, quality)
        } else {
            streamable
        }

        return if (resolvedStreamable.quality == 12) {
            resolvedStreamable.id.toSource().toMedia()
        } else {
            val contentLength = Utils.getContentLength(resolvedStreamable.id, client)
            Streamable.Source.Raw(
                id = resolvedStreamable.id,
                quality = resolvedStreamable.quality,
                title = resolvedStreamable.title,
                streamProvider = Streamable.InputProvider { start, _ ->
                    Pair(
                        AudioStreamProvider.openStream(resolvedStreamable, client, start),
                        contentLength - start
                    )
                }
            ).toMedia()
        }
    }

    suspend fun loadTrack(track: Track): Track {
        deezerExtension.handleArlExpiration()

        if (track.type == Track.Type.Podcast) {
            return track
        }

        val isMp3Misc = track.extras["FILESIZE_MP3_MISC"]?.let { it != "0" } ?: false

        val streamables = if (isMp3Misc) {
            listOf(
                Streamable.server(
                    id = "$placeholderPrefix${track.id}:mp3",
                    quality = 0,
                    title = "MP3",
                    extras = mapOf(
                        "TRACK_TOKEN" to track.extras["TRACK_TOKEN"].orEmpty(),
                        "FALLBACK_ID" to track.extras["FALLBACK_ID"].orEmpty()
                    )
                )
            )
        } else {
            val flacAvailability = checkFlac(track)
            DeezerAudioQuality.options(flacAvailability).map { quality ->
                val qualityValue = DeezerAudioQuality.rank(quality)
                val qualityTitle = DeezerAudioQuality.serverTitle(quality, flacAvailability)
                Streamable.server(
                    id = "$placeholderPrefix${track.id}:$quality",
                    quality = qualityValue,
                    title = qualityTitle,
                    extras = mapOf(
                        "TRACK_TOKEN" to track.extras["TRACK_TOKEN"].orEmpty(),
                        "FALLBACK_ID" to track.extras["FALLBACK_ID"].orEmpty()
                    )
                )
            }
        }
        return track.copy(
            streamables = streamables
        )
    }

    private val placeholderPrefix = "dzp:"
}