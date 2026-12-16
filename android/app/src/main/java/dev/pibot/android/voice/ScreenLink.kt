package dev.pibot.android.voice

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import okhttp3.WebSocket

internal data class ScreenState(
    val call: String? = null,
    val model: String? = null,
    val mode: String? = null,
    val message: String? = null,
)

/** A projection belongs to one physical socket, even when the same call resumes. */
internal object ScreenLink {
    private val main = Handler(Looper.getMainLooper())
    val state = MutableStateFlow(ScreenState())
    private var owner: WebSocket? = null
    var service: PhoneScreenService? = null
        private set

    fun attach(socket: WebSocket, call: String, model: String) = main.post {
        if (owner !== socket) service?.end()
        owner = socket
        state.value = ScreenState(call, model)
    }

    fun detach(socket: WebSocket?) {
        if (socket == null) return
        main.post {
            if (socket === owner) {
                service?.end()
                owner = null
                state.value = ScreenState()
            }
        }
    }

    fun receive(socket: WebSocket, event: JsonObject) = main.post {
        if (socket === owner) service?.receive(event)
    }

    fun bind(source: PhoneScreenService, call: String, mode: String): Boolean {
        if (owner == null || state.value.call != call || service != null) return false
        service = source
        state.value = state.value.copy(mode = mode, message = null)
        return true
    }

    fun release(source: PhoneScreenService, message: String?) {
        if (service !== source) return
        service = null
        state.value = state.value.copy(mode = null, message = message)
    }

    fun send(source: PhoneScreenService, event: JsonObject): Boolean =
        service === source && owner?.send(event.toString()) == true
}
