package app.rawgrade

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val incoming = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) incoming.value = uriFrom(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { App(incoming) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        uriFrom(intent)?.let { incoming.value = it }
    }

    private fun uriFrom(i: Intent?): Uri? = when (i?.action) {
        Intent.ACTION_VIEW, Intent.ACTION_EDIT -> i.data
        Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                              else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
        else -> null
    }
}

class EditorVm(app: Application) : AndroidViewModel(app) {
    var handle = 0L; private set
    var source by mutableStateOf<Uri?>(null); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null)
    var status by mutableStateOf<String?>(null)
    var exporting by mutableStateOf(false); private set
    var meta by mutableStateOf(JSONObject()); private set
    var proxy by mutableStateOf<Triple<java.nio.ByteBuffer, Int, Int>?>(null); private set
    val params = mutableStateListOf(*Array(P.COUNT) { 0f })
    var hist by mutableStateOf(IntArray(768)); private set

    private val histReq = Channel<FloatArray>(Channel.CONFLATED)   // latest value wins

    init {
        viewModelScope.launch(Dispatchers.Default) {
            for (p in histReq) {
                val h = handle
                if (h == 0L) continue
                val out = IntArray(768)
                Native.histogram(h, p, out)
                withContext(Dispatchers.Main) { if (h == handle) hist = out }
            }
        }
    }

    fun paramArray() = params.toFloatArray()

    fun open(uri: Uri) {
        if (loading) return
        loading = true; error = null
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val h = withContext(Dispatchers.IO) {
                    ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { Native.open(it.fd, 2560) }
                }
                closeCurrent()
                handle = h
                source = uri
                val m = JSONObject(Native.meta(h))
                meta = m
                val sz = Native.proxySize(h)
                proxy = Triple(Native.proxyPixels(h), sz[0], sz[1])
                val p = FloatArray(P.COUNT)
                loadRecipe(ctx, uri, p)
                // auto exposure from the proxy; DNG BaselineExposure is the camera's own hint
                p[P.BASE_EV] = Native.autoEv(h)
                for (i in p.indices) params[i] = p[i]
                histReq.trySend(p)
            } catch (e: Throwable) {
                error = "Could not open: ${e.message}"
            } finally {
                loading = false
            }
        }
    }

    fun set(i: Int, v: Float) {
        params[i] = v
        histReq.trySend(paramArray())
        source?.let { saveRecipe(getApplication(), it, paramArray()) }
    }

    fun reset() { for (s in SLIDERS) params[s.index] = 0f; set(P.EV, 0f) }

    fun applyPreset(v: FloatArray) {
        for (s in SLIDERS) params[s.index] = v[s.index].coerceIn(s.min, s.max)
        set(P.EV, params[P.EV])
    }

    fun export() {
        val h = handle; val src = source ?: return
        if (exporting) return
        exporting = true
        val p = paramArray(); val m = meta.toString()
        viewModelScope.launch {
            status = try {
                "Saved " + withContext(Dispatchers.Default) { exportJpeg(getApplication(), h, src, p, m) }
            } catch (e: Throwable) { "Export failed: ${e.message}" }
            exporting = false
        }
    }

    fun closeImage() { closeCurrent(); source = null; proxy = null }

    private fun closeCurrent() {
        val h = handle
        handle = 0
        if (h != 0L) Native.close(h)
    }

    override fun onCleared() { closeCurrent() }
}

@Composable
fun App(incoming: MutableState<Uri?>) {
    val vm: EditorVm = viewModel()
    LaunchedEffect(incoming.value) { incoming.value?.let { vm.open(it); incoming.value = null } }
    if (vm.source != null && vm.proxy != null) Editor(vm) else Gallery(vm)
    if (vm.loading) Box(Modifier.fillMaxSize().background(Color(0x99000000)), Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(); Spacer(Modifier.height(12.dp)); Text("Decoding RAW…", color = Color.White)
        }
    }
}

@Composable
fun Gallery(vm: EditorVm) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("app", 0) }
    var tree by remember { mutableStateOf(prefs.getString("tree", null)?.let(Uri::parse)) }
    var items by remember { mutableStateOf<List<RawItem>?>(null) }
    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("tree", u.toString()).apply()
            tree = u
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let(vm::open) }
    LaunchedEffect(tree) {
        items = null
        tree?.let { t -> items = withContext(Dispatchers.IO) { runCatching { listRaws(ctx, t) }.getOrDefault(emptyList()) } }
    }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("RawGrade", fontSize = 22.sp, color = Color.White, modifier = Modifier.weight(1f))
            TextButton(onClick = { pickFile.launch(arrayOf("*/*")) }) { Text("Open file") }
            TextButton(onClick = { pickTree.launch(tree) }) { Text(if (tree == null) "Choose folder" else "Folder") }
        }
        vm.error?.let { Text(it, color = Color(0xFFFF8A80), modifier = Modifier.padding(horizontal = 16.dp)) }
        when {
            tree == null -> Hint("Pick the folder your RAW files are in\n(e.g. DCIM/Camera or where you copy the Sony ARWs).")
            items == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            items!!.isEmpty() -> Hint("No .ARW / .DNG files in this folder.")
            else -> LazyVerticalGrid(GridCells.Adaptive(120.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(4.dp)) {
                items(items!!, key = { it.uri.toString() }) { Thumb(it) { vm.open(it.uri) } }
            }
        }
    }
}

@Composable
private fun Hint(t: String) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
    Text(t, color = Color.Gray)
}

@Composable
private fun Thumb(item: RawItem, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, item.uri) { value = withContext(Dispatchers.IO) { loadThumb(ctx, item.uri) } }
    Box(Modifier.padding(2.dp).aspectRatio(1f).background(Color(0xFF1C1C1E)).clickable(onClick = onClick)) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Text(item.name, fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0x88000000)).padding(4.dp, 2.dp))
    }
}

@Composable
fun Editor(vm: EditorVm) {
    BackHandler { vm.closeImage() }
    var before by remember { mutableStateOf(false) }
    var surface by remember { mutableStateOf<GradeSurface?>(null) }
    var showPresets by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SliderDef?>(null) }
    val proxy = vm.proxy!!
    if (showPresets) PresetsDialog(vm) { showPresets = false }
    editing?.let { sd -> ValueDialog(sd, vm.params[sd.index], { vm.set(sd.index, it) }) { editing = null } }

    LaunchedEffect(surface, proxy) { surface?.setImage(proxy.first, proxy.second, proxy.third) }
    val p = vm.params.toList()
    LaunchedEffect(surface, p, before) {
        val arr = p.toFloatArray()
        if (before) { val b = FloatArray(P.COUNT); b[P.BASE_EV] = arr[P.BASE_EV]; surface?.setParams(b) }
        else surface?.setParams(arr)
    }
    vm.status?.let { s -> LaunchedEffect(s) { kotlinx.coroutines.delay(3500); vm.status = null } }

    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = vm::closeImage) { Text("‹ Back") }
            Column(Modifier.weight(1f)) {
                val m = vm.meta
                Text(m.optString("model"), color = Color.White, fontSize = 14.sp, maxLines = 1)
                Text(exifLine(m), color = Color.Gray, fontSize = 11.sp, maxLines = 1)
            }
            TextButton(onClick = { showPresets = true }) { Text("Presets") }
            TextButton(onClick = vm::reset) { Text("Reset") }
            Button(onClick = vm::export, enabled = !vm.exporting) {
                if (vm.exporting) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Export")
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            AndroidView({ GradeSurface(it).also { s -> surface = s } }, Modifier.fillMaxSize()
                .pointerInput(surface) { surface?.let { s -> viewerGestures(s) { before = it } } })
            if (before) Text("BEFORE", color = Color.White, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color(0x88000000)).padding(6.dp, 2.dp))
            Histogram(vm.hist, Modifier.align(Alignment.TopEnd).padding(8.dp).size(150.dp, 64.dp))
            vm.status?.let {
                Text(it, color = Color.White, fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(8.dp).background(Color(0xCC222222)).padding(10.dp, 6.dp))
            }
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(16.dp, 4.dp)) {
            for (s in SLIDERS) {
                val v = vm.params[s.index]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.label, color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.width(88.dp)
                        .clickable { vm.set(s.index, 0f) })   // tap label = reset this slider
                    Slider(value = v, onValueChange = { vm.set(s.index, it) }, valueRange = s.min..s.max,
                        modifier = Modifier.weight(1f).height(32.dp))
                    Text(fmtValue(s, v), color = Color(0xFF9FC3FF), fontSize = 12.sp,
                        modifier = Modifier.width(52.dp).clickable { editing = s }   // tap value = type it
                            .padding(vertical = 6.dp))
                }
            }
        }
    }
}

private fun exifLine(m: JSONObject): String {
    val parts = ArrayList<String>()
    m.optDouble("shutter").takeIf { it > 0 }?.let { parts += if (it < 1) "1/${Math.round(1 / it)}s" else "%.1fs".format(it) }
    m.optDouble("aperture").takeIf { it > 0 }?.let { parts += "f/%.1f".format(it) }
    m.optDouble("iso").takeIf { it > 0 }?.let { parts += "ISO ${it.toInt()}" }
    m.optDouble("focal").takeIf { it > 0 }?.let { parts += "${it.toInt()}mm" }
    return parts.joinToString("  ")
}

@Composable
private fun Histogram(bins: IntArray, modifier: Modifier) {
    Canvas(modifier.background(Color(0x88000000))) {
        var mx = 1
        for (c in 0 until 3) for (i in 1 until 255) mx = maxOf(mx, bins[c * 256 + i])   // ignore clipped ends for scale
        val cols = listOf(Color(0xAAFF5050), Color(0xAA50FF50), Color(0xAA5080FF))
        for (c in 0 until 3) {
            val path = Path().apply {
                moveTo(0f, size.height)
                for (i in 0 until 256) {
                    val y = size.height * (1f - minOf(1f, bins[c * 256 + i].toFloat() / mx))
                    lineTo(size.width * i / 255f, y)
                }
                lineTo(size.width, size.height); close()
            }
            drawPath(path, cols[c])
        }
    }
}

/**
 * Photo viewer gestures:
 *  - pinch = zoom (1-8x around fingers), drag = pan (when zoomed)
 *  - double-tap = 3x at the tap / back to fit
 *  - press and hold still = show the original (BEFORE) until release
 */
private suspend fun PointerInputScope.viewerGestures(s: GradeSurface, setBefore: (Boolean) -> Unit) {
    var lastTapUp = 0L
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val t0 = down.uptimeMillis
        val slop = viewConfiguration.touchSlop
        var travel = 0f; var moving = false; var multi = false; var showing = false
        var tUp = t0
        while (true) {
            val ev = withTimeoutOrNull(HOLD_MS) { awaitPointerEvent() }
            if (ev == null) {
                if (!moving && !multi && !showing) { showing = true; setBefore(true) }
                continue
            }
            val pressed = ev.changes.count { it.pressed }
            if (pressed == 0) { tUp = ev.changes.maxOf { it.uptimeMillis }; break }
            if (pressed > 1) {
                multi = true
                // second finger arrived late (after the hold kicked in): drop BEFORE, start pinching
                if (showing) { showing = false; setBefore(false); moving = true }
            }
            if (showing) continue
            val pan = ev.calculatePan(); val zoom = ev.calculateZoom()
            if (!moving) {
                travel += pan.getDistance()
                if (multi || travel > slop) moving = true
                else if (ev.changes.first().uptimeMillis - t0 > HOLD_MS) { showing = true; setBefore(true); continue }
            }
            if (moving) {
                // single-finger drag only pans when zoomed in; at fit it does nothing
                if (multi || s.zoomed) {
                    val c = ev.calculateCentroid(useCurrent = true)
                    s.transform(c.x, c.y, pan.x, pan.y, zoom)
                    ev.changes.forEach { it.consume() }
                }
            }
        }
        if (showing) setBefore(false)
        else if (!moving && !multi && tUp - t0 < HOLD_MS) {
            if (t0 - lastTapUp < DOUBLE_TAP_MS) { s.toggleZoom(down.position.x, down.position.y); lastTapUp = 0L }
            else lastTapUp = tUp
        }
    }
}

private const val HOLD_MS = 300L
private const val DOUBLE_TAP_MS = 300L

// ---------- value entry ----------

/** Display units: Exposure in EV stops, everything else -100..100. */
private fun fmtValue(s: SliderDef, v: Float) = if (s.index == P.EV) "%+.2f".format(v) else "%+.0f".format(v * 100)
private fun displayScale(s: SliderDef) = if (s.index == P.EV) 1f else 100f

@Composable
private fun ValueDialog(sd: SliderDef, current: Float, onSet: (Float) -> Unit, onDismiss: () -> Unit) {
    val k = displayScale(sd)
    val init = fmtValue(sd, current).removePrefix("+")
    var text by remember { mutableStateOf(TextFieldValue(init, TextRange(0, init.length))) }
    val parsed = text.text.trim().replace(',', '.').toFloatOrNull()
    val lo = sd.min * k; val hi = sd.max * k
    val fr = remember { FocusRequester() }
    val commit = { parsed?.let { onSet((it / k).coerceIn(sd.min, sd.max)) }; onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(sd.label) },
        text = {
            Column {
                OutlinedTextField(text, { text = it }, singleLine = true, isError = text.text.isNotBlank() && parsed == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { commit() }),
                    suffix = { if (sd.index == P.EV) Text("EV") },
                    modifier = Modifier.focusRequester(fr))
                Spacer(Modifier.height(6.dp))
                val note = if (parsed != null && (parsed < lo || parsed > hi)) "  — will be clamped" else ""
                Text("Range ${fmtRange(lo)} to ${fmtRange(hi)}$note", fontSize = 12.sp, color = Color.Gray)
            }
        },
        confirmButton = { TextButton(onClick = commit, enabled = parsed != null) { Text("Set") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { fr.requestFocus() }
}

private fun fmtRange(x: Float) = if (x == x.toInt().toFloat()) "%+d".format(x.toInt()) else "%+.2f".format(x)

// ---------- presets ----------

@Composable
private fun PresetsDialog(vm: EditorVm, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var presets by remember { mutableStateOf(loadPresets(ctx)) }
    var name by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    val clean = name.trim()
    val exists = clean in presets
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Presets") },
        text = {
            Column {
                Text("Save current settings as", fontSize = 13.sp, color = Color.Gray)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(name, { name = it.take(40) }, singleLine = true, placeholder = { Text("Preset name") },
                        modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Button(enabled = clean.isNotEmpty(), onClick = {
                        savePreset(ctx, clean, vm.paramArray()); presets = loadPresets(ctx)
                        vm.status = (if (exists) "Updated preset " else "Saved preset ") + "\"$clean\""; name = ""
                    }) { Text(if (exists) "Replace" else "Save") }
                }
                Spacer(Modifier.height(12.dp))
                if (presets.isEmpty()) Text("No presets yet.", color = Color.Gray, fontSize = 13.sp)
                else {
                    Text("Tap a preset to apply it", fontSize = 13.sp, color = Color.Gray)
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        listItems(presets.keys.toList(), key = { it }) { n ->
                            Row(Modifier.fillMaxWidth().clickable {
                                vm.applyPreset(presets.getValue(n)); vm.status = "Applied \"$n\""; onDismiss()
                            }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(n, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(presetSummary(presets.getValue(n)), color = Color.Gray, fontSize = 11.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(onClick = { confirmDelete = n }) { Text("Delete", color = Color(0xFFFF8A80)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
    confirmDelete?.let { n ->
        AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text("Delete \"$n\"?") },
            confirmButton = { TextButton(onClick = { deletePreset(ctx, n); presets = loadPresets(ctx); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } })
    }
}

private fun presetSummary(v: FloatArray): String =
    SLIDERS.filter { kotlin.math.abs(v[it.index]) > 1e-3f }.joinToString("  ") { "${it.label.take(4)} ${fmtValue(it, v[it.index])}" }
        .ifEmpty { "no changes" }
