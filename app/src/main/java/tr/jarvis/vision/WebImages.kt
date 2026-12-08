package tr.jarvis.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Pictures for search results: the cover image (og:image / twitter:image) of the pages Google Search
 * grounded the answer on, with Wikipedia page images as a fallback. Pages are only read, never rendered.
 */
object WebImages {
    data class Slide(val bitmap: Bitmap, val caption: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .build()
    private const val UA = "Mozilla/5.0 (Linux; Android 7.1.2) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91 Mobile Safari/537.36"
    private val metaRe = Regex("""<meta[^>]+(?:property|name)\s*=\s*["'](?:og:image|og:image:url|twitter:image)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val contentRe = Regex("""content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    /** [sources] = (url, site name) from grounding; [query] for the Wikipedia fallback. At most [max] slides. */
    fun collect(sources: List<Pair<String, String>>, query: String, max: Int = 6): List<Slide> {
        val out = ArrayList<Slide>()
        val seen = HashSet<String>()
        for ((url, site) in sources) {
            if (out.size >= max) break
            val img = runCatching { ogImage(url) }.getOrNull() ?: continue
            if (!seen.add(img)) continue
            runCatching { download(img) }.getOrNull()?.let { out.add(Slide(it, site)) }
        }
        // Fallbacks when the answer had no searchable sources (or their pages had no cover image).
        val fallbacks = listOf<Pair<String, () -> List<Pair<String, String>>>>(
            "Vikipedi" to { wikipedia("tr", query) },
            "Wikipedia" to { wikipedia("en", query) },
            "Wikimedia Commons" to { commons(query) },
        )
        for ((label, fetch) in fallbacks) {
            if (out.size >= 3 || query.isBlank()) break
            val found = runCatching { fetch() }.onFailure { Log.w("JarvisWeb", "$label failed: ${it.message}") }.getOrDefault(emptyList())
            for ((img, title) in found) {
                if (out.size >= max) break
                if (!seen.add(img)) continue
                runCatching { download(img) }.getOrNull()?.let { out.add(Slide(it, "$label · $title")) }
            }
        }
        Log.i("JarvisWeb", "slides=${out.size} from ${sources.size} sources")
        return out
    }

    private fun ogImage(url: String): String? {
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val src = r.body.source()
            src.request(200_000)
            val html = src.buffer.snapshot().utf8()
            val tag = metaRe.find(html)?.value ?: return null
            val img = contentRe.find(tag)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return null
            return r.request.url.resolve(img)?.toString()
        }
    }

    private val tr = java.util.Locale("tr", "TR")
    private fun words(query: String) = query.lowercase(tr).split(Regex("\\s+")).filter { it.length > 1 }
    /** An unrelated picture is worse than none: the title must contain every word of the query. */
    private fun matches(title: String, query: String) = words(query).all { title.lowercase(tr).contains(it) }

    /** Free images in Commons whose file name contains the query words. */
    private fun commons(query: String): List<Pair<String, String>> {
        val q = URLEncoder.encode(query, "UTF-8")
        val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=10" +
            "&gsrsearch=$q&prop=imageinfo&iiprop=url|mime&iiurlwidth=800"
        client.newCall(Request.Builder().url(url).header("User-Agent", "JarvisTablet/0.1").build()).execute().use { r ->
            val pages = JSONObject(r.body.string()).optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
            return pages.keys().asSequence().mapNotNull { k ->
                val p = pages.getJSONObject(k); val t = p.optString("title").removePrefix("File:").substringBeforeLast('.')
                val info = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: return@mapNotNull null
                if (!info.optString("mime").startsWith("image/jpeg") && !info.optString("mime").startsWith("image/png")) return@mapNotNull null
                if (!matches(t, query)) null else info.optString("thumburl").ifBlank { null }?.let { it to t }
            }.toList()
        }
    }

    private fun wikipedia(lang: String, query: String): List<Pair<String, String>> {
        val q = URLEncoder.encode(query, "UTF-8")
        val url = "https://$lang.wikipedia.org/w/api.php?action=query&format=json&prop=pageimages&piprop=thumbnail&pithumbsize=800" +
            "&generator=search&gsrlimit=4&gsrsearch=$q"
        client.newCall(Request.Builder().url(url).header("User-Agent", "JarvisTablet/0.1").build()).execute().use { r ->
            val pages = JSONObject(r.body.string()).optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
            return pages.keys().asSequence().mapNotNull { k ->
                val p = pages.getJSONObject(k)
                val t = p.optString("title")
                if (!matches(t, query)) null else p.optJSONObject("thumbnail")?.optString("source")?.let { it to t }
            }.toList()
        }
    }

    /** Downloads and decodes at most ~900 px on the long side; skips tiny images (logos, icons). */
    private fun download(url: String): Bitmap? {
        client.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) return null
            val bytes = r.body.bytes()
            if (bytes.size > 6_000_000) return null
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth < 200 || o.outHeight < 150) return null
            var s = 1
            while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 900) s *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
        }
    }
}
