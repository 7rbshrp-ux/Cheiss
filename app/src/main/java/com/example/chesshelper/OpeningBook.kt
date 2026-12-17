package com.example.chesshelper

import android.content.Context

/** كتاب الافتتاحيات: يقرأ assets/book.tsv ويبحث بمفتاح (الرقعة + الطرف الذي عليه الدور) */
class OpeningBook(ctx: Context) {
    class Entry(val moves: List<Pair<String, Int>>, val name: String)

    private val map = HashMap<String, Entry>()
    val size: Int get() = map.size

    init {
        try {
            ctx.assets.open("book.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val p = line.split('\t')
                    if (p.size < 3) continue
                    val moves = ArrayList<Pair<String, Int>>()
                    for (item in p[2].split(',')) {
                        if (item.isEmpty()) continue
                        val kv = item.split(':')
                        moves.add(Pair(kv[0], kv.getOrNull(1)?.toIntOrNull() ?: 1))
                    }
                    val name = if (p.size > 3) p[3] else ""
                    map[p[0] + p[1]] = Entry(moves, name)
                }
            }
        } catch (e: Exception) {
            // الكتاب اختياري: بدونه يعمل المحرك وحده
        }
    }

    fun lookup(placement: String, side: Char): Entry? = map[placement + side]
}
