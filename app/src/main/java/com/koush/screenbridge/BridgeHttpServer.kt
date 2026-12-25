package com.koush.screenbridge

import android.content.Context
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.Executors

class BridgeHttpServer(
    private val context: Context,
    private val port: Int = 8765,
    private val serviceProvider: () -> ScreenBridgeAccessibilityService?
) {
    private data class HttpResponse(
        val status: Int,
        val contentType: String,
        val body: ByteArray
    ) {
        companion object {
            fun json(status: Int, text: String) =
                HttpResponse(status, "application/json; charset=utf-8", text.toByteArray(Charsets.UTF_8))

            fun jpeg(bytes: ByteArray) =
                HttpResponse(200, "image/jpeg", bytes)
        }
    }

    private val pairing = PairingManager.getInstance(context)
    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val executor = Executors.newFixedThreadPool(16)
    @Volatile
    private var running = false
    @Volatile
    private var boundHost = "127.0.0.1"

    @Synchronized
    fun start() {
        if (!pairing.bridgeEnabled) {
            stop()
            return
        }
        val desiredHost = if (pairing.wifiEnabled) "0.0.0.0" else "127.0.0.1"
        if (running && boundHost == desiredHost && serverSocket?.isClosed == false) return
        if (running || serverSocket != null) stop()
        boundHost = desiredHost
        running = true
        val t = Thread {
            var localSocket: ServerSocket? = null
            try {
                localSocket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(desiredHost, port), 50)
                }
                synchronized(this@BridgeHttpServer) {
                    if (!running || boundHost != desiredHost || acceptThread !== Thread.currentThread()) {
                        try { localSocket.close() } catch (_: Exception) {}
                        return@Thread
                    }
                    serverSocket = localSocket
                }
                while (running && !localSocket.isClosed) {
                    val client = localSocket.accept()
                    executor.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                // Only clear running if this thread still owns the active socket.
                synchronized(this@BridgeHttpServer) {
                    if (serverSocket === localSocket) {
                        running = false
                        serverSocket = null
                    }
                }
            } finally {
                try { localSocket?.close() } catch (_: Exception) {}
            }
        }
        t.isDaemon = true
        t.name = "ScreenBridge-Accept-$desiredHost"
        acceptThread = t
        t.start()
    }

    @Synchronized
    fun restart() {
        stop()
        if (pairing.bridgeEnabled) start()
    }

    fun stop() {
        val oldThread: Thread?
        val oldSocket: ServerSocket?
        synchronized(this) {
            running = false
            oldSocket = serverSocket
            serverSocket = null
            oldThread = acceptThread
            acceptThread = null
        }
        try {
            oldSocket?.close()
        } catch (_: Exception) {
        }
        if (oldThread != null && oldThread !== Thread.currentThread()) {
            try {
                oldThread.join(400)
            } catch (_: InterruptedException) {
            }
        }
    }

    fun shutdown() {
        stop()
        executor.shutdownNow()
    }

    fun isRunning(): Boolean = running

    private fun readHeaderLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var b: Int
        while (true) {
            b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 16384) break
        }
        return baos.toString("UTF-8")
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { s ->
                try { s.soTimeout = 10_000 } catch (_: Exception) {}
                val clientIp = s.inetAddress?.hostAddress ?: "unknown"
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readHeaderLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val uri = Uri.parse("http://localhost${parts[1]}")
                val path = uri.path ?: "/"

                val headers = HashMap<String, String>()
                var contentLength = 0
                while (true) {
                    val line = readHeaderLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim().lowercase()
                        val v = line.substring(colon + 1).trim()
                        headers[k] = v
                        if (k == "content-length") {
                            contentLength = v.toIntOrNull()?.coerceAtLeast(0) ?: 0
                        }
                    }
                }

                if (contentLength > MAX_BODY_BYTES) {
                    val err = """{"error":"Payload too large (max $MAX_BODY_BYTES bytes)"}""".toByteArray(Charsets.UTF_8)
                    val out = s.getOutputStream()
                    out.write(
                        ("HTTP/1.1 413 Payload Too Large\r\n" +
                            "Content-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${err.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
                    )
                    out.write(err)
                    out.flush()
                    return
                }

                val bodyRaw = if (contentLength > 0) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(buf, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    String(buf, 0, read, Charsets.UTF_8)
                } else {
                    ""
                }

                val authHeader = headers["authorization"]
                val bearerToken = if (authHeader != null && authHeader.startsWith("Bearer ", ignoreCase = true)) {
                    authHeader.substring(7).trim()
                } else {
                    null
                }

                val service = serviceProvider()
                val response = when {
                    path == "/status" && method == "GET" -> {
                        val caps = JSONArray().apply {
                            put("tree")
                            put("tap")
                            put("swipe")
                            put("action")
                            put("type")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) put("screenshot")
                        }
                        val json = JSONObject().apply {
                            put("serviceConnected", service != null)
                            put("bridgeEnabled", pairing.bridgeEnabled)
                            put("connectedDevice", pairing.getConnectedDeviceName() ?: JSONObject.NULL)
                            put("deviceId", pairing.deviceId)
                            put("model", pairing.deviceModel)
                            put("version", BuildConfig.VERSION_NAME)
                            put("port", port)
                            put("bindHost", boundHost)
                            put("wifiEnabled", pairing.wifiEnabled)
                            put("wifiIp", getLocalIpAddress())
                            put("authRequired", true)
                            put("exclusiveLock", true)
                            put("screenshotSupported", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                            put("capabilities", caps)
                        }
                        HttpResponse.json(200, json.toString(2))
                    }

                    path == "/pair" && (method == "POST" || method == "GET") -> {
                        val jsonBody = try {
                            if (bodyRaw.isNotBlank()) JSONObject(bodyRaw) else null
                        } catch (_: Exception) {
                            null
                        }
                        val clientName = jsonBody?.optString("clientName")?.takeIf { it.isNotBlank() }
                            ?: uri.getQueryParameter("clientName")
                            ?: "Remote Controller"

                        when (val result = pairing.createRequest(clientName, clientIp)) {
                            is PairingManager.CreateResult.Locked -> {
                                HttpResponse.json(
                                    423,
                                    JSONObject().apply {
                                        put("error", "Busy: already connected to ${result.connectedName}")
                                        put("connectedDevice", result.connectedName)
                                    }.toString()
                                )
                            }
                            is PairingManager.CreateResult.RateLimited -> {
                                HttpResponse.json(429, JSONObject().put("error", result.reason).toString())
                            }
                            is PairingManager.CreateResult.Created -> {
                                NotificationHelper.showPairingRequestNotification(context, result.request)
                                val json = JSONObject().apply {
                                    put("requestId", result.request.requestId)
                                    put("status", "pending")
                                    put("deviceId", pairing.deviceId)
                                    put("model", pairing.deviceModel)
                                    put("expiresInSec", 60)
                                    put("pollUrl", "/pair/status?requestId=${result.request.requestId}")
                                }
                                HttpResponse.json(202, json.toString(2))
                            }
                        }
                    }

                    path == "/pair/status" && method == "GET" -> {
                        val requestId = uri.getQueryParameter("requestId")
                        if (requestId.isNullOrBlank()) {
                            HttpResponse.json(400, """{"error":"Missing requestId"}""")
                        } else {
                            val polled = pairing.pollRequest(requestId)
                            if (polled == null) {
                                HttpResponse.json(404, """{"error":"Request not found or expired"}""")
                            } else {
                                val code = when (polled.optString("status")) {
                                    "approved" -> 200
                                    "pending" -> 202
                                    "denied" -> 403
                                    "expired" -> 408
                                    else -> 200
                                }
                                HttpResponse.json(code, polled.toString(2))
                            }
                        }
                    }

                    // All control/read routes require a valid approved Bearer token & exclusive lock
                    path == "/tree" || path == "/tap" || path == "/swipe" || path == "/action" ||
                        path == "/type" || path == "/screenshot" -> {
                        when (val auth = pairing.authenticateAndLock(bearerToken)) {
                            is PairingManager.AuthResult.Unauthorized -> {
                                HttpResponse.json(
                                    401,
                                    """{"error":"Unauthorized. Call POST /pair and approve on the phone first.","pairEndpoint":"/pair"}"""
                                )
                            }
                            is PairingManager.AuthResult.Locked -> {
                                HttpResponse.json(
                                    423,
                                    JSONObject().apply {
                                        put("error", "Busy: already connected to ${auth.connectedName}. Disconnect it on the phone first.")
                                        put("connectedDevice", auth.connectedName)
                                    }.toString()
                                )
                            }
                            is PairingManager.AuthResult.Ok -> if (service == null) {
                                HttpResponse.json(503, """{"error":"AccessibilityService not enabled"}""")
                            } else {
                                when {
                                    path == "/tree" && method == "GET" -> {
                                        HttpResponse.json(200, service.dumpUiTreeJson())
                                    }
                                    path == "/tap" -> {
                                        val x = uri.getQueryParameter("x")?.toFloatOrNull()
                                        val y = uri.getQueryParameter("y")?.toFloatOrNull()
                                        if (x == null || y == null) {
                                            HttpResponse.json(400, """{"error":"Missing x or y"}""")
                                        } else {
                                            val ok = service.performTap(x, y)
                                            HttpResponse.json(200, """{"ok":$ok,"x":$x,"y":$y}""")
                                        }
                                    }
                                    path == "/swipe" -> {
                                        val x1 = uri.getQueryParameter("x1")?.toFloatOrNull()
                                        val y1 = uri.getQueryParameter("y1")?.toFloatOrNull()
                                        val x2 = uri.getQueryParameter("x2")?.toFloatOrNull()
                                        val y2 = uri.getQueryParameter("y2")?.toFloatOrNull()
                                        val duration = uri.getQueryParameter("duration")?.toLongOrNull() ?: 300L
                                        if (x1 == null || y1 == null || x2 == null || y2 == null) {
                                            HttpResponse.json(400, """{"error":"Missing x1,y1,x2,y2"}""")
                                        } else {
                                            val ok = service.performSwipe(x1, y1, x2, y2, duration)
                                            HttpResponse.json(200, """{"ok":$ok}""")
                                        }
                                    }
                                    path == "/action" -> {
                                        val name = uri.getQueryParameter("name")?.lowercase() ?: ""
                                        val ok = service.performGlobal(name)
                                        if (ok) {
                                            HttpResponse.json(200, """{"ok":true,"action":"$name"}""")
                                        } else {
                                            HttpResponse.json(400, """{"error":"Unknown action. Use back, home, or recents."}""")
                                        }
                                    }
                                    path == "/type" && (method == "POST" || method == "GET") -> {
                                        val jsonBody = try {
                                            if (bodyRaw.isNotBlank()) JSONObject(bodyRaw) else null
                                        } catch (_: Exception) {
                                            null
                                        }
                                        val text = if (jsonBody != null && jsonBody.has("text")) {
                                            jsonBody.optString("text", "")
                                        } else {
                                            uri.getQueryParameter("text") ?: ""
                                        }
                                        val paste = if (jsonBody != null && jsonBody.has("paste")) {
                                            jsonBody.optBoolean("paste", false)
                                        } else {
                                            uri.getQueryParameter("paste")?.equals("true", ignoreCase = true) == true
                                        }
                                        val submit = if (jsonBody != null && jsonBody.has("submit")) {
                                            jsonBody.optBoolean("submit", false)
                                        } else {
                                            uri.getQueryParameter("submit")?.equals("true", ignoreCase = true) == true
                                        }

                                        if (text.isEmpty()) {
                                            HttpResponse.json(400, """{"error":"Missing text parameter"}""")
                                        } else {
                                            val res = service.performTypeText(text, forcePaste = paste, submit = submit)
                                            HttpResponse.json(if (res.optBoolean("ok")) 200 else 422, res.toString())
                                        }
                                    }
                                    path == "/screenshot" && method == "GET" -> {
                                        val quality = uri.getQueryParameter("quality")?.toIntOrNull() ?: 75
                                        val maxWidth = uri.getQueryParameter("maxWidth")?.toIntOrNull() ?: 1080
                                        val format = uri.getQueryParameter("format")?.lowercase() ?: "jpeg"
                                        if (format !in setOf("jpeg", "jpg", "base64", "json")) {
                                            HttpResponse.json(400, """{"error":"Unsupported format. Use jpeg or base64."}""")
                                        } else when (val shot = service.captureScreenshot(quality = quality, maxWidth = maxWidth)) {
                                            is ScreenBridgeAccessibilityService.CaptureResult.Error -> {
                                                HttpResponse.json(
                                                    shot.httpStatus,
                                                    JSONObject().put("error", shot.message).toString()
                                                )
                                            }
                                            is ScreenBridgeAccessibilityService.CaptureResult.Ok -> {
                                                if (format == "base64" || format == "json") {
                                                    val b64 = Base64.getEncoder().encodeToString(shot.jpegBytes)
                                                    val json = JSONObject().apply {
                                                        put("ok", true)
                                                        put("format", "jpeg")
                                                        put("width", shot.width)
                                                        put("height", shot.height)
                                                        put("sizeBytes", shot.jpegBytes.size)
                                                        put("dataBase64", b64)
                                                    }
                                                    HttpResponse.json(200, json.toString())
                                                } else {
                                                    HttpResponse.jpeg(shot.jpegBytes)
                                                }
                                            }
                                        }
                                    }
                                    else -> HttpResponse.json(405, """{"error":"Method not allowed"}""")
                                }
                            }
                        }
                    }

                    else -> {
                        HttpResponse.json(
                            404,
                            """{"error":"Not found","endpoints":["/status","/pair","/pair/status?requestId=","/tree","/tap?x=&y=","/swipe?x1=&y1=&x2=&y2=&duration=300","/action?name=back|home|recents","/type?text=&paste=false&submit=false","/screenshot?quality=75&maxWidth=1080&format=jpeg|base64"]}"""
                        )
                    }
                }

                val statusText = when (response.status) {
                    200 -> "OK"
                    202 -> "Accepted"
                    400 -> "Bad Request"
                    401 -> "Unauthorized"
                    403 -> "Forbidden"
                    404 -> "Not Found"
                    405 -> "Method Not Allowed"
                    408 -> "Request Timeout"
                    413 -> "Payload Too Large"
                    422 -> "Unprocessable Entity"
                    423 -> "Locked"
                    429 -> "Too Many Requests"
                    500 -> "Internal Server Error"
                    501 -> "Not Implemented"
                    503 -> "Service Unavailable"
                    504 -> "Gateway Timeout"
                    else -> "Error"
                }

                val out = s.getOutputStream()
                val header = buildString {
                    append("HTTP/1.1 ${response.status} $statusText\r\n")
                    append("Content-Type: ${response.contentType}\r\n")
                    append("Content-Length: ${response.body.size}\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.UTF_8)
                out.write(header)
                out.write(response.body)
                out.flush()
            }
        } catch (_: Exception) {
            // Prevent one malformed or aborted client connection from disrupting the server.
        }
    }

    companion object {
        private const val MAX_BODY_BYTES = 65536

        fun getLocalIpAddress(): String {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "unknown"
                var fallbackIp: String? = null
                while (interfaces.hasMoreElements()) {
                    val intf = interfaces.nextElement()
                    if (!intf.isUp || intf.isLoopback || intf.isVirtual) continue
                    val name = intf.name?.lowercase() ?: ""
                    val addrs = intf.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                        val host = addr.hostAddress ?: continue
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")) {
                            return host
                        }
                        if (fallbackIp == null && addr.isSiteLocalAddress) {
                            fallbackIp = host
                        } else if (fallbackIp == null) {
                            fallbackIp = host
                        }
                    }
                }
                return fallbackIp ?: "unknown"
            } catch (_: Exception) {
            }
            return "unknown"
        }
    }
}
