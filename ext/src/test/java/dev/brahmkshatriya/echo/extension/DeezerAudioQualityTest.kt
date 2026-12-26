package dev.brahmkshatriya.echo.extension

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class DeezerAudioQualityTest {
    @Test fun missingFlacMetadataNeverHidesEitherMp3Choice() {
        for (extras in listOf(
            emptyMap(),
            mapOf("FILESIZE_FLAC" to "0", "FILESIZE_FLAC_24" to "-1"),
            mapOf("FILESIZE_FLAC" to "invalid", "FILESIZE_MP3_320" to "0"),
            mapOf("FILESIZE_MP3_128" to "1", "FILESIZE_MP3_320" to "0")
        )) {
            val flac = DeezerAudioQuality.flacChoice(extras, true)
            assertNull(flac)
            assertEquals(listOf("320", "128"), DeezerAudioQuality.standardChoices(flac))
        }
    }

    @Test fun knownFlacAddsOnlyAFlacChoiceAndPreservesBothMp3Options() {
        val flac = DeezerAudioQuality.flacChoice(mapOf("FILESIZE_FLAC" to "10000000"), false)
        assertEquals(AudioQuality.FLAC, flac)
        assertEquals(listOf("flac", "320", "128"), DeezerAudioQuality.standardChoices(flac))
        assertEquals("FLAC (richiesta)", DeezerAudioQuality.requestTitle(AudioQuality.FLAC, true))
    }

    @Test fun hiresIsConditionalAndDoesNotInventSeparateRequests() {
        val extras = mapOf("FILESIZE_FLAC" to "10000000", "FILESIZE_FLAC_24" to "20000000")
        assertEquals(AudioQuality.FLAC_HI_RES, DeezerAudioQuality.flacChoice(extras, true))
        assertEquals(AudioQuality.FLAC, DeezerAudioQuality.flacChoice(extras, false))
        assertNull(DeezerAudioQuality.flacChoice(mapOf("FILESIZE_FLAC_24" to "1234"), false))
        assertEquals(listOf("flac", "320", "128"), DeezerAudioQuality.standardChoices(AudioQuality.FLAC_HI_RES))
    }

    @Test fun metadataDistinguishesUnknownFromExplicitZero() {
        val unknown = DeezerAudioQuality.flacAvailability(emptyMap(), false)
        assertEquals(DeezerAudioQuality.Availability.UNKNOWN, unknown.status)
        assertEquals(DeezerAudioQuality.Availability.UNKNOWN,
            DeezerAudioQuality.flacAvailability(mapOf("FILESIZE_FLAC" to "-1"), false).status)
        assertEquals(DeezerAudioQuality.Availability.UNAVAILABLE,
            DeezerAudioQuality.flacAvailability(mapOf("FILESIZE_FLAC" to "0"), false).status)
        assertEquals(DeezerAudioQuality.Availability.UNKNOWN,
            DeezerAudioQuality.flacAvailability(mapOf("FILESIZE_FLAC" to "0"), true).status)
        assertEquals(DeezerAudioQuality.Availability.UNAVAILABLE,
            DeezerAudioQuality.flacAvailability(mapOf("FILESIZE_FLAC" to "0", "FILESIZE_FLAC_24" to "0"), true).status)
    }

    @Test fun detailedMetadataCanRestoreFlacWithoutChangingMp3() {
        val response = Json.parseToJsonElement(
            """{"results":{"DATA":{"SNG_ID":"42","FILESIZE_FLAC":"18000000","FILESIZE_FLAC_24":0}}}"""
        ).jsonObject
        val sizes = DeezerAudioQuality.detailSizes(response, "42")
        assertEquals(mapOf("FILESIZE_FLAC" to "18000000", "FILESIZE_FLAC_24" to "0"), sizes)
        val confirmed = DeezerAudioQuality.flacAvailability(sizes, true)
        assertEquals(DeezerAudioQuality.Availability.AVAILABLE, confirmed.status)
        assertEquals(listOf("flac", "320", "128"), DeezerAudioQuality.standardChoices(confirmed.quality))
    }

    @Test fun detailMetadataNeverConfirmsDifferentTrackOrFallback() {
        val response = Json.parseToJsonElement(
            """{"results":{"DATA":{"SNG_ID":"43","FILESIZE_FLAC":"100","FALLBACK":{"SNG_ID":"42","FILESIZE_FLAC":"500"}}}}"""
        ).jsonObject
        assertTrue(DeezerAudioQuality.detailSizes(response, "42").isEmpty())
        val blank = Json.parseToJsonElement("""{"results":{"DATA":{"FILESIZE_FLAC":"100"}}}""").jsonObject
        assertTrue(DeezerAudioQuality.detailSizes(blank, "42").isEmpty())
    }

    @Test fun zeroOrUnknownDetailStillPreservesMp3WithoutFalseFlac() {
        val response = Json.parseToJsonElement(
            """{"results":{"DATA":{"SNG_ID":"42","FILESIZE_FLAC":"0","FILESIZE_FLAC_24":"0"}}}"""
        ).jsonObject
        val availability = DeezerAudioQuality.flacAvailability(DeezerAudioQuality.detailSizes(response, "42"), true)
        assertEquals(DeezerAudioQuality.Availability.UNAVAILABLE, availability.status)
        assertEquals(listOf("320", "128"), DeezerAudioQuality.standardChoices(availability.quality))
        assertEquals(listOf("320", "128"),
            DeezerAudioQuality.standardChoices(DeezerAudioQuality.flacAvailability(emptyMap(), true).quality))
    }

    @Test fun onlySelectedMediaFormatIsUsedAndUnknownIsNotAssumed() {
        val response = Json.parseToJsonElement(
            """{"data":[{"media":[{"format":"MP3_128"},{"format":"FLAC_24"}]}]}"""
        ).jsonObject
        assertEquals(AudioQuality.MP3_128, DeezerAudioQuality.reportedFormat(response))
        for (raw in listOf("""{}""", """{"data":null}""", """{"data":[{"media":[{"format":{}}]}]}""")) {
            assertEquals(AudioQuality.UNKNOWN, DeezerAudioQuality.reportedFormat(Json.parseToJsonElement(raw).jsonObject))
        }
        assertEquals(AudioQuality.UNKNOWN, AudioQuality.fromProvider("secret-url-or-token"))
    }

    @Test fun mpegHeaderOverridesConflictingFlacDeclarationWithoutDecoderClaim() {
        val decision = DeezerAudioQuality.decide(AudioQuality.FLAC, "audio/mpeg; charset=binary")
        assertEquals(AudioQuality.MPEG, decision.format)
        assertEquals(DeezerAudioQuality.Evidence.CONFLICT, decision.evidence)
        assertTrue(DeezerAudioQuality.fallback(AudioQuality.FLAC, decision.format))
        assertTrue(DeezerAudioQuality.sourceTitle(decision, true).startsWith("MPEG"))
        assertFalse(DeezerAudioQuality.sourceTitle(decision, true).contains("FLAC"))
    }

    @Test fun genericHeadersDoNotConfirmLosslessOrHiRes() {
        val unknown = DeezerAudioQuality.decide(AudioQuality.UNKNOWN, "application/octet-stream")
        assertEquals(AudioQuality.UNKNOWN, unknown.format)
        assertEquals(DeezerAudioQuality.Evidence.UNKNOWN, unknown.evidence)
        assertEquals("Formato non confermato", DeezerAudioQuality.sourceTitle(unknown, true))
        assertFalse(DeezerAudioQuality.fallback(AudioQuality.FLAC, unknown.format))
        val flac = DeezerAudioQuality.decide(AudioQuality.UNKNOWN, "audio/flac")
        assertEquals(AudioQuality.FLAC, flac.format)
        assertEquals(DeezerAudioQuality.Evidence.HTTP, flac.evidence)
        val reported = DeezerAudioQuality.decide(AudioQuality.FLAC_HI_RES, "application/octet-stream")
        assertEquals(DeezerAudioQuality.Evidence.PROVIDER, reported.evidence)
        assertTrue(DeezerAudioQuality.sourceTitle(reported, false).endsWith("(API)"))
    }

    @Test fun diagnosticCountersAreSanitizedBoundedAndResettable() {
        val d = DeezerDiagnostics()
        val conflict = DeezerAudioQuality.decide(AudioQuality.FLAC, "audio/mpeg")
        d.recordQuality(AudioQuality.FLAC, conflict)
        d.configure(true)
        assertTrue(d.report(false, Locale.ENGLISH).contains("Quality resolutions: 0"))
        repeat(205) { d.recordQuality(AudioQuality.FLAC, conflict) }
        d.recordQuality(AudioQuality.FLAC_HI_RES, DeezerAudioQuality.decide(AudioQuality.FLAC, "audio/flac"))
        d.recordQuality(AudioQuality.FLAC, DeezerAudioQuality.decide(AudioQuality.UNKNOWN, "private-secret"))
        val report = d.report(false, Locale.ENGLISH)
        assertTrue(report.contains("Diagnostics schema: 2"))
        assertTrue(report.contains("Quality resolutions: 207"))
        assertTrue(report.contains("Quality fallbacks: 206"))
        assertTrue(report.contains("Quality evidence conflicts: 205"))
        assertTrue(report.contains("Unconfirmed formats: 1"))
        assertTrue(report.contains("FLAC -> MPEG [CONFLICT]: 205"))
        assertTrue(report.contains("Recent events (200/200)"))
        assertFalse(report.contains("private-secret"))
        d.reset()
        assertTrue(d.report(false, Locale.ENGLISH).contains("Quality resolutions: 0"))
        assertTrue(d.report(false, Locale.ENGLISH).contains("Recent events (0/200)"))
    }
}
