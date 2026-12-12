package dev.jellyboost.feature.auth

import java.util.UUID

/** Property names of `Routes.SavedAccounts` / `Routes.SignInAs`: the keys their arguments arrive under. */
internal const val ARG_SERVER_ID = "serverId"
internal const val ARG_USER_NAME = "userName"

/** A malformed id is a server that cannot be found, not a crash. */
internal fun String.toUuidOrNull(): UUID? =
    try {
        UUID.fromString(this)
    } catch (_: IllegalArgumentException) {
        null
    }
