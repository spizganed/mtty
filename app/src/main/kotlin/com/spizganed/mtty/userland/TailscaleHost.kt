package com.spizganed.mtty.userland
import com.spizganed.mtty.*
import com.spizganed.mtty.ui.kit.*
import com.spizganed.mtty.ui.viewer.*
import com.spizganed.mtty.ui.desktop.*
import com.spizganed.mtty.ui.settings.*
import com.spizganed.mtty.daemon.*
import com.spizganed.mtty.backup.*
import com.spizganed.mtty.platform.*

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Installs and runs Tailscale in userspace networking mode inside the userland.
 */
internal class TailscaleHost(private val u: Userland) {
    @Volatile private var loginProcess: Process? = null

    private val tsDir = "/root/.local/share/tailscale"
    private val tsCli = "tailscale --socket=$tsDir/tailscaled.sock"

    fun installed() = u.installed.value?.let { File(u.root(it), "usr/local/bin/tailscaled").exists() } == true

    /** Installs the current stable Tailscale (a static program, for every distro). Returns an error text, or null when done. */
    suspend fun install(onLine: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        // The page can be left and opened again while an install runs: two would write the same /tmp/ts.tgz.
        if (!installing.compareAndSet(false, true)) return@withContext "Tailscale installs already."
        try { installNow(onLine) } finally { installing.set(false) }
    }

    private val installing = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun installNow(onLine: (String) -> Unit): String? {
        val d = u.installed.value ?: return "Ubuntu is not installed."
        val script = """
            cd /tmp
            echo "Looking for the current version"
            F=${'$'}(curl -fsSL "https://pkgs.tailscale.com/stable/?mode=json" | tr ',' '\n' | sed -n 's/.*"arm64": *"\(tailscale_[^"]*_arm64\.tgz\)".*/\1/p' | head -1)
            [ -n "${'$'}F" ] || { echo "No Tailscale release found"; exit 1; }
            echo "Downloading ${'$'}F"
            curl -fsSL -o ts.tgz "https://pkgs.tailscale.com/stable/${'$'}F"
            W=${'$'}(curl -fsSL "https://pkgs.tailscale.com/stable/${'$'}F.sha256" | tr -d ' \n\r' | cut -c1-64)
            G=${'$'}(sha256sum ts.tgz | cut -c1-64)
            if [ -z "${'$'}W" ] || [ "${'$'}W" != "${'$'}G" ]; then rm -f ts.tgz; echo "Tailscale download does not match its SHA-256"; exit 1; fi
            D=${'$'}{F%.tgz}
            tar -xzf ts.tgz "${'$'}D/tailscale" "${'$'}D/tailscaled"
            install -m 755 "${'$'}D/tailscale" "${'$'}D/tailscaled" /usr/local/bin/
            rm -rf ts.tgz "${'$'}D"
        """.trimIndent()
        val p = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, "/bin/bash", "-c", "set -e\n$script"))).redirectErrorStream(true).start()
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { line ->
            val l = line.substringAfterLast('\r').trim()
            if (l.isEmpty()) return@forEachLine
            tail.addLast(l); if (tail.size > 6) tail.removeFirst()
            onLine(l.take(120))
        }
        return if (p.waitFor() != 0) "Exit code ${p.exitValue()}: ${tail.joinToString(" / ")}" else null
    }

    /**
     * The command of the Tailscale service: Services runs it, so it has one start, one stop and one log. It starts tailscaled
     * without a network device (the app cannot make one). Programs in the Linux system reach the tailnet through
     * the SOCKS5 proxy on 127.0.0.1:[TS_SOCKS]. Other apps do not use it: the Tailscale app does that.
     */
    // --no-logs-no-support: no upload of logs to Tailscale (it fails in the app anyway). The local log stays on the page.
    // The watchdog: tailscaled hung for ever in a netlink read under proot. fastroot fakes netlink in its own way
    // (translate.c), so the watchdog is only a guard now. When `tailscale status` gives no answer 2 times in a row, the watchdog ends
    // tailscaled. The shell then exits, and Services starts the service again (restart = true). The sleep outlives the watchdog, so it
    // must not hold the output: Services waits for the end of it.
    val command get() = "mkdir -p $tsDir; tailscaled --tun=userspace-networking --no-logs-no-support --state=$tsDir/tailscaled.state " +
        "--socket=$tsDir/tailscaled.sock --socks5-server=127.0.0.1:$TS_SOCKS & d=\$!; " +
        "( n=0; while sleep 300 >/dev/null 2>&1; do if timeout 10 $tsCli status --json 2>/dev/null | grep -q BackendState; then n=0; else n=\$((n+1)); fi; " +
        "if [ \$n -ge 2 ]; then echo 'mtty: tailscaled does not answer. It starts again.'; kill -9 \$d; exit; fi; done ) & w=\$!; " +
        "trap 'kill \$w \$d 2>/dev/null' TERM INT; wait \$d; s=\$?; kill \$w 2>/dev/null; exit \$s"

    /** Ends a sign-in that waits: the Tailscale service stopped. */
    fun stopLogin() { runCatching { loginProcess?.let { u.killTree(it) } } }

    /** Switches Tailscale SSH on or off: `ssh root@<name>` from the tailnet opens a shell in the Linux system. Returns an error text, or null. */
    suspend fun ssh(on: Boolean): String? = withContext(Dispatchers.IO) {
        val d = u.installed.value ?: return@withContext "Ubuntu is not installed."
        runCatching {
            val p = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, "/bin/bash", "-c", "$tsCli set --ssh=$on 2>&1"))).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText().trim()
            if (p.waitFor() != 0) text.ifEmpty { "tailscale set failed" } else null
        }.getOrElse { it.message }
    }

    suspend fun status(): Userland.TsStatus? = withContext(Dispatchers.IO) {
        val d = u.installed.value ?: return@withContext null
        runCatching {
            val p = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, "/bin/bash", "-c", "timeout 10 $tsCli status --json 2>/dev/null; echo; echo '#prefs'; timeout 10 $tsCli debug prefs 2>/dev/null"))).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor()
            val (status, prefs) = text.split("#prefs").let { it[0] to it.getOrElse(1) { "" } }
            val j = org.json.JSONObject(status)
            val self = j.optJSONObject("Self")
            val ssh = runCatching { org.json.JSONObject(prefs).optBoolean("RunSSH") }.getOrDefault(false)
            Userland.TsStatus(j.optString("BackendState"), self?.optJSONArray("TailscaleIPs")?.optString(0)?.ifEmpty { null }, self?.optString("DNSName")?.trimEnd('.'), ssh)
        }.getOrNull()
    }

    /** Runs `tailscale up` (it wants every setting that is not at its default, so SSH goes along). [onUrl] gets the sign-in link; the call returns when the sign-in ends. Returns an error text, or null. */
    suspend fun login(onUrl: (String) -> Unit): String? = withContext(Dispatchers.IO) {
        val d = u.installed.value ?: return@withContext "Ubuntu is not installed."
        val p = u.nativeEnv(ProcessBuilder(u.linuxCmd(d, "/bin/bash", "-c", "$tsCli up --hostname=${BuildConfig.TS_HOSTNAME} --accept-dns=false --ssh=\$($tsCli debug prefs 2>/dev/null | grep -q 'RunSSH.: *true' && echo true || echo false) 2>&1")))
            .redirectErrorStream(true).start()
        loginProcess = p
        val tail = ArrayDeque<String>()
        p.inputStream.bufferedReader().forEachLine { line ->
            Regex("https://\\S+").find(line)?.let { onUrl(it.value) }
            if (line.isNotBlank()) { tail.addLast(line.trim()); if (tail.size > 4) tail.removeFirst() }
        }
        if (p.waitFor() != 0) tail.joinToString(" / ") else null
    }
}
