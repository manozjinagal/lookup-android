package com.lookup.app

import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** One meaning of a word, with optional Hindi versions filled in after translation. */
data class Sense(
    val definition: String,
    val example: String?,
    var definitionHi: String? = null,
    var exampleHi: String? = null,
)

/** English definitions for one part of speech (noun, verb, ...). */
data class PosGroup(
    val pos: String,
    val senses: List<Sense>,
    val synonyms: List<String>,
)

/** Translations grouped by part of speech, e.g. noun: खुशी, आनंद. */
data class TranslationGroup(val pos: String, val words: List<String>)

data class Translation(val text: String, val groups: List<TranslationGroup>)

data class DictionaryEntry(
    val word: String,
    val phonetic: String?,
    val audioUrl: String?,
    val groups: List<PosGroup>,
)

data class LookupResult(
    /** What the person selected, cleaned up. */
    val query: String,
    val isHindiQuery: Boolean,
    /** For a Hindi query: the English word we looked up. For English: same as query. */
    val englishWord: String,
    val phonetic: String?,
    val audioUrl: String?,
    /** Main translation: Hindi for an English query, English for a Hindi query. */
    val mainTranslation: String?,
    val translationGroups: List<TranslationGroup>,
    val englishGroups: List<PosGroup>,
    val synonyms: List<String>,
)

class OfflineException(cause: Throwable) : IOException(cause)

object Dictionary {

    private const val DICT_URL = "https://api.dictionaryapi.dev/api/v2/entries/en/"
    private const val TRANSLATE_URL = "https://translate.googleapis.com/translate_a/single"
    private const val MAX_SENSES_PER_POS = 4

    private val POS_HINDI = mapOf(
        "noun" to "संज्ञा",
        "verb" to "क्रिया",
        "adjective" to "विशेषण",
        "adverb" to "क्रियाविशेषण",
        "pronoun" to "सर्वनाम",
        "preposition" to "पूर्वसर्ग",
        "conjunction" to "संयोजक",
        "interjection" to "विस्मयादिबोधक",
        "exclamation" to "विस्मयादिबोधक",
        "abbreviation" to "संक्षिप्त रूप",
        "article" to "उपपद",
        "determiner" to "निर्धारक",
        "phrase" to "वाक्यांश",
        "prefix" to "उपसर्ग",
        "suffix" to "प्रत्यय",
    )

    fun hindiPos(pos: String): String? = POS_HINDI[pos.lowercase()]

    fun isHindi(text: String): Boolean = text.any { it in 'ऀ'..'ॿ' }

    // Letters, digits and Devanagari vowel signs; drops quotes, commas, the danda (।) etc.
    private fun isWordChar(c: Char): Boolean {
        if (c.isLetterOrDigit()) return true
        val type = Character.getType(c)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()
    }

    /** Trims the selection to something worth looking up. */
    fun cleanQuery(raw: CharSequence?): String {
        if (raw == null) return ""
        val text = raw.toString()
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim { !isWordChar(it) }
        return if (text.length > 120) text.take(120) else text
    }

    private val pool = Executors.newCachedThreadPool()

    private fun <T> background(block: () -> T): Future<T> = pool.submit(Callable { block() })

    // Recent finished lookups, so a repeat lookup opens instantly.
    private val cache = object : LinkedHashMap<String, LookupResult>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LookupResult>?) = size > 60
    }

    fun cached(rawQuery: String): LookupResult? =
        synchronized(cache) { cache[cleanQuery(rawQuery).lowercase()] }

    fun remember(result: LookupResult) {
        synchronized(cache) { cache[result.query.lowercase()] = result }
        synchronized(cache) { cache[result.englishWord.lowercase()] = result }
    }

    /**
     * Full lookup. Runs network calls: call from a background thread.
     * With [translateDefinitions] false it skips the slowest step (Hindi for every
     * definition and example) so the popup can show results sooner; call
     * [addHindiToDefinitions] afterwards to fill those in.
     */
    fun lookup(rawQuery: String, translateDefinitions: Boolean = true): LookupResult {
        val query = cleanQuery(rawQuery)
        val r = if (isHindi(query)) lookupHindi(query) else lookupEnglish(query)
        if (translateDefinitions) addHindiToDefinitions(r)
        return r
    }

    /** Adds Hindi under each English definition and example. Returns true if any were added. */
    fun addHindiToDefinitions(r: LookupResult): Boolean {
        if (r.englishGroups.isEmpty()) return false
        if (r.englishGroups.all { g -> g.senses.all { it.definitionHi != null } }) return false
        translateSenses(r.englishGroups)
        return r.englishGroups.any { g -> g.senses.any { it.definitionHi != null } }
    }

    private fun lookupEnglish(query: String): LookupResult {
        val word = query.lowercase()
        // The dictionary and the translation don't depend on each other: fetch both at once.
        val translationJob = background {
            runCatching { translate(query, "en", "hi", withDictionary = true) }.getOrNull()
        }
        val entry = fetchDictionary(word)
        val translation = translationJob.get()
        if (entry == null && translation == null) {
            // Both failed: most likely no internet.
            throw OfflineException(IOException("lookup failed"))
        }
        val groups = entry?.groups.orEmpty()
        return LookupResult(
            query = entry?.word ?: query,
            isHindiQuery = false,
            englishWord = entry?.word ?: query,
            phonetic = entry?.phonetic,
            audioUrl = entry?.audioUrl,
            mainTranslation = translation?.text?.takeIf { it.isNotBlank() && !it.equals(query, true) },
            translationGroups = translation?.groups.orEmpty(),
            englishGroups = groups,
            synonyms = groups.flatMap { it.synonyms }.distinct().take(12),
        )
    }

    private fun lookupHindi(query: String): LookupResult {
        val translation = try {
            translate(query, "hi", "en", withDictionary = true)
        } catch (e: IOException) {
            throw OfflineException(e)
        }
        // Pick an English word to show full definitions for.
        val candidates = buildList {
            val main = translation.text.trim().lowercase()
            if (main.isNotEmpty() && !main.contains(' ')) add(main)
            translation.groups.flatMap { it.words }.forEach { add(it.lowercase()) }
            if (main.isNotEmpty()) add(main)
        }.distinct()
        // Try up to three English candidates at once and keep the first, in order, that exists.
        val jobs = candidates.take(3).map { c -> background { runCatching { fetchDictionary(c) }.getOrNull() } }
        val entry = jobs.firstNotNullOfOrNull { it.get() }
        val groups = entry?.groups.orEmpty()
        return LookupResult(
            query = query,
            isHindiQuery = true,
            englishWord = entry?.word ?: translation.text,
            phonetic = entry?.phonetic,
            audioUrl = entry?.audioUrl,
            mainTranslation = translation.text,
            translationGroups = translation.groups,
            englishGroups = groups,
            synonyms = groups.flatMap { it.synonyms }.distinct().take(12),
        )
    }

    /** English definitions from the free dictionaryapi.dev. Null if the word isn't there. */
    fun fetchDictionary(word: String): DictionaryEntry? {
        val body = try {
            httpGet(DICT_URL + URLEncoder.encode(word, "UTF-8").replace("+", "%20"))
        } catch (e: IOException) {
            return null
        } ?: return null
        return parseDictionary(body)
    }

    fun parseDictionary(body: String): DictionaryEntry? {
        val trimmed = body.trim()
        if (!trimmed.startsWith("[")) return null
        val entries = JSONArray(trimmed)
        if (entries.length() == 0) return null

        var word: String? = null
        var phonetic: String? = null
        var audio: String? = null
        val defs = LinkedHashMap<String, MutableList<Sense>>()
        val syns = LinkedHashMap<String, MutableList<String>>()

        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            if (word == null) word = entry.optString("word").ifBlank { null }
            if (phonetic == null) phonetic = entry.optString("phonetic").ifBlank { null }

            val phonetics = entry.optJSONArray("phonetics") ?: JSONArray()
            for (p in 0 until phonetics.length()) {
                val ph = phonetics.optJSONObject(p) ?: continue
                val text = ph.optString("text").ifBlank { null }
                val url = ph.optString("audio").ifBlank { null }
                if (phonetic == null && text != null) phonetic = text
                if (url != null) {
                    // Prefer the US recording, else take the first one.
                    if (audio == null || (url.contains("-us") && !audio.contains("-us"))) {
                        audio = if (url.startsWith("//")) "https:$url" else url
                    }
                }
            }

            val meanings = entry.optJSONArray("meanings") ?: JSONArray()
            for (m in 0 until meanings.length()) {
                val meaning = meanings.optJSONObject(m) ?: continue
                val pos = meaning.optString("partOfSpeech").ifBlank { "other" }
                val list = defs.getOrPut(pos) { mutableListOf() }
                val synList = syns.getOrPut(pos) { mutableListOf() }
                addStrings(meaning.optJSONArray("synonyms"), synList)
                val definitions = meaning.optJSONArray("definitions") ?: JSONArray()
                for (d in 0 until definitions.length()) {
                    val def = definitions.optJSONObject(d) ?: continue
                    addStrings(def.optJSONArray("synonyms"), synList)
                    val text = def.optString("definition").trim()
                    if (text.isEmpty() || list.size >= MAX_SENSES_PER_POS) continue
                    if (list.any { it.definition == text }) continue
                    list.add(Sense(text, def.optString("example").trim().ifBlank { null }))
                }
            }
        }

        val groups = defs.mapNotNull { (pos, senses) ->
            if (senses.isEmpty()) null
            else PosGroup(pos, senses, syns[pos].orEmpty().distinct().take(8))
        }
        if (groups.isEmpty()) return null
        return DictionaryEntry(word ?: "", phonetic, audio, groups)
    }

    private fun addStrings(array: JSONArray?, into: MutableList<String>) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val s = array.optString(i).trim()
            if (s.isNotEmpty()) into.add(s)
        }
    }

    /**
     * Free Google Translate web endpoint (no API key). Not an official service,
     * so every caller treats a failure as "no Hindi available" rather than a crash.
     */
    fun translate(text: String, from: String, to: String, withDictionary: Boolean = false): Translation {
        val params = buildString {
            append("client=gtx&sl=").append(from).append("&tl=").append(to).append("&dt=t")
            if (withDictionary) append("&dt=bd")
        }
        val body = httpPost("$TRANSLATE_URL?$params", "q=" + URLEncoder.encode(text, "UTF-8"))
        return parseTranslation(body)
    }

    fun parseTranslation(body: String): Translation {
        val root = JSONArray(body)
        val sb = StringBuilder()
        root.optJSONArray(0)?.let { segments ->
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONArray(i) ?: continue
                val piece = seg.opt(0)
                if (piece is String) sb.append(piece)
            }
        }
        val groups = mutableListOf<TranslationGroup>()
        root.optJSONArray(1)?.let { dict ->
            for (i in 0 until dict.length()) {
                val g = dict.optJSONArray(i) ?: continue
                val pos = g.optString(0)
                val words = mutableListOf<String>()
                addStrings(g.optJSONArray(1), words)
                if (words.isNotEmpty()) groups.add(TranslationGroup(pos, words.distinct().take(8)))
            }
        }
        return Translation(sb.toString().trim(), groups)
    }

    /** Adds Hindi versions of every definition and example, in as few requests as possible. */
    private fun translateSenses(groups: List<PosGroup>) {
        val senses = groups.flatMap { it.senses }
        if (senses.isEmpty()) return
        val lines = mutableListOf<String>()
        senses.forEach { s ->
            lines.add(s.definition)
            s.example?.let { lines.add(it) }
        }
        val hindi = translateLines(lines) ?: return
        var i = 0
        senses.forEach { s ->
            s.definitionHi = hindi[i++]
            if (s.example != null) s.exampleHi = hindi[i++]
        }
    }

    /** Translates each line to Hindi. Returns null if translation is unavailable. */
    private fun translateLines(lines: List<String>): List<String>? {
        val clean = lines.map { it.replace('\n', ' ') }
        return try {
            val joined = translate(clean.joinToString("\n"), "en", "hi").text
            val parts = joined.split('\n').map { it.trim() }
            if (parts.size == clean.size) parts
            else clean.map { line -> background { translate(line, "en", "hi").text } }.map { it.get() }
        } catch (e: Exception) {
            null
        }
    }

    // ---- HTTP ----
    // Connections are not disconnect()ed, so Android keeps them alive and reuses the TLS session.
    // Responses are cached on disk for a month, so a word you've looked up before opens instantly.

    private const val CACHE_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
    private const val NOT_FOUND = "\u0000404"
    @Volatile private var cacheDir: File? = null

    /** Call once at startup so responses can be cached. */
    fun init(dir: File) {
        cacheDir = File(dir, "lookup-http").apply { mkdirs() }
    }

    private fun cacheFile(key: String): File? {
        val dir = cacheDir ?: return null
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
        return File(dir, digest.joinToString("") { "%02x".format(it) })
    }

    private fun diskGet(key: String): String? {
        val f = cacheFile(key) ?: return null
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > CACHE_MAX_AGE_MS) return null
        return runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
    }

    private fun diskPut(key: String, body: String) {
        val f = cacheFile(key) ?: return
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(body, Charsets.UTF_8)
            tmp.renameTo(f)
        }
    }

    /** Returns the body, or null on HTTP 404. Throws IOException on network trouble. */
    private fun httpGet(url: String): String? {
        diskGet(url)?.let { return if (it == NOT_FOUND) null else it }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "LookUp-Android/1.0")
        val code = conn.responseCode
        if (code == 404) {
            conn.errorStream?.close()
            diskPut(url, NOT_FOUND)
            return null
        }
        if (code !in 200..299) {
            conn.errorStream?.close()
            throw IOException("HTTP $code")
        }
        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        diskPut(url, body)
        return body
    }

    private fun httpPost(url: String, form: String): String {
        val key = "$url\n$form"
        diskGet(key)?.let { return it }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.errorStream?.close()
            throw IOException("HTTP $code")
        }
        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        diskPut(key, body)
        return body
    }
}
