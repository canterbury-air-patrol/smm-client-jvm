package org.canterburyairpatrol.smm

/**
 * A signed-in session to restore later with [SmmClient.withSession].
 *
 * Both values grant the user's access until the session expires or is logged out. Store them as
 * carefully as a password.
 */
class SmmSession(val id: String, val csrfToken: String) {
    init {
        require(listOf(id, csrfToken).all { value -> value.isNotEmpty() && value.all { it.code in 33..126 && it != ';' } }) {
            "Invalid SMM session"
        }
    }

    /** Omits the credentials, so that logging a session does not disclose them. */
    override fun toString() = "SmmSession"
}
