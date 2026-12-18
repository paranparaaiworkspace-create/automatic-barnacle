package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Always-on listener for the custom wake phrase. Runs as a microphone foreground service. */
class WakeService : Service() {

    companion object {
        @Volatile var running = false
        @Volatile var paused = false
        @Volatile var lastScore = -2f
        const val CH = "jarvis_wake"

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, WakeService::class.java))
        }
        fun stop(c: Context) { c.stopService(Intent(c, WakeService::class.java)) }
    }

    private var mic: MicListener? = null
    @Volatile private var armed = false
    @Volatile private var alive = true
    private var loop: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH, "Wake word", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val talk = PendingIntent.getActivity(this, 1, Intent(this, AssistantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("${Prefs.name(this)} is listening")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Talk now", talk)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification("Say \"${Prefs.wake(this)}\"")
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(7, n)
        }
        running = true
        if (loop == null) {
            alive = true
            loop = Thread { runLoop() }.also { it.isDaemon = true; it.start() }
        }
        return START_STICKY
    }

    private fun runLoop() {
        try { VoiceModels.load(this) } catch (e: Exception) {
            getSystemService(NotificationManager::class.java).notify(7, notification("Voice model failed to load: ${e.message}"))
            return
        }
        while (alive) {
            if (paused) {
                mic?.stop(); mic = null
                Thread.sleep(400)
                continue
            }
            if (mic == null) {
                val wake = Prefs.wake(this)
                mic = MicListener(
                    onPartial = { p ->
                        if (!armed && WakeMatch.find(p, wake) >= 0) {
                            armed = true
                            if (!Prefs.b(this, "voiceLock", false)) trigger(WakeMatch.rest(p, wake), 1f)
                        }
                    },
                    onFinal = { text, vec ->
                        val hit = armed || WakeMatch.find(text, wake) >= 0
                        armed = false
                        if (hit && !paused) {
                            if (Prefs.b(this, "voiceLock", false)) {
                                val s = Voiceprint.score(this, vec)
                                lastScore = s
                                val need = Prefs.f(this, "voiceMin", 0.55f)
                                if (s >= need) trigger(WakeMatch.rest(text, wake), s) else buzz()
                            }
                        }
                    }
                ).also { it.start() }
            }
            Thread.sleep(300)
        }
        mic?.stop(); mic = null
    }

    private fun buzz() {
        try {
            val v = getSystemService(Vibrator::class.java)
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(60, 80))
        } catch (_: Exception) {}
    }

    private fun trigger(command: String, score: Float) {
        if (paused) return
        paused = true
        val i = Intent(this, AssistantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("cmd", command)
            .putExtra("score", score)
            .putExtra("fromWake", true)
        // Full-screen alert opens the assistant over the lock screen (like an alarm); also try a direct start.
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("jarvis_wakeup", "Wake-up pop-up", NotificationManager.IMPORTANCE_HIGH))
            val pi = PendingIntent.getActivity(this, 3, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(9, NotificationCompat.Builder(this, "jarvis_wakeup")
                .setSmallIcon(R.drawable.ic_jarvis)
                .setContentTitle("${Prefs.name(this)} is here")
                .setContentText("Tap to talk")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setTimeoutAfter(15000)
                .build())
        } catch (_: Exception) {}
        try { startActivity(i) } catch (_: Exception) {}
        // If nothing opened within 15 s, go back to listening.
        android.os.Handler(mainLooper).postDelayed({ if (!AssistantActivity.open) paused = false }, 15000)
    }

    override fun onDestroy() {
        alive = false
        running = false
        mic?.stop()
        super.onDestroy()
    }
}

class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (!Prefs.b(c, "enabled", false)) return
        try {
            WakeService.start(c)
        } catch (_: Exception) {
            // Android 14+ may refuse a microphone service at boot: ask the user to tap once.
            val nm = c.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(WakeService.CH, "Wake word", NotificationManager.IMPORTANCE_LOW))
            val pi = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java).putExtra("autostart", true),
                PendingIntent.FLAG_IMMUTABLE)
            nm.notify(8, NotificationCompat.Builder(c, WakeService.CH)
                .setSmallIcon(R.drawable.ic_jarvis)
                .setContentTitle("Tap to wake ${Prefs.name(c)}")
                .setContentText("Android needs one tap after restart to turn the microphone on.")
                .setContentIntent(pi).setAutoCancel(true).build())
        }
    }
}
