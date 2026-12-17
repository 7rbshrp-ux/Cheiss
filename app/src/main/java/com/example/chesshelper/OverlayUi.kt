package com.example.chesshelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * الطبقة العائمة:
 *  - دائرة صغيرة قابلة للسحب؛ اضغط عليها لفتح/إغلاق اللوحة
 *  - لوحة أزرار بخط واضح
 *  - إطار ضبط الرقعة + تظليل أزرق للقطعة المقترحة والمربع المستهدف
 */
class OverlayUi(private val ctx: Context, private val actions: Actions) {

    interface Actions {
        fun calibrate()
        fun analyzeNow()
        fun colorToggled(black: Boolean)
        fun exit()
    }

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density

    private fun dp(v: Int): Int = (v * density).toInt()

    val screenW: Int
    val screenH: Int

    private val overlay: BoardOverlay
    private lateinit var overlayLp: WindowManager.LayoutParams
    private lateinit var root: LinearLayout
    private lateinit var rootLp: WindowManager.LayoutParams
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var setupBtn: TextView
    private lateinit var colorBtn: TextView
    private lateinit var pauseBtn: TextView

    /** 0 = تلقائي، 1 = ضبط يدوي جارٍ، 2 = إطار يدوي مثبّت */
    @Volatile var rectMode = 0
    val setup: Boolean get() = rectMode == 1
    val manual: Boolean get() = rectMode == 2
    @Volatile var paused = false
    @Volatile var myColor = 'w'   // لون القطع في أسفل الشاشة

    init {
        @Suppress("DEPRECATION")
        val m = DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
        screenW = m.widthPixels
        screenH = m.heightPixels
        overlay = BoardOverlay(ctx)
        val w = screenW * 0.92f
        val l = prefs.getFloat("l", (screenW - w) / 2f)
        val t = prefs.getFloat("t", screenH * 0.25f)
        val s = prefs.getFloat("s", w)
        overlay.rect.set(l, t, l + s, t + s)
        overlay.hasRect = false
    }

    /** الرقعة المكتشفة تلقائياً (null = لم توجد) */
    fun setAutoRect(l: Float, t: Float, size: Float) {
        if (rectMode != 0) return
        if (size <= 0f) {
            overlay.hasRect = false
        } else {
            overlay.rect.set(l, t, l + size, t + size)
            overlay.hasRect = true
        }
        overlay.postInvalidate()
    }

    fun hasBoard(): Boolean = overlay.hasRect || rectMode != 0

    fun setBottom(black: Boolean) {
        myColor = if (black) 'b' else 'w'
        overlay.flipped = black
        main.post { if (::colorBtn.isInitialized) colorBtn.text = if (black) "الأسفل: أسود" else "الأسفل: أبيض" }
        overlay.postInvalidate()
    }

    fun boardRect(): RectF = RectF(overlay.rect)

    fun show() {
        overlayLp = WindowManager.LayoutParams(
            screenW, screenH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        wm.addView(overlay, overlayLp)

        buildPanel()
        rootLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8)
            y = dp(60)
        }
        wm.addView(root, rootLp)
        applySetup()
    }

    fun remove() {
        try { wm.removeView(overlay) } catch (_: Exception) {}
        try { wm.removeView(root) } catch (_: Exception) {}
    }

    private fun pill(label: String, color: Int, onClick: (TextView) -> Unit): TextView {
        val tv = TextView(ctx)
        tv.text = label
        tv.setTextColor(Color.WHITE)
        tv.textSize = 14f
        tv.typeface = Typeface.DEFAULT_BOLD
        tv.gravity = Gravity.CENTER
        tv.setPadding(dp(10), dp(10), dp(10), dp(10))
        val bg = GradientDrawable()
        bg.cornerRadius = dp(10).toFloat()
        bg.setColor(color)
        tv.background = bg
        tv.setOnClickListener { onClick(tv) }
        return tv
    }

    private fun row(a: View, b: View): LinearLayout {
        val r = LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        for (v in listOf(a, b)) {
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(dp(3), dp(3), dp(3), dp(3))
            r.addView(v, lp)
        }
        return r
    }

    private fun buildPanel() {
        root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL

        // الدائرة العائمة
        val bubble = TextView(ctx)
        bubble.text = "♞"
        bubble.textSize = 26f
        bubble.setTextColor(Color.WHITE)
        bubble.gravity = Gravity.CENTER
        val bubbleBg = GradientDrawable()
        bubbleBg.shape = GradientDrawable.OVAL
        bubbleBg.setColor(0xE61E88E5.toInt())
        bubbleBg.setStroke(dp(2), Color.WHITE)
        bubble.background = bubbleBg
        root.addView(bubble, LinearLayout.LayoutParams(dp(52), dp(52)))

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        bubble.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = rootLp.x; startY = rootLp.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > dp(8) || abs(dy) > dp(8))) moved = true
                    if (moved) {
                        rootLp.x = (startX + dx).toInt()
                        rootLp.y = (startY + dy).toInt()
                        wm.updateViewLayout(root, rootLp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleBody()
                }
            }
            true
        }

        // جسم اللوحة
        body = LinearLayout(ctx)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(10), dp(10), dp(10), dp(10))
        val bodyBg = GradientDrawable()
        bodyBg.cornerRadius = dp(14).toFloat()
        bodyBg.setColor(0xF2202124.toInt())
        body.background = bodyBg

        status = TextView(ctx)
        status.text = "افتح لعبة شطرنج. سأجد الرقعة والقطع تلقائياً."
        status.setTextColor(Color.WHITE)
        status.textSize = 15f
        status.typeface = Typeface.DEFAULT_BOLD
        status.maxWidth = dp(250)
        status.setPadding(dp(4), dp(2), dp(4), dp(8))
        status.setLineSpacing(0f, 1.15f)
        body.addView(status)

        setupBtn = pill("ضبط يدوي", 0xFF1E88E5.toInt()) {
            rectMode = when (rectMode) {
                0 -> { overlay.hasRect = true; 1 }
                1 -> { savePrefs(); 2 }
                else -> { overlay.hasRect = false; 0 }
            }
            applySetup()
        }
        val calBtn = pill("تعلّم القطع", 0xFF43A047.toInt()) { actions.calibrate() }
        colorBtn = pill("الأسفل: أبيض", 0xFF455A64.toInt()) {
            val black = myColor == 'w'
            setBottom(black)
            actions.colorToggled(black)
        }
        val nowBtn = pill("حلّل الآن", 0xFF8E24AA.toInt()) { actions.analyzeNow() }
        pauseBtn = pill("إيقاف مؤقت", 0xFF455A64.toInt()) {
            paused = !paused
            it.text = if (paused) "استئناف" else "إيقاف مؤقت"
        }
        val exitBtn = pill("خروج", 0xFFD32F2F.toInt()) { actions.exit() }

        body.addView(row(nowBtn, pauseBtn))
        body.addView(row(colorBtn, setupBtn))
        body.addView(row(calBtn, exitBtn))

        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(6)
        root.addView(body, lp)
    }

    private fun toggleBody() {
        body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        wm.updateViewLayout(root, rootLp)
    }

    private fun savePrefs() {
        val r = overlay.rect
        prefs.edit().putFloat("l", r.left).putFloat("t", r.top).putFloat("s", r.width()).apply()
    }

    private fun applySetup() {
        overlay.setup = setup
        if (setup) overlayLp.flags = overlayLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else overlayLp.flags = overlayLp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(overlay, overlayLp)
        setupBtn.text = when (rectMode) { 1 -> "تثبيت الإطار"; 2 -> "عودة للتلقائي"; else -> "ضبط يدوي" }
        overlay.invalidate()
    }

    // ---- واجهات آمنة للاستدعاء من أي خيط ----
    fun setStatus(s: String) {
        main.post { status.text = s }
    }

    fun setMove(m: String?, piece: String = "") {
        overlay.piece = piece
        overlay.move = m
        overlay.postInvalidate()
    }

    private fun panelOverBoard(): Boolean {
        val r = overlay.rect
        val pr = RectF(
            rootLp.x.toFloat(), rootLp.y.toFloat(),
            (rootLp.x + root.width).toFloat(), (rootLp.y + root.height).toFloat()
        )
        return RectF.intersects(pr, r)
    }

    /** يخفي كل ما رسمناه فوق الرقعة قبل التقاط الصورة. يرجع true إذا لزم الانتظار */
    fun hideForCapture(): Boolean {
        var need = false
        if (setup || overlay.move != null) {
            overlay.captureHidden = true
            overlay.postInvalidate()
            need = true
        }
        if (panelOverBoard()) {
            main.post { root.visibility = View.INVISIBLE }
            need = true
        }
        return need
    }

    fun showAfterCapture() {
        overlay.captureHidden = false
        overlay.postInvalidate()
        main.post { root.visibility = View.VISIBLE }
    }
}

class BoardOverlay(ctx: Context) : View(ctx) {
    val rect = RectF()
    var setup = false
    var hasRect = false
    var flipped = false
    @Volatile var move: String? = null
    @Volatile var piece: String = ""
    @Volatile var captureHidden = false

    private val d = ctx.resources.displayMetrics.density
    private val GREEN = 0xFF00E676.toInt()
    private val CYAN = 0xFF00E5FF.toInt()

    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f * d; color = CYAN
    }
    private val grid = Paint().apply { strokeWidth = 1.5f; color = 0x6600E5FF }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF9800.toInt() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x6600E676 }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x6600E676
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = GREEN
    }
    private val link = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = CYAN; strokeWidth = 2f * d
    }
    private val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEE0B1A24.toInt() }
    private val boxEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = CYAN; strokeWidth = 2f * d
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = CYAN; textSize = 12f * d; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.12f
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 20f * d; typeface = Typeface.DEFAULT_BOLD
    }

    private var mode = 0 // 0 لا شيء، 1 سحب، 2 تغيير حجم
    private var lx = 0f
    private var ly = 0f

    private fun squareRect(f: Int, r: Int): RectF {
        val s = rect.width() / 8f
        val col = if (!flipped) f else 7 - f
        val row = if (!flipped) 7 - r else r
        return RectF(rect.left + col * s, rect.top + row * s, rect.left + (col + 1) * s, rect.top + (row + 1) * s)
    }

    private fun mark(c: Canvas, a: RectF, s: Float) {
        c.drawRect(a, fill)
        glow.strokeWidth = s * 0.14f
        c.drawRect(a.left - s * 0.04f, a.top - s * 0.04f, a.right + s * 0.04f, a.bottom + s * 0.04f, glow)
        edge.strokeWidth = s * 0.06f
        c.drawRect(a, edge)
    }

    override fun onDraw(c: Canvas) {
        if (captureHidden || !hasRect) return
        if (setup) {
            frame.color = CYAN
            c.drawRect(rect, frame)
            val s = rect.width() / 8f
            for (i in 1..7) {
                c.drawLine(rect.left + i * s, rect.top, rect.left + i * s, rect.bottom, grid)
                c.drawLine(rect.left, rect.top + i * s, rect.right, rect.top + i * s, grid)
            }
            c.drawCircle(rect.right, rect.bottom, 28f, handle)
            return
        }
        // إطار سماوي خارج حدود الرقعة (لا يدخل في صورة القراءة)
        val h = frame.strokeWidth / 2f
        c.drawRect(rect.left - h, rect.top - h, rect.right + h, rect.bottom + h, frame)

        val m = move
        if (m == null || m.length < 4) return
        val a = squareRect(m[0] - 'a', m[1] - '1')
        val b = squareRect(m[2] - 'a', m[3] - '1')
        val s = rect.width() / 8f
        mark(c, a, s)
        mark(c, b, s)

        // صندوق «NEXT MOVE» فوق الرقعة (أو تحتها) متصل بخط بالقطعة
        val text = (if (piece.isEmpty()) "" else piece + "  ") + m.substring(0, 2) + " \u2192 " + m.substring(2, 4)
        val w = max(big.measureText(text), small.measureText("NEXT MOVE")) + 28f * d
        val hgt = 58f * d
        var bx = rect.centerX() - w / 2f
        bx = bx.coerceIn(8f * d, width - w - 8f * d)
        val above = rect.top > hgt + 40f * d
        val by = if (above) rect.top - hgt - 22f * d else rect.bottom + 22f * d
        val box = RectF(bx, by, bx + w, by + hgt)
        val sx = a.centerX()
        val sy = a.centerY()
        val ex = sx.coerceIn(box.left + 12f * d, box.right - 12f * d)
        val ey = if (above) box.bottom else box.top
        c.drawLine(ex, ey, sx, sy, link)
        c.drawCircle(sx, sy, 5f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CYAN })
        c.drawRoundRect(box, 10f * d, 10f * d, boxFill)
        c.drawRoundRect(box, 10f * d, 10f * d, boxEdge)
        c.drawText("NEXT MOVE", box.left + 14f * d, box.top + 20f * d, small)
        c.drawText(text, box.left + 14f * d, box.top + 46f * d, big)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!setup) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = when {
                    hypot(e.x - rect.right, e.y - rect.bottom) < 70f -> 2
                    rect.contains(e.x, e.y) -> 1
                    else -> 0
                }
                lx = e.x; ly = e.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 1) rect.offset(e.x - lx, e.y - ly)
                else if (mode == 2) {
                    val s = max(max(e.x - rect.left, e.y - rect.top), 200f)
                    rect.right = rect.left + s
                    rect.bottom = rect.top + s
                }
                lx = e.x; ly = e.y
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
        }
        return true
    }
}
