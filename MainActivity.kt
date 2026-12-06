package com.example.giamlag

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.abs
import kotlin.math.max

class MainActivity : Activity() {
    private val samples = ArrayDeque<Double?>()
    @Volatile private var running = true
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var tvInfo: TextView
    private lateinit var tvVerdict: TextView

    private val tick = object : Runnable {
        override fun run() { refresh(); ui.postDelayed(this, 2000) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: android.os.Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(24))
        }
        root.addView(TextView(this).apply { text = "⚡ Giảm Lag"; textSize = 26f; gravity = Gravity.CENTER })
        tvVerdict = TextView(this).apply { textSize = 15f; setPadding(0, dp(16), 0, dp(8)); text = "Đang đo..." }
        tvInfo = TextView(this).apply { textSize = 16f; setLineSpacing(0f, 1.3f) }
        root.addView(tvVerdict)
        root.addView(tvInfo)

        fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label; setOnClickListener { onClick() }
        }.also { root.addView(it) }

        btn("🚀 Tăng tốc (giải phóng RAM)") { boost() }
        btn("📦 Quản lý ứng dụng / xóa cache") { open(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS) }
        btn("🔋 Tiết kiệm pin") { open(Settings.ACTION_BATTERY_SAVER_SETTINGS) }
        btn("📶 Cài đặt Wi-Fi") { open(Settings.ACTION_WIFI_SETTINGS) }
        btn("🛠 Tùy chọn nhà phát triển (giảm hiệu ứng)") { open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }

        setContentView(ScrollView(this).apply { addView(root) })

        Thread {
            while (running) {
                val t = tcpPing("8.8.8.8", 53)
                synchronized(samples) { samples.addLast(t); if (samples.size > 20) samples.removeFirst() }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { }
            }
        }.start()
        ui.post(tick)
    }

    override fun onDestroy() {
        running = false
        ui.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun tcpPing(host: String, port: Int): Double? {
        val s = Socket()
        val st = System.nanoTime()
        return try {
            s.connect(InetSocketAddress(host, port), 1000)
            (System.nanoTime() - st) / 1e6
        } catch (e: Exception) { null } finally { try { s.close() } catch (_: Exception) { } }
    }

    private fun memInfo(): ActivityManager.MemoryInfo {
        val mi = ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi
    }

    @Suppress("DEPRECATION")
    private fun refresh() {
        val mi = memInfo()
        val ramUsed = 100.0 * (mi.totalMem - mi.availMem) / mi.totalMem
        val ok: List<Double>; val total: Int
        synchronized(samples) { ok = samples.filterNotNull(); total = samples.size }
        val ping = if (ok.isNotEmpty()) ok.average() else null
        val jitter = if (ok.size > 1) ok.zipWithNext { a, c -> abs(a - c) }.average() else 0.0
        val loss = if (total > 0) 100.0 * (total - ok.size) / total else 0.0

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "Không có mạng"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                val rssi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo.rssi
                "Wi-Fi ($rssi dBm)"
            }
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Dữ liệu di động"
            else -> "Khác"
        }

        var hot = false
        var thermal = "Bình thường"
        if (Build.VERSION.SDK_INT >= 29) {
            val s = (getSystemService(POWER_SERVICE) as PowerManager).currentThermalStatus
            if (s >= PowerManager.THERMAL_STATUS_MODERATE) { hot = true; thermal = "Nóng (đang giảm hiệu năng)" }
        }

        tvInfo.text = "RAM: ${"%.0f".format(ramUsed)}% (trống ${mi.availMem shr 20} MB)\n" +
            "Mạng: $net\n" +
            "Ping: ${ping?.let { "%.0f ms".format(it) } ?: "--"}\n" +
            "Jitter: ${"%.0f".format(jitter)} ms\n" +
            "Mất gói: ${"%.0f".format(loss)}%\n" +
            "Nhiệt độ máy: $thermal"

        val issues = mutableListOf<String>()
        if (ramUsed > 85 || mi.lowMemory) issues.add("RAM gần đầy: bấm Tăng tốc")
        if (hot) issues.add("Máy đang nóng: tháo ốp, nghỉ chơi vài phút")
        if (loss > 5 || (ping ?: 0.0) > 100 || jitter > 30) issues.add("Mạng không ổn định: lại gần router hoặc đổi Wi-Fi/4G")
        tvVerdict.text = when {
            total == 0 -> "Đang đo..."
            issues.isEmpty() -> "✅ Máy và mạng đang ổn. Nếu vẫn lag, có thể do máy chủ game/ứng dụng."
            else -> "⚠️ " + issues.joinToString("\n⚠️ ")
        }
    }

    private fun boost() {
        val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val before = memInfo().availMem
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pkgs = packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName }.filter { it != packageName }.toSet()
        pkgs.forEach { am.killBackgroundProcesses(it) }
        Handler(Looper.getMainLooper()).postDelayed({
            val freed = max(0L, (memInfo().availMem - before) shr 20)
            Toast.makeText(this, "Đã dọn ${pkgs.size} ứng dụng nền, giải phóng ~$freed MB", Toast.LENGTH_LONG).show()
        }, 1500)
    }

    private fun open(action: String) {
        try { startActivity(Intent(action)) }
        catch (e: Exception) { Toast.makeText(this, "Máy không hỗ trợ mở mục này", Toast.LENGTH_SHORT).show() }
    }
}
