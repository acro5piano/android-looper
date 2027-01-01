package app.looper.ui.session

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.looper.audio.DeviceKind
import app.looper.audio.EchoStatus
import app.looper.domain.LoopMath
import app.looper.session.MessageAction
import app.looper.session.SessionController
import app.looper.session.SessionUiState
import app.looper.session.TakeUi
import app.looper.session.TransportStatus
import app.looper.ui.theme.ArmedAmber
import app.looper.ui.theme.RecordRed
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

private enum class MicAction { Backing, Overdub, Calibrate }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(vm: SessionViewModel, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val c = vm.controller
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var pendingMic by remember { mutableStateOf<MicAction?>(null) }

    val view = LocalView.current
    DisposableEffect(s.keepScreenOn) {
        view.keepScreenOn = s.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { c.onBackground() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { c.onForeground() }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingMic
        pendingMic = null
        if (granted) {
            action?.let { runMic(c, it) }
        } else {
            val activity = context as? Activity
            val permanently = activity != null &&
                !activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            c.micPermissionDenied(permanently)
        }
    }
    fun withMic(action: MicAction) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            runMic(c, action)
        } else {
            pendingMic = action
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val head = s.messages.firstOrNull()
    LaunchedEffect(head?.id) {
        val m = head ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(
            m.text,
            actionLabel = m.action?.label,
            withDismissAction = m.action == null,
            duration = if (m.action != null) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        if (r == SnackbarResult.ActionPerformed) {
            when (m.action) {
                MessageAction.OpenAppSettings -> context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                MessageAction.RetrySave -> c.retrySaves()
                MessageAction.RecordBackingAgain -> withMic(MicAction.Backing)
                null -> Unit
            }
        }
        c.consumeMessage(m.id)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        s.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClickLabel = "Rename") { renaming = true },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    val scope = rememberCoroutineScope()
                    IconButton(
                        onClick = {
                            scope.launch { vm.exportForShare()?.let { shareAudio(context, it) } }
                        },
                        enabled = s.hasBacking && !s.isCapturing && s.status != TransportStatus.RecordingBacking,
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = "Share audio")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Audio settings")
                    }
                },
            )
        },
        bottomBar = { TransportBar(s, c, ::withMic) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Nothing is shown until the session is loaded, then everything fades in at once,
        // so the layout never jumps while the screen slides in.
        val shown by animateFloatAsState(if (s.loading) 0f else 1f, tween(150), label = "loaded")
        LazyColumn(
            modifier = Modifier.alpha(shown),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
        ) {
            s.banner?.let {
                item {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            }
            if (s.hasBacking) {
                item {
                    WaveformView(
                        peaks = s.waveform, timeline = s.timelineFrames, sampleRate = s.sampleRate,
                        loopStart = s.loopStart, loopEnd = s.loopEnd, playhead = s.playhead,
                        locked = s.markersLocked, onSeek = c::seek, onRangeChange = { a, b -> c.setRange(a, b) },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                if (s.loopStart > 0 || s.loopEnd < s.timelineFrames) {
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = c::fullLoop, enabled = !s.markersLocked) { Text("Full loop") }
                        }
                    }
                }
                item { FirstLayerRow(s, c) }
                items(s.takes, key = { it.id }) { t -> TakeRow(t, c) }
            }
        }
    }

    if (renaming) {
        var text by rememberSaveable { mutableStateOf(s.title) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    c.setTitle(text.trim())
                    renaming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (showSettings) {
        AudioSettingsSheet(s, c, onMeasure = { withMic(MicAction.Calibrate) }, onDismiss = { showSettings = false })
    }
}

/** Opens the share sheet for a WAV file in the FileProvider's "shared" cache folder. */
private fun shareAudio(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("audio/wav")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    context.startActivity(Intent.createChooser(send, null))
}

private fun runMic(c: SessionController, action: MicAction) = when (action) {
    MicAction.Backing -> c.recordBacking()
    MicAction.Overdub -> c.overdub()
    MicAction.Calibrate -> c.measureLatency()
}

/**
 * The recording that set the loop length. It looks and behaves like any other layer,
 * except that it can only be deleted once it is the last one.
 */
@Composable
private fun FirstLayerRow(s: SessionUiState, c: SessionController) {
    LayerRow(
        name = s.backingName, enabled = s.backingEnabled, toggleable = true, gain = s.backingGain,
        warning = s.backingSaveError?.let { "Not saved" },
        onToggle = c::setBackingEnabled, onGain = c::setBackingGain, onRename = c::setBackingName,
        onDelete = if (s.takes.isEmpty() && !s.isCapturing) c::deleteBacking else null,
    )
}

@Composable
private fun TakeRow(t: TakeUi, c: SessionController) {
    val warning = when {
        t.missingAudio -> "Audio missing"
        t.saveError != null -> "Not saved"
        t.outsideSelection -> "Outside the loop"
        else -> null
    }
    LayerRow(
        name = t.name, enabled = t.enabled, toggleable = !t.missingAudio, gain = t.gain, warning = warning,
        onToggle = { c.setTakeEnabled(t.id, it) }, onGain = { c.setTakeGain(t.id, it) },
        onRename = { c.setTakeName(t.id, it) }, onDelete = { c.deleteTake(t.id) },
    )
}

/** One layer: name, on/off switch, and a menu with volume, rename and delete. */
@Composable
private fun LayerRow(
    name: String,
    enabled: Boolean,
    toggleable: Boolean,
    gain: Float,
    warning: String?,
    onToggle: (Boolean) -> Unit,
    onGain: (Float) -> Unit,
    onRename: (String) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    var volume by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    ListItem(
        supportingContent = warning?.let { { Text(it, color = ArmedAmber) } },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggle,
                    enabled = toggleable,
                    modifier = Modifier.semantics { contentDescription = name },
                )
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options for $name")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Volume") }, onClick = { menu = false; volume = true })
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                        if (onDelete != null) {
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; confirmDelete = true })
                        }
                    }
                }
            }
        },
        modifier = Modifier.clickable(enabled = toggleable, onClickLabel = if (enabled) "Mute" else "Unmute") { onToggle(!enabled) },
    ) {
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

    if (volume) {
        var g by remember { mutableFloatStateOf(gain) }
        AlertDialog(
            onDismissRequest = { volume = false },
            title = { Text("$name volume") },
            text = {
                Column {
                    Text("${(g * 100).roundToInt()}%")
                    Slider(
                        value = g,
                        onValueChange = {
                            g = it
                            onGain(it)
                        },
                        valueRange = 0f..2f,
                        modifier = Modifier.semantics { contentDescription = "$name volume" },
                    )
                }
            },
            confirmButton = { TextButton(onClick = { volume = false }) { Text("Done") } },
        )
    }
    if (renaming) {
        var text by rememberSaveable { mutableStateOf(name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    onRename(text.trim().ifEmpty { name })
                    renaming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (confirmDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete $name?") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete()
                    confirmDelete = false
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TransportBar(s: SessionUiState, c: SessionController, withMic: (MicAction) -> Unit) {
    val shown by animateFloatAsState(if (s.loading) 0f else 1f, tween(150), label = "loaded")
    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 8.dp, bottom = 12.dp).alpha(shown),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val sr = s.sampleRate
            val status = when {
                s.preparingMic -> "Opening mic…"
                s.status == TransportStatus.RecordingBacking -> "Recording  ${LoopMath.formatClock(s.recordedBackingFrames, sr)}"
                s.status == TransportStatus.Armed && s.countdownMs != null ->
                    "Starts in ${"%.1f".format(s.countdownMs / 1000.0)} s"
                s.status == TransportStatus.Overdubbing -> if (s.overdubPass > 1) "Overdubbing  ·  pass ${s.overdubPass}" else "Overdubbing"
                s.hasBacking -> "${LoopMath.formatClock(s.playhead, sr)}  /  ${LoopMath.formatClock(s.loopEnd - s.loopStart, sr)}" +
                    if (s.songPasses > 1) "  ·  ${s.songPass}/${s.songPasses}" else ""
                else -> "Tap Record and play"
            }
            val recording = s.status == TransportStatus.RecordingBacking || s.status == TransportStatus.Overdubbing
            Text(
                status,
                style = MaterialTheme.typography.titleMedium,
                color = when {
                    recording -> RecordRed
                    s.status == TransportStatus.Armed -> ArmedAmber
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.Top) {
                // Enabled while the output stream is still opening; Play then starts once it is ready.
                val ready = !s.loading && (s.outputOpen || s.status == TransportStatus.Loading)
                when {
                    s.status == TransportStatus.RecordingBacking -> {
                        RoundButton("Cancel", onClick = c::cancel, secondary = true) { Icon(Icons.Filled.Close, null) }
                        RoundButton("Done", onClick = c::finishBacking, enabled = !s.preparingMic, color = RecordRed) {
                            Icon(Icons.Filled.Check, null, Modifier.size(36.dp))
                        }
                    }
                    !s.hasBacking -> {
                        RoundButton(
                            "Record", onClick = { withMic(MicAction.Backing) },
                            enabled = ready && s.status == TransportStatus.Ready, color = RecordRed,
                        ) { RecordDot() }
                    }
                    s.status == TransportStatus.Armed -> {
                        RoundButton("Cancel", onClick = c::cancel, secondary = true) { Icon(Icons.Filled.Close, null) }
                    }
                    s.status == TransportStatus.Overdubbing -> {
                        RoundButton("Cancel", onClick = c::cancel, secondary = true) { Icon(Icons.Filled.Close, null) }
                        RoundButton("Done", onClick = c::finishEarly, color = RecordRed) {
                            Icon(Icons.Filled.Check, null, Modifier.size(36.dp))
                        }
                    }
                    else -> {
                        if (s.playing) {
                            RoundButton("Stop", onClick = c::stop, secondary = true) { StopSquare() }
                        } else {
                            RoundButton("Play", onClick = c::play, enabled = ready, secondary = true) {
                                Icon(Icons.Filled.PlayArrow, null, Modifier.size(36.dp))
                            }
                        }
                        RoundButton("Record", onClick = { withMic(MicAction.Overdub) }, enabled = ready, color = RecordRed) {
                            RecordDot()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    secondary: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary,
    icon: @Composable () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            enabled = enabled,
            colors = if (secondary) {
                IconButtonDefaults.filledTonalIconButtonColors()
            } else {
                IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White)
            },
            modifier = Modifier.size(72.dp).semantics { contentDescription = label },
        ) { icon() }
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun RecordDot() {
    Box(Modifier.size(24.dp).background(Color.White, CircleShape))
}

@Composable
private fun StopSquare() {
    Box(Modifier.size(22.dp).background(MaterialTheme.colorScheme.onSecondaryContainer, RoundedCornerShape(3.dp)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioSettingsSheet(s: SessionUiState, c: SessionController, onMeasure: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Text("Audio", style = MaterialTheme.typography.titleLarge) }
            item {
                Text("Output: ${s.route.outputName}")
                Text("Input: " + if (s.inputOpen) s.route.inputName else "opens when you record")
                if (s.route.outputKind == DeviceKind.BuiltInSpeaker) {
                    Text(
                        "Speaker sound leaks into the mic. Keep the playback quieter than your instrument, or use USB-C headphones.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (s.route.outputKind == DeviceKind.Bluetooth) {
                    Text(
                        "Bluetooth adds delay (often 100–300 ms). Record a short test overdub and adjust the offset below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ArmedAmber,
                    )
                }
            }
            item { HorizontalDivider() }
            item { Text("Microphone", style = MaterialTheme.typography.titleMedium) }
            item {
                InputChoice("Automatic (built-in mic when available)", s.selectedInputId == 0) { c.selectInput(0) }
            }
            items(s.inputOptions, key = { it.deviceId }) { o ->
                InputChoice(o.label, s.selectedInputId == o.deviceId) { c.selectInput(o.deviceId) }
            }
            item { HorizontalDivider() }
            item { Text("Recording offset", style = MaterialTheme.typography.titleMedium) }
            item {
                val auto = s.autoLatencyMs
                if (auto != null) {
                    Text(
                        if (s.autoLatencyReported) {
                            "Device-reported latency: ${auto.roundToInt()} ms (corrected automatically)."
                        } else {
                            "Estimated latency: ${auto.roundToInt()} ms (corrected automatically)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("Extra correction for ${s.offsetRouteLabel}:", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "${if (s.offsetMs > 0) "+" else ""}${s.offsetMs} ms",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(-10, -1, 1, 10).forEach { d ->
                        OutlinedButton(
                            onClick = { c.setOffsetMs(s.offsetMs + d) },
                            contentPadding = PaddingValues(horizontal = 10.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(if (d > 0) "+$d" else "−${-d}") }
                    }
                    TextButton(onClick = { c.setOffsetMs(0) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reset") }
                }
                Text(
                    "Positive values move late recordings earlier. Applies to new recordings only.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                FilledTonalButton(
                    onClick = onMeasure,
                    enabled = !s.calibrating && !s.isCapturing && s.status != TransportStatus.RecordingBacking && s.outputOpen,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(if (s.calibrating) "Measuring…" else "Measure latency (plays clicks)") }
                s.calibrationText?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
            item { HorizontalDivider() }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Echo cancellation", style = MaterialTheme.typography.titleMedium)
                        Text(
                            when {
                                !s.echoSupported -> "Not available on this device."
                                s.inputOpen && s.echoRequested && s.echoStatus == EchoStatus.Unavailable ->
                                    "Requested, but the current mic does not support it."
                                s.inputOpen -> "Current recording: ${s.echoStatus.label}."
                                else -> "Off by default: it can change your tone."
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = s.echoRequested,
                        onCheckedChange = c::setEchoCancellation,
                        enabled = s.echoSupported,
                        modifier = Modifier.semantics { contentDescription = "Echo cancellation" },
                    )
                }
            }
        }
    }
}

@Composable
private fun InputChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, modifier = Modifier.padding(start = 4.dp))
    }
}
