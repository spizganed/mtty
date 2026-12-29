package com.spizganed.mtty.daemon

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** A paired PC. [open]: its page is open now. [seen]: when its page was opened last, in ms. */
data class WebPc(val id: String, val name: String, val seen: Long, val open: Boolean)

/** mtty in the browser of a PC (`web.rs`). [code] pairs one PC until [codeEnds] (ms). [error]: why the page cannot be reached. [tailUrl]: its address with no port, through Tailscale. [print]: the start of the fingerprint of its certificate. */
data class WebState(val on: Boolean, val port: Int, val error: String?, val code: String?, val codeEnds: Long, val pcs: List<WebPc>, val tailUrl: String? = null, val print: String? = null)

/** The PC whose QR code the phone read: [ask] is its question, [name] and [from] (its address) are what it says. [yes]: the user let it in. */
data class WebScan(val ask: String, val name: String, val from: String, val yes: Boolean)

class WebClient(private val mttyd: Mttyd) {
    /** Null until mttyd answers. */
    val state = MutableStateFlow<WebState?>(null)

    /** The answer to [scan] and [let]. */
    val scanned = MutableStateFlow<WebScan?>(null)

    /** What the page picked in Settings, Look. */
    var onLook: ((JSONObject) -> Unit)? = null

    /** The pinned chats, after a pin on the page. */
    var onPins: ((Set<String>) -> Unit)? = null

    /** The names of the chats, after a PC gave one. */
    var onNames: ((Map<String, String>) -> Unit)? = null

    fun ask() { mttyd.send("web") }
    fun turn(on: Boolean) { mttyd.send("web", "on" to on) }
    fun newCode() { mttyd.send("web-code") }
    fun remove(id: String) { mttyd.send("web-remove", "id" to id) }

    /** Asks who shows this QR code. */
    fun scan(ask: String) { mttyd.send("web-scan", "ask" to ask) }
    fun let(ask: String) { mttyd.send("web-scan", "ask" to ask, "yes" to true) }

    fun handle(type: String, m: JSONObject): Boolean {
        if (type == "web-scan") { scanned.value = WebScan(m.getString("ask"), m.optString("name"), m.optString("from"), m.optBoolean("yes")); return true }
        if (type == "look") { onLook?.invoke(m.getJSONObject("look")); return true }
        if (type == "chat-pins") { m.getJSONArray("list").let { l -> onPins?.invoke(List(l.length()) { l.getString(it) }.toSet()) }; return true }
        if (type == "chat-names") { m.getJSONObject("names").let { o -> onNames?.invoke(o.keys().asSequence().associateWith(o::getString)) }; return true }
        if (type != "web") return false
        val pcs = m.getJSONArray("pcs")
        state.value = WebState(
            m.getBoolean("on"), m.getInt("port"), m.text("error"), m.text("code"), System.currentTimeMillis() + m.optLong("seconds") * 1000,
            List(pcs.length()) { i -> pcs.getJSONObject(i).let { WebPc(it.getString("id"), it.getString("name"), it.optLong("seen"), it.optBoolean("open")) } },
            m.text("tailUrl"), m.text("print"),
        )
        return true
    }
}
