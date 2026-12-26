package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.extension.DeezerAudioQuality.Format
import dev.brahmkshatriya.echo.extension.DeezerAudioQuality.FlacAvailability
import org.junit.Assert.*
import org.junit.Test

class DeezerAudioQualityTest {
    @Test fun preservesMp3AndOnlyRemovesFlacOnKnownUnavailable() {
        assertEquals(listOf("flac", "320", "128"), DeezerAudioQuality.options(FlacAvailability.CONFIRMED))
        assertEquals(listOf("320", "128"), DeezerAudioQuality.options(FlacAvailability.UNAVAILABLE))
        assertEquals(listOf("flac", "320", "128"), DeezerAudioQuality.options(FlacAvailability.UNVERIFIED))
        assertEquals("FLAC", DeezerAudioQuality.serverTitle("flac", FlacAvailability.CONFIRMED))
        assertEquals("FLAC (requested)", DeezerAudioQuality.serverTitle("flac", FlacAvailability.UNVERIFIED))
        assertEquals("320kbps", DeezerAudioQuality.serverTitle("320", FlacAvailability.UNVERIFIED))
        assertEquals("128kbps", DeezerAudioQuality.serverTitle("128", FlacAvailability.UNAVAILABLE))
    }

    @Test fun fallbackOrderIsBoundedAndNeverSkips320() {
        assertEquals("320", DeezerAudioQuality.next("flac"))
        assertEquals("128", DeezerAudioQuality.next("320"))
        assertNull(DeezerAudioQuality.next("128"))
        assertNull(DeezerAudioQuality.next("mp3"))
    }

    @Test fun genuineFlacAnd24BitArePreserved() {
        for (format in listOf("FLAC", "FLAC_24", "audio/flac")) {
            val reported = DeezerAudioQuality.reportedFormat(format)
            assertEquals(Format.FLAC, reported)
            assertTrue(DeezerAudioQuality.accepts("flac", reported))
            assertEquals("FLAC", DeezerAudioQuality.sourceTitle("flac", reported))
        }
    }

    @Test fun explicitMpegCannotBeLabeledFlac() {
        for (format in listOf("MP3_320", "MP3_128", "audio/mpeg")) {
            assertFalse(DeezerAudioQuality.accepts("flac", DeezerAudioQuality.reportedFormat(format)))
        }
        assertEquals(Format.MP3_320, DeezerAudioQuality.reportedFormat("FLAC", "MP3_320"))
        assertEquals(Format.MPEG, DeezerAudioQuality.reportedFormat("FLAC", "audio/mpeg"))
        assertFalse(DeezerAudioQuality.accepts("320", Format.MP3_128))
        assertTrue(DeezerAudioQuality.accepts("320", Format.MP3_320))
    }

    @Test fun missingFormatDoesNotEliminateFlacOr320() {
        val reported = DeezerAudioQuality.reportedFormat(null, "", "application/octet-stream")
        assertEquals(Format.UNKNOWN, reported)
        assertTrue(DeezerAudioQuality.accepts("flac", reported))
        assertTrue(DeezerAudioQuality.accepts("320", reported))
        assertEquals("FLAC (requested)", DeezerAudioQuality.sourceTitle("flac", reported))
        assertEquals("320kbps (requested)", DeezerAudioQuality.sourceTitle("320", reported))
    }
}
