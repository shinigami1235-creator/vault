package com.gideon.vault

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.gideon.vault.Ui.dp
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private companion object {
        const val REQ_ADD = 1
        const val REQ_SAVE = 2
        const val REQ_EXPORT_ALL = 3
        const val REQ_DELETE_ORIGINALS = 4
        const val UPDATE_EVERY_MS = 6 * 60 * 60 * 1000L
    }

    private val work = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var filter = "All"
    private val shown = mutableListOf<Entry>()
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var summary: TextView
    private lateinit var chips: LinearLayout
    private lateinit var banner: LinearLayout
    private var saving: Entry? = null
    private var notRemoved = 0
    private var release: Updater.Release? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (!Vault.isUnlocked) { toLock(); return }
        Ui.secure(this)
        Vault.cleanTemp()
        buildUi()
        handleShare(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        handleShare(i)
    }

    override fun onStart() {
        super.onStart()
        if (!Vault.isUnlocked) toLock()
    }

    override fun onStop() {
        super.onStop()
        // the vault has just locked if the app left the screen, so blank the list and never show it again
        if (!Vault.isUnlocked) findViewById<View>(android.R.id.content)?.visibility = View.INVISIBLE
    }

    override fun onResume() {
        super.onResume()
        if (!Vault.isUnlocked) return
        refresh()
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("lastCheck", 0) > UPDATE_EVERY_MS) checkUpdate(quiet = true)
    }

    private fun toLock() {
        startActivity(Intent(this, LockActivity::class.java))
        finish()
    }

    // ---- layout ----

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }

        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(16), dp(8), dp(8))
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(Ui.text(this, "Vault", 24f, bold = true))
        summary = Ui.text(this, "", 13f, Ui.DIM)
        titles.addView(summary)
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Ui.button(this, "Add", primary = true) { pick() })
        bar.addView(Ui.flatButton(this, "Lock") { lockNow() })
        val more = Ui.flatButton(this, "More") {}
        more.setOnClickListener { showMore(more) }
        bar.addView(more)
        root.addView(bar)

        banner = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = Ui.rounded(Ui.CARD, dp(12).toFloat(), dp(1), Ui.ACCENT)
            setPadding(dp(16), dp(8), dp(8), dp(8))
        }
        root.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(16), dp(4), dp(16), dp(8))
        })

        chips = LinearLayout(this).apply { setPadding(dp(16), 0, dp(16), dp(8)) }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        val frame = android.widget.FrameLayout(this)
        list = ListView(this).apply {
            divider = null
            setPadding(dp(12), 0, dp(12), dp(24))
            clipToPadding = false
            adapter = rows
            setOnItemClickListener { _, _, pos, _ -> view(shown[pos]) }
            setOnItemLongClickListener { _, v, pos, _ -> showActions(shown[pos], v); true }
        }
        empty = Ui.text(this, "Nothing here yet. Tap Add or share files to Vault from your gallery.", 15f, Ui.DIM).apply {
            gravity = Gravity.CENTER
            setPadding(dp(40), 0, dp(40), dp(80))
        }
        frame.addView(list)
        frame.addView(empty, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun refresh() {
        val kinds = listOf("All") + listOf("Videos", "Photos", "Documents", "Audio", "Other").filter { k -> Vault.entries.any { it.kind == k } }
        if (filter !in kinds) filter = "All"
        chips.removeAllViews()
        for (k in kinds) {
            val on = k == filter
            chips.addView(Ui.text(this, k, 14f, if (on) Ui.BG else Ui.TEXT).apply {
                background = Ui.rounded(if (on) Ui.ACCENT else Ui.CARD, dp(16).toFloat())
                setPadding(dp(14), dp(7), dp(14), dp(7))
                setOnClickListener { filter = k; refresh() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        shown.clear()
        shown += Vault.entries.filter { filter == "All" || it.kind == filter }
        rows.notifyDataSetChanged()
        empty.visibility = if (Vault.entries.isEmpty()) View.VISIBLE else View.GONE
        val n = Vault.entries.size
        summary.text = if (n == 0) "Empty" else "$n ${if (n == 1) "file" else "files"}, ${Ui.size(Vault.entries.sumOf { it.size })}"
    }

    private val rows = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, convert: View?, parent: ViewGroup): View {
            val e = shown[p]
            val row = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.rounded(Ui.CARD, dp(12).toFloat())
                setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            val badge = Ui.text(this@MainActivity, e.badge, 11f, Ui.ACCENT, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.rounded(Ui.BG, dp(8).toFloat())
            }
            row.addView(badge, LinearLayout.LayoutParams(dp(46), dp(46)))
            val texts = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            texts.addView(Ui.text(this@MainActivity, e.name, 15f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
            texts.addView(Ui.text(this@MainActivity, Ui.size(e.size) + "  ·  " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(e.added)), 13f, Ui.DIM))
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return LinearLayout(this@MainActivity).apply {
                setPadding(0, 0, 0, dp(8))
                addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
    }

    // ---- progress ----

    private inner class Progress(title: String) {
        val label = Ui.text(this@MainActivity, title, 15f)
        val bar = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val dialog: AlertDialog = Ui.dialog(this@MainActivity).setView(Ui.column(this@MainActivity).apply {
            addView(label); addView(Ui.gap(this@MainActivity, 12)); addView(bar)
        }).setCancelable(false).show()
        fun set(text: String, pct: Int) = main.post { label.text = text; bar.progress = pct }
        fun close() = main.post { dialog.dismiss() }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---- adding files ----

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        Vault.leaveFor(Leave.PICKER) { startActivityForResult(i, REQ_ADD) }
    }

    @Suppress("DEPRECATION")
    private fun handleShare(i: Intent?) {
        if (i == null) return
        val uris = mutableListOf<Uri>()
        when (i.action) {
            Intent.ACTION_SEND -> {
                val u: Uri? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)
                u?.let { uris += it }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val l: List<Parcelable>? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                l?.forEach { (it as? Uri)?.let { u -> uris += u } }
            }
            else -> return
        }
        if (uris.isEmpty()) i.clipData?.let { c -> for (k in 0 until c.itemCount) c.getItemAt(k).uri?.let { uris += it } }
        intent = Intent(this, MainActivity::class.java)
        if (uris.isNotEmpty()) importAll(uris.distinct())
    }

    private fun importAll(uris: List<Uri>) {
        val p = Progress("Adding files")
        work.execute {
            val done = mutableListOf<Uri>()
            val failed = mutableListOf<String>()
            uris.forEachIndexed { n, u ->
                val label = "Adding ${n + 1} of ${uris.size}"
                p.set(label, 0)
                var total = -1L
                runCatching { contentResolver.openAssetFileDescriptor(u, "r")?.use { total = it.length } }
                try {
                    Vault.import(this, u) { bytes -> if (total > 0) p.set(label, (bytes * 100 / total).toInt()) }
                    done += u
                } catch (e: Exception) {
                    failed += (runCatching { Vault.nameAndMime(this, u).first }.getOrNull() ?: "a file") + ": " + (e.message ?: e.javaClass.simpleName)
                }
            }
            p.close()
            main.post {
                refresh()
                if (failed.isNotEmpty()) {
                    Ui.dialog(this).setTitle("${failed.size} couldn't be added").setMessage(failed.joinToString("\n"))
                        .setPositiveButton("OK") { _, _ -> if (done.isNotEmpty()) askRemoveOriginals(done) }.show()
                } else if (done.isNotEmpty()) askRemoveOriginals(done)
            }
        }
    }

    private fun askRemoveOriginals(uris: List<Uri>) {
        val n = uris.size
        Ui.dialog(this).setTitle("Remove the originals?")
            .setMessage("${if (n == 1) "The file is" else "All $n files are"} in the vault now. The originals are still in your gallery or folders. " +
                "Open one from the vault first if you want to check it. Android will ask you to confirm the delete.")
            .setPositiveButton("Remove originals") { _, _ -> removeOriginals(uris) }
            .setNegativeButton("Keep them", null).show()
    }

    private fun removeOriginals(uris: List<Uri>) {
        val media = mutableListOf<Uri>()
        var failed = 0
        for (u in uris) {
            val m = when {
                u.authority == MediaStore.AUTHORITY -> u
                DocumentsContract.isDocumentUri(this, u) && u.authority == "com.android.providers.media.documents" ->
                    runCatching { MediaStore.getMediaUri(this, u) }.getOrNull()
                else -> null
            }
            when {
                m != null -> media += m
                DocumentsContract.isDocumentUri(this, u) && runCatching { DocumentsContract.deleteDocument(contentResolver, u) }.getOrDefault(false) -> {}
                else -> failed++
            }
        }
        notRemoved = failed
        if (media.isNotEmpty()) {
            try {
                Vault.leaveFor(Leave.PICKER) {
                    startIntentSenderForResult(MediaStore.createDeleteRequest(contentResolver, media).intentSender, REQ_DELETE_ORIGINALS, null, 0, 0, 0)
                }
                return
            } catch (e: Exception) {
                notRemoved += media.size
            }
        }
        reportNotRemoved()
    }

    private fun reportNotRemoved() {
        if (notRemoved > 0) Ui.dialog(this).setMessage(
            "$notRemoved ${if (notRemoved == 1) "original" else "originals"} couldn't be removed from here. Delete ${if (notRemoved == 1) "it" else "them"} in the app you shared from."
        ).setPositiveButton("OK", null).show()
        notRemoved = 0
    }

    // ---- opening and file actions ----

    /** Videos, audio and photos open inside Vault. Anything else needs another app, after a warning. */
    private fun view(e: Entry) {
        if (!ViewerActivity.canView(e)) { openOutside(e); return }
        val list = shown.filter { ViewerActivity.canView(it) }
        startActivity(Intent(this, ViewerActivity::class.java)
            .putStringArrayListExtra(ViewerActivity.EXTRA_IDS, ArrayList(list.map { it.id }))
            .putExtra(ViewerActivity.EXTRA_INDEX, list.indexOf(e)))
    }

    private fun openOutside(e: Entry) {
        Ui.dialog(this).setTitle("Open in another app?")
            .setMessage("Vault can't lock or black out another app. Its screen and its preview in the recent apps list will show this file.")
            .setPositiveButton("Open") { _, _ -> open(e, choose = true) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun open(e: Entry, choose: Boolean) {
        val uri = try { VaultProvider.linkFor(e) } catch (ex: Exception) { toast("Couldn't open ${e.name}: ${ex.message}"); return }
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, e.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            Vault.leaveFor(Leave.PLAYER) { startActivity(if (choose) Intent.createChooser(i, "Open with") else i) }
        } catch (ex: ActivityNotFoundException) {
            toast("No app on this phone opens ${e.badge} files.")
        }
    }

    private fun showActions(e: Entry, anchor: View) {
        PopupMenu(this, anchor, Gravity.END).apply {
            menu.add("Share")
            menu.add("Restore to its folder")
            menu.add("Open in another app")
            menu.add("Rename")
            menu.add("Save a copy")
            menu.add("Delete from vault")
            setOnMenuItemClickListener {
                when (it.title) {
                    "Share" -> Sharing.share(this@MainActivity, e)
                    "Restore to its folder" -> restore(e)
                    "Open in another app" -> openOutside(e)
                    "Rename" -> rename(e)
                    "Save a copy" -> {
                        saving = e
                        Vault.leaveFor(Leave.PICKER) {
                            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(e.mime).putExtra(Intent.EXTRA_TITLE, e.name), REQ_SAVE)
                        }
                    }
                    "Delete from vault" -> Ui.dialog(this@MainActivity).setTitle("Delete ${e.name}?")
                        .setMessage("It will be gone from the vault and can't be recovered.")
                        .setPositiveButton("Delete") { _, _ -> Vault.delete(e); refresh() }
                        .setNegativeButton("Cancel", null).show()
                }
                true
            }
        }.show()
    }

    private fun restore(e: Entry) {
        val to = Restore.target(e)
        val msg = if (e.origin != null) "It goes back to $to and leaves Vault."
            else "Vault didn't record where this file came from since it was added before version 1.6. It goes to $to and leaves Vault."
        Ui.dialog(this).setTitle("Restore ${e.name}?").setMessage(msg)
            .setPositiveButton("Restore") { _, _ ->
                val p = Progress("Restoring ${e.name}")
                work.execute {
                    val r = runCatching { Restore.restore(this, e) { b -> p.set("Restoring ${e.name}", (b * 100 / maxOf(1, e.size)).toInt()) } }
                    p.close()
                    main.post {
                        refresh()
                        val folder = r.getOrNull()
                        toast(when {
                            folder == null -> "Couldn't restore ${e.name}: ${r.exceptionOrNull()?.message}"
                            folder == to -> "Restored to $folder."
                            else -> "Restored to $folder since Android doesn't let apps write to $to."
                        })
                    }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun rename(e: Entry) {
        val box = EditText(this).apply { setText(e.name); setTextColor(Ui.TEXT); setSelectAllOnFocus(true) }
        Ui.dialog(this).setTitle("Rename").setView(Ui.column(this, 16).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                val n = box.text.toString().trim()
                if (n.isNotEmpty()) { Vault.rename(e, n); refresh() }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun saveCopy(e: Entry, dest: Uri) {
        val p = Progress("Saving ${e.name}")
        work.execute {
            val r = runCatching {
                Vault.reader(e).use { rd ->
                    contentResolver.openOutputStream(dest, "w")!!.use { o -> rd.copyTo(o) { b -> p.set("Saving ${e.name}", (b * 100 / maxOf(1, rd.size)).toInt()) } }
                }
            }
            p.close()
            main.post { toast(if (r.isSuccess) "Saved a copy of ${e.name}." else "Couldn't save: ${r.exceptionOrNull()?.message}") }
        }
    }

    private fun exportAll(tree: Uri) {
        val items = Vault.entries.toList()
        val p = Progress("Exporting")
        work.execute {
            var failed = 0
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            items.forEachIndexed { n, e ->
                p.set("Exporting ${n + 1} of ${items.size}", n * 100 / maxOf(1, items.size))
                val ok = runCatching {
                    val dest = DocumentsContract.createDocument(contentResolver, parent, e.mime, e.name)!!
                    Vault.reader(e).use { rd -> contentResolver.openOutputStream(dest, "w")!!.use { rd.copyTo(it) } }
                }.isSuccess
                if (!ok) failed++
            }
            p.close()
            main.post {
                toast(if (failed == 0) "Exported ${items.size} files." else "Exported ${items.size - failed} files. $failed failed.")
            }
        }
    }

    @Deprecated("framework Activity result")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        when (req) {
            REQ_ADD -> if (res == RESULT_OK && data != null) {
                val uris = mutableListOf<Uri>()
                data.clipData?.let { c -> for (k in 0 until c.itemCount) uris += c.getItemAt(k).uri }
                if (uris.isEmpty()) data.data?.let { uris += it }
                if (uris.isNotEmpty()) importAll(uris)
            }
            REQ_SAVE -> { val e = saving; if (res == RESULT_OK && e != null) data?.data?.let { saveCopy(e, it) }; saving = null }
            REQ_EXPORT_ALL -> if (res == RESULT_OK) data?.data?.let { exportAll(it) }
            REQ_DELETE_ORIGINALS -> reportNotRemoved()
        }
    }

    // ---- menu ----

    private fun showMore(anchor: View) {
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        val hide = prefs.getBoolean("hidePath", false)
        PopupMenu(this, anchor, Gravity.END).apply {
            menu.add("Export all to a folder")
            menu.add("Change pattern")
            menu.add("Change master password")
            if (Bio.available(this@MainActivity)) menu.add(if (Vault.bioEnabled) "Turn off fingerprint" else "Turn on fingerprint")
            menu.add(if (hide) "Show pattern lines" else "Hide pattern lines")
            menu.add("Check for updates")
            setOnMenuItemClickListener {
                when (it.title) {
                    "Export all to a folder" -> if (Vault.entries.isEmpty()) toast("The vault is empty.")
                        else Vault.leaveFor(Leave.PICKER) { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_EXPORT_ALL) }
                    "Change pattern" -> startActivity(Intent(this@MainActivity, LockActivity::class.java).putExtra(LockActivity.EXTRA_CHANGE_PATTERN, true))
                    "Change master password" -> changePassword()
                    "Turn off fingerprint" -> { Vault.disableBio(); toast("Fingerprint unlock is off.") }
                    "Turn on fingerprint" -> Bio.prompt(this@MainActivity, "Confirm fingerprint", Keys.newBioEncryptCipher(),
                        onOk = { c -> Vault.enableBio(c); toast("Fingerprint unlock is on.") },
                        onFail = { msg -> if (msg != null) toast(msg) })
                    "Show pattern lines" -> prefs.edit().putBoolean("hidePath", false).apply()
                    "Hide pattern lines" -> prefs.edit().putBoolean("hidePath", true).apply()
                    "Check for updates" -> checkUpdate(quiet = false)
                }
                true
            }
        }.show()
    }

    private fun changePassword() {
        val p1 = Ui.password(this, "New master password")
        val p2 = Ui.password(this, "Type it again")
        val col = Ui.column(this, 16).apply { addView(p1); addView(Ui.gap(this@MainActivity, 10)); addView(p2) }
        val d = Ui.dialog(this).setTitle("Change master password").setView(col)
            .setPositiveButton("Save", null).setNegativeButton("Cancel", null).show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val a = p1.text.toString()
            when {
                a.length < 8 -> toast("Use at least 8 characters.")
                a != p2.text.toString() -> toast("The two passwords don't match.")
                else -> {
                    d.dismiss()
                    val chars = a.toCharArray()
                    work.execute {
                        val r = runCatching { Vault.writePassword(chars) }
                        chars.fill(' ')
                        main.post { toast(if (r.isSuccess) "Master password changed." else "Couldn't change it: ${r.exceptionOrNull()?.message}") }
                    }
                }
            }
        }
    }

    private fun lockNow() {
        Vault.lock()
        VaultProvider.revokeAll(this)
        toLock()
    }

    // ---- updates ----

    private fun checkUpdate(quiet: Boolean) {
        work.execute {
            val r = runCatching { Updater.check(this) }
            getSharedPreferences("ui", MODE_PRIVATE).edit().putLong("lastCheck", System.currentTimeMillis()).apply()
            main.post {
                val rel = r.getOrNull()
                when {
                    rel != null -> showBanner(rel)
                    quiet -> {}
                    r.isFailure -> toast("Couldn't check for updates: ${r.exceptionOrNull()?.message}")
                    else -> toast("You have the newest version (1.${Updater.currentCode(this)}).")
                }
            }
        }
    }

    private fun showBanner(r: Updater.Release) {
        release = r
        banner.removeAllViews()
        banner.addView(Ui.text(this, "Version 1.${r.code} is ready.", 15f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        banner.addView(Ui.button(this, "Update", primary = true) { startUpdate() })
        banner.visibility = View.VISIBLE
    }

    private fun startUpdate() {
        val r = release ?: return
        if (!packageManager.canRequestPackageInstalls()) {
            Ui.dialog(this).setMessage("Android needs your permission for Vault to install its own updates. Turn on \"Allow from this source\" on the next screen, then come back and tap Update again.")
                .setPositiveButton("Open settings") { _, _ ->
                    Vault.leaveFor(Leave.PICKER) { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                }.setNegativeButton("Cancel", null).show()
            return
        }
        val p = Progress("Downloading version 1.${r.code}")
        work.execute {
            val result = runCatching {
                val apk = Updater.download(this, r) { pct -> p.set("Downloading version 1.${r.code}", pct) }
                if (!Updater.sameSigner(this, apk)) { apk.delete(); throw SecurityException("The download isn't signed with this app's key and wasn't installed.") }
                Updater.install(this, apk)
            }
            p.close()
            main.post { result.exceptionOrNull()?.let { toast("Update failed: ${it.message}") } }
        }
    }
}
