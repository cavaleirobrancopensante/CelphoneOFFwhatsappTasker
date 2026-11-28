package com.salgarellius.celphoneoff

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Keeps running in the background and checks the relay inbox for replies from the Nokia. */
class RelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (loop?.isActive != true) loop = scope.launch { run() }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        RelayLog.add("Relay stopped")
        super.onDestroy()
    }

    private suspend fun run() {
        RelayLog.add("Relay started")
        while (scope.isActive) {
            val cfg = Prefs.load(this)
            if (cfg.enabled && cfg.isComplete) {
                try {
                    for (cmd in Inbox.poll(this, cfg)) handle(cfg, cmd)
                } catch (e: Exception) {
                    RelayLog.add("Mail check failed: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            delay(cfg.pollSeconds.coerceAtLeast(20) * 1000L)
        }
    }

    private suspend fun handle(cfg: Config, cmd: OutgoingCommand) {
        when {
            cmd.chat.equals("LIST", true) || cmd.chat == "?" -> {
                sendSafely(cfg, "WA: LIST", listText())
                RelayLog.add("Sent chat list to the Nokia")
            }
            cmd.chat.equals("Test", true) -> {
                sendSafely(cfg, "WA: Test", "$REPLY_MARKER\n\nThe relay got your reply:\n${cmd.text}\n" +
                    (if (cmd.files.isNotEmpty()) "Files: ${cmd.files.joinToString { it.name }}\n" else ""))
                RelayLog.add("Test reply received from the Nokia")
            }
            else -> {
                val result = WaSender.send(this, cfg, cmd)
                if (result.ok) {
                    RelayLog.add("Sent to ${cmd.chat} (${result.how})")
                } else {
                    RelayLog.add("Could not send to ${cmd.chat}: ${result.how}")
                    sendSafely(cfg, "WA: ${cmd.chat}",
                        "$REPLY_MARKER\n\nNOT DELIVERED to ${cmd.chat}: ${result.how}\n\nYour message was:\n${cmd.text}")
                }
            }
        }
    }

    private fun listText(): String {
        val chats = Prefs.recentChats(this)
        val cfg = Prefs.load(this)
        return buildString {
            append("Recent WhatsApp chats:\n")
            chats.forEach { append("- $it\n") }
            append("\nGroups forwarded to you:\n")
            if (cfg.allowedGroups.isEmpty()) append("(none)\n") else cfg.allowedGroups.forEach { append("- $it\n") }
            append("\nTo message someone, write a new email to this address with the subject\n")
            append("WA: <their WhatsApp name or phone number>\n")
            append("To answer a chat, just reply to its email.\n")
        }
    }

    private fun sendSafely(cfg: Config, subject: String, body: String) {
        try {
            Mailer.send(cfg, subject, body, emptyList())
        } catch (e: Exception) {
            RelayLog.add("Email failed: ${e.message}")
        }
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Relay running", NotificationManager.IMPORTANCE_MIN))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("CelphoneOFF relay is on")
            .setContentText("Forwarding WhatsApp to your Nokia")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    companion object {
        private const val CHANNEL = "relay"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, RelayService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, RelayService::class.java))
        }
    }
}

/** Restarts the relay after the phone reboots. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs.load(context).enabled) {
            RelayService.start(context)
        }
    }
}
