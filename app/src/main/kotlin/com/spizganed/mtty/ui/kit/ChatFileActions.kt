package com.spizganed.mtty.ui.kit

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.spizganed.mtty.App
import com.spizganed.mtty.platform.Logs
import com.spizganed.mtty.resolveInRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Returns the trailing `@...` token of [draft], or null if the draft does not end with one. */
internal fun atTokenOf(draft: String): String? {
    val typed = draft.substringAfterLast(' ').substringAfterLast('\n')
    return typed.takeIf { it.startsWith("@") }
}

/** Replaces the trailing `@...` token of [draft] with [path] followed by a space. */
internal fun replaceAtToken(draft: String, path: String): String {
    val typed = atTokenOf(draft) ?: return draft
    val inserted = if (path.any { it.isWhitespace() }) "\"$path\" " else "$path "
    return draft.dropLast(typed.length) + inserted
}

/** Client-side refinement of cached project files while a fresh `project-files` response is in flight. */
internal fun filterProjectFiles(files: List<String>, query: String): List<String> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return files
    return files.filter { it.lowercase().contains(q) }
}

/** Message sent to the agent of the chat when the user taps "Run Again" on a command step. */
internal fun runAgainPrompt(command: String): String {
    val clean = command.trim()
    val fence = if ("```" in clean) "````" else "```"
    return "Run this command again:\n${fence}sh\n$clean\n$fence"
}

private val AGENT_LOGIN_FILES = setOf(".credentials.json", "credentials.json", "auth.json", "oauth_creds.json")

/** True for agent credential/login files that mtty must never read, copy or export. */
internal fun isAgentLoginPath(path: String): Boolean {
    val base = path.trimEnd('/').substringAfterLast('/').lowercase()
    return base in AGENT_LOGIN_FILES
}

/**
 * Resolves a chat-relative or absolute [path] inside the Linux [root] (against [cwd] when relative).
 * Returns null if the file does not exist, is not a regular file, escapes [root], or is an agent login file.
 */
internal fun resolveChatFile(root: File, cwd: String?, path: String): File? {
    if (path.isBlank() || isAgentLoginPath(path)) return null
    val linuxPath = when {
        path.startsWith("/") -> path
        !cwd.isNullOrBlank() -> "${cwd.trimEnd('/')}/$path"
        else -> return null
    }
    val resolved = resolveInRoot(root, linuxPath) ?: return null
    if (!resolved.isFile || isAgentLoginPath(resolved.name)) return null
    return resolved
}

/**
 * Shares a file from the Linux filesystem using the same cache/FileProvider path as `mtty-api share`.
 * Returns false if the file does not exist or cannot be shared.
 */
internal suspend fun shareLinuxFile(context: Context, cwd: String?, path: String): Boolean {
    val app = context.applicationContext as? App ?: return false
    val distro = app.userland.installed.value ?: return false
    val prepared = withContext(Dispatchers.IO) {
        val src = resolveChatFile(app.userland.root(distro), cwd, path) ?: return@withContext null
        val shares = File(context.cacheDir, "share")
        shares.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.deleteRecursively() }
        val dir = File(shares, System.nanoTime().toString()).apply { mkdirs() }
        val copy = File(dir, src.name).also { src.copyTo(it, overwrite = true) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", copy)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(src.extension.lowercase()) ?: "application/octet-stream"
        Triple(src.name, uri, type)
    } ?: return false
    val (name, uri, type) = prepared
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(name, uri)
    return Logs.tryLog("chat", "share file $name") {
        context.startActivity(Intent.createChooser(send, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        true
    } == true
}
