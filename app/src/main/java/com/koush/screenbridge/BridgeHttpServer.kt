package com.koush.screenbridge

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

class BridgeHttpServer(
    private val context: Context,
    private val port: Int = 8765,
    private val serviceProvider: () -> ScreenBridgeAccessibilityService?
) {
    private val pairing = PairingManager.getInstance(context)
    private var serverSocket: ServerSocket? = null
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
        if (running && boundHost == desiredHost) return
        if (running) stop()
        boundHost = desiredHost
        running = true
        executor.execute {
            try {
                serverSocket = ServerSocket(port, 50, InetAddress.getByName(desiredHost))
                while (running) {
                    val client = serverSocket?.accept() ?: break
                    executor.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                running = false
            }
        }
    }

    @Synchronized
    fun restart() {
        stop()
        if (pairing.bridgeEnabled) start()
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    fun shutdown() {
        stop()
        executor.shutdownNow()
    }

    fun isRunning(): Boolean = running

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try { s.soTimeout = 10_000 } catch (_: Exception) {}
            val clientIp = s.inetAddress?.hostAddress ?: "unknown"
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val uri = Uri.parse("http://localhost${parts[1]}")
            val path = uri.path ?: "/"

            val headers = HashMap<String, String>()
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase()
                    val v = line.substring(colon + 1).trim()
                    headers[k] = v
                    if (k == "content-length") {
                        contentLength = v.toIntOrNull()?.coerceIn(0, 8192) ?: 0
                    }
                }
            }

            val bodyRaw = if (contentLength > 0) {
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(buf, 0, read)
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
            val (status, responseBody) = when {
                path == "/status" && method == "GET" -> {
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
                    }
                    200 to json.toString(2)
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
                            423 to JSONObject().apply {
                                put("error", "Busy: already connected to ${result.connectedName}")
                                put("connectedDevice", result.connectedName)
                            }.toString()
                        }
                        is PairingManager.CreateResult.RateLimited -> {
                            429 to JSONObject().put("error", result.reason).toString()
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
                            202 to json.toString(2)
                        }
                    }
                }

                path == "/pair/status" && method == "GET" -> {
                    val requestId = uri.getQueryParameter("requestId")
                    if (requestId.isNullOrBlank()) {
                        400 to """{"error":"Missing requestId"}"""
                    } else {
                        val polled = pairing.pollRequest(requestId)
                        if (polled == null) {
                            404 to """{"error":"Request not found or expired"}"""
                        } else {
                            val code = when (polled.optString("status")) {
                                "approved" -> 200
                                "pending" -> 202
                                "denied" -> 403
                                "expired" -> 408
                                else -> 200
                            }
                            code to polled.toString(2)
                        }
                    }
                }

                // All control/read routes require a valid approved Bearer token & exclusive lock
                path == "/tree" || path == "/tap" || path == "/swipe" || path == "/action" -> {
                    when (val auth = pairing.authenticateAndLock(bearerToken)) {
                        is PairingManager.AuthResult.Unauthorized -> {
                            401 to """{"error":"Unauthorized. Call POST /pair and approve on the phone first.","pairEndpoint":"/pair"}"""
                        }
                        is PairingManager.AuthResult.Locked -> {
                            423 to JSONObject().apply {
                                put("error", "Busy: already connected to ${auth.connectedName}. Disconnect it on the phone first.")
                                put("connectedDevice", auth.connectedName)
                            }.toString()
                        }
                        is PairingManager.AuthResult.Ok -> if (service == null) {
                            503 to """{"error":"AccessibilityService not enabled"}"""
                        } else {
                        when {
                            path == "/tree" && method == "GET" -> {
                                200 to service.dumpUiTreeJson()
                            }
                            path == "/tap" -> {
                                val x = uri.getQueryParameter("x")?.toFloatOrNull()
                                val y = uri.getQueryParameter("y")?.toFloatOrNull()
                                if (x == null || y == null) {
                                    400 to """{"error":"Missing x or y"}"""
                                } else {
                                    val ok = service.performTap(x, y)
                                    200 to """{"ok":$ok,"x":$x,"y":$y}"""
                                }
                            }
                            path == "/swipe" -> {
                                val x1 = uri.getQueryParameter("x1")?.toFloatOrNull()
                                val y1 = uri.getQueryParameter("y1")?.toFloatOrNull()
                                val x2 = uri.getQueryParameter("x2")?.toFloatOrNull()
                                val y2 = uri.getQueryParameter("y2")?.toFloatOrNull()
                                val duration = uri.getQueryParameter("duration")?.toLongOrNull() ?: 300L
                                if (x1 == null || y1 == null || x2 == null || y2 == null) {
                                    400 to """{"error":"Missing x1,y1,x2,y2"}"""
                                } else {
                                    val ok = service.performSwipe(x1, y1, x2, y2, duration)
                                    200 to """{"ok":$ok}"""
                                }
                            }
                            path == "/action" -> {
                                val name = uri.getQueryParameter("name")?.lowercase() ?: ""
                                val ok = service.performGlobal(name)
                                if (ok) {
                                    200 to """{"ok":true,"action":"$name"}"""
                                } else {
                                    400 to """{"error":"Unknown action. Use back, home, or recents."}"""
                                }
                            }
                            else -> 405 to """{"error":"Method not allowed"}"""
                        }
                    }
                    }
                }

                else -> {
                    404 to """{"error":"Not found","endpoints":["/status","/pair","/pair/status?requestId=","/tree","/tap?x=&y=","/swipe?x1=&y1=&x2=&y2=&duration=300","/action?name=back|home|recents"]}"""
                }
            }

            val statusText = when (status) {
                200 -> "OK"
                202 -> "Accepted"
                400 -> "Bad Request"
                401 -> "Unauthorized"
                403 -> "Forbidden"
                404 -> "Not Found"
                405 -> "Method Not Allowed"
                408 -> "Request Timeout"
                423 -> "Locked"
                429 -> "Too Many Requests"
                else -> "Service Unavailable"
            }
            val bytes = responseBody.toByteArray(Charsets.UTF_8)
            val writer = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            writer.write("HTTP/1.1 $status $statusText\r\n")
            writer.write("Content-Type: application/json; charset=utf-8\r\n")
            writer.write("Content-Length: ${bytes.size}\r\n")
            writer.write("Connection: close\r\n\r\n")
            writer.write(responseBody)
            writer.flush()
        }
    }

    companion object {
        fun getLocalIpAddress(): String {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val intf = interfaces.nextElement()
                    val addrs = intf.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (!addr.isLoopbackAddress && addr is java.net.Inet4Address) {
                            return addr.hostAddress ?: "unknown"
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return "unknown"
        }
    }
}
