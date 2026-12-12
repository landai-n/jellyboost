package dev.jellyboost.core.ui.component

/** What an account chip says about the account it names. */
enum class AccountChipState {
    /** A token is held: a tap switches straight to it. */
    READY,

    /** The token is gone or was refused: a tap lands on sign-in. */
    NEEDS_SIGN_IN,

    /** A switch to this account is running. */
    SWITCHING,

    /** Long-pressed: asking whether to remove it from the device. */
    CONFIRM_REMOVE,
}
