package com.spizganed.mtty.keys

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipInputStream

/** Result of reading a password manager export file. Never contains raw values in error messages. */
class ImportResult(
    val entries: List<KeyDraft>,
    val skippedItems: Int = 0,
    val skippedTotp: Int = 0,
    val skippedAttachments: Int = 0,
) {
    fun skippedText(): String? {
        val parts = ArrayList<String>(3)
        if (skippedItems > 0) parts += "$skippedItems ${if (skippedItems == 1) "card or identity" else "cards and identities"}"
        if (skippedTotp > 0) parts += "$skippedTotp ${if (skippedTotp == 1) "TOTP secret" else "TOTP secrets"}"
        if (skippedAttachments > 0) parts += "$skippedAttachments ${if (skippedAttachments == 1) "attachment" else "attachments"}"
        return when (parts.size) {
            0 -> null
            1 -> "Left out ${parts[0]}."
            else -> "Left out ${parts.dropLast(1).joinToString(", ")} and ${parts.last()}."
        }
    }
}

/**
 * Imports entries from Bitwarden JSON, 1Password .1pux, KeePass .kdbx 3.1/4.x,
 * and CSV exports from Chrome/Google, Bitwarden, 1Password, KeePassXC, and Proton Pass.
 * Also exports vault entries to plain Bitwarden JSON.
 */
object KeyImport {
    const val FILE_MAX = Kdbx.FILE_MAX
    const val ENTRIES_MAX = Kdbx.ENTRIES_MAX

    private const val UNSUPPORTED = "This file format is not supported."
    private const val ENCRYPTED_BW = "This Bitwarden file is encrypted. Export it again as .json."

    fun isKdbx(data: ByteArray): Boolean = Kdbx.isKdbx(data)

    fun read(data: ByteArray, password: CharArray? = null): ImportResult = try { parse(data, password) } catch (_: OutOfMemoryError) {
        throw KeyError("This file needs more memory than mtty has.") // KeePass can ask for hundreds of MB
    }

    private fun parse(data: ByteArray, password: CharArray?): ImportResult {
        if (data.size > FILE_MAX) throw KeyError("This file is over 64 MB.")
        if (data.isEmpty()) throw KeyError(UNSUPPORTED)
        if (Kdbx.isKdbx(data)) {
            if (password == null) throw KeyError("Enter the password for this KeePass file.")
            return fromKdbx(Kdbx.read(data, password))
        }
        if (isZip(data)) return from1pux(data)

        val text = String(data, Charsets.UTF_8).removePrefix("\uFEFF")
        val trimmed = text.trimStart()
        if (trimmed.startsWith("{")) return fromBitwardenJson(trimmed)
        return fromCsv(text)
    }

    /** Exports all lasting entries of [vault] to plain (unencrypted) Bitwarden JSON. [onLost] gets the name of one that this phone cannot open. */
    fun exportBitwarden(vault: KeyVault, onLost: (String) -> Unit = {}): ByteArray {
        val items = JSONArray()
        for (k in vault.keys.value) {
            if (k.until != null) continue
            val c = try { vault.open(k.name) } catch (_: KeyError) { onLost(k.name); continue }
            if (c.values.size != k.fields.size) continue
            val item = JSONObject().put("id", UUID.randomUUID().toString()).put("name", k.name)
            if (c.note.isNotEmpty()) item.put("notes", c.note)
            when {
                k.ssh -> {
                    val i = k.fields.indexOfFirst { it.ssh }
                    item.put("type", 5).put(
                        "sshKey",
                        JSONObject()
                            .put("privateKey", String(c.values[i], Charsets.UTF_8))
                            .put("publicKey", k.public)
                            .put("keyFingerprint", k.fingerprint),
                    )
                    val extra = JSONArray()
                    k.fields.forEachIndexed { j, f -> if (j != i) fieldExportValue(f, c.values[j]).let { v -> extra.put(JSONObject().put("name", v.first).put("value", v.second).put("type", if (f.secret) 1 else 0)) } }
                    if (extra.length() > 0) item.put("fields", extra)
                }
                k.service == "login" -> {
                    item.put("type", 1)
                    val login = JSONObject()
                    val extra = JSONArray()
                    k.fields.forEachIndexed { i, f ->
                        val v = fieldExportValue(f, c.values[i])
                        when (f.variable) {
                            "LOGIN_URL" -> login.put("uris", JSONArray().put(JSONObject().put("uri", v.second)))
                            "LOGIN_USER" -> login.put("username", v.second)
                            "LOGIN_PASSWORD" -> login.put("password", v.second)
                            else -> extra.put(JSONObject().put("name", v.first).put("value", v.second).put("type", if (f.secret) 1 else 0))
                        }
                    }
                    item.put("login", login)
                    if (extra.length() > 0) item.put("fields", extra)
                }
                else -> {
                    item.put("type", 2).put("secureNote", JSONObject().put("type", 0))
                    val fields = JSONArray()
                    k.fields.forEachIndexed { i, f ->
                        val v = fieldExportValue(f, c.values[i])
                        fields.put(JSONObject().put("name", v.first).put("value", v.second).put("type", if (f.secret) 1 else 0))
                    }
                    if (fields.length() > 0) item.put("fields", fields)
                }
            }
            items.put(item)
        }
        return JSONObject()
            .put("encrypted", false)
            .put("folders", JSONArray())
            .put("items", items)
            .toString(2)
            .toByteArray(Charsets.UTF_8)
    }

    private fun fieldExportValue(f: KeyField, raw: ByteArray): Pair<String, String> {
        if (f.file != null && 0.toByte() in raw) {
            return "${f.label} (${f.file}, base64)" to Base64.getEncoder().encodeToString(raw)
        }
        return f.label to String(raw, Charsets.UTF_8)
    }

    // ---- Bitwarden JSON ----

    private fun fromBitwardenJson(text: String): ImportResult {
        val root = try { JSONObject(text) } catch (_: Exception) { throw KeyError(UNSUPPORTED) }
        if (root.optBoolean("encrypted", false)) throw KeyError(ENCRYPTED_BW)
        val items = root.optJSONArray("items") ?: throw KeyError(UNSUPPORTED)
        if (items.length() > ENTRIES_MAX) throw KeyError("This file has more than $ENTRIES_MAX entries.")

        val out = ArrayList<KeyDraft>()
        var skippedItems = 0
        var skippedTotp = 0

        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val type = it.optInt("type", 1)
            if (type == 3 || type == 4) {
                skippedItems++
                continue
            }
            val title = optText(it, "name")
            val notes = optText(it, "notes")
            val custom = ArrayList<Triple<String, String, Boolean>>()
            it.optJSONArray("fields")?.let { arr ->
                for (j in 0 until arr.length()) {
                    val f = arr.optJSONObject(j) ?: continue
                    val name = optText(f, "name")
                    val value = optRaw(f, "value")
                    if (value.isEmpty()) continue
                    if (isTotp(name, value)) { skippedTotp++; continue }
                    val fType = f.optInt("type", 0)
                    custom += Triple(name.ifEmpty { "Field" }, value, fType != 0 && fType != 2)
                }
            }

            if (type == 5) {
                val pk = it.optJSONObject("sshKey")?.let { optText(it, "privateKey") }.orEmpty()
                out += drafts(title, "", "", "", notes, custom, listOf(pk))
                continue
            }

            var url = ""
            var user = ""
            var pass = ""
            if (type == 1) {
                it.optJSONObject("login")?.let { l ->
                    user = optText(l, "username")
                    pass = optRaw(l, "password")
                    if (optText(l, "totp").isNotEmpty()) skippedTotp++
                    l.optJSONArray("uris")?.let { uris ->
                        for (u in 0 until uris.length()) {
                            val candidate = uris.optJSONObject(u)?.let { optText(it, "uri") }.orEmpty()
                            if (candidate.isNotEmpty()) { url = candidate; break }
                        }
                    }
                }
            }
            out += drafts(title, url, user, pass, notes, custom)
        }
        return ImportResult(out, skippedItems, skippedTotp)
    }

    // ---- 1Password .1pux ----

    private fun isZip(data: ByteArray): Boolean =
        data.size >= 4 && data[0] == 0x50.toByte() && data[1] == 0x4B.toByte() && data[2] == 0x03.toByte() && data[3] == 0x04.toByte()

    private fun from1pux(data: ByteArray): ImportResult {
        var exportJson: String? = null
        var totalUnpacked = 0L
        try {
            ZipInputStream(ByteArrayInputStream(data)).use { zip ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val isExport = entry.name == "export.data" || entry.name.endsWith("/export.data")
                    val sink = if (isExport && exportJson == null) ByteArrayOutputStream() else null
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        totalUnpacked += n
                        if (totalUnpacked > FILE_MAX) throw KeyError("This 1Password file is over 64 MB unpacked.")
                        sink?.write(buf, 0, n)
                    }
                    if (sink != null) exportJson = String(sink.toByteArray(), Charsets.UTF_8)
                    zip.closeEntry()
                }
            }
        } catch (e: KeyError) {
            throw e
        } catch (_: Exception) {
            throw KeyError(UNSUPPORTED)
        }
        val text = exportJson ?: throw KeyError(UNSUPPORTED)
        val root = try { JSONObject(text) } catch (_: Exception) { throw KeyError(UNSUPPORTED) }
        val accounts = root.optJSONArray("accounts") ?: throw KeyError(UNSUPPORTED)

        val out = ArrayList<KeyDraft>()
        var skippedItems = 0
        var skippedTotp = 0

        for (a in 0 until accounts.length()) {
            val vaults = accounts.optJSONObject(a)?.optJSONArray("vaults") ?: continue
            for (v in 0 until vaults.length()) {
                val items = vaults.optJSONObject(v)?.optJSONArray("items") ?: continue
                for (i in 0 until items.length()) {
                    if (out.size >= ENTRIES_MAX) throw KeyError("This file has more than $ENTRIES_MAX entries.")
                    val item = items.optJSONObject(i) ?: continue
                    val state = optText(item, "state")
                    if (state.equals("trashed", true) || state.equals("deleted", true)) continue
                    val cat = optText(item, "categoryUuid")
                    if (cat == "002" || cat == "004") {
                        skippedItems++
                        continue
                    }

                    val overview = item.optJSONObject("overview")
                    val details = item.optJSONObject("details")
                    val title = overview?.let { optText(it, "title") }.orEmpty()
                    var url = overview?.let { optText(it, "url") }.orEmpty()
                    if (url.isEmpty()) {
                        overview?.optJSONArray("urls")?.let { urls ->
                            for (u in 0 until urls.length()) {
                                val candidate = urls.optJSONObject(u)?.let { optText(it, "url") }.orEmpty()
                                if (candidate.isNotEmpty()) { url = candidate; break }
                            }
                        }
                    }

                    var user = ""
                    var pass = details?.let { optRaw(it, "password") }.orEmpty()
                    val notes = details?.let { optText(it, "notesPlain") }.orEmpty()
                    var sshKeys = ArrayList<String>()
                    val custom = ArrayList<Triple<String, String, Boolean>>()

                    details?.optJSONArray("loginFields")?.let { lf ->
                        for (j in 0 until lf.length()) {
                            val f = lf.optJSONObject(j) ?: continue
                            val value = optRaw(f, "value")
                            if (value.isEmpty()) continue
                            val desig = optText(f, "designation")
                            val name = optText(f, "name")
                            val fType = optText(f, "fieldType")
                            when {
                                desig == "username" && user.isEmpty() -> user = value
                                desig == "password" && pass.isEmpty() -> pass = value
                                isTotp(name, value) -> skippedTotp++
                                else -> custom += Triple(name.ifEmpty { "Field" }, value, fType == "P")
                            }
                        }
                    }

                    details?.optJSONArray("sections")?.let { secs ->
                        for (s in 0 until secs.length()) {
                            val fields = secs.optJSONObject(s)?.optJSONArray("fields") ?: continue
                            for (fIdx in 0 until fields.length()) {
                                val f = fields.optJSONObject(fIdx) ?: continue
                                val fTitle = optText(f, "title").ifEmpty { optText(f, "id") }
                                val valObj = f.optJSONObject("value") ?: continue
                                val totp = optText(valObj, "totp")
                                if (totp.isNotEmpty()) { skippedTotp++; continue }
                                val ssh = valObj.optJSONObject("sshKey")?.let { optText(it, "privateKey") }.orEmpty()
                                if (ssh.isNotEmpty()) { sshKeys += ssh; continue }

                                val concealed = optRaw(valObj, "concealed")
                                val plain = optText(valObj, "string").ifEmpty { optText(valObj, "url") }
                                    .ifEmpty { valObj.optJSONObject("email")?.let { optText(it, "email_address") }.orEmpty() }
                                val value = concealed.ifEmpty { plain }
                                if (value.isEmpty()) continue
                                if (isTotp(fTitle, value)) { skippedTotp++; continue }
                                custom += Triple(fTitle.ifEmpty { "Field" }, value, concealed.isNotEmpty())
                            }
                        }
                    }

                    out += drafts(title, url, user, pass, notes, custom, sshKeys)
                }
            }
        }
        return ImportResult(out, skippedItems, skippedTotp)
    }

    // ---- KeePass KDBX ----

    internal fun fromKdbx(entries: List<KdbxEntry>): ImportResult {
        val out = ArrayList<KeyDraft>()
        var skippedTotp = 0
        var skippedAttachments = 0
        for (e in entries) {
            val title = e.fields["Title"].orEmpty()
            val url = e.fields["URL"].orEmpty()
            val user = e.fields["UserName"].orEmpty()
            val pass = e.fields["Password"].orEmpty()
            val notes = e.fields["Notes"].orEmpty()
            val custom = ArrayList<Triple<String, String, Boolean>>()

            for ((k, v) in e.fields) {
                if (k in KDBX_STD || v.isEmpty()) continue
                if (isTotp(k, v)) { skippedTotp++; continue }
                custom += Triple(k, v, true)
            }

            // Each attachment with an SSH private key gives an entry; other attachments are counted.
            val sshAttachments = ArrayList<String>()
            for ((_, bytes) in e.attachments) {
                val found = if (0.toByte() !in bytes) validSshBlocks(String(bytes, Charsets.UTF_8)) else emptyList()
                if (found.isEmpty()) skippedAttachments++ else sshAttachments += found
            }
            out += drafts(title, url, user, pass, notes, custom, sshAttachments)
        }
        return ImportResult(out, 0, skippedTotp, skippedAttachments)
    }

    private val KDBX_STD = setOf("Title", "URL", "UserName", "Password", "Notes")

    // ---- CSV (Chrome/Google, Bitwarden, 1Password, KeePassXC, Proton Pass) ----

    private fun fromCsv(text: String): ImportResult {
        val rows = parseCsv(text)
        if (rows.size < 2) throw KeyError(UNSUPPORTED)
        val header = rows[0].map { it.trim().lowercase() }
        fun col(vararg names: String): Int = names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } } ?: -1

        val passCol = col("login_password", "password")
        val userCol = col("login_username", "username", "user")
        val mailCol = col("email") // Proton Pass has the login there, and an empty username
        val urlCol = col("login_uri", "url", "website")
        val titleCol = col("name", "title")
        val notesCol = col("notes", "note")
        val typeCol = col("type")
        val totpCol = col("login_totp", "totp", "otpauth", "one-time password")
        val fieldsCol = col("fields")

        if (passCol < 0 || (titleCol < 0 && urlCol < 0 && userCol < 0)) throw KeyError(UNSUPPORTED)

        val out = ArrayList<KeyDraft>()
        var skippedItems = 0
        var skippedTotp = 0

        for (r in 1 until rows.size) {
            if (out.size >= ENTRIES_MAX) throw KeyError("This file has more than $ENTRIES_MAX entries.")
            val row = rows[r]
            if (row.all { it.isBlank() }) continue
            fun cell(idx: Int): String = if (idx in row.indices) row[idx].trim() else ""

            val type = cell(typeCol).lowercase()
            if (type in CSV_SKIP_TYPES) {
                skippedItems++
                continue
            }
            if (cell(totpCol).isNotEmpty()) skippedTotp++

            val title = cell(titleCol)
            val url = cell(urlCol)
            val user = cell(userCol).ifEmpty { cell(mailCol) }
            val pass = row.getOrElse(passCol) { "" }
            val notes = cell(notesCol)
            val custom = ArrayList<Triple<String, String, Boolean>>()

            val rawFields = cell(fieldsCol)
            if (rawFields.isNotEmpty()) {
                for (line in rawFields.lineSequence()) {
                    val colon = line.indexOf(':')
                    if (colon <= 0) continue
                    val k = line.substring(0, colon).trim()
                    val v = line.substring(colon + 1).trim()
                    if (v.isEmpty()) continue
                    if (isTotp(k, v)) { skippedTotp++; continue }
                    custom += Triple(k, v, true)
                }
            }
            out += drafts(title, url, user, pass, notes, custom)
        }
        return ImportResult(out, skippedItems, skippedTotp)
    }

    private val CSV_SKIP_TYPES = setOf("card", "credit card", "creditcard", "identity", "alias")

    /** RFC 4180 CSV parser supporting quoted fields, escaped quotes, and multiline values. */
    private fun parseCsv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        val row = ArrayList<String>()
        val cell = StringBuilder()
        var i = 0
        var inQuotes = false
        while (i < text.length) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i += 2 }
                    else { inQuotes = false; i++ }
                } else {
                    cell.append(c); i++
                }
            } else {
                when (c) {
                    '"' -> { inQuotes = true; i++ }
                    ',' -> { row += cell.toString(); cell.setLength(0); i++ }
                    '\r' -> {
                        row += cell.toString(); cell.setLength(0)
                        rows += row.toList(); row.clear()
                        i += if (i + 1 < text.length && text[i + 1] == '\n') 2 else 1
                    }
                    '\n' -> {
                        row += cell.toString(); cell.setLength(0)
                        rows += row.toList(); row.clear()
                        i++
                    }
                    else -> { cell.append(c); i++ }
                }
            }
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row += cell.toString()
            rows += row.toList()
        }
        return rows
    }

    // ---- Shared KeyDraft construction ----

    private fun buildSshDraft(title: String, rawKey: String, notes: String): KeyDraft? {
        val block = validSshBlock(rawKey) ?: return null
        val name = keyName(title) ?: "SSH key"
        return KeyDraft(name, KeyKinds.SSH, listOf(KeyKinds.of(KeyKinds.SSH).fields[0] to block.toByteArray(Charsets.UTF_8)), note = notes.trim())
    }

    /** The entries of one item: each distinct SSH key is an entry of its own, beside the login that it came with. [ssh]: keys named by the file. */
    private fun drafts(
        title: String,
        url: String,
        user: String,
        pass: String,
        notes: String,
        custom: List<Triple<String, String, Boolean>>,
        ssh: List<String> = emptyList(),
    ): List<KeyDraft> {
        // A key that mtty cannot use (it has a passphrase) stays as a text.
        val all = custom + ssh.filter { it.isNotEmpty() }.map { Triple("Private key", it, true) }
        val keys = LinkedHashSet<String>()
        fun strip(text: String): String {
            if (text.isEmpty()) return text
            val found = validSshBlocks(text)
            if (found.isEmpty()) return text
            var rest = text
            for (k in found) {
                keys += k
                rest = rest.replace(k, "")
            }
            return rest.trim()
        }
        val word = strip(pass)
        val note = strip(notes)
        val more = all.mapNotNull { (label, value, secret) ->
            strip(value).takeIf { it.isNotEmpty() }?.let { Triple(label, it, secret) }
        }
        if (keys.isEmpty()) return listOfNotNull(buildDraft(title, url, user, pass, notes, all))
        val login = if (url.isEmpty() && user.isEmpty() && word.isEmpty() && more.isEmpty()) null else buildDraft(title, url, user, word, "", more)
        return keys.mapNotNull { buildSshDraft(title, it, note) } + listOfNotNull(login)
    }

    private fun buildDraft(
        title: String,
        url: String,
        user: String,
        pass: String,
        notes: String,
        custom: List<Triple<String, String, Boolean>>,
    ): KeyDraft? {
        val name = keyName(title) ?: hostOf(url)?.let(::keyName) ?: keyName(user) ?: "Imported key"

        // Single secret or note with no login structure: let KeyReader recognize known tokens/.env/etc.
        if (url.isEmpty() && user.isEmpty() && custom.isEmpty()) {
            val single = pass.ifEmpty { notes }
            if (single.isEmpty()) return null
            KeyReader.paste(single)?.let { d ->
                return KeyDraft(name, d.service, d.fields, note = if (pass.isNotEmpty()) notes.trim() else d.note)
            }
            val bytes = validTextBytes(single) ?: return null
            val field = if (pass.isNotEmpty()) KeyField("Password", "PASSWORD", secret = true) else KeyField("Note", "NOTE", secret = true)
            return KeyDraft(name, KeyKinds.OTHER, listOf(field to bytes), note = if (pass.isNotEmpty()) notes.trim() else "")
        }

        val fields = ArrayList<Pair<KeyField, ByteArray>>()
        val usedVars = HashSet<String>()
        fun addField(label: String, variable: String, secret: Boolean, value: String) {
            if (fields.size >= KeyVault.FIELDS_MAX || value.isEmpty()) return
            val bytes = validTextBytes(value) ?: return
            val v = if (variable in usedVars) variableOf(label, usedVars) else variable
            usedVars += v
            fields += KeyField(label, v, secret = secret) to bytes
        }

        val hasLogin = url.isNotEmpty() || user.isNotEmpty() || pass.isNotEmpty()
        if (url.isNotEmpty()) addField("Address", "LOGIN_URL", secret = false, url)
        if (user.isNotEmpty()) addField("User", "LOGIN_USER", secret = false, user)
        if (pass.isNotEmpty()) addField("Password", "LOGIN_PASSWORD", secret = true, pass)
        for ((label, value, secret) in custom) {
            addField(label, variableOf(label, usedVars), secret, value)
        }
        if (fields.isEmpty()) return null
        val service = if (hasLogin) "login" else (KeyKinds.by(usedVars) ?: KeyKinds.other).id
        return KeyDraft(name, service, fields, note = notes.trim())
    }

    private fun validSshBlock(text: String): String? {
        val block = SshKeys.block(text) ?: return null
        return if (runCatching { SshKeys.parse(block, check = true) }.isSuccess) block else null
    }

    private fun validSshBlocks(text: String): List<String> =
        SshKeys.blocks(text).filter { runCatching { SshKeys.parse(it, check = true) }.isSuccess }

    private fun validTextBytes(text: String): ByteArray? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty() || bytes.size > KeyVault.VALUE_MAX || 0.toByte() in bytes) return null
        return bytes
    }

    private fun isTotp(label: String, value: String): Boolean {
        val v = value.trim()
        if (v.startsWith("otpauth://", ignoreCase = true)) return true
        val l = label.trim().lowercase()
        return l == "totp" || l == "otp" || l == "otpauth" || l == "one-time password" ||
            l.startsWith("totp ") || l.startsWith("timeotp-") || l.startsWith("hmacotp-")
    }

    private fun hostOf(url: String): String? = try {
        val u = if ("://" in url) url else "https://$url"
        URI(u).host?.removePrefix("www.")?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) { null }

    private fun optText(o: JSONObject, key: String): String = optRaw(o, key).trim()

    /** A password can start or end with a space. */
    private fun optRaw(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key, "")
}
