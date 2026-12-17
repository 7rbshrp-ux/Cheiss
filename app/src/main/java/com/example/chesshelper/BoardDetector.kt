package com.example.chesshelper

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * يكتشف الرقعة تلقائياً من لقطة الشاشة:
 * 1) يبحث في كل صف عن 8 مقاطع متساوية الطول ومتبادلة اللون (مربعات الرقعة)
 * 2) يختار أقوى مرشح ثم يضبط موضعه وحجمه بدقة بمقياس "تباين الشطرنج" (مربعات فاتحة/داكنة بالتناوب)
 */
object BoardDetector {
    private const val SCALE = 3

    class Small(val px: IntArray, val w: Int, val h: Int)

    private class Run(val start: Int, var len: Int, val r: Float, val g: Float, val b: Float)

    fun shrink(px: IntArray, w: Int, h: Int): Small {
        val dw = w / SCALE
        val dh = h / SCALE
        val out = IntArray(dw * dh)
        val n = SCALE * SCALE
        for (y in 0 until dh) {
            for (x in 0 until dw) {
                var r = 0
                var g = 0
                var b = 0
                for (yy in 0 until SCALE) {
                    val row = (y * SCALE + yy) * w + x * SCALE
                    for (xx in 0 until SCALE) {
                        val p = px[row + xx]
                        r += (p shr 16) and 255
                        g += (p shr 8) and 255
                        b += p and 255
                    }
                }
                out[y * dw + x] = ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
            }
        }
        return Small(out, dw, dh)
    }

    private fun runsOfRow(s: Small, y: Int): ArrayList<Run> {
        val runs = ArrayList<Run>()
        var start = 0
        var n = 0
        var sr = 0
        var sg = 0
        var sb = 0
        for (x in 0 until s.w) {
            val p = s.px[y * s.w + x]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            if (n == 0) {
                start = x; n = 1; sr = r; sg = g; sb = b
                continue
            }
            val d = abs(r * n - sr) + abs(g * n - sg) + abs(b * n - sb)
            if (d <= 14 * n) {
                n++; sr += r; sg += g; sb += b
            } else {
                runs.add(Run(start, n, sr / n.toFloat(), sg / n.toFloat(), sb / n.toFloat()))
                start = x; n = 1; sr = r; sg = g; sb = b
            }
        }
        if (n > 0) runs.add(Run(start, n, sr / n.toFloat(), sg / n.toFloat(), sb / n.toFloat()))
        // المقاطع القصيرة (حواف) تُدمج في السابق
        val out = ArrayList<Run>()
        for (r in runs) {
            if (r.len < 3 && out.isNotEmpty()) out[out.size - 1].len += r.len else out.add(r)
        }
        return out
    }

    private fun colorDiff(a: Run, b: Run): Float = abs(a.r - b.r) + abs(a.g - b.g) + abs(a.b - b.b)

    /** يرجع [x0, L, count] إذا وجد 8 مقاطع متساوية متبادلة */
    private fun findSeq(runs: List<Run>, wmin: Int): IntArray? {
        val n = runs.size
        var i = 0
        while (i < n) {
            val len = runs[i].len
            if (len < wmin) { i++; continue }
            var j = i
            while (j + 1 < n &&
                abs(runs[j + 1].len - len) <= max(2f, 0.15f * len) &&
                colorDiff(runs[j], runs[j + 1]) > 25f
            ) j++
            val cnt = j - i + 1
            if (cnt >= 8) {
                var sum = 0
                for (k in i until i + 8) sum += runs[k].len
                return intArrayOf(runs[i].start, sum / 8, cnt)
            }
            i = j + 1
        }
        return null
    }

    private fun median(v: FloatArray): Float {
        v.sort()
        val n = v.size
        return if (n % 2 == 1) v[n / 2] else (v[n / 2 - 1] + v[n / 2]) / 2f
    }

    /** يرجع [score, contrast, within] أو null إذا خرج المستطيل عن الصورة */
    private fun scoreRect(s: Small, x: Int, y: Int, size: Int): FloatArray? {
        if (size < 80 || x < 0 || y < 0 || x + size > s.w || y + size > s.h) return null
        val cell = size / 8f
        val bg = Array(64) { FloatArray(3) }
        val tmp = FloatArray(4)
        for (r in 0 until 8) {
            for (c in 0 until 8) {
                val x0 = (x + c * cell).roundToInt()
                val x1 = (x + (c + 1) * cell).roundToInt() - 1
                val y0 = (y + r * cell).roundToInt()
                val y1 = (y + (r + 1) * cell).roundToInt() - 1
                val ps = intArrayOf(
                    s.px[(y0 + 2) * s.w + x0 + 2], s.px[(y0 + 2) * s.w + x1 - 2],
                    s.px[(y1 - 2) * s.w + x0 + 2], s.px[(y1 - 2) * s.w + x1 - 2]
                )
                for (ch in 0 until 3) {
                    val shift = 16 - 8 * ch
                    for (k in 0 until 4) tmp[k] = ((ps[k] shr shift) and 255).toFloat()
                    bg[r * 8 + c][ch] = median(tmp.copyOf())
                }
            }
        }
        val a = FloatArray(32)
        val b = FloatArray(32)
        val mA = FloatArray(3)
        val mB = FloatArray(3)
        for (ch in 0 until 3) {
            var ia = 0
            var ib = 0
            for (r in 0 until 8) for (c in 0 until 8) {
                if ((r + c) % 2 == 0) a[ia++] = bg[r * 8 + c][ch] else b[ib++] = bg[r * 8 + c][ch]
            }
            mA[ch] = median(a.copyOf())
            mB[ch] = median(b.copyOf())
        }
        val contrast = abs(mA[0] - mB[0]) + abs(mA[1] - mB[1]) + abs(mA[2] - mB[2])
        var wa = 0f
        var wb = 0f
        for (r in 0 until 8) for (c in 0 until 8) {
            val v = bg[r * 8 + c]
            if ((r + c) % 2 == 0) wa += abs(v[0] - mA[0]) + abs(v[1] - mA[1]) + abs(v[2] - mA[2])
            else wb += abs(v[0] - mB[0]) + abs(v[1] - mB[1]) + abs(v[2] - mB[2])
        }
        val within = (wa / 32f + wb / 32f) / 2f
        return floatArrayOf(contrast - 3f * within, contrast, within)
    }

    private fun looksLikeBoard(sc: FloatArray?): Boolean =
        sc != null && sc[1] >= 40f && sc[2] <= sc[1] * 0.25f

    /** هل هذه الصورة المقتطعة (مربعة) رقعة شطرنج؟ */
    fun isBoard(cropPx: IntArray, size: Int): Boolean {
        val s = shrink(cropPx, size, size)
        return looksLikeBoard(scoreRect(s, 0, 0, minOf(s.w, s.h)))
    }

    /** يرجع [x, y, size] بإحداثيات الصورة الأصلية أو null إذا لم توجد رقعة */
    fun detect(px: IntArray, w: Int, h: Int): IntArray? {
        val s = shrink(px, w, h)
        val cands = HashMap<Long, IntArray>()
        for (y in 0 until s.h) {
            val seq = findSeq(runsOfRow(s, y), s.w / 16) ?: continue
            val key = Math.round(seq[0] / 3f).toLong() * 100000L + Math.round(seq[1] / 3f).toLong()
            val e = cands.getOrPut(key) { intArrayOf(seq[0], seq[1], 0) }
            e[2]++
        }
        var best: FloatArray? = null
        var bx = 0
        var by = 0
        var bsz = 0
        for (cand in cands.values.sortedByDescending { it[2] }.take(4)) {
            if (cand[2] < 4) continue
            val x0 = cand[0]
            val len = cand[1]
            val size0 = 8 * len
            // 1) ابحث عن y على كامل الارتفاع
            var cs: FloatArray? = null
            var cy = 0
            var y = 0
            while (y + size0 <= s.h) {
                val sc = scoreRect(s, x0, y, size0)
                if (sc != null && (cs == null || sc[0] > cs[0])) { cs = sc; cy = y }
                y++
            }
            if (cs == null) continue
            // 2) ضبط دقيق حول أفضل نقطة
            var rx = x0
            var ry = cy
            var rs = size0
            var rsc: FloatArray = cs
            val ds = (size0 * 0.03f).toInt()
            for (dx in -(len / 3)..(len / 3)) {
                for (dy in -3..3) {
                    for (dd in -ds..ds) {
                        val sc = scoreRect(s, x0 + dx, cy + dy, size0 + dd) ?: continue
                        if (sc[0] > rsc[0]) {
                            rsc = sc; rx = x0 + dx; ry = cy + dy; rs = size0 + dd
                        }
                    }
                }
            }
            if (best == null || rsc[0] > best[0]) {
                best = rsc; bx = rx; by = ry; bsz = rs
            }
        }
        if (best == null || !looksLikeBoard(best)) return null
        return intArrayOf(bx * SCALE, by * SCALE, bsz * SCALE)
    }
}
