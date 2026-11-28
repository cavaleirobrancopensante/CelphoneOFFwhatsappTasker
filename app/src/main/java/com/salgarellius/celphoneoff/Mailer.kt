package com.salgarellius.celphoneoff

import android.content.Context
import java.io.File
import java.util.Properties
import javax.activation.DataHandler
import javax.activation.FileDataSource
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart
import javax.mail.search.AndTerm
import javax.mail.search.FlagTerm
import javax.mail.search.FromStringTerm

/** Sends emails to the Nokia through the relay Gmail account. */
object Mailer {
    private fun session(): Session {
        val p = Properties().apply {
            put("mail.smtp.host", "smtp.gmail.com")
            put("mail.smtp.port", "587")
            put("mail.smtp.auth", "true")
            put("mail.smtp.starttls.enable", "true")
            put("mail.smtp.connectiontimeout", "20000")
            put("mail.smtp.timeout", "60000")
        }
        return Session.getInstance(p)
    }

    fun send(cfg: Config, subject: String, body: String, files: List<File>) {
        val msg = MimeMessage(session())
        msg.setFrom(InternetAddress(cfg.relayEmail, "WhatsApp relay"))
        msg.setRecipients(Message.RecipientType.TO, InternetAddress.parse(cfg.nokiaEmail))
        msg.setSubject(subject, "UTF-8")
        if (files.isEmpty()) {
            msg.setText(body, "UTF-8")
        } else {
            val mp = MimeMultipart()
            mp.addBodyPart(MimeBodyPart().apply { setText(body, "UTF-8") })
            for (f in files) {
                mp.addBodyPart(MimeBodyPart().apply {
                    dataHandler = DataHandler(TypedFileSource(f, mimeFor(f)))
                    fileName = f.name
                    disposition = Part.ATTACHMENT
                })
            }
            msg.setContent(mp)
        }
        Transport.send(msg, cfg.relayEmail, cfg.relayPassword)
    }

    fun mimeFor(f: File): String = when (f.extension.lowercase()) {
        "ogg", "opus" -> "audio/ogg"
        "m4a", "aac" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "amr" -> "audio/amr"
        "3gp", "3gpp" -> "audio/3gpp"
        "wav" -> "audio/wav"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "mp4" -> "video/mp4"
        else -> "application/octet-stream"
    }

    private class TypedFileSource(file: File, private val type: String) : FileDataSource(file) {
        override fun getContentType(): String = type
    }
}

/** Checks the relay inbox for replies from the Nokia. */
object Inbox {
    private val PREFIX = Regex("""^\s*((re|fw|fwd|aw|res|enc|tr|sv|r)\s*:\s*)+""", RegexOption.IGNORE_CASE)
    private val WROTE = Regex("""^\s*(on .*wrote:?|.*escreveu:?|em .*escreveu:?)\s*$""", RegexOption.IGNORE_CASE)

    fun poll(ctx: Context, cfg: Config): List<OutgoingCommand> {
        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.connectiontimeout", "20000")
            put("mail.imaps.timeout", "60000")
        }
        val store = Session.getInstance(props).getStore("imaps")
        store.connect("imap.gmail.com", 993, cfg.relayEmail, cfg.relayPassword)
        val result = mutableListOf<OutgoingCommand>()
        try {
            val inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_WRITE)
            try {
                val term = AndTerm(FlagTerm(Flags(Flags.Flag.SEEN), false), FromStringTerm(cfg.nokiaEmail))
                for (m in inbox.search(term)) {
                    try {
                        parse(ctx, m)?.let { result += it }
                    } catch (e: Exception) {
                        RelayLog.add("Could not read an email: ${e.message}")
                    }
                    m.setFlag(Flags.Flag.SEEN, true)
                }
            } finally {
                inbox.close(false)
            }
        } finally {
            store.close()
        }
        return result
    }

    fun chatFromSubject(subject: String): String? {
        val s = subject.replace(PREFIX, "").trim()
        if (!s.startsWith("WA", ignoreCase = true)) return null
        val rest = s.drop(2).trimStart(':', ' ', '-').trim()
        return rest.ifBlank { null }
    }

    fun cleanReply(text: String): String {
        val kept = mutableListOf<String>()
        for (line in text.replace("\r", "").lines()) {
            if (line.contains("Reply above this line", ignoreCase = true)) break
            if (WROTE.matches(line)) break
            if (line.trim().startsWith("-----")) break
            if (line.trim().startsWith("Sent from", ignoreCase = true)) break
            if (line.trimStart().startsWith(">")) continue
            kept += line
        }
        return kept.joinToString("\n").trim()
    }

    private fun parse(ctx: Context, m: Message): OutgoingCommand? {
        val subject = m.subject ?: ""
        val chat = chatFromSubject(subject)
        if (chat == null) {
            RelayLog.add("Ignored email without 'WA:' in the subject: $subject")
            return null
        }
        val plain = mutableListOf<String>()
        val html = mutableListOf<String>()
        val files = mutableListOf<File>()
        walk(ctx, m, plain, html, files)
        val raw = plain.firstOrNull() ?: html.firstOrNull()?.let { stripHtml(it) } ?: ""
        return OutgoingCommand(chat, cleanReply(raw), files)
    }

    private fun walk(ctx: Context, part: Part, plain: MutableList<String>, html: MutableList<String>, files: MutableList<File>) {
        val disposition = part.disposition
        val name = part.fileName
        when {
            part.isMimeType("multipart/*") -> {
                val mp = part.content as Multipart
                for (i in 0 until mp.count) walk(ctx, mp.getBodyPart(i), plain, html, files)
            }
            disposition.equals(Part.ATTACHMENT, ignoreCase = true) ||
                (name != null && !part.isMimeType("text/*")) -> {
                val dir = File(ctx.cacheDir, "out").apply { mkdirs() }
                val safe = (name ?: "file").replace(Regex("[^A-Za-z0-9._-]"), "_")
                val f = File(dir, "${System.currentTimeMillis()}_$safe")
                part.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
                files += f
            }
            part.isMimeType("text/plain") -> plain += part.content.toString()
            part.isMimeType("text/html") -> html += part.content.toString()
        }
    }

    private fun stripHtml(s: String): String = s
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</p>"), "\n")
        .replace(Regex("(?is)<blockquote.*?</blockquote>"), "")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}
