package com.salgarellius.celphoneoff

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** Everything the user sets on the settings screen. */
data class Config(
    val relayEmail: String,
    val relayPassword: String,
    val nokiaEmail: String,
    val countryCode: String,
    val pollSeconds: Int,
    val batchSeconds: Int,
    val allowedGroups: Set<String>,
    val voiceFormat: String,
    val enabled: Boolean,
) {
    val isComplete: Boolean
        get() = relayEmail.isNotBlank() && relayPassword.isNotBlank() && nokiaEmail.isNotBlank()

    fun groupAllowed(name: String): Boolean =
        allowedGroups.any { it.equals(name.trim(), ignoreCase = true) }
}

object Prefs {
    const val VOICE_OGG = "ogg"
    const val VOICE_M4A = "m4a"
    const val VOICE_BOTH = "both"

    private fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("relay", Context.MODE_PRIVATE)

    fun load(ctx: Context): Config {
        val p = sp(ctx)
        return Config(
            relayEmail = p.getString("relayEmail", "")!!.trim(),
            relayPassword = p.getString("relayPassword", "")!!.replace(" ", ""),
            nokiaEmail = p.getString("nokiaEmail", "")!!.trim(),
            countryCode = p.getString("countryCode", "353")!!.trim().trimStart('+'),
            pollSeconds = p.getInt("pollSeconds", 60),
            batchSeconds = p.getInt("batchSeconds", 20),
            allowedGroups = p.getStringSet("allowedGroups", emptySet())!!.toSet(),
            voiceFormat = p.getString("voiceFormat", VOICE_BOTH)!!,
            enabled = p.getBoolean("enabled", false),
        )
    }

    fun save(ctx: Context, c: Config) {
        sp(ctx).edit()
            .putString("relayEmail", c.relayEmail)
            .putString("relayPassword", c.relayPassword)
            .putString("nokiaEmail", c.nokiaEmail)
            .putString("countryCode", c.countryCode)
            .putInt("pollSeconds", c.pollSeconds)
            .putInt("batchSeconds", c.batchSeconds)
            .putStringSet("allowedGroups", c.allowedGroups)
            .putString("voiceFormat", c.voiceFormat)
            .putBoolean("enabled", c.enabled)
            .apply()
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("enabled", on).apply()
    }

    /** Group chats seen in notifications, so they can be ticked on the settings screen. */
    fun knownGroups(ctx: Context): Set<String> =
        sp(ctx).getStringSet("knownGroups", emptySet())!!.toSet()

    @Synchronized
    fun addKnownGroup(ctx: Context, name: String) {
        val current = knownGroups(ctx)
        if (current.any { it.equals(name, ignoreCase = true) }) return
        sp(ctx).edit().putStringSet("knownGroups", current + name).apply()
    }

    /** Most recent chats first, used for the LIST command. */
    fun recentChats(ctx: Context): List<String> =
        sp(ctx).getString("recentChats", "")!!.split("\n").filter { it.isNotBlank() }

    @Synchronized
    fun addRecentChat(ctx: Context, name: String) {
        val list = recentChats(ctx).filterNot { it.equals(name, ignoreCase = true) }
        val updated = (listOf(name) + list).take(40)
        sp(ctx).edit().putString("recentChats", updated.joinToString("\n")).apply()
    }
}

/** Remembers which WhatsApp messages were already forwarded, so nothing is sent twice. */
object SeenStore {
    private var cache: LinkedHashSet<String>? = null

    @Synchronized
    fun markIfNew(ctx: Context, key: String): Boolean {
        val set = load(ctx)
        if (!set.add(key)) return false
        while (set.size > 1500) {
            val it = set.iterator()
            it.next()
            it.remove()
        }
        File(ctx.filesDir, "seen.txt").writeText(set.joinToString("\n"))
        return true
    }

    private fun load(ctx: Context): LinkedHashSet<String> {
        cache?.let { return it }
        val set = LinkedHashSet<String>()
        val f = File(ctx.filesDir, "seen.txt")
        if (f.exists()) f.readLines().filter { it.isNotBlank() }.forEach { set.add(it) }
        cache = set
        return set
    }
}
