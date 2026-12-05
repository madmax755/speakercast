package com.maxkendall.speakercast.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.maxkendall.speakercast.R
import com.maxkendall.speakercast.audio.Quality
import com.maxkendall.speakercast.cast.CastStatus
import com.maxkendall.speakercast.sonos.Speaker
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: UiState,
    message: String?,
    onMessageShown: () -> Unit,
    onMessageAction: () -> Unit,
    onCastClick: () -> Unit,
    onSelectSpeaker: (Speaker) -> Unit,
    onQualityChange: (Quality) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onRescan: () -> Unit,
    onAddByAddress: (String) -> Unit,
    onPreferWavChange: (Boolean) -> Unit,
    onCopyLog: () -> Unit,
    batteryOptimised: Boolean,
    onOpenBatterySettings: () -> Unit,
    onDismissError: () -> Unit,
    versionName: String,
    onOpenLink: (String) -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val active = state.status.isActive

    LaunchedEffect(message) {
        if (message != null) {
            val needsSettings = message == MainActivity.PERMISSION_SETTINGS_HINT
            val result = snackbar.showSnackbar(
                message = message,
                actionLabel = if (needsSettings) "Settings" else null,
                duration = if (needsSettings) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) onMessageAction()
            onMessageShown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = { showInfo = true }) {
                        Icon(painterResource(R.drawable.ic_info), contentDescription = "How it works")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(painterResource(R.drawable.ic_more), contentDescription = "More options")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Search again") },
                                onClick = { menuOpen = false; onRescan() },
                            )
                            DropdownMenuItem(
                                text = { Text("Add speaker by IP…") },
                                onClick = { menuOpen = false; showAddDialog = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Lossless as WAV (advanced)") },
                                enabled = !active,
                                trailingIcon = { Checkbox(checked = state.preferWav, onCheckedChange = null) },
                                onClick = { onPreferWavChange(!state.preferWav) },
                            )
                            if (batteryOptimised) {
                                DropdownMenuItem(
                                    text = { Text("Battery settings…") },
                                    onClick = { menuOpen = false; onOpenBatterySettings() },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Copy debug log") },
                                onClick = { menuOpen = false; onCopyLog() },
                            )
                            DropdownMenuItem(
                                text = { Text("About") },
                                onClick = { menuOpen = false; showAbout = true },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(12.dp))
            CastButton(state.status, enabled = active || state.selected != null, onClick = onCastClick)
            Spacer(Modifier.height(16.dp))
            StatusText(state, onDismissError)
            Spacer(Modifier.height(24.dp))

            Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                SpeakerPicker(state, enabled = !active, onSelect = onSelectSpeaker, onRescan = onRescan)
                QualityPicker(state, enabled = !active, onChange = onQualityChange)
                VolumeSlider(state, onVolumeChange)
                Text(
                    stringResource(R.string.explainer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showInfo) {
        ModalBottomSheet(onDismissRequest = { showInfo = false }) { InfoSheet() }
    }
    if (showAbout) {
        AboutDialog(versionName = versionName, onOpenLink = onOpenLink, onDismiss = { showAbout = false })
    }
    if (showAddDialog) {
        AddSpeakerDialog(
            onDismiss = { showAddDialog = false },
            onAdd = {
                showAddDialog = false
                onAddByAddress(it)
            },
        )
    }
}

@Composable
private fun CastButton(status: CastStatus, enabled: Boolean, onClick: () -> Unit) {
    val active = status.isActive
    val busy = status is CastStatus.Starting || status is CastStatus.Reconnecting
    val container by animateColorAsState(
        when {
            !enabled -> MaterialTheme.colorScheme.surfaceVariant
            active -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.primaryContainer
        },
        label = "castButton",
    )
    val content = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        active -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val description = if (active) "Stop casting" else "Start casting"
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(196.dp)) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.fillMaxSize(), strokeWidth = 5.dp)
        }
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            color = container,
            contentColor = content,
            tonalElevation = if (active) 6.dp else 2.dp,
            shadowElevation = if (enabled) 4.dp else 0.dp,
            modifier = Modifier
                .size(172.dp)
                .semantics { contentDescription = description },
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(
                    painterResource(if (active) R.drawable.ic_stop else R.drawable.ic_cast),
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (active) "Stop" else "Cast",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun StatusText(state: UiState, onDismissError: () -> Unit) {
    val status = state.status
    val (headline, detail) = when (status) {
        is CastStatus.Starting -> stringResource(R.string.status_starting, status.speaker) to null
        is CastStatus.Casting -> stringResource(R.string.status_casting, status.speaker) to
            "Play something on this phone. Sound arrives after a few seconds."
        is CastStatus.Reconnecting -> stringResource(R.string.status_reconnecting, status.speaker) to status.reason
        is CastStatus.Error -> "Casting stopped" to status.message
        is CastStatus.Idle -> when {
            !state.wifiConnected -> "Not on Wi-Fi" to "Connect to the same Wi-Fi as your Sonos speaker."
            state.selected == null && state.scanning -> "Looking for speakers…" to status.note
            state.selected == null && state.speakers.isEmpty() -> "No speakers found" to status.note
            state.selected == null -> "Choose a speaker" to status.note
            else -> "Ready" to (status.note ?: "Tap to play this phone's audio on ${state.selected?.name}.")
        }
    }
    val isError = status is CastStatus.Error
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Text(
            headline,
            style = MaterialTheme.typography.headlineSmall,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (detail != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (isError) {
            TextButton(onClick = onDismissError) { Text("OK") }
        }
    }
}

@Composable
private fun SectionLabel(text: String, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(32.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        trailing()
    }
}

@Composable
private fun SpeakerPicker(state: UiState, enabled: Boolean, onSelect: (Speaker) -> Unit, onRescan: () -> Unit) {
    Column {
        SectionLabel("Speaker") {
            if (state.scanning) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = onRescan, modifier = Modifier.size(32.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_refresh),
                        contentDescription = "Search again",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        OutlinedCard(Modifier.fillMaxWidth()) {
            if (state.speakers.isEmpty()) {
                Text(
                    when {
                        state.scanning -> "Searching your Wi-Fi…"
                        !state.wifiConnected -> "Connect to Wi-Fi to find your Sonos speaker."
                        else -> "No Sonos speakers found. Check that the phone is on the same Wi-Fi as the " +
                            "speaker, then search again — or add it by IP from the ⋮ menu."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            state.speakers.forEachIndexed { index, speaker ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                val selected = speaker.id == state.selected?.id
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { onSelect(speaker) },
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(speaker.name, style = MaterialTheme.typography.bodyLarge)
                        val subtitle = if (speaker.isGroup) "Group of ${speaker.memberIds.size} rooms" else speaker.model
                        if (subtitle != null) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Icon(
                        painterResource(R.drawable.ic_speaker),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 8.dp).size(20.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QualityPicker(state: UiState, enabled: Boolean, onChange: (Quality) -> Unit) {
    Column {
        SectionLabel("Quality")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val options = listOf(Quality.LOSSLESS to "Lossless", Quality.COMPATIBLE to "Compatible")
            options.forEachIndexed { index, (quality, label) ->
                SegmentedButton(
                    selected = state.quality == quality,
                    onClick = { onChange(quality) },
                    enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                ) { Text(label) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                !enabled -> "Stop casting to change quality."
                state.quality == Quality.COMPATIBLE -> "AAC 320 kbps, sent like an internet radio station. Use this if Lossless won't play."
                state.preferWav -> "Uncompressed WAV, 16-bit. Bit-perfect copy of the phone's audio."
                else -> "FLAC, 16-bit. Bit-perfect copy of the phone's audio. Recommended."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun VolumeSlider(state: UiState, onVolumeChange: (Int) -> Unit) {
    val volume = state.volume
    Column {
        SectionLabel(if (state.selected?.isGroup == true) "Group volume" else "Speaker volume")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(R.drawable.ic_volume),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Slider(
                value = (volume ?: 0).toFloat(),
                onValueChange = { onVolumeChange(it.roundToInt()) },
                valueRange = 0f..100f,
                enabled = volume != null,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = "Speaker volume" },
            )
            Spacer(Modifier.width(12.dp))
            Text(
                volume?.toString() ?: "–",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.End,
                modifier = Modifier.width(36.dp),
            )
        }
    }
}

@Composable
private fun InfoSheet() {
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("How Speakercast works", style = MaterialTheme.typography.titleLarge)
        InfoItem(
            "What it does",
            "Speakercast listens to the sound other apps play on this phone and sends it over your Wi-Fi " +
                "to the Sonos speaker you choose. Nothing is recorded, saved, or sent to the internet."
        )
        InfoItem(
            "There is a delay",
            "Sonos speakers buffer network streams, so sound comes out a few seconds late. That's fine for music, " +
                "podcasts and radio, but video will be out of sync with the picture."
        )
        InfoItem(
            "Phone volume",
            "The phone keeps playing through its own speaker too. Turn the phone's media volume down — " +
                "what's sent to the speaker normally stays at full level regardless — and use the speaker volume " +
                "slider instead. If the speaker goes quiet at zero on your phone, leave it one step above zero."
        )
        InfoItem(
            "Some apps can't be captured",
            "Android lets every app decide whether its audio may be captured. Protected (DRM) video apps " +
                "such as Netflix and some music apps opt out, and phone calls are never captured. Those " +
                "simply stay silent on the speaker. Many browsers, podcast, radio and video apps and most games work. " +
                "If an app has its own Sonos or Cast button, that is the better route for it."
        )
        InfoItem(
            "Why Android asks about screen recording",
            "Capturing app audio uses Android's screen-capture permission, so Android shows its recording " +
                "prompt and a status bar indicator. Speakercast only takes the audio; the screen is never recorded."
        )
        InfoItem(
            "If it stops in the background",
            "Some phones aggressively close background apps. Open \"Battery settings\" from the ⋮ menu " +
                "and set Speakercast to unrestricted / not optimised."
        )
        InfoItem(
            "If nothing plays",
            "Switch Quality to Compatible. Make sure the phone and the speaker are on the same network " +
                "(not a guest network) and that no VPN is blocking local devices."
        )
    }
}

@Composable
private fun InfoItem(title: String, body: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(2.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AddSpeakerDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add speaker by IP") },
        text = {
            Column {
                Text(
                    "You can find the address in the Sonos app under Settings › System › About My System.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { input -> address = input.filter { it.isDigit() || it == '.' }.take(15) },
                    label = { Text("IP address") },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onAdd(address) }),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(address) }, enabled = address.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private const val PRIVACY_URL = "https://speakercast.maxkendall.com/privacy"
private const val SOURCE_URL = "https://github.com/madmax755/speakercast"

@Composable
private fun AboutDialog(versionName: String, onOpenLink: (String) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.about_version, versionName), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.about_free), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.about_disclaimer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column {
                    TextButton(onClick = { onOpenLink(PRIVACY_URL) }) { Text(stringResource(R.string.about_privacy)) }
                    TextButton(onClick = { onOpenLink(SOURCE_URL) }) { Text(stringResource(R.string.about_source)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** One-time prominent disclosure shown before the first permission / capture-consent prompt. */
@Composable
fun CaptureDisclosureDialog(onContinue: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.disclosure_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.disclosure_body), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.disclosure_next),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onContinue) { Text("Continue") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}
