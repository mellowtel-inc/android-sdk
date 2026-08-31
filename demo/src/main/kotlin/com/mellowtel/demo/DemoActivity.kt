package com.mellowtel.demo

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mellowtel.sdk.Mellowtel
import com.mellowtel.sdk.consent.ConsentManager
import com.mellowtel.sdk.util.Logger

class DemoActivity : AppCompatActivity() {

    private lateinit var logView: TextView
    private lateinit var statusView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var hostInput: EditText

    private val refreshHandler = Handler(Looper.getMainLooper())
    private val refreshTick = object : Runnable {
        override fun run() {
            updateStatus()
            refreshHandler.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_demo)

        logView = findViewById(R.id.logView)
        statusView = findViewById(R.id.statusView)
        logScroll = findViewById(R.id.logScroll)

        val btnStart = findViewById<Button>(R.id.btnStart)
        val btnStop = findViewById<Button>(R.id.btnStop)
        val btnConsent = findViewById<Button>(R.id.btnConsent)
        val btnToggleOptIn = findViewById<Button>(R.id.btnToggleOptIn)
        val btnHarness = findViewById<Button>(R.id.btnHarness)
        val btnTestJob = findViewById<Button>(R.id.btnTestJob)
        hostInput = findViewById(R.id.hostInput)
        hostInput.setText(savedHost())

        // Mirror SDK logs into the on-screen console.
        Logger.onLog = { message ->
            runOnUiThread {
                logView.append("$message\n")
                logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }

        requestNotificationPermission()

        btnConsent.setOnClickListener {
            Mellowtel.init(this, CONFIG_KEY)
            Mellowtel.requestConsent(
                this,
                ConsentManager.ConsentConfig(benefit = "free access to Image Converter Pro")
            ) { accepted ->
                logView.append("Consent: ${if (accepted) "ACCEPTED" else "DECLINED"}\n")
                updateStatus()
            }
        }

        btnStart.setOnClickListener {
            Mellowtel.init(this, CONFIG_KEY)
            Mellowtel.start(this)
            updateStatus()
        }

        btnStop.setOnClickListener {
            Mellowtel.stop(this)
            updateStatus()
        }

        btnToggleOptIn.setOnClickListener {
            if (Mellowtel.isOptedIn(this)) Mellowtel.optOut(this) else Mellowtel.optIn(this)
            updateStatus()
        }

        // Point the node at the local harness instead of the live backend. 10.0.2.2 is the
        // emulator's alias for the host machine.
        btnHarness.setOnClickListener {
            if (Mellowtel.isUsingTestEndpoints(this)) {
                Mellowtel.clearTestEndpoints(this)
                logView.append("Endpoints: LIVE (wss://ws.mellow.tel)\n")
            } else {
                val host = loadHost()
                saveHost(host)
                Mellowtel.setTestEndpoints(this, wsUrl(host), saveUrl(host))
                logView.append("Endpoints: LOCAL HARNESS (${wsUrl(host)})\n")
            }
            logView.append("Restart the service (Stop then Start) to apply.\n")
            updateStatus()
        }

        btnTestJob.setOnClickListener {
            Mellowtel.runTestJob(this, testJobJson())
            logView.append("Injected a test job straight into the engine.\n")
        }

        updateStatus()
    }

    /** A job shaped exactly like one off the wire, for exercising the engine without a server. */
    private fun testJobJson(): String {
        val recordId = "local_test_${System.currentTimeMillis()}"
        return """
            {"url":"https://example.com",
             "recordID":"$recordId",
             "orgId":"test_org",
             "saveHtml":true,
             "saveMarkdown":true,
             "waitBeforeScraping":1,
             "removeCSSselectors":"default",
             "actions":"[]",
             "method_headers":"no_headers",
             "screen_width":"1024px",
             "screen_height":"768px",
             "save_html_endpoint":"${saveUrl(loadHost())}"}
        """.trimIndent()
    }

    override fun onResume() {
        super.onResume()
        // Connection state and counters change while the screen is up, so poll them.
        refreshHandler.removeCallbacks(refreshTick)
        refreshHandler.post(refreshTick)
    }

    override fun onPause() {
        refreshHandler.removeCallbacks(refreshTick)
        super.onPause()
    }

    override fun onDestroy() {
        Logger.onLog = null
        super.onDestroy()
    }

    private fun updateStatus() {
        val nodeId = try { Mellowtel.getNodeId(this) } catch (_: Exception) { "not initialized" }
        statusView.text = buildString {
            append("Node: $nodeId\n")
            append("Opted in: ${Mellowtel.isOptedIn(this@DemoActivity)}\n")
            append("Connection: ${Mellowtel.getConnectionState()}\n")
            append("Endpoints: ${if (Mellowtel.isUsingTestEndpoints(this@DemoActivity)) "LOCAL HARNESS" else "live"}\n")
            append("Total requests: ${Mellowtel.getTotalRequestCount(this@DemoActivity)}\n")
            append("Today: ${Mellowtel.getDailyRequestCount(this@DemoActivity)}")
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001
                )
            }
        }
    }

    /** Remembered so the address survives a restart; irrelevant to the SDK itself. */
    private fun savedHost(): String =
        getSharedPreferences("demo", MODE_PRIVATE).getString("harness_host", "") ?: ""

    /** What the field currently means: typed value, else last saved, else the emulator alias. */
    private fun loadHost(): String =
        hostInput.text.toString().trim().ifEmpty { savedHost() }.ifEmpty { DEFAULT_HOST }

    private fun saveHost(host: String) {
        getSharedPreferences("demo", MODE_PRIVATE).edit().putString("harness_host", host).apply()
    }

    private fun wsUrl(host: String) = "ws://$host:8090"

    private fun saveUrl(host: String) = "http://$host:8091/save"

    private companion object {
        const val CONFIG_KEY = "demo_test_key"

        // 10.0.2.2 is how an emulator reaches the host machine. A real phone needs the
        // machine's LAN address instead, typed into the host field.
        const val DEFAULT_HOST = "10.0.2.2"
    }
}
