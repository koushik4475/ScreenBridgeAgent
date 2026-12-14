package com.koush.screenbridge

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
    private val port: Int = 8765,
    private val serviceProvider: () -> ScreenBridgeAccessibilityService?
) {
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        executor.execute {
            try {
                serverSocket = ServerSocket(port, 50, InetAddress.getByName("0.0.0.0"))
                while (running) {
                    val client = serverSocket?.accept() ?: break
                    executor.execute { handleClient(client) }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val uri = Uri.parse("http://localhost${parts[1]}")
            val path = uri.path ?: "/"

            val service = serviceProvider()
            val (status, body) = when {
                path == "/status" -> {
                    val json = JSONObject().apply {
                        put("serviceConnected", service != null)
                        put("port", port)
                        put("wifiIp", getLocalIpAddress())
                    }
                    200 to json.toString(2)
                }
                service == null -> {
                    503 to """{"error":"AccessibilityService not enabled"}"""
                }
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
                else -> {
                    404 to """{"error":"Not found","endpoints":["/status","/tree","/tap?x=&y=","/swipe?x1=&y1=&x2=&y2=&duration=300"]}"""
                }
            }

            val statusText = when (status) {
                200 -> "OK"
                400 -> "Bad Request"
                404 -> "Not Found"
                else -> "Service Unavailable"
            }
            val writer = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            writer.write("HTTP/1.1 $status $statusText\r\n")
            writer.write("Content-Type: application/json; charset=utf-8\r\n")
            writer.write("Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n")
            writer.write("Connection: close\r\n\r\n")
            writer.write(body)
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
