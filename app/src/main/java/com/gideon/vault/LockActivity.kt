package com.gideon.vault

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.gideon.vault.Ui.dp
import java.util.concurrent.Executors

/**
 * Entry point. Sets the vault up on first run, unlocks it after that, and receives files shared from other apps.
 * With EXTRA_CHANGE_PATTERN it only sets a new pattern on an unlocked vault.
 */
class LockActivity : Activity() {
    companion object {
        const val EXTRA_CHANGE_PATTERN = "change_pattern"
        const val MIN_DOTS = 4
    }

    private val work = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var bioTried = false
    private var busy = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Ui.secure(this)
        window.decorView.setBackgroundColor(Ui.BG)
        when {
            intent.getBooleanExtra(EXTRA_CHANGE_PATTERN, false) -> drawNewPattern(changing = true)
            !Vault.isSetUp -> drawNewPattern(changing = false)
            Vault.isUnlocked -> openVault()
            else -> showUnlock()
        }
    }

    override fun onStart() {
        super.onStart()
        if (intent.getBooleanExtra(EXTRA_CHANGE_PATTERN, false) && !Vault.isUnlocked) finish()
    }

    override fun onResume() {
        super.onResume()
        if (Vault.isSetUp && !Vault.isUnlocked && !bioTried && Vault.bioEnabled && !intent.getBooleanExtra(EXTRA_CHANGE_PATTERN, false)) {
            bioTried = true
            main.postDelayed({ tryBio() }, 250)
        }
    }

    private fun page(title: String, sub: String?, vararg views: View): TextView {
        val col = Ui.column(this, 24)
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.addView(Ui.gap(this, 40))
        col.addView(Ui.text(this, title, 22f, bold = true).apply { gravity = Gravity.CENTER })
        col.addView(Ui.gap(this, 8))
        val status = Ui.text(this, sub ?: "", 15f, Ui.DIM).apply { gravity = Gravity.CENTER }
        col.addView(status)
        col.addView(Ui.gap(this, 24))
        for (v in views) col.addView(v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        setContentView(ScrollView(this).apply { addView(col); isFillViewport = true })
        return status
    }

    // ---- unlock ----

    private fun showUnlock() {
        val pad = PatternView(this).apply { hidePath = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("hidePath", false) }
        val views = mutableListOf<View>(pad)
        if (Vault.bioEnabled) views += Ui.flatButton(this, "Use fingerprint") { tryBio() }
        views += Ui.flatButton(this, "Forgot pattern?") { showRecovery() }
        val status = page("Vault", "Draw your pattern", *views.toTypedArray())
        showLockout(status, pad)
        pad.onDone = done@{ dots ->
            if (busy) return@done
            if (dots.size < MIN_DOTS) { pad.showError(); return@done }
            busy = true
            pad.isEnabled = false
            status.text = "Checking"
            work.execute {
                val result = runCatching { Vault.unlockWithPattern(dots) }
                main.post {
                    busy = false
                    pad.isEnabled = true
                    val e = result.exceptionOrNull()
                    when {
                        result.getOrNull() == true -> openVault()
                        e is LockedOut -> { pad.clear(); showLockout(status, pad) }
                        e != null -> { pad.clear(); status.text = "Couldn't unlock: ${e.message}" }
                        else -> {
                            pad.showError()
                            val left = Vault.triesLeft()
                            status.text = if (left > 0) "Wrong pattern. $left tries left." else "Wrong pattern."
                            showLockout(status, pad)
                        }
                    }
                }
            }
        }
    }

    private fun showLockout(status: TextView, pad: View) {
        val left = Vault.lockoutLeft()
        if (left <= 0) { pad.isEnabled = true; return }
        pad.isEnabled = false
        status.text = "Too many wrong tries. Try again in ${Ui.wait(left)}."
        main.postDelayed({
            if (Vault.lockoutLeft() > 0) showLockout(status, pad) else { pad.isEnabled = true; status.text = "Draw your pattern" }
        }, 1000)
    }

    private fun tryBio() {
        if (!Vault.bioEnabled || Vault.lockoutLeft() > 0) return
        val cipher = try {
            Keys.bioDecryptCipher(Vault.bioIv())
        } catch (e: KeyPermanentlyInvalidatedException) {
            Vault.disableBio()
            Ui.dialog(this).setMessage("Fingerprint unlock was turned off because the fingerprints on this phone changed. Unlock with your pattern, then turn it back on under More.")
                .setPositiveButton("OK") { _, _ -> showUnlock() }.show()
            return
        }
        Bio.prompt(this, "Unlock Vault", cipher, onOk = { c ->
            runCatching { Vault.unlockWithBio(c) }.onSuccess { openVault() }.onFailure {
                Ui.dialog(this).setMessage("Fingerprint unlock failed. Use your pattern.").setPositiveButton("OK", null).show()
            }
        }, onFail = { msg -> if (msg != null) Ui.dialog(this).setMessage(msg).setPositiveButton("OK", null).show() })
    }

    // ---- master password ----

    private fun showRecovery() {
        val pw = Ui.password(this, "Master password")
        lateinit var status: TextView
        val go = Ui.button(this, "Unlock", primary = true) {
            if (busy) return@button
            val left = Vault.lockoutLeft()
            if (left > 0) { status.text = "Too many wrong tries. Try again in ${Ui.wait(left)}."; return@button }
            busy = true
            status.text = "Checking"
            val chars = pw.text.toString().toCharArray()
            work.execute {
                val ok = runCatching { Vault.unlockWithPassword(chars) }
                chars.fill(' ')
                main.post {
                    busy = false
                    when {
                        ok.getOrNull() == true -> drawNewPattern(changing = true, afterRecovery = true)
                        ok.exceptionOrNull() is LockedOut -> status.text = "Too many wrong tries. Try again in ${Ui.wait(Vault.lockoutLeft())}."
                        else -> status.text = "Wrong master password."
                    }
                }
            }
        }
        status = page("Forgot pattern", "Enter your master password, then set a new pattern.", pw, go,
            Ui.flatButton(this, "Back to pattern") { showUnlock() })
    }

    // ---- new pattern (first run, recovery or change) ----

    private fun drawNewPattern(changing: Boolean, afterRecovery: Boolean = false) {
        val pad = PatternView(this)
        val title = if (changing) "New pattern" else "Set up Vault"
        val status = page(title, "Draw a pattern that joins at least $MIN_DOTS dots. Use a different one from your lock screen.", pad)
        var first: List<Int>? = null
        pad.onDone = done@{ dots ->
            if (dots.size < MIN_DOTS) {
                pad.showError(); status.text = "Join at least $MIN_DOTS dots."; return@done
            }
            val f = first
            if (f == null) {
                first = dots
                main.postDelayed({ pad.clear() }, 300)
                status.text = "Draw it again to confirm."
            } else if (f != dots) {
                first = null
                pad.showError()
                status.text = "The patterns didn't match. Draw a new one."
            } else if (!changing) {
                setPassword(dots)
            } else {
                pad.isEnabled = false
                status.text = "Saving"
                work.execute {
                    val r = runCatching { Vault.writePattern(dots) }
                    main.post {
                        if (r.isFailure) { status.text = "Couldn't save the pattern: ${r.exceptionOrNull()?.message}"; pad.isEnabled = true; pad.clear() }
                        else if (afterRecovery) openVault()
                        else { setResult(RESULT_OK); finish() }
                    }
                }
            }
        }
    }

    private fun setPassword(pattern: List<Int>) {
        val p1 = Ui.password(this, "Master password")
        val p2 = Ui.password(this, "Type it again")
        lateinit var status: TextView
        val go = Ui.button(this, "Create vault", primary = true) {
            val a = p1.text.toString()
            when {
                a.length < 8 -> status.text = "Use at least 8 characters."
                a != p2.text.toString() -> status.text = "The two passwords don't match."
                else -> {
                    status.text = "Creating your vault"
                    val chars = a.toCharArray()
                    work.execute {
                        val r = runCatching { Vault.setUp(pattern, chars) }
                        chars.fill(' ')
                        main.post {
                            if (r.isFailure) status.text = "Couldn't create the vault: ${r.exceptionOrNull()?.message}"
                            else offerBio()
                        }
                    }
                }
            }
        }
        status = page("Master password",
            "This opens the vault if you forget your pattern. Write it down somewhere other than this phone since nobody can reset it for you.",
            p1, p2, go)
    }

    private fun offerBio() {
        if (!Bio.available(this)) { openVault(); return }
        page("Fingerprint", "Unlock with your fingerprint as well as the pattern?",
            Ui.button(this, "Use fingerprint", primary = true) {
                Bio.prompt(this, "Confirm fingerprint", Keys.newBioEncryptCipher(), onOk = { c ->
                    Vault.enableBio(c); openVault()
                }, onFail = { msg -> if (msg != null) Ui.dialog(this).setMessage(msg).setPositiveButton("OK", null).show() })
            },
            Ui.flatButton(this, "Not now") { openVault() })
    }

    private fun openVault() {
        val fwd = Intent(intent).setClass(this, MainActivity::class.java)
        fwd.removeExtra(EXTRA_CHANGE_PATTERN)
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            fwd.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            fwd.action = Intent.ACTION_MAIN
        }
        fwd.flags = (fwd.flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()) or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        startActivity(fwd)
        finish()
    }
}
