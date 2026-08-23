package com.galaxy.swipe3shizuku

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.os.RemoteException
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.WindowManager
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

class GeteventService : Service() {

    private class Slot {
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
    }

    private var remoteProcess: moe.shizuku.server.IRemoteProcess? = null
    private var readerThread: Thread? = null

    @Volatile
    private var running = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private var vibrator: Vibrator? = null
    private var lastTrigger = 0L

    private var curSlot = 0
    private val slots = HashMap<Int, Slot>()
    private var pendingReset = false
    private var thresholdPx = 0f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    private fun displayHeight(): Int {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            wm.maximumWindowMetrics.bounds.height()
        } else {
            val size = android.graphics.Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(size)
            size.y
        }
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Swipe detection", NotificationManager.IMPORTANCE_MIN)
        )
        val notification: Notification =
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("Listening for 3-finger swipes")
                .setOngoing(true)
                .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    private fun shizukuService(): IShizukuService =
        IShizukuService.Stub.asInterface(ShizukuBinderWrapper(Shizuku.getBinder()!!))

    private val binderReceivedListener =
        Shizuku.OnBinderReceivedListener { mainHandler.post { tryStartReading() } }

    private fun tryStartReading() {
        synchronized(this) {
            if (!running && Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                startReading()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        thresholdPx = displayHeight() * 0.12f
        startForegroundWithNotification()
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        tryStartReading()
        isRunning = true
    }

    override fun onDestroy() {
        running = false
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        try {
            remoteProcess?.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "destroy failed", e)
        }
        isRunning = false
        super.onDestroy()
    }

    private fun startReading() {
        running = true
        readerThread = Thread({
            try {
                remoteProcess = shizukuService().newProcess(arrayOf("getevent", "-l"), null, null)
                val stream: InputStream =
                    ParcelFileDescriptor.AutoCloseInputStream(remoteProcess!!.inputStream)
                val reader = BufferedReader(InputStreamReader(stream))
                var line: String?
                while (running) {
                    line = reader.readLine() ?: break
                    try {
                        parseLine(line)
                    } catch (e: Exception) {
                        Log.w(TAG, "parse error: $line", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "getevent stream failed", e)
                mainHandler.post { toast("Shizuku stream failed: ${e.message}") }
            } finally {
                running = false
                mainHandler.postDelayed({ tryStartReading() }, RETRY_DELAY_MS)
            }
        }, "getevent-reader").apply { start() }
    }

    private fun parseLine(rawLine: String) {
        val t = rawLine.trim().split(WHITESPACE)
        if (t.size < 4 || !t[1].startsWith("EV_")) return
        val type = t[1]
        val code = t[2]
        when {
            type == "EV_ABS" && code == "ABS_MT_SLOT" -> curSlot = hex(t[3]).toInt()

            type == "EV_ABS" && code == "ABS_MT_TRACKING_ID" -> {
                if (hex(t[3]).toInt() == -1) {
                    slots.remove(curSlot)
                } else if (!slots.containsKey(curSlot)) {
                    slots[curSlot] = Slot()
                }
            }

            type == "EV_ABS" && code == "ABS_MT_POSITION_Y" -> {
                val y = hex(t[3]).toInt()
                val slot = slots[curSlot] ?: return
                if (y < slot.minY) slot.minY = y
                if (y > slot.maxY) slot.maxY = y
            }

            type == "EV_KEY" && code == "BTN_TOUCH" && t[3] == "UP" -> slots.clear()

            type == "EV_SYN" && code == "SYN_REPORT" -> evaluate()
        }
    }

    private fun evaluate() {
        if (slots.isEmpty()) {
            pendingReset = false
            return
        }
        if (pendingReset || slots.size < FINGER_COUNT) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTrigger < COOLDOWN_MS) return
        val travel = slots.values.sumOf { it.maxY - it.minY }
        if (travel >= thresholdPx) {
            lastTrigger = now
            pendingReset = true
            vibrateClick()
            takeScreenshot()
        }
    }

    private fun takeScreenshot() {
        try {
            shizukuService().newProcess(arrayOf("input", "keyevent", KEYCODE_SCREENSHOT.toString()), null, null)
        } catch (e: RemoteException) {
            Log.e(TAG, "screenshot failed", e)
            mainHandler.post { toast("Screenshot failed: ${e.message}") }
        }
    }

    private fun vibrateClick() {
        vibrator?.vibrate(VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun toast(msg: String) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun hex(value: String): Long = java.lang.Long.parseLong(value, 16)

    companion object {
        private const val TAG = "GeteventService"
        private const val CHANNEL_ID = "swipe_detection"
        private const val NOTIFICATION_ID = 1
        private const val FINGER_COUNT = 3
        private const val COOLDOWN_MS = 800L
        private const val RETRY_DELAY_MS = 5000L
        private const val KEYCODE_SCREENSHOT = 120
        private val WHITESPACE = Regex("\\s+")

        @Volatile
        var isRunning = false
            private set
    }
}
