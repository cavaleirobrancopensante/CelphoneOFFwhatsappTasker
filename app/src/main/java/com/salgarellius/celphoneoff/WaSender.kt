package com.salgarellius.celphoneoff

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.URLEncoder

/** Delivers a reply from the Nokia into WhatsApp. */
object WaSender {
    private val mutex = Mutex()

    private val SEND_IDS = listOf("$WHATSAPP:id/send", "$WHATSAPP:id/send_btn")
    private val ENTRY_IDS = listOf("$WHATSAPP:id/entry")
    private val SEARCH_IDS = listOf(
        "$WHATSAPP:id/menuitem_search",
        "$WHATSAPP:id/my_search_bar",
        "$WHATSAPP:id/search_bar",
        "$WHATSAPP:id/menuitem_search_bar",
    )
    private val CONFIRM_IDS = listOf("android:id/button1")

    suspend fun send(ctx: Context, cfg: Config, cmd: OutgoingCommand): SendResult = mutex.withLock {
        if (cmd.text.isBlank() && cmd.files.isEmpty()) return SendResult(false, "the reply was empty")

        // 1. Text only, and WhatsApp still shows a notification for this chat: reply from it.
        //    This works with the screen off and needs no screen automation.
        if (cmd.files.isEmpty()) {
            ReplyActions.get(cmd.chat)?.let { action ->
                if (replyViaNotification(ctx, action, cmd.text)) return SendResult(true, "quick reply")
                ReplyActions.remove(cmd.chat)
            }
        }

        // 2. Otherwise drive WhatsApp's screen.
        val svc = WaAccessibilityService.instance
            ?: return SendResult(false, "Accessibility for CelphoneOFF is off on the A15")
        if (!Settings.canDrawOverlays(ctx)) {
            return SendResult(false, "'Display over other apps' is off for CelphoneOFF on the A15")
        }
        val keyguard = ctx.getSystemService(KeyguardManager::class.java)
        if (keyguard.isDeviceSecure) {
            return SendResult(false, "the A15 has a PIN/password lock, so the screen can't be used")
        }

        val number = ContactResolver.numberFor(ctx, cmd.chat, cfg.countryCode)
        val wake = wakeScreen(ctx)
        try {
            delay(800)
            return if (number != null) sendToNumber(ctx, svc, number, cmd) else sendBySearch(ctx, svc, cmd)
        } catch (e: Exception) {
            return SendResult(false, "error: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try { svc.finishAndSleep() } catch (_: Exception) {}
            try { if (wake.isHeld) wake.release() } catch (_: Exception) {}
        }
    }

    private fun replyViaNotification(ctx: Context, action: Notification.Action, text: String): Boolean = try {
        val inputs = action.remoteInputs ?: emptyArray()
        val results = Bundle()
        inputs.forEach { results.putCharSequence(it.resultKey, text) }
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs, intent, results)
        action.actionIntent.send(ctx, 0, intent)
        true
    } catch (e: Exception) {
        RelayLog.add("Quick reply failed, trying the screen instead: ${e.javaClass.simpleName}")
        false
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen(ctx: Context): PowerManager.WakeLock {
        val pm = ctx.getSystemService(PowerManager::class.java)
        val lock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "celphoneoff:send",
        )
        lock.acquire(90_000)
        return lock
    }

    // ---- To a contact with a phone number ----------------------------------------------

    private suspend fun sendToNumber(ctx: Context, svc: WaAccessibilityService, number: String, cmd: OutgoingCommand): SendResult {
        var captionUsed = false
        for ((i, f) in cmd.files.withIndex()) {
            val caption = if (i == 0 && cmd.text.isNotBlank() && isImage(f)) cmd.text else null
            if (caption != null) captionUsed = true
            val intent = shareIntent(ctx, f, caption).putExtra("jid", "$number@s.whatsapp.net")
            ctx.startActivity(intent)
            if (!pressSend(svc)) return SendResult(false, "WhatsApp did not show the Send button for ${f.name}")
            delay(2500)
        }
        if (cmd.text.isNotBlank() && !captionUsed) {
            val url = "https://api.whatsapp.com/send?phone=$number&text=" + URLEncoder.encode(cmd.text, "UTF-8")
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .setPackage(WHATSAPP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ctx.startActivity(intent)
            if (!pressSend(svc)) return SendResult(false, "WhatsApp did not open the chat for $number")
        }
        return SendResult(true, "screen, by number")
    }

    // ---- To a group, or a name not in Contacts ---------------------------------------

    private suspend fun sendBySearch(ctx: Context, svc: WaAccessibilityService, cmd: OutgoingCommand): SendResult {
        if (cmd.files.isNotEmpty()) {
            for ((i, f) in cmd.files.withIndex()) {
                val caption = if (i == 0 && cmd.text.isNotBlank() && isImage(f)) cmd.text else null
                ctx.startActivity(shareIntent(ctx, f, caption))
                // WhatsApp shows its "Send to" list: search for the chat and pick it.
                if (!pickChatInList(svc, cmd.chat)) return SendResult(false, "could not find '${cmd.chat}' in WhatsApp")
                svc.waitFor(5000) { svc.byIds(it, SEND_IDS) }?.let { svc.click(it) }
                if (!pressSend(svc)) return SendResult(false, "WhatsApp did not show the Send button for ${f.name}")
                delay(2500)
            }
            if (cmd.text.isBlank() || cmd.files.any { isImage(it) }) return SendResult(true, "screen, by search")
        }

        val launch = ctx.packageManager.getLaunchIntentForPackage(WHATSAPP)
            ?: return SendResult(false, "WhatsApp is not installed")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(launch)
        if (!pickChatInList(svc, cmd.chat)) return SendResult(false, "could not find '${cmd.chat}' in WhatsApp")

        val entry = svc.waitFor(8000) { svc.byIds(it, ENTRY_IDS) ?: svc.firstEditable(it) }
            ?: return SendResult(false, "could not find the message box")
        if (!svc.setText(entry, cmd.text)) return SendResult(false, "could not type the message")
        delay(500)
        if (!pressSend(svc)) return SendResult(false, "could not press Send")
        return SendResult(true, "screen, by search")
    }

    /** Opens WhatsApp's search, types the chat name and taps the matching result. */
    private suspend fun pickChatInList(svc: WaAccessibilityService, chat: String): Boolean {
        val searchButton = svc.waitFor(10_000) { r ->
            svc.byIds(r, SEARCH_IDS) ?: svc.byDescription(r, listOf("Search", "Pesquisar"))
        } ?: return false
        svc.click(searchButton)
        delay(800)
        val box = svc.waitFor(5000) { svc.firstEditable(it) } ?: return false
        svc.setText(box, chat)
        delay(1500)
        val result = svc.waitFor(6000) { r -> svc.byExactText(r, chat) } ?: return false
        return svc.click(result)
    }

    /** Waits for WhatsApp's Send button (or a "Send" confirmation) and taps it. */
    private suspend fun pressSend(svc: WaAccessibilityService): Boolean {
        val node = svc.waitFor(12_000) { r ->
            svc.byIds(r, SEND_IDS)
                ?: svc.byIds(r, CONFIRM_IDS)
                ?: svc.byDescription(r, listOf("Send", "Enviar"))
        } ?: return false
        val ok = svc.click(node)
        delay(1200)
        // Some file types ask "Send to X?" after the first tap.
        svc.root()?.let { r -> svc.byIds(r, CONFIRM_IDS)?.let { svc.click(it) } }
        return ok
    }

    private fun shareIntent(ctx: Context, f: File, caption: String?): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        return Intent(Intent.ACTION_SEND)
            .setType(Mailer.mimeFor(f))
            .setPackage(WHATSAPP)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .apply { if (caption != null) putExtra(Intent.EXTRA_TEXT, caption) }
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }

    private fun isImage(f: File) = Mailer.mimeFor(f).startsWith("image/")
}

/** Turns a WhatsApp chat name into a phone number, using the A15's contacts. */
object ContactResolver {
    private val PHONE_LIKE = Regex("""^\+?[\d\s\-()]{7,}$""")

    fun numberFor(ctx: Context, chat: String, countryCode: String): String? {
        val name = chat.trim()
        if (PHONE_LIKE.matches(name)) return normalize(name, countryCode)
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} = ? COLLATE NOCASE",
            arrayOf(name),
            null,
        )?.use { c ->
            if (c.moveToFirst()) return normalize(c.getString(0), countryCode)
        }
        return null
    }

    fun normalize(raw: String, countryCode: String): String {
        val d = raw.filter { it.isDigit() || it == '+' }
        return when {
            d.startsWith("+") -> d.drop(1)
            d.startsWith("00") -> d.drop(2)
            d.startsWith("0") -> countryCode + d.drop(1)
            else -> d
        }
    }
}
