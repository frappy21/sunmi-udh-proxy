package com.frappy.udhproxy

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var stats: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            updateUi()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        TextView(this).also {
            it.text = "UDH proxy"
            it.textSize = 22f
            it.setTypeface(null, Typeface.BOLD)
            root.addView(it)
        }

        status = TextView(this).apply {
            textSize = 16f
            setPadding(0, pad / 2, 0, pad / 2)
        }
        root.addView(status)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val start = Button(this).apply {
            text = "Start"
            setOnClickListener { UdhProxyService.start(this@MainActivity) }
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener { UdhProxyService.stop(this@MainActivity) }
        }
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(start, lp)
        row.addView(stop, lp)
        root.addView(row)

        stats = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setPadding(0, pad, 0, pad / 2)
        }
        root.addView(stats)

        TextView(this).also {
            it.text = """
                Wi-Fi → long-press your SSID → Modify network → Advanced options
                Proxy: Manual
                Host: 127.0.0.1
                Port: ${UdhProxy.DEFAULT_PORT}

                Toggle Wi-Fi off/on for the proxy to apply.
                Reconnect USB → autoLoginDebug() sees channel="sunmi" and allows ADB.
                Forwards every other request transparently.
            """.trimIndent()
            it.textSize = 13f
            it.setLineSpacing(0f, 1.2f)
            it.gravity = Gravity.START
            it.setTextColor(Color.DKGRAY)
            root.addView(it)
        }

        if (!UdhProxy.running.get()) UdhProxyService.start(this)
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresh)
    }

    private fun updateUi() {
        val running = UdhProxy.running.get()
        status.text = if (running) "● listening on :${UdhProxy.port}" else "○ stopped"
        status.setTextColor(if (running) Color.parseColor("#1E8E3E") else Color.DKGRAY)
        stats.text = buildString {
            append("forged    : ").append(UdhProxy.forged.get()).append('\n')
            append("forwarded : ").append(UdhProxy.forwarded.get()).append('\n')
            append("tunneled  : ").append(UdhProxy.tunneled.get()).append('\n')
            append("errors    : ").append(UdhProxy.errors.get()).append('\n')
            append("last      : ").append(UdhProxy.lastEvent)
        }
    }
}
