package com.v2ray.ang.ui.mobile.usa

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.ui.mobile.main.MainActivity
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class UsaActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var connectBtn: Button
    @Volatile private var busy = false

    private val vpnPermission = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { if (it.resultCode == RESULT_OK) startFlow() else setStatus("Izin VPN ditolak. Tekan Konek USA lagi lalu izinkan.") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
            setBackgroundColor(Color.rgb(18, 24, 38))
        }
        fun text(t: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, pad / 2)
        }
        fun btn(t: String, bg: Int) = Button(this).apply {
            text = t; textSize = 18f; setTextColor(Color.WHITE); setBackgroundColor(bg)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, pad / 2, 0, pad / 2) }
            setPadding(pad, pad, pad, pad)
        }
        root.addView(text("Muse VPN USA", 28f))
        root.addView(text("Satu tombol konek ke Amerika.\nNode gratis publik: hanya untuk tes/browsing biasa, bukan login penting.", 14f, Color.LTGRAY))
        status = text("Siap. Tekan Konek USA.", 16f, Color.rgb(140, 220, 160))
        root.addView(status)
        connectBtn = btn("🇺🇸  KONEK USA", Color.rgb(22, 130, 70))
        connectBtn.setOnClickListener {
            if (busy) return@setOnClickListener
            val intent = VpnService.prepare(this)
            if (intent == null) startFlow() else vpnPermission.launch(intent)
        }
        root.addView(connectBtn)
        root.addView(btn("Putus Koneksi", Color.rgb(150, 60, 50)).apply {
            setOnClickListener { LauncherManager.stopService(this@UsaActivity); setStatus("Koneksi diputus.") }
        })
        root.addView(btn("Buka Muse", Color.rgb(70, 90, 200)).apply {
            setOnClickListener { startActivity(Intent(this@UsaActivity, MuseActivity::class.java)) }
        })
        root.addView(btn("Pengaturan v2rayNG (manual)", Color.rgb(80, 80, 95)).apply {
            setOnClickListener { startActivity(Intent(this@UsaActivity, MainActivity::class.java)) }
        })
        setContentView(ScrollView(this).apply { addView(root) })
        ensureSubscription()
    }

    private fun setStatus(t: String) = runOnUiThread { status.text = t }

    private fun ensureSubscription(): SubscriptionCache {
        val item = SubscriptionItem(remarks = "Amerika (USA)", url = SUB_URL, enabled = true, autoUpdate = true)
        MmkvManager.encodeSubscription(SUB_ID, item)
        val list = MmkvManager.decodeSubsList()
        if (SUB_ID !in list) { list.add(SUB_ID); MmkvManager.encodeSubsList(list) }
        return SubscriptionCache(SUB_ID, item)
    }

    private fun startFlow() {
        if (busy) return
        busy = true; connectBtn.isEnabled = false
        Thread {
            try {
                setStatus("Mengambil daftar node Amerika…")
                val sub = ensureSubscription()
                val result = AngConfigManager.updateConfigViaSub(sub)
                var guids = MmkvManager.decodeServerList(SUB_ID)
                if (guids.isEmpty()) {
                    setStatus("Gagal mengambil node (hasil ${result.configCount}). Periksa internet, lalu coba lagi.")
                    return@Thread
                }
                setStatus("${guids.size} node Amerika ditemukan. Tes ping…")
                val pool = Executors.newFixedThreadPool(8)
                val futures = guids.map { guid ->
                    pool.submit(Callable {
                        val p = MmkvManager.decodeServerConfig(guid)
                        val port = p?.serverPort?.toIntOrNull() ?: 0
                        val delay = if (p?.server.isNullOrBlank() || port == 0) -1L
                            else SpeedtestManager.socketConnectTime(p!!.server!!, port, 2000)
                        if (delay > 0) MmkvManager.encodeServerTestDelayMillis(guid, delay)
                        Triple(guid, delay, p?.remarks ?: "USA")
                    })
                }
                val tested = futures.mapNotNull { runCatching { it.get() }.getOrNull() }
                    .filter { it.second > 0 }.sortedBy { it.second }
                pool.shutdown()
                if (tested.isEmpty()) {
                    setStatus("Semua node Amerika tidak merespons. Coba lagi beberapa menit lagi.")
                    return@Thread
                }
                setStatus("${tested.size} node hidup. Mencoba yang tercepat (${tested.first().second} ms)…")
                for ((index, cand) in tested.take(5).withIndex()) {
                    val (guid, delay, name) = cand
                    setStatus("Mencoba node ${index + 1}/5: $name (${delay} ms)…")
                    MmkvManager.setSelectServer(guid)
                    LauncherManager.startService(this, guid)
                    var info: SpeedtestManager.RemoteEndpointInfo? = null
                    for (attempt in 1..6) {
                        Thread.sleep(2000)
                        info = runCatching { SpeedtestManager.getRemoteIPInfo() }.getOrNull()
                        if (!info?.ipAddress.isNullOrBlank()) break
                    }
                    val ip = info?.ipAddress
                    if (!ip.isNullOrBlank()) {
                        val country = info?.country ?: "?"
                        setStatus("✅ Terhubung USA\nNode: $name\nPing: ${delay} ms\nIP keluar: $ip ($country)")
                        return@Thread
                    }
                    LauncherManager.stopService(this)
                    Thread.sleep(1200)
                }
                setStatus("Node tercepat gagal terhubung. Tekan Konek USA untuk coba lagi, atau buka pengaturan manual.")
            } catch (e: Exception) {
                setStatus("Error: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busy = false
                runOnUiThread { connectBtn.isEnabled = true }
            }
        }.start()
    }

    companion object {
        private const val SUB_ID = "muse-usa-sub"
        private const val SUB_URL =
            "https://raw.githubusercontent.com/Mokafela/Config-Finder/master/split/sub-US.txt"
    }
}
