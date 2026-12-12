package dev.jellyboost.core.network.model

import dev.jellyboost.core.common.AppError

/** What asking to become another saved account came to. The current session is unchanged unless [Switched]. */
sealed interface SwitchResult {
    data object Switched : SwitchResult

    /**
     * No token is held for that account, or its server refused the one that was: the account must sign in
     * again (password or Quick Connect, username prefilled). A refused token has been dropped.
     */
    data object NeedsSignIn : SwitchResult

    /** Local storage could not be read or written; nothing was switched. */
    data class Failed(
        val error: AppError,
    ) : SwitchResult
}
