package app.guitarlooper.ui.session

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.guitarlooper.audio.CaptureMode
import app.guitarlooper.audio.DeviceKind
import app.guitarlooper.audio.EchoStatus
import app.guitarlooper.data.TakeKind
import app.guitarlooper.domain.LoopMath
import app.guitarlooper.session.MessageAction
import app.guitarlooper.session.SessionController
import app.guitarlooper.session.SessionUiState
import app.guitarlooper.session.TakeUi
import app.guitarlooper.session.TransportStatus
import app.guitarlooper.ui.theme.ArmedAmber
import app.guitarlooper.ui.theme.RecordRed
import kotlin.math.roundToInt

private enum class MicAction { Backing, Take, Overdub, Calibrate }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionScreen(vm: SessionViewModel, onBack: () -> Unit) {
    val s by vm.state.collectAsStateWithLifecycle()
    val c = vm.controller
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var showSettings by rememberSaveable { mutableStateOf(false) }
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
                title = { Text("Session") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Practice Log")
                    }
                },
                actions = {
                    TextButton(onClick = { showSettings = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Filled.Settings, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Audio")
                    }
                },
            )
        },
        bottomBar = { TransportBar(s, c, ::withMic) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { StatusCard(s) }
            item {
                OutlinedTextField(
                    value = s.title,
                    onValueChange = c::setTitle,
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (s.hasBacking) {
                item {
                    WaveformView(
                        peaks = s.waveform, timeline = s.timelineFrames, sampleRate = s.sampleRate,
                        loopStart = s.loopStart, loopEnd = s.loopEnd, playhead = s.playhead, takes = s.takes,
                        locked = s.markersLocked, onSeek = c::seek, onRangeChange = { a, b -> c.setRange(a, b) },
                    )
                }
                item { MarkerControls(s, c) }
            }
            item {
                OutlinedTextField(
                    value = s.notes,
                    onValueChange = c::setNotes,
                    label = { Text("Session Notes") },
                    placeholder = { Text("What to practice next, e.g. “I rush the turnaround”") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (s.hasBacking) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Layers", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = c::undo, enabled = s.canUndo, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Undo")
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = c::redo, enabled = s.canRedo, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Redo")
                        }
                    }
                }
                item { BackingRow(s, c) }
                items(s.takes, key = { it.id }) { t -> TakeRow(t, s, c) }
                if (s.takes.isEmpty()) {
                    item {
                        Text(
                            "No takes yet. Tap Record Take to improvise over the loop, or Overdub to add a layer you hear along with everything else.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (showSettings) {
        AudioSettingsSheet(s, c, onMeasure = { withMic(MicAction.Calibrate) }, onDismiss = { showSettings = false })
    }
}

private fun runMic(c: SessionController, action: MicAction) = when (action) {
    MicAction.Backing -> c.recordBacking()
    MicAction.Take -> c.recordTake()
    MicAction.Overdub -> c.overdub()
    MicAction.Calibrate -> c.measureLatency()
}

@Composable
private fun StatusCard(s: SessionUiState) {
    val color = when (s.status) {
        TransportStatus.RecordingBacking, TransportStatus.RecordingTake -> RecordRed
        TransportStatus.Armed -> ArmedAmber
        else -> MaterialTheme.colorScheme.onSurface
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val headline = when {
                s.status == TransportStatus.Armed && s.preparingMic -> "Armed · opening microphone…"
                s.status == TransportStatus.Armed && s.countdownMs != null ->
                    "Armed · starts in ${"%.1f".format(s.countdownMs / 1000.0)} s"
                s.status == TransportStatus.RecordingTake && s.captureMode == CaptureMode.Overdub -> "Recording Take (overdub)"
                s.status == TransportStatus.RecordingBacking && s.preparingMic -> "Opening microphone…"
                else -> s.status.label
            }
            Text(
                headline,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            val sr = s.sampleRate
            when {
                s.status == TransportStatus.RecordingBacking ->
                    Text("Recorded ${LoopMath.formatTime(s.recordedBackingFrames, sr)} · tap Finish Backing to close the loop")
                s.hasBacking -> {
                    Text("Position ${LoopMath.formatTime(s.playhead, sr)}  ·  Loop ${LoopMath.formatTime(s.loopEnd - s.loopStart, sr)}")
                    Text(
                        "A ${LoopMath.formatTime(s.loopStart, sr)} – B ${LoopMath.formatTime(s.loopEnd, sr)} of ${LoopMath.formatTime(s.timelineFrames, sr)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                else -> Text("Tap Record Backing and play a chord progression. No setup needed.")
            }
            if (s.inputOpen) LevelMeter("Mic", s.inputLevel)
            Text(
                "Output: ${s.route.outputName}" + if (s.inputOpen) " · Input: ${s.route.inputName}" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (s.route.outputKind == DeviceKind.BuiltInSpeaker) {
                Text(
                    "Speaker sound may leak into takes. Keep the backing quieter than your guitar, or use USB-C headphones.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (s.route.outputKind == DeviceKind.Bluetooth) {
                Text(
                    "Bluetooth adds delay (often 100–300 ms). Set a recording offset in Audio settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ArmedAmber,
                )
            }
            s.banner?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val saveText = when {
                s.saveFailed -> "Some changes are not saved yet."
                s.pendingSaves > 0 -> "Saving…"
                else -> null
            }
            saveText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = if (s.saveFailed) MaterialTheme.colorScheme.error else Color.Unspecified)
            }
        }
    }
}

@Composable
private fun LevelMeter(label: String, level: Float) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(40.dp))
        Box(
            Modifier.weight(1f).height(8.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp))
                .semantics { contentDescription = "$label level ${(level * 100).roundToInt()} percent" },
        ) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(level.coerceIn(0f, 1f))
                    .background(if (level > 0.9f) RecordRed else MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)),
            )
        }
    }
}

@Composable
private fun MarkerControls(s: SessionUiState, c: SessionController) {
    val enabled = !s.markersLocked
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (s.markersLocked) {
            Text("Markers are locked while armed or recording.", style = MaterialTheme.typography.bodySmall)
        }
        MarkerRow(
            label = "A", time = LoopMath.formatTime(s.loopStart, s.sampleRate), enabled = enabled,
            onMinus = { c.nudgeLoopStart(-LoopMath.NUDGE_MS) }, onPlus = { c.nudgeLoopStart(LoopMath.NUDGE_MS) },
            onSet = c::setLoopStartAtPlayhead,
        )
        MarkerRow(
            label = "B", time = LoopMath.formatTime(s.loopEnd, s.sampleRate), enabled = enabled,
            onMinus = { c.nudgeLoopEnd(-LoopMath.NUDGE_MS) }, onPlus = { c.nudgeLoopEnd(LoopMath.NUDGE_MS) },
            onSet = c::setLoopEndAtPlayhead,
        )
        OutlinedButton(onClick = c::fullLoop, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("Full Loop")
        }
    }
}

@Composable
private fun MarkerRow(
    label: String,
    time: String,
    enabled: Boolean,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onSet: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("$label $time", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        OutlinedButton(
            onClick = onMinus, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp),
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Move $label 10 milliseconds earlier" },
        ) { Text("−10 ms") }
        OutlinedButton(
            onClick = onPlus, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp),
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Move $label 10 milliseconds later" },
        ) { Text("+10 ms") }
        FilledTonalButton(
            onClick = onSet, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("Set $label") }
    }
}

@Composable
private fun OnOffSwitch(name: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.semantics {
                contentDescription = name
                stateDescription = if (checked) "On" else "Off"
            },
        )
        Spacer(Modifier.width(6.dp))
        Text(if (checked) "On" else "Off", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(28.dp))
    }
}

@Composable
private fun VolumeSlider(name: String, gain: Float, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Volume ${(gain * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(96.dp))
        Slider(
            value = gain,
            onValueChange = onChange,
            valueRange = 0f..2f,
            modifier = Modifier.weight(1f).semantics { contentDescription = "$name volume" },
        )
    }
}

@Composable
private fun BackingRow(s: SessionUiState, c: SessionController) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OnOffSwitch("Backing", s.backingEnabled, true, c::setBackingEnabled)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Backing", style = MaterialTheme.typography.titleSmall)
                    Text(LoopMath.formatTime(s.timelineFrames, s.sampleRate), style = MaterialTheme.typography.bodySmall)
                }
            }
            VolumeSlider("Backing", s.backingGain, c::setBackingGain)
            s.backingSaveError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = c::retrySaves, modifier = Modifier.heightIn(min = 48.dp)) { Text("Retry") }
            }
        }
    }
}

@Composable
private fun TakeRow(t: TakeUi, s: SessionUiState, c: SessionController) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var notesOpen by rememberSaveable(t.id) { mutableStateOf(false) }
    val sr = s.sampleRate
    val switchesLocked = s.status == TransportStatus.RecordingTake && s.captureMode == CaptureMode.Take

    Card {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OnOffSwitch(t.name, t.enabled, !switchesLocked && !t.missingAudio) { c.setTakeEnabled(t.id, it) }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val kind = if (t.kind == TakeKind.Overdub) " · Overdub" else ""
                    Text(
                        "${LoopMath.formatTimestamp(t.createdAt)}$kind",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "${LoopMath.formatTime(t.startFrame, sr)}–${LoopMath.formatTime(t.startFrame + t.frameCount, sr)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                FilledTonalButton(
                    onClick = { c.only(t.id) },
                    enabled = !switchesLocked && !t.missingAudio,
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Only ${t.name}" },
                ) { Text("Only") }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options for ${t.name}")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text("Notes") }, onClick = { menu = false; notesOpen = true })
                        DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; confirmDelete = true })
                    }
                }
            }
            VolumeSlider(t.name, t.gain) { c.setTakeGain(t.id, it) }
            if (t.outsideSelection) {
                Text("Outside the A–B selection: silent in this loop.", style = MaterialTheme.typography.bodySmall, color = ArmedAmber)
            }
            if (t.missingAudio) {
                Text("Audio file missing or unreadable.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (!t.saved && t.saveError == null) Text("Saving…", style = MaterialTheme.typography.bodySmall)
            t.saveError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = c::retrySaves, modifier = Modifier.heightIn(min = 48.dp)) { Text("Retry") }
            }
            if (notesOpen || t.notes.isNotEmpty()) {
                OutlinedTextField(
                    value = t.notes,
                    onValueChange = { c.setTakeNotes(t.id, it) },
                    label = { Text("Notes") },
                    placeholder = { Text("e.g. “Better space after the first phrase”") },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                TextButton(onClick = { notesOpen = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Notes") }
            }
        }
    }

    if (renaming) {
        var text by rememberSaveable(t.id) { mutableStateOf(t.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename take") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                TextButton(onClick = {
                    c.setTakeName(t.id, text.trim().ifEmpty { t.name })
                    renaming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${t.name}?") },
            text = { Text("The recording and its notes will be permanently deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    c.deleteTake(t.id)
                    confirmDelete = false
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TransportBar(s: SessionUiState, c: SessionController, withMic: (MicAction) -> Unit) {
    Surface(tonalElevation = 3.dp, shadowElevation = 8.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            val big = Modifier.heightIn(min = 56.dp)
            val busy = s.loading || !s.outputOpen
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    s.status == TransportStatus.RecordingBacking -> {
                        Button(
                            onClick = c::finishBacking,
                            enabled = !s.preparingMic,
                            colors = ButtonDefaults.buttonColors(containerColor = RecordRed, contentColor = Color.White),
                            modifier = big.weight(2f),
                        ) { Text("Finish Backing") }
                        OutlinedButton(onClick = c::cancel, modifier = big.weight(1f)) { Text("Cancel") }
                    }
                    !s.hasBacking -> {
                        Button(
                            onClick = { withMic(MicAction.Backing) },
                            enabled = !busy && s.status == TransportStatus.Ready,
                            modifier = big.fillMaxWidth(),
                        ) { Text("Record Backing") }
                    }
                    s.status == TransportStatus.Armed -> {
                        OutlinedButton(onClick = c::stop, modifier = big.weight(1f)) { Text("Stop") }
                        Button(
                            onClick = c::cancel,
                            colors = ButtonDefaults.buttonColors(containerColor = ArmedAmber, contentColor = Color.Black),
                            modifier = big.weight(2f),
                        ) { Text("Cancel") }
                    }
                    s.status == TransportStatus.RecordingTake -> {
                        OutlinedButton(onClick = c::stop, modifier = big.weight(1f)) { Text("Stop") }
                        Button(
                            onClick = c::finishEarly,
                            colors = ButtonDefaults.buttonColors(containerColor = RecordRed, contentColor = Color.White),
                            modifier = big.weight(1.4f),
                        ) { Text("Finish Early") }
                        OutlinedButton(onClick = c::cancel, modifier = big.weight(1f)) { Text("Cancel") }
                    }
                    else -> {
                        if (s.playing) {
                            OutlinedButton(onClick = c::stop, modifier = big.weight(1f)) { Text("Stop") }
                        } else {
                            OutlinedButton(onClick = c::play, enabled = !busy, modifier = big.weight(1f)) { Text("Play") }
                        }
                        Button(
                            onClick = { withMic(MicAction.Take) },
                            enabled = !busy,
                            modifier = big.weight(1.5f),
                        ) { Text("Record Take") }
                        FilledTonalButton(
                            onClick = { withMic(MicAction.Overdub) },
                            enabled = !busy,
                            modifier = big.weight(1.2f),
                        ) { Text("Overdub") }
                    }
                }
            }
        }
    }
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
                Text(
                    "Speaker sound can leak into the microphone. This app never plays your live mic through the speaker, and it cannot fully separate guitar from backing.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item { HorizontalDivider() }
            item { Text("Microphone", style = MaterialTheme.typography.titleMedium) }
            item {
                InputChoice("Automatic (built-in mic when available)", s.selectedInputId == 0) { c.selectInput(0) }
            }
            items(s.inputOptions, key = { it.deviceId }) { o ->
                InputChoice(o.label, s.selectedInputId == o.deviceId) { c.selectInput(o.deviceId) }
            }
            item {
                Text(
                    "With USB-C headphones, choose the built-in mic so your guitar is picked up by the phone. Some phones route every input to the headset; that depends on the device.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item { HorizontalDivider() }
            item { Text("Recording offset", style = MaterialTheme.typography.titleMedium) }
            item {
                val auto = s.autoLatencyMs
                Text(
                    when {
                        auto == null -> "Device latency is measured when you record a take."
                        s.autoLatencyReported -> "Device-reported round-trip latency: ${auto.roundToInt()} ms (corrected automatically)."
                        else -> "The device did not report latency; estimated ${auto.roundToInt()} ms from buffer sizes."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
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
                    "Positive values move late recordings earlier. Changes apply to new recordings only; existing takes are never shifted.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                FilledTonalButton(
                    onClick = onMeasure,
                    enabled = !s.calibrating && !s.isCapturing && s.status != TransportStatus.RecordingBacking && s.outputOpen,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(if (s.calibrating) "Measuring…" else "Measure latency (plays clicks)") }
                Text(
                    "Plays six clicks through the speaker and listens with the mic, then sets the offset for this route. " +
                        "Works with the built-in speaker; with headphones, adjust by ear.",
                    style = MaterialTheme.typography.bodySmall,
                )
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
                                s.inputOpen -> "Current recording: ${s.echoStatus.label}."
                                else -> "Off by default because it can change guitar tone. Applies to the next recording."
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (s.inputOpen && s.echoRequested && s.echoStatus == EchoStatus.Unavailable) {
                            Text("Requested, but the active capture path does not support it.", style = MaterialTheme.typography.bodySmall, color = ArmedAmber)
                        }
                    }
                    Switch(
                        checked = s.echoRequested,
                        onCheckedChange = c::setEchoCancellation,
                        enabled = s.echoSupported,
                        modifier = Modifier.semantics { contentDescription = "Echo cancellation" },
                    )
                }
            }
            if (s.route.outputKind == DeviceKind.Bluetooth) {
                item {
                    Text(
                        "Bluetooth output is delayed. Record a short test take and adjust the offset until it lines up.",
                        color = ArmedAmber,
                    )
                }
            }
        }
    }
}

@Composable
private fun InputChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, modifier = Modifier.padding(start = 4.dp))
    }
}
