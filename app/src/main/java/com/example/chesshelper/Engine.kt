package com.example.chesshelper

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * يشغّل Stockfish كعملية منفصلة ويتكلم معه بروتوكول UCI.
 * الملف التنفيذي يجب أن يكون في: app/src/main/jniLibs/arm64-v8a/libstockfish.so
 */
class Engine(private val ctx: Context) {
    data class Result(val move: String, val evalText: String)

    private var proc: Process? = null
    private var out: BufferedWriter? = null
    private var inp: BufferedReader? = null

    fun start(): Boolean {
        val f = File(ctx.applicationInfo.nativeLibraryDir, "libstockfish.so")
        if (!f.exists()) return false
        return try {
            val p = ProcessBuilder(f.absolutePath).redirectErrorStream(true).start()
            proc = p
            out = BufferedWriter(OutputStreamWriter(p.outputStream))
            inp = BufferedReader(InputStreamReader(p.inputStream))
            send("uci")
            waitFor("uciok")
            send("setoption name Threads value 2")
            send("setoption name Hash value 64")
            send("isready")
            waitFor("readyok")
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun send(s: String) {
        out?.apply { write(s); write("\n"); flush() }
    }

    private fun waitFor(token: String) {
        while (true) {
            val line = inp?.readLine() ?: return
            if (line.startsWith(token)) return
        }
    }

    @Synchronized
    fun best(fen: String, moveTimeMs: Int): Result? {
        if (proc == null) return null
        try {
            send("position fen $fen")
            send("go movetime $moveTimeMs")
            var eval = ""
            val re = Regex("score (cp|mate) (-?\\d+)")
            while (true) {
                val line = inp?.readLine() ?: return null
                if (line.startsWith("info") && " pv " in line) {
                    re.find(line)?.let {
                        val v = it.groupValues[2].toInt()
                        eval = if (it.groupValues[1] == "cp") String.format("%+.2f", v / 100.0)
                        else "مات في $v"
                    }
                }
                if (line.startsWith("bestmove")) {
                    val mv = line.split(" ").getOrNull(1) ?: return null
                    if (mv == "(none)") return null
                    return Result(mv, eval)
                }
            }
        } catch (e: Exception) {
            return null
        }
    }

    fun stop() {
        try { send("quit") } catch (_: Exception) {}
        proc?.destroy()
        proc = null
    }
}
