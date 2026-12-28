package com.spizganed.mtty.keys

import com.spizganed.mtty.resolveInRoot
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom

/** The secrets that a command may read now: one file each in [FOLDER] of the Linux system, for [LIFE_MS]. [root]: the folder of the Linux system, or null. */
class KeyFiles(private val root: () -> File?) {
    /** Writes [secret] into a new file that only its owner can read, and gives its path in Linux. */
    @Synchronized fun write(secret: String): String {
        val dir = folder() ?: throw KeyError("Install a Linux system first.")
        sweep()
        try {
            Files.createDirectories(dir.parent)
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) { Files.deleteIfExists(dir); Files.createDirectory(dir) }
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
            val name = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
            // ssh refuses a key file with no line end.
            val text = if ("PRIVATE KEY-----" in secret) secret.trimEnd() + "\n" else secret
            // Private from its first moment, and never through a link.
            Files.newByteChannel(dir.resolve(name), setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                .use { ch -> val b = java.nio.ByteBuffer.wrap(text.toByteArray()); while (b.hasRemaining()) ch.write(b) }
            return "/$FOLDER/$name"
        } catch (_: Exception) { throw KeyError("The key file could not be written.") }
    }

    /** Deletes the files that are older than [LIFE_MS]. */
    @Synchronized fun sweep(now: Long = System.currentTimeMillis()) {
        val dir = folder() ?: return
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return
        dir.toFile().listFiles().orEmpty().forEach { f ->
            runCatching {
                val age = now - Files.getLastModifiedTime(f.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis()
                // A time in the future (the clock was set back) counts as old.
                if (age >= LIFE_MS || age < -60_000) Files.delete(f.toPath())
            }
        }
    }

    /** The last name stays as it is: a link there is replaced. */
    private fun folder(): Path? = root()?.let { resolveInRoot(it, FOLDER, followLast = false) }?.toPath()

    companion object {
        const val FOLDER = "root/.cache/mtty/keys"
        const val LIFE_MS = 3600_000L
    }
}
