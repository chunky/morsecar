package org.icculus.chunky.morsecar.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import org.icculus.chunky.morsecar.R
import org.icculus.chunky.morsecar.settings.PlaybackSettings

/** Custom session commands, and the buttons that send them (notification, lock screen, Android Auto). */
@OptIn(UnstableApi::class)
object PlaybackCommands {
    val SKIP_BACK_15 = SessionCommand("org.icculus.chunky.morsecar.SKIP_BACK_15", Bundle.EMPTY)
    val SKIP_FORWARD_15 = SessionCommand("org.icculus.chunky.morsecar.SKIP_FORWARD_15", Bundle.EMPTY)
    val SKIP_BACK_30 = SessionCommand("org.icculus.chunky.morsecar.SKIP_BACK_30", Bundle.EMPTY)
    val SKIP_FORWARD_30 = SessionCommand("org.icculus.chunky.morsecar.SKIP_FORWARD_30", Bundle.EMPTY)
    val NEXT_PRESET = SessionCommand("org.icculus.chunky.morsecar.NEXT_PRESET", Bundle.EMPTY)

    val all = listOf(SKIP_BACK_15, SKIP_FORWARD_15, SKIP_BACK_30, SKIP_FORWARD_30, NEXT_PRESET)

    /**
     * How many words each skip command moves, negative to go back.
     *
     * These map onto the player's own seek commands rather than a time seek, so
     * they stay word-based at any speed and work in random mode, where there's no
     * position in the book to seek to.
     */
    fun skipWords(command: SessionCommand): Int? = when (command.customAction) {
        SKIP_BACK_15.customAction -> -MorsePlayer.SKIP_SHORT_WORDS
        SKIP_FORWARD_15.customAction -> MorsePlayer.SKIP_SHORT_WORDS
        SKIP_BACK_30.customAction -> -MorsePlayer.SKIP_LONG_WORDS
        SKIP_FORWARD_30.customAction -> MorsePlayer.SKIP_LONG_WORDS
        else -> null
    }

    /** The shorter skip beside play/pause, the longer one next to it. */
    fun buttons(settings: PlaybackSettings): List<CommandButton> = listOf(
        CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15)
            .setDisplayName(label("Back", MorsePlayer.SKIP_SHORT_WORDS))
            .setSessionCommand(SKIP_BACK_15)
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_15)
            .setDisplayName(label("Forward", MorsePlayer.SKIP_SHORT_WORDS))
            .setSessionCommand(SKIP_FORWARD_15)
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
        CommandButton.Builder(CommandButton.ICON_SKIP_BACK_30)
            .setDisplayName(label("Back", MorsePlayer.SKIP_LONG_WORDS))
            .setSessionCommand(SKIP_BACK_30)
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build(),
        CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
            .setDisplayName(label("Forward", MorsePlayer.SKIP_LONG_WORDS))
            .setSessionCommand(SKIP_FORWARD_30)
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build(),
    )

    /** Built from the skip constants so the label can't drift from the behaviour. */
    private fun label(direction: String, words: Int) =
        "$direction $words ${if (words == 1) "word" else "words"}"
}
