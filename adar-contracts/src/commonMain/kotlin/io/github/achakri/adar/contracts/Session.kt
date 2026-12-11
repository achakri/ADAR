package io.github.achakri.adar.contracts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Supplied by the app's auth layer. Never carries tokens. */
@Serializable
public sealed interface ADARSession {
    /** Increments on every change. */
    public val epoch: Long

    @Serializable
    @SerialName("anonymous")
    public data class Anonymous(override val epoch: Long = 0) : ADARSession

    @Serializable
    @SerialName("authenticated")
    public data class Authenticated(
        override val epoch: Long,
        /** Opaque, non-PII reference. */
        val subjectRef: String,
        val permissions: Set<String>,
        val authenticatedAtMillis: Long,
        val expiresAtMillis: Long?,
    ) : ADARSession
}

/** Your authentication layer, as the runtime sees it. */
public fun interface SessionProvider {
    public fun session(): StateFlow<ADARSession>

    public companion object {
        private val anonymous = MutableStateFlow<ADARSession>(ADARSession.Anonymous())
        public val Anonymous: SessionProvider = SessionProvider { anonymous }
    }
}

/** Whether a signed-in user is needed. */
@Serializable
public enum class AuthRequirement { NONE, AUTHENTICATED, RECENTLY_AUTHENTICATED }

/** Access needed by a capability or a destination. */
@Serializable
public data class AccessRequirement(
    val authentication: AuthRequirement = AuthRequirement.NONE,
    val permissions: Set<String> = emptySet(),
    val recentAuthMaxAgeMillis: Long = 300_000,
) {
    public companion object {
        public val None: AccessRequirement = AccessRequirement()
    }
}

/** What running a capability can change. It decides cancellation, retries and confirmation. */
@Serializable
public enum class SideEffect { READ_ONLY, REVERSIBLE, SENSITIVE, FINANCIAL_OR_IRREVERSIBLE }
