package com.example.chesshelper

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * يتعرف على القطع بدون نموذج جاهز:
 * عند رؤية وضع البداية يتعلم شكل كل قطعة من ثيم اللعبة نفسها (ويحدد تلقائياً لون القطع في الأسفل)،
 * ثم يقارن كل مربع بالأشكال المتعلَّمة. يعمل مع أي تطبيق/ثيم.
 *
 * التمثيل الداخلي "بترتيب الصورة": الفهرس = صف*8 + عمود (من أعلى يسار الصورة).
 */
class BoardRecognizer(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("tpl", Context.MODE_PRIVATE)

    private val n = 32            // حجم المربع بعد التصغير (بكسل)
    private val off = 2
    private val inner = 28        // المنطقة الداخلية (بدون الحواف)
    private val diffT = 20        // عتبة اختلاف اللون عن خلفية المربع
    private val types = "PNBRQK"
    private val tplSize = inner * inner

    private var emptyThr = 0.10f

    // [درجة المربع 0=داكن 1=فاتح][نوع القطعة]
    private var templates = Array(2) { Array(6) { FloatArray(tplSize) } }

    @Volatile
    var calibrated = false
        private set

    /** لون القطع في الأسفل عند آخر معايرة */
    @Volatile
    var bottomBlackAtCalibration = false
        private set

    class Cell(val mask: BooleanArray, val frac: Float, val lum: Float)
    class Frame(val cells: Array<Cell>)

    init { load() }

    // ---------- المعالجة ----------

    /** تصغير بمتوسط الصناديق إلى 8*n ثم استخراج قناع القطعة لكل مربع */
    fun frame(crop: Bitmap): Frame {
        val s = crop.width
        val src = IntArray(s * s)
        crop.getPixels(src, 0, s, 0, 0, s, s)
        val size = n * 8
        val px = IntArray(size * size)
        val bounds = IntArray(size + 1) { it * s / size }
        for (y in 0 until size) {
            val y0 = bounds[y]
            val y1 = max(bounds[y + 1], y0 + 1)
            for (x in 0 until size) {
                val x0 = bounds[x]
                val x1 = max(bounds[x + 1], x0 + 1)
                var r = 0
                var g = 0
                var b = 0
                for (yy in y0 until y1) {
                    val row = yy * s
                    for (xx in x0 until x1) {
                        val p = src[row + xx]
                        r += (p shr 16) and 255
                        g += (p shr 8) and 255
                        b += p and 255
                    }
                }
                val cnt = (y1 - y0) * (x1 - x0)
                px[y * size + x] = ((r / cnt) shl 16) or ((g / cnt) shl 8) or (b / cnt)
            }
        }
        return Frame(Array(64) { idx -> cell(px, size, (idx % 8) * n, (idx / 8) * n) })
    }

    private fun cell(px: IntArray, stride: Int, ox: Int, oy: Int): Cell {
        val rs = IntArray(16)
        val gs = IntArray(16)
        val bs = IntArray(16)
        var k = 0
        for (cy in intArrayOf(1, n - 3)) for (cx in intArrayOf(1, n - 3))
            for (dy in 0..1) for (dx in 0..1) {
                val p = px[(oy + cy + dy) * stride + ox + cx + dx]
                rs[k] = (p shr 16) and 255; gs[k] = (p shr 8) and 255; bs[k] = p and 255; k++
            }
        rs.sort(); gs.sort(); bs.sort()
        val br = rs[8]
        val bg = gs[8]
        val bb = bs[8]

        val mask = BooleanArray(tplSize)
        var count = 0
        var lumSum = 0f
        var lumN = 0
        var allSum = 0f
        var allN = 0
        for (y in off until off + inner) for (x in off until off + inner) {
            val p = px[(oy + y) * stride + ox + x]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            val d = abs(r - br) + abs(g - bg) + abs(b - bb)
            if (d > diffT) {
                mask[(y - off) * inner + (x - off)] = true
                count++
                val l = (r * 299 + g * 587 + b * 114) / 1000f
                allSum += l; allN++
                if (x in 10..21 && y in 10..21) { lumSum += l; lumN++ }
            }
        }
        val lum = when {
            lumN > 0 -> lumSum / lumN
            allN > 0 -> allSum / allN
            else -> 0f
        }
        return Cell(mask, count / tplSize.toFloat(), lum)
    }

    // (صف، عمود في الصورة) -> (ملف، رتبة)
    private fun square(row: Int, col: Int, flipped: Boolean): Pair<Int, Int> =
        if (!flipped) Pair(col, 7 - row) else Pair(7 - col, row)

    private fun shadeImg(row: Int, col: Int) = (row + col + 1) % 2

    // ---------- وضع البداية والمعايرة ----------

    private fun startPattern(f: Frame, thr: Float): Boolean {
        for (idx in 0 until 64) {
            val row = idx / 8
            val occ = f.cells[idx].frac >= thr
            val shouldOcc = row <= 1 || row >= 6
            if (occ != shouldOcc) return false
        }
        return true
    }

    private fun avgLum(f: Frame, rows: IntRange): Float {
        var s = 0f
        for (r in rows) for (c in 0..7) s += f.cells[r * 8 + c].lum
        return s / (rows.count() * 8)
    }

    /** هل الرقعة في وضع البداية (صفوف 1-2 و7-8 ممتلئة والوسط فارغ، وألوان الجانبين مختلفة)؟ */
    fun isStart(f: Frame): Boolean {
        if (!startPattern(f, 0.10f) && !(calibrated && startPattern(f, emptyThr))) return false
        return abs(avgLum(f, 0..1) - avgLum(f, 6..7)) > 50f
    }

    /**
     * يتعلم القطع من وضع البداية ويحدد لون الأسفل تلقائياً.
     * يرجع null عند النجاح، أو رسالة خطأ فيها الأرقام.
     */
    fun calibrate(f: Frame): String? {
        var minOcc = 1f
        var maxEmp = 0f
        for (idx in 0 until 64) {
            val row = idx / 8
            val fr = f.cells[idx].frac
            if (row <= 1 || row >= 6) minOcc = min(minOcc, fr) else maxEmp = max(maxEmp, fr)
        }
        if (minOcc <= maxEmp + 0.02f) {
            return "الرقعة ليست في وضع البداية (أقل ممتلئ %.2f، أعلى فارغ %.2f)".format(minOcc, maxEmp)
        }
        val thr = ((minOcc + maxEmp) / 2f).coerceIn(0.04f, 0.2f)
        val topL = avgLum(f, 0..1)
        val botL = avgLum(f, 6..7)
        if (abs(topL - botL) < 50f) return "لم أميّز لون القطع (فرق السطوع %.0f)".format(abs(topL - botL))
        val bottomBlack = botL < topL
        val sums = Array(2) { Array(6) { FloatArray(tplSize) } }
        val cnt = Array(2) { IntArray(6) }
        for (idx in 0 until 64) {
            val row = idx / 8
            val col = idx % 8
            val (file, rank) = square(row, col, bottomBlack)
            val ch = Fen.startPiece(file, rank) ?: continue
            val t = types.indexOf(ch.uppercaseChar())
            val s = shadeImg(row, col)
            val acc = sums[s][t]
            val m = f.cells[idx].mask
            for (i in 0 until tplSize) if (m[i]) acc[i] = acc[i] + 1f
            cnt[s][t]++
        }
        for (s in 0..1) for (t in 0..5) {
            if (cnt[s][t] == 0) return "تعذّر تعلّم بعض القطع"
            val arr = sums[s][t]
            val d = cnt[s][t].toFloat()
            for (i in 0 until tplSize) arr[i] = arr[i] / d
        }
        templates = sums
        emptyThr = thr
        bottomBlackAtCalibration = bottomBlack
        calibrated = true
        save()
        return null
    }

    // ---------- القراءة ----------

    private fun similarity(m: BooleanArray, t: FloatArray): Float {
        var inter = 0f
        var uni = 0f
        for (i in m.indices) {
            val a = if (m[i]) 1f else 0f
            inter += min(a, t[i]); uni += max(a, t[i])
        }
        return inter / max(uni, 1f)
    }

    /**
     * يقرأ الرقعة بترتيب الصورة (64 حرفاً، صف*8+عمود). أحرف كبيرة=أبيض.
     * يفرض: ملك واحد لكل لون، ولا بيادق في الصف الأول/الأخير.
     */
    fun scan(f: Frame): CharArray? {
        if (!calibrated) return null
        val score = Array(64) { FloatArray(6) }
        val occ = BooleanArray(64)
        val white = BooleanArray(64)
        val type = IntArray(64) { -1 }
        for (idx in 0 until 64) {
            val c = f.cells[idx]
            if (c.frac < emptyThr) continue
            occ[idx] = true
            white[idx] = c.lum > 128f
            val s = shadeImg(idx / 8, idx % 8)
            var best = 0
            for (t in 0..5) {
                score[idx][t] = similarity(c.mask, templates[s][t])
                if (score[idx][t] > score[idx][best]) best = t
            }
            type[idx] = best
        }
        // لا بيادق في الصف الأول/الأخير
        for (idx in 0 until 64) {
            val row = idx / 8
            if (occ[idx] && type[idx] == 0 && (row == 0 || row == 7)) {
                var b = 1
                for (t in 1..5) if (score[idx][t] > score[idx][b]) b = t
                type[idx] = b
            }
        }
        // ملك واحد لكل لون
        for (w in booleanArrayOf(true, false)) {
            val kings = (0 until 64).filter { occ[it] && white[it] == w && type[it] == 5 }
            if (kings.size > 1) {
                val keep = kings.maxByOrNull { score[it][5] }!!
                for (k in kings) if (k != keep) {
                    var b = 0
                    for (t in 0..4) if (score[k][t] > score[k][b]) b = t
                    val row = k / 8
                    if (b == 0 && (row == 0 || row == 7)) b = 1
                    type[k] = b
                }
            } else if (kings.isEmpty()) {
                val cands = (0 until 64).filter { occ[it] && white[it] == w }
                if (cands.isNotEmpty()) type[cands.maxByOrNull { score[it][5] - score[it][type[it]] }!!] = 5
            }
        }
        return CharArray(64) { i ->
            if (!occ[i]) '.' else types[type[i]].let { if (white[i]) it else it.lowercaseChar() }
        }
    }

    /** موجب = القطع البيضاء في الأسفل، سالب = السوداء في الأسفل (القيمة المطلقة = الثقة) */
    fun bottomMargin(img: CharArray): Int {
        var m = 0
        for (i in 0 until 64) {
            val ch = img[i]
            if (ch == '.') continue
            val bottom = i / 8 >= 4
            val w = ch.isUpperCase()
            m += if (w == bottom) 1 else -1
        }
        return m
    }

    /** من ترتيب الصورة إلى ترتيب الشطرنج (a1=0 ... h8=63) */
    fun toBoard(img: CharArray, bottomBlack: Boolean): String {
        val out = CharArray(64) { '.' }
        for (idx in 0 until 64) {
            val (file, rank) = square(idx / 8, idx % 8, bottomBlack)
            out[rank * 8 + file] = img[idx]
        }
        return String(out)
    }

    // ---------- الحفظ ----------

    private fun save() {
        try {
            val bytes = ByteArray(2 * 6 * tplSize)
            var k = 0
            for (s in 0..1) for (t in 0..5) for (v in templates[s][t]) bytes[k++] = (v * 255f).toInt().coerceIn(0, 255).toByte()
            prefs.edit()
                .putString("t", Base64.encodeToString(bytes, Base64.NO_WRAP))
                .putFloat("thr", emptyThr)
                .putBoolean("bb", bottomBlackAtCalibration)
                .apply()
        } catch (_: Exception) {}
    }

    private fun load() {
        try {
            val s = prefs.getString("t", null) ?: return
            val bytes = Base64.decode(s, Base64.NO_WRAP)
            if (bytes.size != 2 * 6 * tplSize) return
            var k = 0
            val t = Array(2) { Array(6) { FloatArray(tplSize) } }
            for (a in 0..1) for (b in 0..5) for (i in 0 until tplSize) t[a][b][i] = (bytes[k++].toInt() and 255) / 255f
            templates = t
            emptyThr = prefs.getFloat("thr", 0.10f)
            bottomBlackAtCalibration = prefs.getBoolean("bb", false)
            calibrated = true
        } catch (_: Exception) {}
    }
}
