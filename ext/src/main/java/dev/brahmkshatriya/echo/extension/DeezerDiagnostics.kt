package dev.brahmkshatriya.echo.extension

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException

/** Per-extension, opt-in and bounded. Only fixed labels and numeric metrics enter the report. */
internal class DeezerDiagnostics(private val clock: () -> Long = System::nanoTime) {
    companion object {
        const val VERSION = "v1.0.1-dev.4"
        const val LIMIT = 200
    }
    enum class Stage {
        AUTH_USER_DATA, AUTH_ARL, AUTH_SID, AUTH_TOKEN, AUTH_ATTEMPT,
        AUTH_EXPIRED, AUTH_RETRY, AUTH_RECOVERY, AUTH_REQUIRED,
        HOME, LIBRARY, SEARCH, SEARCH_SUGGESTIONS, SEARCH_HISTORY,
        TRACK, ALBUM, ARTIST, PLAYLIST, SHOW, RADIO, FAVORITE_WRITE,
        PLAYLIST_WRITE, SETTINGS_WRITE, LISTEN_EVENT, LYRICS_AUTH, LYRICS,
        OTHER_HTTP, GATEWAY_RESPONSE, APP_RESPONSE, LYRICS_RESPONSE, JSON_DECODE,
        HOME_LOAD, LIBRARY_LOAD, SEARCH_LOAD, TRACK_LOAD, STREAM_RESOLVE,
        ALBUM_LOAD, ARTIST_LOAD, PLAYLIST_LOAD, RADIO_LOAD, LYRICS_LOAD, LOGIN
    }
    enum class Outcome { OK, EMPTY, HTTP_ERROR, API_ERROR, IO, TIMEOUT, DNS, TLS, CANCELLED, ERROR }
    data class Ticket(val generation: Long, val stage: Stage, val start: Long, val http: Boolean)
    private var enabled = false
    private var generation = 0L
    private var start = clock()
    private var active = 0
    private var peak = 0
    private var requests = 0L
    private var success = 0L
    private var errors = 0L
    private var empty = 0L
    private var apiErrors = 0L
    private var operationErrors = 0L
    private var authRetries = 0L
    private var authRecoveries = 0L
    private var cancellations = 0L
    private var exchanges = 0L
    private var additionalExchanges = 0L
    private val counters = linkedMapOf<Pair<Stage, Outcome>, Long>()
    private val statuses = sortedMapOf<Int, Long>()
    private val events = ArrayDeque<String>()
    private var qualityResolutions = 0L
    private var qualityFallbacks = 0L
    private var qualityUnconfirmed = 0L
    private var qualityConflicts = 0L
    private val qualityAttempts = linkedMapOf<Pair<QualityRequest, DeezerAudioQuality.AttemptOutcome>, Long>()
    private val qualityResults = linkedMapOf<Triple<QualityRequest, AudioQuality, DeezerAudioQuality.Evidence>, Long>()

    @Synchronized fun configure(value: Boolean) {
        if (enabled == value) return
        enabled = value
        reset()
    }

    @Synchronized fun reset() {
        generation++
        start = clock()
        active = 0; peak = 0
        requests = 0; success = 0; errors = 0; empty = 0; cancellations = 0
        exchanges = 0; additionalExchanges = 0
        apiErrors = 0; operationErrors = 0; authRetries = 0; authRecoveries = 0
        counters.clear(); statuses.clear(); events.clear()
        qualityResolutions = 0; qualityFallbacks = 0; qualityUnconfirmed = 0; qualityConflicts = 0
        qualityAttempts.clear(); qualityResults.clear()
    }

    @Synchronized fun begin(stage: Stage, http: Boolean = false): Ticket? {
        if (!enabled) return null
        active++
        peak = maxOf(peak, active)
        if (http) requests++
        return Ticket(generation, stage, clock(), http)
    }

    @Synchronized fun exchange(ticket: Ticket, number: Int) {
        if (!enabled || ticket.generation != generation) return
        exchanges++
        if (number > 1) additionalExchanges++
    }

    @Synchronized fun status(ticket: Ticket, code: Int) {
        if (!enabled || ticket.generation != generation || code !in 100..599) return
        statuses[code] = (statuses[code] ?: 0L) + 1L
    }

    @Synchronized fun finish(ticket: Ticket, outcome: Outcome, status: Int? = null, attempts: Int = 0) {
        if (!enabled || ticket.generation != generation) return
        active = (active - 1).coerceAtLeast(0)
        if (ticket.http) when (outcome) {
            Outcome.OK -> success++
            Outcome.CANCELLED -> cancellations++
            else -> errors++
        } else {
            when (outcome) {
                Outcome.EMPTY -> empty++
                Outcome.API_ERROR -> apiErrors++
                Outcome.OK, Outcome.CANCELLED -> Unit
                else -> operationErrors++
            }
            if (ticket.stage == Stage.AUTH_RETRY) authRetries++
            if (ticket.stage == Stage.AUTH_RECOVERY && outcome == Outcome.OK) authRecoveries++
        }
        val key = ticket.stage to outcome
        counters[key] = (counters[key] ?: 0L) + 1L
        val ms = ((clock() - ticket.start) / 1_000_000L).coerceAtLeast(0)
        val seconds = ((clock() - start) / 1_000_000_000L).coerceAtLeast(0)
        val httpDetail = if (ticket.http) " | exchanges=$attempts" +
            (status?.takeIf { it in 100..599 }?.let { " | HTTP $it" } ?: "") else ""
        // Successfully decoded JSON is counted without flooding the recent history.
        if (outcome == Outcome.OK && ticket.stage == Stage.JSON_DECODE) return
        if (events.size == LIMIT) events.removeFirst()
        events.addLast("+${seconds}s [${outcome.name}] ${ticket.stage.name} | ${ms}ms$httpDetail")
    }

    /** Do not inspect exception messages, stack traces, URL paths, IDs or payloads. */
    fun errorType(error: Throwable): Outcome {
        var current: Throwable? = error
        var fallback = Outcome.ERROR
        repeat(8) {
            when (current ?: return fallback) {
                is CancellationException -> return Outcome.CANCELLED
                is SocketTimeoutException -> return Outcome.TIMEOUT
                is UnknownHostException -> return Outcome.DNS
                is SSLException -> return Outcome.TLS
                is IOException -> fallback = Outcome.IO
                else -> Unit
            }
            current = current?.cause
        }
        return fallback
    }

    /** For non-HTTP work such as decoding and stream resolution; never changes the result. */
    inline fun <T> observe(
        stage: Stage,
        classify: (T) -> Outcome = { value ->
            if (value == null || (value is Collection<*> && value.isEmpty())) Outcome.EMPTY else Outcome.OK
        },
        block: () -> T
    ): T {
        val ticket = begin(stage) ?: return block()
        var outcome = Outcome.OK
        try {
            val value = block()
            outcome = classify(value)
            return value
        } catch (e: Throwable) {
            outcome = errorType(e)
            throw e
        } finally {
            finish(ticket, outcome)
        }
    }

    fun note(stage: Stage, outcome: Outcome = Outcome.OK) {
        begin(stage)?.let { finish(it, outcome) }
    }

    private fun qualityEvent(event: String) {
        val seconds = ((clock() - start) / 1_000_000_000L).coerceAtLeast(0)
        if (events.size == LIMIT) events.removeFirst()
        events.addLast("+${seconds}s [QUALITY] $event")
    }

    @Synchronized fun recordQualityAttempt(request: QualityRequest, outcome: DeezerAudioQuality.AttemptOutcome) {
        if (!enabled) return
        val key = request to outcome
        qualityAttempts[key] = (qualityAttempts[key] ?: 0L) + 1
        qualityEvent("${request.name} | ${outcome.name}")
    }

    @Synchronized fun recordQualityResult(request: QualityRequest, resolved: QualityRequest, decision: DeezerAudioQuality.Decision) {
        if (!enabled) return
        qualityResolutions++
        val fallback = DeezerAudioQuality.isFallback(request, resolved, decision.format)
        if (fallback) qualityFallbacks++
        if (decision.format == AudioQuality.UNKNOWN) qualityUnconfirmed++
        if (decision.evidence == DeezerAudioQuality.Evidence.CONFLICT) qualityConflicts++
        val key = Triple(request, decision.format, decision.evidence)
        qualityResults[key] = (qualityResults[key] ?: 0L) + 1
        qualityEvent("${request.name} -> ${decision.format.name} | via=${resolved.name} | evidence=${decision.evidence.name}" +
            if (fallback) " | fallback" else "")
    }

    @Synchronized fun report(signedIn: Boolean, locale: Locale, expired: Boolean = false): String {
        if (!enabled) return ""
        return buildString {
            appendLine("Deezer Diagnostic Report")
            appendLine("Version: $VERSION")
            appendLine("Diagnostics schema: 2")
            appendLine("Session seconds: ${((clock() - start) / 1_000_000_000L).coerceAtLeast(0)}")
            appendLine("Locale: ${Locale(locale.language, locale.country).toLanguageTag()}")
            appendLine("Session: ${if (signedIn) "signed in" else "guest"}")
            appendLine("Authentication: ${if (expired) "expired" else "no expiry flagged"}")
            appendLine("HTTP calls: $requests")
            appendLine("Successful requests: $success")
            appendLine("HTTP / network errors: $errors")
            appendLine("Cancelled requests: $cancellations")
            appendLine("Gateway / API response errors: $apiErrors")
            appendLine("Operation errors: $operationErrors")
            appendLine("Authentication retries: $authRetries")
            appendLine("Authentication recoveries: $authRecoveries")
            appendLine("HTTP exchanges: $exchanges")
            appendLine("Additional exchanges (retry/redirect): $additionalExchanges")
            appendLine("Empty operation results: $empty")
            appendLine("Active observations: $active")
            appendLine("Peak concurrent observations: $peak")
            appendLine("Quality resolutions: $qualityResolutions")
            appendLine("Quality fallbacks: $qualityFallbacks")
            appendLine("Unconfirmed formats: $qualityUnconfirmed")
            appendLine("Quality evidence conflicts: $qualityConflicts")
            appendLine("Quality attempts:")
            qualityAttempts.forEach { (key, count) ->
                appendLine("  ${key.first.name}.${key.second.name}: $count")
            }
            appendLine("Quality results (requested -> reported; not decoder verification):")
            qualityResults.forEach { (key, count) ->
                appendLine("  ${key.first.name} -> ${key.second.name} [${key.third.name}]: $count")
            }
            appendLine("HTTP statuses:")
            statuses.forEach { (code, count) -> appendLine("  $code: $count") }
            appendLine("Operation counters:")
            counters.forEach { (key, count) -> appendLine("  ${key.first.name}.${key.second.name}: $count") }
            appendLine("Recent events (${events.size}/$LIMIT):")
            events.forEach { appendLine(it) }
        }
    }
}
