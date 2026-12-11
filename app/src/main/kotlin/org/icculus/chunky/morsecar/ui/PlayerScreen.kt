package org.icculus.chunky.morsecar.ui

import android.content.Intent
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.session.R as Media3R
import androidx.media3.session.SessionCommand
import kotlin.math.roundToInt
import org.icculus.chunky.morsecar.morse.MorsePresets
import org.icculus.chunky.morsecar.morse.MorseTiming
import org.icculus.chunky.morsecar.playback.NowPlaying
import org.icculus.chunky.morsecar.playback.PlaybackCommands
import org.icculus.chunky.morsecar.settings.PlaybackSettings
import org.icculus.chunky.morsecar.settings.formatWpm

@Composable
fun PlayerScreen(vm: MainViewModel, onOpenLibrary: () -> Unit) {
    val player by vm.player.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val book by vm.nowPlayingBook.collectAsStateWithLifecycle()
    val rawPosition by vm.rawPosition.collectAsStateWithLifecycle()
    val wordsPracticed by vm.wordsPracticed.collectAsStateWithLifecycle()
    val playedWordsText by vm.playedWordsText.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableStateOf(0) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(
                player.title ?: "MorseCar",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpenLibrary) { Text("Books") }
        }
        player.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }

        TabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("Player") }
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("Settings") }
            )
        }

        when (selectedTab) {
            0 -> PlayerTab(player, settings, book, rawPosition, wordsPracticed, playedWordsText, vm, onOpenLibrary)
            1 -> SettingsTab(settings, vm)
        }
    }
}

@Composable
private fun PlayerTab(
    player: PlayerUiState,
    settings: PlaybackSettings,
    book: NowPlaying.Book?,
    rawPosition: Int,
    wordsPracticed: Int,
    playedWordsText: String,
    vm: MainViewModel,
    onOpenLibrary: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                book != null && settings.randomWords -> PlayedWordsView(playedWordsText, Modifier.fillMaxSize())
                book != null -> BookTextView(book, rawPosition, Modifier.fillMaxSize())
                player.isLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (player.hasBook) {
                            "That book couldn't be opened."
                        } else {
                            "Choose a book to start listening."
                        },
                    )
                    Button(onClick = onOpenLibrary, modifier = Modifier.padding(top = 8.dp)) { Text("Choose a book") }
                }
            }
        }
        if (player.hasBook) {
            if (settings.randomWords) {
                PracticeCount(wordsPracticed)
            } else {
                PositionBar(player, vm::seekTo)
            }
            TransportRow(player, onPlayPause = vm::playPause, onCommand = vm::sendCommand)
        }
    }
}

@Composable
private fun SettingsTab(settings: PlaybackSettings, vm: MainViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            "Speed and Tone",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        SpeedControls(settings, vm)
        Text(
            "Display",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
        )
        FloatingWordsSetting(settings, vm)
    }
}

/** The switch for the floating bar of words, and getting Android's permission for it. */
@Composable
private fun FloatingWordsSetting(settings: PlaybackSettings, vm: MainViewModel) {
    val context = LocalContext.current
    var permitted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    // The permission is granted on a system screen, so look again on coming back.
    LifecycleResumeEffect(Unit) {
        permitted = Settings.canDrawOverlays(context)
        onPauseOrDispose { }
    }
    fun askPermission() = context.startActivity(
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()),
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Floating words", style = MaterialTheme.typography.labelLarge)
            Text(
                "Show the words being sent over other apps while MorseCar is in the background",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(
            checked = settings.floatingWords,
            onCheckedChange = {
                vm.setFloatingWords(it)
                if (it && !permitted) askPermission()
            },
            modifier = Modifier.semantics { contentDescription = "Floating words" },
        )
    }
    if (settings.floatingWords && !permitted) {
        TextButton(onClick = ::askPermission) { Text("Allow MorseCar to display over other apps") }
    }
}

@Composable
private fun PlayedWordsView(playedWords: String, modifier: Modifier = Modifier) {
    val scrollState = rememberScrollState()

    // Auto-scroll to bottom when new words are added
    LaunchedEffect(playedWords) {
        if (playedWords.isNotEmpty()) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    Box(modifier) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(8.dp)
        ) {
            Text(
                text = if (playedWords.isEmpty()) "(words will appear here as they're played)" else playedWords,
                style = MaterialTheme.typography.bodyLarge,
                color = if (playedWords.isEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

@Composable
private fun PositionBar(player: PlayerUiState, onSeek: (Long) -> Unit) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val duration = player.durationMs.coerceAtLeast(1)
    val fraction = dragging ?: (player.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    Slider(
        value = fraction,
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            dragging?.let { onSeek((it * duration).toLong()) }
            dragging = null
        },
        enabled = player.durationMs > 0,
    )
    Row {
        Text(formatDuration((fraction * duration).toLong()), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.weight(1f))
        Text(formatDuration(player.durationMs), style = MaterialTheme.typography.labelMedium)
    }
}

/** Random practice has no place in the book, so it counts words instead. */
@Composable
private fun PracticeCount(words: Int) {
    Text(
        if (words == 1) "1 word practised" else "$words words practised",
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(vertical = 12.dp),
    )
}

@Composable
private fun TransportRow(player: PlayerUiState, onPlayPause: () -> Unit, onCommand: (SessionCommand) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportButton(Media3R.drawable.media3_icon_skip_back_30, "Back 30 seconds") { onCommand(PlaybackCommands.SKIP_BACK_30) }
        TransportButton(Media3R.drawable.media3_icon_skip_back_15, "Back 15 seconds") { onCommand(PlaybackCommands.SKIP_BACK_15) }
        FilledIconButton(onClick = onPlayPause, modifier = Modifier.size(64.dp)) {
            Icon(
                painterResource(if (player.playWhenReady) Media3R.drawable.media3_icon_pause else Media3R.drawable.media3_icon_play),
                contentDescription = if (player.playWhenReady) "Pause" else "Play",
                modifier = Modifier.size(36.dp),
            )
        }
        TransportButton(Media3R.drawable.media3_icon_skip_forward_15, "Forward 15 seconds") { onCommand(PlaybackCommands.SKIP_FORWARD_15) }
        TransportButton(Media3R.drawable.media3_icon_skip_forward_30, "Forward 30 seconds") { onCommand(PlaybackCommands.SKIP_FORWARD_30) }
    }
}

@Composable
private fun TransportButton(@DrawableRes icon: Int, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(52.dp)) {
        Icon(painterResource(icon), contentDescription = description, modifier = Modifier.size(32.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedControls(settings: PlaybackSettings, vm: MainViewModel) {
    val timing = settings.timing
    Column(Modifier.padding(bottom = 8.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            for (preset in MorsePresets.all) {
                FilterChip(
                    selected = settings.preset == preset,
                    onClick = { vm.applyPreset(preset) },
                    label = { Text(preset.name) },
                )
            }
        }
        SettingSlider("Letters", timing.characterWpm, PlaybackSettings.CHARACTER_WPM_RANGE, WPM_STEP, "${formatWpm(timing.characterWpm)} WPM") {
            vm.setTiming(MorseTiming(it, timing.letterSpacingWpm, timing.wordSpacingWpm))
        }
        SettingSlider("Letter gaps", timing.letterSpacingWpm, PlaybackSettings.SPACING_WPM_RANGE, WPM_STEP, "${formatWpm(timing.letterSpacingWpm)} WPM") {
            vm.setTiming(MorseTiming(timing.characterWpm, it, timing.wordSpacingWpm))
        }
        SettingSlider("Word gaps", timing.wordSpacingWpm, PlaybackSettings.SPACING_WPM_RANGE, WPM_STEP, "${formatWpm(timing.wordSpacingWpm)} WPM") {
            vm.setTiming(MorseTiming(timing.characterWpm, timing.letterSpacingWpm, it))
        }
        SettingSlider("Tone", settings.toneHz, PlaybackSettings.TONE_HZ_RANGE, TONE_STEP_HZ, "${settings.toneHz.roundToInt()} Hz") {
            vm.setToneHz(it)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            Text("Random words", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.randomWords,
                onCheckedChange = { vm.setRandomWords(it) },
                modifier = Modifier.semantics { contentDescription = "Random words" },
            )
        }
        if (settings.randomWords) {
            SettingSlider(
                "Min length",
                settings.minWordLength.toDouble(),
                PlaybackSettings.WORD_LENGTH_RANGE.first.toDouble()..PlaybackSettings.WORD_LENGTH_RANGE.last.toDouble(),
                1.0,
                "${settings.minWordLength} letters",
            ) {
                vm.setMinWordLength(it.toInt())
            }
            SettingSlider(
                "Max length",
                settings.maxWordLength.toDouble(),
                PlaybackSettings.WORD_LENGTH_RANGE.first.toDouble()..PlaybackSettings.WORD_LENGTH_RANGE.last.toDouble(),
                1.0,
                // The top of the slider means no upper limit at all.
                if (settings.maxWordLength >= PlaybackSettings.WORD_LENGTH_RANGE.last) {
                    "any"
                } else {
                    "${settings.maxWordLength} letters"
                },
            ) {
                vm.setMaxWordLength(it.toInt())
            }
        }
    }
}

@Composable
private fun SettingSlider(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    /** Dragging snaps to multiples of this, so values stay readable. */
    step: Double,
    valueText: String,
    onChange: (Double) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(88.dp))
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(((it / step).roundToInt() * step).coerceIn(range)) },
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            // Without this the slider is announced with no name at all, since its
            // label is a separate Text beside it.
            modifier = Modifier.weight(1f).semantics { contentDescription = label },
        )
        Text(valueText, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(72.dp).padding(start = 8.dp))
    }
}

private const val WPM_STEP = 0.5
private const val TONE_STEP_HZ = 10.0
