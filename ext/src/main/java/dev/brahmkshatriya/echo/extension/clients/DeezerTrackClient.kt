package dev.brahmkshatriya.echo.extension.clients

import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Streamable.Media.Companion.toMedia
import dev.brahmkshatriya.echo.common.models.Streamable.Source.Companion.toSource
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.extension.AudioStreamProvider
import dev.brahmkshatriya.echo.extension.AudioQuality
import dev.brahmkshatriya.echo.extension.DeezerAudioQuality
import dev.brahmkshatriya.echo.extension.QualityRequest
import dev.brahmkshatriya.echo.extension.DeezerApi
import dev.brahmkshatriya.echo.extension.DeezerExtension
import dev.brahmkshatriya.echo.extension.DeezerParser
import dev.brahmkshatriya.echo.extension.Utils
import dev.brahmkshatriya.echo.extension.Utils.asObject
import dev.brahmkshatriya.echo.extension.Utils.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import okhttp3.OkHttpClient

class DeezerTrackClient(private val deezerExtension: DeezerExtension, private val api: DeezerApi, private val parser: DeezerParser) {

    private val client by lazy { OkHttpClient() }

    private fun extractUrlFromJson(json: JsonObject): String? {
        val data = json["data"]?.jsonArray?.firstOrNull()?.asObject() ?: return null
        val media = data["media"]?.jsonArray?.firstOrNull()?.asObject() ?: return null
        val source = media["sources"]?.jsonArray?.getOrNull(1)?.asObject()
            ?: media["sources"]?.jsonArray?.firstOrNull()?.asObject()
            ?: return null
        return source.str("url")
    }

    private suspend fun resolveSingleQuality(track: Track, quality: String): Streamable {
        val currentTrackId = track.id
        val mediaJson =
            if (quality != "128" && quality != "mp3") api.getMediaUrl(track, quality)
            else api.getMP3MediaUrl(track, quality == "128")
        var reportedFormat = DeezerAudioQuality.reportedFormat(mediaJson)
        val mjString = mediaJson.toString()
        // A rejected quality follows the normal lower-quality chain.
        if (mjString.contains("License token has no sufficient rights on requested media")) {
            throw IllegalStateException("Requested quality unavailable")
        }
        val trackJsonData = mediaJson["data"]?.jsonArray?.firstOrNull()?.asObject()
        val mediaIsEmpty = trackJsonData?.get("media")?.jsonArray?.isEmpty() == true

        val (finalUrl, fallbackTrack) = when {
            mjString.contains("Track token has no sufficient rights on requested media") || mediaIsEmpty -> {
                val fallBackId = track.extras["FALLBACK_ID"].orEmpty()
                if (fallBackId.isBlank()) throw IllegalStateException("No alternate catalog item")
                if (quality == "128") {
                    val fallbackObject = api.track(fallBackId)
                    val resultOj = fallbackObject["results"]?.asObject()!!
                    val fallBackTrack = parser.run { resultOj.toTrack() }
                    val fbMediaJson = api.getMP3MediaUrl(fallBackTrack, true)
                    reportedFormat = DeezerAudioQuality.reportedFormat(fbMediaJson)
                    val url = extractUrlFromJson(fbMediaJson)!!
                    url to fallBackTrack
                } else {
                    val fallbackParsed = track.copy(id = fallBackId)
                    val fallbackMediaJson = api.getMediaUrl(fallbackParsed, quality)
                    reportedFormat = DeezerAudioQuality.reportedFormat(fallbackMediaJson)
                    val url = extractUrlFromJson(fallbackMediaJson)!!
                    url to fallbackParsed
                }
            }

            mjString.contains("An error occurred while decoding track token") -> {
                // Do not jump from FLAC directly to 128; the ordered fallback handles it.
                if (quality != "128" && quality != "mp3") throw IllegalStateException("Requested quality unavailable")
                val fallbackObject = api.track(currentTrackId)
                val resultOj = fallbackObject["results"]?.asObject()!!
                val fallBackTrack = parser.run { resultOj.toTrack() }
                val fbMediaJson = api.getMP3MediaUrl(fallBackTrack, true)
                reportedFormat = DeezerAudioQuality.reportedFormat(fbMediaJson)
                val url = extractUrlFromJson(fbMediaJson)!!
                url to fallBackTrack
            }

            else -> {
                val url = extractUrlFromJson(mediaJson)!!
                url to null
            }
        }

        val qualityValue = when (quality) {
            "flac" -> 9
            "320" -> 6
            "128" -> 3
            else -> 0
        }
        val qualityTitle = when (quality) {
            "flac" -> "FLAC"
            "320" -> "320kbps"
            "128" -> "128kbps"
            else -> "UNKNOWN"
        }
        val keySourceId = fallbackTrack?.id ?: currentTrackId

        return Streamable.server(
            id = finalUrl,
            quality = qualityValue,
            title = qualityTitle,
            extras = mapOf(
                "key" to Utils.createBlowfishKey(keySourceId),
                DeezerAudioQuality.REPORTED to reportedFormat.name
            )
        )
    }

    private data class ResolvedSource(val streamable: Streamable, val length: Long)

    suspend fun loadStreamableMedia(streamable: Streamable): Streamable.Media {
        deezerExtension.handleArlExpiration()
        if (!streamable.id.startsWith(placeholderPrefix)) {
            // Stable behavior for direct sources and podcasts.
            if (streamable.quality == 12) return streamable.id.toSource().toMedia()
            val length = Utils.getContentLength(streamable.id, client)
            return Streamable.InputProvider { start, _ ->
                Pair(AudioStreamProvider.openStream(streamable, client, start), length - start)
            }.toSource(id = streamable.id).toMedia()
        }

        val info = streamable.id.removePrefix(placeholderPrefix).split(":")
        val request = QualityRequest.fromKey(info.getOrNull(1) ?: "128")
        val track = Track(
            id = info[0],
            title = request.key,
            extras = mapOf(
                "TRACK_TOKEN" to streamable.extras["TRACK_TOKEN"].orEmpty(),
                "FALLBACK_ID" to streamable.extras["FALLBACK_ID"].orEmpty()
            )
        )
        val selection = DeezerAudioQuality.select(
            initial = request,
            resolve = { attempt ->
                val resolved = resolveSingleQuality(track, attempt.key)
                // Use the existing HEAD step for the selected candidate, not an audio probe.
                val content = Utils.getContentInfo(resolved.id, client)
                val reported = AudioQuality.fromStored(resolved.extras[DeezerAudioQuality.REPORTED])
                DeezerAudioQuality.Candidate(
                    ResolvedSource(resolved, content.length),
                    DeezerAudioQuality.decide(reported, content.mime)
                )
            },
            observe = deezerExtension::recordQualityAttempt
        )
        val (resolved, length) = selection.candidate.value
        val decision = selection.candidate.decision
        deezerExtension.recordQualityResult(request, selection.attempt, decision)

        return Streamable.Source.Raw(
            id = resolved.id,
            quality = decision.format.rank,
            title = DeezerAudioQuality.sourceTitle(decision, deezerExtension.qualityLabelsInItalian()),
            streamProvider = Streamable.InputProvider { start, _ ->
                Pair(AudioStreamProvider.openStream(resolved, client, start), length - start)
            }
        ).toMedia()
    }

    private val qualityOptions = listOf("flac", "320", "128")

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
            qualityOptions.map { quality ->
                val qualityValue = when (quality) {
                    "flac" -> 9
                    "320" -> 6
                    "128" -> 3
                    else -> 0
                }
                val qualityTitle = when (quality) {
                    "flac" -> "FLAC (Auto)"
                    "320" -> "320kbps"
                    "128" -> "128kbps"
                    else -> "UNKNOWN"
                }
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