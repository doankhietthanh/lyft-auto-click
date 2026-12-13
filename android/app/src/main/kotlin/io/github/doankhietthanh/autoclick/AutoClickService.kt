package io.github.doankhietthanh.autoclick

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import io.github.doankhietthanh.autoclick.engine.Config
import io.github.doankhietthanh.autoclick.engine.Engine
import io.github.doankhietthanh.autoclick.engine.Outcome
import io.github.doankhietthanh.autoclick.engine.SnapshotParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the engine only between Start and Stop on the floating button; when
 * idle it ignores every event and never touches the screen.
 */
class AutoClickService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private lateinit var device: A11yDevice
    private var overlay: Overlay? = null

    // Kept as a field: SharedPreferences holds listeners weakly.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppPrefs.KEY_STOP_BEFORE_RESERVE && job?.isActive != true) showIdle()
    }

    override fun onServiceConnected() {
        device = A11yDevice(this)
        overlay = Overlay(this, ::toggle).also { it.show() }
        showIdle()
        AppPrefs.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
    }

    private fun showIdle() {
        overlay?.setState(Overlay.State.IDLE, if (AppPrefs.stopBeforeReserve(this)) "chạy thử" else "THẬT")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (job?.isActive != true) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.packageName == SnapshotParser.LYFT_PACKAGE
        ) {
            device.signal()
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        AppPrefs.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        job?.cancel()
        overlay?.hide()
        scope.cancel()
        super.onDestroy()
    }

    private fun toggle() {
        if (job?.isActive == true) {
            job?.cancel()
            showIdle()
        } else {
            start()
        }
    }

    private fun start() {
        val log = SessionLog.open(this)
        val testMode = AppPrefs.stopBeforeReserve(this)
        overlay?.setState(Overlay.State.RUNNING, if (testMode) "chạy thử" else "THẬT")
        job = scope.launch {
            val config = Config(stopBeforeReserve = testMode)
            val engine = Engine(device, config, log, clock = SystemClock::elapsedRealtime)
            try {
                val outcome = engine.run()
                withContext(Dispatchers.Main) { report(outcome) }
            } catch (e: CancellationException) {
                log.log("dừng bởi người dùng")
                throw e
            } catch (e: Throwable) {
                log.log("lỗi: ${e.stackTraceToString()}")
                withContext(Dispatchers.Main) { overlay?.setState(Overlay.State.ERROR, e.javaClass.simpleName) }
            } finally {
                log.close()
            }
        }
    }

    private fun report(outcome: Outcome) {
        when (outcome) {
            is Outcome.Reserved -> {
                overlay?.setState(Overlay.State.RESERVED, "${outcome.elapsedMs / 1000}s")
                notifyUser("Đã đặt ride", "Popup xác nhận đã đóng, Lyft không báo ride mất. Kiểm tra lại trong Your rides.")
            }
            is Outcome.StoppedBeforeReserve -> {
                overlay?.setState(Overlay.State.TEST_DONE, "${outcome.elapsedMs / 1000}s")
                notifyUser("Chạy thử: đã tới bước Reserve", outcome.reason)
            }
            is Outcome.NeedsReview -> {
                overlay?.setState(Overlay.State.REVIEW)
                notifyUser("Dừng: ${outcome.reason}", outcome.texts.joinToString(" · ").take(300))
            }
        }
    }

    private fun notifyUser(title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Kết quả", NotificationManager.IMPORTANCE_HIGH))
        val notification = android.app.Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        const val CHANNEL = "result"
        const val NOTIFICATION_ID = 1
    }
}
