package com.example.cubecam

import android.app.Application
import android.content.Context
import android.graphics.PointF
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import org.json.JSONArray
import org.json.JSONObject

enum class TrackerMode { CALIBRATE, WAIT, READY, SOLVING, DONE }

class SolveViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("cube_cam_prefs", Context.MODE_PRIVATE)

    var mode by mutableStateOf(TrackerMode.WAIT)
    var scramble by mutableStateOf(CubeEngine.generateScramble())
    var statusBanner by mutableStateOf("Hold scrambled cube (White-top, Green-front) & tap Arm")
    var errorMessage by mutableStateOf<String?>(null)

    var calib by mutableStateOf(loadCalib())
    private var sampleCenters = CubeVision.computeSamplePoints(calib).first
    private var sampleRadii = CubeVision.computeSamplePoints(calib).second

    var detectedColors by mutableStateOf(ByteArray(27) { -1 })
    var elapsedSec by mutableDoubleStateOf(0.0)
    val moves = mutableStateListOf<TimedMove>()
    var stats by mutableStateOf<SolveStats?>(null)

    var replayStates by mutableStateOf<List<ByteArray>>(emptyList())
    var replayIndex by mutableIntStateOf(0)

    private var scrambledState = CubeEngine.SOLVED.copyOf()
    private var currentState = CubeEngine.SOLVED.copyOf()
    private var centroids: Array<FloatArray>? = null
    private var armRequested = false
    private val stableFramesNeeded = 3

    private var solveT0 = 0.0
    private var lastT = 0.0
    private var changeT0: Double? = null
    private var devN = 0
    private var devT0 = 0.0
    private var lastObsKey: String? = null
    private var stableN = 0
    private var stableSince = 0.0

    init {
        applyScrambleToState()
    }

    fun updateScramble(newScramble: String) {
        scramble = newScramble
        applyScrambleToState()
    }

    fun randomizeScramble() {
        scramble = CubeEngine.generateScramble()
        applyScrambleToState()
    }

    private fun applyScrambleToState() {
        val alg = CubeEngine.parseAlg(scramble)
        if (alg == null) {
            errorMessage = "Invalid notation (use U R F D L B x y z)"
        } else {
            errorMessage = null
            scrambledState = CubeEngine.applyAlg(CubeEngine.SOLVED.copyOf(), alg)
            currentState = scrambledState.copyOf()
        }
    }

    fun updateCorner(face: Char, cornerIdx: Int, newNormPt: PointF) {
        val clamped = PointF(newNormPt.x.coerceIn(0.05f, 0.95f), newNormPt.y.coerceIn(0.05f, 0.95f))
        calib = when (face) {
            'U' -> calib.copy(u = calib.u.toMutableList().apply { this[cornerIdx] = clamped })
            'F' -> calib.copy(f = calib.f.toMutableList().apply { this[cornerIdx] = clamped })
            'R' -> calib.copy(r = calib.r.toMutableList().apply { this[cornerIdx] = clamped })
            else -> calib
        }
        val (pts, rad) = CubeVision.computeSamplePoints(calib)
        sampleCenters = pts
        sampleRadii = rad
    }

    fun saveCalibration() {
        val obj = JSONObject().apply {
            put("U", JSONArray().apply { calib.u.forEach { put(JSONArray(listOf(it.x, it.y))) } })
            put("F", JSONArray().apply { calib.f.forEach { put(JSONArray(listOf(it.x, it.y))) } })
            put("R", JSONArray().apply { calib.r.forEach { put(JSONArray(listOf(it.x, it.y))) } })
        }
        prefs.edit().putString("calib_json", obj.toString()).apply()
        mode = TrackerMode.WAIT
    }

    fun resetCalibration() {
        calib = CalibData.defaultNormalized()
        val (pts, rad) = CubeVision.computeSamplePoints(calib)
        sampleCenters = pts
        sampleRadii = rad
    }

    private fun loadCalib(): CalibData {
        val raw = prefs.getString("calib_json", null) ?: return CalibData.defaultNormalized()
        return try {
            val obj = JSONObject(raw)
            fun parseFace(k: String): List<PointF> {
                val arr = obj.getJSONArray(k)
                return (0 until 4).map { i ->
                    val p = arr.getJSONArray(i)
                    PointF(p.getDouble(0).toFloat(), p.getDouble(1).toFloat())
                }
            }
            CalibData(parseFace("U"), parseFace("F"), parseFace("R"))
        } catch (_: Exception) {
            CalibData.defaultNormalized()
        }
    }

    fun requestArm() {
        applyScrambleToState()
        if (errorMessage != null) return
        armRequested = true
    }

    fun resetSolve() {
        moves.clear()
        elapsedSec = 0.0
        stats = null
        centroids = null
        detectedColors = ByteArray(27) { -1 }
        applyScrambleToState()
        mode = TrackerMode.WAIT
        statusBanner = "Reset — hold scrambled cube & tap Arm"
    }

    fun manualStop() {
        if (mode == TrackerMode.SOLVING) {
            finishSolve(SystemClock.elapsedRealtimeNanos() / 1e9)
        }
    }

    fun processFrame(image: ImageProxy) {
        val t = SystemClock.elapsedRealtimeNanos() / 1e9
        val samples = CubeVision.sampleFrameLab(image, sampleCenters, sampleRadii)

        if (armRequested) {
            armRequested = false
            val expectedVis = ByteArray(27) { currentState[CubeEngine.VIS[it]] }
            CubeVision.fitCentroids(samples, expectedVis).fold(
                onSuccess = { fit ->
                    centroids = fit
                    errorMessage = null
                    devN = 0
                    lastObsKey = null
                    mode = TrackerMode.READY
                    statusBanner = "READY — start solving whenever you're ready!"
                },
                onFailure = { err ->
                    errorMessage = err.message
                }
            )
        }

        val cent = centroids ?: return
        if (mode != TrackerMode.READY && mode != TrackerMode.SOLVING) return

        val obs = CubeVision.classify(samples, cent)
        detectedColors = obs

        var diff = 0
        var unk = 0
        for (i in 0 until 27) {
            if (obs[i] < 0) unk++
            else if (obs[i] != currentState[CubeEngine.VIS[i]]) diff++
        }

        if (mode == TrackerMode.READY) {
            if (diff + unk >= 6) {
                if (devN == 0) devT0 = t
                devN++
                if (devN >= stableFramesNeeded) {
                    mode = TrackerMode.SOLVING
                    solveT0 = devT0
                    changeT0 = devT0
                    lastT = devT0
                    statusBanner = "SOLVING..."
                }
            } else {
                devN = 0
            }
        } else if (mode == TrackerMode.SOLVING) {
            elapsedSec = t - solveT0
            val deviating = diff > 2 || unk >= 4
            if (deviating && changeT0 == null) changeT0 = t
            if (!deviating) changeT0 = null

            val key = obs.contentToString()
            if (key == lastObsKey) {
                stableN++
            } else {
                lastObsKey = key
                stableN = 1
                stableSince = t
            }

            if (stableN == stableFramesNeeded && unk <= 5 && diff > 2) {
                val seq = CubeEngine.infer(currentState, obs)
                if (seq != null) {
                    val t0 = changeT0 ?: lastT
                    val t1 = maxOf(stableSince, t0)
                    seq.forEachIndexed { idx, m ->
                        val ts = ((t0 + (t1 - t0) * (idx + 1) / seq.size - solveT0) * 1000).toInt() / 1000.0
                        moves.add(TimedMove(m, ts))
                        currentState = CubeEngine.applyMove(currentState, m)
                    }
                    lastT = t1
                    changeT0 = null
                    if (CubeEngine.isSolved(currentState)) {
                        finishSolve(t1)
                    }
                }
            }
        }
    }

    private fun finishSolve(endT: Double) {
        val total = maxOf(0.01, endT - solveT0)
        elapsedSec = total
        stats = CubeEngine.analyse(moves.toList(), total)

        val states = mutableListOf(scrambledState)
        var s = scrambledState
        for (m in moves) {
            s = CubeEngine.applyMove(s, m.move)
            states.add(s)
        }
        replayStates = states
        replayIndex = states.lastIndex
        mode = TrackerMode.DONE
        statusBanner = "SOLVED!"
    }
}
