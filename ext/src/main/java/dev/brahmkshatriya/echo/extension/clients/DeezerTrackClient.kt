package dev.brahmkshatriya.echo.extension.clients

import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Streamable.Media.Companion.toMedia
import dev.brahmkshatriya.echo.common.models.Streamable.Source.Companion.toSource
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.extension.AudioStreamProvider
import dev.brahmkshatriya.echo.extension.AudioQuality
import dev.brahmkshatriya.echo.extension.DeezerAudioQuality
import dev.brahmkshatriya.echo.extension.DeezerApi
import dev.brahmkshatriya.echo.extension.DeezerExtension
import dev.brahmkshatriya.echo.extension.DeezerParser
import dev.brahmkshatriya.echo.extension.Utils
import dev.brahmkshatriya.echo.extension.Utils.asObject
import dev.brahmkshatriya.echo.extension.Utils.str
import kotlinx.coroutines.CancellationException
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

    private suspend fun createStreamableForQuality(track: Track, quality: String): Streamable {
        return try {
            val currentTrackId = track.id
            val mediaJson =
                if (quality != "128" && quality != "mp3") api.getMediaUrl(track, quality)
                else api.getMP3MediaUrl(track, quality == "128")
            var reportedFormat = DeezerAudioQuality.reportedFormat(mediaJson)
            val mjString = mediaJson.toString()
            if (mjString.contains("License token has no sufficient rights on requested media")) createStreamableForQuality(track, "128")
            val trackJsonData = mediaJson["data"]?.jsonArray?.firstOrNull()?.asObject()
            val mediaIsEmpty = trackJsonData?.get("media")?.jsonArray?.isEmpty() == true

            val (finalUrl, fallbackTrack) = when {
                mjString.contains("Track token has no sufficient rights on requested media") || mediaIsEmpty -> {
                    val fallBackId = track.extras["FALLBACK_ID"].orEmpty()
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

            Streamable.server(
                id = finalUrl,
                quality = qualityValue,
                title = qualityTitle,
                extras = mapOf(
                    "key" to Utils.createBlowfishKey(keySourceId),
                    DeezerAudioQuality.REPORTED to reportedFormat.name
                )
            )
        } catch (e: Exception) {
            when (quality) {
                "flac" -> createStreamableForQuality(track, "320")
                "320" -> createStreamableForQuality(track, "128")
                "128" -> throw Exception("Song not available")
                else -> throw Exception("Song not available")
            }
        }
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
            val requested = AudioQuality.fromStored(streamable.extras[DeezerAudioQuality.REQUESTED])
            val isFlacRequest = streamable.id.startsWith(placeholderPrefix) &&
                streamable.id.substringAfterLast(':') == "flac"
            if (isFlacRequest) {
                val quality = if (requested == AudioQuality.FLAC_HI_RES) requested else AudioQuality.FLAC
                // Reuse the same HEAD request; use only declared format evidence for the UI.
                val content = Utils.getContentInfo(resolvedStreamable.id, client)
                val reported = AudioQuality.fromStored(resolvedStreamable.extras[DeezerAudioQuality.REPORTED])
                val decision = DeezerAudioQuality.decide(reported, content.mime)
                deezerExtension.recordQuality(quality, decision)
                Streamable.Source.Raw(
                    id = resolvedStreamable.id,
                    quality = decision.format.rank,
                    title = DeezerAudioQuality.sourceTitle(decision, deezerExtension.qualityLabelsInItalian()),
                    streamProvider = Streamable.InputProvider { start, _ ->
                        Pair(
                            AudioStreamProvider.openStream(resolvedStreamable, client, start),
                            content.length - start
                        )
                    }
                ).toMedia()
            } else {
                val contentLength = Utils.getContentLength(resolvedStreamable.id, client)
                Streamable.InputProvider { start, _ ->
                    Pair(
                        AudioStreamProvider.openStream(resolvedStreamable, client, start),
                        contentLength - start
                    )
                }.toSource(id = resolvedStreamable.id).toMedia()
            }
        }
    }

    private data class DetailEntry(val sizes: Map<String, String>, val time: Long)
    private val detailCache = LinkedHashMap<String, DetailEntry>(128, 0.75f, true)
    private val detailCacheLock = Any()

    // Cache only catalog format metadata, never a playback URL, token or audio payload.
    private fun cachedDetail(id: String): Map<String, String>? = synchronized(detailCacheLock) {
        val entry = detailCache[id] ?: return@synchronized null
        val ttl = if (entry.sizes.isEmpty()) 15_000_000_000L else 180_000_000_000L
        if (System.nanoTime() - entry.time < ttl) entry.sizes else {
            detailCache.remove(id)
            null
        }
    }

    private fun rememberDetail(id: String, sizes: Map<String, String>) = synchronized(detailCacheLock) {
        detailCache[id] = DetailEntry(sizes, System.nanoTime())
        while (detailCache.size > 128) {
            val iterator = detailCache.entries.iterator()
            if (iterator.hasNext()) { iterator.next(); iterator.remove() }
        }
    }

    private suspend fun confirmedFlac(track: Track): AudioQuality? {
        val hiRes = deezerExtension.hiResQualityEnabled()
        val catalog = DeezerAudioQuality.flacAvailability(track.extras, hiRes)
        deezerExtension.recordFlacAvailability(catalog.status, detail = false)
        val catalogQuality = catalog.quality
        if (catalogQuality != null) return catalogQuality
        if (track.id.isBlank()) return null

        // Listing/shelf metadata can omit FLAC sizes or use zero placeholders.
        // Query the existing account metadata endpoint once, only when needed.
        // No media URL resolution or audio probing is performed here.
        val cached = cachedDetail(track.id)
        val sizes = if (cached != null) {
            deezerExtension.recordFlacDetailLookup(cacheHit = true)
            cached
        } else {
            deezerExtension.recordFlacDetailLookup()
            try {
                DeezerAudioQuality.detailSizes(api.track(track.id), track.id).also {
                    rememberDetail(track.id, it)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                deezerExtension.recordFlacDetailLookup(failed = true)
                emptyMap()
            }
        }
        val detail = DeezerAudioQuality.flacAvailability(sizes, hiRes)
        deezerExtension.recordFlacAvailability(detail.status, detail = true)
        return detail.quality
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
            val flac = confirmedFlac(track)
            DeezerAudioQuality.standardChoices(flac).map { quality ->
                val qualityValue = when (quality) {
                    "flac" -> flac?.rank ?: 9
                    "320" -> 6
                    "128" -> 3
                    else -> 0
                }
                val qualityTitle = when (quality) {
                    "flac" -> DeezerAudioQuality.requestTitle(flac ?: AudioQuality.FLAC,
                        deezerExtension.qualityLabelsInItalian())
                    "320" -> "320kbps"
                    "128" -> "128kbps"
                    else -> "UNKNOWN"
                }
                Streamable.server(
                    id = "$placeholderPrefix${track.id}:$quality",
                    quality = qualityValue,
                    title = qualityTitle,
                    extras = buildMap {
                        put("TRACK_TOKEN", track.extras["TRACK_TOKEN"].orEmpty())
                        put("FALLBACK_ID", track.extras["FALLBACK_ID"].orEmpty())
                        if (quality == "flac" && flac != null) put(DeezerAudioQuality.REQUESTED, flac.name)
                    }
                )
            }
        }
        return track.copy(
            streamables = streamables
        )
    }

    private val placeholderPrefix = "dzp:"
}