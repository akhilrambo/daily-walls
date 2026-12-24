package com.akhil.dailywalls

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Pin(val url: String, val width: Int, val height: Int, val text: String)

object Pinterest {
    private const val TAG = "Pinterest"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    fun search(query: String, pages: Int = 3): List<Pin> {
        lastError = null
        val fromApi = try { searchApi(query, pages) } catch (e: Exception) { Log.w(TAG, "api failed", e); lastError = "Pinterest: ${e.message}"; emptyList() }
        if (fromApi.isNotEmpty()) return fromApi
        return try { searchHtml(query) } catch (e: Exception) { Log.w(TAG, "html failed", e); lastError = "Pinterest: ${e.message}"; emptyList() }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 40_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        return conn
    }

    private fun getText(url: String, headers: Map<String, String>): String {
        val conn = open(url, headers)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    @Volatile var lastError: String? = null

    private fun searchApi(q: String, pages: Int): List<Pin> {
        val src = "/search/pins/?q=${enc(q)}&rs=typed"
        val out = LinkedHashMap<String, Pin>()
        var bookmark: String? = null
        for (page in 0 until pages) {
            val opts = JSONObject()
                .put("query", q)
                .put("scope", "pins")
                .put("rs", "typed")
                .put("page_size", 50)
                .put("redux_normalize_feed", true)
            if (bookmark != null) opts.put("bookmarks", org.json.JSONArray().put(bookmark))
            val data = JSONObject().put("options", opts).put("context", JSONObject())
            val url = "https://www.pinterest.com/resource/BaseSearchResource/get/" +
                "?source_url=${enc(src)}&data=${enc(data.toString())}"
            val body = getText(url, mapOf(
                "Accept" to "application/json, text/javascript, */*; q=0.01",
                "X-Requested-With" to "XMLHttpRequest",
                "X-Pinterest-AppState" to "active",
                "X-Pinterest-Source-Url" to src,
                "X-Pinterest-PWS-Handler" to "www/search/[scope].js",
                "Referer" to "https://www.pinterest.com/"
            ))
            val json = JSONObject(body)
            val before = out.size
            walk(json, out)
            bookmark = json.optJSONObject("resource_response")?.optString("bookmark")?.takeIf { it.isNotEmpty() && it != "-end-" }
            if (bookmark == null || out.size == before) break
        }
        return out.values.toList()
    }

    private fun str(o: JSONObject, key: String): String =
        if (o.has(key) && !o.isNull(key)) o.optString(key, "") else ""

    private fun walk(v: Any?, out: MutableMap<String, Pin>) {
        when (v) {
            is JSONObject -> {
                val orig = v.optJSONObject("images")?.optJSONObject("orig")
                if (orig != null) {
                    val u = str(orig, "url")
                    val w = orig.optInt("width")
                    val h = orig.optInt("height")
                    if (u.startsWith("http") && w > 0 && h > 0 && !out.containsKey(u)) {
                        val text = listOf(
                            "grid_title", "title", "description", "auto_alt_text",
                            "seo_alt_text", "closeup_unified_description"
                        ).joinToString(" ") { str(v, it) }
                        out[u] = Pin(u, w, h, text)
                    }
                }
                val keys = v.keys()
                while (keys.hasNext()) walk(v.opt(keys.next()), out)
            }
            is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), out)
        }
    }

    private val origRe = Regex("\"orig\"\\s*:\\s*\\{([^{}]*)\\}")

    private fun searchHtml(q: String): List<Pin> {
        val body = getText(
            "https://www.pinterest.com/search/pins/?q=${enc(q)}&rs=typed",
            mapOf("Accept" to "text/html")
        )
        val out = LinkedHashMap<String, Pin>()
        for (m in origRe.findAll(body)) {
            try {
                val o = JSONObject("{" + m.groupValues[1] + "}")
                val u = str(o, "url")
                val w = o.optInt("width")
                val h = o.optInt("height")
                if (u.startsWith("http") && w > 0 && h > 0) out.putIfAbsent(u, Pin(u, w, h, ""))
            } catch (_: Exception) {
            }
        }
        return out.values.toList()
    }

    fun download(url: String, dest: File, minBytes: Long = 50_000): Boolean = Security.safeDownload(
        url, dest, mapOf("User-Agent" to UA, "Referer" to "https://www.pinterest.com/"), minBytes
    )
}
