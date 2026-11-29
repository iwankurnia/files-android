package com.iwankurnia.files.feature.network.sendtopc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** A file going one way right now. */
data class PcTransfer(
    /** True: PC → phone. */
    val receiving: Boolean,
    val name: String,
    /** This file's place in the batch the browser sent (1-based) and the batch size. */
    val index: Int,
    val count: Int,
    val done: Long,
    val total: Long,
) {
    val fraction: Float get() = if (total <= 0) 1f else (done.toFloat() / total).coerceIn(0f, 1f)
}

/** A browser that typed the right code. */
data class PcClient(
    val id: String,
    val ip: String,
    /** The PC's name when the Wi-Fi's DNS knows it ("DESKTOP-7QK2"), else null. */
    val hostName: String?,
    /** "Chrome on Windows". */
    val agent: String,
    val since: Long,
    val transfer: PcTransfer? = null,
)

data class SendToPcUi(
    val phase: Phase = Phase.OFF,
    val url: String = "",
    val code: String = "",
    val fingerprint: String = "",
    /** Approved browsers. */
    val clients: List<PcClient> = emptyList(),
    /** Browsers waiting for Allow / Block on the phone. */
    val waiting: List<PcClient> = emptyList(),
    val lockedOut: Boolean = false,
    /** Why it stopped or couldn't start, shown on the screen. */
    val message: String? = null,
) {
    enum class Phase { OFF, STARTING, ON }
}

/** The bridge between the screen and [SendToPcService]: state out, approvals and disconnects in. */
object SendToPc {
    private val _state = MutableStateFlow(SendToPcUi())
    val state: StateFlow<SendToPcUi> get() = _state

    @Volatile internal var controls: Controls? = null

    interface Controls {
        fun approve(id: String)
        fun block(id: String)
        fun disconnect(id: String)
    }

    internal fun set(change: (SendToPcUi) -> SendToPcUi) = _state.update(change)

    fun approve(id: String) = controls?.approve(id)
    fun block(id: String) = controls?.block(id)
    fun disconnect(id: String) = controls?.disconnect(id)

    /** Before a new start: forget the last run's message. */
    fun clearMessage() = _state.update { it.copy(message = null) }
}
