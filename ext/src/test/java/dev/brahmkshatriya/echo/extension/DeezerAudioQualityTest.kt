package dev.brahmkshatriya.echo.extension

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class DeezerAudioQualityTest {
    private fun candidate(quality: AudioQuality) = DeezerAudioQuality.Candidate(
        quality, DeezerAudioQuality.Decision(quality, DeezerAudioQuality.Evidence.PROVIDER)
    )

    @Test fun trueFlacIsKeptWithoutLowerRequests() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.FLAC, { request ->
            attempts.add(request)
            candidate(AudioQuality.FLAC)
        })
        assertEquals(listOf(QualityRequest.FLAC), attempts)
        assertEquals(AudioQuality.FLAC, result.candidate.decision.format)
    }

    @Test fun failedFlacFallsBackTo320Then128InOrder() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.FLAC, { request ->
            attempts.add(request)
            if (request != QualityRequest.MP3_128) throw IllegalStateException("test unavailable")
            candidate(AudioQuality.MP3_128)
        })
        assertEquals(listOf(QualityRequest.FLAC, QualityRequest.MP3_320, QualityRequest.MP3_128), attempts)
        assertEquals(QualityRequest.MP3_128, result.attempt)
        assertEquals(AudioQuality.MP3_128, result.candidate.decision.format)
    }

    @Test fun successful320StopsFallback() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.FLAC, { request ->
            attempts.add(request)
            if (request == QualityRequest.FLAC) throw IllegalStateException("test unavailable")
            candidate(AudioQuality.MP3_320)
        })
        assertEquals(listOf(QualityRequest.FLAC, QualityRequest.MP3_320), attempts)
        assertEquals(AudioQuality.MP3_320, result.candidate.decision.format)
    }

    @Test fun providerSupplied320IsAcceptedAsFirstFallback() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.FLAC, { request ->
            attempts.add(request)
            candidate(AudioQuality.MP3_320)
        })
        assertEquals(listOf(QualityRequest.FLAC), attempts)
        assertTrue(DeezerAudioQuality.isFallback(QualityRequest.FLAC, result.attempt, result.candidate.decision.format))
    }

    @Test fun known128FromFlacStillTries320FirstAndCanReuse128() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.FLAC, { request ->
            attempts.add(request)
            if (request == QualityRequest.MP3_320) throw IllegalStateException("test unavailable")
            candidate(AudioQuality.MP3_128)
        })
        assertEquals(listOf(QualityRequest.FLAC, QualityRequest.MP3_320), attempts)
        assertEquals(AudioQuality.MP3_128, result.candidate.decision.format)
    }

    @Test fun mpegWithoutKnownBitrateTries320() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.FLAC, { request ->
            attempts.add(request)
            candidate(if (request == QualityRequest.FLAC) AudioQuality.MPEG else AudioQuality.MP3_320)
        })
        assertEquals(listOf(QualityRequest.FLAC, QualityRequest.MP3_320), attempts)
        assertEquals(AudioQuality.MP3_320, result.candidate.decision.format)
    }

    @Test fun missingFormatMetadataDoesNotDisablePotentialFlac() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.FLAC, { request ->
            attempts.add(request)
            DeezerAudioQuality.Candidate("source", DeezerAudioQuality.decide(AudioQuality.UNKNOWN, "application/octet-stream"))
        })
        assertEquals(listOf(QualityRequest.FLAC), attempts)
        assertEquals("Formato non confermato", DeezerAudioQuality.sourceTitle(result.candidate.decision, true))
    }

    @Test fun manual128NeverTriesHigherFormat() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        val result = DeezerAudioQuality.select(QualityRequest.MP3_128, { request ->
            attempts.add(request)
            candidate(AudioQuality.MP3_128)
        })
        assertEquals(listOf(QualityRequest.MP3_128), attempts)
        assertEquals(AudioQuality.MP3_128, result.candidate.decision.format)
    }

    @Test fun cancellationDoesNotStartFallback() = runBlocking {
        val attempts = mutableListOf<QualityRequest>()
        try {
            DeezerAudioQuality.select<String>(QualityRequest.FLAC, { request ->
                attempts.add(request)
                throw CancellationException("cancelled")
            })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {}
        assertEquals(listOf(QualityRequest.FLAC), attempts)
    }

    @Test fun providerAndHttpEvidenceDoNotInventFlac() {
        val response = Json.parseToJsonElement(
            """{"data":[{"media":[{"format":"MP3_320"},{"format":"FLAC_24"}]}]}"""
        ).jsonObject
        assertEquals(AudioQuality.MP3_320, DeezerAudioQuality.reportedFormat(response))
        val mismatch = DeezerAudioQuality.decide(AudioQuality.FLAC, "audio/mpeg")
        assertEquals(AudioQuality.MPEG, mismatch.format)
        assertEquals(DeezerAudioQuality.Evidence.CONFLICT, mismatch.evidence)
        assertFalse(DeezerAudioQuality.sourceTitle(mismatch, true).contains("FLAC"))
        assertEquals(AudioQuality.FLAC, DeezerAudioQuality.decide(AudioQuality.UNKNOWN, "audio/flac").format)
    }

    @Test fun qualityReportIsBoundedAndResettable() {
        val diagnostics = DeezerDiagnostics()
        diagnostics.configure(true)
        repeat(205) {
            diagnostics.recordQualityAttempt(QualityRequest.FLAC, DeezerAudioQuality.AttemptOutcome.UNAVAILABLE)
        }
        diagnostics.recordQualityAttempt(QualityRequest.MP3_320, DeezerAudioQuality.AttemptOutcome.RESOLVED)
        diagnostics.recordQualityResult(QualityRequest.FLAC, QualityRequest.MP3_320,
            DeezerAudioQuality.decide(AudioQuality.MP3_320, "audio/mpeg"))
        val report = diagnostics.report(false, Locale.ENGLISH)
        assertTrue(report.contains("Quality fallbacks: 1"))
        assertTrue(report.contains("FLAC.UNAVAILABLE: 205"))
        assertTrue(report.contains("FLAC -> MP3_320"))
        assertTrue(report.contains("Recent events (200/200)"))
        diagnostics.reset()
        assertTrue(diagnostics.report(false, Locale.ENGLISH).contains("Quality fallbacks: 0"))
    }
}
