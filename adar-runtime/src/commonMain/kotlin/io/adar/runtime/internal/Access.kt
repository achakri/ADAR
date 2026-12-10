package io.adar.runtime.internal

import io.adar.contracts.ADARError
import io.adar.contracts.ADARSession
import io.adar.contracts.AccessRequirement
import io.adar.contracts.AuthRequirement
import io.adar.contracts.DenialReason

/** Minimal fail-closed access check; moves into adar-security's PolicyEngine in Phase 2. */
internal fun accessDenial(
    subject: String,
    access: AccessRequirement,
    session: ADARSession,
    nowMillis: Long,
): ADARError.UnauthorizedOperation? {
    fun deny(reason: DenialReason) = ADARError.UnauthorizedOperation(subject, reason)
    if (access.authentication == AuthRequirement.NONE && access.permissions.isEmpty()) return null
    if (session !is ADARSession.Authenticated) return deny(DenialReason.NOT_AUTHENTICATED)
    if (session.expiresAtMillis?.let { it <= nowMillis } == true) return deny(DenialReason.SESSION_INVALID)
    if (access.authentication == AuthRequirement.RECENTLY_AUTHENTICATED &&
        nowMillis - session.authenticatedAtMillis > access.recentAuthMaxAgeMillis
    ) {
        return deny(DenialReason.REAUTH_REQUIRED)
    }
    if (!session.permissions.containsAll(access.permissions)) return deny(DenialReason.MISSING_PERMISSION)
    return null
}
