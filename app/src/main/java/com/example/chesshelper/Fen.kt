package com.example.chesshelper

/**
 * تمثيل الرقعة: نص من 64 حرفاً، الفهرس = rank*8 + file  (a1 = 0 ، h1 = 7 ، a8 = 56 ، h8 = 63)
 * أحرف كبيرة = أبيض، صغيرة = أسود، '.' = فارغ
 */
object Fen {
    private const val BACK = "RNBQKBNR"

    fun startPiece(file: Int, rank: Int): Char? = when (rank) {
        0 -> BACK[file]
        1 -> 'P'
        6 -> 'p'
        7 -> BACK[file].lowercaseChar()
        else -> null
    }

    val START: String = buildString {
        for (r in 0..7) for (f in 0..7) append(startPiece(f, r) ?: '.')
    }

    /** يرجع null إذا كانت الرقعة غير منطقية (ملك مفقود، بيدق في الصف الأول/الأخير) */
    fun toFen(p: String, side: Char): String? {
        if (p.count { it == 'K' } != 1 || p.count { it == 'k' } != 1) return null
        for (f in 0..7) {
            if (p[f].uppercaseChar() == 'P' || p[56 + f].uppercaseChar() == 'P') return null
        }
        val sb = StringBuilder()
        for (r in 7 downTo 0) {
            var empty = 0
            for (f in 0..7) {
                val c = p[r * 8 + f]
                if (c == '.') empty++ else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(c)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r > 0) sb.append('/')
        }
        var castling = ""
        if (p[4] == 'K' && p[7] == 'R') castling += "K"
        if (p[4] == 'K' && p[0] == 'R') castling += "Q"
        if (p[60] == 'k' && p[63] == 'r') castling += "k"
        if (p[60] == 'k' && p[56] == 'r') castling += "q"
        if (castling.isEmpty()) castling = "-"
        return "$sb $side $castling - 0 1"
    }

    /** لون من تحرّك (القطعة اختفت من مربع) بين لقطتين، أو null إذا غير واضح */
    fun moverColor(prev: String, cur: String): Char? {
        var w = false
        var b = false
        for (i in 0 until 64) {
            if (prev[i] != '.' && cur[i] == '.') {
                if (prev[i].isUpperCase()) w = true else b = true
            }
        }
        return when {
            w && !b -> 'w'
            b && !w -> 'b'
            else -> null
        }
    }
}
