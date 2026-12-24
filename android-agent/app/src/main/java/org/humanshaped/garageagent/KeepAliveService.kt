package org.humanshaped.garageagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Keeps the agent's process alive; Android restarts a sticky service after a crash. */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("agent", "Garage Agent", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel("agent_alert", "Needs you", NotificationManager.IMPORTANCE_DEFAULT))
        Agent.start(this)
        val n = current()
        shown = n
        startForeground(1, build("agent", n).setOngoing(true).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        Agent.onChange = { refresh() }
        return START_STICKY
    }

    private var shown: Notice? = null
    private var troubleSince = 0L
    private var alerted = false

    private fun current(): Notice {
        val clock = android.text.format.DateFormat.getTimeFormat(this)
        return notificationText(readInputs(this), Agent.realDoors().map { it.since }.maxOrNull()) { clock.format(java.util.Date(it)) }
    }

    private fun build(channel: String, n: Notice) = Notification.Builder(this, channel)
        .setContentTitle(n.title)
        .setContentText(n.text)
        .setStyle(Notification.BigTextStyle().bigText(n.text))
        .setContentIntent(android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE))
        .setSmallIcon(R.drawable.ic_garage)
        .setGroup(if (channel == "agent") "garage_agent" else "garage_alert")
        .setOnlyAlertOnce(true)

    /** Keeps the permanent notification true, and speaks up once when something has needed a person for ten minutes. */
    @Synchronized
    private fun refresh() {
        val nm = getSystemService(NotificationManager::class.java)
        val n = current()
        if (n != shown) {
            shown = n
            nm.notify(1, build("agent", n).setOngoing(true).build())
        }
        // Setup is not an outage: only a door that Apple Home already has can go missing.
        if (!n.trouble || !Agent.identity.isPaired) {
            troubleSince = 0L
            // Also clears one left by an earlier run of the service.
            nm.cancel(2)
            alerted = false
            return
        }
        val now = System.currentTimeMillis()
        if (troubleSince == 0L) troubleSince = now
        if (!alerted && now - troubleSince >= 10 * 60_000L) {
            alerted = true
            nm.notify(2, build("agent_alert", n).setAutoCancel(true).build())
        }
    }

    companion object {
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, KeepAliveService::class.java)) }
                .onFailure { Agent.log("Could not start keep-alive service: ${it.message}") }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            KeepAliveService.start(context)
        }
    }
}
