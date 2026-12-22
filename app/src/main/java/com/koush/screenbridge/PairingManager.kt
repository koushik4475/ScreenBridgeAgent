package com.koush.screenbridge

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

enum class PairingDecision {
    PENDING,
    APPROVED,
    DENIED,
    EXPIRED
}

data class PendingRequest(
    val requestId: String,
    val clientName: String,
    val clientIp: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    var status: PairingDecision = PairingDecision.PENDING,
    var issuedTokenOnce: String? = null,
    var issuedClientId: String? = null,
    var tokenExpiresAtMs: Long? = null
)

data class TrustedClient(
    val clientId: String,
    val clientName: String,
    val tokenHash: String,
    val persistent: Boolean,
    val createdAtMs: Long,
    val expiresAtMs: Long? // null = never expires until revoked
)

class PairingManager private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val random = SecureRandom()
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val pending = LinkedHashMap<String, PendingRequest>()
    private val ipHistory = HashMap<String, MutableList<Long>>()
    private val sessionClients = LinkedHashMap<String, TrustedClient>() // Allow Once
    private val trustedClients = LinkedHashMap<String, TrustedClient>() // Always Allow (persisted)

    @Volatile
    private var activeClientId: String? = null
    @Volatile
    private var activeClientName: String? = null
    @Volatile
    private var activeLastSeenMs: Long = 0L

    val deviceId: String
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    var bridgeEnabled: Boolean
        get() = prefs.getBoolean(KEY_BRIDGE_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BRIDGE_ENABLED, value).apply()
            if (!value) {
                synchronized(lock) { clearActiveLockLocked() }
            }
            notifyListeners()
        }

    var wifiEnabled: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WIFI_ENABLED, value).apply()
            notifyListeners()
        }

    init {
        val existingId = prefs.getString(KEY_DEVICE_ID, null)
        if (!existingId.isNullOrBlank()) {
            deviceId = existingId
        } else {
            val bytes = ByteArray(3)
            random.nextBytes(bytes)
            val hex = bytes.joinToString("") { "%02X".format(it) }
            deviceId = "SB-$hex"
            prefs.edit().putString(KEY_DEVICE_ID, deviceId).apply()
        }
        loadTrustedClients()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try {
                l()
            } catch (_: Exception) {
            }
        }
    }

    private fun cleanupLocked(now: Long) {
        val pendingIter = pending.entries.iterator()
        while (pendingIter.hasNext()) {
            val req = pendingIter.next().value
            if (req.status == PairingDecision.PENDING && now > req.expiresAtMs) {
                req.status = PairingDecision.EXPIRED
            }
            if (now > req.expiresAtMs + 60_000L) {
                pendingIter.remove()
            }
        }
        val sessionIter = sessionClients.entries.iterator()
        while (sessionIter.hasNext()) {
            val c = sessionIter.next().value
            if (c.expiresAtMs != null && now > c.expiresAtMs) {
                sessionIter.remove()
            }
        }
        val ipIter = ipHistory.entries.iterator()
        while (ipIter.hasNext()) {
            val list = ipIter.next().value
            list.removeAll { now - it > RATE_WINDOW_MS }
            if (list.isEmpty()) ipIter.remove()
        }
        if (activeClientId != null && now - activeLastSeenMs > ACTIVE_LOCK_IDLE_MS) {
            clearActiveLockLocked()
        }
    }

    private fun clearActiveLockLocked() {
        activeClientId = null
        activeClientName = null
        activeLastSeenMs = 0L
    }

    sealed class AuthResult {
        data class Ok(val client: TrustedClient) : AuthResult()
        object Unauthorized : AuthResult()
        data class Locked(val connectedName: String) : AuthResult()
    }

    sealed class CreateResult {
        data class Created(val request: PendingRequest) : CreateResult()
        data class RateLimited(val reason: String) : CreateResult()
        data class Locked(val connectedName: String) : CreateResult()
    }

    fun createRequest(clientNameRaw: String?, clientIp: String): CreateResult {
        val safeName = (clientNameRaw ?: "Remote Controller")
            .replace(Regex("[\\r\\n\\t]"), " ")
            .trim()
            .take(48)
            .ifEmpty { "Remote Controller" }
        val safeIp = clientIp.ifBlank { "unknown" }
        val now = System.currentTimeMillis()

        val created: PendingRequest
        synchronized(lock) {
            cleanupLocked(now)
            val lockedName = activeClientName
            if (lockedName != null) {
                return CreateResult.Locked(lockedName)
            }
            val existingPending = pending.values.firstOrNull {
                it.clientIp == safeIp && it.clientName == safeName && it.status == PairingDecision.PENDING
            }
            if (existingPending != null) {
                return CreateResult.Created(existingPending)
            }
            val history = ipHistory.getOrPut(safeIp) { mutableListOf() }
            if (history.size >= MAX_REQUESTS_PER_MIN) {
                return CreateResult.RateLimited("Too many pairing requests from $safeIp. Wait a minute.")
            }
            history.add(now)

            val requestId = generateShortId("req")
            created = PendingRequest(
                requestId = requestId,
                clientName = safeName,
                clientIp = safeIp,
                createdAtMs = now,
                expiresAtMs = now + PENDING_TTL_MS
            )
            pending[requestId] = created
        }
        notifyListeners()
        return CreateResult.Created(created)
    }

    fun approveRequest(requestId: String, persistent: Boolean): PendingRequest? {
        val now = System.currentTimeMillis()
        val updated: PendingRequest?
        synchronized(lock) {
            cleanupLocked(now)
            val req = pending[requestId] ?: return null
            if (req.status != PairingDecision.PENDING) return null

            val rawToken = generateToken()
            val tokenHash = sha256(rawToken)
            val clientId = generateShortId("cli")
            val expiresAt = if (persistent) null else now + SESSION_TTL_MS

            val client = TrustedClient(
                clientId = clientId,
                clientName = req.clientName,
                tokenHash = tokenHash,
                persistent = persistent,
                createdAtMs = now,
                expiresAtMs = expiresAt
            )
            if (persistent) {
                trustedClients[clientId] = client
                saveTrustedClientsLocked()
            } else {
                sessionClients[clientId] = client
            }

            req.status = PairingDecision.APPROVED
            req.issuedTokenOnce = rawToken
            req.issuedClientId = clientId
            req.tokenExpiresAtMs = expiresAt
            updated = req
        }
        notifyListeners()
        return updated
    }

    fun denyRequest(requestId: String): Boolean {
        val now = System.currentTimeMillis()
        val denied: Boolean
        synchronized(lock) {
            cleanupLocked(now)
            val req = pending[requestId] ?: return false
            if (req.status != PairingDecision.PENDING) return false
            req.status = PairingDecision.DENIED
            req.issuedTokenOnce = null
            denied = true
        }
        notifyListeners()
        return denied
    }

    fun pollRequest(requestId: String): JSONObject? {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            cleanupLocked(now)
            val req = pending[requestId] ?: return null
            return JSONObject().apply {
                put("requestId", req.requestId)
                put("status", req.status.name.lowercase())
                when (req.status) {
                    PairingDecision.PENDING -> {
                        val remainSec = ((req.expiresAtMs - now) / 1000L).coerceAtLeast(0L)
                        put("expiresInSec", remainSec)
                    }
                    PairingDecision.APPROVED -> {
                        val tok = req.issuedTokenOnce
                        if (tok != null) {
                            put("token", tok)
                            put("clientId", req.issuedClientId)
                            if (req.tokenExpiresAtMs != null) {
                                put("expiresAtMs", req.tokenExpiresAtMs)
                            }
                            // Deliver secret token exactly once
                            req.issuedTokenOnce = null
                        } else {
                            put("tokenDelivered", true)
                        }
                    }
                    PairingDecision.DENIED -> {
                        put("error", "Connection denied on device")
                    }
                    PairingDecision.EXPIRED -> {
                        put("error", "Connection request expired")
                    }
                }
            }
        }
    }

    fun isValidToken(rawToken: String?): Boolean {
        return authenticateAndLock(rawToken) is AuthResult.Ok
    }

    fun authenticateAndLock(rawToken: String?): AuthResult {
        if (rawToken.isNullOrBlank()) return AuthResult.Unauthorized
        val hash = sha256(rawToken.trim())
        val now = System.currentTimeMillis()
        var newlyLocked = false
        val result: AuthResult
        synchronized(lock) {
            cleanupLocked(now)
            val match = sessionClients.values.firstOrNull { constantTimeEquals(it.tokenHash, hash) }
                ?: trustedClients.values.firstOrNull { constantTimeEquals(it.tokenHash, hash) }
            if (match == null) {
                return AuthResult.Unauthorized
            }
            val currentId = activeClientId
            if (currentId != null && currentId != match.clientId) {
                return AuthResult.Locked(activeClientName ?: "Another device")
            }
            if (currentId == null) {
                activeClientId = match.clientId
                activeClientName = match.clientName
                newlyLocked = true
            }
            activeLastSeenMs = now
            result = AuthResult.Ok(match)
        }
        if (newlyLocked) notifyListeners()
        return result
    }

    fun getConnectedDeviceName(): String? {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            cleanupLocked(now)
            return activeClientName
        }
    }

    fun disconnectActiveDevice() {
        synchronized(lock) {
            clearActiveLockLocked()
        }
        notifyListeners()
    }

    fun getPendingRequests(): List<PendingRequest> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            cleanupLocked(now)
            return pending.values
                .filter { it.status == PairingDecision.PENDING }
                .sortedByDescending { it.createdAtMs }
        }
    }

    fun getActiveClients(): List<TrustedClient> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            cleanupLocked(now)
            return (sessionClients.values + trustedClients.values)
                .sortedByDescending { it.createdAtMs }
        }
    }

    fun revokeClient(clientId: String) {
        synchronized(lock) {
            if (activeClientId == clientId) clearActiveLockLocked()
            sessionClients.remove(clientId)
            if (trustedClients.remove(clientId) != null) {
                saveTrustedClientsLocked()
            }
        }
        notifyListeners()
    }

    fun revokeAll() {
        synchronized(lock) {
            clearActiveLockLocked()
            sessionClients.clear()
            trustedClients.clear()
            saveTrustedClientsLocked()
        }
        notifyListeners()
    }

    private fun saveTrustedClientsLocked() {
        val arr = JSONArray()
        for (c in trustedClients.values) {
            arr.put(JSONObject().apply {
                put("clientId", c.clientId)
                put("clientName", c.clientName)
                put("tokenHash", c.tokenHash)
                put("createdAtMs", c.createdAtMs)
            })
        }
        prefs.edit().putString(KEY_TRUSTED_CLIENTS, arr.toString()).apply()
    }

    private fun loadTrustedClients() {
        val raw = prefs.getString(KEY_TRUSTED_CLIENTS, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.getString("clientId")
                trustedClients[id] = TrustedClient(
                    clientId = id,
                    clientName = obj.optString("clientName", "Trusted Device"),
                    tokenHash = obj.getString("tokenHash"),
                    persistent = true,
                    createdAtMs = obj.optLong("createdAtMs", 0L),
                    expiresAtMs = null
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun generateToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun generateShortId(prefix: String): String {
        val bytes = ByteArray(4)
        random.nextBytes(bytes)
        return "${prefix}_${bytes.joinToString("") { "%02x".format(it) }}"
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    companion object {
        private const val PREFS_NAME = "screenbridge_pairing_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_BRIDGE_ENABLED = "bridge_enabled"
        private const val KEY_WIFI_ENABLED = "wifi_enabled"
        private const val KEY_TRUSTED_CLIENTS = "trusted_clients"
        private const val PENDING_TTL_MS = 60_000L
        private const val SESSION_TTL_MS = 30 * 60_000L
        private const val ACTIVE_LOCK_IDLE_MS = 10 * 60_000L
        private const val RATE_WINDOW_MS = 60_000L
        private const val MAX_REQUESTS_PER_MIN = 5

        @Volatile
        private var instance: PairingManager? = null

        fun getInstance(context: Context): PairingManager {
            return instance ?: synchronized(this) {
                instance ?: PairingManager(context).also { instance = it }
            }
        }
    }
}
