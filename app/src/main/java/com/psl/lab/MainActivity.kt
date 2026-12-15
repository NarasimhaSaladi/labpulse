package com.psl.lab

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import com.psl.lab.metrics.DeviceMetrics

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var metricsView: TextView
    private lateinit var metrics: DeviceMetrics

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        metrics = DeviceMetrics(this)
        val p = Ui.page(this, "Pocket Science Lab — Day 1 test kit")
        p.addView(Ui.text(this, "Offline physics lab partner. Test the risky parts first.", color = Ui.DIM))
        p.addView(Ui.button(this, "1 · AI bench — load on-device model, tok/s, TTFT, Hindi, JSON") {
            startActivity(Intent(this, AiBenchActivity::class.java))
        })
        p.addView(Ui.button(this, "2 · Pendulum — raw gyroscope → period → g (auto start/stop)") {
            startActivity(Intent(this, PendulumActivity::class.java))
        })
        p.addView(Ui.button(this, "3 · Friction on a slope — tilt angle at slip → μ") {
            startActivity(Intent(this, FrictionActivity::class.java))
        })
        metricsView = Ui.text(this, "", 13f, Ui.DIM, mono = true)
        p.addView(metricsView)
        p.addView(Ui.text(this, "Files (traces, bench log) → ${getExternalFilesDir(null)?.absolutePath}", 12f, Ui.DIM))
    }

    private val tick = object : Runnable {
        override fun run() {
            metricsView.text = metrics.snapshot().short()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }
}
