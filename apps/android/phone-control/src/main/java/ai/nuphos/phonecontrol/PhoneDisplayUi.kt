package ai.nuphos.phonecontrol

internal fun handoffLabel(move: PhoneDisplayState.Move): Int = when (move) {
    PhoneDisplayState.Move.TO_MAIN -> R.string.virtual_display_takeover
    PhoneDisplayState.Move.TO_VIRTUAL -> R.string.virtual_display_give_back
}

internal fun displayMessage(state: PhoneDisplayState): Int? = when (state) {
    PhoneDisplayState.Off, PhoneDisplayState.Main -> null
    PhoneDisplayState.Starting -> R.string.virtual_display_starting
    is PhoneDisplayState.Virtual -> if (state.hasTask) R.string.virtual_display_in_use else R.string.virtual_display_ready
    is PhoneDisplayState.Manual -> when {
        state.move != null -> R.string.virtual_display_moving
        state.error == "virtual_display_lost" -> R.string.virtual_display_manual_lost
        state.error == "virtual_display_audio_restore_failed" -> R.string.virtual_display_audio_restore_failed
        state.error != null -> R.string.virtual_display_move_failed
        else -> R.string.virtual_display_manual
    }
    is PhoneDisplayState.Unavailable -> when (state.error) {
        "shizuku_unavailable" -> R.string.virtual_shizuku_unavailable
        "shizuku_permission_denied" -> R.string.virtual_shizuku_permission
        "virtual_display_unsupported" -> R.string.virtual_display_unsupported
        "virtual_display_lost" -> R.string.virtual_display_lost
        "virtual_display_target_changed" -> R.string.virtual_display_target_changed
        "virtual_display_audio_restore_failed" -> R.string.virtual_display_audio_restore_failed
        else -> R.string.virtual_display_failed
    }
}
