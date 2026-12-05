package com.maxkendall.speakercast.cast

import kotlinx.coroutines.flow.MutableStateFlow

sealed interface CastStatus {
    /** Not casting. [note] explains why the last session ended, if it wasn't the user's doing here. */
    data class Idle(val note: String? = null) : CastStatus
    data class Starting(val speaker: String) : CastStatus
    data class Casting(val speaker: String) : CastStatus
    data class Reconnecting(val speaker: String, val reason: String) : CastStatus
    data class Error(val message: String) : CastStatus

    val isActive: Boolean get() = this is Starting || this is Casting || this is Reconnecting
}

/** Process-wide cast status shared by the service, the activity and the Quick Settings tile. */
object CastState {
    val status = MutableStateFlow<CastStatus>(CastStatus.Idle())
}
