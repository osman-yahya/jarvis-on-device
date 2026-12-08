package tr.jarvis.live

import android.util.Base64
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Raw-WebSocket client for the Gemini Live API (BidiGenerateContent).
 * Audio in: PCM16 16 kHz mono. Audio out: PCM16 24 kHz mono.
 * The API key never appears in logs: only the request object holds it.
 */
/** This LAN has no IPv6 route: try IPv4 addresses first so we never wait on a dead IPv6 connect. */
object Ipv4FirstDns : okhttp3.Dns {
    override fun lookup(hostname: String): List<java.net.InetAddress> =
        okhttp3.Dns.SYSTEM.lookup(hostname).sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
}

/** Logs where connection time goes (DNS, TCP, TLS). */
class TimingListener : okhttp3.EventListener() {
    private val t0 = android.os.SystemClock.elapsedRealtime()
    private fun log(what: String) { Log.i("JarvisNet", "$what +${android.os.SystemClock.elapsedRealtime() - t0} ms") }
    override fun dnsStart(call: okhttp3.Call, domainName: String) = log("dns start")
    override fun dnsEnd(call: okhttp3.Call, domainName: String, inetAddressList: List<java.net.InetAddress>) =
        log("dns end (${inetAddressList.joinToString { it.hostAddress ?: "?" }})")
    override fun connectStart(call: okhttp3.Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) =
        log("connect ${inetSocketAddress.address?.hostAddress}")
    override fun secureConnectStart(call: okhttp3.Call) = log("tls start")
    override fun secureConnectEnd(call: okhttp3.Call, handshake: okhttp3.Handshake?) = log("tls end")
    override fun connectFailed(call: okhttp3.Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy,
                               protocol: okhttp3.Protocol?, ioe: java.io.IOException) = log("connect FAILED ${inetSocketAddress.address?.hostAddress}: ${ioe.message}")
    override fun responseHeadersEnd(call: okhttp3.Call, response: okhttp3.Response) = log("http ${response.code}")
}

class GeminiLiveSession(
    private val apiKey: String,
    private val config: Config,
    private val listener: Listener,
) {
    data class Config(
        val model: String,
        val systemInstruction: String,
        val languageCode: String?,
        val voiceName: String?,
        val functionDeclarations: JSONArray,
        val googleSearch: Boolean,
    )

    interface Listener {
        fun onReady()
        fun onAudio(pcm24k: ByteArray)
        fun onInputTranscript(text: String)
        fun onOutputTranscript(text: String)
        fun onInterrupted()
        fun onTurnComplete()
        /** Returns the JSON object to send back as the function response. */
        fun onToolCall(name: String, args: JSONObject): JSONObject
        fun onToolStart(name: String) {}
        /** Search grounding (sources of a Google Search answer), when the server sends it. */
        fun onGrounding(meta: JSONObject) {}
        fun onToolEnd() {}
        fun onClosed(reason: String, error: Boolean)
    }

    private val toolExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile var ready = false
        private set
    @Volatile private var closed = false
    private var ws: WebSocket? = null

    fun connect() {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val addrs = runCatching { Ipv4FirstDns.lookup(HOST) }
        Log.i(TAG, "dns ${android.os.SystemClock.elapsedRealtime() - t0} ms -> ${addrs.getOrNull()?.firstOrNull()?.hostAddress ?: addrs.exceptionOrNull()?.message}")
        val req = Request.Builder().url(URL + apiKey).build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "socket open, sending setup")
                webSocket.send(buildSetup().toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "server closing code=$code reason=$reason")
                webSocket.close(1000, null)
                finish("server closed ($code) $reason", code != 1000)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val body = runCatching { response?.body?.string() }.getOrNull()
                if (closed) { Log.d(TAG, "late failure after close: ${t.javaClass.simpleName}"); return }
                Log.e(TAG, "socket failure: ${t.javaClass.simpleName}: ${t.message} http=${response?.code} body=$body cause=${t.cause}")
                finish("failure: ${t.message}", true)
            }
        })
    }

    fun sendAudio(pcm16k: ByteArray, len: Int = pcm16k.size) {
        if (!ready || closed) return
        val b64 = Base64.encodeToString(pcm16k, 0, len, Base64.NO_WRAP)
        ws?.send("""{"realtimeInput":{"audio":{"data":"$b64","mimeType":"audio/pcm;rate=16000"}}}""")
    }

    fun sendAudioStreamEnd() {
        if (ready && !closed) ws?.send("""{"realtimeInput":{"audioStreamEnd":true}}""")
    }

    fun sendText(text: String) {
        if (!ready || closed) return
        // clientContent with turnComplete = a complete user turn the model must answer (unlike realtimeInput.text).
        val turn = JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))
        ws?.send(JSONObject().put("clientContent", JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", true)).toString())
    }

    fun sendImage(jpeg: ByteArray) {
        if (!ready || closed) return
        val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        ws?.send("""{"realtimeInput":{"video":{"data":"$b64","mimeType":"image/jpeg"}}}""")
    }

    fun close() {
        if (closed) return
        ws?.close(1000, "bye")
        finish("client closed", false)
    }

    private fun finish(reason: String, error: Boolean) {
        if (closed) return
        closed = true; ready = false
        toolExecutor.shutdown()
        listener.onClosed(reason, error)
    }

    private fun buildSetup(): JSONObject {
        val speech = JSONObject()
        config.languageCode?.let { speech.put("languageCode", it) }
        config.voiceName?.let {
            speech.put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", it)))
        }
        val gen = JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
        if (speech.length() > 0) gen.put("speechConfig", speech)
        val tools = JSONArray()
        if (config.functionDeclarations.length() > 0) tools.put(JSONObject().put("functionDeclarations", config.functionDeclarations))
        if (config.googleSearch) tools.put(JSONObject().put("googleSearch", JSONObject()))
        val setup = JSONObject()
            .put("model", config.model)
            .put("generationConfig", gen)
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", config.systemInstruction))))
            .put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject()
                .put("disabled", false)
                .put("prefixPaddingMs", 200)
                .put("silenceDurationMs", 700)))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        if (tools.length() > 0) setup.put("tools", tools)
        return JSONObject().put("setup", setup)
    }

    private fun handle(text: String) {
        val msg = try { JSONObject(text) } catch (e: Exception) {
            Log.w(TAG, "non-JSON message (${text.length} chars)"); return
        }
        when {
            msg.has("setupComplete") -> {
                ready = true
                Log.i(TAG, "setupComplete")
                listener.onReady()
            }
            msg.has("serverContent") -> handleContent(msg.getJSONObject("serverContent"))
            msg.has("toolCall") -> handleToolCall(msg.getJSONObject("toolCall"))
            msg.has("toolCallCancellation") -> Log.i(TAG, "toolCallCancellation ${msg.getJSONObject("toolCallCancellation")}")
            msg.has("goAway") -> Log.i(TAG, "goAway ${msg.getJSONObject("goAway")}")
            msg.has("sessionResumptionUpdate") -> {}
        }
        msg.optJSONObject("usageMetadata")?.let { Log.d(TAG, "usage total=${it.optInt("totalTokenCount")}") }
    }

    private fun handleContent(c: JSONObject) {
        c.optJSONObject("groundingMetadata")?.let { g -> Log.i(TAG, "grounding keys=" + g.keys().asSequence().toList() + " chunks=" + g.optJSONArray("groundingChunks")?.toString()?.take(1200) + " queries=" + g.optJSONArray("webSearchQueries")); listener.onGrounding(g) }
        c.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                p.optJSONObject("inlineData")?.let { d ->
                    if (d.optString("mimeType").startsWith("audio")) {
                        listener.onAudio(Base64.decode(d.getString("data"), Base64.DEFAULT))
                    }
                }
            }
        }
        c.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let(listener::onInputTranscript)
        c.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let(listener::onOutputTranscript)
        if (c.optBoolean("interrupted")) listener.onInterrupted()
        if (c.optBoolean("turnComplete")) listener.onTurnComplete()
    }

    /** Tools may take seconds (camera, web): run them off the socket thread. */
    private fun handleToolCall(tc: JSONObject) {
        val calls = tc.optJSONArray("functionCalls") ?: return
        if (closed) return
        try { toolExecutor.execute { runTools(calls) } } catch (e: java.util.concurrent.RejectedExecutionException) { Log.w(TAG, "tool call after close ignored") }
    }

    private fun runTools(calls: JSONArray) {
        val responses = JSONArray()
        for (i in 0 until calls.length()) {
            val fc = calls.getJSONObject(i)
            val name = fc.getString("name")
            val args = fc.optJSONObject("args") ?: JSONObject()
            Log.i(TAG, "toolCall $name $args")
            listener.onToolStart(name)
            val result = runCatching { listener.onToolCall(name, args) }
                .getOrElse { JSONObject().put("error", it.message ?: it.javaClass.simpleName) }
            responses.put(JSONObject().put("id", fc.optString("id")).put("name", name).put("response", result))
        }
        Log.i(TAG, "toolResponse $responses".take(400))
        if (!closed) ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses)).toString())
        listener.onToolEnd()
    }

    companion object {
        private const val TAG = "JarvisLive"
        private const val HOST = "generativelanguage.googleapis.com"
        private const val URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key="
        private val client = OkHttpClient.Builder()
            .dns(Ipv4FirstDns)
            .eventListenerFactory { TimingListener() }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }
}
