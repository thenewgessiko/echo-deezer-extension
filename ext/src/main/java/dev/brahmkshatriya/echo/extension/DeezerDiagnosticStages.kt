package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.extension.DeezerDiagnostics.Outcome
import dev.brahmkshatriya.echo.extension.DeezerDiagnostics.Stage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object DeezerDiagnosticStages {
    fun forMethod(method: String): Stage = when (method) {
        "deezer.getUserData" -> Stage.AUTH_USER_DATA
        "user.getArl" -> Stage.AUTH_ARL
        "page.get", "deezer.userMenu" -> Stage.HOME
        "deezer.pageProfile", "favorite_song.getList", "episode.bookmarkGetList" -> Stage.LIBRARY
        "deezer.pageSearch" -> Stage.SEARCH
        "search_getSuggestedQueries" -> Stage.SEARCH_SUGGESTIONS
        "user.addEntryInSearchHistory", "user.clearSearchHistory" -> Stage.SEARCH_HISTORY
        "deezer.pageTrack" -> Stage.TRACK
        "deezer.pageAlbum" -> Stage.ALBUM
        "deezer.pageArtist" -> Stage.ARTIST
        "deezer.pagePlaylist" -> Stage.PLAYLIST
        "deezer.pageShow" -> Stage.SHOW
        "radio.getUpNext", "radio.getUserRadio", "smart.getSmartRadio",
        "song.getSearchTrackMix" -> Stage.RADIO
        "album.addFavorite", "album.deleteFavorite", "artist.addFavorite",
        "artist.deleteFavorite", "favorite_song.add", "favorite_song.remove",
        "playlist.addFavorite", "playlist.deleteFavorite", "show.addFavorite",
        "show.deleteFavorite" -> Stage.FAVORITE_WRITE
        "playlist.addSongs", "playlist.deleteSongs", "playlist.create", "playlist.delete",
        "playlist.update", "playlist.updateOrder" -> Stage.PLAYLIST_WRITE
        "user.updateRecommendationCountry", "episode.bookmarkSet" -> Stage.SETTINGS_WRITE
        "log.listen" -> Stage.LISTEN_EVENT
        else -> Stage.OTHER_HTTP
    }

    private fun hasError(value: JsonElement?): Boolean = when (value) {
        null, JsonNull -> false
        is JsonObject -> value.isNotEmpty()
        is JsonArray -> value.isNotEmpty()
        is JsonPrimitive -> value.content.isNotBlank() && value.content !in setOf("false", "0", "null")
    }

    fun responseOutcome(result: JsonObject): Outcome =
        if (hasError(result["error"]) || hasError(result["errors"])) Outcome.API_ERROR
        else if (result.isEmpty()) Outcome.EMPTY else Outcome.OK
}
