package com.ronald.rimmodupdater

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.Interpolator
import android.widget.FrameLayout
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pegas ala iPhone: melewati tujuan sedikit lalu kembali. Dipakai dengan durasi [MS]. */
object Spring : Interpolator {
    const val MS = 820L
    override fun getInterpolation(x: Float): Float {
        if (x >= 1f) return 1f
        val t = x * MS / 1000f
        return 1f - exp(-7.5f * t) * (cos(8f * t) + 0.94f * sin(8f * t))
    }
}

/**
 * Bagian atas layar yang bisa dilipat: [fold] 0 = penuh, 1 = hilang. Isinya selalu diukur penuh lalu dipotong,
 * jadi daftar di bawahnya ikut naik / turun mulus.
 */
class FoldLayout(ctx: Context) : FrameLayout(ctx) {
    var fold = 0f
        set(v) {
            if (field == v) return
            field = v
            val k = v.coerceIn(0f, 1f)
            alpha = (1f - k * 1.6f).coerceIn(0f, 1f)
            scaleX = 1f - 0.08f * k
            scaleY = scaleX
            // sudah terlipat: tidak bisa disentuh atau dibaca pembaca layar
            visibility = if (k >= 1f) View.INVISIBLE else View.VISIBLE
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        pivotX = measuredWidth / 2f
        pivotY = 0f
        setMeasuredDimension(measuredWidth, (measuredHeight * (1f - fold)).roundToInt().coerceAtLeast(0))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).let { it.layout(0, 0, it.measuredWidth, it.measuredHeight) }
    }
}

/**
 * Kotak proses ala Dynamic Island: [row] (kapsul kecil) selalu ada, [details] terbuka di bawahnya.
 * Ketuk untuk membuka / mengecilkan. [onOpen] melaporkan 0..1 (bisa lewat sedikit) supaya bagian atas layar ikut melipat.
 */
class IslandView(ctx: Context, private val row: View, private val details: View) : ViewGroup(ctx) {

    private val density = resources.displayMetrics.density
    private var open = 0f
    private var expand = 0f
    private var shown = false
    private var openAnim: ValueAnimator? = null
    private var expandAnim: ValueAnimator? = null

    // isi detail berubah tinggi (angka kecepatan muncul, daftar mod bertambah): tinggi kotak menyusul pelan
    private var lastDetails = -1
    private var lag = 0f
    private var lagAnim: ValueAnimator? = null

    var onOpen: (Float) -> Unit = {}
    var onToggle: (Boolean) -> Unit = {}
    var expanded = true
        private set

    private val rect = RectF()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    var border = Color.parseColor("#0F3D24")
        set(v) { field = v; invalidate() }

    init {
        setWillNotDraw(false)
        setBackgroundColor(Color.parseColor("#020403"))
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, o: Outline) {
                place()
                o.setRoundRect(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt(), radius())
            }
        }
        addView(row)
        addView(details)
        visibility = View.GONE
        setOnClickListener { toggle() }
    }

    private fun radius() = min(26f * density, rect.height() / 2f)

    /** Kapsul melebar dari tengah saat muncul. */
    private fun place() {
        val w = (110f * density + (width - 110f * density) * open).coerceIn(0f, width.toFloat())
        rect.set((width - w) / 2f, 0f, (width + w) / 2f, height.toFloat())
    }

    fun setExpanded(on: Boolean, animate: Boolean) {
        expanded = on
        contentDescription = if (on) "Hide details" else "Show details"
        expandAnim?.cancel()
        if (!animate) { expand = if (on) 1f else 0f; refresh(); return }
        val from = expand
        val to = if (on) 1f else 0f
        expandAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Spring.MS
            interpolator = Spring
            addUpdateListener { expand = from + (to - from) * (it.animatedValue as Float); refresh() }
            start()
        }
    }

    fun toggle() {
        if (!shown) return
        setExpanded(!expanded, true)
        onToggle(expanded)
    }

    fun show() {
        if (shown) return
        shown = true
        lastDetails = -1
        visibility = View.VISIBLE
        slide(1f)
    }

    fun hide() {
        if (!shown) return
        shown = false
        slide(0f)
    }

    private fun slide(to: Float) {
        openAnim?.cancel()
        val from = open
        openAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Spring.MS
            interpolator = Spring
            addUpdateListener {
                open = from + (to - from) * (it.animatedValue as Float)
                onOpen(open)
                refresh()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // tidak dijalankan untuk animasi yang sudah digantikan (cancel juga memanggil ini)
                    if (openAnim !== animation || shown || to != 0f) return
                    visibility = View.GONE
                }
            })
            start()
        }
    }

    private fun refresh() {
        row.alpha = ((open - 0.6f) * 3f).coerceIn(0f, 1f)
        details.alpha = (expand * 1.6f - 0.5f).coerceIn(0f, 1f) * row.alpha
        details.visibility = if (expand <= 0.01f) View.INVISIBLE else View.VISIBLE
        alpha = (open * 3f).coerceIn(0f, 1f)
        requestLayout()
        invalidateOutline()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val ws = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val hs = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        row.measure(ws, hs)
        details.measure(ws, hs)
        val d = details.measuredHeight
        if (lastDetails >= 0 && d != lastDetails && shown && expand > 0.5f) catchUp(lastDetails + lag - d)
        lastDetails = d
        val h = open * (row.measuredHeight + expand * (d + lag))
        setMeasuredDimension(w, h.roundToInt().coerceAtLeast(0))
    }

    private fun catchUp(from: Float) {
        lagAnim?.cancel()
        lag = from
        lagAnim = ValueAnimator.ofFloat(from, 0f).apply {
            duration = 260
            addUpdateListener { lag = it.animatedValue as Float; requestLayout() }
        }
        val a = lagAnim
        post { if (lagAnim === a) a?.start() }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        row.layout(0, 0, r - l, row.measuredHeight)
        details.layout(0, row.measuredHeight, r - l, row.measuredHeight + details.measuredHeight)
        invalidateOutline()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        place()
        val r = radius()
        // cahaya tipis ke dalam, lalu garis tepi
        for (i in 3 downTo 0) {
            stroke.strokeWidth = (1.3f + i * 2.4f) * density
            stroke.color = if (i == 0) border else (border and 0x00FFFFFF) or (0x16 shl 24)
            val s = stroke.strokeWidth / 2f
            canvas.drawRoundRect(rect.left + s, rect.top + s, rect.right - s, rect.bottom - s, r - s, r - s, stroke)
        }
    }
}

/** Cincin progres di kapsul: persen, berputar kalau belum ada persen, lalu ✓ hijau atau ✕ merah di akhir. */
class RingView(ctx: Context) : View(ctx) {

    enum class End { NONE, OK, FAILED }

    private val density = resources.displayMetrics.density
    private val green = Color.parseColor("#39FF88")
    private val red = Color.parseColor("#E0605A")
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()
    private val path = Path()
    private var pop = 0f
    private var drawn = 0f

    /** 0..1; null = berputar. */
    var fraction: Float? = null
        set(v) { field = v; invalidate() }

    /** Persen total di tengah cincin (pengganti panah); null = panah. */
    var label: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        color = Color.parseColor("#C9FFE0")
    }

    /** Ada yang gagal selama proses berjalan. */
    var alert = false
        set(v) { if (field != v) { field = v; invalidate() } }

    var end = End.NONE
        set(v) {
            if (field == v) return
            field = v
            if (v == End.NONE) { drawn = 0f; invalidate(); return }
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = Spring.MS
                interpolator = Spring
                addUpdateListener { pop = it.animatedValue as Float; invalidate() }
                start()
            }
        }

    override fun onDraw(canvas: Canvas) {
        val c = width / 2f
        val r = c - 2.5f * density
        val main = if (alert || end == End.FAILED) red else green
        line.strokeWidth = 3.2f * density
        oval.set(c - r, c - r, c + r, c + r)
        if (end != End.NONE) {
            fill.color = main
            canvas.drawCircle(c, c, c * (0.82f + 0.18f * pop), fill)
            line.color = Color.parseColor("#04120A")
            canvas.save()
            canvas.scale(pop, pop, c, c)
            val u = width / 36f
            path.reset()
            if (end == End.OK) {
                path.moveTo(11 * u, 18.5f * u); path.lineTo(16 * u, 23.5f * u); path.lineTo(25.5f * u, 13 * u)
            } else {
                path.moveTo(12.5f * u, 12.5f * u); path.lineTo(23.5f * u, 23.5f * u)
                path.moveTo(23.5f * u, 12.5f * u); path.lineTo(12.5f * u, 23.5f * u)
            }
            canvas.drawPath(path, line)
            canvas.restore()
            return
        }
        line.color = Color.parseColor("#0F3D24")
        canvas.drawCircle(c, c, r, line)
        line.color = main
        val f = fraction
        if (f == null) {
            canvas.drawArc(oval, (SystemClock.uptimeMillis() % 1100) / 1100f * 360f, 80f, false, line)
            drawn = 0f
            if (isShown) postInvalidateOnAnimation()
        } else {
            // menyusul angka baru dengan halus
            drawn += (f - drawn) * 0.18f
            if (kotlin.math.abs(f - drawn) > 0.003f) postInvalidateOnAnimation() else drawn = f
            canvas.drawArc(oval, -90f, 360f * drawn, false, line)
        }
        label?.let {
            text.textSize = width * 0.27f
            canvas.drawText(it, c, c - (text.ascent() + text.descent()) / 2f, text)
            return
        }
        // panah turun
        line.strokeWidth = 2f * density
        val u = width / 36f
        path.reset()
        path.moveTo(18 * u, 12 * u); path.lineTo(18 * u, 23 * u)
        path.moveTo(13.5f * u, 18.5f * u); path.lineTo(18 * u, 23 * u); path.lineTo(22.5f * u, 18.5f * u)
        canvas.drawPath(path, line)
    }
}
