package com.ronald.rimmodupdater

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Kotak proses ala Dynamic Island ([IslandView]): kapsul kecil + detail (angka, terminal hijau, daftar mod).
 * Semua fungsi aman dipanggil dari thread mana pun; tampilan diperbarui paling cepat tiap ~80 ms.
 */
class ProgressPanel(private val ctx: Context) {

    enum class ItemState { PENDING, CURRENT, DONE, FAILED }

    private val density = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * density).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    // --- warna
    private val cText = Color.parseColor("#C9FFE0")
    private val cMuted = Color.parseColor("#1F9E57")
    private val tGreen = Color.parseColor("#7DFFA8")
    private val tTime = Color.parseColor("#3F7A55")
    private val tTag = Color.parseColor("#B6FFCF")
    private val tOk = Color.parseColor("#3DFF8B")
    private val tErr = Color.parseColor("#FF7A6E")
    private val okGreen = Color.parseColor("#39FF88")
    private val failRed = Color.parseColor("#E0605A")

    // --- state (dibaca di main thread saat render)
    @Volatile private var caption = ""
    @Volatile private var title = ""
    @Volatile private var badge = ""
    @Volatile private var fraction: Float? = null

    /** Ringkasan proses yang sedang berjalan (untuk kotak "job" di menu ☰). */
    val jobSummary: String
        get() {
            val pct = fraction?.let { " ${(it * 100).toInt()}%" } ?: ""
            return listOf(caption, "$title · $badge$pct").filter { it.isNotBlank() && it != " · " }.joinToString("\n> ")
        }
    @Volatile private var stats: List<Pair<String, String>> = emptyList()
    @Volatile private var detail = ""
    @Volatile private var items: List<Pair<String, ItemState>> = emptyList()
    private val lines = ArrayDeque<CharSequence>()
    private val maxLines = 8

    // efek mengetik: baris baru masuk antrean lalu "diketik" huruf per huruf
    private val queue = ArrayDeque<CharSequence>()
    private var typing: CharSequence? = null
    private var typed = 0
    private var typerOn = false
    private var cursorOn = true
    private var lastBlink = 0L
    private val typer = object : Runnable {
        override fun run() {
            var busy: Boolean
            synchronized(lines) {
                if (typing == null && queue.isNotEmpty()) { typing = queue.removeFirst(); typed = 0 }
                // kalau antrean menumpuk (proses cepat), baris lama langsung tampil penuh
                while (queue.size > 4) {
                    typing?.let { lines.addLast(it) }
                    typing = queue.removeFirst(); typed = 0
                }
                while (lines.size > maxLines - 1) lines.removeFirst()
                val t = typing
                if (t != null) {
                    typed += 2 + queue.size * 3
                    if (typed >= t.length) {
                        lines.addLast(t)
                        while (lines.size > maxLines) lines.removeFirst()
                        typing = null
                    }
                }
                busy = typing != null || queue.isNotEmpty()
            }
            renderTerm()
            if (busy) main.postDelayed(this, 22) else typerOn = false
        }
    }
    @Volatile private var dirty = false
    @Volatile private var scheduled = false

    /** Jumlah kegagalan yang tidak tercatat di [items]; aborted = proses berhenti di tengah. */
    @Volatile private var fails = 0
    @Volatile private var aborted = false
    private val failedCount get() = fails + items.count { it.second == ItemState.FAILED }
    private val trouble get() = aborted || failedCount > 0

    /** Tombol LOG di dalam kotak. */
    var onLog: () -> Unit = {}

    private fun toggle() = island.toggle()

    // --- bingkai yang berdenyut selama proses berjalan (merah kalau ada yang gagal)
    private var pulse: android.animation.ValueAnimator? = null
    private val argb = android.animation.ArgbEvaluator()

    private fun startPulse() {
        pulse?.cancel()
        pulse = android.animation.ValueAnimator.ofFloat(0.25f, 1f).apply {
            duration = 900
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
            addUpdateListener {
                island.border = argb.evaluate(it.animatedValue as Float, Color.parseColor("#0F3D24"), if (trouble) failRed else okGreen) as Int
            }
            start()
        }
    }

    private fun stopPulse() {
        pulse?.cancel()
        pulse = null
        island.border = if (trouble) failRed else okGreen
    }

    // --- views
    val island: IslandView
    private val view: LinearLayout   // detail di bawah kapsul
    private val ring = RingView(ctx)
    private val captionView: TextView
    private val titleView: TextView
    private val pctView: TextView
    private val statValues = mutableListOf<TextView>()
    private val statLabels = mutableListOf<TextView>()
    private val statCells = mutableListOf<View>()
    private val bar: LinearProgressIndicator
    private val detailView: TextView
    private val termTitle: TextView
    private val termText: TextView
    private val listView: TextView

    init {
        // --- kapsul: cincin, nama mod, keterangan, garis progres
        titleView = TextView(ctx).apply {
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(cText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        pctView = TextView(ctx).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(okGreen)
            setPadding(px(8), 0, 0, 0)
        }
        captionView = TextView(ctx).apply {
            textSize = 10.5f
            letterSpacing = 0.03f
            setTextColor(cMuted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, px(1), 0, px(5))
        }
        bar = LinearProgressIndicator(ctx).apply {
            max = 1000
            isIndeterminate = true
            trackThickness = px(4)
            trackCornerRadius = px(2)
            setIndicatorColor(okGreen)
            trackColor = Color.parseColor("#0F3D24")
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(15), px(12), px(20), px(12))
            addView(ring, LinearLayout.LayoutParams(px(38), px(38)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(pctView)
                })
                addView(captionView)
                addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(13) })
        }
        view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), 0, px(16), px(16))
        }

        val statsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(4), 0, 0, px(4))
        }
        repeat(4) {
            val v = TextView(ctx).apply {
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(cText)
                maxLines = 1
            }
            val l = TextView(ctx).apply {
                textSize = 11f
                setTextColor(cMuted)
                maxLines = 1
            }
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(v)
                addView(l)
            }
            statValues += v
            statLabels += l
            statCells += cell
            statsRow.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        view.addView(statsRow)

        detailView = TextView(ctx).apply {
            textSize = 12f
            setTextColor(cMuted)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(px(4), 0, 0, 0)
        }
        view.addView(detailView)

        // --- terminal
        val mono = Typeface.MONOSPACE
        val dots = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(5), px(8), px(5))
            setBackgroundColor(Color.parseColor("#0E1512"))
            listOf("#E0605A", "#E2B34A", "#5FBF6A").forEach { c ->
                addView(View(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(c))
                    }
                }, LinearLayout.LayoutParams(px(7), px(7)).apply { marginEnd = px(5) })
            }
        }
        termTitle = TextView(ctx).apply {
            textSize = 10.5f
            typeface = mono
            setTextColor(Color.parseColor("#5C8A6C"))
            setPadding(px(4), 0, 0, 0)
            text = "steam://depot/${SteamManager.appId}"
        }
        dots.addView(termTitle)
        termText = TextView(ctx).apply {
            textSize = 10.4f
            typeface = mono
            setTextColor(tGreen)
            setLineSpacing(0f, 1.25f)
            setPadding(px(8), px(7), px(8), px(7))
            setShadowLayer(6f * density, 0f, 0f, Color.argb(90, 80, 255, 150))
            minLines = this@ProgressPanel.maxLines
            maxLines = this@ProgressPanel.maxLines
            // penggeser baris panjang menelan ketukan, jadi teksnya sendiri yang meneruskannya
            setOnClickListener { toggle() }
        }
        val term = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#07090A"))
                setStroke(px(1), Color.parseColor("#1F3B2B"))
                cornerRadius = px(10).toFloat()
            }
            clipToOutline = true
            addView(dots, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(View(ctx).apply { setBackgroundColor(Color.parseColor("#1F3B2B")) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1)))
            // geser ke kanan/kiri untuk membaca baris panjang
            addView(android.widget.HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = true
                isFillViewport = true
                addView(termText, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        view.addView(term, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(8)
        })

        listView = TextView(ctx).apply {
            textSize = 12f
            setTextColor(cMuted)
            setLineSpacing(px(3).toFloat(), 1f)
        }
        val log = TextView(ctx).apply {
            text = "LOG"
            textSize = 11.5f
            typeface = mono
            gravity = Gravity.CENTER
            setTextColor(okGreen)
            setPadding(px(18), px(8), px(18), px(8))
            background = GradientDrawable().apply {
                setColor(0x1039FF88)
                setStroke(px(1), Color.parseColor("#1F9E57"))
                cornerRadius = px(8).toFloat()
            }
            setOnClickListener { onLog() }
        }
        view.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), px(10), 0, 0)
            addView(listView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(log)
        })

        island = IslandView(ctx, row, view)
        // pilihan terakhir (terbuka / kecil) diingat; bawaan terbuka
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        island.setExpanded(!prefs.getBoolean("islandSmall", false), false)
        island.onToggle = { open -> prefs.edit().putBoolean("islandSmall", !open).apply() }
    }

    // ------------------------------------------------------------------ API

    fun start(caption: String, title: String, badge: String) {
        synchronized(lines) { lines.clear(); queue.clear(); typing = null }
        this.caption = caption
        this.title = title
        this.badge = badge
        fraction = null
        stats = emptyList()
        detail = ""
        items = emptyList()
        fails = 0
        aborted = false
        main.post {
            termTitle.text = "steam://depot/${SteamManager.appId}"
            ring.end = RingView.End.NONE
            island.show()
            startPulse()
        }
        invalidate()
    }

    /** Proses selesai: ✓ hijau, atau ✕ merah kalau ada yang gagal / dibatalkan (tetap terlihat sebentar). */
    fun finish() = main.post {
        stopPulse()
        ring.end = if (trouble) RingView.End.FAILED else RingView.End.OK
        invalidate()
    }

    fun hide() = main.post {
        stopPulse()
        island.hide()
    }

    /** Satu mod gagal (untuk proses yang tidak memakai [items]). */
    fun failed() { fails++; invalidate() }

    /** Proses berhenti di tengah: batal, tidak bisa login, error. */
    fun aborted() { aborted = true; invalidate() }

    fun caption(s: String) { caption = s; invalidate() }
    fun title(s: String) { title = s; invalidate() }
    fun badge(s: String) { badge = s; invalidate() }
    fun detail(s: String) { detail = s; invalidate() }
    fun fraction(f: Float?) { fraction = f?.coerceIn(0f, 1f); invalidate() }
    fun stats(vararg s: Pair<String, String>) { stats = s.toList(); invalidate() }
    fun items(list: List<Pair<String, ItemState>>) { items = list; invalidate() }

    /** Tambah baris ke terminal. [ok] = teks hijau terang di akhir baris (misal "OK", "✓"). */
    fun log(tag: String, msg: String, ok: String? = null, error: Boolean = false) {
        val sb = SpannableStringBuilder()
        fun add(text: String, color: Int, bold: Boolean = false) {
            val st = sb.length
            sb.append(text)
            sb.setSpan(ForegroundColorSpan(color), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        add(timeFmt.format(Date()) + " ", tTime)
        add(tag.padEnd(8) + " ", if (error) tErr else tTag, bold = true)
        add(msg, if (error) tErr else tGreen)
        if (ok != null) add(" $ok", tOk)
        synchronized(lines) { queue.addLast(sb) }
        main.post {
            if (!typerOn) { typerOn = true; main.post(typer) }
        }
    }

    // ------------------------------------------------------------------ render

    private fun invalidate() {
        dirty = true
        if (scheduled) return
        scheduled = true
        main.postDelayed({
            scheduled = false
            if (dirty) {
                dirty = false
                render()
            }
        }, 80)
    }

    /** Gambar ulang terminal: baris selesai + baris yang sedang diketik + kursor. */
    private fun renderTerm() {
        val term = SpannableStringBuilder()
        synchronized(lines) {
            lines.forEachIndexed { i, l ->
                if (i > 0) term.append('\n')
                term.append(l)
            }
            val t = typing
            if (t != null) {
                if (lines.isNotEmpty()) term.append('\n')
                term.append(t.subSequence(0, typed.coerceAtMost(t.length)))
            }
        }
        val st = term.length
        term.append("█")
        // kursor tetap menyala saat mengetik, berkedip saat diam
        val now = android.os.SystemClock.uptimeMillis()
        if (typing != null) cursorOn = true
        else if (now - lastBlink > 450) { cursorOn = !cursorOn; lastBlink = now }
        term.setSpan(ForegroundColorSpan(if (cursorOn) tGreen else 0x00000000), st, term.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        termText.text = term
    }

    private fun render() {
        // ringkasan untuk notifikasi layanan latar
        JobState.title = listOf(caption, title).filter { it.isNotBlank() }.joinToString(" · ")
        JobState.text = buildString {
            val f = fraction
            append(badge)
            if (f != null) append(" · ${(f * 100).toInt()}%")
            stats.takeIf { it.isNotEmpty() }?.let { append("\n" + it.joinToString(" · ") { (v, l) -> "$v $l" }) }
            if (detail.isNotBlank()) append("\n" + detail)
        }.trim()
        JobState.fraction = fraction
        titleView.text = title
        // keterangan kapsul: "UPDATE · 2 OF 3 · 3.2 MB/s", ditambah jumlah yang gagal
        val speed = stats.firstOrNull { it.first.endsWith("/s") }?.first
        val sub = SpannableStringBuilder(listOf(caption, speed ?: badge.takeIf { !caption.endsWith(it) }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(" · "))
        val bad = failedCount
        if (bad > 0) {
            if (sub.isNotEmpty()) sub.append(" · ")
            val st = sub.length
            sub.append(tr("$bad GAGAL", "$bad FAILED"))
            sub.setSpan(ForegroundColorSpan(failRed), st, sub.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sub.setSpan(StyleSpan(Typeface.BOLD), st, sub.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        captionView.text = sub
        captionView.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        ring.alert = trouble
        ring.fraction = fraction
        bar.setIndicatorColor(if (trouble) failRed else okGreen)
        pctView.setTextColor(if (trouble) failRed else okGreen)

        val f = fraction
        if (f == null) {
            if (!bar.isIndeterminate) {
                bar.visibility = View.INVISIBLE
                bar.isIndeterminate = true
                bar.visibility = View.VISIBLE
            }
            pctView.text = ""
        } else {
            if (bar.isIndeterminate) {
                bar.visibility = View.INVISIBLE
                bar.isIndeterminate = false
                bar.visibility = View.VISIBLE
            }
            bar.setProgressCompat((f * 1000).toInt(), true)
            pctView.text = "${(f * 100).toInt()}%"
        }

        val s = stats
        statCells.forEachIndexed { i, cell ->
            if (i < s.size) {
                cell.visibility = View.VISIBLE
                statValues[i].text = s[i].first
                statLabels[i].text = s[i].second
            } else {
                cell.visibility = View.INVISIBLE
            }
        }
        (statCells.first().parent as View).visibility = if (s.isEmpty()) View.GONE else View.VISIBLE

        detailView.text = detail
        detailView.visibility = if (detail.isBlank()) View.GONE else View.VISIBLE

        renderTerm()

        val list = items
        if (list.isEmpty()) {
            listView.visibility = View.INVISIBLE   // tombol LOG tetap di kanan
        } else {
            listView.visibility = View.VISIBLE
            val sb = SpannableStringBuilder()
            list.forEachIndexed { i, (name, state) ->
                if (i > 0) sb.append("    ")
                val start = sb.length
                when (state) {
                    ItemState.DONE -> {
                        sb.append("✓\u00A0$name")
                        sb.setSpan(ForegroundColorSpan(okGreen), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    ItemState.CURRENT -> {
                        sb.append("●\u00A0$name")
                        sb.setSpan(ForegroundColorSpan(cText), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    ItemState.FAILED -> {
                        sb.append("✗\u00A0$name")
                        sb.setSpan(ForegroundColorSpan(failRed), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    ItemState.PENDING -> sb.append("○\u00A0$name")
                }
            }
            listView.text = sb
        }
    }
}
