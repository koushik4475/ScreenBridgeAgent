package com.koush.screenbridge

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var pairing: PairingManager
    private lateinit var statusContainer: LinearLayout
    private lateinit var pendingContainer: LinearLayout
    private lateinit var clientsContainer: LinearLayout
    private lateinit var updateContainer: LinearLayout
    private var latestUpdate: UpdateInfo? = null

    private val pairingListener: () -> Unit = {
        runOnUiThread { renderState() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pairing = PairingManager.getInstance(this)
        NotificationHelper.ensureChannels(this)
        requestNotificationPermissionIfNeeded()

        val rootScroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 56, 40, 64)
        }
        rootScroll.addView(root)

        val header = TextView(this).apply {
            text = "ScreenBridge Agent"
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
        }
        val subtitle = TextView(this).apply {
            text = "v${BuildConfig.VERSION_NAME}  ·  ${pairing.deviceId}  ·  ${pairing.deviceModel}"
            textSize = 13f
            setPadding(0, 6, 0, 28)
        }
        root.addView(header)
        root.addView(subtitle)

        updateContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(updateContainer)

        statusContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(statusContainer)

        val pendingTitle = sectionTitle("Pending connection requests")
        root.addView(pendingTitle)
        pendingContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(pendingContainer)

        val clientsTitle = sectionTitle("Active & trusted connections")
        root.addView(clientsTitle)
        clientsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(clientsContainer)

        val btnCheckUpdate = Button(this).apply {
            text = "Check for updates"
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Checking GitHub Releases…", Toast.LENGTH_SHORT).show()
                UpdateChecker.checkInBackground(this@MainActivity, force = true) { info, err ->
                    runOnUiThread {
                        if (info != null) {
                            latestUpdate = info
                            renderUpdateCard()
                        } else if (err != null) {
                            Toast.makeText(this@MainActivity, "Check failed: $err", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@MainActivity, "You're on the latest version (v${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        val spacer = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 28 }
        root.addView(btnCheckUpdate, spacer)

        setContentView(rootScroll)

        pairing.addListener(pairingListener)
        UpdateChecker.checkInBackground(this, force = false) { info, _ ->
            if (info != null) {
                runOnUiThread {
                    latestUpdate = info
                    renderUpdateCard()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        renderState()
    }

    override fun onDestroy() {
        pairing.removeListener(pairingListener)
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    private fun sectionTitle(title: String): TextView = TextView(this).apply {
        text = title
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, 32, 0, 12)
    }

    private fun makeCard(content: LinearLayout): MaterialCardView {
        return MaterialCardView(this).apply {
            radius = 28f
            strokeWidth = 2
            cardElevation = 0f
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 20 }
            layoutParams = params
            content.setPadding(32, 28, 32, 28)
            addView(content)
        }
    }

    private fun renderUpdateCard() {
        updateContainer.removeAllViews()
        val info = latestUpdate ?: return
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(TextView(this).apply {
            text = "Update available: ${info.latestTag}"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
        })
        content.addView(TextView(this).apply {
            text = "Tap below to download the latest APK and install over your current version."
            textSize = 13f
            setPadding(0, 8, 0, 16)
        })
        content.addView(Button(this).apply {
            text = "Download ${info.latestTag} APK"
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.apkUrl)))
            }
        })
        updateContainer.addView(makeCard(content))
    }

    private fun renderState() {
        renderUpdateCard()
        statusContainer.removeAllViews()

        val running = ScreenBridgeAccessibilityService.instance != null
        val bridgeOn = pairing.bridgeEnabled
        val connectedName = pairing.getConnectedDeviceName()
        val ip = BridgeHttpServer.getLocalIpAddress()
        val wifiOn = pairing.wifiEnabled
        val usbCmd = "adb -s <SERIAL> forward tcp:8765 tcp:8765"

        val statusBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusBody.addView(TextView(this).apply {
            text = "Bridge: ${if (!running) "SERVICE DISABLED" else if (bridgeOn) "ON (Listening)" else "OFF (Paused)"}"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
        })
        statusBody.addView(TextView(this).apply {
            text = if (connectedName != null) {
                "Connected to: $connectedName (other devices blocked)"
            } else if (bridgeOn && running) {
                "Connected to: Waiting for device (single-device lock)"
            } else {
                "Connected to: None"
            }
            textSize = 13f
            setPadding(0, 6, 0, 12)
        })

        // Master Turn ON / OFF button
        statusBody.addView(Button(this).apply {
            text = if (bridgeOn) "Turn OFF Bridge" else "Turn ON Bridge"
            setOnClickListener {
                val next = !bridgeOn
                pairing.bridgeEnabled = next
                ScreenBridgeAccessibilityService.instance?.setBridgeEnabled(next)
                Toast.makeText(
                    this@MainActivity,
                    if (next) "Bridge turned ON" else "Bridge turned OFF (all connections blocked)",
                    Toast.LENGTH_SHORT
                ).show()
                renderState()
            }
        })

        if (connectedName != null) {
            statusBody.addView(Button(this).apply {
                text = "Disconnect $connectedName"
                setOnClickListener {
                    pairing.disconnectActiveDevice()
                    Toast.makeText(this@MainActivity, "Disconnected $connectedName", Toast.LENGTH_SHORT).show()
                    renderState()
                }
            })
        }

        statusBody.addView(TextView(this).apply {
            text = if (wifiOn) {
                "Mode: USB + Wi-Fi (http://$ip:8765) · Use trusted Wi-Fi only"
            } else {
                "Mode: USB only (127.0.0.1:8765)"
            }
            textSize = 13f
            setPadding(0, 12, 0, 6)
        })
        statusBody.addView(TextView(this).apply {
            text = "Multi-phone USB: $usbCmd"
            textSize = 12f
            setPadding(0, 0, 0, 14)
        })

        val wifiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 4, 0, 12)
        }
        wifiRow.addView(TextView(this).apply {
            text = "Allow Wi-Fi connections"
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        wifiRow.addView(MaterialSwitch(this).apply {
            isChecked = wifiOn
            setOnCheckedChangeListener { _, isChecked ->
                pairing.wifiEnabled = isChecked
                ScreenBridgeAccessibilityService.instance?.restartHttpServer()
                renderState()
            }
        })
        statusBody.addView(wifiRow)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Button(this).apply {
            text = if (running) "Accessibility Settings" else "Enable Service"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = 10 }
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })
        btnRow.addView(Button(this).apply {
            text = "Copy ADB cmd"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = 10 }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("adb", usbCmd))
                Toast.makeText(this@MainActivity, "Copied ADB command", Toast.LENGTH_SHORT).show()
            }
        })
        statusBody.addView(btnRow)
        statusContainer.addView(makeCard(statusBody))

        // Pending connection requests
        pendingContainer.removeAllViews()
        val pendingList = pairing.getPendingRequests()
        if (pendingList.isEmpty()) {
            pendingContainer.addView(TextView(this).apply {
                text = "No pending requests. Unapproved clients are blocked (401)."
                textSize = 13f
            })
        } else {
            for (req in pendingList) {
                val remain = ((req.expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                body.addView(TextView(this).apply {
                    text = req.clientName
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                })
                body.addView(TextView(this).apply {
                    text = "IP: ${req.clientIp}  ·  Expires in ${remain}s"
                    textSize = 13f
                    setPadding(0, 4, 0, 14)
                })
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(Button(this).apply {
                    text = "Allow once"
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginEnd = 6 }
                    setOnClickListener {
                        pairing.approveRequest(req.requestId, persistent = false)
                        NotificationHelper.cancelNotification(this@MainActivity, req.requestId)
                    }
                })
                actions.addView(Button(this).apply {
                    text = "Always"
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = 6; marginEnd = 6 }
                    setOnClickListener {
                        pairing.approveRequest(req.requestId, persistent = true)
                        NotificationHelper.cancelNotification(this@MainActivity, req.requestId)
                    }
                })
                actions.addView(Button(this).apply {
                    text = "Deny"
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = 6 }
                    setOnClickListener {
                        pairing.denyRequest(req.requestId)
                        NotificationHelper.cancelNotification(this@MainActivity, req.requestId)
                    }
                })
                body.addView(actions)
                pendingContainer.addView(makeCard(body))
            }
        }

        // Active & trusted connections
        clientsContainer.removeAllViews()
        val clients = pairing.getActiveClients()
        if (clients.isEmpty()) {
            clientsContainer.addView(TextView(this).apply {
                text = "No approved devices yet."
                textSize = 13f
            })
        } else {
            val fmt = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
            for (c in clients) {
                val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                body.addView(TextView(this).apply {
                    text = c.clientName
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                })
                val kind = if (c.persistent) "Trusted (always allowed)" else "Temporary session"
                body.addView(TextView(this).apply {
                    text = "$kind  ·  ${fmt.format(Date(c.createdAtMs))}"
                    textSize = 12f
                    setPadding(0, 4, 0, 12)
                })
                body.addView(Button(this).apply {
                    text = "Revoke access"
                    setOnClickListener { pairing.revokeClient(c.clientId) }
                })
                clientsContainer.addView(makeCard(body))
            }
            if (clients.size > 1) {
                clientsContainer.addView(Button(this).apply {
                    text = "Revoke all connections"
                    setOnClickListener { pairing.revokeAll() }
                })
            }
        }
    }
}
