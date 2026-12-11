package com.example.cubecam

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.PointF
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.Executors

val StickerColors = listOf(
    Color(0xFFFFFFFF), // U - White
    Color(0xFFD32F2F), // R - Red
    Color(0xFF388E3C), // F - Green
    Color(0xFFFBC02D), // D - Yellow
    Color(0xFFF57C00), // L - Orange
    Color(0xFF1976D2)  // B - Blue
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CubeCamApp()
            }
        }
    }
}

@Composable
fun CubeCamApp(vm: SolveViewModel = viewModel()) {
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasCameraPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            launcher.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(containerColor = Color(0xFF121417)) { padding ->
        if (!hasCameraPermission) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Camera access is needed to track cube stickers", color = Color.LightGray)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) {
                        Text("Grant Camera Permission")
                    }
                }
            }
        } else if (vm.mode == TrackerMode.DONE && vm.stats != null) {
            ReplayScreen(vm = vm, modifier = Modifier.padding(padding))
        } else {
            LiveTrackerScreen(vm = vm, modifier = Modifier.padding(padding))
        }
    }
}

@OptIn(ExperimentalCamera2Interop::class)
@Composable
fun LiveTrackerScreen(vm: SolveViewModel, modifier: Modifier = Modifier) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    var camera by remember { mutableStateOf<Camera?>(null) }

    LaunchedEffect(vm.mode, camera) {
        val camControl = camera?.cameraControl ?: return@LaunchedEffect
        val lock = vm.mode == TrackerMode.READY || vm.mode == TrackerMode.SOLVING
        val opts = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, lock)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, lock)
            .build()
        Camera2CameraControl.from(camControl).setCaptureRequestOptions(opts)
    }

    Column(modifier.fillMaxSize()) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2229)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SCRAMBLE", style = MaterialTheme.typography.labelSmall, color = Color(0xFF90CAF9))
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { vm.randomizeScramble() }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Refresh, "New Scramble", tint = Color.White)
                    }
                }
                OutlinedTextField(
                    value = vm.scramble,
                    onValueChange = { vm.updateScramble(it) },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 15.sp),
                    singleLine = true
                )
                Text(
                    "Hold White on Top, Green in Front",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                    val providerFuture = ProcessCameraProvider.getInstance(ctx)
                    providerFuture.addListener({
                        val provider = providerFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also {
                                it.setAnalyzer(executor) { img ->
                                    vm.processFrame(img)
                                    img.close()
                                }
                            }
                        provider.unbindAll()
                        camera = provider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis
                        )
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )

            GridOverlay(
                calib = vm.calib,
                detected = vm.detectedColors,
                isCalibrating = vm.mode == TrackerMode.CALIBRATE,
                onDragCorner = { face, idx, pt -> vm.updateCorner(face, idx, pt) }
            )

            Surface(
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp),
                shape = CircleShape,
                color = Color(0xCC000000)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val turns = vm.moves.count { it.move[0] in CubeEngine.FACES }
                    val tps = if (vm.elapsedSec > 0.4) turns / vm.elapsedSec else 0.0
                    Text(
                        text = String.format(Locale.US, "%.2fs", vm.elapsedSec),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = when (vm.mode) {
                            TrackerMode.READY -> Color(0xFF69F0AE)
                            TrackerMode.SOLVING -> Color(0xFFFFD54F)
                            else -> Color.White
                        }
                    )
                    Text(
                        text = String.format(Locale.US, "%.1f TPS • %d turns", tps, turns),
                        fontSize = 13.sp,
                        color = Color.LightGray
                    )
                }
            }

            if (vm.moves.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(vm.moves.takeLast(10)) { tm ->
                        Surface(shape = RoundedCornerShape(8.dp), color = Color(0xCC1E2229)) {
                            Text(
                                tm.move,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF81D4FA)
                            )
                        }
                    }
                }
            }
        }

        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            vm.errorMessage?.let { err ->
                Text(err, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
            }
            Text(vm.statusBanner, color = Color.LightGray, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(10.dp))

            if (vm.mode == TrackerMode.CALIBRATE) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { vm.resetCalibration() }, modifier = Modifier.weight(1f)) {
                        Text("Reset Shape")
                    }
                    Button(onClick = { vm.saveCalibration() }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Check, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Save Grid")
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { vm.mode = TrackerMode.CALIBRATE },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.GridOn, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Align Grid")
                    }

                    when (vm.mode) {
                        TrackerMode.WAIT -> Button(
                            onClick = { vm.requestArm() },
                            modifier = Modifier.weight(1.4f),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853))
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Arm Cube", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                        TrackerMode.READY -> OutlinedButton(
                            onClick = { vm.resetSolve() },
                            modifier = Modifier.weight(1.4f)
                        ) {
                            Text("Cancel")
                        }
                        TrackerMode.SOLVING -> Button(
                            onClick = { vm.manualStop() },
                            modifier = Modifier.weight(1.4f),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5252))
                        ) {
                            Icon(Icons.Rounded.Stop, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Stop Timer")
                        }
                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
fun GridOverlay(
    calib: CalibData,
    detected: ByteArray,
    isCalibrating: Boolean,
    onDragCorner: (Char, Int, PointF) -> Unit
) {
    val (centers, _) = remember(calib) { CubeVision.computeSamplePoints(calib) }
    val handles = remember(calib) {
        buildList {
            calib.u.forEachIndexed { idx, p -> add(Triple('U', idx, p)) }
            calib.f.forEachIndexed { idx, p -> add(Triple('F', idx, p)) }
            calib.r.forEachIndexed { idx, p -> add(Triple('R', idx, p)) }
        }
    }
    var activeHandle by remember { mutableIntStateOf(-1) }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (isCalibrating) {
                    Modifier.pointerInput(calib) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                val w = size.width.toFloat()
                                val h = size.height.toFloat()
                                activeHandle = handles.indexOfFirst { (_, _, pt) ->
                                    val dx = pt.x * w - offset.x
                                    val dy = pt.y * h - offset.y
                                    (dx * dx + dy * dy) < (48.dp.toPx() * 48.dp.toPx())
                                }
                            },
                            onDrag = { change, _ ->
                                if (activeHandle in handles.indices) {
                                    change.consume()
                                    val (face, idx, _) = handles[activeHandle]
                                    onDragCorner(
                                        face,
                                        idx,
                                        PointF(change.position.x / size.width, change.position.y / size.height)
                                    )
                                }
                            },
                            onDragEnd = { activeHandle = -1 }
                        )
                    }
                } else Modifier
            )
    ) {
        val w = size.width
        val h = size.height

        fun drawQuad(pts: List<PointF>, color: Color) {
            val path = Path().apply {
                moveTo(pts[0].x * w, pts[0].y * h)
                for (i in 1..3) lineTo(pts[i].x * w, pts[i].y * h)
                close()
            }
            drawPath(path, color, style = Stroke(width = 2.5.dp.toPx()))
        }

        drawQuad(calib.u, Color(0xFFFFEE58))
        drawQuad(calib.f, Color(0xFF69F0AE))
        drawQuad(calib.r, Color(0xFF40C4FF))

        centers.forEachIndexed { i, pt ->
            val colIdx = detected[i].toInt()
            val c = if (colIdx in 0..5) StickerColors[colIdx] else Color.Gray.copy(alpha = 0.6f)
            val pos = Offset(pt.x * w, pt.y * h)
            drawCircle(c, radius = 7.dp.toPx(), center = pos)
            drawCircle(Color.Black, radius = 7.dp.toPx(), center = pos, style = Stroke(1.5.dp.toPx()))
        }

        if (isCalibrating) {
            handles.forEach { (face, _, pt) ->
                val ringColor = when (face) {
                    'U' -> Color(0xFFFFEE58)
                    'F' -> Color(0xFF69F0AE)
                    else -> Color(0xFF40C4FF)
                }
                val pos = Offset(pt.x * w, pt.y * h)
                drawCircle(Color(0xAA000000), radius = 14.dp.toPx(), center = pos)
                drawCircle(ringColor, radius = 14.dp.toPx(), center = pos, style = Stroke(3.dp.toPx()))
            }
        }
    }
}

@Composable
fun ReplayScreen(vm: SolveViewModel, modifier: Modifier = Modifier) {
    val stats = vm.stats ?: return
    var isPlaying by remember { mutableStateOf(false) }

    LaunchedEffect(isPlaying, vm.replayIndex) {
        if (isPlaying) {
            if (vm.replayIndex < vm.replayStates.lastIndex) {
                delay(160L)
                vm.replayIndex++
            } else {
                isPlaying = false
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("SOLVE RECONSTRUCTION", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))

        val currentCube = CubeEngine.normalise(vm.replayStates[vm.replayIndex])
        CubeNetCanvas(state = currentCube, modifier = Modifier.fillMaxWidth().height(250.dp))

        Spacer(Modifier.height(12.dp))

        val moveLabel = if (vm.replayIndex == 0) {
            "Scrambled"
        } else {
            val tm = vm.moves[vm.replayIndex - 1]
            "Move ${vm.replayIndex}/${vm.moves.size}: ${tm.move}  @ ${tm.timeSec}s"
        }
        Text(moveLabel, fontFamily = FontFamily.Monospace, fontSize = 16.sp, color = Color(0xFF81D4FA))

        Slider(
            value = vm.replayIndex.toFloat(),
            onValueChange = { isPlaying = false; vm.replayIndex = it.toInt() },
            valueRange = 0f..vm.replayStates.lastIndex.toFloat().coerceAtLeast(1f),
            modifier = Modifier.fillMaxWidth()
        )

        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { isPlaying = false; vm.replayIndex = 0 }) {
                Icon(Icons.Rounded.FirstPage, "Restart")
            }
            IconButton(onClick = { isPlaying = false; vm.replayIndex = (vm.replayIndex - 1).coerceAtLeast(0) }) {
                Icon(Icons.Rounded.SkipPrevious, "Prev")
            }
            FilledIconButton(onClick = {
                if (vm.replayIndex == vm.replayStates.lastIndex) vm.replayIndex = 0
                isPlaying = !isPlaying
            }) {
                Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/Pause")
            }
            IconButton(onClick = { isPlaying = false; vm.replayIndex = (vm.replayIndex + 1).coerceAtMost(vm.replayStates.lastIndex) }) {
                Icon(Icons.Rounded.SkipNext, "Next")
            }
        }

        Spacer(Modifier.height(16.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2229)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                StatItem("Time", "${stats.time}s")
                StatItem("TPS", "${stats.tps}")
                StatItem("Peak TPS", "${stats.peakTps}")
                StatItem("Turns", "${stats.turns}")
                StatItem("Max Pause", "${stats.longestPause}s")
            }
        }

        Spacer(Modifier.weight(1f))

        Button(
            onClick = { vm.randomizeScramble(); vm.resetSolve() },
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            Icon(Icons.Rounded.Refresh, null)
            Spacer(Modifier.width(8.dp))
            Text("Next Solve")
        }
    }
}

@Composable
fun StatItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
    }
}

@Composable
fun CubeNetCanvas(state: ByteArray, modifier: Modifier = Modifier) {
    val offsets = mapOf(
        0 to (3 to 0), // U
        4 to (0 to 3), // L
        2 to (3 to 3), // F
        1 to (6 to 3), // R
        5 to (9 to 3), // B
        3 to (3 to 6)  // D
    )
    Canvas(modifier) {
        val cellSize = minOf(size.width / 12f, size.height / 9f)
        val xStart = (size.width - cellSize * 12f) / 2f
        val yStart = (size.height - cellSize * 9f) / 2f
        val gap = 2.dp.toPx()

        for (face in 0 until 6) {
            val (ox, oy) = offsets[face]!!
            for (r in 0..2) for (c in 0..2) {
                val colorIdx = state[face * 9 + r * 3 + c].toInt()
                drawRect(
                    color = StickerColors[colorIdx],
                    topLeft = Offset(xStart + (ox + c) * cellSize + gap / 2, yStart + (oy + r) * cellSize + gap / 2),
                    size = Size(cellSize - gap, cellSize - gap)
                )
            }
        }
    }
}
