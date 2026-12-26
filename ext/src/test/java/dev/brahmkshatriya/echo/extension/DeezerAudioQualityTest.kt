package dev.brahmkshatriya.echo.extension

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class DeezerAudioQualityTest {
    @Test fun excludesUnavailableHighQualityAndPreservesKnownMp3() {
        val choices = DeezerAudioQuality.choices(
            mapOf("FILESIZE_FLAC" to "0", "FILESIZE_FLAC_24" to "-1",
                "FILESIZE_MP3_320" to "10000000", "FILESIZE_MP3_128" to "5000000"),
            hiResEnabled = true
        )
        assertEquals(listOf(AudioQuality.MP3_320, AudioQuality.MP3_128), choices.map { it.quality })
        assertTrue(choices.none { it.request == "flac" })
    }

    @Test fun missingOrMalformedSizesUseNeutralAudioInsteadOfFakeFlac() {
        val choice = DeezerAudioQuality.choices(
            mapOf("FILESIZE_FLAC" to "unknown", "FILESIZE_MP3_320" to "0"), false
        ).single()
        assertEquals(AudioQuality.UNKNOWN, choice.quality)
        assertEquals("Audio (auto)", DeezerAudioQuality.requestTitle(choice.quality, true))
        assertEquals("128", choice.request)
    }

    @Test fun hiresIsConditionalAndDoesNotInventTwoSeparateRequests() {
        val extras = mapOf("FILESIZE_FLAC" to "10000000", "FILESIZE_FLAC_24" to "20000000")
        assertEquals(AudioQuality.FLAC_HI_RES, DeezerAudioQuality.choices(extras, true).single().quality)
        assertEquals(AudioQuality.FLAC, DeezerAudioQuality.choices(extras, false).single().quality)
        assertEquals(AudioQuality.UNKNOWN,
            DeezerAudioQuality.choices(mapOf("FILESIZE_FLAC_24" to "1234"), false).single().quality)
        assertEquals("FLAC (richiesta)", DeezerAudioQuality.requestTitle(AudioQuality.FLAC, true))
    }

    @Test fun existingMiscChoiceIsPreserved() {
        val choice = DeezerAudioQuality.choices(
            mapOf("FILESIZE_MP3_MISC" to "999", "FILESIZE_FLAC" to "999"), true
        ).single()
        assertEquals("mp3", choice.request)
        assertEquals(AudioQuality.MPEG, choice.quality)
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
