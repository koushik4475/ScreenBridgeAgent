package com.koush.screenbridge

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        val title = TextView(this).apply {
            text = "ScreenBridge Agent"
            textSize = 24f
        }

        statusText = TextView(this).apply {
            textSize = 15f
            setPadding(0, 24, 0, 32)
        }

        val btnAccessibility = Button(this).apply {
            text = "Open Accessibility Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(btnAccessibility)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        val running = ScreenBridgeAccessibilityService.instance != null
        val ip = BridgeHttpServer.getLocalIpAddress()
        statusText.text = buildString {
            appendLine("Accessibility Service: ${if (running) "CONNECTED" else "DISABLED"}")
            appendLine("Wi-Fi Endpoint: http://$ip:8765")
            appendLine("USB Endpoint: adb forward tcp:8765 tcp:8765 -> http://localhost:8765")
            appendLine("Routes: /status, /tree, /tap?x=&y=, /swipe?x1=&y1=&x2=&y2=")
        }
    }
}
