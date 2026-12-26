package com.prismcam.app.engine

import android.content.Context
import android.os.SystemClock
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Authenticated, zero-dependency offline Web Control Server running on its own port (default 8080),
 * strictly OFF by default and completely isolated from the DroidCam video stream port (4747).
 *
 * Security controls:
 * - Constant-time PIN verification against the phone-owner's 6-digit (or custom) PIN.
 * - Cryptographically-secure 32-byte session tokens (HttpOnly; SameSite=Strict cookie + Bearer).
 * - All /api/state, /api/control, and future /api/* endpoints return 401 Unauthorized without a valid token.
 * - Per-IP brute-force protection: 5 failed attempts locks that IP for 60s (429 Too Many Requests).
 * - Supports instant session revocation and optional 127.0.0.1 (USB/ADB localhost-only) binding.
 */
class WebControlServer(
    private val context: Context,
    private val port: Int = 8080,
    private val localhostOnly: Boolean = false,
    private val getPin: () -> String,
    private val getThemeName: () -> String,
    private val getStateJson: () -> String,
    private val onControl: (action: String, value: String?) -> Pair<Boolean, String>,
    private val onSessionsChanged: (count: Int) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val secureRandom = SecureRandom()
    private val sessions = ConcurrentHashMap<String, Long>()
    private val failedAttempts = ConcurrentHashMap<String, MutableList<Long>>()
    private val blockedUntil = ConcurrentHashMap<String, Long>()

    private var acceptJob: Job? = null
    private var serverSocket: ServerSocket? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    fun activeSessionCount(): Int {
        pruneExpiredSessions()
        return sessions.size
    }

    fun revokeAllSessions() {
        sessions.clear()
        failedAttempts.clear()
        blockedUntil.clear()
        onSessionsChanged(0)
        WireDiagnostics.log("WEB", "All Web Control browser sessions revoked")
    }

    fun start() {
        if (acceptJob?.isActive == true) return
        val bindHost = if (localhostOnly) "127.0.0.1" else "0.0.0.0"
        acceptJob = scope.launch {
            try {
                val sock = ServerSocket()
                sock.reuseAddress = true
                sock.bind(InetSocketAddress(bindHost, port))
                serverSocket = sock
                isRunning = true
                WireDiagnostics.log("WEB", "Web Control Studio listening on $bindHost:$port (PIN auth active)")

                while (isActive && !sock.isClosed) {
                    val client = try { sock.accept() } catch (_: Exception) { break }
                    launch { handleClient(client) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "WebControlServer error on $bindHost:$port: ${e.message}")
                WireDiagnostics.log("WEB", "Bind error on $bindHost:$port -> ${e.message}")
            } finally {
                isRunning = false
                try { serverSocket?.close() } catch (_: Exception) {}
                serverSocket = null
            }
        }
    }

    private fun handleClient(socket: Socket) {
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 4_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val reqLine = reader.readLine() ?: return
            var contentLength = 0
            val headers = HashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                    if (key == "content-length") {
                        contentLength = value.toIntOrNull() ?: 0
                    }
                }
            }

            val parts = reqLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase() ?: "GET"
            val fullTarget = parts.getOrNull(1) ?: "/"
            val path = fullTarget.substringBefore("?")
            val query = if (fullTarget.contains("?")) fullTarget.substringAfter("?") else ""
            val out = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)
            val token = extractToken(headers)
            val bodyText = if (method == "POST" && contentLength in 1..4096) {
                readBody(reader, contentLength)
            } else ""

            when {
                path == "/api/auth/status" && method == "GET" -> {
                    val authed = isTokenValid(token)
                    val resp = JSONObject().apply {
                        put("authenticated", authed)
                        put("theme", getThemeName())
                        put("localhostOnly", localhostOnly)
                    }.toString()
                    writeBytes(out, "200 OK", "application/json; charset=utf-8", resp.toByteArray(StandardCharsets.UTF_8))
                }
                path == "/api/auth/login" && method == "POST" -> {
                    handleLogin(out, remoteIp, bodyText)
                }
                path == "/api/auth/logout" && method == "POST" -> {
                    if (token != null) {
                        sessions.remove(token)
                        onSessionsChanged(activeSessionCount())
                    }
                    val resp = """{"ok":true}"""
                    writeBytes(
                        out,
                        "200 OK",
                        "application/json; charset=utf-8",
                        resp.toByteArray(StandardCharsets.UTF_8),
                        extraHeaders = listOf("Set-Cookie: $COOKIE_NAME=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0")
                    )
                }
                path.startsWith("/api/") -> {
                    if (!isTokenValid(token)) {
                        val resp = """{"ok":false,"error":"Unauthorized"}"""
                        writeBytes(out, "401 Unauthorized", "application/json; charset=utf-8", resp.toByteArray(StandardCharsets.UTF_8))
                        return
                    }
                    when (path) {
                        "/api/state" -> {
                            writeBytes(out, "200 OK", "application/json; charset=utf-8", getStateJson().toByteArray(StandardCharsets.UTF_8))
                        }
                        "/api/control" -> {
                            val (action, value) = if (method == "POST" && bodyText.isNotEmpty()) {
                                try {
                                    val j = JSONObject(bodyText)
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
                        else -> {
                            writeBytes(out, "404 Not Found", "application/json; charset=utf-8", """{"ok":false,"error":"Not Found"}""".toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                }
                else -> serveAsset(out, path)
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun handleLogin(out: BufferedOutputStream, remoteIp: String, bodyText: String) {
        val now = SystemClock.elapsedRealtime()
        val blockedAt = blockedUntil[remoteIp]
        if (blockedAt != null) {
            if (now < blockedAt) {
                val secs = ((blockedAt - now) / 1000L).coerceAtLeast(1L)
                val resp = JSONObject().apply {
                    put("ok", false)
                    put("error", "Too many failed attempts. Try again in ${secs}s.")
                    put("retryAfter", secs)
                }.toString()
                writeBytes(
                    out,
                    "429 Too Many Requests",
                    "application/json; charset=utf-8",
                    resp.toByteArray(StandardCharsets.UTF_8),
                    extraHeaders = listOf("Retry-After: $secs")
                )
                return
            } else {
                blockedUntil.remove(remoteIp)
                failedAttempts.remove(remoteIp)
            }
        }

        val suppliedPin = try {
            JSONObject(bodyText).optString("pin", "").trim()
        } catch (_: Exception) {
            ""
        }
        val expectedPin = getPin().trim()
        val match = expectedPin.isNotEmpty() && MessageDigest.isEqual(
            expectedPin.toByteArray(StandardCharsets.UTF_8),
            suppliedPin.toByteArray(StandardCharsets.UTF_8)
        )

        if (!match) {
            val attempts = failedAttempts.computeIfAbsent(remoteIp) { mutableListOf() }
            val count = synchronized(attempts) {
                attempts.removeAll { now - it > LOCKOUT_MS }
                attempts.add(now)
                attempts.size
            }
            if (count >= MAX_FAILED_ATTEMPTS) {
                blockedUntil[remoteIp] = now + LOCKOUT_MS
                WireDiagnostics.log("WEB", "Blocked $remoteIp for 60s after $count failed PIN attempts")
                val resp = JSONObject().apply {
                    put("ok", false)
                    put("error", "Too many failed attempts. Blocked for 60s.")
                    put("retryAfter", 60)
                }.toString()
                writeBytes(
                    out,
                    "429 Too Many Requests",
                    "application/json; charset=utf-8",
                    resp.toByteArray(StandardCharsets.UTF_8),
                    extraHeaders = listOf("Retry-After: 60")
                )
            } else {
                val left = (MAX_FAILED_ATTEMPTS - count).coerceAtLeast(0)
                WireDiagnostics.log("WEB", "Failed PIN from $remoteIp ($left attempts left)")
                val resp = JSONObject().apply {
                    put("ok", false)
                    put("error", "Incorrect PIN ($left attempts left)")
                }.toString()
                writeBytes(out, "401 Unauthorized", "application/json; charset=utf-8", resp.toByteArray(StandardCharsets.UTF_8))
            }
            return
        }

        failedAttempts.remove(remoteIp)
        blockedUntil.remove(remoteIp)
        val tokenBytes = ByteArray(32)
        secureRandom.nextBytes(tokenBytes)
        val token = tokenBytes.joinToString("") { "%02x".format(it) }
        sessions[token] = System.currentTimeMillis()
        onSessionsChanged(activeSessionCount())
        WireDiagnostics.log("WEB", "Authenticated browser session from $remoteIp (active=${sessions.size})")

        val resp = JSONObject().apply {
            put("ok", true)
            put("token", token)
        }.toString()
        writeBytes(
            out,
            "200 OK",
            "application/json; charset=utf-8",
            resp.toByteArray(StandardCharsets.UTF_8),
            extraHeaders = listOf("Set-Cookie: $COOKIE_NAME=$token; Path=/; HttpOnly; SameSite=Strict")
        )
    }

    private fun extractToken(headers: Map<String, String>): String? {
        val auth = headers["authorization"]
        if (!auth.isNullOrBlank() && auth.startsWith("Bearer ", ignoreCase = true)) {
            val bearer = auth.substring(7).trim()
            if (bearer.isNotEmpty()) return bearer
        }
        val cookieHeader = headers["cookie"] ?: return null
        return cookieHeader.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE_NAME=") }
            ?.substringAfter("=")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun isTokenValid(token: String?): Boolean {
        if (token.isNullOrEmpty()) return false
        pruneExpiredSessions()
        val created = sessions[token] ?: return false
        val ok = (System.currentTimeMillis() - created) <= SESSION_TTL_MS
        if (!ok) {
            sessions.remove(token)
            onSessionsChanged(sessions.size)
        }
        return ok
    }

    private fun pruneExpiredSessions() {
        val now = System.currentTimeMillis()
        var removed = false
        val it = sessions.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value > SESSION_TTL_MS) {
                it.remove()
                removed = true
            }
        }
        if (removed) onSessionsChanged(sessions.size)
    }

    private fun readBody(reader: BufferedReader, contentLength: Int): String {
        val buf = CharArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val r = reader.read(buf, read, contentLength - read)
            if (r <= 0) break
            read += r
        }
        return String(buf, 0, read)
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
        cacheControl: String = "no-store",
        extraHeaders: List<String> = emptyList()
    ) {
        val hdr = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Cache-Control: $cacheControl\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            for (h in extraHeaders) {
                append("$h\r\n")
            }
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
        sessions.clear()
        failedAttempts.clear()
        blockedUntil.clear()
        onSessionsChanged(0)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "WebControlServer"
        private const val COOKIE_NAME = "prismcam_session"
        private const val MAX_FAILED_ATTEMPTS = 5
        private const val LOCKOUT_MS = 60_000L
        private const val SESSION_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
