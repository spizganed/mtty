package com.spizganed.mtty.daemon

import androidx.test.platform.app.InstrumentationRegistry
import com.spizganed.mtty.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Smoke tests against the mttyd that the Dev app runs on this phone. They skip (not fail) when mttyd is not up:
 * no Linux system installed yet, or the app never started it.
 */
class MttydSmokeTest {
    private lateinit var client: Mttyd

    @Before fun connect() {
        val files = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val token = files.listFiles().orEmpty().map { File(it, "root/.config/mtty/token") }
            .firstOrNull { it.isFile && it.length() > 0 }?.readText()?.trim()
        assumeTrue("No mttyd token: the Linux system is not set up", token != null)
        client = Mttyd("ws://127.0.0.1:${BuildConfig.MTTYD_PORT}")
        client.open(token!!)
        val up = runBlocking { withTimeoutOrNull(15_000) { client.connected.first { it } } }
        assumeTrue("mttyd does not answer on port ${BuildConfig.MTTYD_PORT}", up == true)
    }

    @After fun close() { if (::client.isInitialized) client.close() }

    @Test fun firstStateArrives() = runBlocking {
        withTimeout(15_000) { client.sessionsKnown.first { it } }
        assertTrue(client.connected.value)
    }

    @Test fun reconnectsAfterDrop() = runBlocking {
        withTimeout(15_000) { client.sessionsKnown.first { it } }
        // No public hook: cancel the socket the way a network failure does. The client retries after 2 s.
        val ws = Mttyd::class.java.getDeclaredField("ws").apply { isAccessible = true }
        (ws.get(client) as WebSocket).cancel()
        withTimeout(10_000) { client.connected.first { !it } }
        withTimeout(20_000) { client.connected.first { it } }
        // The new link asks for the list again: the list of sessions is current after the reconnect.
        client.sessionsKnown.value = false
        withTimeout(15_000) { client.sessionsKnown.first { it } }
    }

    @Test fun uploadIsAcknowledged() = runBlocking {
        val bytes = "mtty smoke".toByteArray()
        val uploaded = CompletableDeferred<Event.Uploaded>()
        val collector = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            client.events.collect { if (it is Event.Uploaded) uploaded.complete(it) }
        }
        try {
            assertTrue(client.uploadStream("smoke.txt", null, bytes.size.toLong()) { bytes.inputStream() })
            val path = withTimeout(5_000) { uploaded.await() }.path
            assertTrue(path, path.endsWith("smoke.txt"))
        } finally { collector.cancel() }
    }
}
