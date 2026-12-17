package com.example.chesshelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

class CaptureService : Service() {

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private lateinit var ui: OverlayUi
    private lateinit var engine: Engine
    private lateinit var rec: BoardRecognizer
    private lateinit var book: OpeningBook
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val grabLock = Mutex()

    private var lastFull: Bitmap? = null
    private var engineOk = false

    // الرقعة المكتشفة (x, y, size) بإحداثيات الشاشة
    private var rect: IntArray? = null
    private var badCount = 0

    // حالة اللعبة
    private var bottomBlack = false     // لون القطع في أسفل الشاشة = لاعبي
    @Volatile private var orientLocked = false
    private var side = 'w'              // الطرف الذي عليه الدور
    private var lastBoard: String? = null
    private var candidate: String? = null
    private var startLearned = false
    @Volatile private var force = false
    @Volatile private var learnReq = false
    private var oddCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || projection != null) return START_NOT_STICKY
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")
        val code = intent.getIntExtra("code", 0)
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(code, data)
        projection!!.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, Handler(Looper.getMainLooper()))

        rec = BoardRecognizer(this)
        book = OpeningBook(this)
        ui = OverlayUi(this, object : OverlayUi.Actions {
            override fun calibrate() { learnReq = true }
            override fun analyzeNow() { force = true }
            override fun colorToggled(black: Boolean) {
                bottomBlack = black
                orientLocked = true
                resetGame()
            }
            override fun exit() { stopSelf() }
        })
        ui.show()
        ui.setBottom(rec.bottomBlackAtCalibration)
        bottomBlack = rec.bottomBlackAtCalibration

        val w = ui.screenW
        val h = ui.screenH
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        display = projection!!.createVirtualDisplay(
            "chess-capture", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, null
        )

        engine = Engine(this)
        scope.launch {
            engineOk = engine.start()
            if (!engineOk) ui.setStatus("⚠ ملف Stockfish غير موجود (libstockfish.so)")
            mainLoop()
        }
        return START_NOT_STICKY
    }

    /** هل التغيّر بين قراءتين منطقي؟ (نقلة أو نقلتان على الأكثر) */
    private fun plausible(prev: String, cur: String): Boolean {
        var changed = 0
        var pp = 0
        var cp = 0
        for (i in 0 until 64) {
            if (prev[i] != cur[i]) changed++
            if (prev[i] != '.') pp++
            if (cur[i] != '.') cp++
        }
        return cp <= pp && pp - cp <= 2 && changed <= 8
    }

    private fun resetGame() {
        lastBoard = null; candidate = null; side = 'w'
        ui.setMove(null)
    }

    private fun pieceAr(ch: Char): String = when (ch.uppercaseChar()) {
        'P' -> "البيدق"; 'N' -> "الحصان"; 'B' -> "الفيل"
        'R' -> "القلعة"; 'Q' -> "الوزير"; 'K' -> "الملك"; else -> ""
    }

    private fun pieceEn(ch: Char): String = when (ch.uppercaseChar()) {
        'P' -> "PAWN"; 'N' -> "KNIGHT"; 'B' -> "BISHOP"
        'R' -> "ROOK"; 'Q' -> "QUEEN"; 'K' -> "KING"; else -> ""
    }

    private suspend fun mainLoop() {
        while (scope.isActive) {
            delay(800)
            if (ui.paused || ui.setup) continue
            val full = grabFull() ?: continue
            val r = resolveRect(full)
            if (r == null) {
                ui.setStatus("لا أرى رقعة شطرنج على الشاشة. افتح اللعبة وأبقِ الرقعة ظاهرة كاملة.")
                continue
            }
            val crop = Bitmap.createBitmap(full, r[0], r[1], r[2], r[2])
            val fr = rec.frame(crop)

            // تعلّم القطع: عند رؤية وضع البداية تلقائياً، أو عند طلب المستخدم
            val isStart = rec.isStart(fr)
            if (!isStart) startLearned = false
            if (learnReq || (isStart && !startLearned)) {
                val err = rec.calibrate(fr)
                if (err == null) {
                    startLearned = true
                    bottomBlack = rec.bottomBlackAtCalibration
                    orientLocked = false
                    ui.setBottom(bottomBlack)
                    resetGame()
                    ui.setStatus("✔ تعلّمت القطع. لاعبي: " + (if (bottomBlack) "الأسود" else "الأبيض") + " (أسفل الشاشة)")
                } else if (learnReq) {
                    ui.setStatus("✘ $err")
                }
                learnReq = false
            }
            if (!rec.calibrated) {
                ui.setStatus("ابدأ لعبة جديدة (وضع البداية) ليتعلّم التطبيق شكل القطع، أو اضغط «تعلّم القطع» والرقعة في وضع البداية.")
                continue
            }

            val img = rec.scan(fr) ?: continue

            // لون الأسفل تلقائياً (يتغير مع كل لعبة جديدة)
            if (!orientLocked && (lastBoard == null || isStart)) {
                val m = rec.bottomMargin(img)
                if (abs(m) >= 4 && (m < 0) != bottomBlack) {
                    bottomBlack = m < 0
                    ui.setBottom(bottomBlack)
                    resetGame()
                }
            }
            val my = if (bottomBlack) 'b' else 'w'
            val p = rec.toBoard(img, bottomBlack)
            val forced = force

            if (!forced) {
                // لا نحلّل إلا بعد ثبات القراءة مرتين (لتجنّب حركة القطع أثناء السحب)
                if (p != candidate) { candidate = p; continue }
                if (p == lastBoard) continue
            }

            val prev = lastBoard
            var resync = false
            if (prev != null && !forced && p != Fen.START && !plausible(prev, p)) {
                // الاتصال انقطع/ظهرت نافذة/اهتزت الرقعة: نحتفظ بالحالة السابقة وننتظر
                ui.setMove(null)
                if (++oddCount < 4) {
                    ui.setStatus("الرقعة غير واضحة (انقطاع اتصال أو نافذة)… أنتظر")
                    continue
                }
                resync = true
            }
            oddCount = 0
            if (resync) {
                lastBoard = p
                ui.setStatus("أعدت مزامنة الرقعة. سأقترح بعد نقلة الخصم (أو اضغط «حلّل الآن»).")
                continue
            }
            side = when {
                forced -> my
                p == Fen.START -> 'w'
                prev == null -> my
                else -> {
                    val mover = Fen.moverColor(prev, p)
                    // لم نعرف من تحرّك (أو تحرّك الطرفان بين لقطتين): نفترض أن الدور عليّ
                    if (mover != null) (if (mover == 'w') 'b' else 'w') else my
                }
            }
            force = false
            lastBoard = p

            if (side != my) {
                ui.setMove(null)
                ui.setStatus("دور الخصم…")
                continue
            }

            // 1) كتاب الافتتاحيات
            val entry = book.lookup(p, side)
            if (entry != null && entry.moves.isNotEmpty()) {
                val mv = entry.moves.maxByOrNull { it.second }!!.first
                val pc = p[(mv[1] - '1') * 8 + (mv[0] - 'a')]
                ui.setMove(mv, pieceEn(pc))
                val alts = entry.moves.filter { it.first != mv }.sortedByDescending { it.second }
                    .take(2).joinToString("  ") { it.first.substring(0, 2) + "-" + it.first.substring(2, 4) }
                ui.setStatus("📖 " + entry.name + "\n" + pieceAr(pc) + ": " + mv.substring(0, 2) + " ← " + mv.substring(2, 4) +
                    (if (alts.isNotEmpty()) "\nبدائل: $alts" else ""))
                continue
            }

            // 2) Stockfish
            if (!engineOk) { ui.setStatus("⚠ Stockfish غير متاح"); continue }
            val fen = Fen.toFen(p, side)
            if (fen == null) {
                ui.setStatus("لم أتعرف على الرقعة جيداً، سأحاول مرة أخرى…")
                lastBoard = null
                continue
            }
            ui.setStatus("أفكّر…")
            val res = engine.best(fen, 1000)
            if (res == null) {
                ui.setMove(null)
                ui.setStatus("لا توجد نقلة: انتهت المباراة (مات أو تعادل)")
                continue
            }
            val mv = res.move
            val pc = p[(mv[1] - '1') * 8 + (mv[0] - 'a')]
            ui.setMove(mv, pieceEn(pc))
            ui.setStatus("أفضل نقلة: " + pieceAr(pc) + " " + mv.substring(0, 2) + " ← " + mv.substring(2, 4) +
                (if (mv.length > 4) " (ترقية ${mv[4]})" else "") +
                (if (res.evalText.isNotEmpty()) "\nالتقييم: ${res.evalText}" else ""))
        }
    }

    /** يرجع مستطيل الرقعة [x, y, size] (يدوي أو مكتشف تلقائياً) أو null */
    private fun resolveRect(full: Bitmap): IntArray? {
        if (ui.manual || ui.setup) {
            val r = ui.boardRect()
            val x = r.left.toInt().coerceIn(0, full.width - 2)
            val y = r.top.toInt().coerceIn(0, full.height - 2)
            val s = r.width().toInt().coerceAtMost(minOf(full.width - x, full.height - y)).coerceAtLeast(16)
            return intArrayOf(x, y, s)
        }
        val cur = rect
        if (cur != null) {
            val px = IntArray(cur[2] * cur[2])
            full.getPixels(px, 0, cur[2], cur[0], cur[1], cur[2], cur[2])
            if (BoardDetector.isBoard(px, cur[2])) { badCount = 0; return cur }
            if (++badCount < 3) return cur
            rect = null
            ui.setAutoRect(0f, 0f, 0f)
        }
        val w = full.width
        val h = full.height
        val all = IntArray(w * h)
        full.getPixels(all, 0, w, 0, 0, w, h)
        val d = BoardDetector.detect(all, w, h)
        if (d == null) { ui.setAutoRect(0f, 0f, 0f); return null }
        val x = d[0].coerceIn(0, w - 16)
        val y = d[1].coerceIn(0, h - 16)
        val s = d[2].coerceAtMost(minOf(w - x, h - y))
        rect = intArrayOf(x, y, s)
        badCount = 0
        ui.setAutoRect(x.toFloat(), y.toFloat(), s.toFloat())
        return rect
    }

    /** يلتقط الشاشة كاملة. يخفي ما رسمناه فوق الرقعة لحظياً حتى لا يفسد القراءة */
    private suspend fun grabFull(): Bitmap? = grabLock.withLock {
        val hidden = ui.hideForCapture()
        if (hidden) delay(220)
        val img = reader?.acquireLatestImage()
        if (img != null) lastFull = toBitmap(img)
        if (hidden) ui.showAfterCapture()
        lastFull
    }

    private fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val rowPadding = plane.rowStride - plane.pixelStride * img.width
        val bmp = Bitmap.createBitmap(
            img.width + rowPadding / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888
        )
        bmp.copyPixelsFromBuffer(plane.buffer)
        val w = img.width
        val h = img.height
        img.close()
        return if (bmp.width == w) bmp else Bitmap.createBitmap(bmp, 0, 0, w, h)
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("chess", "Chess helper", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(this, "chess")
            .setContentTitle("مساعد الشطرنج يعمل")
            .setContentText("يلتقط الشاشة لتحليل الرقعة")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        try { if (::ui.isInitialized) ui.remove() } catch (_: Exception) {}
        try { if (::engine.isInitialized) engine.stop() } catch (_: Exception) {}
        display?.release()
        reader?.close()
        projection?.stop()
        super.onDestroy()
    }
}
