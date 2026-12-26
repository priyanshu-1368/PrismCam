package com.prismcam.app.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Lightweight, zero-dependency offline Web Control Server running on its own port (default 8080),
 * completely isolated from the DroidCam video stream port (4747) so browser traffic never stalls FPS.
 *
 * Serves the 1-to-1 PC-Client-styled Studio Dashboard from assets/web_control/ with JSON REST APIs:
 * - GET  /api/state    -> live telemetry & full controls state
 * - POST /api/control  -> {"action": "...", "value": ...}
 */
class WebControlServer(
    private val context: Context,
    private val port: Int = 8080,
    private val getStateJson: () -> String,
    private val onControl: (action: String, value: String?) -> Pair<Boolean, String>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var acceptJob: Job? = null
    private var serverSocket: ServerSocket? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start() {
        if (acceptJob?.isActive == true) return
        acceptJob = scope.launch {
            try {
                val sock = ServerSocket()
                sock.reuseAddress = true
                sock.bind(InetSocketAddress("0.0.0.0", port))
                serverSocket = sock
                isRunning = true
                Log.i(TAG, "Web Control Studio server listening on 0.0.0.0:$port")

                while (isActive && !sock.isClosed) {
                    val client = try { sock.accept() } catch (_: Exception) { break }
                    launch { handleClient(client) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "WebControlServer error on port $port: ${e.message}")
            } finally {
                isRunning = false
                try { serverSocket?.close() } catch (_: Exception) {}
                serverSocket = null
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 4_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val reqLine = reader.readLine() ?: return
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            val parts = reqLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase() ?: "GET"
            val fullTarget = parts.getOrNull(1) ?: "/"
            val path = fullTarget.substringBefore("?")
            val query = if (fullTarget.contains("?")) fullTarget.substringAfter("?") else ""
            val out = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)

            if (method == "OPTIONS") {
                out.write(
                    ("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\n" +
                        "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
                        "Access-Control-Allow-Headers: Content-Type\r\nConnection: close\r\n\r\n")
                        .toByteArray(StandardCharsets.US_ASCII)
                )
                out.flush()
                return
            }

            when {
                path == "/api/state" -> {
                    writeBytes(out, "200 OK", "application/json; charset=utf-8", getStateJson().toByteArray(StandardCharsets.UTF_8))
                }
                path == "/api/control" -> {
                    val (action, value) = if (method == "POST" && contentLength in 1..4096) {
                        val buf = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val r = reader.read(buf, read, contentLength - read)
                            if (r <= 0) break
                            read += r
                        }
                        val body = String(buf, 0, read)
                        try {
                            val j = JSONObject(body)
                            j.optString("action", "") to (if (j.isNull("value")) null else j.optString("value", ""))
                        } catch (_: Exception) {
                            "" to null
                        }
                    } else {
                        val params = parseQuery(query)
                        params["action"].orEmpty() to params["value"]
                    }
                    val (ok, msg) = onControl(action.lowercase(), value)
                    val resp = JSONObject().apply {
                        put("ok", ok)
                        put("action", action)
                        put("message", msg)
                    }.toString()
                    writeBytes(
                        out,
                        if (ok) "200 OK" else "400 Bad Request",
                        "application/json; charset=utf-8",
                        resp.toByteArray(StandardCharsets.UTF_8)
                    )
                }
                else -> serveAsset(out, path)
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun serveAsset(out: BufferedOutputStream, rawPath: String) {
        val clean = if (rawPath == "/" || rawPath.isEmpty()) "index.html" else rawPath.trimStart('/')
        if (clean.contains("..") || clean.contains("\\")) {
            writeBytes(out, "403 Forbidden", "text/plain", "Forbidden".toByteArray())
            return
        }
        val assetPath = "web_control/$clean"
        val bytes = try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (_: Exception) {
            writeBytes(out, "404 Not Found", "text/plain", "Not Found".toByteArray())
            return
        }
        val contentType = when {
            clean.endsWith(".html") -> "text/html; charset=utf-8"
            clean.endsWith(".css") -> "text/css; charset=utf-8"
            clean.endsWith(".js") -> "application/javascript; charset=utf-8"
            clean.endsWith(".json") -> "application/json; charset=utf-8"
            clean.endsWith(".svg") -> "image/svg+xml"
            clean.endsWith(".png") -> "image/png"
            clean.endsWith(".ico") -> "image/x-icon"
            else -> "application/octet-stream"
        }
        val cache = if (clean.startsWith("icons/") || clean.endsWith(".png")) "public, max-age=86400" else "no-store"
        writeBytes(out, "200 OK", contentType, bytes, cacheControl = cache)
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { p ->
            val i = p.indexOf('=')
            if (i <= 0) null
            else URLDecoder.decode(p.substring(0, i), "UTF-8") to URLDecoder.decode(p.substring(i + 1), "UTF-8")
        }.toMap()
    }

    private fun writeBytes(
        out: BufferedOutputStream,
        status: String,
        contentType: String,
        body: ByteArray,
        cacheControl: String = "no-store"
    ) {
        val hdr = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Cache-Control: $cacheControl\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        out.write(hdr)
        out.write(body)
        out.flush()
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        isRunning = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "WebControlServer"
    }
}
