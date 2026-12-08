package tr.jarvis.vision

import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Photo question → Gemini generateContent (REST), with Google Search grounding when available. */
class VisionClient(private val apiKey: String) {

    data class Answer(val text: String, val searched: Boolean)

    fun ask(jpeg: ByteArray, question: String): Answer {
        val prompt = "Fotoğrafa bakarak kullanıcının sorusunu Türkçe yanıtla. Kısa ve net ol (en fazla 4 cümle), liste ve emoji kullanma. " +
            "Bir ürün görüyorsan onu olabildiğince kesin tanımla: tür, marka, model, renk, görünen yazılar; bunları 'URUN:' ile başlayan " +
            "ayrı bir satırda arama sorgusu olarak da yaz. Fiyat tahmini yapma, fiyatı başka bir adım web'de arayacak. " +
            "Görüntü net değilse bunu söyle.\n\nSoru: $question"
        // Search grounding on REST is not in this key's free quota (429); the Live model searches instead.
        return Answer(generate(jpeg, prompt, search = SEARCH), SEARCH)
    }

    private class ApiError(val code: Int, msg: String) : Exception(msg)

    private fun generate(jpeg: ByteArray, prompt: String, search: Boolean): String {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "image/jpeg")
                    .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))))
                .put(JSONObject().put("text", prompt)))))
        if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrDefault(text.take(200))
                throw ApiError(resp.code, msg)
            }
            val parts = JSONObject(text).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts")
            return buildString { for (i in 0 until parts.length()) append(parts.getJSONObject(i).optString("text")) }.trim()
        }
    }

    companion object {
        private const val TAG = "JarvisVision"
        const val MODEL = "gemini-3.5-flash-lite"
        private const val SEARCH = false
        private val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .build()
    }
}
