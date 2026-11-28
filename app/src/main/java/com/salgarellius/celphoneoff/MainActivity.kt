package com.salgarellius.celphoneoff

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat

/** Settings screen: permissions checklist, email accounts, groups to forward, and the log. */
class MainActivity : Activity() {
    private lateinit var relayEmail: EditText
    private lateinit var relayPassword: EditText
    private lateinit var nokiaEmail: EditText
    private lateinit var countryCode: EditText
    private lateinit var pollSeconds: EditText
    private lateinit var batchSeconds: EditText
    private lateinit var voiceGroup: RadioGroup
    private lateinit var statusBox: LinearLayout
    private lateinit var groupsBox: LinearLayout
    private lateinit var newGroup: EditText
    private lateinit var runningText: TextView
    private lateinit var logView: TextView
    private val groupChecks = mutableListOf<CheckBox>()
    private val voiceIds = mapOf(Prefs.VOICE_BOTH to 101, Prefs.VOICE_OGG to 102, Prefs.VOICE_M4A to 103)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        loadValues()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        refreshGroups()
        refreshLog()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
    }

    // ---- Layout ------------------------------------------------------------------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        root.addView(TextView(this).apply {
            text = "CelphoneOFF\nWhatsApp ⇄ email relay for the Nokia"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        })
        runningText = TextView(this).apply { setPadding(0, dp(8), 0, 0) }
        root.addView(runningText)

        heading(root, "1. Permissions")
        root.addView(note("Tap each red item and allow it. If Android blocks Accessibility or Notification access, open App info, tap ⋮ and choose 'Allow restricted settings'."))
        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(statusBox)

        heading(root, "2. Email accounts")
        relayEmail = field(root, "Relay Gmail (this phone signs in to it)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        relayPassword = field(root, "Relay Gmail app password (16 letters)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        nokiaEmail = field(root, "Nokia's email address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)

        heading(root, "3. Options")
        countryCode = field(root, "Country code for numbers starting with 0", InputType.TYPE_CLASS_NUMBER)
        pollSeconds = field(root, "Check for Nokia replies every … seconds", InputType.TYPE_CLASS_NUMBER)
        batchSeconds = field(root, "Collect messages for … seconds before emailing", InputType.TYPE_CLASS_NUMBER)
        root.addView(label("Voice notes are sent as"))
        voiceGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        listOf(
            Prefs.VOICE_BOTH to "Both .ogg and .m4a (test which the Nokia plays)",
            Prefs.VOICE_OGG to ".ogg only (original)",
            Prefs.VOICE_M4A to ".m4a only (converted)",
        ).forEach { (key, title) ->
            voiceGroup.addView(RadioButton(this).apply { id = voiceIds.getValue(key); text = title })
        }
        root.addView(voiceGroup)

        heading(root, "4. Groups to forward")
        root.addView(note("One-to-one chats are always forwarded. Groups appear here after their first notification; tick the ones you want."))
        groupsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(groupsBox)
        newGroup = field(root, "Add a group by its exact name", InputType.TYPE_CLASS_TEXT)
        root.addView(button("Add group") {
            val name = newGroup.text.toString().trim()
            if (name.isNotEmpty()) {
                Prefs.addKnownGroup(this, name)
                val cfg = Prefs.load(this)
                Prefs.save(this, cfg.copy(allowedGroups = cfg.allowedGroups + name))
                newGroup.setText("")
                refreshGroups()
            }
        })

        heading(root, "5. Run")
        root.addView(button("Save settings") { save(); toast("Saved") })
        root.addView(button("Send a test email to the Nokia") { testEmail() })
        root.addView(button("Start relay") {
            val cfg = save()
            if (!cfg.isComplete) {
                toast("Fill in both email addresses and the app password first")
            } else {
                Prefs.setEnabled(this, true)
                RelayService.start(this)
                refreshStatus()
            }
        })
        root.addView(button("Stop relay") {
            Prefs.setEnabled(this, false)
            RelayService.stop(this)
            refreshStatus()
        })

        heading(root, "Log")
        root.addView(button("Refresh log") { refreshLog() })
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        root.addView(logView)

        return ScrollView(this).apply { addView(root) }
    }

    private fun heading(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(20), 0, dp(6))
        })
    }

    private fun label(text: String) = TextView(this).apply { this.text = text; setPadding(0, dp(8), 0, 0) }

    private fun note(text: String) = TextView(this).apply { this.text = text; textSize = 13f; alpha = 0.8f }

    private fun field(parent: LinearLayout, hint: String, type: Int): EditText {
        parent.addView(label(hint))
        val e = EditText(this).apply { inputType = type; isSingleLine = true }
        parent.addView(e)
        return e
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
    }

    private fun toast(text: String) = runOnUiThread { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }

    // ---- Values ------------------------------------------------------------------------

    private fun loadValues() {
        val c = Prefs.load(this)
        relayEmail.setText(c.relayEmail)
        relayPassword.setText(c.relayPassword)
        nokiaEmail.setText(c.nokiaEmail)
        countryCode.setText(c.countryCode)
        pollSeconds.setText(c.pollSeconds.toString())
        batchSeconds.setText(c.batchSeconds.toString())
        voiceGroup.check(voiceIds[c.voiceFormat] ?: voiceIds.getValue(Prefs.VOICE_BOTH))
    }

    private fun save(): Config {
        val old = Prefs.load(this)
        val voice = voiceIds.entries.firstOrNull { it.value == voiceGroup.checkedRadioButtonId }?.key ?: Prefs.VOICE_BOTH
        val ticked = groupChecks.filter { it.isChecked }.map { it.text.toString() }.toSet()
        val cfg = old.copy(
            relayEmail = relayEmail.text.toString().trim(),
            relayPassword = relayPassword.text.toString().replace(" ", ""),
            nokiaEmail = nokiaEmail.text.toString().trim(),
            countryCode = countryCode.text.toString().trim().trimStart('+').ifBlank { "353" },
            pollSeconds = pollSeconds.text.toString().toIntOrNull()?.coerceIn(20, 3600) ?: 60,
            batchSeconds = batchSeconds.text.toString().toIntOrNull()?.coerceIn(0, 600) ?: 20,
            allowedGroups = ticked,
            voiceFormat = voice,
        )
        Prefs.save(this, cfg)
        return cfg
    }

    private fun testEmail() {
        val cfg = save()
        if (!cfg.isComplete) {
            toast("Fill in both email addresses and the app password first")
            return
        }
        toast("Sending…")
        Thread {
            try {
                Mailer.send(cfg, "WA: Test", "$REPLY_MARKER\n\nThis is a test from CelphoneOFF on the A15.\n" +
                    "Reply to this email from the Nokia with any text. When the relay is running, " +
                    "it will answer with what it received.", emptyList())
                RelayLog.add("Test email sent to ${cfg.nokiaEmail}")
                toast("Test email sent. Check the Nokia.")
            } catch (e: Exception) {
                RelayLog.add("Test email failed: ${e.javaClass.simpleName}: ${e.message}")
                toast("Failed: ${e.message}")
            }
            runOnUiThread { refreshLog() }
        }.start()
    }

    // ---- Status ------------------------------------------------------------------------

    private fun refreshStatus() {
        val cfg = Prefs.load(this)
        runningText.text = if (cfg.enabled) "Relay: ON" else "Relay: OFF"

        statusBox.removeAllViews()
        val pkg = Uri.parse("package:$packageName")
        val notifAccess = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        val accessibility = WaAccessibilityService.instance != null
        val files = MediaFinder.hasAccess()
        val overlay = Settings.canDrawOverlays(this)
        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val contacts = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val postNotifs = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val noPin = !getSystemService(KeyguardManager::class.java).isDeviceSecure

        statusRow("Notification access (reads incoming WhatsApp messages)", notifAccess) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        statusRow("Accessibility (types and sends your replies)", accessibility) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        statusRow("All files access (finds voice notes and photos)", files) {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg))
        }
        statusRow("Display over other apps (opens WhatsApp from the background)", overlay) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg))
        }
        statusRow("Battery: unrestricted (keeps the relay alive)", battery) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg))
        }
        statusRow("Contacts (matches chat names to phone numbers)", contacts) {
            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 1)
        }
        statusRow("Show notifications (the 'relay is on' notice)", postNotifs) {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        statusRow("Screen lock set to None or Swipe", noPin) {
            startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
        }
        statusRow("App info (for 'Allow restricted settings')", true) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
    }

    private fun statusRow(title: String, ok: Boolean, open: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        row.addView(TextView(this).apply {
            text = (if (ok) "✅ " else "❌ ") + title
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Button(this).apply {
            text = "Open"
            setOnClickListener {
                try { open() } catch (e: Exception) { toast("Could not open that screen: ${e.message}") }
            }
        })
        statusBox.addView(row)
    }

    private fun refreshGroups() {
        val cfg = Prefs.load(this)
        val names = (Prefs.knownGroups(this) + cfg.allowedGroups).sortedBy { it.lowercase() }
        groupsBox.removeAllViews()
        groupChecks.clear()
        if (names.isEmpty()) {
            groupsBox.addView(note("No groups seen yet."))
            return
        }
        for (name in names) {
            val cb = CheckBox(this).apply {
                text = name
                isChecked = cfg.groupAllowed(name)
                setOnCheckedChangeListener { _, _ -> save() }
            }
            groupChecks += cb
            groupsBox.addView(cb)
        }
    }

    private fun refreshLog() {
        logView.text = RelayLog.recent().ifBlank { "(nothing yet)" }
    }
}
