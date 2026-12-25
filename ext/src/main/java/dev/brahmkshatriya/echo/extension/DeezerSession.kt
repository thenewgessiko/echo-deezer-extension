package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.settings.Settings
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.EventListener
import dev.brahmkshatriya.echo.extension.DeezerDiagnostics.Stage
import dev.brahmkshatriya.echo.extension.DeezerDiagnostics.Outcome

class DeezerSession(
    @Volatile var settings: Settings? = null,
    @Volatile var arlExpired: Boolean = false
) {

    internal val diagnostics = DeezerDiagnostics()

    internal fun syncDiagnostics(): Boolean {
        val enabled = settings?.getBoolean("deezer_diagnostics") == true
        diagnostics.configure(enabled)
        return enabled
    }

    internal fun diagnosticListener(call: Call): EventListener {
        syncDiagnostics()
        val stage = call.request().tag(Stage::class.java) ?: Stage.OTHER_HTTP
        val ticket = diagnostics.begin(stage, http = true) ?: return EventListener.NONE
        return DeezerHttpDiagnostics(diagnostics, ticket)
    }

    internal inline fun <T> observe(
        stage: Stage,
        classify: (T) -> Outcome = { value ->
            if (value == null || (value is Collection<*> && value.isEmpty())) Outcome.EMPTY else Outcome.OK
        },
        block: () -> T
    ): T {
        syncDiagnostics()
        return diagnostics.observe(stage, classify, block)
    }

    internal fun note(stage: Stage, outcome: Outcome = Outcome.OK) {
        syncDiagnostics()
        diagnostics.note(stage, outcome)
    }

    data class DeezerCredentials(
        val arl: String,
        val sid: String,
        val token: String,
        val userId: String,
        val licenseToken: String,
        val email: String,
        val pass: String
    )

    private val credentialsRef = AtomicReference(
        DeezerCredentials("", "", "", "", "", "", "")
    )

    var credentials: DeezerCredentials
        get() = credentialsRef.get()
        private set(value) = credentialsRef.set(value)

    fun updateCredentials(
        arl: String? = null,
        sid: String? = null,
        token: String? = null,
        userId: String? = null,
        licenseToken: String? = null,
        email: String? = null,
        pass: String? = null
    ) {
        credentialsRef.updateAndGet { current ->
            current.copy(
                arl = arl ?: current.arl,
                sid = sid ?: current.sid,
                token = token ?: current.token,
                userId = userId ?: current.userId,
                licenseToken = licenseToken ?: current.licenseToken,
                email = email ?: current.email,
                pass = pass ?: current.pass
            )
        }
    }

    fun isArlExpired(expired: Boolean) {
        arlExpired = expired
    }

    companion object {
        @Volatile
        private var instance: DeezerSession? = null

        fun getInstance(): DeezerSession {
            return instance ?: synchronized(this) {
                instance ?: DeezerSession().also { instance = it }
            }
        }
    }
}