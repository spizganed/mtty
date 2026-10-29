package com.spizganed.meowtty

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Export and import of the user's data: the home folder of the Linux system (projects, agent chats and settings,
 * GitHub and GitLab logins, keys) and the app settings, in one file. The file holds secrets, so it is always
 * encrypted with a passphrase. A fresh install imports it to get the same setup back.
 *
 * File: MAGIC, salt, PBKDF2 iterations, then chunks of AES-256-GCM. Inside: gzip of a tar of the home folder.
 * What the agents install by themselves (agent programs, Node, llama.cpp, caches) is left out: it downloads again.
 */
object Backup {
    private const val MAGIC = "MEOWBAK1"
    private const val ITERATIONS = 200_000
    private const val CHUNK = 1 shl 20
    private const val LAST = 1 shl 31
    private const val PREFS_FILE = ".config/meowtty/app-prefs.json"
    // Prefs that belong to one install: the distro and the Termux token.
    private val OWN_PREFS = setOf("distro", "token", "host")

    /** Paths left out of the tar, relative to the home folder. */
    private val LEFT_OUT = listOf(
        ".cache", ".npm", ".local/share/claude", ".opencode/bin", ".opencode/node_modules", ".codex/cache",
        ".config/opencode/node_modules", ".config/meowtty/token",
    )
    private val AGENT_PROGRAMS = listOf(".local/share/meowtty/pi", ".local/share/meowtty/codex", ".local/share/meowtty/lfm3/llama.cpp", ".local/share/meowtty/lfm3/node")

    private fun home(context: Context, distro: Distro) = File(Userland(context).root(distro), "root")

    /** Writes the backup of [distro] to [out]. [progress] gets the number of bytes written. */
    fun export(context: Context, distro: Distro, out: OutputStream, passphrase: CharArray, withModels: Boolean, progress: (Long) -> Unit) {
        val home = home(context, distro)
        val prefsFile = File(home, PREFS_FILE)
        prefsFile.writeText(prefsToJson(context.getSharedPreferences("meowtty", Context.MODE_PRIVATE)).toString())
        try {
            val skip = LEFT_OUT + if (withModels) AGENT_PROGRAMS else listOf(".local/share/meowtty")
            val tar = ProcessBuilder(listOf("/system/bin/tar", "-c", "-C", home.path) + skip.map { "--exclude=./$it" } + ".")
                .redirectError(File("/dev/null")).start()
            val sink = Counting(out, progress)
            Encrypt(sink, passphrase).use { enc ->
                GZIPOutputStream(enc, 1 shl 16).use { gz -> tar.inputStream.use { it.copyTo(gz, 1 shl 16) } }
            }
            if (tar.waitFor() != 0) throw IOException("tar stopped with code ${tar.exitValue()}")
        } finally {
            prefsFile.delete()
        }
    }

    /** Restores [input] into the home folder of [distro] and the app settings. Stop the userland first. */
    fun import(context: Context, distro: Distro, input: InputStream, passphrase: CharArray, progress: (Long) -> Unit) {
        val home = home(context, distro)
        val tar = ProcessBuilder("/system/bin/tar", "-x", "-o", "-C", home.path).redirectErrorStream(true).start()
        val reader = Thread { tar.inputStream.readBytes() }.also { it.start() } // drains the messages of tar
        try {
            GZIPInputStream(Decrypt(Counting.reader(input, progress), passphrase), 1 shl 16).use { gz ->
                tar.outputStream.use { gz.copyTo(it, 1 shl 16) }
            }
        } catch (e: IOException) {
            tar.destroy()
            throw e
        } finally {
            reader.join()
        }
        if (tar.waitFor() != 0) throw IOException("tar stopped with code ${tar.exitValue()}")
        val prefsFile = File(home, PREFS_FILE)
        if (prefsFile.exists()) {
            jsonToPrefs(JSONObject(prefsFile.readText()), context.getSharedPreferences("meowtty", Context.MODE_PRIVATE))
            prefsFile.delete()
        }
    }

    /** Each pref as [type, value], so an Int comes back as an Int. */
    private fun prefsToJson(p: android.content.SharedPreferences) = JSONObject().also { o ->
        for ((k, v) in p.all) {
            if (k in OWN_PREFS) continue
            o.put(k, when (v) {
                is Boolean -> JSONArray(listOf("b", v))
                is Int -> JSONArray(listOf("i", v))
                is Long -> JSONArray(listOf("l", v))
                is Float -> JSONArray(listOf("f", v.toDouble()))
                is String -> JSONArray(listOf("s", v))
                is Set<*> -> JSONArray(listOf("set", JSONArray(v.toList())))
                else -> continue
            })
        }
    }

    private fun jsonToPrefs(o: JSONObject, p: android.content.SharedPreferences) {
        val e = p.edit()
        for (k in o.keys()) {
            if (k in OWN_PREFS) continue
            val a = o.getJSONArray(k)
            when (a.getString(0)) {
                "b" -> e.putBoolean(k, a.getBoolean(1))
                "i" -> e.putInt(k, a.getInt(1))
                "l" -> e.putLong(k, a.getLong(1))
                "f" -> e.putFloat(k, a.getDouble(1).toFloat())
                "s" -> e.putString(k, a.getString(1))
                "set" -> e.putStringSet(k, a.getJSONArray(1).let { s -> (0 until s.length()).map { s.getString(it) }.toSet() })
            }
        }
        e.apply()
    }

    private fun key(passphrase: CharArray, salt: ByteArray, iterations: Int) =
        SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(passphrase, salt, iterations, 256)).encoded, "AES")

    /** The nonce is the chunk number. The header word (size and last-chunk flag) is authenticated, so a cut file is found. */
    private fun cipher(mode: Int, key: SecretKeySpec, n: Long, header: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, ByteArray(12).also { b -> for (i in 0 until 8) b[11 - i] = (n shr (8 * i)).toByte() }))
        updateAAD(byteArrayOf((header ushr 24).toByte(), (header ushr 16).toByte(), (header ushr 8).toByte(), header.toByte()))
    }

    private class Encrypt(out: OutputStream, passphrase: CharArray) : OutputStream() {
        private val out = DataOutputStream(out)
        private val key: SecretKeySpec
        private val buf = ByteArray(CHUNK)
        private var n = 0
        private var chunk = 0L

        init {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            key = key(passphrase, salt, ITERATIONS)
            this.out.write(MAGIC.toByteArray())
            this.out.write(salt)
            this.out.writeInt(ITERATIONS)
        }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                if (n == CHUNK) emit(false) // a full chunk is written only when more data follows: the last one carries the flag
                val c = minOf(left, CHUNK - n)
                System.arraycopy(b, o, buf, n, c)
                n += c; o += c; left -= c
            }
        }

        private fun emit(last: Boolean) {
            val header = (n + 16) or (if (last) LAST else 0)
            val data = cipher(Cipher.ENCRYPT_MODE, key, chunk++, header).doFinal(buf, 0, n)
            out.writeInt(header)
            out.write(data)
            n = 0
        }

        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            emit(true)
            out.close()
        }
    }

    private class Decrypt(input: InputStream, private val passphrase: CharArray) : InputStream() {
        private val inp = DataInputStream(input)
        private var key: SecretKeySpec? = null
        private var buf = ByteArray(0)
        private var pos = 0
        private var chunk = 0L
        private var done = false

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            while (pos == buf.size) {
                if (done) return -1
                next()
            }
            val c = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, c)
            pos += c
            return c
        }

        private fun next() {
            try {
                if (key == null) {
                    val magic = ByteArray(MAGIC.length).also { inp.readFully(it) }
                    if (String(magic) != MAGIC) throw IOException("This is not a MeowTTY backup.")
                    val salt = ByteArray(16).also { inp.readFully(it) }
                    key = key(passphrase, salt, inp.readInt())
                }
                val header = inp.readInt()
                val size = header and LAST.inv()
                if (size < 16 || size > CHUNK + 16) throw IOException("The backup file is damaged.")
                val data = ByteArray(size).also { inp.readFully(it) }
                buf = cipher(Cipher.DECRYPT_MODE, key!!, chunk++, header).doFinal(data)
                pos = 0
                done = header and LAST != 0
            } catch (e: javax.crypto.AEADBadTagException) {
                throw IOException(if (chunk == 1L) "Wrong passphrase, or the file is damaged." else "The backup file is damaged.")
            } catch (e: java.io.EOFException) {
                throw IOException("The backup file is cut short.")
            }
        }
    }

    private class Counting(private val out: OutputStream, private val progress: (Long) -> Unit) : OutputStream() {
        private var total = 0L
        override fun write(b: Int) { out.write(b); total++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); total += len; progress(total) }
        override fun close() = out.close()

        companion object {
            fun reader(input: InputStream, progress: (Long) -> Unit) = object : InputStream() {
                private var total = 0L
                override fun read(): Int = input.read().also { if (it >= 0) total++ }
                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) { total += it; progress(total) } }
                override fun close() = input.close()
            }
        }
    }
}
