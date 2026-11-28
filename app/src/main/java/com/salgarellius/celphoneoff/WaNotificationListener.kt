package com.salgarellius.celphoneoff

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/**
 * Watches WhatsApp's notifications. This is the trigger for incoming messages:
 * WhatsApp gives the full message text here, and it works with the screen off.
 */
class WaNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        RelayLog.add("Notification access connected")
        // Mark what is already showing as seen, so old messages are not re-sent.
        try {
            activeNotifications?.forEach { handle(it, deliver = false) }
        } catch (e: Exception) {
            RelayLog.add("Could not read existing notifications: ${e.message}")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            handle(sbn, deliver = true)
        } catch (e: Exception) {
            RelayLog.add("Notification error: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun handle(sbn: StatusBarNotification, deliver: Boolean) {
        if (sbn.packageName !in WHATSAPP_PACKAGES) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return

        val extras = n.extras
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val rawTitle = (style?.conversationTitle ?: extras.getCharSequence(Notification.EXTRA_TITLE))
            ?.toString() ?: return
        val chat = cleanTitle(rawTitle)
        if (chat.isBlank() || chat.equals("WhatsApp", ignoreCase = true)) return
        val isGroup = style?.isGroupConversation ?: false

        n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }?.let { ReplyActions.put(chat, it) }
        Prefs.addRecentChat(this, chat)
        if (isGroup) Prefs.addKnownGroup(this, chat)

        val messages = mutableListOf<IncomingMessage>()
        if (style != null) {
            for (m in style.messages) {
                val person = m.person ?: continue // null means the message is yours
                val text = m.text?.toString() ?: continue
                val sender = person.name?.toString() ?: chat
                messages += IncomingMessage(chat, sender, text, isGroup, m.timestamp, kindOf(text))
            }
        } else {
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
            messages += IncomingMessage(chat, chat, text, false, sbn.postTime, kindOf(text))
        }

        val cfg = Prefs.load(this)
        for (msg in messages) {
            val key = "${msg.chat}|${msg.sender}|${msg.time}|${msg.text.hashCode()}"
            if (!SeenStore.markIfNew(this, key)) continue
            if (!deliver || !cfg.enabled || !cfg.isComplete) continue
            if (msg.isGroup && !cfg.groupAllowed(msg.chat)) continue
            Outbox.add(applicationContext, msg)
        }
    }

    companion object {
        private val COUNT_SUFFIX = Regex("""\s*\(\d+\s+\S+\)$""")

        fun cleanTitle(title: String): String = title.replace(COUNT_SUFFIX, "").trim()

        fun kindOf(text: String): Kind {
            val t = text.trim()
            return when {
                t.startsWith("🎤") || t.startsWith("🎵") -> Kind.VOICE
                t.startsWith("📷") -> Kind.PHOTO
                t.startsWith("🎥") || t.startsWith("📹") -> Kind.VIDEO
                t.startsWith("📄") || t.startsWith("📎") || t.startsWith("📍") || t.startsWith("👤") -> Kind.OTHER
                else -> Kind.TEXT
            }
        }
    }
}
