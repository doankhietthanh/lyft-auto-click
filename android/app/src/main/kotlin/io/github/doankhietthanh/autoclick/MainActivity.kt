package io.github.doankhietthanh.autoclick

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.ScrollView
import android.widget.TextView

/** Setup checklist and the latest run's log. The work itself happens in [AutoClickService]. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun text(value: String, size: Float = 15f) = TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, pad / 2, 0, pad / 2)
        }.also(column::addView)
        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }.also(column::addView)

        text("Lyft Auto Click", 22f).setTypeface(null, Typeface.BOLD)
        status = text("")
        Switch(this).apply {
            text = "Chạy thử: dừng ngay trước khi bấm Reserve (không nhận cuốc)"
            textSize = 15f
            isChecked = AppPrefs.stopBeforeReserve(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> AppPrefs.setStopBeforeReserve(this@MainActivity, checked) }
            setPadding(0, pad / 2, 0, pad / 2)
        }.also(column::addView)
        text(
            "Cài đặt một lần:\n" +
                "1. Android 13+: Thông tin ứng dụng → ⋮ → \"Allow restricted settings\" (bắt buộc với APK cài ngoài Play Store).\n" +
                "2. Trợ năng → Installed apps → Lyft Auto Click → Bật.\n" +
                "3. Cho phép thông báo để nhận kết quả.\n" +
                "Nếu bật Advanced Protection, Android sẽ chặn bước 2.\n\n" +
                "Sử dụng: mở Lyft Driver → Scheduled Rides, bấm nút nổi ▶ Start. Bấm lại để dừng. " +
                "App dừng sau lần đặt thành công đầu tiên, hoặc khi gặp dialog lạ (⚠ Xem log).\n" +
                "Khi bật Chạy thử, nút nổi ghi \"chạy thử\": app swipe, Search, mở ride rồi dừng (🧪 Thử OK), " +
                "không bấm Reserve hay Confirm. Tắt công tắc để chạy THẬT.",
        )
        button("Thông tin ứng dụng (Allow restricted settings)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        button("Mở cài đặt Trợ năng") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        if (Build.VERSION.SDK_INT >= 33) {
            button("Cho phép thông báo") { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1) }
        }
        button("Làm mới log") { refresh() }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }.also(column::addView)

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val enabled = isServiceEnabled()
        val notifications = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        status.text = "Trợ năng: ${if (enabled) "✔ đã bật" else "✖ chưa bật"}\n" +
            "Thông báo: ${if (notifications) "✔" else "✖ chưa cho phép"}"
        status.setTextColor(if (enabled) Color.parseColor("#2E7D32") else Color.parseColor("#C62828"))

        val file = SessionLog.latest(this)
        logView.text = if (file == null) {
            "Chưa có log.\nThư mục: ${SessionLog.dir(this)}"
        } else {
            val lines = file.readLines()
            "${file.name} (${lines.size} dòng)\n\n" + lines.takeLast(300).joinToString("\n")
        }
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, AutoClickService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }
}
