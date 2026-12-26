package com.koush.screenbridge

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/// Option 5 — Bento Grid Developer Utility UI (Raycast / Vercel inspired dark theme)
class MainActivity : AppCompatActivity() {

    private lateinit var pairing: PairingManager
    private lateinit var rootContainer: LinearLayout
    private lateinit var updateContainer: LinearLayout
    private lateinit var bentoContainer: LinearLayout
    private lateinit var connectedContainer: LinearLayout
    private lateinit var pendingContainer: LinearLayout
    private lateinit var trustedContainer: LinearLayout
    private lateinit var footerContainer: LinearLayout
    private var latestUpdate: UpdateInfo? = null

    private val pairingListener: () -> Unit = {
        runOnUiThread { renderState() }
    }

    private val serviceStateListener: () -> Unit = {
        runOnUiThread { renderState() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG_DARK
        window.navigationBarColor = BG_DARK
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        pairing = PairingManager.getInstance(this)
        NotificationHelper.ensureChannels(this)
        requestNotificationPermissionIfNeeded()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG_DARK)
            isFillViewport = true
        }
        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(22), dp(16), dp(36))
            setBackgroundColor(BG_DARK)
        }
        scroll.addView(rootContainer)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(16))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                marginEnd = dp(10)
            }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "ScreenBridge Agent"
            textSize = 19f
            setTextColor(TEXT_PRIMARY)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        titleCol.addView(TextView(this).apply {
            text = "${pairing.deviceId}  ·  ${pairing.deviceModel}"
            textSize = 11.5f
            setTextColor(TEXT_MUTED)
        })
        val versionPill = pillBadge("v${BuildConfig.VERSION_NAME}", Color.parseColor("#1E293B"), CYAN)
        header.addView(logo)
        header.addView(titleCol)
        header.addView(versionPill)
        rootContainer.addView(header)

        updateContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(updateContainer)

        bentoContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(bentoContainer)

        rootContainer.addView(sectionLabel("CONNECTED DEVICE"))
        connectedContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(connectedContainer)

        rootContainer.addView(sectionLabel("PENDING REQUESTS"))
        pendingContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(pendingContainer)

        rootContainer.addView(sectionLabel("TRUSTED DEVICES"))
        trustedContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(trustedContainer)

        footerContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootContainer.addView(footerContainer)

        setContentView(scroll)

        pairing.addListener(pairingListener)
        ScreenBridgeAccessibilityService.addStateListener(serviceStateListener)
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
        ScreenBridgeAccessibilityService.instance?.ensureServerRunning()
        renderState()
    }

    override fun onDestroy() {
        ScreenBridgeAccessibilityService.removeStateListener(serviceStateListener)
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

    private fun renderState() {
        renderUpdateCard()
        renderBentoGrid()
        renderConnectedCard()
        renderPendingCards()
        renderTrustedCards()
        renderFooter()
    }

    private fun renderUpdateCard() {
        updateContainer.removeAllViews()
        val info = latestUpdate ?: return
        val card = bentoCard(strokeColor = CYAN)
        card.addView(TextView(this).apply {
            text = "UPDATE AVAILABLE · ${info.latestTag}"
            textSize = 11f
            setTextColor(CYAN)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
        })
        card.addView(TextView(this).apply {
            text = "A newer version of ScreenBridge Agent is ready to install."
            textSize = 13f
            setTextColor(TEXT_PRIMARY)
            setPadding(0, dp(4), 0, dp(10))
        })
        card.addView(actionButton("Download ${info.latestTag} APK", CYAN, BG_DARK) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.apkUrl)))
        })
        updateContainer.addView(card)
    }

    private fun renderBentoGrid() {
        bentoContainer.removeAllViews()
        val serviceOn = ScreenBridgeAccessibilityService.instance != null
        val enabledInSettings = ScreenBridgeAccessibilityService.isEnabledInSettings(this)
        val waitingRebind = enabledInSettings && !serviceOn
        val bridgeOn = pairing.bridgeEnabled
        val wifiOn = pairing.wifiEnabled
        val connectedName = pairing.getConnectedDeviceName()
        val usbCmd = "adb -s <SERIAL> forward tcp:8765 tcp:8765"

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val powerTile = bentoTile(
            label = "POWER",
            value = when {
                serviceOn && bridgeOn -> "ON"
                serviceOn -> "PAUSED"
                waitingRebind -> "REBIND"
                else -> "OFF"
            },
            sub = when {
                serviceOn && bridgeOn -> "Tap to turn OFF"
                serviceOn -> "Tap to turn ON"
                waitingRebind -> "Enabled · OS sleeping"
                else -> "Enable service"
            },
            accentColor = if (serviceOn && bridgeOn) GREEN else if (waitingRebind) AMBER else TEXT_MUTED,
            marginEndPx = dp(5)
        ) {
            if (!serviceOn) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                val next = !bridgeOn
                pairing.bridgeEnabled = next
                ScreenBridgeAccessibilityService.instance?.setBridgeEnabled(next)
                if (next) CalmSound.play(this)
                Toast.makeText(
                    this,
                    if (next) "Bridge ON · Listening" else "Bridge OFF · Blocked",
                    Toast.LENGTH_SHORT
                ).show()
                renderState()
            }
        }
        val modeTile = bentoTile(
            label = "MODE",
            value = if (wifiOn) "WI-FI" else "USB",
            sub = if (wifiOn) "Trusted LAN only" else "127.0.0.1 local",
            accentColor = if (wifiOn) AMBER else CYAN,
            marginStartPx = dp(5)
        ) {
            val next = !wifiOn
            pairing.wifiEnabled = next
            ScreenBridgeAccessibilityService.instance?.restartHttpServer()
            Toast.makeText(
                this,
                if (next) "Wi-Fi mode enabled (trusted Wi-Fi only)" else "USB-only mode enabled",
                Toast.LENGTH_SHORT
            ).show()
            renderState()
        }
        row1.addView(powerTile)
        row1.addView(modeTile)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val lockTile = bentoTile(
            label = "LOCK",
            value = if (connectedName != null) "1 / 1" else "0 / 1",
            sub = if (connectedName != null) "Exclusive active" else "Ready to pair",
            accentColor = if (connectedName != null) AMBER else GREEN,
            marginEndPx = dp(5)
        ) {
            if (connectedName != null) {
                Toast.makeText(this, "Locked to $connectedName. Tap Disconnect below.", Toast.LENGTH_SHORT).show()
            } else {
                CalmSound.play(this)
                Toast.makeText(this, "Previewed 2s calm notification chime", Toast.LENGTH_SHORT).show()
            }
        }
        val adbTile = bentoTile(
            label = "ADB CMD",
            value = "COPY",
            sub = "Multi-phone USB",
            accentColor = TEXT_PRIMARY,
            marginStartPx = dp(5)
        ) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("adb", usbCmd))
            Toast.makeText(this, "Copied: $usbCmd", Toast.LENGTH_SHORT).show()
        }
        row2.addView(lockTile)
        row2.addView(adbTile)

        bentoContainer.addView(row1)
        bentoContainer.addView(row2)
    }

    private fun renderConnectedCard() {
        connectedContainer.removeAllViews()
        val connectedName = pairing.getConnectedDeviceName()
        val serviceOn = ScreenBridgeAccessibilityService.instance != null
        val enabledInSettings = ScreenBridgeAccessibilityService.isEnabledInSettings(this)
        val waitingRebind = enabledInSettings && !serviceOn
        val ip = BridgeHttpServer.getLocalIpAddress()

        val card = bentoCard(strokeColor = if (connectedName != null) GREEN else if (waitingRebind) AMBER else BORDER)
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    when {
                        connectedName != null -> GREEN
                        serviceOn && pairing.bridgeEnabled -> CYAN
                        waitingRebind -> AMBER
                        else -> TEXT_MUTED
                    }
                )
            }
        }
        topRow.addView(dot)
        topRow.addView(TextView(this).apply {
            text = connectedName ?: when {
                waitingRebind -> "Waiting for Android to rebind"
                !serviceOn -> "Accessibility service disabled"
                pairing.bridgeEnabled -> "Waiting for connection"
                else -> "Bridge is paused"
            }
            textSize = 15.5f
            setTextColor(TEXT_PRIMARY)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (connectedName != null) {
            topRow.addView(pillBadge("LOCKED", Color.parseColor("#2A2210"), AMBER))
        }
        card.addView(topRow)

        card.addView(TextView(this).apply {
            text = if (connectedName != null) {
                "Other devices are blocked with 423 Locked until disconnected."
            } else if (waitingRebind) {
                "Permission is already ON in Settings, but MIUI/HyperOS stopped the service. Set Battery to 'No restrictions' & enable Autostart, or wait a moment for rebind."
            } else if (pairing.wifiEnabled) {
                "Endpoint: http://$ip:8765  ·  USB: 127.0.0.1:8765"
            } else {
                "Endpoint: 127.0.0.1:8765  ·  Auth: Bearer token required"
            }
            textSize = 12f
            setTextColor(TEXT_MUTED)
            setPadding(0, dp(6), 0, if (connectedName != null) dp(12) else 0)
        })

        if (connectedName != null) {
            card.addView(actionButton("Disconnect $connectedName", Color.parseColor("#2B1418"), RED, borderColor = RED) {
                pairing.disconnectActiveDevice()
                Toast.makeText(this, "Disconnected $connectedName", Toast.LENGTH_SHORT).show()
                renderState()
            })
        } else if (waitingRebind) {
            val btnWrap = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            val appInfoBtn = actionButton("App Battery Info", AMBER, BG_DARK) {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            appInfoBtn.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            val accBtn = actionButton("Accessibility", Color.parseColor("#1E293B"), TEXT_PRIMARY) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            accBtn.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
            btnWrap.addView(appInfoBtn)
            btnWrap.addView(accBtn)
            card.addView(btnWrap)
        } else if (!serviceOn) {
            val btnWrap = LinearLayout(this).apply { setPadding(0, dp(10), 0, 0) }
            btnWrap.addView(actionButton("Open Accessibility Settings", CYAN, BG_DARK) {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })
            card.addView(btnWrap)
        }
        connectedContainer.addView(card)
    }

    private fun renderPendingCards() {
        pendingContainer.removeAllViews()
        val list = pairing.getPendingRequests()
        if (list.isEmpty()) {
            val empty = bentoCard()
            empty.addView(TextView(this).apply {
                text = "No pending requests. Unapproved clients are blocked (401)."
                textSize = 12.5f
                setTextColor(TEXT_MUTED)
            })
            pendingContainer.addView(empty)
            return
        }
        for (req in list) {
            val remain = ((req.expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            val card = bentoCard(strokeColor = AMBER)
            card.addView(TextView(this).apply {
                text = req.clientName
                textSize = 15.5f
                setTextColor(TEXT_PRIMARY)
                typeface = Typeface.DEFAULT_BOLD
            })
            card.addView(TextView(this).apply {
                text = "IP ${req.clientIp}  ·  Expires in ${remain}s"
                textSize = 12f
                setTextColor(TEXT_MUTED)
                setPadding(0, dp(3), 0, dp(12))
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(compactBtn("Allow once", GREEN, BG_DARK, marginEndPx = dp(6)) {
                pairing.approveRequest(req.requestId, persistent = false)
                NotificationHelper.cancelNotification(this, req.requestId)
                CalmSound.play(this)
            })
            row.addView(compactBtn("Always", CYAN, BG_DARK, marginEndPx = dp(6)) {
                pairing.approveRequest(req.requestId, persistent = true)
                NotificationHelper.cancelNotification(this, req.requestId)
                CalmSound.play(this)
            })
            row.addView(compactBtn("Deny", Color.parseColor("#2B1418"), RED, borderColor = RED) {
                pairing.denyRequest(req.requestId)
                NotificationHelper.cancelNotification(this, req.requestId)
            })
            card.addView(row)
            pendingContainer.addView(card)
        }
    }

    private fun renderTrustedCards() {
        trustedContainer.removeAllViews()
        val clients = pairing.getActiveClients()
        if (clients.isEmpty()) {
            val empty = bentoCard()
            empty.addView(TextView(this).apply {
                text = "No approved devices yet."
                textSize = 12.5f
                setTextColor(TEXT_MUTED)
            })
            trustedContainer.addView(empty)
            return
        }
        val fmt = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
        for (c in clients) {
            val card = bentoCard()
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            info.addView(TextView(this).apply {
                text = c.clientName
                textSize = 14.5f
                setTextColor(TEXT_PRIMARY)
                typeface = Typeface.DEFAULT_BOLD
            })
            val kind = if (c.persistent) "Trusted" else "Temp session"
            info.addView(TextView(this).apply {
                text = "$kind  ·  ${fmt.format(Date(c.createdAtMs))}"
                textSize = 11.5f
                setTextColor(TEXT_MUTED)
            })
            val revoke = pillButton("Revoke", Color.parseColor("#2B1418"), RED, borderColor = RED) {
                pairing.revokeClient(c.clientId)
            }
            row.addView(info)
            row.addView(revoke)
            card.addView(row)
            trustedContainer.addView(card)
        }
        if (clients.size > 1) {
            trustedContainer.addView(actionButton("Revoke all connections", CARD_BG, RED, borderColor = BORDER) {
                pairing.revokeAll()
            })
        }
    }

    private fun renderFooter() {
        footerContainer.removeAllViews()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        row.addView(compactBtn("Check updates", CARD_BG, CYAN, borderColor = BORDER, marginEndPx = dp(6)) {
            Toast.makeText(this, "Checking GitHub Releases…", Toast.LENGTH_SHORT).show()
            UpdateChecker.checkInBackground(this, force = true) { info, err ->
                runOnUiThread {
                    if (info != null) {
                        latestUpdate = info
                        renderUpdateCard()
                    } else if (err != null) {
                        Toast.makeText(this, "Check failed: $err", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Up to date (v${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
        row.addView(compactBtn("Test 2s sound", CARD_BG, TEXT_PRIMARY, borderColor = BORDER, marginEndPx = dp(6)) {
            CalmSound.play(this)
        })
        row.addView(compactBtn("Accessibility", CARD_BG, TEXT_MUTED, borderColor = BORDER) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        footerContainer.addView(row)
    }

    // ── UI Helpers ──────────────────────────────────────────────────────────

    private fun sectionLabel(title: String) = TextView(this).apply {
        text = title
        textSize = 11f
        setTextColor(TEXT_MUTED)
        typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.08f
        setPadding(dp(2), dp(14), 0, dp(8))
    }

    private fun bentoCard(strokeColor: Int = BORDER): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(13), dp(14), dp(13))
        background = roundedBg(CARD_BG, strokeColor, dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }

    private fun bentoTile(
        label: String,
        value: String,
        sub: String,
        accentColor: Int,
        marginStartPx: Int = 0,
        marginEndPx: Int = 0,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = roundedBg(CARD_BG, BORDER, dp(14))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = marginStartPx
            marginEnd = marginEndPx
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        addView(TextView(context).apply {
            text = label
            textSize = 10.5f
            setTextColor(TEXT_MUTED)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.09f
        })
        addView(TextView(context).apply {
            text = value
            textSize = 22f
            setTextColor(accentColor)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(2))
        })
        addView(TextView(context).apply {
            text = sub
            textSize = 11.5f
            setTextColor(TEXT_MUTED)
        })
    }

    private fun pillBadge(label: String, bgColor: Int, fgColor: Int) = TextView(this).apply {
        text = label
        textSize = 10.5f
        setTextColor(fgColor)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(9), dp(4), dp(9), dp(4))
        background = roundedBg(bgColor, fgColor, dp(20), strokeAlpha = 70)
    }

    private fun pillButton(label: String, bgColor: Int, fgColor: Int, borderColor: Int? = null, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12f
        setTextColor(fgColor)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(12), dp(7), dp(12), dp(7))
        background = roundedBg(bgColor, borderColor ?: bgColor, dp(10))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun actionButton(label: String, bgColor: Int, fgColor: Int, borderColor: Int? = null, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13.5f
        gravity = Gravity.CENTER
        setTextColor(fgColor)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(12), dp(11), dp(12), dp(11))
        background = roundedBg(bgColor, borderColor ?: bgColor, dp(10))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun compactBtn(
        label: String,
        bgColor: Int,
        fgColor: Int,
        borderColor: Int? = null,
        marginEndPx: Int = 0,
        onClick: () -> Unit
    ) = TextView(this).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(fgColor)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(8), dp(9), dp(8), dp(9))
        background = roundedBg(bgColor, borderColor ?: bgColor, dp(10))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = marginEndPx
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun roundedBg(fillColor: Int, strokeColor: Int, radiusPx: Int, strokeAlpha: Int = 255): GradientDrawable {
        val alphaColor = Color.argb(
            strokeAlpha,
            Color.red(strokeColor),
            Color.green(strokeColor),
            Color.blue(strokeColor)
        )
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(fillColor)
            setStroke(dp(1), alphaColor)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val BG_DARK = Color.parseColor("#0C0F14")
        private val CARD_BG = Color.parseColor("#151A22")
        private val BORDER = Color.parseColor("#252C38")
        private val TEXT_PRIMARY = Color.parseColor("#E6EDF3")
        private val TEXT_MUTED = Color.parseColor("#8B949E")
        private val CYAN = Color.parseColor("#38BDF8")
        private val GREEN = Color.parseColor("#22C55E")
        private val AMBER = Color.parseColor("#F59E0B")
        private val RED = Color.parseColor("#EF4444")
    }
}
