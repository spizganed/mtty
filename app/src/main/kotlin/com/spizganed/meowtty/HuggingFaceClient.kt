package com.spizganed.meowtty

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/** A Hugging Face repo with GGUF files, from a search. */
data class HfModel(val repo: String, val downloads: Long, val likes: Long)
data class HfFile(val name: String, val size: Long)
/** The GGUF files of one repo, smallest first. [ram] is the memory of the phone in bytes. */
data class HfFiles(val repo: String, val files: List<HfFile>, val ram: Long)

/**
 * Adding a local model from Hugging Face: search, the files of a repo, and the add. The screen calls these functions.
 * meowttyd answers with "hf-results", "hf-files", "hf-added" and "hf-error", which [handle] reads.
 */
class HuggingFaceClient(private val meowttyd: Meowttyd) {
    val results = MutableStateFlow<List<HfModel>?>(null)
    val files = MutableStateFlow<HfFiles?>(null)
    val error = MutableStateFlow<String?>(null)

    /** Searches by text. A link to a repo or a file works too: meowttyd reads it. */
    fun search(query: String) {
        files.value = null
        meowttyd.send("hf-search", "q" to query.trim())
    }

    fun listFiles(repo: String) = meowttyd.send("hf-files", "repo" to repo)

    fun add(repo: String, file: String, size: Long) = meowttyd.send("hf-add", "repo" to repo, "file" to file, "size" to size)

    /** Back from the files of a repo to the search results. */
    fun closeFiles() { files.value = null }

    /** Forgets what the screen showed. */
    fun clear() { results.value = null; files.value = null; error.value = null }

    /** Reads a message of meowttyd. True when it was a Hugging Face message. */
    fun handle(type: String, m: JSONObject): Boolean {
        when (type) {
            "hf-results" -> {
                val l = m.getJSONArray("models")
                error.value = null
                results.value = (0 until l.length()).map { i -> l.getJSONObject(i).let { HfModel(it.getString("repo"), it.optLong("downloads"), it.optLong("likes")) } }
            }
            "hf-files" -> {
                val l = m.getJSONArray("files")
                error.value = null
                files.value = HfFiles(m.getString("repo"), (0 until l.length()).map { i -> l.getJSONObject(i).let { HfFile(it.getString("name"), it.optLong("size")) } }, m.optLong("ram"))
            }
            "hf-added" -> { files.value = null; results.value = null }
            "hf-error" -> error.value = m.getString("text")
            else -> return false
        }
        return true
    }
}
