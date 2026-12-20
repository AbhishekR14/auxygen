package com.auxygen.dj.spotify

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException

/**
 * Catches Spotify's sign-in redirect on http://127.0.0.1:<port>/callback.
 * Spotify only accepts HTTPS or loopback-IP redirect URIs (no localhost) since Nov 2025, and with
 * PKCE the loopback port may differ from the registered one, so a busy [preferredPort] is fine.
 */
class LoopbackReceiver(preferredPort: Int = DEFAULT_PORT) : Closeable {
    private val server: ServerSocket = runCatching { open(preferredPort) }.getOrElse { open(0) }
    val port: Int get() = server.localPort
    val redirectUri: String get() = "http://127.0.0.1:$port$PATH"

    data class Result(val code: String?, val state: String?, val error: String?)

    /** Blocks until the browser hits /callback or [timeoutMs] passes (then returns null). */
    fun await(timeoutMs: Int = 5 * 60_000): Result? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!server.isClosed) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left <= 0) return null
            server.soTimeout = left
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { return null } catch (_: Exception) { return null }
            socket.use { s ->
                s.soTimeout = 5000
                val reader = s.getInputStream().bufferedReader()
                val requestLine = reader.readLine() ?: return@use
                while (true) { val l = reader.readLine(); if (l.isNullOrEmpty()) break }  // skip headers
                val target = requestLine.split(' ').getOrNull(1) ?: ""
                val out = s.getOutputStream()
                if (!target.startsWith(PATH)) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return@use
                }
                val q = queryParams(target)
                val ok = q["code"] != null
                val html = page(ok, q["error"])
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\n" +
                    "Connection: close\r\n\r\n$html").toByteArray())
                out.flush()
                return Result(q["code"], q["state"], q["error"])
            }
        }
        return null
    }

    override fun close() = server.close()

    private fun open(port: Int) = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1")).apply { reuseAddress = true }

    private fun page(ok: Boolean, error: String?): String {
        val back = "intent://#Intent;package=com.auxygen.dj;action=android.intent.action.MAIN;" +
            "category=android.intent.category.LAUNCHER;end"
        val text = if (ok) "Spotify is connected." else "Spotify sign-in did not finish (${error ?: "no code"})."
        return "<!DOCTYPE html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<title>Auxygen</title></head><body style='font-family:sans-serif;background:#121212;color:#eee;text-align:center;padding:40px'>" +
            "<h2>$text</h2><p><a href='$back' style='display:inline-block;padding:14px 24px;background:#1DB954;color:#000;" +
            "border-radius:24px;text-decoration:none;font-weight:bold'>Back to Auxygen</a></p></body></html>"
    }

    companion object {
        const val DEFAULT_PORT = 8898
        const val PATH = "/callback"
        const val REGISTERED_URI = "http://127.0.0.1:$DEFAULT_PORT$PATH"
    }
}
