package com.auxygen.dj.spotify

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

data class HttpResponse(val code: Int, val body: String = "", val headers: Map<String, String> = emptyMap()) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/** Blocking HTTP. The app uses [UrlConnectionTransport]; tests plug in a fake Spotify. */
fun interface HttpTransport {
    fun execute(req: HttpRequest): HttpResponse
}

class UrlConnectionTransport(private val timeoutMs: Int = 10_000) : HttpTransport {
    override fun execute(req: HttpRequest): HttpResponse {
        val c = URL(req.url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = req.method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            req.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (req.method == "PUT" || req.method == "POST") {
                // Spotify answers 411 to a PUT/POST without a Content-Length, so always send a body.
                val bytes = (req.body ?: "").toByteArray()
                c.doOutput = true
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val headers = c.headerFields.filterKeys { it != null }.mapValues { it.value.firstOrNull() ?: "" }
            return HttpResponse(code, body, headers)
        } finally {
            c.disconnect()
        }
    }
}

/** A Spotify error. [reason] is Spotify's player error reason, e.g. PREMIUM_REQUIRED or NO_ACTIVE_DEVICE. */
class SpotifyException(
    val status: Int,
    override val message: String,
    val reason: String? = null,
    val retryAfterSec: Int? = null,
) : Exception(message)

internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

internal fun form(vararg pairs: Pair<String, String>): String = pairs.joinToString("&") { "${enc(it.first)}=${enc(it.second)}" }

/** Query string of a URL or request target, decoded. */
internal fun queryParams(urlOrTarget: String): Map<String, String> {
    val q = urlOrTarget.substringAfter('?', "").substringBefore('#')
    if (q.isEmpty()) return emptyMap()
    return q.split('&').filter { it.isNotEmpty() }.associate {
        val k = it.substringBefore('=')
        val v = it.substringAfter('=', "")
        java.net.URLDecoder.decode(k, "UTF-8") to java.net.URLDecoder.decode(v, "UTF-8")
    }
}
