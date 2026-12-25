package com.adityakokare.dimensionforge

import android.app.Application
import com.adityakokare.dimensionforge.core.BridgeServer
import com.adityakokare.dimensionforge.core.Session
import java.security.SecureRandom

/** One scene and one renderer per process, shared by the UI and the bridge. */
class ForgeApp : Application() {
    val host by lazy { FilamentHost(this) }
    val session by lazy { Session(filesDir, host).also { host.session = it } }

    val token: String by lazy {
        val prefs = getSharedPreferences("bridge", MODE_PRIVATE)
        prefs.getString("token", null) ?: newToken().also { prefs.edit().putString("token", it).apply() }
    }

    private var bridge: BridgeServer? = null

    @Volatile var bridgeStatus = "Bridge stopped"
        private set

    @Synchronized
    fun startBridge() {
        if (bridge != null) return
        try {
            bridge = BridgeServer(session, token, PORT).also { it.start() }
            bridgeStatus = "Listening on 127.0.0.1:$PORT"
        } catch (e: Exception) {
            bridgeStatus = "Bridge failed: ${e.message}"
        }
    }

    @Synchronized
    fun stopBridge() {
        bridge?.close()
        bridge = null
        bridgeStatus = "Bridge stopped"
    }

    private fun newToken(): String {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object { const val PORT = 8765 }
}
