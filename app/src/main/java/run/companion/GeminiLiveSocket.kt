package run.companion

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.IOException

/** Only setup is allowed before server acknowledgement. A closed socket invalidates buffered calls. */
internal class GeminiLiveSocket(client: OkHttpClient, request: Request, setup: JSONObject) {
    private val events = Channel<String>(96)
    @Volatile private var stopped = false
    @Volatile private var ready = false
    private val socket = client.newWebSocket(request, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!webSocket.send(setup.toString())) disconnect()
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length > 2_000_000 || !events.trySend(text).isSuccess) disconnect()
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            disconnect()
            webSocket.close(1000, null)
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = disconnect()
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = disconnect()
    })

    private fun disconnect() {
        stopped = true
        events.close(IOException())
    }

    suspend fun awaitSetup() {
        val first = withTimeoutOrNull(12_000L) { receive() } ?: throw IOException()
        if (first.optJSONObject("setupComplete") == null) throw IOException()
        ready = true
    }

    suspend fun receive(): JSONObject {
        val message = events.receive()
        if (stopped) throw IOException()
        return JSONObject(message)
    }

    fun send(frame: JSONObject) {
        if (!ready || stopped || socket.queueSize() > 96_000 || !socket.send(frame.toString())) throw IOException()
    }

    fun close() {
        stopped = true
        events.cancel()
        socket.cancel()
    }
}
