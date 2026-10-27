package com.spizganed.purrminal

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

data class Session(
    val name: String,
    val path: String,
    val window: String,
    val title: String,
    val busy: Boolean,
)

/** [branch] is null when the folder is not a git repo. */
data class Project(val name: String, val path: String, val branch: String?, val changed: Int)

data class Repo(val name: String, val private: Boolean, val description: String)

/** One message from agentd that the UI shows once: a capture, an upload path or an error. */
sealed interface Event {
    data class Captured(val text: String) : Event
    data class Uploaded(val path: String) : Event
    data class Failed(val error: String) : Event
    data class Trashed(val name: String, val to: String) : Event
    data class Cloned(val name: String) : Event
}

/**
 * The WebSocket link to agentd (docs/PROTOCOL.md). It connects again 2 s after a drop.
 * Every callback runs on the main thread.
 */
class Agentd(private val url: String) {
    val connected = MutableStateFlow(false)
    val sessions = MutableStateFlow<List<Session>>(emptyList())
    val projects = MutableStateFlow<List<Project>>(emptyList())
    val repos = MutableStateFlow<List<Repo>?>(null)
    val harness = MutableStateFlow(listOf("claude", "opencodeGO", "shell"))
    /** The attached session as agentd last reported it. */
    val current = MutableStateFlow<Session?>(null)
    val events = MutableSharedFlow<Event>(extraBufferCapacity = 8)

    /** Terminal bytes of the attached session. */
    var onBytes: (ByteArray) -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient()
    private var ws: WebSocket? = null
    private var token = ""
    private var closed = true

    fun open(token: String) {
        this.token = token
        closed = false
        connect()
    }

    fun close() {
        closed = true
        ws?.close(1000, null)
        ws = null
    }

    private fun connect() {
        val request = Request.Builder().url("$url/?token=$token").build()
        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = main.post {
                connected.value = true
                send("list")
            }.let {}

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                main.post { onBytes(data) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = JSONObject(text)
                main.post { handle(m) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = dropped(webSocket, reason)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                dropped(webSocket, t.message ?: "connection failed")
        })
    }

    private fun dropped(socket: WebSocket, reason: String) = main.post {
        if (socket !== ws) return@post
        connected.value = false
        if (reason == "bad token") events.tryEmit(Event.Failed("agentd refused the token"))
        if (!closed) main.postDelayed({ if (!closed) connect() }, 2000)
    }.let {}

    private fun handle(m: JSONObject) {
        when (m.optString("t")) {
            "sessions" -> {
                val list = m.getJSONArray("list")
                sessions.value = (0 until list.length()).map { session(list.getJSONObject(it)) }
                val h = m.getJSONArray("harness")
                harness.value = (0 until h.length()).map { h.getString(it) }
            }
            "status" -> {
                val s = m.optJSONObject("session")?.let(::session)
                current.value = s
                if (s != null) sessions.value = sessions.value.map { if (it.name == s.name) s else it }
            }
            "created" -> {
                send("list")
                attach(m.getString("session"))
            }
            "killed", "detached" -> send("list")
            "projects" -> {
                val list = m.getJSONArray("list")
                projects.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    val git = o.optJSONObject("git")
                    Project(o.getString("name"), o.getString("path"), git?.getString("branch"), git?.getInt("changed") ?: 0)
                }
            }
            "repos" -> {
                val list = m.getJSONArray("list")
                repos.value = (0 until list.length()).map {
                    val o = list.getJSONObject(it)
                    Repo(o.getString("nameWithOwner"), o.getBoolean("isPrivate"), o.optString("description"))
                }
            }
            "cloned" -> events.tryEmit(Event.Cloned(m.getString("name")))
            "trashed" -> events.tryEmit(Event.Trashed(m.getString("name"), m.getString("to")))
            "capture" -> events.tryEmit(Event.Captured(m.getString("text")))
            "uploaded" -> events.tryEmit(Event.Uploaded(m.getString("path")))
            "error" -> events.tryEmit(Event.Failed(m.getString("error")))
        }
    }

    private fun session(o: JSONObject) = Session(
        o.getString("name"), o.getString("path"), o.getString("window"), o.getString("title"), o.getBoolean("busy"),
    )

    /** The session the UI wants. The terminal view attaches it when it knows its size. */
    val wanted = MutableStateFlow<String?>(null)

    fun attach(name: String) {
        wanted.value = name
    }

    fun send(type: String, vararg fields: Pair<String, Any?>) {
        val o = JSONObject().put("t", type)
        for ((k, v) in fields) o.put(k, v)
        ws?.send(o.toString())
    }

    fun keys(data: ByteArray) {
        ws?.send(data.toByteString())
    }
}
