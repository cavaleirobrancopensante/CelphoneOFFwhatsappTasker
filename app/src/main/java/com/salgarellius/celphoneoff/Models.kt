package com.salgarellius.celphoneoff

import android.app.Notification
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

const val WHATSAPP = "com.whatsapp"
val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

/** First line of every email sent to the Nokia; anything below it in a reply is ignored. */
const val REPLY_MARKER = "--- Reply above this line to answer in WhatsApp ---"

enum class Kind { TEXT, VOICE, PHOTO, VIDEO, OTHER }

data class IncomingMessage(
    val chat: String,
    val sender: String,
    val text: String,
    val isGroup: Boolean,
    val time: Long,
    val kind: Kind,
)

data class OutgoingCommand(
    val chat: String,
    val text: String,
    val files: List<File>,
)

data class SendResult(val ok: Boolean, val how: String)

/** Quick-reply buttons from WhatsApp notifications, kept per chat. They work with the screen off. */
object ReplyActions {
    private val map = ConcurrentHashMap<String, Notification.Action>()
    private fun key(chat: String) = chat.trim().lowercase(Locale.ROOT)
    fun put(chat: String, action: Notification.Action) { map[key(chat)] = action }
    fun get(chat: String): Notification.Action? = map[key(chat)]
    fun remove(chat: String) { map.remove(key(chat)) }
}

/** Short log shown on the settings screen. */
object RelayLog {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.UK)

    @Synchronized
    fun add(msg: String) {
        Log.i("CelphoneOFF", msg)
        lines.addLast("${fmt.format(Date())}  $msg")
        while (lines.size > 300) lines.removeFirst()
    }

    @Synchronized
    fun recent(): String = lines.reversed().joinToString("\n")
}
