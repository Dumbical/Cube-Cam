package com.example.cubecam

import kotlin.math.roundToInt
import kotlin.random.Random

data class TimedMove(val move: String, val timeSec: Double)

data class SolveStats(
    val time: Double,
    val turns: Int,
    val rotations: Int,
    val tps: Double,
    val peakTps: Int,
    val longestPause: Double
)

object CubeEngine {
    const val FACES = "URFDLB"
    private val NORMALS = mapOf(
        'U' to intArrayOf(0, 1, 0), 'R' to intArrayOf(1, 0, 0), 'F' to intArrayOf(0, 0, 1),
        'D' to intArrayOf(0, -1, 0), 'L' to intArrayOf(-1, 0, 0), 'B' to intArrayOf(0, 0, -1)
    )

    private data class Sticker(val px: Int, val py: Int, val pz: Int, val nx: Int, val ny: Int, val nz: Int)

    private fun posOf(f: Char, r: Int, c: Int): IntArray = when (f) {
        'U' -> intArrayOf(c - 1, 1, r - 1)
        'R' -> intArrayOf(1, 1 - r, 1 - c)
        'F' -> intArrayOf(c - 1, 1 - r, 1)
        'D' -> intArrayOf(c - 1, -1, 1 - r)
        'L' -> intArrayOf(-1, 1 - r, c - 1)
        'B' -> intArrayOf(1 - c, 1 - r, -1)
        else -> error("Invalid face")
    }

    private fun rot(v: IntArray, k: IntArray): IntArray {
        val d = k[0] * v[0] + k[1] * v[1] + k[2] * v[2]
        val cx = k[1] * v[2] - k[2] * v[1]
        val cy = k[2] * v[0] - k[0] * v[2]
        val cz = k[0] * v[1] - k[1] * v[0]
        return intArrayOf(k[0] * d - cx, k[1] * d - cy, k[2] * d - cz)
    }

    private val STK: List<Sticker>
    private val IDX: Map<Sticker, Int>
    val PERM = mutableMapOf<String, IntArray>()
    val MOVES: List<String>
    val SOLVED = ByteArray(54) { (it / 9).toByte() }
    val VIS = IntArray(27) { idx ->
        val f = "UFR"[idx / 9]
        FACES.indexOf(f) * 9 + (idx % 9)
    }
    private val CENTERS = intArrayOf(4, 13, 22, 31, 40, 49)

    private val ALLP_VIS: Array<IntArray>
    private val SEQ: List<IntArray>
    private val COST0: FloatArray
    private val ROT24: List<IntArray>

    init {
        val stkList = mutableListOf<Sticker>()
        val idxMap = mutableMapOf<Sticker, Int>()
        for (f in FACES) {
            val n = NORMALS[f]!!
            for (r in 0..2) for (c in 0..2) {
                val p = posOf(f, r, c)
                val s = Sticker(p[0], p[1], p[2], n[0], n[1], n[2])
                idxMap[s] = stkList.size
                stkList.add(s)
            }
        }
        STK = stkList
        IDX = idxMap

        fun quarter(k: IntArray, layerOnly: Boolean): IntArray {
            val p = IntArray(54) { it }
            for (i in 0 until 54) {
                val s = STK[i]
                val pos = intArrayOf(s.px, s.py, s.pz)
                val nrm = intArrayOf(s.nx, s.ny, s.nz)
                if (!layerOnly || (pos[0] * k[0] + pos[1] * k[1] + pos[2] * k[2] == 1)) {
                    val rp = rot(pos, k)
                    val rn = rot(nrm, k)
                    val target = IDX[Sticker(rp[0], rp[1], rp[2], rn[0], rn[1], rn[2])]!!
                    p[target] = i
                }
            }
            return p
        }

        fun invert(p: IntArray): IntArray = IntArray(54).also { inv -> for (i in 0 until 54) inv[p[i]] = i }
        fun compose(a: IntArray, b: IntArray): IntArray = IntArray(54) { a[b[it]] }

        for (f in FACES) {
            val q = quarter(NORMALS[f]!!, true)
            PERM[f.toString()] = q
            PERM["$f'"] = invert(q)
            PERM["${f}2"] = compose(q, q)
        }
        for ((r, f) in listOf('x' to 'R', 'y' to 'U', 'z' to 'F')) {
            val q = quarter(NORMALS[f]!!, false)
            PERM[r.toString()] = q
            PERM["$r'"] = invert(q)
            PERM["${r}2"] = compose(q, q)
        }

        val moveList = mutableListOf<String>()
        for (f in FACES) for (s in listOf("", "'", "2")) moveList.add("$f$s")
        for (r in "xyz") for (s in listOf("", "'", "2")) moveList.add("$r$s")
        MOVES = moveList

        val p1 = Array(27) { PERM[MOVES[it]]!! }
        val total = 1 + 27 + 729 + 19683
        ALLP_VIS = Array(total) { IntArray(27) }
        val seqList = ArrayList<IntArray>(total)
        COST0 = FloatArray(total)

        var row = 0
        for (v in 0 until 27) ALLP_VIS[row][v] = VIS[v]
        seqList.add(intArrayOf())
        COST0[row++] = 0f

        for (a in 0 until 27) {
            for (v in 0 until 27) ALLP_VIS[row][v] = p1[a][VIS[v]]
            seqList.add(intArrayOf(a))
            COST0[row++] = 1f + if (a >= 18) 0.5f else 0f
        }

        val p2 = Array(729) { idx -> compose(p1[idx / 27], p1[idx % 27]) }
        for (idx in 0 until 729) {
            val a = idx / 27; val b = idx % 27
            for (v in 0 until 27) ALLP_VIS[row][v] = p2[idx][VIS[v]]
            seqList.add(intArrayOf(a, b))
            COST0[row++] = 2f + 0.5f * ((if (a >= 18) 1 else 0) + (if (b >= 18) 1 else 0))
        }

        for (idx in 0 until 19683) {
            val p2Idx = idx / 27; val c = idx % 27
            val a = p2Idx / 27; val b = p2Idx % 27
            for (v in 0 until 27) ALLP_VIS[row][v] = p2[p2Idx][p1[c][VIS[v]]]
            seqList.add(intArrayOf(a, b, c))
            COST0[row++] = 3f + 0.5f * ((if (a >= 18) 1 else 0) + (if (b >= 18) 1 else 0) + (if (c >= 18) 1 else 0))
        }
        SEQ = seqList

        val seen = mutableMapOf<String, IntArray>()
        val start = IntArray(54) { it }
        seen[start.contentToString()] = start
        val frontier = ArrayDeque<IntArray>().apply { add(start) }
        val px = PERM["x"]!!; val py = PERM["y"]!!
        while (frontier.isNotEmpty()) {
            val cur = frontier.removeFirst()
            for (g in listOf(px, py)) {
                val nxt = compose(cur, g)
                val key = nxt.contentToString()
                if (key !in seen) {
                    seen[key] = nxt
                    frontier.add(nxt)
                }
            }
        }
        ROT24 = seen.values.toList()
    }

    fun generateScramble(length: Int = 20): String {
        val faces = listOf("U", "D", "R", "L", "F", "B")
        val mods = listOf("", "'", "2")
        val out = mutableListOf<String>()
        var last = -1
        var secondLast = -1
        while (out.size < length) {
            val f = Random.nextInt(6)
            if (f == last || (f / 2 == last / 2 && f == secondLast)) continue
            out.add(faces[f] + mods[Random.nextInt(3)])
            secondLast = last
            last = f
        }
        return out.joinToString(" ")
    }

    fun parseAlg(s: String): List<String>? {
        val tokens = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        val regex = Regex("^([URFDLBxyz])(2'|2|')?$")
        for (tok in tokens) {
            val m = regex.matchEntire(tok) ?: return null
            val face = m.groupValues[1]
            val mod = when (m.groupValues[2]) {
                "2", "2'" -> "2"
                "'" -> "'"
                else -> ""
            }
            out.add(face + mod)
        }
        return out
    }

    fun applyMove(state: ByteArray, move: String): ByteArray {
        val p = PERM[move] ?: return state
        return ByteArray(54) { state[p[it]] }
    }

    fun applyAlg(state: ByteArray, alg: List<String>): ByteArray {
        var cur = state
        for (m in alg) cur = applyMove(cur, m)
        return cur
    }

    fun isSolved(state: ByteArray): Boolean {
        for (f in 0 until 6) {
            val c = state[f * 9]
            for (i in 1 until 9) if (state[f * 9 + i] != c) return false
        }
        return true
    }

    fun normalise(state: ByteArray): ByteArray {
        for (p in ROT24) {
            var match = true
            for (c in 0 until 6) {
                if (state[p[CENTERS[c]]].toInt() != c) {
                    match = false; break
                }
            }
            if (match) return ByteArray(54) { state[p[it]] }
        }
        return state
    }

    fun infer(state: ByteArray, obs: ByteArray, tol: Int = 3): List<String>? {
        var bestIdx = -1
        var bestScore = Float.MAX_VALUE
        var bestMism = Int.MAX_VALUE

        for (i in ALLP_VIS.indices) {
            val map = ALLP_VIS[i]
            var mism = 0
            for (v in 0 until 27) {
                val o = obs[v]
                if (o >= 0 && state[map[v]] != o) mism++
            }
            val score = mism * 4.0f + COST0[i]
            if (score < bestScore) {
                bestScore = score
                bestIdx = i
                bestMism = mism
            }
        }
        if (bestIdx < 0 || bestMism > tol) return null
        return SEQ[bestIdx].map { MOVES[it] }
    }

    fun analyse(moves: List<TimedMove>, totalSec: Double): SolveStats {
        val turns = moves.filter { it.move[0] in FACES }.map { it.timeSec }
        val n = turns.size
        val peak = turns.maxOfOrNull { t -> turns.count { u -> u >= t && u < t + 1.0 } } ?: 0
        val pauses = moves.zipWithNext { a, b -> b.timeSec - a.timeSec }
        val tps = if (totalSec > 0) ((n / totalSec) * 100).roundToInt() / 100.0 else 0.0
        return SolveStats(
            time = (totalSec * 1000).roundToInt() / 1000.0,
            turns = n,
            rotations = moves.size - n,
            tps = tps,
            peakTps = peak,
            longestPause = ((pauses.maxOrNull() ?: 0.0) * 100).roundToInt() / 100.0
        )
    }
}
