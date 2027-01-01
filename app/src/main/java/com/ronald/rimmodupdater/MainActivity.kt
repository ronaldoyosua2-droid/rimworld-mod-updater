package com.ronald.rimmodupdater

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.coroutines.resume

/** Penanda: isi mod lokal sudah dibandingkan dan ternyata versi lama. */
private const val OUTDATED = "outdated"

class MainActivity : AppCompatActivity() {

    private lateinit var store: ModStore
    private val mods = mutableListOf<ModEntry>()
    private var busy = false

    /** Game yang sedang dipilih di panel samping. */
    private var game = Game.RIMWORLD
    /** Mod milik game yang sedang aktif. */
    private val visible: List<ModEntry> get() = mods.filter { it.game == game.key }

    /** Daftar file Workshop yang baru diambil (dipakai ulang supaya tidak download dua kali). */
    private val manifestCache = java.util.concurrent.ConcurrentHashMap<Long, List<ModFiles.RemoteFile>>()
    private var manifestCacheTime = 0L

    private lateinit var steamStatus: TextView
    private lateinit var summaryText: TextView
    private lateinit var updateAllButton: MaterialButton
    private lateinit var updateActiveButton: MaterialButton
    private lateinit var drawerOutput: TextView
    private lateinit var grepInput: EditText
    private lateinit var viewButton: TextView
    private var filterQuery = ""
    private val uiPrefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    /** Filter status: all / error / update / ok / new. */
    private var filterKind: String
        get() = (uiPrefs.getString("filterKind", "all") ?: "all").let { if (it == "hidden") "private" else it }
        set(v) = uiPrefs.edit().putString("filterKind", v).apply()
    /** Urutan: status / nameAsc / nameDesc / lastUpd / wsUpd / size / added. */
    private var sortMode: String
        get() = uiPrefs.getString("sortMode", "status") ?: "status"
        set(v) = uiPrefs.edit().putString("sortMode", v).apply()

    private fun kindOf(m: ModEntry) = when {
        isPrivateMod(m) -> "private"
        StatusKind.isFailed(m.status) -> "error"
        m.updateAvailable -> "update"
        StatusKind.isOk(m.status) -> "ok"
        else -> "other"
    }

    /** Mod tidak publik di Workshop: terbaca lewat akun (isPrivate) atau tanpa akses (status 🔒). */
    private fun isPrivateMod(m: ModEntry) = m.isPrivate || StatusKind.isHidden(m.status)

    private fun matchesKind(m: ModEntry, k: String) = when (k) {
        "all" -> true
        "private" -> isPrivateMod(m)
        "new" -> m.isNew
        "active" -> m.active == ActiveMods.ON
        "off" -> m.active == ActiveMods.OFF
        else -> kindOf(m) == k
    }

    private val kindLabels get() = listOf("all" to "ALL", "active" to "● ACTIVE", "off" to "○ OFF", "error" to "✗ ERROR", "update" to "!! UPDATE", "ok" to "✓ OK", "private" to "🔒 PRIVATE", "new" to "NEW")
    private val sortLabels get() = listOf(
        "status" to tr("status — merah dulu", "status — red first"),
        "active" to tr("aktif dulu", "active first"),
        "nameAsc" to "name A → Z",
        "nameDesc" to "name Z → A",
        "lastUpd" to tr("last update (app) — terbaru dulu", "last update (app) — newest first"),
        "wsUpd" to tr("workshop updated — terbaru dulu", "workshop updated — newest first"),
        "installed" to tr("installed — terbaru dulu", "installed — newest first"),
        "size" to tr("size — terbesar dulu", "size — largest first"),
        "added" to tr("baru ditambahkan — terbaru dulu", "recently added — newest first"),
    )
    private fun sortShort(m: String) = when (m) {
        "status" -> "status"; "active" -> "active"; "nameAsc" -> "name"; "nameDesc" -> "name ↓"; "lastUpd" -> "last upd"
        "wsUpd" -> "workshop"; "size" -> "size"; "installed" -> "installed"; else -> "added"
    }

    /** Menu ⇅: filter status + urutan dalam satu jendela. */
    private fun showViewMenu() {
        var k = filterKind
        var srt = sortMode
        val all = visible
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chipRow = com.google.android.flexbox.FlexboxLayout(this).apply { flexWrap = com.google.android.flexbox.FlexWrap.WRAP }
        val opts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun render() {
            chipRow.removeAllViews()
            kindLabels.forEach { (key, label) ->
                val n = all.count { matchesKind(it, key) }
                val c = when (key) { "error" -> Hx.RED; "update" -> Hx.AMBER; "private" -> Hx.PINK; "off" -> Hx.OFF; else -> Hx.GREEN }
                chipRow.addView(TextView(this).apply {
                    text = "$label $n"
                    textSize = 9.5f
                    typeface = Hx.MONO
                    setTextColor(if (k == key) Hx.BRIGHT else c)
                    background = boxBg(if (k == key) 0x3339FF88 else 0x00000000, c, 10)
                    setPadding(px(8), px(4), px(8), px(4))
                    setOnClickListener { k = key; render() }
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, px(5), px(5), 0) }
                })
            }
            opts.removeAllViews()
            sortLabels.forEach { (key, label) ->
                val on = srt == key
                opts.addView(term((if (on) "( • ) " else "(   ) ") + label, 11f, if (on) Hx.BRIGHT else Hx.GREEN, bold = on).apply {
                    background = boxBg(if (on) Hx.DARK else 0x00000000, if (on) Hx.GREEN else Hx.DARK, 4)
                    setPadding(px(9), px(7), px(9), px(7))
                    setOnClickListener { srt = key; render() }
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(5) }
                })
            }
        }
        box.addView(term("filter:", 10.5f, Hx.DIM))
        box.addView(chipRow)
        box.addView(term("sort:", 10.5f, Hx.DIM).apply { setPadding(0, px(10), 0, 0) })
        box.addView(opts)
        render()
        CmdDialog(this)
            .setTitle("view --mods")
            .setView(box)
            .setNeutralButton("RESET") { _, _ -> filterKind = "all"; sortMode = "status"; grepInput.setText(""); renderList() }
            .setPositiveButton("OK") { _, _ -> filterKind = k; sortMode = srt; renderList() }
            .show()
    }
    /** Proses panjang yang sedang berjalan (bisa dibatalkan dari notifikasi). */
    private var currentJob: Job? = null
    private var askedNotif = false

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** Jalankan proses panjang; kalau dibatalkan, tampilan kembali normal. */
    private fun job(block: suspend CoroutineScope.() -> Unit): Job =
        lifecycleScope.launch(block = block).also { j ->
            currentJob = j
            j.invokeOnCompletion { e ->
                if (e is kotlinx.coroutines.CancellationException && busy) runOnUiThread {
                    panel.log("CANCEL", tr("dibatalkan", "cancelled"), error = true)
                    panel.aborted()
                    AppLog.i("Proses dibatalkan")
                    setBusy(false)
                    store.save(mods)
                }
            }
        }

    /** Mulai layanan latar + minta izin notifikasi / pengecualian baterai (sekali). */
    private fun startBackground() {
        JobState.onCancel = { runOnUiThread { currentJob?.cancel() } }
        if (android.os.Build.VERSION.SDK_INT >= 33 && !askedNotif &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            askedNotif = true
            notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        JobService.start(this)
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName) && !prefs.getBoolean("batteryAsked", false)) {
            prefs.edit().putBoolean("batteryAsked", true).apply()
            CmdDialog(this)
                .setTitle(tr("Biar proses tidak terputus", "Keep tasks running"))
                .setMessage(tr(
                    "Supaya update tetap jalan saat kamu pindah aplikasi, izinkan ModSync Update berjalan tanpa batasan baterai.\nDi Xiaomi: Penghemat baterai → Tanpa batasan.",
                    "So updates keep running when you switch apps, allow ModSync Update to run without battery restrictions.\nOn Xiaomi: Battery saver → No restrictions."))
                .setPositiveButton(tr("Buka setelan", "Open settings")) { _, _ ->
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {
                        try {
                            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                        } catch (_: Exception) {
                        }
                    }
                }
                .setNegativeButton(tr("Nanti", "Later"), null)
                .show()
        }
    }
    private lateinit var drawerSettings: TextView
    private lateinit var steamButton: MaterialButton
    private lateinit var panel: ProgressPanel
    private lateinit var listContainer: LinearLayout
    private val actionButtons = mutableListOf<View>()

    private val dateFmt get() = SimpleDateFormat("dd MMM yyyy, HH:mm", Lang.locale)
    private val dp get() = resources.displayMetrics.density

    private val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    // ------------------------------------------------------------------ pickers

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) addFromFolder(uri)
    }

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addFromZips(uris)
    }

    private val pickLocalTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { persist(uri); LocalMods.setTree(this, uri.toString()); showLocalMods() }
    }
    /** null = import mod baru; selain itu = UPDATE ZIP untuk packageId ini. */
    private var localZipFor: String? = null
    private val pickLocalZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importLocalZip(uri, localZipFor)
    }

    /** Mod yang sedang di-REPLACE (dipilih sebelum membuka pemilih file). */
    private var replaceTarget: ModEntry? = null
    private val pickReplaceZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val m = replaceTarget
        if (uri != null && m != null) doReplace(m, uri, zip = true)
    }
    private val pickReplaceFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val m = replaceTarget
        if (uri != null && m != null) doReplace(m, uri, zip = false)
    }

    private var afterOutputPicked: (() -> Unit)? = null
    private val pickOutput = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            persist(uri)
            val then = afterOutputPicked
            if (game == Game.KENSHI) {
                lifecycleScope.launch {
                    if (!saveKenshiRoots(uri)) return@launch
                    toast(tr("Folder Kenshi disimpan", "Kenshi folder saved"))
                    then?.invoke()
                }
            } else if (game == Game.RIMWORLD && isOtherInstance(uri)) {
                // folder RimWorld lain (mis. RimDroid clone): semuanya pindah ke sana, bukan hanya folder hasil
                addInstance(uri, then)
            } else {
                store.setOutputFor(game.key, uri.toString())
                toast(tr("Folder hasil disimpan", "Output folder saved"))
                then?.invoke()
            }
        }
        afterOutputPicked = null
    }

    private val pickSaves = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            persist(uri)
            store.setSavesFor(game.key, uri.toString())
            showPlayTime()
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        Lang.init(this)
        LocalMods.refreshExcluded(this)
        SteamManager.installCrypto()
        store = ModStore(this)
        mods.addAll(store.load())
        // sampai build 71 packageId bisa tertukar dengan milik mod syaratnya: baca ulang semuanya sekali
        if (!uiPrefs.getBoolean("pkgReread72", false)) {
            mods.forEach { it.packageId = "" }
            store.save(mods)
            uiPrefs.edit().putBoolean("pkgReread72", true).apply()
        }
        game = Game.of(store.currentGame)
        SteamManager.appId = game.appId
        setupInstances()
        buildUi()
        refreshSteamStatus()
        renderList()
        // dibuka lewat Share link Workshop (setelah animasi pembuka)
        if (savedInstanceState == null) ui.postDelayed({ handleShared(intent) }, 1800)
        AppLog.takeLastCrash()?.let { crash ->
            CmdDialog(this)
                .setTitle(tr("Aplikasi sempat crash", "The app crashed"))
                .setMessage(tr("Sebelumnya aplikasi tertutup karena error. Kirim log ke Claude supaya bisa diperbaiki?\n\n", "The app closed because of an error last time. Send the log to Claude so it can be fixed?\n\n") + crash.take(600))
                .setPositiveButton(tr("Kirim log", "Send log")) { _, _ -> shareLog() }
                .setNegativeButton(tr("Nanti", "Later"), null)
                .show()
        }
    }

    private fun persist(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, rwFlags)
        } catch (_: Exception) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
        }
    }

    // ------------------------------------------------------------------ UI

    private fun px(v: Int) = (v * dp).toInt()

    /** Tombol bergaya terminal: bingkai hijau, atau "solid" untuk aksi utama. */
    private fun button(text: String, solid: Boolean = false, small: Boolean = false, onClick: () -> Unit) =
        MaterialButton(this).apply {
            this.text = text
            isAllCaps = false
            typeface = Hx.MONO_BOLD
            textSize = if (small) 10.5f else 11.5f
            letterSpacing = 0.02f
            cornerRadius = px(4)
            insetTop = 0
            insetBottom = 0
            minHeight = px(if (small) 34 else 44)
            minimumHeight = px(if (small) 34 else 44)
            setPadding(px(4), 0, px(4), 0)
            strokeWidth = px(1)
            strokeColor = Hx.states(Hx.GREEN, Hx.DARK)
            rippleColor = android.content.res.ColorStateList.valueOf(0x5539FF88)
            if (solid) {
                backgroundTintList = Hx.states(Hx.GREEN, Hx.DARK)
                setTextColor(Hx.states(Hx.ON_GREEN, Hx.DIM))
            } else {
                backgroundTintList = Hx.states(0x1439FF88, 0x0539FF88)
                setTextColor(Hx.states(Hx.GREEN, Hx.DARK))
            }
            setOnClickListener { onClick() }
        }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 0, 0, px(6))
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = px(6)
            })
        }
    }

    private fun term(text: CharSequence, size: Float = 11.5f, color: Int = Hx.DIM, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = if (bold) Hx.MONO_BOLD else Hx.MONO
        }

    private fun boxBg(fill: Int = Hx.CARD, stroke: Int = Hx.DARK, radius: Int = 6) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fill)
            setStroke(px(1), stroke)
            cornerRadius = px(radius).toFloat()
        }

    private lateinit var drawer: androidx.drawerlayout.widget.DrawerLayout
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var targetLabel: TextView
    private lateinit var instanceLabel: TextView
    private lateinit var instanceRow: View
    private lateinit var gameList: LinearLayout
    private lateinit var drawerFooter: TextView
    private lateinit var headerReveal: ScanReveal
    private lateinit var headerFold: FoldLayout
    private var cursorOn = true
    private var animateList = true
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    private fun buildUi() {
        // ---------- konten utama
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Hx.BG)
        }

        val burger = TextView(this).apply {
            text = "☰"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Hx.GREEN)
            Hx.glow(this, pulse = true)
            background = boxBg(0x1039FF88, Hx.DIM)
            setOnClickListener { drawer.openDrawer(Gravity.START) }
        }
        titleView = term("MODSYNC_UPDATE", 19f, Hx.GREEN, bold = true).apply {
            letterSpacing = 0.06f
            Hx.glow(this, pulse = true)
        }
        subtitleView = term("", 10.5f, Hx.DIM)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(burger, LinearLayout.LayoutParams(px(40), px(40)))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), 0, 0, 0)
                addView(titleView)
                addView(subtitleView)
            })
        }

        targetLabel = term(game.title.uppercase() + " [${game.appId}]", 12f, Hx.BRIGHT, bold = true).apply { Hx.glow(this, pulse = true) }
        val target = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), px(9), px(10), px(9))
            background = boxBg(0x0F39FF88, Hx.DIM)
            addView(term("> target_game:", 12f, Hx.GREEN), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(targetLabel)
            addView(term("  ▾", 12f, Hx.GREEN))
            setOnClickListener { drawer.openDrawer(Gravity.START) }
        }

        instanceLabel = term("", 12f, Hx.BRIGHT, bold = true).apply {
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            gravity = Gravity.END
        }
        instanceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), px(9), px(10), px(9))
            background = boxBg(0x0F39FF88, Hx.DIM)
            addView(term("> instance: ", 12f, Hx.GREEN))
            addView(instanceLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(term("  ▾", 12f, Hx.GREEN))
            setOnClickListener { showInstances() }
        }

        steamStatus = term("", 11.5f, Hx.DIM)
        steamButton = button("LOGIN", small = true) { onSteamButton() }
        val steamRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(8), 0, px(8))
            addView(steamStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(steamButton, LinearLayout.LayoutParams(px(96), ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val bInstall = button("[+] INSTALL") { showInstallSearch() }
        val bFolder = button("[+] FOLDER") {
            // RimWorld: pilih folder atau zip; Zomboid: hanya folder
            if (game == Game.RIMWORLD) CmdDialog(this)
                .setTitle(tr("Tambah mod", "Add mods"))
                .setItems(arrayOf(tr("Folder mod / folder Mods", "Mod folder / Mods folder"), tr("File zip mod", "Mod zip file"))) { _, i ->
                    if (i == 0) pickFolder.launch(null)
                    else pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }.show()
            else if (game == Game.KENSHI) CmdDialog(this)
                .setTitle(tr("Folder Kenshi", "Kenshi folder"))
                .setMessage(kenshiPickText())
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .setPositiveButton(tr("Pilih folder", "Choose folder")) { _, _ -> pickFolder.launch(null) }
                .show()
            else pickFolder.launch(null)
        }
        val bLink = button("[+] LINK/ID") { askAddLink() }
        val bCheck = button("SCAN\nUPDATE", solid = true) { scanAll() }
        val bAll = button("UPDATE\nALL") { updateAll() }
        val bActive = button("UPDATE\nACTIVE", solid = true) { updateActive() }
        updateAllButton = bAll
        updateActiveButton = bActive
        val bLog = button("LOG") { showLogDialog() }
        actionButtons += listOf(bInstall, bFolder, bLink, bCheck, bActive, bAll)

        headerReveal = ScanReveal(this).apply {
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(header)
                updateBanner = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    background = boxBg(0x14E2B34A, Hx.AMBER, 6)
                    setPadding(px(10), px(9), px(10), px(9))
                }
                addView(updateBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(12)
                })
                addView(target, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(12)
                })
                addView(instanceRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(6)
                })
                addView(steamRow)
                // ringkasan last_scan / last_update: teks biasa, tanpa kotak (hemat layar)
                summaryText = term("", 11.5f, Hx.DIM).apply {
                    setLineSpacing(px(2).toFloat(), 1f)
                    setPadding(0, 0, 0, px(8))
                    // daftar mod aktif belum terbaca: ketuk untuk memilih foldernya; sudah: baris active = salin nama
                    var tapY = 0f
                    setOnTouchListener { _, e -> tapY = e.y; false }
                    setOnClickListener {
                        if (activeUnknown()) { if (!busy) askActiveFolder() }
                        else if (onCopyLine(tapY)) copyActive()
                    }
                }
                addView(summaryText)
                addView(row(bInstall, bFolder, bLink))
                // empat tombol sebaris: tulisan dua baris
                listOf(bCheck, bActive, bAll, bLog).forEach {
                    it.isSingleLine = false
                    it.maxLines = 2
                    it.textSize = 10.5f
                    it.setPadding(px(2), 0, px(2), 0)
                }
                addView(row(bCheck, bActive, bAll, bLog).apply {
                    isBaselineAligned = false
                    for (i in 0 until childCount) (getChildAt(i).layoutParams as LinearLayout.LayoutParams).height = px(46)
                })
            })
        }
        // selama proses berjalan bagian atas ini melipat, supaya daftar mod lebih luas
        headerFold = FoldLayout(this).apply { addView(headerReveal) }
        content.addView(headerFold)

        panel = ProgressPanel(this)
        panel.island.onOpen = { headerFold.fold = it }
        // kapsul tetap di puncak layar, di atas header yang sedang melipat / membuka
        headerFold.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ -> panel.island.translationY = (top - bottom).toFloat() }
        panel.onLog = { showLogDialog() }
        content.addView(panel.island, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4)
            bottomMargin = px(8)
        })

        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // satu baris: cari (grep) + tombol ⇅ (filter & urutan)
        grepInput = EditText(this).apply {
            hint = tr("> grep: nama / folder / id…", "> grep: name / folder / id…")
            textSize = 12f
            typeface = Hx.MONO
            setTextColor(Hx.BRIGHT)
            setHintTextColor(Hx.DIM)
            setSingleLine()
            background = boxBg(Hx.CARD, Hx.GREEN)
            setPadding(px(10), px(8), px(10), px(8))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    filterQuery = e?.toString()?.trim().orEmpty()
                    renderList()
                }
            })
        }
        viewButton = term("", 11.5f, Hx.BRIGHT).apply {
            background = boxBg(0x00000000, Hx.GREEN)
            setPadding(px(10), px(8), px(10), px(8))
            gravity = Gravity.CENTER
            setOnClickListener { showViewMenu() }
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(2), 0, px(6))
            addView(grepInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(viewButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = px(6) })
        })
        content.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listContainer)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---------- panel samping (pilih game)
        gameList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        drawerFooter = term("", 10.5f, Hx.DIM).apply { setLineSpacing(px(3).toFloat(), 1f) }
        val drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF020604.toInt())
            setPadding(px(16), px(24), px(16), px(16))
            isClickable = true
            addView(term("// SELECT TARGET", 12f, Hx.GREEN, bold = true).apply { letterSpacing = 0.15f; Hx.glow(this, pulse = true) })
            addView(term("> loading game profiles...\n> ${Game.entries.size} profiles found OK", 10f, Hx.DIM).apply {
                setPadding(0, px(4), 0, px(16))
            })
            addView(gameList)
            addView(View(this@MainActivity), LinearLayout.LayoutParams(1, 0, 1f))
            addView(term("> open Steam Workshop ↗", 11f, Hx.GREEN).apply {
                setPadding(0, px(10), 0, px(4))
                setOnClickListener {
                    drawer.closeDrawers()
                    openUrl(if (game == Game.ZOMBOID)
                        "https://steamcommunity.com/workshop/browse/?appid=108600&browsesort=trend&section=readytouseitems&requiredtags%5B%5D=Build+42"
                    else "https://steamcommunity.com/workshop/browse/?appid=${game.appId}&browsesort=trend&section=readytouseitems")
                }
            })
            drawerOutput = term("> set output_dir", 11f, Hx.GREEN).apply {
                setPadding(0, px(10), 0, px(10))
                setOnClickListener {
                    if (busy) { toast(tr("Tunggu proses selesai dulu", "Wait for the current task to finish")); return@setOnClickListener }
                    drawer.closeDrawers(); afterOutputPicked = null; pickOutput.launch(null)
                }
            }
            addView(drawerOutput)
            addView(term("> played_time ⏱", 11f, Hx.GREEN).apply {
                setPadding(0, px(6), 0, px(10))
                setOnClickListener { drawer.closeDrawers(); showPlayTime() }
            })
            addView(term("> check app update ⟳", 11f, Hx.GREEN).apply {
                setPadding(0, px(0), 0, px(10))
                setOnClickListener { drawer.closeDrawers(); checkAppUpdate(manual = true) }
            })
            addView(term("> local_mods 📁", 11f, Hx.GREEN).apply {
                setPadding(0, px(0), 0, px(10))
                setOnClickListener { drawer.closeDrawers(); showLocalMods() }
            })
            addView(term("> modsync_mods 🧩", 11f, Hx.GREEN).apply {
                setPadding(0, px(0), 0, px(10))
                setOnClickListener { drawer.closeDrawers(); showCompanionMods() }
            })
            drawerSettings = term("> settings · ${if (Lang.en) "EN" else "ID"}", 11f, Hx.GREEN).apply {
                setPadding(0, px(6), 0, px(10))
                setOnClickListener {
                    if (busy) { toast(tr("Tunggu proses selesai dulu", "Wait for the current task to finish")); return@setOnClickListener }
                    drawer.closeDrawers(); showSettings()
                }
            }
            addView(drawerSettings)
            addView(term("> view log", 11f, Hx.GREEN).apply {
                setPadding(0, px(6), 0, px(14))
                setOnClickListener { drawer.closeDrawers(); showLogDialog() }
            })
            addView(View(this@MainActivity).apply { setBackgroundColor(Hx.DARK) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1)))
            addView(drawerFooter.apply { setPadding(0, px(10), 0, 0) })
        }
        // garis hijau menyala di tepi kanan panel
        val drawerFrame = android.widget.FrameLayout(this).apply {
            addView(drawerPanel, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(View(this@MainActivity).apply { setBackgroundColor(Hx.GREEN) },
                android.widget.FrameLayout.LayoutParams(px(1), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
        }

        val main = android.widget.FrameLayout(this).apply {
            addView(content)
            addView(CrtOverlay(this@MainActivity))
        }
        drawer = androidx.drawerlayout.widget.DrawerLayout(this).apply {
            setScrimColor(0x99000000.toInt())
            addView(main, androidx.drawerlayout.widget.DrawerLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(drawerFrame, androidx.drawerlayout.widget.DrawerLayout.LayoutParams(px(296), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = Gravity.START
            })
            addDrawerListener(object : androidx.drawerlayout.widget.DrawerLayout.SimpleDrawerListener() {
                override fun onDrawerOpened(drawerView: View) = renderGames(animate = true)
            })
        }

        // Android 15+ menggambar sampai ke balik status bar & tombol navigasi: beri jarak sesuai insets.
        ViewCompat.setOnApplyWindowInsetsListener(drawer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            content.setPadding(px(14) + bars.left, px(14) + bars.top, px(14) + bars.right, px(8) + maxOf(bars.bottom, ime.bottom))
            drawerPanel.setPadding(px(16), px(20) + bars.top, px(16), px(16) + bars.bottom)
            insets
        }
        setContentView(drawer)
        bootAnimation()
    }

    /** Animasi pembuka: judul "dekripsi", header di-render garis, teks prompt diketik, kursor berkedip. */
    /** Layar pembuka: logo ModSync tampil sebentar lalu memudar (hanya saat aplikasi baru dibuka). */
    private var splashShown = false

    private fun showSplash() {
        if (splashShown) return
        splashShown = true
        val root = window.decorView as ViewGroup
        val splash = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Hx.BG)
            isClickable = true
            addView(android.widget.ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.splash)
                adjustViewBounds = true
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                setMargins(px(24), 0, px(24), 0)
            })
            addView(term("© 2026 Ronald · All rights reserved", 10f, Hx.DIM).apply { gravity = Gravity.CENTER },
                android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                    bottomMargin = px(48)
                })
        }
        root.addView(splash, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        splash.postDelayed({
            splash.animate().alpha(0f).setDuration(450).withEndAction { root.removeView(splash) }.start()
        }, 1300)
    }

    private fun bootAnimation() {
        showSplash()
        headerReveal.reveal(0, 500)
        Decrypt.run(titleView, "MODSYNC_UPDATE", 800)
        val prompt = "build ${BuildConfig.VERSION_CODE} · root@android:~$ "
        var i = 0
        val type = object : Runnable {
            override fun run() {
                if (i <= prompt.length) {
                    subtitleView.text = prompt.substring(0, i) + "█"
                    i++
                    ui.postDelayed(this, 22)
                } else {
                    ui.post(blink)
                }
            }
        }
        ui.postDelayed(type, 250)
    }

    private val blink = object : Runnable {
        override fun run() {
            cursorOn = !cursorOn
            val base = "build ${BuildConfig.VERSION_CODE} · root@android:~$ "
            subtitleView.text = base + if (cursorOn) "█" else " "
            ui.postDelayed(this, 530)
        }
    }

    /** Isi panel samping dengan daftar game. */
    private fun renderGames(animate: Boolean = false) {
        gameList.removeAllViews()
        Game.entries.forEachIndexed { idx, g ->
            val on = g == game
            val count = mods.count { it.game == g.key }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12), px(12), px(12), px(12))
                background = boxBg(if (on) 0x1439FF88 else 0x00000000, if (on) Hx.GREEN else Hx.DARK)
                addView(term(g.short, 13f, Hx.GREEN, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = boxBg(0x00000000, Hx.DIM)
                    Hx.glow(this)
                }, LinearLayout.LayoutParams(px(42), px(42)))
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(12), 0, 0, 0)
                    addView(term(g.title, 13.5f, Hx.BRIGHT, bold = true))
                    addView(term("app ${g.appId} · $count mods", 10.5f, Hx.DIM))
                })
                setOnClickListener {
                    if (busy && g != game) toast(tr("Tunggu proses selesai untuk ganti game", "Wait for the task to finish before switching games"))
                    else switchGame(g)
                }
                if (busy) alpha = if (on) 0.6f else 0.35f
            }
            val wrap = ScanReveal(this).apply { addView(item) }
            gameList.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = px(10)
            })
            if (animate) wrap.revealLine(120L + idx * 120L, 380)
        }
        if (busy) {
            // proses berjalan: tampilkan pekerjaannya, kunci yang berbahaya (ganti game / folder / bahasa)
            gameList.addView(term(tr("⏳ tunggu proses selesai untuk ganti game", "⏳ wait for the task to finish to switch games"), 9.5f, Hx.AMBER).apply {
                setPadding(0, 0, 0, px(8))
            })
            gameList.addView(term("> job: " + panel.jobSummary, 10.5f, Hx.GREEN).apply {
                setPadding(px(10), px(8), px(10), px(8))
                background = boxBg(0x0F39FF88, Hx.GREEN)
                setLineSpacing(px(2).toFloat(), 1f)
            })
        }
        drawerOutput.alpha = if (busy) 0.35f else 1f
        drawerSettings.alpha = if (busy) 0.35f else 1f
        val acc = SteamManager.accountName ?: SteamManager.savedAccount(this)
        drawerFooter.text = "> steam: ${acc ?: "-"} ${if (SteamManager.loggedIn) "● online" else "○ offline"}\n> ${AppLog.buildLabel}"
    }

    private fun switchGame(g: Game) {
        drawer.closeDrawers()
        if (g == game || busy) return
        game = g
        store.currentGame = g.key
        SteamManager.appId = g.appId
        AppLog.i("Ganti game: ${g.title}")
        targetLabel.text = "SWITCHING…"
        ui.postDelayed({
            Decrypt.run(targetLabel, g.title.uppercase() + " [${g.appId}]", 500)
            headerReveal.reveal(0, 450)
            animateList = true
            renderList()
            lifecycleScope.launch { refreshActive(ask = true) }
        }, 220)
    }

    private fun setBusy(b: Boolean, msg: String? = null) {
        busy = b
        actionButtons.forEach { it.isEnabled = !b }
        steamButton.isEnabled = !b
        if (b) {
            panel.start("", msg ?: tr("Memproses…", "Working…"), "")
            AppLog.tap = { level, line -> terminalFromLog(level, line) }
            startBackground()
        } else {
            ui.post { estimateAllInstalled() }
            AppLog.tap = null
            panel.finish()
            // notifikasi ringkasan hanya kalau pengguna sedang di aplikasi lain
            val away = !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            JobService.stop(this, if (away) "✓ " + JobState.title else null, JobState.text.lineSequence().drop(1).firstOrNull())
            JobState.onCancel = null
            // biarkan hasil akhir terlihat sebentar
            panel.island.postDelayed({ if (!busy) panel.hide() }, 2500)
        }
        renderList()
    }

    private fun showProgress(msg: String?) = panel.detail(msg ?: "")

    private fun progress(msg: String) = panel.detail(msg)

    /** Atur bar persentase (0..1). null = berjalan tanpa persen. */
    private fun setFraction(f: Float?) = panel.fraction(f)

    /** Terjemahkan log Steam yang menarik jadi baris terminal. */
    private fun terminalFromLog(level: String, line: String) {
        when {
            level == "STEAM-ERR" || level == "ERROR" -> panel.log("ERR", line.lineSequence().first().take(90), error = true)
            level == "WARN" -> panel.log("NET", line.take(90))
            line.contains("Request URL is:") -> {
                val url = Regex("""url=(https?://[^,}\s]+)""").find(line)?.groupValues?.get(1) ?: return
                val host = url.substringAfter("://").substringBefore("/").substringBefore(".")
                val path = url.substringAfter("://").substringAfter("/")
                val parts = path.split("/")
                val kind = parts.getOrNull(2) ?: "data"
                val id = parts.getOrNull(3)?.let { if (it.length > 14) it.take(10) + "…" + it.takeLast(4) else it } ?: ""
                panel.log("GET", "$host /$kind/$id")
            }
            line.contains("] Connected to ") -> panel.log("CONNECT", line.substringAfter("Connected to ").take(60), "OK")
            line.contains("handleLogOnResponse") -> panel.log("LOGON", "steam session", line.substringAfter("response: ").substringBefore(",").take(12))
            line.contains("epot key", ignoreCase = true) -> panel.log("KEY", "depot ${game.appId} ········", "GRANTED")
        }
    }

    private fun toast(msg: String) {
        AppLog.i("Pesan: $msg")
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ log

    // ------------------------------------------------------------------ played_time

    private fun showPlayTime() {
        if (game != Game.RIMWORLD) {
            CmdDialog(this)
                .setTitle("played_time · ${game.title.uppercase()}")
                .setMessage(tr("Untuk ${game.title} belum tersedia. Sekarang baru RimWorld.", "Not available for ${game.title} yet. RimWorld only for now."))
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val savesTree = store.savesFor(game.key)
        if (savesTree == null) {
            CmdDialog(this)
                .setTitle("played_time · RIMWORLD")
                .setMessage(tr("Pilih folder Saves RimWorld di RimDroid (folder yang berisi file .rws).\n\nFile save hanya dibaca, tidak diubah.",
                    "Choose RimDroid's RimWorld Saves folder (the folder with the .rws files).\n\nSave files are only read, never changed."))
                .setNeutralButton(tr("Batal", "Cancel"), null)
                .setPositiveButton(tr("Pilih folder", "Choose folder")) { _, _ -> pickSaves.launch(null) }
                .show()
            return
        }
        val loading = CmdDialog(this)
            .setTitle("played_time · RIMWORLD")
            .setMessage(tr("membaca save…", "reading saves…"))
            .setCancelable(false)
            .show()
        val msgView = (loading.window?.decorView as? ViewGroup)?.let { findLast(it) }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val list = PlayTime.readSaves(this@MainActivity, savesTree) { i, n ->
                        msgView?.post { msgView.text = tr("> membaca save $i/$n…", "> reading save $i/$n…") }
                    }
                    val installed = PlayTime.installedVersion(this@MainActivity, installRootUri())
                    // versi terbaru: dari rilis GitHub kalau lebih baru, kalau tidak (atau offline) dari dalam APK
                    var src = PlayTime.extractMod(this@MainActivity)
                    PlayTime.fetchRemote(this@MainActivity)?.let { r ->
                        if (PlayTime.compare(PlayTime.versionOf(r), PlayTime.versionOf(src)) > 0) src = r
                    }
                    playTimeSrc = src
                    Result.success(Triple(list, installed, PlayTime.versionOf(src)))
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            loading.dismiss()
            if (isFinishing) return@launch
            result.onSuccess { (list, installed, latest) -> playTimeDialog(savesTree, list, installed, latest) }
                .onFailure { e ->
                    AppLog.e("played_time gagal baca folder Saves", e)
                    CmdDialog(this@MainActivity)
                        .setTitle("played_time · RIMWORLD")
                        .setMessage(tr("Folder Saves tidak bisa dibaca (izin hilang / folder dipindah). Pilih ulang foldernya.",
                            "Can't read the Saves folder (permission lost / folder moved). Choose it again.") + "\n\n" + (e.message ?: ""))
                        .setNeutralButton(tr("Batal", "Cancel"), null)
                        .setPositiveButton(tr("Pilih folder", "Choose folder")) { _, _ -> pickSaves.launch(null) }
                        .show()
                }
        }
    }

    /** TextView terakhir di dalam [g] (baris pesan dialog loading). */
    private fun findLast(g: ViewGroup): TextView? {
        for (i in g.childCount - 1 downTo 0) {
            val v = g.getChildAt(i)
            if (v is ViewGroup) findLast(v)?.let { return it }
            if (v is TextView && v !is android.widget.Button) return v
        }
        return null
    }

    /** Folder mod PlayTime versi terbaru yang siap dipasang (dari APK atau GitHub). */
    private var playTimeSrc: File? = null

    private fun playTimeDialog(savesTree: String, saves: List<PlayTime.SaveInfo>, installedVer: String?, latestVer: String) {
        val installed = installedVer != null
        val outdated = installedVer != null && PlayTime.compare(installedVer, latestVer) < 0
        val colonies = PlayTime.group(saves)
        fun span(label: String, value: String, color: Int, note: String? = null) =
            android.text.SpannableStringBuilder(label).apply {
                val a = length
                append(value)
                setSpan(android.text.style.ForegroundColorSpan(color), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.RelativeSizeSpan(1.45f), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.StyleSpan(Typeface.BOLD), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (note != null) {
                    val b = length
                    append("  $note")
                    setSpan(android.text.style.RelativeSizeSpan(0.85f), b, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        var dialog: android.app.Dialog? = null
        val folderName = try { DocumentFile.fromTreeUri(this, Uri.parse(savesTree))?.name } catch (_: Exception) { null } ?: "Saves"
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(term("> saves : $folderName", 11.5f, Hx.DIM))
            addView(term(android.text.SpannableStringBuilder("> mod_playtime: ").apply {
                val a = length
                append(when {
                    outdated -> tr("⟳ update tersedia v$installedVer → v$latestVer", "⟳ update available v$installedVer → v$latestVer")
                    installed -> tr("✓ terpasang v$installedVer", "✓ installed v$installedVer")
                    else -> tr("✗ belum terpasang", "✗ not installed")
                })
                setSpan(android.text.style.ForegroundColorSpan(if (installed && !outdated) Hx.GREEN else Hx.AMBER), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }, 11.5f, Hx.DIM).apply { setPadding(0, px(2), 0, px(4)) })
            if (!installed) {
                addView(term(tr("⚠ Tanpa mod, yang tampil hanya jam main AKTIF (AFK tidak dihitung).\nPasang mod → aktifkan di daftar mod → restart RimWorld.",
                    "⚠ Without the mod only ACTIVE play time is shown (AFK not counted).\nInstall the mod → enable it in the mod list → restart RimWorld."), 11f, Hx.AMBER).apply {
                    background = boxBg(0x00000000, Hx.AMBER, 2)
                    setPadding(px(10), px(8), px(10), px(8))
                    setLineSpacing(px(2).toFloat(), 1f)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
            }
            if (!installed || outdated) {
                addView(button(if (outdated) tr("UPDATE MOD PLAYTIME", "UPDATE PLAYTIME MOD") else tr("PASANG MOD PLAYTIME", "INSTALL PLAYTIME MOD"), solid = true) {
                    dialog?.dismiss(); installPlayTimeMod(update = outdated)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.END; topMargin = px(8)
                })
            }
            if (saves.isEmpty()) {
                addView(term(tr("> tidak ada file .rws di folder ini", "> no .rws files in this folder"), 11.5f, Hx.AMBER).apply { setPadding(0, px(10), 0, 0) })
            }
            colonies.forEachIndexed { i, colony ->
                val sv = colony.main
                val tracked = sv.trackedSec != null
                val tag = "SAVE_%02d · ".format(i + 1) + if (tracked) "⏱ TRACKED" else tr("BELUM DILACAK", "NOT TRACKED")
                val col = if (tracked) Hx.GREEN else Hx.AMBER
                val inner = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(term(colony.name, 13f, Hx.BRIGHT, bold = true))
                    if (colony.files.size > 1) {
                        val n = colony.files.size - 1
                        addView(term(tr("+$n save lain koloni ini (autosave) · tidak dihitung dobel", "+$n more saves of this colony (autosave) · not counted twice"), 10f, Hx.DIM))
                    }
                    if (tracked) {
                        addView(term(span("played: ", PlayTime.hours(sv.trackedSec!!), col), 11.5f, Hx.DIM).apply { setPadding(0, px(3), 0, 0) })
                        addView(term(tr("di dalam save · AFK & pause ikut", "inside the save · AFK & pause included"), 10f, Hx.DIM))
                        sv.activeSec?.let { addView(term(tr("aktif : ", "active: ") + PlayTime.hours(it) + tr("  (versi RimWorld)", "  (RimWorld's own)"), 11f, Hx.DIM)) }
                    } else {
                        addView(term(span("played: ", sv.activeSec?.let { PlayTime.hours(it) } ?: "?", col, tr("(aktif saja)", "(active only)")), 11.5f, Hx.DIM).apply { setPadding(0, px(3), 0, 0) })
                        if (installed) addView(term(tr("buka save ini sekali dengan mod aktif", "open this save once with the mod enabled"), 10f, Hx.DIM))
                    }
                    sv.ticks?.let { addView(term("in_game: " + PlayTime.inGame(it), 11f, Hx.DIM)) }
                    addView(term("last_save: " + dateFmt.format(Date(sv.modified)), 11f, Hx.DIM))
                }
                addView(HudBox(this@MainActivity, tag, mode = if (tracked) HudBox.Mode.OK else HudBox.Mode.INFO).apply { addView(inner) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
            }
            if (saves.isNotEmpty()) {
                addView(View(this@MainActivity).apply { setBackgroundColor(Hx.DARK) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1)).apply { topMargin = px(10) })
                addView(term(android.text.SpannableStringBuilder(tr("> total played: ", "> total played: ")).apply {
                    val a = length
                    append(PlayTime.hours(colonies.sumOf { it.main.playedSec }))
                    setSpan(android.text.style.ForegroundColorSpan(Hx.BRIGHT), a, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    append(tr(" · ${colonies.size} koloni · ${saves.size} file", " · ${colonies.size} colonies · ${saves.size} files"))
                }, 12f, Hx.DIM).apply { setPadding(0, px(8), 0, 0) })
            }
        }
        AppLog.i("played_time: ${saves.size} save, ${colonies.size} koloni, mod ${installedVer ?: "belum"} (terbaru v$latestVer)")
        dialog = CmdDialog(this)
            .setTitle("played_time · RIMWORLD")
            .setRawView(body)
            .setNeutralButton(tr("Pilih folder", "Choose folder")) { _, _ -> pickSaves.launch(null) }
            .setPositiveButton(tr("Tutup", "Close"), null)
            .show()
    }

    private fun installPlayTimeMod(update: Boolean = false) =
        installCompanion(PlayTime.MOD_FOLDER, update, playTimeSrc) { showPlayTime() }

    /** Pasang / update mod pendamping ([folder]) ke folder Mods RimWorld. */
    private fun installCompanion(folder: String, update: Boolean, source: File?, after: () -> Unit) {
        val calendar = folder == PlayTime.CALENDAR_FOLDER
        val title = if (calendar) "ModSync Calendar" else "ModSync PlayTime"
        if (busy) { toast(tr("Tunggu proses selesai dulu", "Wait for the current task to finish")); return }
        val root = installRootUri()
        if (root == null) {
            CmdDialog(this)
                .setTitle(tr("Pilih folder Mods", "Choose the Mods folder"))
                .setMessage(tr("Folder Mods RimWorld belum diketahui. Pilih folder Mods-nya.", "The RimWorld Mods folder isn't known yet. Choose the Mods folder."))
                .setNeutralButton(tr("Batal", "Cancel"), null)
                .setPositiveButton(tr("Pilih", "Choose")) { _, _ -> afterOutputPicked = { installCompanion(folder, update, source, after) }; pickOutput.launch(null) }
                .show()
            return
        }
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    val src = source?.takeIf { File(it, "About/About.xml").exists() } ?: PlayTime.extractMod(this@MainActivity, folder)
                    val out = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(root))
                        ?: throw Exception(tr("Folder Mods tidak bisa dibuka", "Can't open the Mods folder"))
                    ModFiles.writeNewFolder(this@MainActivity, out, folder, src, {})
                    null
                } catch (e: Exception) {
                    e
                }
            }
            if (isFinishing) return@launch
            if (err == null) {
                AppLog.i("Mod $title ${if (update) "diupdate" else "dipasang"} ke folder Mods")
                CmdDialog(this@MainActivity)
                    .setTitle(if (update) tr("$title diupdate ✓", "$title updated ✓") else tr("$title terpasang ✓", "$title installed ✓"))
                    .setMessage(if (update) tr("Restart RimWorld supaya versi baru dipakai. Tidak perlu enable ulang, data yang tersimpan di save tetap ada.",
                        "Restart RimWorld to use the new version. No need to enable it again; data stored in your saves is kept.") else if (calendar) tr(
                        "Langkah berikutnya:\n1. Pastikan Harmony aktif\n2. Buka RimWorld → Mods → aktifkan \"ModSync Calendar\" (di bawah Harmony)\n3. Restart RimWorld\n4. Buka save → tanggal jadi 12 bulan + tahun nyata\n\nTahun bisa diubah di Options → Mod settings → ModSync Calendar.",
                        "Next steps:\n1. Make sure Harmony is enabled\n2. Open RimWorld → Mods → enable \"ModSync Calendar\" (below Harmony)\n3. Restart RimWorld\n4. Load a save → 12-month dates + real year\n\nChange the year in Options → Mod settings → ModSync Calendar.") else tr("Langkah berikutnya:\n1. Buka RimWorld → Mods\n2. Aktifkan \"ModSync PlayTime\" (urutan bebas)\n3. Restart RimWorld\n4. Buka save → mulai dihitung (AFK & pause ikut)",
                        "Next steps:\n1. Open RimWorld → Mods\n2. Enable \"ModSync PlayTime\" (any load order)\n3. Restart RimWorld\n4. Load a save → counting starts (AFK & pause included)"))
                    .setPositiveButton("OK") { _, _ -> after() }
                    .show()
            } else {
                AppLog.e("Gagal pasang mod $title", err)
                CmdDialog(this@MainActivity)
                    .setTitle(tr("Gagal pasang mod", "Couldn't install the mod"))
                    .setMessage(err.message ?: err.toString())
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShared(intent)
    }

    /** Link Workshop yang di-Share ke aplikasi → dialog install, atau UPDATE kalau sudah terpasang. */
    private fun handleShared(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        intent.action = null // jangan diproses dua kali (mis. saat layar diputar)
        val id = if ("steamcommunity.com" in text || "steampowered.com" in text || text.trim().all { it.isDigit() }) WorkshopApi.parseId(text) else null
        if (id == null) {
            toast(tr("Link bukan link Steam Workshop", "Not a Steam Workshop link"))
            return
        }
        if (busy) { toast(tr("Tunggu proses selesai dulu", "Wait for the current task to finish")); return }
        AppLog.i("Link dibagikan ke aplikasi: $id")
        lifecycleScope.launch {
            toast(tr("Membaca mod $id…", "Reading mod $id…"))
            var d = withContext(Dispatchers.IO) { try { WorkshopApi.getDetails(listOf(id))[id] } catch (_: Exception) { null } }
            if (d?.ok != true && SteamManager.loggedIn && !SteamManager.anonymous) {
                d = SteamManager.accountDetails(game.appId, listOf(id))[id]?.takeIf { it.ok } ?: d
            }
            if (d == null || !d.ok) {
                CmdDialog(this@MainActivity).setTitle(tr("Mod tidak bisa dibaca", "Can't read this mod"))
                    .setMessage(tr("Mod $id tidak publik di Workshop atau sudah dihapus." + (if (SteamManager.anonymous) "\n\nKalau akun Steam-mu bisa membukanya, tekan LOGIN lalu share link-nya lagi." else ""),
                        "Mod $id isn't public on the Workshop or was removed." + (if (SteamManager.anonymous) "\n\nIf your Steam account can open it, tap LOGIN and share the link again." else "")))
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            // pindah game kalau link-nya untuk game lain
            Game.values().firstOrNull { it.appId == d.appId }?.let { g -> if (g != game) switchGame(g) }
            val have = mods.firstOrNull { it.game == game.key && it.workshopId == id && it.sourceType != "none" }
            if (have != null) {
                CmdDialog(this@MainActivity)
                    .setTitle(have.displayName)
                    .setMessage(tr("Mod ini sudah terpasang. Download ulang / update sekarang?", "This mod is already installed. Download again / update now?"))
                    .setNegativeButton(tr("Batal", "Cancel"), null)
                    .setPositiveButton("UPDATE") { _, _ -> updateMods(listOf(have)) }
                    .show()
            } else {
                confirmInstall(d)
            }
        }
    }

    // ------------------------------------------------------------------ app update

    private lateinit var updateBanner: LinearLayout
    private var lastUpdateCheck = 0L

    private fun checkAppUpdate(manual: Boolean) {
        lastUpdateCheck = System.currentTimeMillis()
        lifecycleScope.launch {
            if (manual) toast(tr("Cek update aplikasi…", "Checking for app update…"))
            val info = withContext(Dispatchers.IO) { AppUpdate.check() }
            if (isFinishing) return@launch
            val skipped = getSharedPreferences("settings", MODE_PRIVATE).getInt("skipBuild", 0)
            when {
                info == null -> {
                    updateBanner.visibility = View.GONE
                    if (manual) toast(tr("Sudah versi terbaru (build ${BuildConfig.VERSION_CODE})", "Already up to date (build ${BuildConfig.VERSION_CODE})"))
                }
                !manual && info.build == skipped -> updateBanner.visibility = View.GONE
                else -> {
                    AppLog.i("Update aplikasi tersedia: build ${info.build}")
                    showUpdateBanner(info)
                }
            }
        }
    }

    private var whatsNewShown = false

    /** Sekali setelah update (build naik): jendela What's new dari rilis GitHub build ini. */
    private fun showWhatsNewOnce() {
        if (whatsNewShown) return
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val seen = prefs.getInt("lastSeenBuild", 0)
        val now = BuildConfig.VERSION_CODE
        if (seen >= now) return
        // instal pertama (belum ada mod tersimpan): tidak ada yang "baru"
        if (seen == 0 && mods.isEmpty()) { prefs.edit().putInt("lastSeenBuild", now).apply(); return }
        whatsNewShown = true
        lifecycleScope.launch {
            val notes = withContext(Dispatchers.IO) { AppUpdate.notesOf(now) }
            if (isFinishing) return@launch
            if (notes == null) { whatsNewShown = false; return@launch } // offline: coba lagi saat dibuka berikutnya
            prefs.edit().putInt("lastSeenBuild", now).apply()
            if (notes.isEmpty) return@launch
            val body = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                fun section(title: String, color: Int, items: List<String>) {
                    if (items.isEmpty()) return
                    addView(term(title, 12.5f, color, bold = true).apply { setPadding(0, px(8), 0, px(2)) })
                    items.forEach { n ->
                        addView(term("• " + n.removePrefix("✨").removePrefix("🐛").trim(), 11.5f, Hx.BRIGHT).apply {
                            setPadding(0, px(4), 0, 0); setLineSpacing(px(2).toFloat(), 1f)
                        })
                    }
                }
                section("✨ NEW", Hx.GREEN, notes.new)
                section("🐛 FIXED", Hx.AMBER, notes.fixed)
                addView(term(if (seen > 0) "> build $seen → $now" else "> build $now", 10.5f, Hx.DIM).apply { setPadding(0, px(12), 0, 0) })
            }
            AppLog.i("What's new ditampilkan: build $seen → $now")
            CmdDialog(this@MainActivity)
                .setTitle("updated → build $now ✓")
                .setRawView(body)
                .setNeutralButton("GitHub") { _, _ -> openUrl("https://github.com/ronaldoyosua2-droid/rimworld-mod-updater/releases/tag/build-$now") }
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun showUpdateBanner(info: AppUpdate.Info) {
        updateBanner.removeAllViews()
        updateBanner.addView(term(tr("⟳ app_update: build ${info.build} tersedia", "⟳ app_update: build ${info.build} available"), 12f, Hx.AMBER, bold = true))
        val shown = info.notes.new.take(2).map { "✨ " to it } + info.notes.fixed.take(2).map { "🐛 " to it }
        shown.forEach { (tag, n) ->
            updateBanner.addView(term(tag + n.removePrefix("✨").removePrefix("🐛").trim(), 10.5f, Hx.BRIGHT).apply { setPadding(0, px(3), 0, 0) })
        }
        updateBanner.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(8), 0, 0)
            addView(button("UPDATE", solid = true, small = true) { startAppUpdate(info) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(8) })
            addView(button(tr("NANTI", "LATER"), small = true) {
                getSharedPreferences("settings", MODE_PRIVATE).edit().putInt("skipBuild", info.build).apply()
                updateBanner.visibility = View.GONE
            })
        })
        updateBanner.visibility = View.VISIBLE
    }

    private fun startAppUpdate(info: AppUpdate.Info) {
        if (!AppUpdate.canInstall(this)) {
            CmdDialog(this)
                .setTitle(tr("Izin pasang aplikasi", "Allow app install"))
                .setMessage(tr("Android perlu izin \"Install unknown apps\" untuk ModSync Update (sekali saja).\n\nNyalakan izinnya, kembali ke sini, lalu tekan UPDATE lagi.",
                    "Android needs the \"Install unknown apps\" permission for ModSync Update (one time only).\n\nTurn it on, come back, then tap UPDATE again."))
                .setNeutralButton(tr("Batal", "Cancel"), null)
                .setPositiveButton(tr("Buka pengaturan", "Open settings")) { _, _ ->
                    try { AppUpdate.openInstallPermission(this) } catch (e: Exception) { toast(e.message ?: "error") }
                }
                .show()
            return
        }
        val bar = term("", 12f, Hx.GREEN)
        val sizeText = term(tr("menyambung…", "connecting…"), 11.5f, Hx.BRIGHT)
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(term("> download ModSyncUpdate.apk", 11.5f, Hx.DIM))
            addView(bar)
            addView(sizeText)
            addView(term(tr("> selesai → layar \"Install\" dari Android muncul. Data & pengaturan aman.",
                "> when done, Android's \"Install\" screen opens. Data & settings are kept."), 10.5f, Hx.DIM).apply { setPadding(0, px(8), 0, 0) })
        }
        var cancelled = false
        val dlg = CmdDialog(this)
            .setTitle("app_update · build ${info.build}")
            .setRawView(view)
            .setCancelable(false)
            .setPositiveButton(tr("Batal", "Cancel")) { _, _ -> cancelled = true }
            .show()
        fun mb(b: Long) = "%.1f".format(Lang.locale, b / 1048576.0)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Result.success(AppUpdate.download(this@MainActivity, info) { done, total ->
                        if (cancelled) throw java.util.concurrent.CancellationException()
                        val f = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                        val n = (f * 24).toInt()
                        runOnUiThread {
                            bar.text = "[" + "█".repeat(n) + "·".repeat(24 - n) + "]"
                            sizeText.text = "${mb(done)} / ${mb(total)} MB · ${(f * 100).toInt()}%"
                        }
                    })
                } catch (e: Throwable) {
                    Result.failure(e)
                }
            }
            dlg.dismiss()
            if (cancelled || isFinishing) return@launch
            result.onSuccess { apk ->
                AppLog.i("APK build ${info.build} di-download (${apk.length()} byte), buka installer")
                try { AppUpdate.install(this@MainActivity, apk) } catch (e: Exception) {
                    AppLog.e("Gagal buka installer", e); toast(e.message ?: "error")
                }
            }.onFailure { e ->
                AppLog.e("Download update aplikasi gagal", e)
                CmdDialog(this@MainActivity).setTitle(tr("Download gagal", "Download failed"))
                    .setMessage((e.message ?: e.toString()) + tr("\n\nCoba lagi, atau download manual dari GitHub.", "\n\nTry again, or download it manually from GitHub."))
                    .setNeutralButton("GitHub") { _, _ -> openUrl("https://github.com/ronaldoyosua2-droid/rimworld-mod-updater/releases/latest") }
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    // ------------------------------------------------------------------ modsync_mods

    private class CompanionMod(val folder: String, val title: String, val tag: String, val info: String, val needsHarmony: Boolean)

    private fun showCompanionMods() {
        if (game != Game.RIMWORLD) {
            CmdDialog(this).setTitle("modsync_mods · ${game.title.uppercase()}")
                .setMessage(tr("Mod pendamping baru tersedia untuk RimWorld.", "Companion mods are RimWorld-only for now."))
                .setPositiveButton("OK", null).show()
            return
        }
        val mods = listOf(
            CompanionMod(PlayTime.MOD_FOLDER, "ModSync PlayTime", "PLAYTIME",
                tr("jam main per save (AFK & pause ikut)", "play time per save (AFK & pause included)"), false),
            CompanionMod(PlayTime.CALENDAR_FOLDER, "ModSync Calendar", "CALENDAR",
                tr("12 bulan × 5 hari · tahun nyata", "12 months × 5 days · real year"), true),
        )
        val loading = CmdDialog(this).setTitle("modsync_mods · RIMWORLD")
            .setMessage(tr("cek versi mod…", "checking mod versions…")).setCancelable(false).show()
        lifecycleScope.launch {
            val root = installRootUri()
            val info = withContext(Dispatchers.IO) {
                mods.map { m ->
                    val installed = PlayTime.installedVersion(this@MainActivity, root, m.folder)
                    val src = try { PlayTime.latestSource(this@MainActivity, m.folder) } catch (e: Exception) { null }
                    Triple(m, installed, src)
                }
            }
            loading.dismiss()
            if (isFinishing) return@launch
            var dialog: android.app.Dialog? = null
            val body = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                info.forEach { (m, installed, src) ->
                    val latest = src?.let { PlayTime.versionOf(it) }
                    val outdated = installed != null && latest != null && PlayTime.compare(installed, latest) < 0
                    val ok = installed != null && !outdated
                    val inner = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(term(m.title, 13f, Hx.BRIGHT, bold = true))
                        addView(term("status: " + when {
                            outdated -> tr("⟳ update tersedia v$installed → v$latest", "⟳ update available v$installed → v$latest")
                            installed != null -> tr("✓ terpasang v$installed", "✓ installed v$installed")
                            else -> tr("✗ belum terpasang", "✗ not installed")
                        } + if (m.needsHarmony) tr(" · butuh Harmony", " · needs Harmony") else "", 11.5f, if (ok) Hx.GREEN else Hx.AMBER))
                        addView(term(m.info, 10.5f, Hx.DIM))
                        if (!ok && src != null) {
                            addView(button(if (outdated) "UPDATE" else "INSTALL", solid = true) {
                                dialog?.dismiss()
                                installCompanion(m.folder, outdated, src) { showCompanionMods() }
                            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
                        }
                    }
                    val tag = m.tag + if (installed == null) " · NEW" else ""
                    addView(HudBox(this@MainActivity, tag, mode = if (ok) HudBox.Mode.OK else HudBox.Mode.INFO).apply { addView(inner) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
                }
                if (root == null) addView(term(tr("> folder Mods belum diketahui: akan diminta saat INSTALL", "> Mods folder unknown: you'll be asked on INSTALL"), 10.5f, Hx.AMBER).apply { setPadding(0, px(8), 0, 0) })
            }
            AppLog.i("modsync_mods: " + info.joinToString { "${it.first.folder}=${it.second ?: "-"}/${it.third?.let { s -> PlayTime.versionOf(s) } ?: "?"}" })
            dialog = CmdDialog(this@MainActivity)
                .setTitle("modsync_mods · RIMWORLD")
                .setRawView(body)
                .setPositiveButton(tr("Tutup", "Close"), null)
                .show()
        }
    }

    // ------------------------------------------------------------------ settings

    private fun showSettings() {
        val langs = arrayOf("Bahasa Indonesia", "English")
        CmdDialog(this)
            .setTitle(tr("Setting · Bahasa", "Settings · Language"))
            .setSingleChoiceItems(langs, if (Lang.en) 1 else 0) { d, which ->
                d.dismiss()
                val english = which == 1
                if (english == Lang.en) return@setSingleChoiceItems
                if (busy) {
                    toast(tr("Tunggu proses selesai dulu", "Wait for the current task to finish"))
                    return@setSingleChoiceItems
                }
                Lang.set(this, english)
                AppLog.i("Bahasa diganti ke ${Lang.name}")
                recreate()
            }
            .setNegativeButton(tr("Tutup", "Close"), null)
            .show()
    }

    private fun showLogDialog() {
        val text = AppLog.recentImportant().ifBlank { tr("(log masih kosong)", "(log is empty)") }
        val tv = TextView(this).apply {
            this.text = text
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(px(16), px(8), px(16), px(8))
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        CmdDialog(this)
            .setTitle("Log • ${AppLog.buildLabel}")
            .setView(scroll)
            .setPositiveButton(tr("Kirim log", "Send log")) { _, _ -> shareLog() }
            .setNeutralButton(tr("Hapus log", "Clear log")) { _, _ -> AppLog.clear(); toast(tr("Log dihapus", "Log cleared")) }
            .setNegativeButton(tr("Tutup", "Close"), null)
            .show()
    }

    private fun shareLog() {
        try {
            val f = AppLog.exportFile(this)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Log ModSync Update ${AppLog.buildLabel}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, tr("Kirim log ke…", "Send log to…")))
        } catch (e: Exception) {
            AppLog.e("Gagal membagikan log", e)
            Toast.makeText(this, tr("Gagal membagikan log: ${e.message}", "Couldn't share the log: ${e.message}"), Toast.LENGTH_LONG).show()
        }
    }

    private fun fmtSize(b: Long): String = when {
        b >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024 * 1024))
        b >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024))
        b >= 1024 -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }

    /** Durasi yang enak dibaca: 45 dtk, 2 mnt 5 dtk, 1 jam 3 mnt. */
    private fun fmtDur(secs: Long): String = when {
        secs < 60 -> "$secs ${tr("dtk", "s")}"
        secs < 3600 -> "${secs / 60} ${tr("mnt", "min")}" + if (secs % 60 != 0L) " ${secs % 60} ${tr("dtk", "s")}" else ""
        else -> "${secs / 3600} ${tr("jam", "h")}" + if ((secs % 3600) / 60 != 0L) " ${(secs % 3600) / 60} ${tr("mnt", "min")}" else ""
    }

    private fun fmt(t: Long) = if (t <= 0) "-" else dateFmt.format(Date(t * 1000))

    private fun fmtMs(t: Long) = if (t <= 0) "-" else dateFmt.format(Date(t))

    /** Teks "label nilai ekor" dengan nilai disorot terang. */
    private fun hl(label: String, value: String, tail: String = ""): CharSequence {
        val sb = android.text.SpannableStringBuilder(label)
        val st = sb.length
        sb.append(value)
        sb.setSpan(android.text.style.ForegroundColorSpan(Hx.BRIGHT), st, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(tail)
        return sb
    }

    /** Baris "installed" di kartu mod: tepat, perkiraan (~), masih dibaca, atau tidak diketahui. */
    private fun installedLine(m: ModEntry): CharSequence = when {
        m.installedAt == 0L && m.sourceUri != null && installKey(m) !in estimateFailed -> {
            val l = mods.filter { it.game == m.game && it.sourceType == "folder" }
            hl("installed  : ", tr("dicek…", "checking…"), tr(" (membaca tanggal file ", " (reading file dates ") + "${l.count { it.installedAt != 0L }}/${l.size})")
        }
        m.installedAt == 0L -> hl("installed  : ", "unknown", tr(" (folder tidak terbaca)", " (can't read the folder)"))
        m.installedAt < 0 -> hl("installed  : ", "unknown", tr(" (file tanpa tanggal)", " (files have no date)"))
        m.installedEst -> hl("installed  : ", "~ " + SimpleDateFormat("dd MMM yyyy", Lang.locale).format(Date(m.installedAt)), tr(" (dari tanggal file)", " (from file dates)"))
        else -> hl("installed  : ", fmtMs(m.installedAt))
    }

    /** Isi kotak UPD_LOG di kartu mod. */
    private fun updLogText(m: ModEntry): CharSequence {
        // pemasangan lewat aplikasi juga mengisi lastUpdated: itu bukan update
        val onlyInstalled = m.sourceType == "folder" && !m.installedEst && m.installedAt > 0 && m.lastUpdated in 1..m.installedAt + 60_000
        val lu = if (onlyInstalled)
            hl("last_update: ", "never", tr(" (belum pernah diupdate)", " (not updated yet)"))
        else if (m.lastUpdated > 0)
            hl("last_update: ", fmtMs(m.lastUpdated), " (${m.lastUpdatedFiles} files)")
        else
            hl("last_update: ", "never", tr(" (belum pernah diupdate lewat app)", " (not updated by the app yet)"))
        return if (m.sourceType == "folder") android.text.TextUtils.concat(installedLine(m), "\n", lu) else lu
    }

    /** Teks UPD_LOG yang sedang tampil, supaya tanggal bisa muncul tanpa menggambar ulang seluruh daftar. */
    private val updLogViews = java.util.IdentityHashMap<ModEntry, TextView>()

    private fun installKey(m: ModEntry) = "${m.sourceUri}/${m.subPath}"

    /** Perkirakan tanggal pasang [m] dari file tertuanya, kalau belum tercatat. Dipanggil di luar thread utama. */
    private fun estimateInstalled(m: ModEntry, dir: Uri) {
        if (m.sourceType != "folder" || m.installedAt != 0L) return
        val t = ModFiles.oldestFile(this, dir)
        // paling lambat saat update pertama yang tercatat: waktu itu modnya sudah ada
        m.installedAt = if (t > 0 && m.lastUpdated > 0) minOf(t, m.lastUpdated) else t
        m.installedEst = true
    }

    private var estimating = false
    /** Folder yang tanggalnya gagal dibaca: tidak dicoba lagi sampai aplikasi dibuka ulang. */
    private val estimateFailed: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Mod yang sudah ada sebelum tanggal pasang dicatat: perkirakan sekali di latar, lalu disimpan. */
    private fun estimateAllInstalled() {
        val todo = mods.filter { it.sourceType == "folder" && it.installedAt == 0L && it.sourceUri != null && installKey(it) !in estimateFailed }
            .sortedBy { if (it.game == game.key) 0 else 1 } // game yang sedang dilihat dulu
        if (estimating || busy || todo.isEmpty()) return
        estimating = true
        val done = java.util.concurrent.ConcurrentLinkedQueue<ModEntry>()
        // tanggal yang baru didapat + hitungan di kartu yang sedang terlihat; sekali per detik supaya daftar tetap lancar digeser
        fun showDates() {
            while (true) { val m = done.poll() ?: break; updLogViews[m]?.text = updLogText(m) }
            val r = android.graphics.Rect()
            updLogViews.forEach { (m, v) -> if (m.sourceType == "folder" && m.installedAt == 0L && v.getGlobalVisibleRect(r)) v.text = updLogText(m) }
        }
        lifecycleScope.launch {
            var n = 0
            val reading = launch(Dispatchers.IO) {
                val roots = HashMap<String, Map<String, String>>() // isi folder induk, dibaca sekali saja
                for (m in todo) {
                    if (busy || !isActive) break // jangan berebut dengan update; dilanjutkan setelah selesai
                    try {
                        val root = Uri.parse(m.sourceUri)
                        val top = ModFiles.rootDocId(root)
                        val id = if (m.subPath.isEmpty()) top else roots.getOrPut(m.sourceUri!!) {
                            ModFiles.children(this@MainActivity, root, top).filter { it.isDir }.associate { it.name.lowercase() to it.id }
                        }[m.subPath.lowercase()] ?: throw Exception("folder tidak ada")
                        estimateInstalled(m, android.provider.DocumentsContract.buildDocumentUriUsingTree(root, id))
                        n++
                    } catch (e: Exception) {
                        AppLog.w("Tanggal pasang ${m.displayName} tidak terbaca: ${e.message}")
                        estimateFailed += installKey(m)
                    }
                    done += m
                }
            }
            try {
                var ticks = 0
                while (reading.isActive) {
                    kotlinx.coroutines.delay(1000)
                    showDates()
                    if (++ticks % 10 == 0) store.save(mods)
                }
            } finally {
                estimating = false
                if (n > 0) {
                    store.save(mods)
                    AppLog.i("Tanggal pasang diperkirakan untuk $n mod")
                }
            }
            showDates()
            if (n > 0 && sortMode == "installed") renderList()
        }
    }

    /** Ringkasan last_scan / last_update untuk game yang dipilih. */
    private fun renderSummary() {
        if (!::summaryText.isInitialized) return
        instanceRow.visibility = if (game == Game.RIMWORLD) View.VISIBLE else View.GONE
        if (game == Game.RIMWORLD) instanceLabel.text = currentInstance()?.let { Instances.label(this, it.mods) } ?: tr("ketuk untuk pilih", "tap to choose")
        val (scanT, scanN) = store.lastScan(game.key)
        val (updT, updN) = store.lastUpdate(game.key)
        val sb = android.text.SpannableStringBuilder()
        sb.append(hl("> last_scan  : ", if (scanT > 0) fmtMs(scanT) else "never", if (scanT > 0) " · $scanN mods" else ""))
        sb.append("\n")
        sb.append(hl("> last_update: ", if (updT > 0) fmtMs(updT) else "never", if (updT > 0) " · $updN mods" else ""))
        val local = visible.filter { it.sourceType == "folder" }
        if (local.isNotEmpty()) {
            sb.append("\n")
            if (activeUnknown()) {
                val a = sb.length
                sb.append(hl("> active     : ", tr("belum diketahui, ketuk untuk atur", "unknown, tap to set up"), ""))
                sb.setSpan(android.text.style.ForegroundColorSpan(Hx.AMBER), a + 15, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                // mod local_mods yang terpasang ikut dihitung
                val own = if (game == Game.RIMWORLD) localActive.values.toList() else emptyList()
                val states = local.map { it.active } + own
                val on = states.count { it == ActiveMods.ON }
                val off = states.count { it == ActiveMods.OFF }
                val lost = states.count { it == ActiveMods.UNKNOWN }
                sb.append(hl("> active     : ", tr("$on dari ${states.size} mod", "$on of ${states.size} mods"),
                    " · $off off" + (if (lost > 0) " · $lost ?" else "") + if (own.isNotEmpty()) " · ${own.size} local" else ""))
                if (on > 0) {
                    sb.append("  ")
                    val a = sb.length
                    sb.append("⧉")
                    sb.setSpan(CopyIconSpan(px(5).toFloat(), px(1).toFloat()), a, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        if (::updateAllButton.isInitialized) {
            fun n(l: List<ModEntry>) = if (l.isEmpty()) "" else " (${l.size})"
            updateAllButton.text = "UPDATE\nALL" + n(updatable())
            updateActiveButton.text = "UPDATE\nACTIVE" + n(updatable().filter { it.active == ActiveMods.ON })
        }
        val privN = visible.count { isPrivateMod(it) }
        if (privN > 0) {
            sb.append("\n")
            val a = sb.length
            sb.append(hl("> private    : ", "🔒 $privN mods", tr(" tidak publik di Workshop", " not public on the Workshop")))
            sb.setSpan(android.text.style.ForegroundColorSpan(Hx.PINK), a + 15, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        summaryText.text = sb
    }

    /** Ikon salin berbingkai di ujung baris active. */
    private class CopyIconSpan(private val pad: Float, private val stroke: Float) : android.text.style.ReplacementSpan() {
        override fun getSize(p: android.graphics.Paint, t: CharSequence, a: Int, b: Int, fm: android.graphics.Paint.FontMetricsInt?): Int {
            fm?.let { p.getFontMetricsInt(it) }
            return (p.measureText(t, a, b) + pad * 2).toInt()
        }

        override fun draw(c: android.graphics.Canvas, t: CharSequence, a: Int, b: Int, x: Float, top: Int, y: Int, bottom: Int, p: android.graphics.Paint) {
            val q = android.graphics.Paint(p).apply { color = Hx.BRIGHT }
            c.drawText(t, a, b, x + pad, y.toFloat(), q)
            q.apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = stroke; color = Hx.GREEN }
            val m = p.fontMetrics
            c.drawRoundRect(x + stroke, y + m.ascent, x + p.measureText(t, a, b) + pad * 2 - stroke, y + m.descent, pad * 0.7f, pad * 0.7f, q)
        }
    }

    /** Ketukan di tinggi [y] mengenai baris yang punya ikon salin (dengan sedikit kelonggaran untuk jari). */
    private fun onCopyLine(y: Float): Boolean {
        val text = summaryText.text as? android.text.Spanned ?: return false
        val l = summaryText.layout ?: return false
        val icon = text.getSpans(0, text.length, CopyIconSpan::class.java).firstOrNull() ?: return false
        val line = l.getLineForOffset(text.getSpanStart(icon))
        val mid = summaryText.totalPaddingTop + (l.getLineTop(line) + l.getLineBottom(line)) / 2f
        return kotlin.math.abs(y - mid) <= px(20)
    }

    private var lastRender = 0L
    private var renderPending = false

    /** Gambar ulang daftar mod, paling sering ~3x per detik (supaya tidak lag saat cek banyak mod). */
    private fun renderList() {
        if (renderPending) return
        val wait = 350L - (android.os.SystemClock.uptimeMillis() - lastRender)
        if (wait <= 0) {
            doRenderList()
        } else {
            renderPending = true
            ui.postDelayed({ renderPending = false; doRenderList() }, wait)
        }
    }

    private fun doRenderList() {
        renderSummary()
        lastRender = android.os.SystemClock.uptimeMillis()
        listContainer.removeAllViews()
        updLogViews.clear()
        // tombol ⇅ menampilkan filter & urutan aktif
        val fk = filterKind
        val sm = sortMode
        viewButton.text = "⇅ " + (if (fk == "all") "" else kindLabels.first { it.first == fk }.second.removePrefix("✗ ").removePrefix("!! ").removePrefix("✓ ").removePrefix("● ").removePrefix("○ ") + " · ") + sortShort(sm)
        val q = filterQuery.lowercase()
        val order = visible.withIndex().associate { it.value to it.index }
        val list = visible
            .filter { matchesKind(it, fk) }
            .filter { q.isEmpty() || it.displayName.lowercase().contains(q) || it.name.lowercase().contains(q) ||
                it.subPath.lowercase().contains(q) || it.workshopId.contains(q) || (it.remoteTitle?.lowercase()?.contains(q) == true) }
            .let { l ->
                when (sm) {
                    "active" -> l.sortedWith(compareBy({ when (it.active) { ActiveMods.ON -> 0; ActiveMods.OFF -> 2; else -> 1 } }, { severity(it) }))
                    "nameAsc" -> l.sortedBy { it.displayName.lowercase() }
                    "nameDesc" -> l.sortedByDescending { it.displayName.lowercase() }
                    "lastUpd" -> l.sortedByDescending { it.lastUpdated }
                    "wsUpd" -> l.sortedByDescending { it.remoteTime }
                    "size" -> l.sortedByDescending { it.remoteSize }
                    "installed" -> l.sortedByDescending { it.installedAt }
                    "added" -> l.sortedByDescending { order[it] ?: 0 }
                    // bawaan: merah (gagal / ID belum ketemu) → kuning (ada update) → lainnya
                    else -> l.sortedBy { severity(it) }
                }
            }
        if (list.isEmpty() && visible.isNotEmpty()) {
            listContainer.addView(term(tr("> 0 mod cocok", "> 0 mods match") + (if (q.isNotEmpty()) " \"$filterQuery\"" else "") + "\n\n[ " + tr("hapus filter", "clear filter") + " ]", 11.5f, Hx.DIM).apply {
                gravity = Gravity.CENTER
                setPadding(px(10), px(24), px(10), px(24))
                background = boxBg(0x00000000, Hx.DARK)
                setOnClickListener { filterKind = "all"; grepInput.setText(""); renderList() }
            })
            return
        }
        val anim = animateList
        animateList = false
        if (list.isEmpty()) {
            val hint = if (game == Game.ZOMBOID)
                "> no mods loaded for PROJECT ZOMBOID\n\n" + tr(
                    "[+] FOLDER : pilih folder Zomboid/mods (mis. di Zomdroid). ID Workshop dicari otomatis.\n" +
                    "[+] LINK/ID: tempel link Workshop untuk download baru.\n\n> lalu tekan SCAN UPDATE_",
                    "[+] FOLDER : pick the Zomboid/mods folder (e.g. in Zomdroid). Workshop IDs are found automatically.\n" +
                    "[+] LINK/ID: paste a Workshop link to download a new mod.\n\n> then press SCAN UPDATE_")
            else if (game == Game.KENSHI)
                "> no mods loaded for KENSHI\n\n" + tr(
                    "[+] FOLDER : pilih folder instance KenshiDroid (KenshiDroid → instances → nama instance)\n" +
                    "             atau folder mods di dalamnya. Mod baru dipasang ke mods/<Nama Mod>.\n" +
                    "[+] INSTALL: cari mod Workshop Kenshi lalu pasang.\n\n> lalu tekan SCAN UPDATE_",
                    "[+] FOLDER : pick your KenshiDroid instance folder (KenshiDroid → instances → instance name)\n" +
                    "             or the mods folder inside it. New mods go to mods/<Mod Name>.\n" +
                    "[+] INSTALL: search Kenshi Workshop mods and install.\n\n> then press SCAN UPDATE_")
            else
                "> no mods loaded for RIMWORLD\n\n" + tr(
                    "[+] FOLDER : pilih folder 1 mod, atau folder Mods berisi banyak mod.\n" +
                    "[+] ZIP    : pilih zip mod lama.\n" +
                    "[+] LINK/ID: tempel link Workshop untuk download baru.\n\n> lalu tekan SCAN UPDATE_",
                    "[+] FOLDER : pick one mod folder, or a Mods folder with many mods.\n" +
                    "[+] ZIP    : pick an old mod zip.\n" +
                    "[+] LINK/ID: paste a Workshop link to download a new mod.\n\n> then press SCAN UPDATE_")
            val v = ScanReveal(this).apply {
                addView(term(hint, 12f, Hx.DIM).apply { setPadding(px(2), px(18), px(2), 0); setLineSpacing(px(3).toFloat(), 1f) })
            }
            listContainer.addView(v)
            if (anim) v.reveal(150, 600)
            return
        }
        list.forEachIndexed { i, m ->
            val card = try {
                modCard(m)
            } catch (e: Exception) {
                AppLog.e("Gagal menampilkan kartu ${m.workshopId} (${m.name}) status='${m.status}'", e)
                return@forEachIndexed
            }
            listContainer.addView(card)
            if (anim && i < 14) card.reveal(120L + i * 70L, 380)
        }
    }

    private fun isFailed(m: ModEntry) =
        StatusKind.isFailed(m.status)

    private fun severity(m: ModEntry) = when {
        isFailed(m) -> 0
        m.updateAvailable || StatusKind.isHidden(m.status) -> 1
        else -> 2
    }

    private fun activeBadge(on: Boolean): View = term(if (on) "● ACTIVE" else "○ OFF", 9f, if (on) Hx.ON_GREEN else Hx.OFF, bold = true).apply {
        setPadding(px(7), px(2), px(7), px(2))
        background = boxBg(if (on) Hx.GREEN else 0x00000000, if (on) Hx.GREEN else Hx.OFF, 9)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(6); topMargin = px(1) }
    }

    private fun modCard(m: ModEntry): ScanReveal {
        val hidden = StatusKind.isHidden(m.status)
        val private = isPrivateMod(m)
        // Kenshi: plugin RE_Kenshi (.dll) tidak jalan di KenshiDroid (MeitouClient)
        val dllWarn = m.game == Game.KENSHI.key && m.hasDll
        val accent = when {
            hidden -> Hx.PINK
            m.updateAvailable -> Hx.AMBER
            StatusKind.isFailed(m.status) -> Hx.RED
            dllWarn -> Hx.AMBER
            else -> Hx.GREEN
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(10), px(12), px(10))
        }
        val titleText = android.text.SpannableStringBuilder(m.displayName + (if (m.isNew) "  [NEW]" else ""))
        if (private) {
            val a = titleText.length
            titleText.append("  🔒 PRIVATE")
            titleText.setSpan(android.text.style.ForegroundColorSpan(Hx.PINK), a, titleText.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            titleText.setSpan(android.text.style.RelativeSizeSpan(0.7f), a, titleText.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        titleText.append("  ⧉")
        val title = term(titleText, 14f, Hx.BRIGHT, bold = true).apply {
            // ketuk = salin nama, tekan lama = menu (salin folder, cari di Workshop, buka halaman)
            setOnClickListener {
                copyText(m.displayName, tr("Nama mod", "Mod name"))
                // belum punya ID: langsung buka pencarian Workshop dengan nama mod ini
                if (m.workshopId.isBlank()) openUrl(workshopSearchUrl(m.displayName))
            }
            setOnLongClickListener { modMenu(m); true }
        }
        box.addView(if (m.active == ActiveMods.UNKNOWN) title else LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(activeBadge(m.active == ActiveMods.ON))
        })
        val src = when (m.sourceType) {
            "folder" -> "folder"
            "zip" -> "zip"
            else -> "link"
        }
        val ver = when {
            m.installedVersion.isEmpty() -> "UNKNOWN"
            m.installedVersion == OUTDATED -> "OUTDATED"
            m.remoteVersion.isEmpty() || m.installedVersion == m.remoteVersion -> "MATCH"
            else -> "OUTDATED"
        }
        val size = if (m.remoteSize > 0) " · ${fmtSize(m.remoteSize)}" else ""
        val extra = if (m.game == Game.ZOMBOID.key) {
            "\nmod_folder: ${m.subPath.ifBlank { "-" }}" + (m.remoteTitle?.let { "\nworkshop_item: $it" } ?: "")
        } else ""
        box.addView(term(
            "id:${m.workshopId.ifBlank { "?" }} · src:$src$size\n" +
                (if (hidden) tr("workshop: 🔒 belum publik (alpha / hidden)", "workshop: 🔒 not public (alpha / hidden)")
                else "workshop_updated: ${fmt(m.remoteTime)}\nlocal_version: $ver") + extra,
            10.5f, Hx.DIM,
        ).apply { setLineSpacing(px(2).toFloat(), 1f); setPadding(0, px(4), 0, 0) })
        val statusText = when {
            hidden -> "🔒 " + StatusText.localize(m.status) + tr("\n   dicek ulang tiap SCAN UPDATE · tidak ikut UPDATE ALL", "\n   re-checked on every SCAN UPDATE · skipped by UPDATE ALL")
            m.updateAvailable -> "!! " + StatusText.localize(m.status)
            StatusKind.isOk(m.status) -> "✓ " + StatusText.localize(m.status)
            StatusKind.isFailed(m.status) -> "✗ " + StatusText.localize(m.status)
            else -> "> " + StatusText.localize(m.status)
        }
        if (m.sourceType != "none" || m.lastUpdated > 0) {
            // warna & kecepatan cahaya ikut status: merah cepat ⚠, kuning normal, hijau lambat
            val hudMode = when {
                hidden -> HudBox.Mode.PRIVATE
                StatusKind.isFailed(m.status) -> HudBox.Mode.DANGER
                m.updateAvailable -> HudBox.Mode.UPDATE
                StatusKind.isOk(m.status) -> HudBox.Mode.OK
                else -> HudBox.Mode.INFO
            }
            box.addView(HudBox(this, "UPD_LOG", mode = hudMode).apply { addView(term(updLogText(m), 10.5f, Hx.DIM).also { updLogViews[m] = it }) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(2)
                })
        }
        box.addView(term(statusText, 11.5f, accent, bold = true).apply {
            setPadding(0, px(6), 0, px(6))
            Hx.glow(this, accent, 8f)
        })
        if (dllWarn) box.addView(term(
            tr("⚠ plugin .dll (RE_Kenshi): tidak jalan di KenshiDroid. Cari versi [Meitou Client] di Workshop.",
                "⚠ .dll plugin (RE_Kenshi): won't run in KenshiDroid. Look for a [Meitou Client] version on the Workshop."),
            10.5f, Hx.AMBER,
        ).apply { setPadding(0, 0, 0, px(6)) })
        val label = if (m.sourceType == "none") "DOWNLOAD" else "UPDATE"
        // mod alpha/hidden (RimWorld, folder): tombol REPLACE ganti UPDATE
        val canReplace = hidden && m.game == Game.RIMWORLD.key && m.sourceType == "folder"
        val bUpdate = if (canReplace) button("REPLACE", small = true) { askReplace(m) }.apply { isEnabled = !busy }
        else button(label, small = true) { updateMods(listOf(m)) }.apply {
            isEnabled = !busy && !hidden && m.workshopId.isNotBlank() && !StatusKind.isSuspect(m.status) && (m.updateAvailable || m.sourceType == "none" || m.installedVersion.isEmpty())
        }
        val bForce = button("FORCE", small = true) {
            CmdDialog(this).setTitle(tr("Download ulang?", "Download again?"))
                .setMessage(tr("Download ulang ${m.displayName} dari Workshop walaupun sudah terbaru?", "Download ${m.displayName} from the Workshop again even though it's up to date?"))
                .setPositiveButton("Ya") { _, _ -> updateMods(listOf(m)) }
                .setNegativeButton(tr("Batal", "Cancel"), null).show()
        }.apply { isEnabled = !busy && !hidden && m.workshopId.isNotBlank() && !StatusKind.isSuspect(m.status) }
        val needSearch = m.game == Game.ZOMBOID.key && m.sourceType == "folder" && (m.workshopId.isBlank() || StatusKind.isSuspect(m.status))
        val bId = button(if (needSearch) "FIND ID" else "EDIT ID", small = true) {
            if (needSearch) {
                CmdDialog(this).setTitle("ID Workshop: ${m.displayName}")
                    .setPositiveButton(tr("Cari otomatis", "Auto search")) { _, _ -> reverifyIds(listOf(m)) }
                    .setNegativeButton(tr("Isi manual", "Enter manually")) { _, _ -> askEditId(m) }
                    .setNeutralButton(tr("Batal", "Cancel"), null).show()
            } else {
                askEditId(m)
            }
        }.apply { isEnabled = !busy }
        val bDel = button("DEL", small = true) { askDelete(m) }.apply { isEnabled = !busy }
        box.addView(row(bUpdate, bForce, bId, bDel).apply { setPadding(0, 0, 0, 0) })

        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = boxBg()
            addView(View(this@MainActivity).apply {
                setBackgroundColor(if (private) Hx.PINK else accent)
            }, LinearLayout.LayoutParams(px(2), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                topMargin = px(8); bottomMargin = px(8)
            })
            addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (m.active == ActiveMods.OFF) alpha = 0.66f
        }
        return ScanReveal(this).apply {
            addView(inner)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            }
        }
    }

    // ------------------------------------------------------------------ salin & cari

    /** Variasi kata kunci pencarian: judul mod.info, nama folder, nama folder dipisah per kata, id mod. */
    private fun searchQueries(m: ModEntry): List<String> {
        fun split(s: String) = s.replace(Regex("""([a-z])([A-Z])"""), "$1 $2")
            .replace(Regex("""([A-Za-z])(\d)"""), "$1 $2")
            .replace(Regex("""[_\-.]+"""), " ").trim()
        return listOf(m.name, m.subPath, split(m.subPath), m.modId, split(m.modId), split(m.name))
            .map { it.trim() }
            .filter { it.length >= 3 }
            .distinctBy { it.lowercase() }
    }

    private fun copyText(text: String, label: String) {
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        Toast.makeText(this, tr("$label disalin: $text", "$label copied: $text"), Toast.LENGTH_SHORT).show()
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast(tr("Tidak bisa membuka browser: ${e.message}", "Can't open the browser: ${e.message}"))
        }
    }

    private fun workshopSearchUrl(q: String) =
        "https://steamcommunity.com/workshop/browse/?appid=${game.appId}&searchtext=" +
            java.net.URLEncoder.encode(q, "UTF-8") + "&browsesort=textsearch&section=readytouseitems"

    private fun modMenu(m: ModEntry) {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += tr("Salin nama mod", "Copy mod name") to { copyText(m.displayName, tr("Nama mod", "Mod name")) }
        if (m.subPath.isNotBlank() && m.subPath != m.displayName) items += tr("Salin nama folder", "Copy folder name") to { copyText(m.subPath, tr("Nama folder", "Folder name")) }
        if (m.modId.isNotBlank()) items += tr("Salin id mod (mod.info)", "Copy mod id (mod.info)") to { copyText(m.modId, tr("ID mod", "Mod ID")) }
        if (m.workshopId.isNotBlank()) items += tr("Salin ID Workshop", "Copy Workshop ID") to { copyText(m.workshopId, tr("ID Workshop", "Workshop ID")) }
        items += tr("Cari di Steam Workshop", "Search Steam Workshop") to { openUrl(workshopSearchUrl(m.displayName)) }
        if (m.workshopId.isNotBlank()) items += tr("Buka halaman Workshop", "Open Workshop page") to {
            openUrl("https://steamcommunity.com/sharedfiles/filedetails/?id=${m.workshopId}")
        }
        if (m.game == Game.ZOMBOID.key && m.sourceType == "folder") items += tr("Cari ID otomatis lagi", "Auto-find ID again") to { reverifyIds(listOf(m)) }
        items += tr("Isi / ubah ID Workshop", "Set / change Workshop ID") to { askEditId(m) }
        if (m.game == Game.RIMWORLD.key && m.sourceType == "folder") items += tr("REPLACE: ganti isi dari zip / folder", "REPLACE: replace contents from zip / folder") to { askReplace(m) }
        CmdDialog(this)
            .setTitle(m.displayName)
            .setItems(items.map { "> " + it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    // ------------------------------------------------------------------ local_mods

    private var localDialog: android.app.Dialog? = null

    private fun modsRootDoc(): DocumentFile? = installRootUri()?.let { DocumentFile.fromTreeUri(this, Uri.parse(it)) }

    private fun showLocalMods() {
        if (game != Game.RIMWORLD) {
            CmdDialog(this).setTitle("local_mods · ${game.title.uppercase()}")
                .setMessage(tr("local_mods baru tersedia untuk RimWorld.", "local_mods is RimWorld-only for now."))
                .setPositiveButton("OK", null).show()
            return
        }
        if (LocalMods.treeUri(this) == null) {
            CmdDialog(this)
                .setTitle("📁 local_mods")
                .setMessage(tr("Pilih folder untuk menyimpan zip mod lokal, mis. Documents/ModSync/local_mods (buat folder baru di pemilih).\n\nZip tetap aman walaupun aplikasi di-uninstall.",
                    "Choose a folder to keep your local mod zips, e.g. Documents/ModSync/local_mods (create a new folder in the picker).\n\nThe zips stay safe even if the app is uninstalled."))
                .setNeutralButton(tr("Batal", "Cancel"), null)
                .setPositiveButton(tr("Pilih folder", "Choose folder")) { _, _ -> pickLocalTree.launch(null) }
                .show()
            return
        }
        lifecycleScope.launch {
            val records = LocalMods.load(this@MainActivity)
            val (folders, versions) = withContext(Dispatchers.IO) {
                val f = try { modsRootDoc()?.let { r -> r.listFiles().filter { it.isDirectory }.mapNotNull { it.name?.lowercase() }.toSet() } } catch (_: Exception) { null }
                val v = records.associate { r -> r.packageId to (try { LocalMods.versions(this@MainActivity, r.packageId).size } catch (_: Exception) { 0 }) }
                f.orEmpty() to v
            }
            refreshActive()
            if (isFinishing) return@launch
            val where = currentInstance()?.let { Instances.label(this@MainActivity, it.mods) } ?: "Mods"
            localDialog?.dismiss()
            val body = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                val old = versions.values.sumOf { (it - 1).coerceAtLeast(0) }
                addView(term(tr("zip disimpan di folder pilihanmu · ${records.size} mod · $old versi lama", "zips kept in your folder · ${records.size} mods · $old older versions"), 10.5f, Hx.DIM))
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, px(8), 0, px(4))
                    addView(button("[+] IMPORT ZIP", solid = true, small = true) { localZipFor = null; pickLocalZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(8) })
                    addView(button(tr("PINDAHKAN DARI DAFTAR", "MOVE FROM LIST"), small = true) { moveToLocal() })
                })
                if (records.isEmpty()) addView(term(tr("> belum ada mod lokal. Tekan [+] IMPORT ZIP.", "> no local mods yet. Tap [+] IMPORT ZIP."), 11f, Hx.DIM).apply { setPadding(0, px(8), 0, 0) })
                records.sortedBy { it.name.lowercase() }.forEach { r ->
                    val here = LocalMods.isInstalled(folders, r)
                    val inner = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        val t = android.text.SpannableStringBuilder(r.name)
                        val a = t.length
                        t.append("  📁 LOCAL")
                        t.setSpan(android.text.style.ForegroundColorSpan(Hx.BLUE), a, t.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        t.setSpan(android.text.style.RelativeSizeSpan(0.7f), a, t.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        val state = localActive[r.packageId]?.takeIf { here && it != ActiveMods.UNKNOWN }
                        addView(LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            addView(term(t, 13f, Hx.BRIGHT, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            if (state != null) addView(activeBadge(state == ActiveMods.ON))
                        })
                        addView(term("${r.packageId} · v${r.version}", 10.5f, Hx.DIM))
                        addView(term(tr("dipasang: ", "installed: ") + dateFmt.format(Date(r.installedAt)) + " · ${r.folder}", 10.5f, Hx.DIM))
                        addView(term(if (here) tr("✓ terpasang di $where", "✓ installed in $where") else tr("⚠ belum ada di $where", "⚠ missing from $where"), 11f, if (here) Hx.GREEN else Hx.AMBER, bold = true))
                        addView(LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            setPadding(0, px(6), 0, 0)
                            val lp = { LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = px(6) } }
                            if (here) addView(button("UPDATE ZIP", small = true) { localZipFor = r.packageId; pickLocalZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, lp())
                            else addView(button("INSTALL", solid = true, small = true) { useLocalVersion(r, null) }, lp())
                            addView(button(tr("VERSI", "VERSIONS"), small = true) { showLocalVersions(r) }, lp())
                            addView(button("DEL", small = true) { deleteLocal(r, here) }, lp())
                        })
                    }
                    addView(HudBox(this@MainActivity, "LOCAL", mode = HudBox.Mode.LOCAL).apply { addView(inner) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
                }
            }
            localDialog = CmdDialog(this@MainActivity)
                .setTitle("📁 local_mods · RIMWORLD")
                .setRawView(body)
                .setNeutralButton(tr("Folder", "Folder")) { _, _ -> pickLocalTree.launch(null) }
                .setPositiveButton(tr("Tutup", "Close"), null)
                .show()
        }
    }

    /** Import zip: mod baru, atau versi baru dari mod [forPkg] (UPDATE ZIP). */
    private fun importLocalZip(uri: Uri, forPkg: String?) {
        lifecycleScope.launch {
            toast(tr("Membaca zip…", "Reading zip…"))
            val found = withContext(Dispatchers.IO) {
                try { Result.success(LocalMods.findMods(ModReplace.fromZip(this@MainActivity, uri))) } catch (e: Exception) { Result.failure(e) }
            }.getOrElse { e ->
                CmdDialog(this@MainActivity).setTitle(tr("Zip tidak bisa dibaca", "Can't read the zip")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                return@launch
            }
            if (found.isEmpty()) {
                CmdDialog(this@MainActivity).setTitle(tr("Bukan mod RimWorld", "Not a RimWorld mod"))
                    .setMessage(tr("Tidak ada About/About.xml (dengan packageId) di dalam zip.", "No About/About.xml (with a packageId) inside the zip.")).setPositiveButton("OK", null).show()
                return@launch
            }
            if (forPkg != null && found.none { it.packageId == forPkg }) {
                CmdDialog(this@MainActivity).setTitle(tr("Mod berbeda!", "Different mod!"))
                    .setMessage(tr("Zip ini berisi ${found.joinToString { it.packageId }}, bukan $forPkg.\nTidak ada yang diganti.", "This zip has ${found.joinToString { it.packageId }}, not $forPkg.\nNothing was replaced."))
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val list = if (forPkg != null) found.filter { it.packageId == forPkg } else found
            val records = LocalMods.load(this@MainActivity)
            val lines = list.joinToString("\n") { f ->
                val r = records.firstOrNull { it.packageId == f.packageId }
                if (r != null) "> ${f.name}: v${r.version} → v${f.version}" else "> ${f.name} (${f.packageId}) v${f.version} · " + tr("baru", "new")
            }
            CmdDialog(this@MainActivity)
                .setTitle(if (forPkg != null) "update \"${list.first().name}\"" else "import · ${list.size} mod")
                .setMessage(lines + tr("\n\nFolder di Mods diganti, versi lama disimpan (maks. ${LocalMods.KEEP}).", "\n\nThe Mods folder is replaced, older versions are kept (max ${LocalMods.KEEP})."))
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .setPositiveButton(if (forPkg != null) "UPDATE" else "IMPORT") { _, _ -> runLocalInstall(list) }
                .show()
        }
    }

    /** Simpan zip + pasang ke Mods untuk setiap mod (folder lama dengan packageId sama dipakai ulang → tidak dobel). */
    private fun runLocalInstall(list: List<LocalMods.Found>, keepZip: Boolean = true) {
        val modsRoot = modsRootDoc()
        if (modsRoot == null) {
            CmdDialog(this).setTitle(tr("Pilih folder Mods", "Choose the Mods folder"))
                .setMessage(tr("Folder Mods RimWorld belum diketahui. Pilih folder Mods-nya.", "The RimWorld Mods folder isn't known yet. Choose the Mods folder."))
                .setNeutralButton(tr("Batal", "Cancel"), null)
                .setPositiveButton(tr("Pilih", "Choose")) { _, _ -> afterOutputPicked = { runLocalInstall(list, keepZip) }; pickOutput.launch(null) }
                .show()
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val records = LocalMods.load(this@MainActivity)
                    list.forEach { f ->
                        val r = records.firstOrNull { it.packageId == f.packageId }
                        val folder = r?.folder?.takeIf { it.isNotBlank() }
                            ?: LocalMods.findInstalled(this@MainActivity, modsRoot, f.packageId)
                            ?: f.root.name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        if (keepZip) LocalMods.store(this@MainActivity, f)
                        LocalMods.install(this@MainActivity, modsRoot, f, folder)
                        if (r != null) { r.name = f.name; r.version = f.version; r.folder = folder; r.installedAt = System.currentTimeMillis() }
                        else records += LocalMods.Record(f.packageId, f.name, f.version, folder, System.currentTimeMillis())
                        AppLog.i("local_mods: ${f.packageId} v${f.version} → Mods/$folder")
                    }
                    LocalMods.save(this@MainActivity, records)
                    null
                } catch (e: Exception) {
                    e
                }
            }
            if (isFinishing) return@launch
            // mod lokal tidak lagi tampil di daftar Workshop (kartu merah "ID tidak ketemu")
            val folders = PlayTime.localFolders
            if (mods.removeAll { it.game == Game.RIMWORLD.key && it.workshopId.isBlank() && it.subPath.lowercase() in folders }) store.save(mods)
            renderList()
            if (result != null) {
                AppLog.e("local_mods gagal", result)
                CmdDialog(this@MainActivity).setTitle(tr("Gagal", "Failed")).setMessage(result.message ?: result.toString()).setPositiveButton("OK", null).show()
            } else {
                toast(tr("${list.size} mod lokal dipasang ✓ · restart RimWorld", "${list.size} local mod(s) installed ✓ · restart RimWorld"))
                showLocalMods()
            }
        }
    }

    private fun showLocalVersions(r: LocalMods.Record) {
        lifecycleScope.launch {
            val vs = withContext(Dispatchers.IO) { try { LocalMods.versions(this@MainActivity, r.packageId) } catch (_: Exception) { emptyList() } }
            if (vs.isEmpty()) { toast(tr("Belum ada zip tersimpan untuk mod ini", "No saved zip for this mod yet")); return@launch }
            val labels = vs.map { d ->
                val v = LocalMods.versionName(d)
                (if (v == r.version) "● " else "○ ") + "v$v · " + dateFmt.format(Date(d.lastModified())) + if (v == r.version) tr(" · terpasang", " · installed") else ""
            }
            CmdDialog(this@MainActivity)
                .setTitle(tr("versi · ${r.name}", "versions · ${r.name}"))
                .setMessage(tr("Pilih versi untuk dipasang (maks. ${LocalMods.KEEP} disimpan).", "Pick a version to install (max ${LocalMods.KEEP} kept)."))
                .setItems(labels.toTypedArray()) { _, i -> useLocalVersion(r, vs[i]) }
                .setPositiveButton(tr("Tutup", "Close"), null)
                .show()
        }
    }

    /** Pasang versi tersimpan [doc] (null = versi terbaru) — untuk INSTALL ulang dan rollback. */
    private fun useLocalVersion(r: LocalMods.Record, doc: DocumentFile?) {
        lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) {
                try {
                    val d = doc ?: LocalMods.versions(this@MainActivity, r.packageId).firstOrNull() ?: throw Exception(tr("Tidak ada zip tersimpan", "No saved zip"))
                    Result.success(LocalMods.extract(this@MainActivity, d))
                } catch (e: Exception) { Result.failure(e) }
            }.getOrElse { e ->
                CmdDialog(this@MainActivity).setTitle(tr("Gagal", "Failed")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                return@launch
            }
            runLocalInstall(listOf(f), keepZip = false)
        }
    }

    private fun deleteLocal(r: LocalMods.Record, installed: Boolean) {
        val opts = mutableListOf(tr("Hapus dari local_mods (zip), folder di Mods tetap", "Remove from local_mods (zips), keep the Mods folder"))
        if (installed) opts += tr("Hapus zip + folder di Mods", "Remove zips + the Mods folder")
        CmdDialog(this)
            .setTitle("DEL · ${r.name}")
            .setItems(opts.toTypedArray()) { _, i ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        try {
                            LocalMods.deleteZips(this@MainActivity, r.packageId)
                            if (i == 1) modsRootDoc()?.findFile(r.folder)?.delete()
                        } catch (e: Exception) { AppLog.w("Hapus mod lokal: ${e.message}") }
                    }
                    LocalMods.save(this@MainActivity, LocalMods.load(this@MainActivity).filter { it.packageId != r.packageId })
                    AppLog.i("local_mods: ${r.packageId} dihapus" + if (i == 1) " (+ folder Mods)" else "")
                    showLocalMods()
                }
            }
            .setPositiveButton(tr("Batal", "Cancel"), null)
            .show()
    }

    /** Mod tanpa ID Workshop di daftar utama (mis. buatan sendiri) → pindahkan ke local_mods. */
    private fun moveToLocal() {
        val cands = visible.filter { it.workshopId.isBlank() && (it.sourceType == "folder" || it.sourceType == "zip") }
        if (cands.isEmpty()) { toast(tr("Tidak ada mod tanpa ID Workshop di daftar", "No mods without a Workshop ID in the list")); return }
        CmdDialog(this)
            .setTitle(tr("pindahkan ke local_mods", "move to local_mods"))
            .setItems(cands.map { "${it.displayName} · src:${it.sourceType}" }.toTypedArray()) { _, i ->
                val m = cands[i]
                lifecycleScope.launch {
                    val f = withContext(Dispatchers.IO) {
                        try {
                            val base = if (m.sourceType == "zip") ModReplace.fromZip(this@MainActivity, Uri.parse(m.sourceUri))
                            else ModFiles.locateFolder(this@MainActivity, m)?.let { ModReplace.fromTree(this@MainActivity, it.uri) }
                                ?: throw Exception(tr("Folder mod tidak ditemukan", "Mod folder not found"))
                            Result.success(LocalMods.findMods(base).firstOrNull() ?: throw Exception(tr("Tidak ada About/About.xml", "No About/About.xml")))
                        } catch (e: Exception) { Result.failure(e) }
                    }.getOrElse { e ->
                        CmdDialog(this@MainActivity).setTitle(tr("Gagal", "Failed")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                        return@launch
                    }
                    // entri lama dibuang dari daftar Workshop; mod dipasang/diganti di Mods lewat local_mods
                    mods.remove(m)
                    store.save(mods)
                    runLocalInstall(listOf(f))
                }
            }
            .setPositiveButton(tr("Batal", "Cancel"), null)
            .show()
    }

    // ------------------------------------------------------------------ REPLACE

    private fun askReplace(m: ModEntry) {
        if (busy) return
        replaceTarget = m
        CmdDialog(this)
            .setTitle("REPLACE · ${m.displayName}")
            .setMessage(tr("Ganti isi mod ini dengan versi baru dari HP (mis. dari Discord pembuatnya).\nFolder lama diganti di tempat yang sama, tidak ada folder dobel.",
                "Replace this mod's contents with a new version from your phone (e.g. from the author's Discord).\nThe old folder is replaced in place, no duplicate folders."))
            .setItems(arrayOf(tr("File zip", "Zip file"), tr("Folder", "Folder"))) { _, i ->
                if (i == 0) pickReplaceZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                else pickReplaceFolder.launch(null)
            }
            .show()
    }

    private fun doReplace(m: ModEntry, uri: Uri, zip: Boolean) {
        lifecycleScope.launch {
            toast(tr("Membaca mod baru…", "Reading the new mod…"))
            val prep = withContext(Dispatchers.IO) {
                try {
                    val base = if (zip) ModReplace.fromZip(this@MainActivity, uri) else ModReplace.fromTree(this@MainActivity, uri)
                    val root = ModReplace.findModRoot(base)
                        ?: throw Exception(tr("Tidak ada About/About.xml di dalamnya: ini bukan mod RimWorld.", "No About/About.xml inside: this isn't a RimWorld mod."))
                    val target = ModFiles.locateFolder(this@MainActivity, m)
                        ?: throw Exception(tr("Folder mod lama tidak ditemukan. SCAN UPDATE dulu.", "The old mod folder wasn't found. Run SCAN UPDATE first."))
                    Result.success(Triple(root, target, ModReplace.packageIdOf(root) to ModReplace.packageIdOf(this@MainActivity, target)))
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            prep.onFailure { e ->
                AppLog.e("REPLACE ${m.displayName} gagal disiapkan", e)
                CmdDialog(this@MainActivity).setTitle(tr("REPLACE dibatalkan", "REPLACE cancelled")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
            }
            val (root, target, ids) = prep.getOrNull() ?: return@launch
            val (newPkg, oldPkg) = ids
            if (newPkg != null && oldPkg != null && newPkg != oldPkg) {
                CmdDialog(this@MainActivity)
                    .setTitle(tr("Mod berbeda!", "Different mod!"))
                    .setMessage(tr("File yang dipilih adalah mod lain:\n  baru: $newPkg\n  lama: $oldPkg\n\nTidak ada yang diganti.", "The chosen files are a different mod:\n  new: $newPkg\n  old: $oldPkg\n\nNothing was replaced."))
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            CmdDialog(this@MainActivity)
                .setTitle("REPLACE · ${m.displayName}?")
                .setMessage(tr("Folder \"${target.name}\" akan dikosongkan lalu diisi versi baru (${newPkg ?: "packageId ?"}).", "Folder \"${target.name}\" will be emptied and filled with the new version (${newPkg ?: "packageId ?"})."))
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .setPositiveButton("REPLACE") { _, _ -> runReplace(m, root, target, newPkg) }
                .show()
        }
    }

    private fun runReplace(m: ModEntry, root: File, target: DocumentFile, pkg: String?) = job {
        setBusy(true, "REPLACE")
        panel.start("REPLACE", m.displayName, tr("SALIN", "COPY"))
        try {
            var files = 0
            withContext(Dispatchers.IO) {
                try { estimateInstalled(m, target.uri) } catch (e: Exception) { AppLog.w("Tanggal pasang tidak terbaca: ${e.message}") }
                ModFiles.replaceFolder(this@MainActivity, target, root, { msg -> runOnUiThread { panel.log("COPY", msg) } }) { done, total, _, _ ->
                    files = total
                    runOnUiThread { panel.fraction(done.toFloat() / total.coerceAtLeast(1)) }
                }
            }
            m.lastUpdated = System.currentTimeMillis()
            m.lastUpdatedFiles = files
            store.save(mods)
            AppLog.i("REPLACE ${m.displayName}: $files file dari pilihan pengguna ke ${target.name}")
            // salinan lain dengan packageId sama di folder Mods?
            val dups = if (pkg == null) emptyList() else withContext(Dispatchers.IO) {
                try { target.parentFile?.let { ModReplace.duplicates(this@MainActivity, it, pkg, target.name ?: "") }.orEmpty() } catch (_: Exception) { emptyList() }
            }
            panel.fraction(1f)
            panel.log("DONE", tr("Diganti ✓ ($files file)", "Replaced ✓ ($files files)"), ok = "OK")
            renderList()
            if (dups.isNotEmpty()) CmdDialog(this@MainActivity)
                .setTitle(tr("Ada salinan dobel", "Duplicate copies found"))
                .setMessage(tr("Folder lain dengan mod yang sama ($pkg):\n" + dups.joinToString("\n") { "  • $it" } + "\n\nRimWorld bisa bermasalah kalau ada dua. Hapus salah satunya.",
                    "Other folders with the same mod ($pkg):\n" + dups.joinToString("\n") { "  • $it" } + "\n\nRimWorld may misbehave with two copies. Delete one of them."))
                .setPositiveButton("OK", null).show()
            else toast(tr("${m.displayName} diganti ✓", "${m.displayName} replaced ✓"))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLog.e("REPLACE ${m.displayName} gagal", e)
            panel.log("ERR", e.message ?: e.toString(), error = true)
            panel.aborted()
        } finally {
            setBusy(false)
        }
    }

    // ------------------------------------------------------------------ hapus mod

    private fun askDelete(m: ModEntry) {
        val hasFiles = m.sourceType == "folder" || m.sourceType == "zip"
        val b = CmdDialog(this)
            .setTitle("DEL · ${m.displayName}")
            .setMessage(
                if (hasFiles) tr("Hapus dari daftar saja, atau hapus juga file mod-nya dari HP?\n\n" +
                    "Kalau file dihapus, mod ini hilang dari game.", "Remove from the list only, or also delete the mod files from your phone?\n\n" +
                    "If the files are deleted, this mod disappears from the game.") + (if (m.sourceType == "zip") tr("\n(file zip-nya yang dihapus)", "\n(the zip file is deleted)") else "")
                else tr("Hapus mod ini dari daftar?", "Remove this mod from the list?")
            )
            .setNeutralButton(tr("Batal", "Cancel"), null)
            .setNegativeButton(tr("Dari daftar saja", "List only")) { _, _ -> removeFromList(m) }
        if (hasFiles) {
            b.setPositiveButton(tr("Hapus file juga", "Delete files too")) { _, _ ->
                CmdDialog(this)
                    .setTitle(tr("Yakin hapus permanen?", "Delete permanently?"))
                    .setMessage(tr("Folder/file mod \"${m.displayName}\" akan dihapus dari HP dan tidak bisa dikembalikan.", "The mod folder/file \"${m.displayName}\" will be deleted from your phone and can't be restored."))
                    .setPositiveButton(tr("Ya, hapus", "Yes, delete")) { _, _ -> deleteModFiles(m) }
                    .setNegativeButton(tr("Batal", "Cancel"), null)
                    .show()
            }
        }
        b.show()
    }

    private fun removeFromList(m: ModEntry) {
        mods.remove(m)
        store.save(mods)
        AppLog.i("Dihapus dari daftar: ${m.displayName} (${m.workshopId})")
        renderList()
    }

    private fun deleteModFiles(m: ModEntry) {
        if (busy) return
        job {
            setBusy(true, tr("Hapus mod", "Delete mod"))
            panel.start("DELETE · ${game.title.uppercase()}", m.displayName, "DELETE")
            try {
                val ok = withContext(Dispatchers.IO) {
                    when (m.sourceType) {
                        "folder" -> {
                            val dir = ModFiles.locateFolder(this@MainActivity, m)
                            if (dir == null) {
                                // sudah dicek ulang: foldernya memang tidak ada → cukup buang dari daftar
                                panel.log("SCAN", tr("folder ${m.subPath} tidak ada (sudah dicek ulang)", "folder ${m.subPath} not found (rescanned)"))
                                return@withContext true
                            }
                            panel.log("RM", "-rf ${m.subPath.ifBlank { dir.name ?: "mod" }}/")
                            dir.delete()
                        }
                        "zip" -> {
                            val doc = DocumentFile.fromSingleUri(this@MainActivity, Uri.parse(m.sourceUri))
                                ?: throw Exception(tr("File zip tidak ditemukan", "Zip file not found"))
                            panel.log("RM", doc.name ?: "mod.zip")
                            doc.delete()
                        }
                        else -> true
                    }
                }
                if (!ok) throw Exception(tr("Android menolak menghapus (izin folder hilang?)", "Android refused to delete (folder permission lost?)"))
                panel.log("DONE", tr("${m.displayName} dihapus", "${m.displayName} deleted"), "✓")
                AppLog.i("File mod dihapus: ${m.displayName} (${m.workshopId}) ${m.sourceUri}/${m.subPath}")
                mods.remove(m)
                store.save(mods)
                panel.badge(tr("SELESAI", "DONE"))
                panel.fraction(1f)
                toast(tr("${m.displayName} dihapus", "${m.displayName} deleted"))
            } catch (e: Exception) {
                AppLog.e("Gagal hapus file mod ${m.displayName}", e)
                panel.log("FAIL", e.message ?: tr("gagal", "failed"), error = true)
                panel.aborted()
                toast(tr("Gagal hapus: ${e.message}", "Delete failed: ${e.message}"))
            }
            setBusy(false)
        }
    }

    // ------------------------------------------------------------------ add mods

    private fun upsert(entry: ModEntry) {
        val zomboid = entry.game == Game.ZOMBOID.key
        fun same(it: ModEntry) = it.game == entry.game && (
            (it.sourceUri != null && it.sourceUri == entry.sourceUri && it.subPath == entry.subPath) ||
                // Zomboid: folder mod dengan nama sama = mod yang sama, walau dipilih lewat jalur folder lain
                (zomboid && it.sourceType == "folder" && entry.subPath.isNotBlank() && it.subPath.equals(entry.subPath, ignoreCase = true)) ||
                // RimWorld: satu ID = satu mod. Zomboid: satu item Workshop bisa berisi beberapa folder mod.
                (!zomboid && entry.workshopId.isNotBlank() && it.workshopId == entry.workshopId)
            )
        val existing = mods.indexOfFirst { same(it) }
        if (existing >= 0) {
            // pertahankan info versi yang sudah diketahui untuk folder yang sama
            val old = mods[existing]
            // buang duplikat lain (sisa tambah folder sebelumnya)
            for (i in mods.indices.reversed()) if (i != existing && same(mods[i])) mods.removeAt(i)
            val oldSameFolder = (old.sourceUri == entry.sourceUri || zomboid) && old.subPath.equals(entry.subPath, ignoreCase = true)
            if (oldSameFolder && entry.workshopId.isBlank() && old.workshopId.isNotBlank()) {
                // folder yang sama ditambah ulang: ID (termasuk yang diisi manual) & info versi tetap dipakai
                entry.workshopId = old.workshopId
                entry.contentPrefix = old.contentPrefix
                entry.installedVersion = old.installedVersion
                entry.remoteVersion = old.remoteVersion
                entry.remoteTitle = old.remoteTitle
                entry.remoteTime = old.remoteTime
                entry.remoteSize = old.remoteSize
                entry.remoteFileCount = old.remoteFileCount
                entry.updateAvailable = old.updateAvailable
                entry.status = old.status
            }
            // tanggal pertama dipasang tidak berubah saat mod yang sama dipasang / ditambah ulang
            if (old.sourceType == "folder" && entry.sourceType == "folder") {
                entry.installedAt = old.installedAt
                entry.installedEst = old.installedEst
            }
            // catatan last_update selalu ikut (dulu hilang saat folder ditambah / dibaca ulang)
            if (oldSameFolder && entry.lastUpdated == 0L) {
                entry.lastUpdated = old.lastUpdated
                entry.lastUpdatedFiles = old.lastUpdatedFiles
            }
            mods[mods.indexOfFirst { it === old }] = entry
        } else {
            mods.add(entry)
        }
    }

    // ------------------------------------------------------------------ instance RimWorld (asli / clone)

    private fun currentInstance(): RimInstance? = store.instanceId.takeIf { it.isNotEmpty() }?.let { id -> store.instances().firstOrNull { it.id == id } }

    /** Folder [uri] ada di instance RimWorld lain dari yang sedang dipakai. */
    private fun isOtherInstance(uri: Uri): Boolean {
        val k = Instances.strictKey(uri) ?: return false
        return currentInstance()?.let { Instances.key(Uri.parse(it.mods)) } != k
    }

    /** Sekali saja: daftar mod RimWorld dari build lama dibagi per instance (folder yang tercampur dipisah). */
    private fun setupInstances() {
        if (store.instances().isNotEmpty()) return
        val g = Game.RIMWORLD.key
        val folders = mods.filter { it.game == g && it.sourceType == "folder" && it.sourceUri != null && it.subPath.isNotBlank() }
        val main = folders.groupingBy { it.sourceUri!! }.eachCount().maxByOrNull { it.value }?.key ?: return
        val mainKey = Instances.key(Uri.parse(main))
        fun keyOf(u: String?) = u?.let { Instances.strictKey(Uri.parse(it)) }
        val active = store.activeTreeFor(g)
        val out = store.outputFor(g)
        val list = mutableListOf(RimInstance("1", main))
        // mod yang foldernya di instance lain
        folders.filter { m -> keyOf(m.sourceUri).let { it != null && it != mainKey } }.groupBy { keyOf(it.sourceUri)!! }.forEach { (_, l) ->
            val i = RimInstance("${list.size + 1}", l.first().sourceUri!!)
            list += i
            store.setInstanceMods(i.id, l)
            mods.removeAll(l.toSet())
        }
        // folder hasil yang menunjuk ke instance lain (mis. Mods milik clone) jadi instance sendiri
        if (keyOf(out) != null && list.none { Instances.key(Uri.parse(it.mods)) == keyOf(out) }) list += RimInstance("${list.size + 1}", out!!)
        list.forEach { i ->
            val k = Instances.key(Uri.parse(i.mods))
            if (active != null && (keyOf(active) == k || keyOf(active) == null && i.id == "1")) i.active = active
            i.out = if (i.id == "1" && (keyOf(out) == null || keyOf(out) == k)) out else i.mods
        }
        store.saveInstances(list, "1")
        // tanda aktif / folder hasil milik instance lain tidak boleh dipakai di sini
        if (active != null && list[0].active == null) {
            store.setActiveTreeFor(g, null)
            mods.forEach { if (it.game == g) it.active = ActiveMods.UNKNOWN }
        }
        list[0].out?.let { store.setOutputFor(g, it) }
        store.save(mods)
        AppLog.i("Instance RimWorld: " + list.joinToString { Instances.label(this, it.mods) })
    }

    private fun addInstance(uri: Uri, then: (() -> Unit)? = null) {
        if (busy) { toast(tr("Tunggu proses selesai dulu", "Wait for the current task to finish")); return }
        job {
            setBusy(true, tr("Membaca folder…", "Reading folder…"))
            openInstance(uri, then)
        }
    }

    /** Pakai instance di folder [uri]; ditambahkan dulu kalau belum ada. Dipanggil saat busy. */
    private suspend fun openInstance(uri: Uri, then: (() -> Unit)? = null) {
        val (modsUri, hasActive) = withContext(Dispatchers.IO) {
            val m = try { Instances.findMods(this@MainActivity, uri) } catch (e: Exception) { AppLog.e("Folder RimWorld gagal dibaca: $uri", e); null }
            m to (m != null && ActiveMods.read(this@MainActivity, Game.RIMWORLD, uri) != null)
        }
        if (modsUri == null) {
            setBusy(false)
            CmdDialog(this)
                .setTitle(tr("Bukan folder RimWorld", "Not a RimWorld folder"))
                .setMessage(tr("Tidak ada folder Mods di dalamnya.\n\nPilih satu folder instance, misalnya RimDroid Clone → instances → RimWorld-1.7.",
                    "There is no Mods folder inside.\n\nPick one instance folder, for example RimDroid Clone → instances → RimWorld-1.7."))
                .setPositiveButton("OK", null).show()
            return
        }
        val list = store.instances().toMutableList()
        val key = Instances.key(modsUri)
        val found = list.firstOrNull { Instances.key(Uri.parse(it.mods)) == key }
        val id = found?.id ?: ((list.mapNotNull { it.id.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()
        if (found == null) {
            list += RimInstance(id, modsUri.toString(), if (hasActive) uri.toString() else null, modsUri.toString())
            store.saveInstances(list)
        } else {
            // dipilih ulang (mis. izinnya hilang, atau supaya daftar aktifnya terbaca): pakai izin folder yang baru
            val old = found.mods
            found.mods = modsUri.toString()
            if (hasActive) found.active = uri.toString()
            if (found.out == null || found.out == old) found.out = found.mods
            store.saveInstances(list)
            val isCur = id == store.instanceId
            val l = if (isCur) mods.filter { it.game == Game.RIMWORLD.key } else store.instanceMods(id)
            l.forEach { m -> if (m.sourceType == "folder" && m.subPath.isNotBlank() && m.sourceUri?.let { Instances.key(Uri.parse(it)) } == key) m.sourceUri = found.mods }
            if (isCur) {
                if (hasActive) store.setActiveTreeFor(Game.RIMWORLD.key, uri.toString())
                store.setOutputFor(Game.RIMWORLD.key, found.out!!)
                store.save(mods)
            } else if (l.isNotEmpty()) store.setInstanceMods(id, l)
        }
        useInstance(id, rescan = true, then = then)
    }

    /** Pindah ke instance [id] dan baca foldernya. Dipanggil saat busy. */
    private suspend fun useInstance(id: String, rescan: Boolean = false, then: (() -> Unit)? = null) {
        val next = store.switchInstance(mods.toList(), id)
        if (next !== mods) { mods.clear(); mods.addAll(next) }
        localActive = emptyMap()
        val inst = currentInstance() ?: return setBusy(false)
        AppLog.i("Instance RimWorld dipakai: ${Instances.label(this, inst.mods)} · ${inst.mods}")
        animateList = true
        renderList()
        try {
            if (rescan || visible.none { it.sourceType == "folder" }) {
                val found = withContext(Dispatchers.IO) { ModFiles.scanTree(this@MainActivity, Uri.parse(inst.mods)) }
                found.forEach {
                    upsert(ModEntry(
                        workshopId = it.workshopId ?: "",
                        name = it.name,
                        sourceType = "folder",
                        sourceUri = inst.mods,
                        subPath = it.subPath,
                        localTime = it.localTime,
                        status = if (it.workshopId == null) tr("ID Workshop tidak ketemu, tekan Ubah ID", "Workshop ID not found, tap EDIT ID") else tr("Belum dicek", "Not checked"),
                        game = Game.RIMWORLD.key,
                    ))
                }
                store.save(mods)
                toast(tr("${found.size} mod terbaca di ${Instances.label(this, inst.mods)}", "${found.size} mods found in ${Instances.label(this, inst.mods)}"))
            } else rescanFolders()
            refreshActive()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e("Gagal membaca folder ${inst.mods}", e)
            toast(tr("Gagal membaca folder: ${e.message}", "Couldn't read folder: ${e.message}"))
        }
        setBusy(false)
        if (then != null) then()
        else if (visible.any { StatusKind.isUnchecked(it.status) }) checkUpdates()
    }

    private val pickInstance = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { persist(uri); addInstance(uri) }
    }

    private fun showInstances() {
        if (busy) { toast(tr("Tunggu proses selesai dulu", "Wait for the current task to finish")); return }
        val list = store.instances()
        val cur = store.instanceId
        var sel = cur
        val opts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val info = list.associate { i ->
            val l = (if (i.id == cur) visible else store.instanceMods(i.id)).filter { it.sourceType == "folder" }
            val states = l.map { it.active } + if (i.id == cur) localActive.values else emptyList()
            i.id to when {
                l.isEmpty() -> tr("belum dibaca", "not read yet")
                states.all { it == ActiveMods.UNKNOWN } -> "${states.size} mods"
                else -> tr("${states.size} mod · ${states.count { it == ActiveMods.ON }} aktif", "${states.size} mods · ${states.count { it == ActiveMods.ON }} active")
            }
        }
        fun render() {
            opts.removeAllViews()
            list.forEach { i ->
                val on = sel == i.id
                opts.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = boxBg(if (on) Hx.DARK else 0x00000000, if (on) Hx.GREEN else Hx.DARK, 4)
                    setPadding(px(9), px(8), px(9), px(8))
                    addView(term((if (on) "( • ) " else "(   ) ") + Instances.label(this@MainActivity, i.mods), 11f, if (on) Hx.BRIGHT else Hx.GREEN, bold = on))
                    addView(term(info[i.id].orEmpty(), 9.5f, Hx.DIM).apply { setPadding(px(40), px(2), 0, 0) })
                    setOnClickListener { sel = i.id; render() }
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) }
                })
            }
        }
        render()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(opts)
            addView(term(tr("Daftar mod, ACTIVE/OFF dan local_mods mengikuti pilihan ini.", "Mods, ACTIVE/OFF and local_mods all follow this choice."), 10f, Hx.DIM).apply { setPadding(0, px(9), 0, 0) })
        }
        CmdDialog(this)
            .setTitle("instance · RIMWORLD")
            .setView(box)
            .setNeutralButton(tr("[+] Tambah", "[+] Add")) { _, _ ->
                Toast.makeText(this, tr("Pilih folder instance, mis. RimDroid Clone → instances → RimWorld-1.7", "Pick the instance folder, e.g. RimDroid Clone → instances → RimWorld-1.7"), Toast.LENGTH_LONG).show()
                pickInstance.launch(null)
            }
            .setNegativeButton(tr("Batal", "Cancel"), null)
            .apply {
                if (list.isNotEmpty()) setPositiveButton(tr("Pakai", "Use")) { _, _ ->
                    if (sel != cur && !busy) job {
                        setBusy(true, tr("Membaca folder…", "Reading folder…"))
                        useInstance(sel)
                    }
                }
            }
            .show()
    }

    private fun addFromFolder(uri: Uri) {
        persist(uri)
        job {
            setBusy(true, tr("Membaca folder…", "Reading folder…"))
            if (game == Game.ZOMBOID) {
                addZomboidFolder(uri)
                return@job
            }
            if (game == Game.KENSHI) {
                addKenshiFolder(uri)
                return@job
            }
            // folder Mods / instance RimWorld lain (mis. RimDroid clone): daftar terpisah, bukan dicampur
            val isMods = withContext(Dispatchers.IO) { try { Instances.findMods(this@MainActivity, uri) != null } catch (_: Exception) { false } }
            if (isMods && (currentInstance() == null || isOtherInstance(uri) || Instances.key(uri) == Instances.key(Uri.parse(currentInstance()!!.mods)))) {
                openInstance(uri)
                return@job
            }
            try {
                val found = withContext(Dispatchers.IO) { ModFiles.scanTree(this@MainActivity, uri) }
                if (found.isEmpty()) {
                    toast(tr("Tidak ada mod di folder itu (tidak ketemu folder About).", "No mods in that folder (no About folder found)."))
                } else {
                    found.forEach {
                        upsert(ModEntry(
                            workshopId = it.workshopId ?: "",
                            name = it.name,
                            sourceType = "folder",
                            sourceUri = uri.toString(),
                            subPath = it.subPath,
                            localTime = it.localTime,
                            status = if (it.workshopId == null) tr("ID Workshop tidak ketemu, tekan Ubah ID", "Workshop ID not found, tap EDIT ID") else tr("Belum dicek", "Not checked"),
                            game = game.key,
                        ))
                    }
                    store.save(mods)
                    toast(tr("${found.size} mod ditambahkan", "${found.size} mods added"))
                }
            } catch (e: Exception) {
                AppLog.e("Gagal membaca folder $uri", e)
                toast(tr("Gagal membaca folder: ${e.message}", "Couldn't read folder: ${e.message}"))
            }
            setBusy(false)
            if (visible.any { StatusKind.isUnchecked(it.status) }) checkUpdates()
        }
    }

    /** Samakan file catatan RimDroid/KenshiDroid (.rimdroid_workshop) dengan versi Workshop terbaru. */
    private fun syncMarker(m: ModEntry, dir: DocumentFile) {
        try {
            if (dir.listFiles().none { it.isFile && it.name.equals(ModFiles.MARKER, true) }) return
            val manifest = WorkshopApi.getDetails(listOf(m.workshopId))[m.workshopId]?.contentId
                ?.takeIf { it.isNotBlank() && it != "0" } ?: return
            ModFiles.updateMarker(this, dir, m.workshopId, manifest)
            AppLog.i("Catatan ${ModFiles.MARKER} ${m.workshopId} diperbarui: manifest $manifest")
        } catch (e: Exception) {
            AppLog.w("Catatan ${ModFiles.MARKER} ${m.workshopId} gagal diperbarui: ${e.message}")
        }
    }

    private fun kenshiPickText() = tr(
        "Pilih folder instance KenshiDroid (KenshiDroid → instances → nama instance-mu) atau folder mods di dalamnya.\n\nMod dibaca dari folder mods (ID Workshop dari file .info) dan folder Workshop steamapps. Mod baru dipasang ke mods/<Nama Mod>, sama seperti KenshiDroid. Setelah itu buka KenshiDroid → Mods untuk mengaktifkannya.",
        "Pick your KenshiDroid instance folder (KenshiDroid → instances → your instance name) or the mods folder inside it.\n\nMods are read from the mods folder (Workshop IDs from the .info files) and from the steamapps Workshop folder. New mods are installed to mods/<Mod Name>, like KenshiDroid does. Then open KenshiDroid → Mods to enable them.")

    /** Folder mod Kenshi dari folder yang dipilih; null (dengan pesan) kalau bukan folder Kenshi. */
    private suspend fun kenshiRoots(picked: Uri): ModFiles.KenshiRoots? {
        val roots = withContext(Dispatchers.IO) {
            try { ModFiles.kenshiRoots(this@MainActivity, picked) } catch (e: Exception) {
                AppLog.e("Folder Kenshi gagal dibaca: $picked", e); null
            }
        }
        if (roots == null) {
            AppLog.w("Bukan folder Kenshi: $picked")
            CmdDialog(this)
                .setTitle(tr("Bukan folder Kenshi", "Not a Kenshi folder"))
                .setMessage(tr("Folder itu bukan instance Kenshi atau folder mods-nya.\n\n", "That folder isn't a Kenshi instance or its mods folder.\n\n") + kenshiPickText())
                .setPositiveButton("OK", null).show()
        } else AppLog.i("Folder Kenshi: mods=${roots.mods} workshop=${roots.workshop}")
        return roots
    }

    /** Simpan folder Kenshi: mods = tempat install (kalau ada), Workshop = dibaca juga. */
    private suspend fun saveKenshiRoots(picked: Uri): Boolean {
        val r = kenshiRoots(picked) ?: return false
        val main = r.mods ?: r.workshop ?: return false
        store.setOutputFor(Game.KENSHI.key, main.toString())
        if (r.mods != null && r.workshop != null) store.setExtraFor(Game.KENSHI.key, r.workshop.toString())
        else if (r.mods == null) store.setExtraFor(Game.KENSHI.key, null)
        return true
    }

    /** Tambah mod Kenshi dari folder instance / mods / Workshop KenshiDroid. */
    private suspend fun addKenshiFolder(picked: Uri) {
        val r = kenshiRoots(picked)
        if (r == null) { setBusy(false); return }
        saveKenshiRoots(picked)
        var total = 0
        var noId = 0
        for (dir in listOfNotNull(r.mods, r.workshop)) {
            val found = try {
                withContext(Dispatchers.IO) { ModFiles.scanKenshi(this@MainActivity, dir) { progress(it) } }
            } catch (e: Exception) {
                AppLog.e("Gagal membaca folder Kenshi $dir", e)
                toast(tr("Gagal membaca folder: ${e.message}", "Couldn't read folder: ${e.message}"))
                continue
            }
            found.forEach {
                if (it.workshopId == null) noId++
                upsert(ModEntry(
                    workshopId = it.workshopId ?: "",
                    name = it.name,
                    sourceType = "folder",
                    sourceUri = dir.toString(),
                    subPath = it.subPath,
                    localTime = it.localTime,
                    status = if (it.workshopId == null) tr("ID Workshop tidak ketemu, tekan Ubah ID", "Workshop ID not found, tap EDIT ID") else tr("Belum dicek", "Not checked"),
                    game = Game.KENSHI.key,
                    hasDll = it.hasDll,
                ))
            }
            total += found.size
            AppLog.i("Kenshi: ${found.size} mod di $dir (${found.count { it.workshopId == null }} tanpa ID)")
        }
        store.save(mods)
        toast(if (total == 0) tr("Folder Kenshi tersimpan. Belum ada mod: pasang lewat [+] INSTALL.", "Kenshi folder saved. No mods yet: install some with [+] INSTALL.")
            else tr("$total mod ditambahkan", "$total mods added") + if (noId > 0) tr(" · $noId tanpa ID Workshop", " · $noId without a Workshop ID") else "")
        setBusy(false)
        if (visible.any { StatusKind.isUnchecked(it.status) }) checkUpdates()
    }

    /** Tambah folder mod Project Zomboid, lalu cari ID Workshop-nya otomatis. */
    private suspend fun addZomboidFolder(uri: Uri) {
        val found = try {
            panel.start("SCAN · PROJECT ZOMBOID", tr("Membaca folder mod", "Reading mod folders"), "SCAN")
            withContext(Dispatchers.IO) { ModFiles.scanZomboid(this@MainActivity, uri) { progress(it) } }
        } catch (e: Exception) {
            AppLog.e("Gagal membaca folder Zomboid $uri", e)
            toast(tr("Gagal membaca folder: ${e.message}", "Couldn't read folder: ${e.message}"))
            setBusy(false)
            return
        }
        if (found.isEmpty()) {
            toast(tr("Tidak ada mod Zomboid di folder itu (tidak ketemu mod.info).", "No Zomboid mods in that folder (no mod.info found)."))
            setBusy(false)
            return
        }
        found.forEach {
            upsert(ModEntry(
                workshopId = "",
                name = it.name,
                sourceType = "folder",
                sourceUri = uri.toString(),
                subPath = it.subPath,
                status = tr("Mencari ID Workshop…", "Searching Workshop ID…"),
                game = Game.ZOMBOID.key,
                modId = it.modId,
            ))
        }
        store.save(mods)
        panel.log("SCAN", tr("${found.size} folder mod ditemukan", "${found.size} mod folders found"), "OK")
        AppLog.i("Zomboid: ${found.size} mod di $uri")
        setBusy(false)
        val noId = visible.filter { it.workshopId.isBlank() && it.sourceType == "folder" }
        if (noId.isNotEmpty()) discoverZomboidIds(noId) else checkUpdates()
    }

    /**
     * Cari ID Workshop untuk folder mod Zomboid: cari nama mod di Workshop, lalu pastikan item itu
     * benar-benar berisi folder "mods/<nama folder>/" lewat daftar file resminya.
     */
    /** ID lama yang ikut dicek ulang saat "Cari ID otomatis lagi". */
    private val hintIds = HashMap<ModEntry, Long>()

    /** Cari ulang ID: ID sekarang dikosongkan tapi tetap ikut dibandingkan sebagai kandidat. */
    private fun reverifyIds(list: List<ModEntry>) {
        if (busy) return
        list.forEach { m ->
            m.workshopId.toLongOrNull()?.let { hintIds[m] = it }
            m.workshopId = ""
            m.contentPrefix = ""
            m.installedVersion = ""
            m.updateAvailable = false
        }
        discoverZomboidIds(list)
    }

    private fun discoverZomboidIds(list: List<ModEntry>) {
        if (busy || list.isEmpty()) return
        job {
            setBusy(true, tr("Cari ID Workshop", "Find Workshop ID"))
            val t0 = System.currentTimeMillis()
            panel.start(tr("CARI ID WORKSHOP · ${list.size} MOD", "FIND WORKSHOP ID · ${list.size} MODS"), "Steam Workshop", "SEARCH")
            if (!ensureSteam()) {
                list.forEach { it.status = tr("ID belum dicari. Login Steam lalu tekan CARI ID.", "ID not searched yet. Log in to Steam, then tap FIND ID.") }
                store.save(mods)
                setBusy(false)
                return@job
            }
            refreshSteamStatus()
            // 1) cari kandidat lewat pencarian Workshop
            val cands = java.util.concurrent.ConcurrentHashMap<ModEntry, List<Long>>()
            val done = java.util.concurrent.atomic.AtomicInteger(0)
            withContext(Dispatchers.IO) {
                val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
                try {
                    pool.invokeAll(list.map { m ->
                        java.util.concurrent.Callable {
                            val ids = LinkedHashSet<Long>()
                            hintIds.remove(m)?.let { ids += it }
                            for (q in searchQueries(m)) {
                                try {
                                    WorkshopSearch.search(game.appId, q, 4).forEach { ids += it.toLong() }
                                } catch (e: Exception) {
                                    AppLog.w("Cari '$q' gagal: ${e.message}")
                                }
                                if (ids.size >= 8) break
                            }
                            cands[m] = ids.toList()
                            val n = done.incrementAndGet()
                            panel.log("SEARCH", tr("${m.name} → ${ids.size} kandidat", "${m.name} → ${ids.size} candidates"), if (ids.isEmpty()) null else "OK")
                            setFraction(0.3f * n / list.size)
                            panel.stats(
                                "$n/${list.size}" to tr("dicari", "searched"),
                                fmtDur((System.currentTimeMillis() - t0) / 1000) to tr("berjalan", "elapsed"),
                            )
                        }
                    }).forEach { it.get() }
                } finally {
                    pool.shutdown()
                }
            }
            // 2) verifikasi lewat daftar file (kandidat ke-1, lalu ke-2, ke-3 untuk yang belum cocok)
            panel.badge("VERIFY")
            panel.title(tr("Cocokkan isi item Workshop", "Matching Workshop item contents"))
            val mfDir = File(cacheDir, "mfz")
            var matched = 0
            // skor kecocokan terbaik per mod: (ID, awalan folder, skor 0..1)
            val best = HashMap<ModEntry, Triple<Long, String, Double>>()
            val localOf = HashMap<ModEntry, Map<String, Long>>()
            for (round in 0 until 5) {
                // lanjut cari kandidat lain selama belum ada yang benar-benar cocok
                val pending = list.filter { it.workshopId.isBlank() && (best[it]?.third ?: 0.0) < 0.9 }
                if (pending.isEmpty()) break
                val ids = pending.mapNotNull { cands[it]?.getOrNull(round) }.filter { !manifestCache.containsKey(it) }.distinct()
                if (ids.isNotEmpty()) {
                    panel.caption(tr("VERIFY · PUTARAN ${round + 1} · ${ids.size} ITEM", "VERIFY · ROUND ${round + 1} · ${ids.size} ITEMS"))
                    try {
                        val res = SteamManager.fetchManifests(
                            this@MainActivity, ids, mfDir,
                            onStatus = { progress(it) },
                            onFraction = { f -> setFraction(0.3f + 0.7f * (round + f) / 5f) },
                            onManifest = { id, r ->
                                r.onSuccess { manifestCache[id] = it; panel.log("MANIFEST", "$id · ${it.size} files", "OK") }
                                r.onFailure { panel.log("MANIFEST", "$id · ${it.message}", error = true) }
                            },
                        )
                        res.forEach { (id, r) -> r.getOrNull()?.let { manifestCache[id] = it } }
                        manifestCacheTime = System.currentTimeMillis()
                    } catch (e: Exception) {
                        AppLog.e("Verifikasi ID gagal", e)
                    }
                }
                withContext(Dispatchers.IO) {
                    pending.forEach { m ->
                        val loc = localOf.getOrPut(m) {
                            try { ModFiles.locateFolder(this@MainActivity, m)?.let { ModFiles.localSizes(this@MainActivity, it) } } catch (_: Exception) { null } ?: emptyMap()
                        }
                        // mod lokal B42 → item yang hanya berisi versi B41 dilewati
                        val localB42 = ModFiles.isB42Layout(loc.keys)
                        for (cid in cands[m].orEmpty()) {
                            val mf = manifestCache[cid] ?: continue
                            val pre = ModFiles.findModPrefix(mf, m.subPath) ?: continue
                            val scoped = ModFiles.scope(mf, pre)
                            if (localB42 && !ModFiles.isB42Layout(scoped.map { it.path })) {
                                panel.log("SKIP", "${m.name} → $cid (B41)")
                                continue
                            }
                            val sc = ModFiles.similarity(loc, scoped, mf.size)
                            if (sc > (best[m]?.third ?: -1.0)) best[m] = Triple(cid, pre, sc)
                        }
                    }
                }
            }
            mfDir.deleteRecursively()
            // pilih kandidat dengan isi paling mirip; kalau terlalu beda, jangan dipasang (bisa versi B41/modpack lain)
            list.filter { it.workshopId.isBlank() }.forEach { m ->
                val b = best[m] ?: return@forEach
                val pct = (b.third * 100).toInt().coerceAtMost(100)
                if (b.third >= 0.5) {
                    m.workshopId = b.first.toString()
                    m.contentPrefix = b.second
                    m.installedVersion = ""
                    m.coverageChecked = false
                    m.status = tr("Belum dicek", "Not checked")
                    matched++
                    panel.log("MATCH", "${m.name} → ${b.first} ($pct%)", "OK")
                } else {
                    m.status = tr("ID Workshop belum pasti: kandidat terbaik ${b.first} hanya $pct% cocok. Cek di Workshop lalu isi manual.",
                        "Workshop ID uncertain: best candidate ${b.first} is only $pct% similar. Check the Workshop and enter it manually.")
                    panel.log("WEAK", "${m.name} → ${b.first} ($pct%)", error = true)
                }
            }
            store.save(mods)
            renderList()
            list.filter { it.workshopId.isBlank() && best[it] == null }.forEach {
                val n = cands[it].orEmpty().size
                it.status = if (n == 0)
                    tr("ID Workshop belum ketemu: tidak ada hasil pencarian. Tekan lama judul → Cari di Workshop.", "Workshop ID not found: no search results. Long-press the title → Search Steam Workshop.")
                else
                    tr("ID Workshop belum ketemu: $n hasil dicek, isinya tidak cocok. Tekan lama judul → Cari di Workshop.", "Workshop ID not found: $n results checked, contents don't match. Long-press the title → Search Steam Workshop.")
                panel.log("MISS", "${it.name} (${if (n == 0) "no result" else "$n no match"})", error = true)
            }
            store.save(mods)
            AppLog.i("Cari ID Zomboid: $matched/${list.size} cocok dalam ${(System.currentTimeMillis() - t0) / 1000} dtk")
            panel.caption(tr("CARI ID · SELESAI", "FIND ID · DONE"))
            panel.title(tr("$matched dari ${list.size} ketemu", "$matched of ${list.size} found"))
            panel.badge(tr("SELESAI", "DONE"))
            panel.fraction(1f)
            setBusy(false)
            // cek update juga untuk mod yang ID-nya sudah tersimpan sebelumnya
            if (matched > 0 || visible.any { it.workshopId.isNotBlank() }) checkUpdates()
        }
    }

    private fun fileName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun addFromZips(uris: List<Uri>) {
        uris.forEach { persist(it) }
        job {
            if (game != Game.RIMWORLD) {
                toast(tr("File zip belum didukung untuk ${game.title}. Pakai [+] FOLDER.", "Zip files aren't supported for ${game.title} yet. Use [+] FOLDER."))
                return@job
            }
            setBusy(true, tr("Membaca zip…", "Reading zip…"))
            var added = 0
            for (uri in uris) {
                try {
                    val name = fileName(uri)
                    val s = withContext(Dispatchers.IO) { ModFiles.scanZip(this@MainActivity, uri, name) }
                    if (s == null) {
                        toast("${name ?: "Zip"}: " + tr("bukan mod RimWorld (tidak ada About/About.xml)", "not a RimWorld mod (no About/About.xml)"))
                        continue
                    }
                    upsert(ModEntry(
                        workshopId = s.workshopId ?: "",
                        name = s.name,
                        sourceType = "zip",
                        sourceUri = uri.toString(),
                        zipPrefix = s.zipPrefix,
                        localTime = s.localTime,
                        status = if (s.workshopId == null) tr("ID Workshop tidak ketemu, tekan Ubah ID", "Workshop ID not found, tap EDIT ID") else tr("Belum dicek", "Not checked"),
                    ))
                    added++
                } catch (e: Exception) {
                    AppLog.e("Gagal membaca zip $uri", e)
                    toast(tr("Gagal membaca zip: ${e.message}", "Couldn't read zip: ${e.message}"))
                }
            }
            store.save(mods)
            setBusy(false)
            if (added > 0) checkUpdates()
        }
    }

    private fun askAddLink() {
        val input = EditText(this).apply {
            hint = "https://steamcommunity.com/sharedfiles/filedetails/?id=…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        CmdDialog(this)
            .setTitle(tr("Tambah dari link Workshop", "Add from Workshop link"))
            .setMessage(tr("Tempel link atau ID mod. Bisa beberapa sekaligus (pisahkan dengan baris baru). Hasilnya disimpan di \"Folder hasil\".", "Paste a mod link or ID. You can add several at once (one per line). Downloads are saved to the output folder."))
            .setView(padded(input))
            .setPositiveButton(tr("Tambah", "Add")) { _, _ ->
                val ids = input.text.toString().split(Regex("""[\s,]+""")).mapNotNull { WorkshopApi.parseId(it) }
                if (ids.isEmpty()) {
                    toast(tr("Link/ID tidak dikenali", "Link/ID not recognized"))
                } else {
                    lifecycleScope.launch {
                        // koleksi → isi koleksinya yang ditambahkan (koleksi sendiri tidak bisa di-download)
                        val expanded = withContext(Dispatchers.IO) {
                            val info = try { WorkshopApi.getDetails(ids) } catch (e: Exception) { emptyMap() }
                            ids.flatMap { id ->
                                val empty = info[id]?.let { WorkshopApi.hasNoContent(it) } ?: false
                                val kids = if (!empty) null else try { WorkshopApi.collectionChildren(id) } catch (e: Exception) { null }
                                if (kids != null) {
                                    AppLog.i("LINK/ID $id adalah koleksi: ${kids.size} mod")
                                    kids.filter { !isInstalled(it) }
                                } else listOf(id)
                            }.distinct()
                        }
                        if (expanded.size != ids.size) toast(tr("Koleksi dibuka: ${expanded.size} mod ditambahkan", "Collection expanded: ${expanded.size} mods added"))
                        expanded.forEach { id ->
                            if (visible.none { it.workshopId == id && it.sourceType == "none" }) {
                                mods.add(ModEntry(workshopId = id, name = "Mod $id", sourceType = "none", game = game.key))
                            }
                        }
                        store.save(mods)
                        renderList()
                        checkUpdates()
                    }
                }
            }
            .setNegativeButton(tr("Batal", "Cancel"), null)
            .show()
    }

    private fun askEditId(m: ModEntry) {
        val input = EditText(this).apply {
            setText(m.workshopId)
            hint = tr("Link atau ID Workshop", "Workshop link or ID")
        }
        CmdDialog(this)
            .setTitle("ID Workshop: ${m.displayName}")
            .setMessage(tr("Tempel link atau ID Workshop. Belum tahu? Tekan \"Cari\" untuk mencari nama mod ini di Steam Workshop, lalu salin link-nya.", "Paste a Workshop link or ID. Don't know it? Tap \"Search\" to look up this mod on Steam Workshop, then copy its link."))
            .setNeutralButton(tr("Cari", "Search")) { _, _ -> openUrl(workshopSearchUrl(m.displayName)) }
            .setView(padded(input))
            .setPositiveButton(tr("Simpan", "Save")) { _, _ ->
                val id = WorkshopApi.parseId(input.text.toString())
                if (id == null) {
                    toast(tr("Link/ID tidak dikenali", "Link/ID not recognized"))
                } else {
                    m.workshopId = id
                    m.status = tr("Belum dicek", "Not checked")
                    m.remoteTime = 0
                    m.contentPrefix = ""
                    m.installedVersion = ""
                    store.save(mods)
                    renderList()
                    checkUpdates()
                }
            }
            .setNegativeButton(tr("Batal", "Cancel"), null)
            .show()
    }

    private fun padded(v: View) = LinearLayout(this).apply {
        setPadding(px(20), px(8), px(20), 0)
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // ------------------------------------------------------------------ check

    // ------------------------------------------------------------------ mod "link" → mod folder

    /** Ubah entri LINK/ID yang sudah di-download menjadi entri folder (1 folder → entri itu sendiri). */
    private fun linkToFolder(m: ModEntry, rootUri: String, folders: List<String>) {
        val zomboid = m.game == Game.ZOMBOID.key
        folders.forEachIndexed { i, f ->
            val e = if (i == 0) m else m.copy()
            e.sourceType = "folder"
            e.sourceUri = rootUri
            e.subPath = f
            e.installedAt = System.currentTimeMillis()
            e.installedEst = false
            e.contentPrefix = if (zomboid) "mods/$f/" else ""
            if (folders.size > 1) e.name = f
            if (i > 0) mods += e
        }
        AppLog.i("Mod link ${m.workshopId} dicatat sebagai folder: ${folders.joinToString()}")
    }

    /**
     * Bersihkan dobel: entri LINK/ID yang ID Workshop-nya sama dengan mod folder di game yang sama
     * digabung ke mod folder itu (catatan last_update dipindahkan), lalu entri link dibuang.
     */
    private fun mergeLinkDuplicates(): Int {
        var n = 0
        mods.filter { it.sourceType == "none" && it.workshopId.isNotBlank() }.forEach { link ->
            val folder = mods.firstOrNull { it.game == link.game && it.sourceType == "folder" && it.workshopId == link.workshopId }
                ?: return@forEach
            if (link.lastUpdated > folder.lastUpdated) {
                folder.lastUpdated = link.lastUpdated
                folder.lastUpdatedFiles = link.lastUpdatedFiles
            }
            mods.remove(link)
            n++
            AppLog.i("Dobel digabung: ${link.displayName} (${link.workshopId}) link → folder ${folder.subPath}")
        }
        if (n > 0) store.save(mods)
        return n
    }

    // ------------------------------------------------------------------ baca ulang folder mod

    private var lastRescan = 0L

    override fun onResume() {
        super.onResume()
        // cek build baru di GitHub (paling sering tiap 10 menit)
        if (System.currentTimeMillis() - lastUpdateCheck > 10 * 60_000L) checkAppUpdate(manual = false)
        showWhatsNewOnce()
        // kembali ke aplikasi (mis. dari Zomdroid): cek folder mod, mod baru langsung muncul
        if (!busy && System.currentTimeMillis() - lastRescan > 5000) lifecycleScope.launch { rescanFolders(); refreshActive(ask = true); estimateAllInstalled() }
    }

    /**
     * Baca ulang folder mod yang pernah ditambahkan: folder baru → masuk daftar (NEW),
     * folder yang hilang → ditandai merah, folder yang kembali → normal lagi. Tanpa internet.
     */
    private suspend fun rescanFolders(): Pair<Int, Int> {
        lastRescan = System.currentTimeMillis()
        if (mergeLinkDuplicates() > 0) renderList()
        val g = game
        val roots = (mods.filter { it.game == g.key && it.sourceType == "folder" && it.sourceUri != null && it.subPath.isNotBlank() }
            .mapNotNull { it.sourceUri } +
            // Kenshi: folder Workshop instance juga dibaca walau belum ada mod (mod dari Workshop bawaan KenshiDroid)
            (if (g == Game.KENSHI) listOfNotNull(store.outputFor(g.key), store.extraFor(g.key)) else emptyList())).distinct()
        val inst = store.instanceId
        var added = 0
        var gone = 0
        val goneText = tr("Gagal: folder mod tidak ada di HP (sudah dicek ulang). Tekan DEL untuk buang dari daftar.",
            "Failed: mod folder is not on the phone (rescanned). Tap DEL to remove it from the list.")
        for (root in roots) {
            val uri = Uri.parse(root)
            val names = withContext(Dispatchers.IO) { try { ModFiles.subfolderNames(this@MainActivity, uri) } catch (_: Exception) { null } }
            if (store.instanceId != inst) return 0 to 0 // sudah pindah instance
            if (names.isNullOrEmpty()) continue // izin hilang / tidak terbaca: jangan tandai semuanya hilang
            val known = mods.filter { it.game == g.key && it.sourceType == "folder" && it.sourceUri == root }
            // folder hilang / kembali
            known.filter { it.subPath.isNotBlank() }.forEach { m ->
                val here = m.subPath.lowercase() in names
                val markedGone = m.status.contains("rescanned") || m.status.contains("dicek ulang")
                if (!here && !markedGone) {
                    m.status = goneText; m.updateAvailable = false; gone++
                } else if (here && markedGone) {
                    m.status = tr("Belum dicek", "Not checked") // foldernya kembali
                }
            }
            // folder baru (hanya dibaca isinya kalau memang ada yang baru)
            val knownNames = mods.filter { it.game == g.key && it.sourceType == "folder" }.mapTo(HashSet()) { it.subPath.lowercase() }
            if (names.any { it !in knownNames }) {
                val scanned = withContext(Dispatchers.IO) {
                    try {
                        ModFiles.scanFor(g, this@MainActivity, uri)
                    } catch (e: Exception) {
                        AppLog.w("Baca ulang folder gagal: ${e.message}"); emptyList()
                    }
                }
                if (store.instanceId != inst) return 0 to 0
                scanned.filter { it.subPath.isNotBlank() && it.subPath.lowercase() !in knownNames }.forEach { sm ->
                    // folder ini hasil download LINK/ID? gabungkan ke entri itu, jangan buat kartu baru
                    val link = sm.workshopId?.takeIf { it.isNotBlank() }?.let { id ->
                        mods.firstOrNull { it.game == g.key && it.sourceType == "none" && it.workshopId == id }
                    }
                    if (link != null) {
                        linkToFolder(link, root, listOf(sm.subPath))
                        return@forEach
                    }
                    mods += ModEntry(
                        workshopId = sm.workshopId ?: "",
                        name = sm.name,
                        sourceType = "folder",
                        sourceUri = root,
                        subPath = sm.subPath,
                        localTime = sm.localTime,
                        status = tr("Belum dicek", "Not checked"),
                        game = g.key,
                        modId = sm.modId,
                        isNew = true,
                        hasDll = sm.hasDll,
                        installedAt = System.currentTimeMillis(),
                    )
                    added++
                    if (busy) panel.log("NEW", sm.name, "✓")
                }
            }
        }
        if (added + gone > 0) {
            AppLog.i("Baca ulang folder: +$added baru, $gone hilang")
            store.save(mods)
            renderList()
            val parts = listOfNotNull(
                if (added > 0) tr("$added mod baru ditambahkan", "$added new mods added") else null,
                if (gone > 0) tr("$gone folder hilang", "$gone folders missing") else null,
            )
            toast(parts.joinToString(" · "))
        }
        return added to gone
    }

    // ------------------------------------------------------------------ mod aktif di dalam game

    /** Tidak satu pun mod folder diketahui aktif / mati (file daftar game belum terbaca). */
    private fun activeUnknown() = visible.none { it.sourceType == "folder" && it.active != ActiveMods.UNKNOWN }

    /** Mod local_mods yang terpasang di instance ini: packageId → aktif / mati / tidak diketahui. */
    private var localActive: Map<String, Int> = emptyMap()

    /** Folder yang mungkin berisi file daftar mod aktif. */
    private fun activeTrees(g: Game): List<String> = (listOfNotNull(store.activeTreeFor(g.key)) + when (g) {
        // folder Saves hanya dipakai kalau milik instance yang sama
        Game.RIMWORLD -> listOfNotNull(store.savesFor(g.key)).filter { s ->
            val k = Instances.strictKey(Uri.parse(s))
            val c = currentInstance()?.let { Instances.strictKey(Uri.parse(it.mods)) }
            k == null || c == null || k == c
        }
        Game.ZOMBOID -> mods.filter { it.game == g.key && it.sourceType == "folder" }.mapNotNull { it.sourceUri } + listOfNotNull(store.outputFor(g.key))
        Game.KENSHI -> listOfNotNull(store.outputFor(g.key), store.extraFor(g.key))
    }).distinct()

    /** Daftar mod untuk ditempel: judul, lalu satu mod bernomor per baris. */
    private fun activeListText(g: Game, l: List<ActiveItem>, links: Boolean): String =
        tr("${g.title} - ${l.size} mod aktif", "${g.title} - ${l.size} active mods") + l.mapIndexed { i, m ->
            "\n${i + 1}. ${m.name}" + (if (m.local) " (local)" else "") +
                if (links && m.workshopId.isNotBlank()) " - https://steamcommunity.com/sharedfiles/filedetails/?id=${m.workshopId}" else ""
        }.joinToString("")

    private class ActiveItem(val name: String, val workshopId: String, val local: Boolean, val keys: List<String>)

    /** Salin nama semua mod yang aktif, berurutan seperti di file daftar game. */
    private fun copyActive() {
        lifecycleScope.launch {
            val g = game
            refreshActive()
            val order = withContext(Dispatchers.IO) { activeTrees(g).firstNotNullOfOrNull { ActiveMods.read(this@MainActivity, g, Uri.parse(it)) } }
            if (g != game || isFinishing) return@launch
            val pos = order?.withIndex()?.associate { (i, k) -> k to i }.orEmpty()
            val own = if (g == Game.RIMWORLD) LocalMods.load(this@MainActivity).filter { localActive[it.packageId] == ActiveMods.ON } else emptyList()
            val list = (mods.filter { it.game == g.key && it.sourceType == "folder" && it.active == ActiveMods.ON }
                .map { ActiveItem(it.displayName, it.workshopId, false, ActiveMods.keysOf(g, it)) } +
                own.map { ActiveItem(it.name, "", true, listOf(it.packageId)) })
                .sortedWith(compareBy({ m -> m.keys.mapNotNull { pos[it] }.minOrNull() ?: Int.MAX_VALUE }, { it.name.lowercase() }))
            if (list.isEmpty()) { toast(tr("Tidak ada mod aktif yang terbaca", "No active mods found")); return@launch }
            showCopyActive(g, list, ordered = pos.isNotEmpty())
        }
    }

    private fun showCopyActive(g: Game, list: List<ActiveItem>, ordered: Boolean) {
        var links = false
        val opts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val first = list.first().name
        fun render() {
            opts.removeAllViews()
            listOf(
                Triple(false, tr("Nama saja", "Names only"), first),
                Triple(true, tr("Nama + link Workshop", "Names + Workshop links"), "$first - https://steamcommunity.com/…"),
            ).forEach { (v, label, sample) ->
                val on = links == v
                opts.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = boxBg(if (on) Hx.DARK else 0x00000000, if (on) Hx.GREEN else Hx.DARK, 4)
                    setPadding(px(9), px(8), px(9), px(8))
                    addView(term((if (on) "( • ) " else "(   ) ") + label, 11f, if (on) Hx.BRIGHT else Hx.GREEN, bold = on))
                    addView(term(sample, 9.5f, Hx.DIM).apply {
                        isSingleLine = true
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(px(40), px(2), 0, 0)
                    })
                    setOnClickListener { links = v; render() }
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) }
                })
            }
        }
        render()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(term(if (ordered) tr("${list.size} mod aktif, urut seperti di game", "${list.size} active mods, in the game's load order")
                else tr("${list.size} mod aktif, urut abjad", "${list.size} active mods, A to Z"), 10.5f, Hx.DIM))
            addView(opts)
        }
        CmdDialog(this)
            .setTitle("copy --active · ${g.title.uppercase()}")
            .setView(box)
            .setNeutralButton(tr("Batal", "Cancel"), null)
            .setPositiveButton(tr("Salin", "Copy") + " (${list.size})") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("active mods", activeListText(g, list, links)))
                toast(tr("${list.size} nama mod disalin", "${list.size} mod names copied"))
            }
            .show()
    }

    /** Baca ulang daftar mod aktif dari file game. [ask]: tawarkan memilih folder kalau tidak ketemu (sekali per game). */
    private suspend fun refreshActive(ask: Boolean = false) {
        val g = game
        val local = mods.filter { it.game == g.key && it.sourceType == "folder" }
        if (local.isEmpty()) return
        val trees = activeTrees(g)
        val inst = store.instanceId
        val own = if (g == Game.RIMWORLD) LocalMods.load(this) else emptyList()
        val root = installRootUri()
        val need = local.filter { it.sourceUri != null && (g == Game.RIMWORLD && it.packageId.isBlank() || g == Game.ZOMBOID && it.modId.isBlank()) }
        val ownFolders = if (own.isEmpty() || root == null) emptySet() else withContext(Dispatchers.IO) {
            try { ModFiles.subfolderNames(this@MainActivity, Uri.parse(root)) } catch (_: Exception) { emptySet() }
        }
        val (on, ids) = withContext(Dispatchers.IO) {
            val set = trees.firstNotNullOfOrNull { ActiveMods.read(this@MainActivity, g, Uri.parse(it)) }
            set to if (set == null) emptyMap() else need.filter { it.subPath.isNotBlank() }.groupBy { it.sourceUri!! }
                .mapValues { (root, l) ->
                    val folders = l.mapTo(HashSet()) { it.subPath }
                    if (g == Game.ZOMBOID) ActiveMods.zomboidIds(this@MainActivity, Uri.parse(root), folders)
                    else ActiveMods.packageIds(this@MainActivity, Uri.parse(root), folders)
                }
        }
        if (store.instanceId != inst) return // sudah pindah instance
        need.forEach { m -> ids[m.sourceUri]?.get(m.subPath)?.let { if (g == Game.ZOMBOID) m.modId = it else m.packageId = it } }
        var changed = ids.values.any { it.isNotEmpty() }
        local.forEach { m ->
            val keys = ActiveMods.keysOf(g, m)
            val now = if (on == null || keys.isEmpty()) ActiveMods.UNKNOWN else if (keys.any { it in on }) ActiveMods.ON else ActiveMods.OFF
            if (m.active != now) { m.active = now; changed = true }
        }
        if (g == Game.RIMWORLD) {
            val now = own.filter { LocalMods.isInstalled(ownFolders, it) }
                .associate { it.packageId to if (on == null) ActiveMods.UNKNOWN else if (it.packageId in on) ActiveMods.ON else ActiveMods.OFF }
            if (now != localActive) { localActive = now; changed = true }
        }
        if (changed) {
            AppLog.i("Mod aktif ${g.key}: " + if (on == null) "tidak terbaca" else "${local.count { it.active == ActiveMods.ON }} dari ${local.size} (${on.size} di file game)")
            store.save(mods)
            if (g == game) renderList()
        }
        // tawarkan sekali saja, dan jangan menumpuk di atas jendela What's new
        if (on == null && ask && g == game && !busy && !whatsNewShown && !isFinishing && !uiPrefs.getBoolean("activeAsked_${g.key}", false)) {
            uiPrefs.edit().putBoolean("activeAsked_${g.key}", true).apply()
            askActiveFolder()
        }
    }

    private fun askActiveFolder() {
        val where = when (game) {
            Game.RIMWORLD -> tr("Pilih folder instance RimWorld di RimDroid, misalnya instances/RimWorld-1.7 (bukan folder Mods). ModsConfig.xml dicari otomatis di dalamnya.",
                "Pick your RimWorld instance folder in RimDroid, for example instances/RimWorld-1.7 (not the Mods folder). ModsConfig.xml is found inside it automatically.")
            Game.ZOMBOID -> tr("Pilih folder Zomboid di Zomdroid (di dalamnya ada mods/default.txt). Aktifkan mod dari menu utama game dulu supaya filenya ada.",
                "Pick the Zomboid folder in Zomdroid (it has mods/default.txt inside). Turn mods on in the game's main menu first, so the file exists.")
            Game.KENSHI -> tr("Pilih folder instance KenshiDroid, misalnya instances/Kenshi (di dalamnya ada data/mods.cfg).",
                "Pick your KenshiDroid instance folder, for example instances/Kenshi (it has data/mods.cfg inside).")
        }
        CmdDialog(this)
            .setTitle("active_mods · ${game.title.uppercase()}")
            .setMessage(where + tr("\n\nFile itu hanya dibaca, tidak diubah. Cukup sekali.", "\n\nIt is only read, never changed. You only do this once."))
            .setNeutralButton(tr("Nanti", "Later"), null)
            .setPositiveButton(tr("Pilih folder", "Pick folder")) { _, _ -> pickActive.launch(null) }
            .show()
    }

    private val pickActive = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && game == Game.RIMWORLD && isOtherInstance(uri)) { persist(uri); addInstance(uri) }
        else if (uri != null) lifecycleScope.launch {
            val g = game
            val found = withContext(Dispatchers.IO) { ActiveMods.read(this@MainActivity, g, uri) }
            if (found == null) {
                CmdDialog(this@MainActivity)
                    .setTitle("active_mods · ${g.title.uppercase()}")
                    .setMessage(tr("${ActiveMods.fileName(g)} tidak ada di folder itu.", "${ActiveMods.fileName(g)} is not in that folder."))
                    .setNeutralButton(tr("Batal", "Cancel"), null)
                    .setPositiveButton(tr("Pilih lagi", "Pick again")) { _, _ -> askActiveFolder() }
                    .show()
                return@launch
            }
            persist(uri)
            store.setActiveTreeFor(g.key, uri.toString())
            refreshActive()
            toast(tr("${visible.count { it.active == ActiveMods.ON }} mod aktif", "${visible.count { it.active == ActiveMods.ON }} mods active"))
        }
    }

    /** SCAN UPDATE: baca ulang folder dulu, cari ID untuk mod baru (Zomboid), lalu cek update. */
    /** true selama SCAN membaca folder (sebelum cek Workshop): klik tambahan diabaikan. */
    private var scanStarting = false

    private fun scanAll() {
        if (busy || scanStarting) return
        scanStarting = true
        // tanda langsung terlihat: panel + tombol terkunci (membaca folder bisa beberapa detik)
        actionButtons.forEach { it.isEnabled = false }
        panel.start(tr("SCAN · ${visible.size} MOD", "SCAN · ${visible.size} MODS"), tr("Membaca folder mod…", "Reading mod folders…"), "SCAN")
        lifecycleScope.launch {
            try {
                rescanFolders()
                refreshActive()
            } finally {
                scanStarting = false
                actionButtons.forEach { it.isEnabled = !busy }
            }
            val noId = visible.filter { it.workshopId.isBlank() && it.sourceType == "folder" && it.isNew }
            if (game == Game.ZOMBOID && noId.isNotEmpty()) discoverZomboidIds(noId) else checkUpdates()
            if (!busy) panel.hide()
        }
    }

    // ------------------------------------------------------------------ [+] INSTALL

    /** Folder tempat mod baru dipasang: folder mod yang sudah dipakai di game ini, atau folder hasil. */
    private fun installRootUri(): String? =
        // Kenshi: selalu folder mods yang disimpan (bukan folder Workshop), sama seperti KenshiDroid
        (if (game == Game.KENSHI) store.outputFor(game.key) else if (game == Game.RIMWORLD) currentInstance()?.mods else null) ?:
        mods.filter { it.game == game.key && it.sourceType == "folder" && it.subPath.isNotBlank() && it.sourceUri != null }
            .groupingBy { it.sourceUri!! }.eachCount().maxByOrNull { it.value }?.key
            ?: store.outputFor(game.key)

    private fun isInstalled(id: String) = mods.any { it.game == game.key && it.workshopId == id && it.sourceType != "none" }

    /** Baris per tahap di tab SUBSCRIBED. */
    private val PAGE = 40

    private val thumbCache = HashMap<String, android.graphics.Bitmap>()

    private fun loadThumb(url: String, into: android.widget.ImageView) {
        thumbCache[url]?.let { into.setImageBitmap(it); return }
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 10_000; c.readTimeout = 15_000
                    val bytes = c.inputStream.use { it.readBytes() }
                    c.disconnect()
                    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                    var sample = 1
                    while (o.outWidth / sample > 192) sample *= 2
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                } catch (_: Exception) { null }
            }
            if (bmp != null) { thumbCache[url] = bmp; into.setImageBitmap(bmp) }
        }
    }

    /** Pencarian mod Workshop di dalam aplikasi (nama, atau populer per periode), 30 per halaman. */
    private fun showInstallSearch(startSubscribed: Boolean = false) {
        if (busy) return
        val input = EditText(this).apply {
            hint = tr("Nama mod…", "Mod name…")
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
        }
        // state: query kosong → mode populer
        var query = ""
        var days = 30
        var page = 1
        var b42 = game == Game.ZOMBOID
        var totalPages = 1
        val periods = listOf(7 to tr("1 minggu", "1 week"), 30 to tr("1 bulan", "1 month"), 90 to tr("3 bulan", "3 months"),
            180 to tr("6 bulan", "6 months"), 365 to tr("1 tahun", "1 year"), -1 to tr("sepanjang masa", "all time"))
        val chips = com.google.android.flexbox.FlexboxLayout(this).apply {
            flexWrap = com.google.android.flexbox.FlexWrap.WRAP
        }
        val info = term("", 10f, Hx.DIM).apply { setPadding(0, px(6), 0, 0) }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pager = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, px(10), 0, px(4)) }
        // riwayat pencarian (maks. 15, per game, hanya di HP)
        val histPrefs = getSharedPreferences("settings", MODE_PRIVATE)
        val histKey = "searchHistory_${game.key}"
        fun history(): MutableList<String> = histPrefs.getString(histKey, "").orEmpty().split('\n').filter { it.isNotBlank() }.toMutableList()
        fun saveHistory(l: List<String>) = histPrefs.edit().putString(histKey, l.take(15).joinToString("\n")).apply()
        val histBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = boxBg(0xFF04100A.toInt(), Hx.DARK, 2)
        }
        val searchPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input); addView(histBox); addView(chips); addView(info); addView(results); addView(pager)
        }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val subs = SubscribedPane()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tabs); addView(searchPane); addView(subs.view)
        }
        fun chip(text: String, on: Boolean, amber: Boolean = false, click: () -> Unit) = TextView(this).apply {
            this.text = text
            textSize = 9.5f
            typeface = Hx.MONO
            val c = if (amber) Hx.AMBER else Hx.GREEN
            setTextColor(if (on) Hx.BRIGHT else c)
            background = boxBg(if (on) 0x3339FF88 else 0x00000000, c, 10)
            setPadding(px(8), px(4), px(8), px(4))
            setOnClickListener { click() }
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, px(6), px(5), 0) }
        }
        lateinit var load: () -> Unit
        var loading: Job? = null
        fun renderChips() {
            chips.removeAllViews()
            chips.addView(term("🔥 " + tr("POPULER:", "POPULAR:"), 9.5f, Hx.GREEN).apply {
                setPadding(0, px(10), px(6), 0)
            })
            periods.forEach { (d, label) ->
                chips.addView(chip(label, query.isEmpty() && days == d) {
                    query = ""; input.setText(""); days = d; page = 1; load()
                })
            }
            if (game == Game.ZOMBOID) chips.addView(chip("B42 only " + if (b42) "✓" else "✗", b42, amber = true) {
                b42 = !b42; page = 1; load()
            })
        }
        fun renderPager() {
            pager.removeAllViews()
            if (totalPages <= 1) return
            fun pbtn(label: String, target: Int, on: Boolean = false, enabled: Boolean = true) = TextView(this).apply {
                text = label
                textSize = 11f
                typeface = Hx.MONO_BOLD
                gravity = Gravity.CENTER
                setTextColor(if (on) Hx.ON_GREEN else Hx.GREEN)
                background = boxBg(if (on) Hx.GREEN else 0x00000000, Hx.GREEN, 4)
                setPadding(px(9), px(6), px(9), px(6))
                alpha = if (enabled) 1f else 0.3f
                if (enabled && !on) setOnClickListener { page = target; load() }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(px(3), 0, px(3), 0) }
            }
            pager.addView(pbtn("◀", page - 1, enabled = page > 1))
            val from = (page - 2).coerceAtLeast(1)
            val to = (from + 4).coerceAtMost(totalPages)
            for (p in from..to) pager.addView(pbtn("$p", p, on = p == page))
            if (to < totalPages) pager.addView(term("…", 11f, Hx.DIM).apply { setPadding(px(3), 0, px(3), 0) })
            pager.addView(pbtn("▶", page + 1, enabled = page < totalPages))
        }
        var dialog: android.app.Dialog? = null
        load = {
            renderChips()
            results.removeAllViews()
            pager.removeAllViews()
            val popular = query.isEmpty()
            val periodName = periods.firstOrNull { it.first == days }?.second ?: ""
            info.text = if (popular) tr("> memuat populer $periodName…", "> loading popular $periodName…") else tr("> mencari \"$query\"…", "> searching \"$query\"…")
            (results.parent?.parent as? ScrollView)?.scrollTo(0, 0)
            // permintaan lama dibatalkan: hasilnya tidak boleh menimpa yang baru
            loading?.cancel()
            loading = lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    try {
                        val pg = WorkshopSearch.browse(game.appId, query.ifBlank { null }, days, page, if (b42 && game == Game.ZOMBOID) "Build 42" else null)
                        val d = WorkshopApi.getDetails(pg.ids)
                        pg.total to pg.ids.mapNotNull { d[it] }.filter { it.ok && (it.appId == 0 || it.appId == game.appId) }
                    } catch (e: Exception) {
                        AppLog.w("Pencarian Workshop gagal: ${e.message}"); null
                    }
                }
                if (res == null) { info.text = tr("> gagal memuat. Cek internet.", "> couldn't load. Check your internet."); return@launch }
                val (total, details) = res
                totalPages = if (total > 0) (total + 29) / 30 else if (details.size >= 30) page + 1 else page
                val first = (page - 1) * 30 + 1
                val range = "#$first–${first + details.size - 1}"
                info.text = when {
                    details.isEmpty() -> tr("> tidak ada hasil", "> no results")
                    popular -> tr("> populer $periodName · halaman $page ($range)", "> popular $periodName · page $page ($range)") + if (b42 && game == Game.ZOMBOID) " · B42" else ""
                    else -> tr("> \"$query\" · halaman $page ($range)", "> \"$query\" · page $page ($range)")
                }
                details.forEachIndexed { k, d ->
                    val rank = if (popular) "#${first + k} · " else ""
                    results.addView(resultRow(d, rank) { dialog?.dismiss(); confirmInstall(d) })
                }
                renderPager()
            }
        }
        fun doSearch() {
            query = input.text.toString().trim()
            if (query.isNotEmpty()) saveHistory(listOf(query) + history().filter { !it.equals(query, ignoreCase = true) })
            histBox.visibility = View.GONE
            input.clearFocus()
            page = 1
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
            load()
        }
        input.setOnEditorActionListener { _, _, _ -> doSearch(); true }
        lateinit var renderHistory: () -> Unit
        renderHistory = {
            histBox.removeAllViews()
            val typed = input.text.toString().trim()
            val all = history()
            val shown = all.filter { typed.isEmpty() || (it.contains(typed, ignoreCase = true) && !it.equals(typed, ignoreCase = true)) }
            if (!input.hasFocus() || shown.isEmpty()) histBox.visibility = View.GONE else {
                histBox.visibility = View.VISIBLE
                if (typed.isEmpty()) histBox.addView(term(tr("pencarian terakhir", "recent searches"), 9.5f, Hx.DIM).apply { setPadding(px(10), px(6), px(10), px(2)) })
                shown.forEach { q ->
                    histBox.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        addView(term("⟲ $q", 11.5f, Hx.GREEN).apply {
                            setPadding(px(10), px(8), px(6), px(8))
                            setOnClickListener { input.setText(q); input.setSelection(q.length); doSearch() }
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(term("✕", 12f, Hx.DIM).apply {
                            setPadding(px(12), px(8), px(10), px(8))
                            setOnClickListener { saveHistory(history().filter { it != q }); renderHistory() }
                        })
                    })
                }
                if (typed.isEmpty()) histBox.addView(term(tr("hapus riwayat", "clear history"), 10.5f, Hx.AMBER).apply {
                    gravity = Gravity.END
                    setPadding(px(10), px(6), px(10), px(8))
                    setOnClickListener { saveHistory(emptyList()); renderHistory() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        input.setOnFocusChangeListener { _, _ -> renderHistory() }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) { renderHistory() }
        })
        val cmd = CmdDialog(this)
        dialog = cmd
            .setTitle("workshop_search --game ${game.key}")
            .setView(box)
            .setFooter(subs.installAll)
            .setNeutralButton(tr("Tutup", "Close"), null)
            .setNegativeButton(tr("Muat ulang", "Refresh")) { _, _ -> }
            .setPositiveButton(tr("Cari", "Search")) { _, _ -> }
            .show()
        // tombol Cari tidak menutup dialog: ganti aksinya setelah tampil
        cmd.buttonViews[android.content.DialogInterface.BUTTON_POSITIVE]?.setOnClickListener { doSearch() }
        subs.dialog = dialog
        cmd.buttonViews[android.content.DialogInterface.BUTTON_NEGATIVE]?.setOnClickListener { subs.load(force = true) }
        var loaded = false
        fun tab(sub: Boolean) {
            tabs.removeAllViews()
            listOf(false to tr("CARI", "SEARCH"), true to "★ SUBSCRIBED").forEach { (s, label) ->
                val on = s == sub
                tabs.addView(TextView(this).apply {
                    text = label
                    textSize = 11.5f
                    typeface = Hx.MONO_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(if (on) Hx.ON_GREEN else Hx.GREEN)
                    background = boxBg(if (on) Hx.GREEN else 0x00000000, Hx.GREEN, 5)
                    setPadding(px(6), px(9), px(6), px(9))
                    setOnClickListener { if (!on) tab(s) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (s) marginStart = px(8); bottomMargin = px(4) })
            }
            searchPane.visibility = if (sub) View.GONE else View.VISIBLE
            cmd.buttonViews[android.content.DialogInterface.BUTTON_POSITIVE]?.visibility = if (sub) View.GONE else View.VISIBLE
            cmd.buttonViews[android.content.DialogInterface.BUTTON_NEGATIVE]?.visibility = if (sub) View.VISIBLE else View.GONE
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(box.windowToken, 0)
            subs.show(sub)
            if (!sub && !loaded) { loaded = true; load() } // awal: populer 1 bulan
        }
        tab(startSubscribed)
    }

    /** Daftar subscribe terakhir yang diambil, per game (selama aplikasi terbuka). */
    private val subsCache = HashMap<String, List<WorkshopApi.Details>>()

    /** Tab ★ SUBSCRIBED: semua mod yang di-subscribe akun Steam, dengan pencarian dan pasang yang belum ada. */
    private inner class SubscribedPane {
        val g = game
        var dialog: android.app.Dialog? = null
        private var kind = "all"   // all / missing / installed
        private var limit = PAGE
        private var loading: Job? = null
        private var typing: Runnable? = null
        private val input = EditText(this@MainActivity).apply {
            hint = tr("Cari di subscribe-ku…", "Search my subscriptions…")
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setSingleLine()
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    typing?.let { ui.removeCallbacks(it) }
                    typing = Runnable { limit = PAGE; render() }.also { ui.postDelayed(it, 250) }
                }
            })
        }
        private val chips = com.google.android.flexbox.FlexboxLayout(this@MainActivity).apply { flexWrap = com.google.android.flexbox.FlexWrap.WRAP }
        private val info = term("", 10f, Hx.DIM).apply { setPadding(0, px(6), 0, 0) }
        private val rows = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
        val view = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(input); addView(chips); addView(info); addView(rows)
        }
        /** Tombol di bawah daftar, selalu terlihat. */
        val installAll = button("", solid = true) { askInstallAll() }.apply { visibility = View.GONE }
        private var toInstall: List<WorkshopApi.Details> = emptyList()

        fun show(on: Boolean) {
            view.visibility = if (on) View.VISIBLE else View.GONE
            if (on) load() else installAll.visibility = View.GONE
        }

        /** Bisa dipasang: masih ada di Workshop dan bukan koleksi. */
        private fun usable(d: WorkshopApi.Details) = d.ok && !WorkshopApi.hasNoContent(d)

        fun load(force: Boolean = false) {
            if (loading?.isActive == true) return
            if (!force && subsCache[g.key] != null) { render(); return }
            message(tr("> mengambil daftar dari Steam…", "> getting your list from Steam…"))
            loading = lifecycleScope.launch {
                try {
                    val mine = SteamManager.subscribed(this@MainActivity, g.appId)
                    // data publik lebih lengkap (label build, jumlah pelanggan); mod privat tetap dari akun
                    val pub = withContext(Dispatchers.IO) {
                        try { WorkshopApi.getDetails(mine.map { it.id }) } catch (e: Exception) { AppLog.w("Detail subscribe gagal: ${e.message}"); emptyMap() }
                    }
                    subsCache[g.key] = mine.map { d -> pub[d.id]?.takeIf { it.ok } ?: d }
                    refreshSteamStatus()
                    render()
                } catch (_: SteamManager.LoginRequired) {
                    refreshSteamStatus()
                    askLogin()
                } catch (e: CancellationException) {
                    if (e is kotlinx.coroutines.TimeoutCancellationException) failed(tr("Steam tidak menjawab", "Steam didn't answer")) else throw e
                } catch (e: Exception) {
                    AppLog.e("Daftar subscribe gagal", e)
                    failed(e.message ?: e.javaClass.simpleName)
                }
            }
        }

        private fun failed(why: String) = message(tr("✗ $why\n\nTekan MUAT ULANG untuk coba lagi.", "✗ $why\n\nTap REFRESH to try again."), Hx.AMBER)

        private fun list(on: Boolean) {
            input.visibility = if (on) View.VISIBLE else View.GONE
            chips.visibility = input.visibility
            info.visibility = input.visibility
            rows.removeAllViews()
            if (!on) { toInstall = emptyList(); installAll.visibility = View.GONE }
        }

        private fun message(text: String, color: Int = Hx.DIM) {
            list(false)
            rows.addView(term(text, 11.5f, color).apply { gravity = Gravity.CENTER; setPadding(px(8), px(60), px(8), px(60)) })
        }

        private fun askLogin() {
            list(false)
            rows.gravity = Gravity.CENTER_HORIZONTAL
            fun line(t: CharSequence, size: Float, c: Int, bold: Boolean, top: Int) = rows.addView(term(t, size, c, bold).apply {
                gravity = Gravity.CENTER
                setPadding(px(10), px(top), px(10), 0)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            line("★", 30f, Hx.GREEN, true, 36)
            line(tr("Mod yang kamu subscribe", "Your subscribed mods"), 13f, Hx.BRIGHT, true, 8)
            line(tr("Steam hanya menunjukkan daftar ini ke akunmu sendiri. Login sekali untuk melihatnya di sini.\n\nPassword-mu tidak disimpan.",
                "Steam only shows this list to your own account. Log in once to see it here.\n\nYour password is not saved."), 11.5f, Hx.DIM, false, 12)
            rows.addView(button(tr("LOGIN KE STEAM", "LOGIN TO STEAM"), solid = true) {
                dialog?.dismiss()
                job {
                    setBusy(true, tr("Login Steam…", "Steam login…"))
                    val ok = ensureSteam(forceAccount = true)
                    if (!ok) panel.aborted()
                    setBusy(false)
                    refreshSteamStatus()
                    if (ok && !isFinishing) showInstallSearch(startSubscribed = true)
                }
            }, LinearLayout.LayoutParams(px(190), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(22); bottomMargin = px(40) })
        }

        private fun render() {
            val all = subsCache[g.key] ?: return
            if (all.isEmpty()) {
                message(tr("> akun ini belum subscribe mod ${g.title}", "> this account has no ${g.title} subscriptions"))
                return
            }
            list(true)
            rows.gravity = Gravity.START
            val (have, missing) = all.partition { isInstalled(it.id) }
            chips.removeAllViews()
            listOf(Triple("all", tr("SEMUA", "ALL") + " ${all.size}", Hx.GREEN), Triple("missing", tr("BELUM TERPASANG", "NOT INSTALLED") + " ${missing.size}", Hx.AMBER),
                Triple("installed", tr("TERPASANG", "INSTALLED") + " ${have.size}", Hx.GREEN)).forEach { (k, label, c) ->
                chips.addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 9.5f
                    typeface = Hx.MONO
                    setTextColor(if (kind == k) Hx.BRIGHT else c)
                    background = boxBg(if (kind == k) 0x3339FF88 else 0x00000000, c, 10)
                    setPadding(px(8), px(4), px(8), px(4))
                    setOnClickListener { kind = k; limit = PAGE; render() }
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, px(6), px(5), 0) }
                })
            }
            val q = input.text.toString().trim()
            val pool = when (kind) { "missing" -> missing; "installed" -> have; else -> missing.sortedByDescending { it.timeUpdated } + have.sortedByDescending { it.timeUpdated } }
            val hits = if (q.isEmpty()) pool else pool.filter { it.title?.contains(q, ignoreCase = true) == true || it.id.contains(q) }
            info.text = when {
                q.isNotEmpty() -> tr("> \"$q\" · ${hits.size} dari ${pool.size}", "> \"$q\" · ${hits.size} of ${pool.size}")
                kind == "all" -> tr("> ${all.size} subscribe · yang belum terpasang di atas", "> ${all.size} subscribed · not installed first")
                else -> "> ${hits.size}"
            }
            hits.take(limit).forEach { d ->
                rows.addView(resultRow(d) {
                    if (usable(d)) { dialog?.dismiss(); confirmInstall(d) }
                    else toast(tr("Mod ini sudah tidak ada di Workshop, atau isinya hanya koleksi", "This mod is no longer on the Workshop, or it's only a collection"))
                }.apply { if (!usable(d) && !isInstalled(d.id)) alpha = 0.5f })
            }
            if (hits.size > limit) rows.addView(term(tr("[ ${hits.size - limit} lagi ]", "[ ${hits.size - limit} more ]"), 11.5f, Hx.GREEN, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(px(10), px(14), px(10), px(14))
                setOnClickListener { limit += PAGE; render() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // semua yang belum ada, atau hanya hasil pencarian
            toInstall = hits.filter { usable(it) && !isInstalled(it.id) }
            installAll.visibility = if (toInstall.isEmpty()) View.GONE else View.VISIBLE
            installAll.text = if (q.isEmpty()) tr("PASANG YANG BELUM ADA (${toInstall.size})", "INSTALL MISSING (${toInstall.size})")
                else tr("PASANG ${toInstall.size} INI", if (toInstall.size == 1) "INSTALL THIS 1" else "INSTALL THESE ${toInstall.size}")
        }

        private fun askInstallAll() {
            // Zomboid: mod khusus Build 41 dilewati, sama seperti tombol INSTALL yang mengunci mod itu
            val old = if (g == Game.ZOMBOID) toInstall.filter { it.pzBuild == "B41" } else emptyList()
            val go = toInstall - old.toSet()
            val skip = if (old.isEmpty()) "" else tr("\n\n${old.size} mod khusus Build 41 dilewati.", "\n\n${old.size} Build 41 only mods are skipped.")
            if (go.isEmpty()) { toast(tr("Semuanya khusus Build 41", "They are all Build 41 only")); return }
            CmdDialog(this@MainActivity)
                .setTitle(tr("Pasang ${go.size} mod?", if (go.size == 1) "Install 1 mod?" else "Install ${go.size} mods?"))
                .setMessage(tr("Total download sekitar ${fmtSize(go.sumOf { it.fileSize })}.", "Total download about ${fmtSize(go.sumOf { it.fileSize })}.") + skip +
                    tr("\n\nBiarkan aplikasi tetap terbuka sampai selesai.", "\n\nKeep the app open until it finishes."))
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .setPositiveButton("INSTALL") { _, _ -> dialog?.dismiss(); installMods(go) }
                .show()
        }
    }

    private fun resultRow(d: WorkshopApi.Details, rank: String = "", onInstall: () -> Unit): View {
        val openPage = { openUrl("https://steamcommunity.com/sharedfiles/filedetails/?id=${d.id}") }
        val installed = isInstalled(d.id)
        val build = if (game == Game.ZOMBOID) d.pzBuild else null
        val b41Only = build == "B41"
        val thumb = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = boxBg(0xFF0B1A12.toInt(), Hx.DARK, 4)
            clipToOutline = true
        }
        d.previewUrl?.let { loadThumb(it, thumb) }
        thumb.setOnClickListener { openPage() }
        val meta = buildString {
            if (build != null) append("[$build] ")
            if (d.fileSize > 0) append(fmtSize(d.fileSize)).append(" · ")
            append(fmt(d.timeUpdated))
            if (d.subscriptions > 0) append("\n").append(tr("${d.subscriptions} pelanggan", "${d.subscriptions} subs"))
        }
        val btn = TextView(this).apply {
            text = when {
                installed -> tr("✓ TERPASANG", "✓ INSTALLED")
                b41Only -> "B41"
                else -> "INSTALL"
            }
            textSize = 10f
            typeface = Hx.MONO_BOLD
            gravity = Gravity.CENTER
            setPadding(px(8), px(7), px(8), px(7))
            val solid = !installed && !b41Only
            setTextColor(if (solid) Hx.ON_GREEN else Hx.GREEN)
            background = boxBg(if (solid) Hx.GREEN else 0x00000000, Hx.GREEN, 4)
            alpha = if (b41Only) 0.4f else 1f
            setOnClickListener {
                when {
                    installed -> toast(tr("Mod ini sudah terpasang", "This mod is already installed"))
                    b41Only -> CmdDialog(this@MainActivity)
                        .setTitle(d.title ?: d.id)
                        .setMessage(tr("Mod ini bertanda Build 41. Tetap pasang?", "This mod is tagged Build 41. Install anyway?"))
                        .setPositiveButton("INSTALL") { _, _ -> onInstall() }
                        .setNegativeButton(tr("Batal", "Cancel"), null).show()
                    else -> onInstall()
                }
            }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(7), px(7), px(7), px(7))
            background = boxBg(0x00000000, Hx.DARK, 6)
            addView(thumb, LinearLayout.LayoutParams(px(46), px(46)))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(8), 0, px(6), 0)
                addView(term(rank + (d.title ?: d.id) + " ↗", 11.5f, Hx.BRIGHT, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(term(meta, 9.5f, Hx.DIM))
                // ketuk nama → halaman detail di Steam Workshop
                setOnClickListener { openPage() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(btn)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) }
        }
    }

    /** Cek mod yang dibutuhkan (Required items), lalu konfirmasi dan pasang. */
    private fun confirmInstall(d: WorkshopApi.Details) {
        lifecycleScope.launch {
            // koleksi (mis. "LFS Mods" berisi 30 mod): jangan di-download sekaligus → pecah jadi mod satuan
            val kids = withContext(Dispatchers.IO) {
                // hanya item tanpa konten sendiri: mod biasa yang punya Required items bukan koleksi
                if (!WorkshopApi.hasNoContent(d)) null
                else try { WorkshopApi.collectionChildren(d.id) } catch (e: Exception) { AppLog.w("Cek koleksi ${d.id} gagal: ${e.message}"); null }
            }
            if (kids != null) { confirmCollection(d, kids); return@launch }
            if (WorkshopApi.hasNoContent(d)) {
                CmdDialog(this@MainActivity)
                    .setTitle("install \"${d.title ?: d.id}\"")
                    .setMessage(tr("Ini koleksi/paket berisi mod lain, tapi daftar isinya tidak bisa dibaca sekarang (Steam sibuk?). Coba lagi sebentar lagi, atau buka di Workshop dan pasang mod-nya satu per satu.",
                        "This is a collection/pack of other mods, but its list couldn't be read right now (Steam busy?). Try again shortly, or open it on the Workshop and install its mods one by one."))
                    .setNeutralButton(tr("Buka Workshop", "Open Workshop")) { _, _ -> openUrl("https://steamcommunity.com/sharedfiles/filedetails/?id=${d.id}") }
                    .setPositiveButton("OK", null)
                    .show()
                return@launch
            }
            toast(tr("Memeriksa mod yang dibutuhkan…", "Checking required mods…"))
            val req = withContext(Dispatchers.IO) {
                try {
                    val ids = WorkshopSearch.requiredItems(d.id).filter { !isInstalled(it) }
                    val found = if (ids.isEmpty()) emptyList() else WorkshopApi.getDetails(ids).values.filter { it.ok }
                    // koleksi di Required items → ganti dengan isinya (koleksi sendiri tidak bisa di-download)
                    val packs = found.filter { WorkshopApi.hasNoContent(it) }
                    if (packs.isEmpty()) found else {
                        val inner = packs.flatMap { p ->
                            (try { WorkshopApi.collectionChildren(p.id) } catch (_: Exception) { null }).orEmpty().also {
                                AppLog.i("Required item ${p.id} (${p.title}) adalah koleksi: ${it.size} mod")
                            }
                        }.distinct().filter { it != d.id && !isInstalled(it) && found.none { f -> f.id == it } }
                        found.filter { !WorkshopApi.hasNoContent(it) } +
                            (if (inner.isEmpty()) emptyList() else WorkshopApi.getDetails(inner).values.filter { it.ok && !WorkshopApi.hasNoContent(it) })
                    }
                } catch (e: Exception) {
                    AppLog.w("Cek Required items gagal: ${e.message}"); emptyList()
                }
            }
            val root = installRootUri()
            val rootName = root?.let { Uri.decode(it).substringAfterLast('/').substringAfterLast(':') } ?: "?"
            val checks = req.map { r ->
                android.widget.CheckBox(this@MainActivity).apply {
                    text = "${r.title ?: r.id} · ${fmtSize(r.fileSize)}"
                    isChecked = true
                    setTextColor(Hx.BRIGHT)
                    typeface = Hx.MONO
                    textSize = 11.5f
                    buttonTintList = android.content.res.ColorStateList.valueOf(Hx.GREEN)
                }
            }
            val view = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                checks.forEach { addView(it) }
            }
            val msg = buildString {
                append(tr("size   : ", "size   : ")).append(fmtSize(d.fileSize)).append("\n")
                append(tr("target : ", "target : ")).append(if (root != null) rootName else tr("(pilih folder dulu)", "(choose a folder first)"))
                if (req.isNotEmpty()) append("\n").append(tr("butuh ${req.size} mod yang belum terpasang:", "requires ${req.size} mod(s) that aren't installed:"))
            }
            CmdDialog(this@MainActivity)
                .setTitle("install \"${d.title ?: d.id}\"")
                .setMessage(msg)
                .setView(if (checks.isEmpty()) null else view)
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .setPositiveButton("INSTALL") { _, _ ->
                    val chosen = listOf(d) + req.filterIndexed { i, _ -> checks[i].isChecked }
                    installMods(chosen)
                }
                .show()
        }
    }

    /** Koleksi Workshop: tampilkan isinya (yang sudah terpasang tidak dicentang), lalu pasang satu per satu. */
    private suspend fun confirmCollection(c: WorkshopApi.Details, ids: List<String>) {
        toast(tr("Membaca isi koleksi (${ids.size} mod)…", "Reading collection (${ids.size} mods)…"))
        val details = withContext(Dispatchers.IO) {
            try { WorkshopApi.getDetails(ids) } catch (e: Exception) { AppLog.w("Detail koleksi gagal: ${e.message}"); emptyMap() }
        }
        val items = ids.mapNotNull { details[it] }.filter { it.ok }
        val installed = items.count { isInstalled(it.id) }
        val todo = items.size - installed
        AppLog.i("Koleksi ${c.id} (${c.title}): ${ids.size} item, ${items.size} valid, $installed sudah terpasang")
        val checks = items.map { r ->
            val have = isInstalled(r.id)
            android.widget.CheckBox(this).apply {
                text = (r.title ?: r.id) + " · " + fmtSize(r.fileSize) + if (have) tr("  ✓ terpasang", "  ✓ installed") else ""
                isChecked = !have
                setTextColor(if (have) Hx.DIM else Hx.BRIGHT)
                typeface = Hx.MONO
                textSize = 11.5f
                buttonTintList = android.content.res.ColorStateList.valueOf(Hx.GREEN)
            }
        }
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            checks.forEach { addView(it) }
        }
        val msg = tr(
            "Ini KOLEKSI berisi ${items.size} mod.\n$installed sudah terpasang, $todo akan dipasang satu per satu.",
            "This is a COLLECTION of ${items.size} mods.\n$installed already installed, $todo will be installed one by one.")
        CmdDialog(this)
            .setTitle("install \"${c.title ?: c.id}\"")
            .setMessage(msg)
            .setView(view)
            .setNegativeButton(tr("Batal", "Cancel"), null)
            .setPositiveButton("INSTALL") { _, _ ->
                val chosen = items.filterIndexed { i, _ -> checks[i].isChecked }
                if (chosen.isEmpty()) toast(tr("Tidak ada mod yang dipilih", "No mods selected")) else installMods(chosen)
            }
            .show()
    }

    /** Download & pasang mod baru langsung ke folder mod game ini. */
    private fun installMods(list: List<WorkshopApi.Details>) {
        if (busy || list.isEmpty()) return
        val rootUri = installRootUri()
        if (rootUri == null) {
            CmdDialog(this)
                .setTitle(tr("Pilih folder mod", "Choose mod folder"))
                .setMessage(if (game == Game.ZOMBOID) tr("Pilih folder Zomboid/mods milik Zomdroid. Mod akan dipasang di sana.", "Pick Zomdroid's Zomboid/mods folder. Mods will be installed there.")
                    else if (game == Game.KENSHI) kenshiPickText()
                    else tr("Pilih folder Mods RimWorld (RimDroid). Mod akan dipasang di sana.", "Pick RimWorld's Mods folder (RimDroid). Mods will be installed there."))
                .setPositiveButton(tr("Pilih", "Choose")) { _, _ -> afterOutputPicked = { installMods(list) }; pickOutput.launch(null) }
                .setNegativeButton(tr("Batal", "Cancel"), null).show()
            return
        }
        job {
            setBusy(true, tr("Menghubungkan ke Steam…", "Connecting to Steam…"))
            panel.start("INSTALL · ${list.size} MOD", tr("Menghubungkan ke Steam…", "Connecting to Steam…"), "LOGIN")
            if (!ensureSteam()) { panel.aborted(); setBusy(false); return@job }
            refreshSteamStatus()
            val root = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(rootUri))
            if (root == null || !root.canWrite()) {
                toast(tr("Folder mod tidak bisa ditulis. Tambahkan ulang foldernya.", "Can't write to the mod folder. Add the folder again."))
                panel.aborted(); setBusy(false); return@job
            }
            var ok = 0
            val states = list.map { (it.title ?: it.id) to ProgressPanel.ItemState.PENDING }.toMutableList()
            list.forEachIndexed { i, d ->
                val name = d.title ?: d.id
                states[i] = name to ProgressPanel.ItemState.CURRENT
                panel.items(states.toList())
                panel.caption("INSTALL · ${i + 1} OF ${list.size}")
                panel.title(name)
                AppLog.i("Install ${d.id} ($name) ke $rootUri [${i + 1}/${list.size}]")
                // pengaman: koleksi tidak pernah di-download langsung (memori habis → crash)
                val isCollection = WorkshopApi.hasNoContent(d)
                if (isCollection) {
                    states[i] = name to ProgressPanel.ItemState.FAILED
                    panel.log("SKIP", tr("$name adalah koleksi: pasang lewat [+] INSTALL", "$name is a collection: install it via [+] INSTALL"), error = true)
                    panel.items(states.toList())
                    return@forEachIndexed
                }
                val tmp = ModEntry(workshopId = d.id, name = name, sourceType = "none", game = game.key,
                    remoteTitle = d.title, remoteVersion = d.contentId, remoteSize = d.fileSize, remoteTime = d.timeUpdated)
                val written = mutableListOf<String>()
                try {
                    updateOne(tmp, { progress(it) }, rootOverride = root, written = written, onFraction = { f -> setFraction(f) })
                    written.forEach { folder ->
                        upsert(ModEntry(
                            workshopId = d.id,
                            name = if (written.size == 1) name else folder,
                            sourceType = "folder",
                            sourceUri = rootUri,
                            subPath = folder,
                            remoteTitle = d.title,
                            remoteTime = d.timeUpdated,
                            remoteSize = d.fileSize,
                            remoteVersion = d.contentId,
                            installedVersion = d.contentId,
                            contentPrefix = if (game == Game.ZOMBOID) "mods/$folder/" else "",
                            game = game.key,
                            status = tr("Terpasang ✓ (${fmt(d.timeUpdated)})", "Installed ✓ (${fmt(d.timeUpdated)})"),
                            installedAt = System.currentTimeMillis(),
                            lastUpdated = System.currentTimeMillis(),
                            lastUpdatedFiles = tmp.lastUpdatedFiles,
                            coverageChecked = true,
                            hasDll = tmp.hasDll,
                        ))
                    }
                    ok++
                    states[i] = name to ProgressPanel.ItemState.DONE
                    panel.log("DONE", "$name → ${written.joinToString()}", "✓")
                } catch (e: Exception) {
                    AppLog.e("Install ${d.id} gagal" + if (SteamManager.anonymous) " (anonymous)" else "", e)
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (SteamManager.anonymous && e !is SteamManager.CollectionException) toast(tr("Install gagal dalam mode anonymous. Tekan LOGIN lalu coba lagi.", "Install failed in anonymous mode. Tap LOGIN and try again."))
                    states[i] = name to ProgressPanel.ItemState.FAILED
                    panel.log("FAIL", "$name: ${e.message}", error = true)
                }
                panel.items(states.toList())
                store.save(mods)
                runOnUiThread { renderList() }
            }
            if (ok > 0) store.setLastUpdate(game.key, ok)
            panel.caption("INSTALL · " + tr("SELESAI", "DONE"))
            panel.title(tr("$ok dari ${list.size} terpasang", "$ok of ${list.size} installed"))
            panel.badge(tr("SELESAI", "DONE"))
            panel.fraction(1f)
            panel.detail("")
            setBusy(false)
            lastRescan = System.currentTimeMillis()
            refreshActive()
            toast(tr("Selesai: $ok dari ${list.size} mod terpasang", "Done: $ok of ${list.size} mods installed"))
        }
    }

    private fun checkUpdates() {
        mergeLinkDuplicates()
        if (busy) return
        val targets = visible.filter { it.workshopId.isNotBlank() }
        if (targets.isEmpty()) {
            toast(tr("Belum ada mod dengan ID Workshop", "No mods with a Workshop ID yet"))
            return
        }
        job {
            setBusy(true, "Steam Workshop")
            val t0 = System.currentTimeMillis()
            panel.start(tr("CEK UPDATE · ${targets.size} MOD", "CHECK UPDATES · ${targets.size} MODS"), "Steam Workshop", tr("CEK VERSI", "VERSIONS"))
            panel.log("QUERY", "PublishedFileDetails × ${targets.size}")
            try {
                AppLog.i("Cek update ${targets.size} mod")
                val details = withContext(Dispatchers.IO) { WorkshopApi.getDetails(targets.map { it.workshopId }) }.toMutableMap()
                // tidak ada di Web API publik (alpha / hidden): coba lewat akun yang login
                val missing = targets.map { it.workshopId }.filter { details[it]?.ok != true }.distinct()
                // semua yang tidak ada di Web API publik = mod privat (terbaca lewat akun atau tidak)
                targets.forEach { it.isPrivate = it.workshopId in missing }
                if (missing.isNotEmpty() && !SteamManager.loggedIn) {
                    // sambungkan sesi tersimpan (akun kalau ada token, kalau tidak anonymous)
                    try { SteamManager.ensureLoggedIn(this@MainActivity) } catch (e: Exception) { AppLog.w("Sambung Steam gagal: ${e.message}") }
                }
                if (missing.isNotEmpty() && SteamManager.loggedIn && !SteamManager.anonymous) {
                    panel.log("QUERY", tr("${missing.size} mod tidak publik → cek lewat akun", "${missing.size} non-public mods → checking with your account"))
                    val acc = SteamManager.accountDetails(game.appId, missing)
                    acc.filterValues { it.ok }.forEach { (id, d) ->
                        details[id] = d
                        AppLog.i("Mod $id terbaca lewat akun (tidak publik)")
                    }
                } else if (missing.isNotEmpty() && SteamManager.anonymous) {
                    AppLog.i("${missing.size} mod tidak publik; login untuk mengecek lewat akun")
                }
                val needContent = mutableListOf<ModEntry>()
                targets.forEach { m ->
                    val d = details[m.workshopId]
                    when {
                        (d == null || !d.ok) && (m.sourceType == "folder" || m.sourceType == "zip") -> {
                            // file mod ada di HP, tapi tidak publik di Workshop (alpha / hidden): bukan error
                            m.status = tr("Belum publik di Workshop · file lokal tetap dipakai", "Not public on the Workshop · local files kept")
                            m.updateAvailable = false
                        }
                        d == null || !d.ok -> {
                            m.status = tr("Error: mod tidak ditemukan di Workshop (dihapus/privat?)", "Error: mod not found on the Workshop (removed/private?)")
                            m.updateAvailable = false
                        }
                        d.appId != 0 && d.appId != game.appId -> {
                            m.status = tr("Error: ini bukan mod ${game.title}", "Error: this is not a ${game.title} mod")
                            m.updateAvailable = false
                        }
                        else -> {
                            m.remoteTitle = d.title
                            m.remoteTime = d.timeUpdated
                            m.remoteVersion = d.contentId
                            m.remoteSize = d.fileSize
                            when {
                                // versi lama yang belum pernah dicocokkan isinya: cek isi sekali (deteksi ID salah)
                                m.installedVersion == OUTDATED && !m.coverageChecked && m.sourceType != "none" -> needContent += m
                                m.installedVersion.isNotEmpty() -> {
                                    m.updateAvailable = m.installedVersion != d.contentId
                                    m.status = if (m.updateAvailable) tr("Ada update!", "Update available!") else tr("Terbaru ✓", "Up to date ✓")
                                }
                                m.sourceType == "none" -> {
                                    m.updateAvailable = true
                                    m.status = tr("Siap di-download", "Ready to download")
                                }
                                else -> needContent += m
                            }
                        }
                    }
                }
                store.save(mods)
                renderList()
                panel.log("RESULT", tr("${details.size}/${targets.size} mod ditemukan", "${details.size}/${targets.size} mods found"), "OK")

                // Mod yang versinya belum diketahui: bandingkan isi file dengan daftar file resmi di Steam.
                if (needContent.isNotEmpty()) {
                    AppLog.i("${needContent.size} mod perlu dicek isinya")
                    ModFiles.clearRescanCache()
                    showProgress(tr("${needContent.size} mod perlu dicek isinya, butuh login Steam…", "${needContent.size} mods need a content check, Steam login required…"))
                    if (!ensureSteam()) {
                        needContent.forEach {
                            it.updateAvailable = false
                            it.status = tr("Versi belum diketahui. Login Steam lalu tekan Cek update lagi.", "Version unknown. Log in to Steam, then check again.")
                        }
                    } else {
                        refreshSteamStatus()
                        // 1) Ambil semua daftar file sekaligus dalam satu sesi Steam (jauh lebih cepat).
                        val mfDir = File(cacheDir, "mf")
                        panel.title(tr("Daftar file resmi", "Official file lists"))
                        panel.badge("MANIFEST")
                        val nameOf = needContent.associate { it.workshopId.toLong() to it.displayName }
                        var mfDone = 0
                        // pakai daftar file yang baru diambil (mis. saat cari ID) kalau masih segar
                        val fresh = System.currentTimeMillis() - manifestCacheTime < 15 * 60_000
                        val cached = if (fresh) needContent.map { it.workshopId.toLong() }.filter { manifestCache.containsKey(it) }.toSet() else emptySet()
                        val toFetch = needContent.map { it.workshopId.toLong() }.distinct().filter { it !in cached }
                        val manifests = try {
                            cached.associateWith { Result.success(manifestCache[it]!!) } +
                            if (toFetch.isEmpty()) emptyMap() else SteamManager.fetchManifests(
                                this@MainActivity,
                                toFetch,
                                mfDir,
                                onStatus = { progress(it) },
                                onFraction = { setFraction(it * 0.5f) },
                                onManifest = { id, r ->
                                    mfDone++
                                    panel.stats(
                                        "$mfDone/${needContent.size}" to tr("daftar file", "file lists"),
                                        "4" to tr("jalur paralel", "parallel lanes"),
                                        fmtDur((System.currentTimeMillis() - t0) / 1000) to tr("berjalan", "elapsed"),
                                    )
                                    r.onSuccess { panel.log("MANIFEST", "${nameOf[id] ?: id} · ${it.size} files", "OK") }
                                    r.onFailure { panel.log("MANIFEST", "${nameOf[id] ?: id} · ${it.message}", error = true) }
                                },
                            )
                        } catch (e: Exception) {
                            AppLog.e("Ambil daftar file gagal", e)
                            emptyMap()
                        }
                        // 2) Bandingkan dengan file lokal.
                        var diffMods = 0
                        var removedDup = 0
                        panel.badge(tr("CEK ISI", "CONTENT"))
                        needContent.forEachIndexed { i, m ->
                            val prefix = ""
                            panel.caption(tr("CEK ISI · ${i + 1} DARI ${needContent.size}", "CONTENT CHECK · ${i + 1} OF ${needContent.size}"))
                            panel.title(m.displayName)
                            panel.stats(
                                "${i + 1}/${needContent.size}" to "mod",
                                "$diffMods" to tr("perlu update", "need update"),
                                fmtDur((System.currentTimeMillis() - t0) / 1000) to tr("berjalan", "elapsed"),
                            )
                            progress(tr("Membandingkan file…", "Comparing files…"))
                            setFraction(0.5f + 0.5f * i / needContent.size)
                            try {
                                val remote = manifests[m.workshopId.toLong()]?.getOrThrow()
                                    ?: throw Exception(tr("daftar file tidak didapat dari Steam", "file list not received from Steam"))
                                if (remote.isEmpty()) throw Exception(tr("daftar file dari Steam kosong", "file list from Steam is empty"))
                                val r = compareContent(m, remote) { progress(prefix + it) }
                                m.remoteFileCount = r.total
                                m.coverageChecked = true
                                if (!r.same && r.coverage < 0.5) {
                                    // sebagian besar file lokal tidak ada di item ini → hampir pasti item Workshop yang salah
                                    val pct = (r.coverage * 100).toInt()
                                    m.updateAvailable = false
                                    m.installedVersion = ""
                                    m.status = tr("ID kemungkinan salah: hanya $pct% file lokal ada di item Workshop ini (versi B41/B42 lain atau modpack?). Tekan FIND ID.",
                                        "ID probably wrong: only $pct% of local files exist in this Workshop item (other B41/B42 version or a modpack?). Tap FIND ID.")
                                    panel.log("WRONG", "${m.displayName} · $pct% match", error = true)
                                    AppLog.i("${m.displayName}: ID ${m.workshopId} kemungkinan salah, cakupan $pct%")
                                } else if (r.same) {
                                    m.installedVersion = m.remoteVersion
                                    m.updateAvailable = false
                                    m.status = tr("Terbaru ✓ (isi sama dengan Workshop)", "Up to date ✓ (same contents as Workshop)")
                                    panel.log("SHA1", "${m.displayName} · ${r.total} files", "MATCH")
                                } else {
                                    diffMods++
                                    panel.log("DIFF", tr("${m.displayName} · ${r.different.size}/${r.total} beda", "${m.displayName} · ${r.different.size}/${r.total} differ"), "UPDATE")
                                    m.updateAvailable = true
                                    // Tandai versi lama, supaya cek berikutnya tidak perlu bandingkan isi lagi.
                                    m.installedVersion = OUTDATED
                                    m.status = tr("Ada update! (${r.different.size} dari ${r.total} file berbeda)", "Update available! (${r.different.size} of ${r.total} files differ)")
                                    AppLog.i("${m.displayName}: file berbeda ${r.different.take(15)}")
                                }
                            } catch (e: FolderMissing) {
                                // folder hilang: kalau ada entri lain untuk folder yang sama (duplikat), buang yang ini
                                val dup = mods.any { o -> o !== m && o.game == m.game && o.sourceType == "folder" &&
                                    o.subPath.equals(m.subPath, ignoreCase = true) && (m.subPath.isNotBlank() || o.name == m.name) }
                                if (dup) {
                                    mods.remove(m)
                                    removedDup++
                                    AppLog.i("Duplikat dibuang (folder lama tidak ada): ${m.displayName} ${m.sourceUri}")
                                    panel.log("CLEAN", tr("${m.displayName}: duplikat lama dibuang", "${m.displayName}: old duplicate removed"), "OK")
                                } else {
                                    AppLog.w("Cek isi ${m.workshopId} (${m.displayName}): folder tidak ditemukan ${m.sourceUri} / ${m.subPath}")
                                    panel.log("FAIL", tr("${m.displayName}: folder tidak ada (scan ulang)", "${m.displayName}: folder missing (rescanned)"), error = true)
                                    panel.failed()
                                    m.updateAvailable = false
                                    m.status = tr("Gagal: folder mod tidak ada di HP (sudah dicek ulang). Tekan DEL untuk buang dari daftar.", "Failed: mod folder is not on the phone (rescanned). Tap DEL to remove it from the list.")
                                }
                            } catch (e: Exception) {
                                AppLog.e("Cek isi ${m.workshopId} (${m.displayName}) gagal", e)
                                panel.log("FAIL", "${m.displayName}: ${e.message}", error = true)
                                panel.failed()
                                m.updateAvailable = false
                                m.status = tr("Gagal cek isi: ${e.message ?: e.javaClass.simpleName}", "Failed content check: ${e.message ?: e.javaClass.simpleName}")
                            }
                            store.save(mods)
                            renderList()
                        }
                        mfDir.deleteRecursively()
                        if (removedDup > 0) toast(tr("$removedDup duplikat lama dibuang dari daftar", "$removedDup old duplicates removed from the list"))
                    }
                }
                store.save(mods)
                renderList()
                val updates = targets.count { it.updateAvailable && it in mods }
                visible.forEach { it.isNew = false }
                store.setLastScan(game.key, targets.size)
                renderSummary()
                panel.caption(tr("CEK UPDATE · SELESAI", "CHECK UPDATES · DONE"))
                panel.title(if (updates == 0) tr("Semua terbaru", "All up to date") else tr("$updates mod perlu update", "$updates mods need updating"))
                panel.badge(tr("SELESAI", "DONE"))
                panel.fraction(1f)
                panel.detail("")
                panel.log("DONE", tr("${targets.size} mod dicek dalam ${fmtDur((System.currentTimeMillis() - t0) / 1000)}", "${targets.size} mods checked in ${fmtDur((System.currentTimeMillis() - t0) / 1000)}"), "✓")
                setBusy(false)
                toast(if (updates == 0) tr("Semua mod sudah terbaru", "All mods are up to date") else tr("$updates mod perlu diupdate", "$updates mods need updating"))
            } catch (e: Exception) {
                AppLog.e("Gagal cek update", e)
                panel.aborted()
                setBusy(false)
                toast(tr("Gagal cek: ${e.message}. Cek koneksi internet.", "Check failed: ${e.message}. Check your internet connection."))
            }
        }
    }

    /** Bandingkan file mod lokal dengan daftar file resmi (manifest) dari Steam. */
    /** Ambil bagian daftar file yang milik mod ini (Zomboid: hanya folder mods/<folder>/). */
    private fun scopeFor(m: ModEntry, remote: List<ModFiles.RemoteFile>): List<ModFiles.RemoteFile> {
        if (m.game != Game.ZOMBOID.key) return remote
        if (m.contentPrefix.isEmpty() || remote.none { it.path.startsWith(m.contentPrefix) }) {
            m.contentPrefix = ModFiles.findModPrefix(remote, m.subPath.ifBlank { m.name })
                ?: throw Exception(tr("Item Workshop ini tidak berisi folder mod \"${m.subPath}\". Cek ID-nya.", "This Workshop item doesn't contain the mod folder \"${m.subPath}\". Check the ID."))
        }
        return ModFiles.scope(remote, m.contentPrefix)
    }

    private class FolderMissing : Exception(tr("Folder mod tidak ditemukan / izin hilang. Tambahkan ulang foldernya.", "Mod folder not found / permission lost. Add the folder again."))

    private suspend fun compareContent(
        m: ModEntry,
        remoteAll: List<ModFiles.RemoteFile>,
        onProgress: (String) -> Unit,
    ): ModFiles.CompareResult = withContext(Dispatchers.IO) {
        val remote = scopeFor(m, remoteAll)
        when (m.sourceType) {
            "folder" -> {
                val dir = ModFiles.locateFolder(this@MainActivity, m)
                    ?: throw FolderMissing()
                ModFiles.compareFolder(this@MainActivity, dir, remote, onProgress)
            }
            "zip" -> ModFiles.compareZip(this@MainActivity, Uri.parse(m.sourceUri), m.zipPrefix, remote, onProgress)
            else -> throw Exception(tr("Tidak ada file lokal untuk dibandingkan", "No local files to compare"))
        }
    }

    // ------------------------------------------------------------------ update

    private fun updatable() = visible.filter { it.updateAvailable && it.workshopId.isNotBlank() }

    /** Hanya mod yang aktif di dalam game. */
    private fun updateActive() {
        if (activeUnknown()) { askActiveFolder(); return }
        val list = updatable().filter { it.active == ActiveMods.ON }
        if (list.isEmpty() && updatable().isNotEmpty()) {
            toast(tr("Tidak ada mod aktif yang perlu diupdate", "No active mods need updating"))
            return
        }
        updateAll(list)
    }

    private fun updateAll(list: List<ModEntry> = updatable()) {
        if (list.isEmpty()) {
            toast(tr("Tidak ada mod yang perlu diupdate. Tekan \"Cek update\" dulu.", "No mods need updating. Tap SCAN UPDATE first."))
            return
        }
        val total = list.sumOf { it.remoteSize }
        CmdDialog(this)
            .setTitle(tr("Update ${list.size} mod?", "Update ${list.size} mods?"))
            .setMessage(
                (if (total > 0) tr("Total download sekitar ${fmtSize(total)}.\n\n", "Total download about ${fmtSize(total)}.\n\n") else "") +
                    tr("Biarkan aplikasi tetap terbuka sampai selesai.", "Keep the app open until it finishes.")
            )
            .setPositiveButton("Update") { _, _ -> updateMods(list) }
            .setNegativeButton(tr("Batal", "Cancel"), null)
            .show()
    }

    private fun updateMods(list: List<ModEntry>) {
        if (busy) return
        if (list.any { it.sourceType == "none" } && outputRoot() == null) {
            CmdDialog(this)
                .setTitle(tr("Pilih folder hasil", "Choose output folder"))
                .setMessage(
                    if (game == Game.ZOMBOID) tr("Mod dari link akan disimpan di folder yang kamu pilih. Pilih folder Zomboid/mods milik Zomdroid supaya langsung terpasang.", "Mods from links are saved to the folder you choose. Pick Zomdroid's Zomboid/mods folder so they're installed right away.")
                    else if (game == Game.KENSHI) kenshiPickText()
                    else tr("Mod dari link akan disimpan di folder yang kamu pilih (misalnya Download/RimMods).", "Mods from links are saved to the folder you choose (for example Download/RimMods).")
                )
                .setPositiveButton(tr("Pilih", "Choose")) { _, _ ->
                    afterOutputPicked = { updateMods(list) }
                    pickOutput.launch(null)
                }
                .setNegativeButton(tr("Batal", "Cancel"), null)
                .show()
            return
        }
        job {
            setBusy(true, tr("Menghubungkan ke Steam…", "Connecting to Steam…"))
            panel.start(tr("UPDATE MOD · ${list.size} MOD", "UPDATE · ${list.size} MODS"), tr("Menghubungkan ke Steam…", "Connecting to Steam…"), "LOGIN")
            if (!ensureSteam()) {
                panel.aborted()
                setBusy(false)
                return@job
            }
            refreshSteamStatus()
            var ok = 0
            val total = list.sumOf { it.remoteSize }
            if (total > 0) AppLog.i("Update ${list.size} mod, total ${fmtSize(total)}")
            val states = list.map { it.displayName to ProgressPanel.ItemState.PENDING }.toMutableList()
            list.forEachIndexed { i, m ->
                states[i] = m.displayName to ProgressPanel.ItemState.CURRENT
                panel.items(states.toList())
                panel.caption(tr("UPDATE MOD · ${i + 1} DARI ${list.size}", "UPDATE · ${i + 1} OF ${list.size}"))
                panel.title(m.displayName)
                panel.badge("DOWNLOAD")
                AppLog.i("Mulai update ${m.workshopId} (${m.displayName}), sumber=${m.sourceType}")
                try {
                    val written = mutableListOf<String>()
                    val wasLink = m.sourceType == "none"
                    updateOne(m, { progress(it) }, written = written, onFraction = { f -> setFraction(f) })
                    // mod dari LINK/ID: setelah terpasang dicatat sebagai mod folder (supaya tidak muncul dobel)
                    if (wasLink && written.isNotEmpty()) store.outputFor(game.key)?.let { root -> linkToFolder(m, root, written) }
                    ok++
                    states[i] = m.displayName to ProgressPanel.ItemState.DONE
                    panel.log("DONE", m.displayName, "✓")
                } catch (e: SteamManager.LoginRequired) {
                    m.status = tr("Gagal: perlu login Steam lagi", "Failed: Steam login needed again")
                    states[i] = m.displayName to ProgressPanel.ItemState.FAILED
                    panel.log("FAIL", tr("${m.displayName}: perlu login lagi", "${m.displayName}: login needed again"), error = true)
                } catch (e: Exception) {
                    AppLog.e("Update ${m.workshopId} (${m.displayName}) gagal", e)
                    val hint = if (SteamManager.anonymous) tr(" · mode anonymous mungkin ditolak, tekan LOGIN lalu coba lagi", " · anonymous mode may be refused, tap LOGIN and try again") else ""
                    m.status = tr("Gagal: ${e.message ?: e.javaClass.simpleName}", "Failed: ${e.message ?: e.javaClass.simpleName}") + hint
                    states[i] = m.displayName to ProgressPanel.ItemState.FAILED
                    panel.log("FAIL", "${m.displayName}: ${e.message}", error = true)
                }
                panel.items(states.toList())
                store.save(mods)
                runOnUiThread { renderList() }
            }
            if (ok > 0) store.setLastUpdate(game.key, ok)
            renderSummary()
            panel.caption(tr("UPDATE MOD · SELESAI", "UPDATE · DONE"))
            panel.title(tr("$ok dari ${list.size} berhasil", "$ok of ${list.size} succeeded"))
            panel.badge(tr("SELESAI", "DONE"))
            panel.fraction(1f)
            panel.detail("")
            setBusy(false)
            toast(tr("Selesai: $ok dari ${list.size} mod berhasil", "Done: $ok of ${list.size} mods succeeded"))
        }
    }

    /** Teruskan pesan salin ke status dan ke terminal. */
    private fun copyLog(onProgress: (String) -> Unit): (String) -> Unit = { msg ->
        onProgress(msg)
        when {
            msg.startsWith(tr("Menyalin ", "Copying ")) -> panel.log("COPY", msg.removePrefix(tr("Menyalin ", "Copying ")), "✓")
            msg.startsWith(tr("Mengemas ", "Packing ")) -> panel.log("ZIP", msg.removePrefix(tr("Mengemas ", "Packing ")), "✓")
            msg.startsWith(tr("Menghapus file lama", "Removing old files")) -> panel.log("CLEAN", tr("hapus file versi lama", "remove old version files"))
            msg.startsWith(tr("Menghapus ", "Removing ")) -> panel.log("DEL", msg.removePrefix(tr("Menghapus ", "Removing ")), "✓")
        }
    }

    private fun outputRoot(): DocumentFile? =
        store.outputFor(game.key)?.let { DocumentFile.fromTreeUri(this, Uri.parse(it)) }?.takeIf { it.canWrite() }

    private suspend fun updateOne(
        m: ModEntry,
        onProgress: (String) -> Unit,
        rootOverride: DocumentFile? = null,
        written: MutableList<String>? = null,
        onFraction: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val work = File(cacheDir, "dl/${m.workshopId}")
        work.deleteRecursively()
        work.mkdirs()
        try {
            if (m.remoteVersion.isEmpty()) {
                WorkshopApi.getDetails(listOf(m.workshopId))[m.workshopId]?.let {
                    m.remoteVersion = it.contentId
                    m.remoteSize = it.fileSize
                    m.remoteTime = it.timeUpdated
                    if (m.remoteTitle == null) m.remoteTitle = it.title
                }
            }
            // Untuk folder mod yang sudah ada: cari dulu file mana saja yang berubah, lalu download itu saja.
            var plan: ModFiles.UpdatePlan? = null
            var target: DocumentFile? = null
            if (m.sourceType == "folder") {
                target = ModFiles.locateFolder(this@MainActivity, m)
                    ?: throw Exception(tr("Folder mod lama tidak ditemukan / izin hilang. Tambahkan ulang foldernya.", "Old mod folder not found / permission lost. Add the folder again."))
                if (!target.canWrite()) throw Exception(tr("Tidak ada izin menulis ke folder mod lama", "No permission to write to the old mod folder"))
                // sebelum file-filenya ditimpa
                try { estimateInstalled(m, target.uri) } catch (e: Exception) { AppLog.w("Tanggal pasang tidak terbaca: ${e.message}") }
                panel.badge(tr("CEK ISI", "CONTENT"))
                onProgress(tr("Ambil daftar file dari Steam…", "Getting file list from Steam…"))
                val mfDir = File(cacheDir, "mf1/${m.workshopId}")
                try {
                    val remote = scopeFor(m, SteamManager.fetchManifest(this@MainActivity, m.workshopId.toLong(), mfDir) {})
                    panel.log("MANIFEST", "${remote.size} files", "OK")
                    m.remoteFileCount = remote.size
                    onProgress(tr("Membandingkan dengan file di HP…", "Comparing with files on the phone…"))
                    val p = ModFiles.planFolderUpdate(this@MainActivity, target, remote, onProgress)
                    plan = p
                    panel.log("PLAN", tr("${p.changed.size} file berubah · ${p.obsolete.size} dihapus", "${p.changed.size} files changed · ${p.obsolete.size} removed"), "OK")
                    AppLog.i("Rencana update ${m.workshopId}: ${p.changed.size} berubah, ${p.obsolete.size} usang (dari ${remote.size})")
                } catch (e: Exception) {
                    AppLog.e("Cek isi sebelum update gagal, download semua file", e)
                    panel.log("PLAN", tr("gagal (${e.message}), download semua", "failed (${e.message}), downloading everything"), error = true)
                } finally {
                    mfDir.deleteRecursively()
                }
                if (plan != null && plan.changed.isEmpty()) {
                    // tidak ada file berubah: tidak perlu download, cukup hapus file usang (kalau ada)
                    if (plan.obsolete.isNotEmpty()) {
                        ModFiles.applyChanges(this@MainActivity, target!!, cacheDir, plan, copyLog(onProgress))
                        AppLog.i("Update ${m.workshopId}: tidak ada file berubah, ${plan.obsolete.size} file usang dihapus")
                    }
                    syncMarker(m, target!!)
                    m.updateAvailable = false
                    m.installedVersion = m.remoteVersion
                    m.status = tr("Sudah terbaru ✓ (isi sama dengan Workshop)", "Already up to date ✓ (same contents as Workshop)")
                    onFraction(1f)
                    return@withContext
                }
            }
            panel.badge("DOWNLOAD")
            onProgress(tr("Download dari Steam…", "Downloading from Steam…"))
            // Persen per tahap: DOWNLOAD 0..100%, lalu COPYING 0..100% (sesuai jumlah file tersalin)
            val t0 = System.currentTimeMillis()
            val bytes = java.util.concurrent.atomic.AtomicLong(0)
            val files = java.util.concurrent.atomic.AtomicInteger(0)
            val chunks = java.util.concurrent.atomic.AtomicInteger(0)
            val size = plan?.changed?.sumOf { it.size }?.takeIf { it > 0 } ?: m.remoteSize
            val fileTotal = plan?.changed?.size ?: m.remoteFileCount
            // kecepatan dihitung dari 4 detik terakhir (bukan sejak mulai, karena awal-awal ada proses login/daftar file)
            val samples = ArrayDeque<Pair<Long, Long>>()
            fun dlStats() {
                val got = bytes.get()
                val now = System.currentTimeMillis()
                val speed: Double
                synchronized(samples) {
                    samples.addLast(now to got)
                    while (samples.size > 2 && now - samples.first().first > 4000) samples.removeFirst()
                    val (t1, b1) = samples.first()
                    speed = if (now - t1 >= 300) (got - b1) * 1000.0 / (now - t1) else 0.0
                }
                val left = if (size > 0 && speed > 0) ((size - got).coerceAtLeast(0) / speed).toLong() else -1
                panel.stats(
                    (if (fileTotal > 0) "${files.get()}/$fileTotal" else "${files.get()}") to "file",
                    fmtSize(got) to (if (size > 0) tr("dari ${fmtSize(size)}", "of ${fmtSize(size)}") else tr("terunduh", "downloaded")),
                    "${fmtSize(speed.toLong())}/s" to tr("kecepatan", "speed"),
                    (if (left >= 0) "~${fmtDur(left)}" else "-") to tr("sisa", "left"),
                )
                onProgress("Download ${fmtSize(got)}" + if (size > 0) " / ${fmtSize(size)}" else "")
            }
            val partial = SteamManager.downloadMod(
                this@MainActivity,
                m.workshopId.toLong(),
                work,
                onlyFiles = plan?.changed?.map { m.contentPrefix + it.path }?.toSet(),
                onStatus = {},
                onFraction = { f ->
                    onFraction(f)
                    // Ukuran terunduh dihitung dari persentase (info byte per chunk tidak selalu dikirim library).
                    if (size > 0) bytes.accumulateAndGet((f.coerceIn(0f, 1f) * size).toLong()) { x, y -> maxOf(x, y) }
                    dlStats()
                },
                onChunk = { cumulative ->
                    // nilai dari library = total kumulatif depot, bukan per chunk
                    val prev = bytes.getAndAccumulate(cumulative) { x, y -> maxOf(x, y) }
                    val delta = (cumulative - prev).coerceAtLeast(0)
                    panel.log("CHUNK", "#${chunks.incrementAndGet()}  +${fmtSize(delta)} → zstd", "✓")
                    dlStats()
                },
                onFile = { name ->
                    files.incrementAndGet()
                    val rel = name.substringAfter(work.absolutePath).trimStart('/', '\\')
                    panel.log("FILE", rel.ifBlank { name.substringAfterLast('/') }, "✓")
                    dlStats()
                },
            )
            val dlSecs = (System.currentTimeMillis() - t0) / 1000
            panel.badge(tr("MENYALIN", "COPYING"))
            onFraction(0f)
            val copyTotal = ModFiles.downloadedFiles(work).size
            m.lastUpdatedFiles = copyTotal
            val c0 = System.currentTimeMillis()
            val cSamples = ArrayDeque<Pair<Long, Long>>()
            // progres salin: file tersalin, kecepatan (4 dtk terakhir), sisa waktu, lama berjalan
            val copyCb: CopyProgress = { done, total, b, totalB ->
                onFraction(if (total > 0) done.toFloat() / total else 1f)
                val now = System.currentTimeMillis()
                val speed: Double
                synchronized(cSamples) {
                    cSamples.addLast(now to b)
                    while (cSamples.size > 2 && now - cSamples.first().first > 4000) cSamples.removeFirst()
                    val (t1, b1) = cSamples.first()
                    speed = if (now - t1 >= 300) (b - b1) * 1000.0 / (now - t1) else 0.0
                }
                val left = if (totalB > 0 && speed > 0) ((totalB - b).coerceAtLeast(0) / speed).toLong() else -1
                panel.stats(
                    "$done/$total" to tr("file disalin", "files copied"),
                    "${fmtSize(speed.toLong())}/s" to tr("kecepatan", "speed"),
                    (if (left >= 0) "~${fmtDur(left)}" else "-") to tr("sisa", "left"),
                    fmtDur((now - c0) / 1000) to tr("berjalan", "elapsed"),
                )
            }
            val copyFrac: (Float) -> Unit = { f -> copyCb((f * copyTotal).toInt(), copyTotal, 0, 0) }
            // Zomboid: isi folder mod ada di dalam "mods/<folder>/" pada item Workshop
            val src = if (m.contentPrefix.isNotEmpty()) File(work, m.contentPrefix) else work
            if (!partial && m.game == Game.RIMWORLD.key) ModFiles.ensurePublishedId(work, m.workshopId)

            when (m.sourceType) {
                "folder" -> {
                    val dir = target!!
                    if (partial && plan != null) {
                        // hanya tulis file yang berubah + hapus file usang
                        ModFiles.applyChanges(this@MainActivity, dir, src, plan, copyLog(onProgress), copyCb)
                    } else {
                        if (!src.isDirectory) throw Exception(tr("Folder mod tidak ada di hasil download (${m.contentPrefix})", "Mod folder missing from the download (${m.contentPrefix})"))
                        ModFiles.replaceFolder(this@MainActivity, dir, src, copyLog(onProgress), copyCb)
                    }
                    syncMarker(m, dir)
                }
                "zip" -> {
                    ModFiles.rewriteZip(this@MainActivity, Uri.parse(m.sourceUri), m.zipPrefix, work, copyLog(onProgress), copyFrac)
                }
                else -> {
                    val out = rootOverride ?: outputRoot() ?: throw Exception(tr("Folder hasil belum dipilih", "Output folder not chosen yet"))
                    val zMods = work.walkTopDown().maxDepth(3)
                        .firstOrNull { it.isDirectory && it.name.equals("mods", true) }
                    if (m.game == Game.ZOMBOID.key && zMods != null) {
                        // Zomboid: setiap folder di dalam "mods/" dipasang sebagai folder mod tersendiri
                        val subs = zMods.listFiles()?.filter { it.isDirectory }.orEmpty()
                        val allBytes = subs.sumOf { d -> ModFiles.downloadedFiles(d).sumOf { it.length() } }
                        var filesBefore = 0
                        var bytesBefore = 0L
                        subs.forEach { d ->
                            val fb = filesBefore
                            val bb = bytesBefore
                            ModFiles.writeNewFolder(this@MainActivity, out, d.name, d, copyLog(onProgress)) { done, _, b, _ ->
                                copyCb(fb + done, copyTotal, bb + b, allBytes)
                            }
                            written?.add(d.name)
                            val sub = ModFiles.downloadedFiles(d)
                            filesBefore += sub.size
                            bytesBefore += sub.sumOf { it.length() }
                        }
                    } else {
                        // Kenshi: folder Workshop bernama ID item (steamapps/workshop/content/233860/<ID>)
                        // Kenshi: folder Workshop → nama = ID item; folder mods → nama = nama file .mod (mods/<Nama>/<Nama>.mod)
                        val folderName = if (m.game != Game.KENSHI.key) ModFiles.safeFolderName(m.displayName, m.workshopId)
                            else if (ModFiles.isKenshiWorkshop(out)) m.workshopId
                            else work.listFiles()?.filter { it.isFile && it.name.endsWith(".mod", true) }?.map { it.name.dropLast(4) }?.sorted()?.firstOrNull()
                                ?: ModFiles.safeFolderName(m.displayName, m.workshopId)
                        ModFiles.writeNewFolder(this@MainActivity, out, folderName, work, copyLog(onProgress), copyCb)
                        written?.add(folderName)
                    }
                }
            }
            if (m.game == Game.KENSHI.key) {
                m.hasDll = if (!partial) work.walkTopDown().maxDepth(2).any { it.isFile && it.name.endsWith(".dll", true) }
                    else target?.let { ModFiles.kenshiHasDll(this@MainActivity, it) } ?: m.hasDll
            }
            val cpSecs = (System.currentTimeMillis() - c0) / 1000
            panel.log("TIME", "download ${fmtDur(dlSecs)} · copy ${fmtDur(cpSecs)}", "✓")
            AppLog.i("Waktu update ${m.workshopId}: download ${dlSecs} dtk, salin ${cpSecs} dtk ($copyTotal file)")
            m.localTime = maxOf(System.currentTimeMillis() / 1000, m.remoteTime)
            m.packageId = "" // dibaca ulang, siapa tahu berubah
            m.lastUpdated = System.currentTimeMillis()
            m.updateAvailable = false
            m.installedVersion = m.remoteVersion
            AppLog.i("Berhasil update ${m.workshopId} (${m.displayName})")
            m.status = tr("Berhasil diupdate ✓ (${fmt(m.remoteTime)})", "Updated ✓ (${fmt(m.remoteTime)})")
        } finally {
            work.deleteRecursively()
        }
    }

    // ------------------------------------------------------------------ Steam login

    private fun refreshSteamStatus() {
        val acc = SteamManager.accountName ?: SteamManager.savedAccount(this)
        if (acc == null && SteamManager.anonymous && SteamManager.loggedIn) {
            val t = android.text.SpannableStringBuilder("> steam_session: ")
            val st = t.length
            t.append("anonymous ● ONLINE")
            t.setSpan(android.text.style.ForegroundColorSpan(Hx.GREEN), st, t.length, 0)
            t.setSpan(android.text.style.StyleSpan(Typeface.BOLD), st, t.length, 0)
            steamStatus.text = t
            steamButton.text = "LOGIN"
        } else if (acc != null) {
            val on = SteamManager.loggedIn
            val t = android.text.SpannableStringBuilder("> steam_session: ")
            val st = t.length
            t.append("$acc ${if (on) "● ONLINE" else "○ OFFLINE"}")
            t.setSpan(android.text.style.ForegroundColorSpan(if (on) Hx.GREEN else Hx.BRIGHT), st, t.length, 0)
            t.setSpan(android.text.style.StyleSpan(Typeface.BOLD), st, t.length, 0)
            steamStatus.text = t
            steamButton.text = "LOGOUT"
        } else {
            steamStatus.text = "> steam_session: anonymous\n  " + tr("(tanpa login · LOGIN = pakai akun)", "(no login needed · LOGIN = use account)")
            steamButton.text = "LOGIN"
        }
    }

    private fun onSteamButton() {
        if (SteamManager.savedAccount(this) != null || (SteamManager.loggedIn && !SteamManager.anonymous)) {
            SteamManager.logout(this)
            refreshSteamStatus()
            toast(tr("Sudah logout", "Logged out"))
        } else {
            job {
                setBusy(true, tr("Login Steam…", "Steam login…"))
                if (!ensureSteam(forceAccount = true)) panel.aborted()
                setBusy(false)
                refreshSteamStatus()
            }
        }
    }

    /** Pastikan sudah login. Menampilkan dialog login kalau perlu. */
    private suspend fun ensureSteam(forceAccount: Boolean = false): Boolean {
        try {
            SteamManager.ensureLoggedIn(this, forceAccount)
            return true
        } catch (_: SteamManager.LoginRequired) {
        } catch (e: Exception) {
            AppLog.e("Tidak bisa tersambung ke Steam", e)
            toast(tr("Tidak bisa tersambung ke Steam: ${e.message}", "Can't connect to Steam: ${e.message}"))
            return false
        }
        while (true) {
            val cred = askCredentials() ?: return false
            try {
                progress(tr("Login sebagai ${cred.first}…", "Logging in as ${cred.first}…"))
                SteamManager.loginWithPassword(this, cred.first, cred.second, UiLogin())
                refreshSteamStatus()
                toast(tr("Login berhasil", "Login successful"))
                return true
            } catch (e: Exception) {
                val cause = (e.cause ?: e)
                if (e is SteamManager.LoginCancelled || cause is CancellationException) {
                    AppLog.i("Login dibatalkan")
                    return false
                }
                AppLog.e("Login Steam gagal", e)
                toast(tr("Login gagal: ${cause.message ?: cause.javaClass.simpleName}", "Login failed: ${cause.message ?: cause.javaClass.simpleName}"))
            }
        }
    }

    private suspend fun askCredentials(): Pair<String, String>? = suspendCancellableCoroutine { cont ->
        val user = EditText(this).apply {
            hint = tr("Username Steam", "Steam username")
            setText(SteamManager.savedAccount(this@MainActivity) ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val pass = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(8), px(20), 0)
            addView(user); addView(pass)
            addView(TextView(this@MainActivity).apply {
                text = tr("Login langsung ke server Steam (sama seperti RimDroid). Password tidak disimpan; yang disimpan hanya token login di HP ini. Akun harus punya ${game.title}.", "Logs in directly to Steam's servers (same as RimDroid). The password isn't stored; only a login token is kept on this phone. The account must own ${game.title}.")
                textSize = 12f
                alpha = 0.7f
                setPadding(0, px(8), 0, 0)
            })
        }
        var resumed = false
        CmdDialog(this)
            .setTitle(tr("Login Steam", "Steam login"))
            .setView(box)
            .setCancelable(false)
            .setPositiveButton("Login") { _, _ ->
                val u = user.text.toString().trim()
                val p = pass.text.toString()
                resumed = true
                cont.resume(if (u.isBlank() || p.isBlank()) null else u to p)
            }
            .setNegativeButton(tr("Batal", "Cancel")) { _, _ -> resumed = true; cont.resume(null) }
            .setOnDismissListener { if (!resumed) cont.resume(null) }
            .show()
    }

    /** Dialog verifikasi Steam (Steam Guard) yang dipakai selama login. */
    private inner class UiLogin : SteamManager.LoginUi {

        private suspend fun <T> dialog(build: (CmdDialog, (T) -> Unit) -> Unit): T =
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    var done = false
                    val finish: (T) -> Unit = { v -> if (!done) { done = true; cont.resume(v) } }
                    val b = CmdDialog(this@MainActivity).setCancelable(false)
                    build(b, finish)
                    b.show()
                }
            }

        override suspend fun chooseApproveInApp(): Boolean = dialog { b, finish ->
            b.setTitle(tr("Verifikasi Steam Guard", "Steam Guard verification"))
                .setMessage(tr("Pilih cara verifikasi login:", "Choose how to verify the login:"))
                .setPositiveButton(tr("Setujui di app Steam", "Approve in the Steam app")) { _, _ -> finish(true) }
                .setNegativeButton(tr("Masukkan kode", "Enter code")) { _, _ -> finish(false) }
        }

        override suspend fun waitApproved(): Boolean = dialog { b, finish ->
            b.setTitle(tr("Setujui di aplikasi Steam", "Approve in the Steam app"))
                .setMessage(
                    tr("1. Buka aplikasi Steam di HP-mu.\n" +
                        "2. Tekan \"Approve / Setujui\" pada permintaan login \"ModSync Update\".\n" +
                        "3. Kembali ke sini, lalu tekan tombol \"Sudah disetujui\".\n\n" +
                        "Tidak apa-apa kalau koneksi sempat putus saat kamu pindah aplikasi, nanti otomatis tersambung lagi.",
                        "1. Open the Steam app on your phone.\n" +
                        "2. Tap \"Approve\" on the \"ModSync Update\" sign-in request.\n" +
                        "3. Come back here and tap \"I approved it\".\n\n" +
                        "It's fine if the connection drops while you switch apps; it reconnects automatically.")
                )
                .setPositiveButton(tr("Sudah disetujui", "I approved it")) { _, _ -> finish(true) }
                .setNegativeButton(tr("Batal", "Cancel")) { _, _ -> finish(false) }
        }

        override suspend fun askCode(isEmail: Boolean, hint: String?, previousWrong: Boolean): String? = dialog { b, finish ->
            val input = EditText(this@MainActivity).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                this.hint = tr("Kode", "Code")
            }
            val msg = (if (previousWrong) tr("Kode salah, coba lagi.\n", "Wrong code, try again.\n") else "") +
                if (isEmail) tr("Steam mengirim kode ke email ${hint ?: "kamu"}.", "Steam sent a code to ${hint ?: "your"} email.") else tr("Buka aplikasi Steam → Steam Guard, lalu masukkan kode 5 karakternya.", "Open the Steam app → Steam Guard, then enter the 5-character code.")
            b.setTitle(if (isEmail) tr("Kode dari email", "Code from email") else tr("Kode Steam Guard", "Steam Guard code"))
                .setMessage(msg)
                .setView(padded(input))
                .setPositiveButton("OK") { _, _ -> finish(input.text.toString().trim().uppercase().ifBlank { null }) }
                .setNegativeButton(tr("Batal", "Cancel")) { _, _ -> finish(null) }
        }
    }
}
