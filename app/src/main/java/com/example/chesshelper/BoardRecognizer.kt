package com.example.chesshelper

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * يتعرف على القطع بدون نموذج ذكاء اصطناعي جاهز:
 * عند «المعايرة» (والرقعة في وضع البداية) يتعلم شكل كل قطعة من ثيم اللعبة نفسها،
 * ثم يقارن كل مربع بالأشكال المتعلَّمة. يعمل مع أي تطبيق/ثيم.
 */
class BoardRecognizer {
    private val n = 24            // حجم المربع بعد التصغير
    private val inner = 20        // المنطقة الداخلية المستعملة (بدون الحواف)
    private val types = "PNBRQK"
    private val emptyThreshold = 0.12f

    // [درجة المربع 0=داكن 1=فاتح][نوع القطعة]
    private var templates = Array(2) { Array(6) { FloatArray(inner * inner) } }

    @Volatile
    var calibrated = false
        private set

    private class Cell(val mask: BooleanArray, val frac: Float, val lum: Float)

    private fun cells(crop: Bitmap): Array<Cell> {
        val size = n * 8
        val scaled = Bitmap.createScaledBitmap(crop, size, size, true)
        val px = IntArray(size * size)
        scaled.getPixels(px, 0, size, 0, 0, size, size)
        return Array(64) { idx -> cell(px, size, (idx % 8) * n, (idx / 8) * n) }
    }

    private fun cell(px: IntArray, stride: Int, ox: Int, oy: Int): Cell {
        // لون الخلفية = وسيط عيّنات الزوايا الأربع (لا يتأثر بتظليل آخر نقلة)
        val rs = IntArray(16); val gs = IntArray(16); val bs = IntArray(16)
        var k = 0
        for (cy in intArrayOf(1, n - 3)) for (cx in intArrayOf(1, n - 3))
            for (dy in 0..1) for (dx in 0..1) {
                val p = px[(oy + cy + dy) * stride + ox + cx + dx]
                rs[k] = (p shr 16) and 255; gs[k] = (p shr 8) and 255; bs[k] = p and 255; k++
            }
        rs.sort(); gs.sort(); bs.sort()
        val br = rs[8]; val bg = gs[8]; val bb = bs[8]

        val mask = BooleanArray(inner * inner)
        var count = 0
        var lumSum = 0f; var lumN = 0
        var allSum = 0f; var allN = 0
        for (y in 2 until 2 + inner) for (x in 2 until 2 + inner) {
            val p = px[(oy + y) * stride + ox + x]
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            val d = abs(r - br) + abs(g - bg) + abs(b - bb)
            if (d > 50) {
                mask[(y - 2) * inner + (x - 2)] = true
                count++
                val l = (r * 299 + g * 587 + b * 114) / 1000f
                allSum += l; allN++
                if (x in 7..16 && y in 7..16) { lumSum += l; lumN++ }
            }
        }
        val lum = when {
            lumN > 0 -> lumSum / lumN
            allN > 0 -> allSum / allN
            else -> 0f
        }
        return Cell(mask, count / (inner * inner).toFloat(), lum)
    }

    private fun square(row: Int, col: Int, flipped: Boolean): Pair<Int, Int> =
        if (!flipped) Pair(col, 7 - row) else Pair(7 - col, row)

    private fun shade(file: Int, rank: Int) = if ((file + rank) % 2 == 1) 1 else 0

    /** المعايرة من وضع البداية. يرجع true عند النجاح */
    fun calibrate(crop: Bitmap, flipped: Boolean): Boolean {
        val c = cells(crop)
        val sums = Array(2) { Array(6) { FloatArray(inner * inner) } }
        val cnt = Array(2) { IntArray(6) }
        for (idx in 0 until 64) {
            val (file, rank) = square(idx / 8, idx % 8, flipped)
            val ch = Fen.startPiece(file, rank)
            // تحقق: الصفوف الوسطى فارغة والباقية مشغولة
            if (ch == null && c[idx].frac >= emptyThreshold) return false
            if (ch != null && c[idx].frac < emptyThreshold) return false
            if (ch == null) continue
            val t = types.indexOf(ch.uppercaseChar())
            val s = shade(file, rank)
            val acc = sums[s][t]
            for (i in 0 until inner * inner) if (c[idx].mask[i]) acc[i] = acc[i] + 1f
            cnt[s][t]++
        }
        for (s in 0..1) for (t in 0..5) {
            if (cnt[s][t] == 0) return false
            val arr = sums[s][t]
            val d = cnt[s][t].toFloat()
            for (i in 0 until inner * inner) arr[i] = arr[i] / d
        }
        templates = sums
        calibrated = true
        return true
    }

    /** يقرأ الرقعة. يرجع نص 64 حرفاً أو null إذا لم تتم المعايرة */
    fun read(crop: Bitmap, flipped: Boolean): String? {
        if (!calibrated) return null
        val c = cells(crop)
        val out = CharArray(64) { '.' }
        for (idx in 0 until 64) {
            val cell = c[idx]
            if (cell.frac < emptyThreshold) continue
            val (file, rank) = square(idx / 8, idx % 8, flipped)
            val s = shade(file, rank)
            var best = 0
            var bestScore = -1f
            for (t in 0..5) {
                val sc = similarity(cell.mask, templates[s][t])
                if (sc > bestScore) { bestScore = sc; best = t }
            }
            val ch = types[best]
            out[rank * 8 + file] = if (cell.lum > 128f) ch else ch.lowercaseChar()
        }
        return String(out)
    }

    private fun similarity(m: BooleanArray, t: FloatArray): Float {
        var inter = 0f; var uni = 0f
        for (i in m.indices) {
            val a = if (m[i]) 1f else 0f
            inter += min(a, t[i]); uni += max(a, t[i])
        }
        return inter / max(uni, 1f)
    }
}
