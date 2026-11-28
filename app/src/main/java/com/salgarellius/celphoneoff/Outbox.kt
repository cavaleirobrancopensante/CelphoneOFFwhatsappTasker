package com.salgarellius.celphoneoff

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Collects incoming WhatsApp messages for a few seconds per chat,
 * then sends them to the Nokia as one email (subject "WA: <chat>").
 */
object Outbox {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = mutableMapOf<String, MutableList<IncomingMessage>>()
    private val jobs = mutableMapOf<String, Job>()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.UK)

    @Synchronized
    fun add(ctx: Context, msg: IncomingMessage) {
        pending.getOrPut(msg.chat) { mutableListOf() }.add(msg)
        if (jobs[msg.chat]?.isActive == true) return
        val waitMs = Prefs.load(ctx).batchSeconds.coerceAtLeast(0) * 1000L
        jobs[msg.chat] = scope.launch {
            delay(waitMs)
            flush(ctx, msg.chat)
        }
    }

    @Synchronized
    private fun take(chat: String): List<IncomingMessage> {
        jobs.remove(chat)
        return pending.remove(chat) ?: emptyList()
    }

    private suspend fun flush(ctx: Context, chat: String) {
        val msgs = take(chat).sortedBy { it.time }
        if (msgs.isEmpty()) return
        val cfg = Prefs.load(ctx)

        val body = StringBuilder(REPLY_MARKER).append("\n\n")
        val files = mutableListOf<File>()
        for (m in msgs) {
            val who = if (m.isGroup) "${m.sender}: " else ""
            body.append("[${timeFmt.format(Date(m.time))}] $who${m.text}\n")
            try {
                when (m.kind) {
                    Kind.VOICE -> MediaFinder.find(Kind.VOICE, m.time)
                        ?.let { files += Media.prepareVoice(ctx, it, cfg.voiceFormat) }
                    Kind.PHOTO -> MediaFinder.find(Kind.PHOTO, m.time)
                        ?.let { src -> Media.shrinkImage(ctx, src)?.let { files += it } }
                    Kind.VIDEO -> body.append("   (video not forwarded, too big)\n")
                    else -> {}
                }
            } catch (e: Exception) {
                RelayLog.add("Media problem in $chat: ${e.message}")
            }
        }

        val subject = "WA: $chat"
        for (attempt in 1..3) {
            try {
                Mailer.send(cfg, subject, body.toString(), files)
                RelayLog.add("Emailed ${msgs.size} message(s) from $chat" +
                    if (files.isNotEmpty()) " with ${files.size} file(s)" else "")
                return
            } catch (e: Exception) {
                RelayLog.add("Email to Nokia failed (try $attempt): ${e.javaClass.simpleName}: ${e.message}")
                delay(30_000L * attempt)
            }
        }
    }
}
