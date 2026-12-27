package com.metaai.localchat

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

data class ParsedResponse(
    val reply: String,
    val rawPreview: String,
    val extracted: Boolean
)

/**
 * Parses JSON, NDJSON, SSE-prefixed lines, and Meta's `for (;;);` safety prefix.
 */
object ResponseParser {

    private val PRIORITY_KEYS = listOf(
        "response",
        "answer",
        "text",
        "content",
        "snippet",
        "delta",
        "message"
    )

    private const val MAX_RAW_CHARS = 12000

    fun parse(rawText: String, customPath: String): ParsedResponse {
        var txt = rawText.trimStart()
        if (txt.startsWith("for (;;);")) {
            txt = txt.removePrefix("for (;;);").trimStart()
        }

        val objs = mutableListOf<Any>()
        if (txt.isNotEmpty()) {
            val single = tryParseJson(txt)
            if (single != null) {
                objs.add(single)
            } else {
                for (rawLine in txt.lineSequence()) {
                    var line = rawLine.trim()
                    if (line.isEmpty()) continue
                    if (line.startsWith("data:")) {
                        line = line.removePrefix("data:").trim()
                    }
                    if (line.startsWith("for (;;);")) {
                        line = line.removePrefix("for (;;);").trimStart()
                    }
                    if (line.isEmpty() || line == "[DONE]") continue
                    val parsedLine = tryParseJson(line)
                    if (parsedLine != null) {
                        objs.add(parsedLine)
                    }
                }
            }
        }

        val rawPreview = if (objs.isNotEmpty()) {
            val combined = if (objs.size == 1) {
                prettyJson(objs[0])
            } else {
                objs.take(20).joinToString("\n---\n") { prettyJson(it) }
            }
            combined.take(MAX_RAW_CHARS)
        } else {
            txt.take(MAX_RAW_CHARS)
        }

        val path = customPath.trim()
        if (path.isNotEmpty() && objs.isNotEmpty()) {
            val hits = mutableListOf<String>()
            for (o in objs) {
                val value = extractByPath(o, path)
                if (!value.isNullOrBlank()) hits.add(value)
            }
            val reply = combineChunks(hits)
            if (reply.isNotEmpty()) {
                return ParsedResponse(reply, rawPreview, true)
            }
        }

        if (objs.isNotEmpty()) {
            var bestRank: Int? = null
            val ranked = mutableListOf<Pair<Int, String>>()
            for (o in objs) {
                val found = mutableListOf<Pair<Int, String>>()
                collectCandidates(o, found, 0)
                if (found.isNotEmpty()) {
                    val minRank = found.minOf { it.first }
                    if (bestRank == null || minRank < bestRank) {
                        bestRank = minRank
                    }
                    ranked.addAll(found)
                }
            }
            if (bestRank != null) {
                val selected = ranked.filter { it.first == bestRank }.map { it.second }
                val reply = combineChunks(selected)
                if (reply.isNotEmpty()) {
                    return ParsedResponse(reply, rawPreview, true)
                }
            }
        }

        val fallback =
            "تم استلام رد من الخادم لكن تعذّر استخراج النص تلقائياً. " +
                "اضغط (عرض الرد الخام) أسفل الرسالة وحدّد مسار النص الصحيح في حقل response_path بالإعدادات."
        return ParsedResponse(fallback, rawPreview, false)
    }

    private fun tryParseJson(s: String): Any? {
        return try {
            val tok = JSONTokener(s).nextValue()
            if (tok is JSONObject || tok is JSONArray) tok else null
        } catch (_: Exception) {
            null
        }
    }

    private fun prettyJson(v: Any): String {
        return try {
            when (v) {
                is JSONObject -> v.toString(2)
                is JSONArray -> v.toString(2)
                else -> v.toString()
            }
        } catch (_: Exception) {
            v.toString()
        }
    }

    private fun extractByPath(root: Any, path: String): String? {
        var cur: Any? = root
        for (rawPart in path.split(".")) {
            val part = rawPart.trim()
            if (part.isEmpty()) continue
            cur = when (cur) {
                is JSONObject -> if (cur.has(part)) cur.opt(part) else return null
                is JSONArray -> {
                    val idx = part.toIntOrNull() ?: return null
                    if (idx in 0 until cur.length()) cur.opt(idx) else return null
                }
                else -> return null
            }
        }
        return when (cur) {
            null, JSONObject.NULL -> null
            is String -> cur
            is JSONObject -> cur.toString(2)
            is JSONArray -> cur.toString(2)
            else -> cur.toString()
        }
    }

    private fun collectCandidates(node: Any?, out: MutableList<Pair<Int, String>>, depth: Int) {
        if (node == null || depth > 14) return
        when (node) {
            is JSONObject -> {
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = node.opt(k)
                    val rank = PRIORITY_KEYS.indexOf(k.lowercase())
                    if (rank >= 0 && v is String && v.isNotBlank()) {
                        out.add(rank to v)
                    } else {
                        collectCandidates(v, out, depth + 1)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectCandidates(node.opt(i), out, depth + 1)
                }
            }
        }
    }

    private fun combineChunks(chunks: List<String>): String {
        val cleaned = chunks.filter { it.isNotBlank() }
        if (cleaned.isEmpty()) return ""
        if (cleaned.size == 1) return cleaned[0]
        val firstTrim = cleaned[0].trimStart()
        if (firstTrim.length >= 8 && cleaned.drop(1).all { it.trimStart().startsWith(firstTrim.take(8)) }) {
            return cleaned.maxByOrNull { it.length } ?: cleaned[0]
        }
        if (cleaned.all { it.length < 40 }) {
            return cleaned.joinToString("")
        }
        return cleaned.distinct().joinToString("\n\n")
    }
}
