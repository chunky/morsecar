package org.icculus.chunky.morsecar.playback

import androidx.core.net.toUri
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.icculus.chunky.morsecar.library.MediaId
import org.icculus.chunky.morsecar.library.PositionStore
import org.icculus.chunky.morsecar.library.SavedPosition
import org.icculus.chunky.morsecar.morse.NormalizedText
import org.icculus.chunky.morsecar.settings.PlaybackSettings
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Media3 player for Morse books: wraps [WordAudioEngine] so the media session,
 * notification, Bluetooth, and Android Auto can drive it.
 *
 * Positions are character offsets; the player's time-based position is derived
 * from the current speeds, so changing a slider changes the reported duration and
 * position. Audio is rendered a word at a time, so a speed change is heard from
 * the next word: whatever is already in the buffer plays out as it was rendered.
 * Previous/next (e.g. steering-wheel buttons) skip back/forward
 * [SKIP_LONG_WORDS] words; seek back/forward skip [SKIP_SHORT_WORDS].
 *
 * Must be used on the main thread.
 */
@OptIn(UnstableApi::class)
class MorsePlayer(
    private val context: Context,
    private val loader: BookLoader,
    private val positions: PositionStore,
    private val nowPlaying: NowPlaying,
    /** Main-thread scope for loading and periodic work; cancelled by the service. */
    private val scope: CoroutineScope,
    /** Longer-lived scope for saving, so a save started at shutdown still finishes. */
    private val saveScope: CoroutineScope,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val engine = WordAudioEngine(object : WordAudioEngine.Listener {
        override fun onEnded() = onPlaybackEnded()
        override fun onError(message: String) = onPlaybackError(message, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
    })

    private val focus = AudioFocus(context, object : AudioFocus.Listener {
        override fun onFocusLost(transient: Boolean) {
            if (!playWhenReady) return
            if (transient) {
                suppression = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
            } else {
                setPlayWhenReadyInternal(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
            }
            savePosition()
            updateEngine()
            invalidateState()
        }

        override fun onFocusRegained() {
            if (suppression != Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) return
            suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
            updateEngine()
            invalidateState()
        }
    })

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            setPlayWhenReadyInternal(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
            savePosition()
            focus.abandon()
            updateEngine()
            invalidateState()
        }
    }
    private var noisyRegistered = false

    private var settings = PlaybackSettings.DEFAULT
    private var mediaItem: MediaItem? = null
    private var book: LoadedBook? = null
    private var playWhenReady = false
    private var playWhenReadyReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var playbackState = Player.STATE_IDLE
    private var suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    private var error: PlaybackException? = null
    private var loadFuture: ListenableFuture<Unit>? = null
    /** The book's title drawn as artwork, for Android Auto, the notification, and the lock screen. */
    private var artwork: ByteArray? = null
    private var artworkJob: Job? = null
    /** The last two completed words, shown as the title line in Android Auto. */
    /** The last few words heard in full, shown as the title line in Android Auto. */
    private val lastPlayedWords = ArrayDeque<String>(SENDING_WORDS)
    /** In random mode, accumulates all played words for display on the phone. */
    private val playedWordsText = StringBuilder()
    /**
     * How far sequential reading has got. Random practice jumps all over the book,
     * so it deliberately doesn't move this: the saved position has to stay a
     * reading position, and switching random off should pick up where you were.
     */
    private var sequentialIndex = 0
    /** Kept so random skip can walk the picks it has already made. */
    private var activeSource: WordSource? = null
    /** Random practice has no place in the book, so progress is counted instead. */
    private var wordsPracticed = 0
    private var practiceMs = 0L
    private var sendingText: String? = null
    /** The word last seen coming out of the speaker, to spot when it changes. */
    private var audibleWord: RenderedWord? = null
    private var released = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tickerJob: Job? = null

    private val isActivelyPlaying: Boolean
        get() = playWhenReady && playbackState == Player.STATE_READY && suppression == Player.PLAYBACK_SUPPRESSION_REASON_NONE

    /** Applies new slider values; durations and positions are recomputed from them. */
    fun applySettings(settings: PlaybackSettings) {
        val previous = this.settings
        this.settings = settings
        // Words are rendered ahead of time, so a change to how they sound (or to
        // which ones get picked) only reaches the ear once the queue is rebuilt.
        // The word already in the audio buffer finishes at its original speed.
        if (settings.affectsAudio(previous)) {
            book?.let { b ->
                val resumeFrom = if (previous.randomWords && !settings.randomWords) {
                    // Leaving random practice: pick the book up where reading left off.
                    playedWordsText.clear()
                    nowPlaying.setPlayedWordsText("")
                    sequentialIndex
                } else {
                    nextIndex(b)
                }
                if (!previous.randomWords && settings.randomWords) {
                    // Entering random mode: clear played words.
                    playedWordsText.clear()
                    nowPlaying.setPlayedWordsText("")
                }
                engine.replaceSource(wordSource(b, resumeFrom))
            }
        }
        invalidateState()
    }

    private fun shortSkipEstimateMs(): Long =
        (SKIP_SHORT_WORDS * settings.timing.parisWordMs).roundToLong()

    /** The word after the audible one, so a rebuilt queue doesn't repeat it. */
    private fun nextIndex(b: LoadedBook): Int =
        WordRenderer(b, settings.timing, settings.toneHz, engine.sampleRate)
            .nextWordStart(engine.currentIndex)

    private fun wordSource(b: LoadedBook, startIndex: Int): WordSource {
        val renderer = WordRenderer(b, settings.timing, settings.toneHz, engine.sampleRate)
        val source = if (settings.randomWords) {
            RandomWordSource(renderer, settings.minWordLength, settings.effectiveMaxWordLength)
        } else {
            SequentialWordSource(renderer, startIndex)
        }
        activeSource = source
        return source
    }

    /** Restarts playback at [startIndex], dropping whatever was queued or playing. */
    private fun reloadWordSource(b: LoadedBook, startIndex: Int) {
        engine.load(wordSource(b, startIndex), startIndex)
    }

    /**
     * Walks [wordCount] words through the random picks already played and restarts
     * there. The engine renders ahead, so the step is measured from the word
     * actually being heard, not from however far the source has run on.
     */
    private fun stepRandomHistory(wordCount: Int) {
        val source = activeSource as? RandomWordSource ?: return
        val heard = engine.audibleWord ?: return
        source.seekTo(heard.sequence + wordCount)
        // A hard load, so the new choice is heard now rather than after the queue.
        engine.load(source, heard.normalizedIndex)
        clearPlayedWords()
    }

    override fun getState(): State {
        val item = mediaItem
        val builder = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setPlayWhenReady(playWhenReady, playWhenReadyReason)
            .setPlaybackSuppressionReason(suppression)
            .setPlayerError(error)
            // Seeking is word-based, so the advertised increment is only an
            // estimate: how long a standard word takes at the current speeds.
            .setSeekBackIncrementMs(shortSkipEstimateMs())
            .setSeekForwardIncrementMs(shortSkipEstimateMs())
            .setAudioAttributes(MEDIA3_AUDIO_ATTRIBUTES)
        if (item == null) {
            builder.setPlaybackState(if (playbackState == Player.STATE_ENDED) Player.STATE_ENDED else Player.STATE_IDLE)
            return builder.build()
        }
        val b = book
        val itemData = MediaItemData.Builder(item.mediaId)
            .setMediaItem(item)
            .setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setTitle(sendingText ?: b?.title ?: item.mediaMetadata.title)
                    .setAlbumTitle(b?.title ?: item.mediaMetadata.title)
                    .setArtist(settings.describe())
                    .apply { artwork?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
                    .build(),
            )
            // Random practice has no position in the book, so it reports no
            // duration: the progress bar would otherwise jump every word.
            .setDurationUs(
                if (b == null || settings.randomWords) {
                    C.TIME_UNSET
                } else {
                    (b.timeline.totalMs(settings.timing) * 1000).roundToLong()
                },
            )
            .setIsSeekable(b != null)
            .build()
        return builder
            .setPlaybackState(playbackState)
            .setPlaylist(listOf(itemData))
            .setCurrentMediaItemIndex(0)
            // Time practised counts up instead, which at least only goes forwards.
            .setContentPositionMs {
                if (settings.randomWords) practiceMs else currentTimeMs().roundToLong()
            }
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady && playbackState == Player.STATE_ENDED) {
            // Playing a finished book starts it over.
            val start = book?.startIndex ?: 0
            book?.let {
                reloadWordSource(it, start)
                clearPlayedWords()
                sequentialIndex = start
                publishPosition(it, start)
            }
            playbackState = Player.STATE_READY
        }
        setPlayWhenReadyInternal(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        if (!playWhenReady) {
            savePosition()
            focus.abandon()
        }
        updateEngine()
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val item = mediaItem ?: return Futures.immediateVoidFuture()
        // Callers usually prepare right after setting the item, while it's still loading.
        loadFuture?.takeIf { !it.isDone }?.let { return it }
        if (book == null) return load(item, C.TIME_UNSET)  // retry after an error or a stop
        error = null
        if (playbackState == Player.STATE_IDLE) {
            playbackState = if (engine.isAtEnd) Player.STATE_ENDED else Player.STATE_READY
        }
        updateEngine()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        loadFuture?.cancel(false)
        savePosition()
        playbackState = Player.STATE_IDLE
        error = null
        updateEngine()
        focus.abandon()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        savePosition()
        loadFuture?.cancel(false)
        stopTicker()
        setNoisyReceiverRegistered(false)
        focus.abandon()
        released = true
        clearArtwork()
        engine.release()
        nowPlaying.setBook(null)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        savePosition()
        val item = mediaItems.getOrNull(if (startIndex == C.INDEX_UNSET) 0 else startIndex)
        if (item == null) {
            loadFuture?.cancel(false)
            mediaItem = null
            book = null
            clearArtwork()
            playbackState = Player.STATE_IDLE
            engine.load(null)
            nowPlaying.setBook(null)
            updateEngine()
            return Futures.immediateVoidFuture()
        }
        val current = mediaItem
        if (current != null && item.mediaId == current.mediaId && startPositionMs == C.TIME_UNSET) {
            // Same book (e.g. tapped again in Android Auto, or a speed change from there): keep going.
            loadFuture?.takeIf { !it.isDone }?.let { return it }
            if (book != null) return Futures.immediateVoidFuture()
        }
        return load(item, startPositionMs)
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val b = book ?: return Futures.immediateVoidFuture()
        val words = when (seekCommand) {
            Player.COMMAND_SEEK_BACK -> -SKIP_SHORT_WORDS
            Player.COMMAND_SEEK_FORWARD -> SKIP_SHORT_WORDS
            Player.COMMAND_SEEK_TO_PREVIOUS -> -SKIP_LONG_WORDS
            Player.COMMAND_SEEK_TO_NEXT -> SKIP_LONG_WORDS
            else -> null
        }
        if (settings.randomWords) {
            // Words don't come in book order, so skip walks the picks already
            // played; an absolute seek has nothing to seek to.
            if (words != null) stepRandomHistory(words)
            if (playbackState == Player.STATE_ENDED) playbackState = Player.STATE_READY
            updateEngine()
            return Futures.immediateVoidFuture()
        }
        val target = when {
            words != null -> skipWords(b, words)
            positionMs == C.TIME_UNSET -> 0
            else -> indexAtTime(positionMs.toDouble())
        }
        reloadWordSource(b, target)
        clearPlayedWords()
        sequentialIndex = target
        if (playbackState == Player.STATE_ENDED) playbackState = Player.STATE_READY
        publishPosition(b, target)
        savePosition(target)
        updateEngine()
        return Futures.immediateVoidFuture()
    }

    /**
     * Skip forward or backward by [wordCount] words (negative to go back).
     *
     * Walks the normalized text, where word gaps are real characters, so a "word"
     * here means exactly one of the words that get keyed — including a run of
     * punctuation, which is keyed as a word of its own.
     */
    private fun skipWords(b: LoadedBook, wordCount: Int): Int {
        val renderer = WordRenderer(b, settings.timing, settings.toneHz, engine.sampleRate)
        var index = renderer.wordStartAt(engine.currentIndex)
        repeat(abs(wordCount)) {
            index = if (wordCount > 0) {
                renderer.nextWordStart(index)
            } else {
                renderer.previousWordStart(index)
            }
        }
        return index
    }

    private fun load(item: MediaItem, startPositionMs: Long): ListenableFuture<*> {
        loadFuture?.cancel(false)
        val bookId = MediaId.parse(item.mediaId) as? MediaId.Book
        mediaItem = item
        book = null
        error = null
        clearArtwork()
        engine.load(null)
        nowPlaying.setBook(null)
        if (bookId == null) {
            fail("Not a book: ${item.mediaId}", PlaybackException.ERROR_CODE_BAD_VALUE)
            return Futures.immediateVoidFuture()
        }
        playbackState = Player.STATE_BUFFERING
        updateEngine()
        val future = scope.future {
            try {
                val loaded = loader.load(bookId.uri.toUri(), item.mediaMetadata.title?.toString())
                val start = if (startPositionMs == C.TIME_UNSET) {
                    savedIndex(loaded)
                } else {
                    loaded.timeline.wordStart(loaded.timeline.indexAtTime(startPositionMs.toDouble(), settings.timing))
                }
                book = loaded
                mediaItem = item.buildUpon()
                    .setMediaMetadata(item.mediaMetadata.buildUpon().setTitle(loaded.title).build())
                    .build()
                reloadWordSource(loaded, start)
                clearPlayedWords()
                sequentialIndex = start
                wordsPracticed = 0
                practiceMs = 0
                playbackState = Player.STATE_READY
                nowPlaying.setBook(
                    NowPlaying.Book(loaded.id, loaded.title, loaded.raw, loaded.chunks, loaded.markup, loaded.display),
                )
                publishPosition(loaded, start)
                renderArtwork(loaded)
                savePosition(start)
                updateEngine()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                fail("MorseCar no longer has access to this book's folder. Add the folder again.", PlaybackException.ERROR_CODE_IO_NO_PERMISSION, e)
            } catch (e: FileNotFoundException) {
                fail(e.message ?: "The book file is missing", PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, e)
            } catch (e: IOException) {
                fail(e.message ?: "Couldn't read the book", PlaybackException.ERROR_CODE_IO_UNSPECIFIED, e)
            } catch (e: OutOfMemoryError) {
                fail("This book is too big to load", PlaybackException.ERROR_CODE_IO_UNSPECIFIED, e)
            } catch (e: Exception) {
                fail("Couldn't open the book: ${e.message}", PlaybackException.ERROR_CODE_UNSPECIFIED, e)
            }
        }
        loadFuture = future
        return future
    }

    private suspend fun savedIndex(loaded: LoadedBook): Int {
        val saved = positions.snapshot().position(loaded.uri.toString()) ?: return loaded.startIndex
        // The file behind a URI can be edited or swapped; an offset taken in
        // different text points somewhere arbitrary, so start over instead.
        if (!saved.matches(loaded.raw)) return loaded.startIndex
        val index = loaded.normalized.indexForRawOffset(saved.rawOffset)
        // A finished book starts over.
        return if (index >= loaded.normalized.length) loaded.startIndex else loaded.timeline.wordStart(index)
    }

    private fun indexAtTime(timeMs: Double): Int {
        val timeline = book?.timeline ?: return 0
        return timeline.wordStart(timeline.indexAtTime(timeMs, settings.timing))
    }

    /** Playback time of what's audible, at the current speeds. */
    private fun currentTimeMs(): Double {
        val b = book ?: return 0.0
        val index = engine.currentIndex
        return b.timeline.timeAtMs(index, settings.timing)
    }

    private fun setPlayWhenReadyInternal(value: Boolean, reason: Int) {
        playWhenReady = value
        playWhenReadyReason = reason
        if (!value) suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    }

    /** Starts or stops the engine (and everything that goes with it) to match the player state. */
    private fun updateEngine() {
        if (playWhenReady && playbackState == Player.STATE_READY &&
            suppression == Player.PLAYBACK_SUPPRESSION_REASON_NONE && !focus.request()
        ) {
            setPlayWhenReadyInternal(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        }
        val active = isActivelyPlaying
        engine.setPlaying(active)
        setNoisyReceiverRegistered(active)
        if (active) startTicker() else stopTicker()
    }

    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            var sinceSave = 0L
            while (isActive) {
                val b = book
                val index = engine.currentIndex
                b?.let { publishPosition(it, index) }
                if (!settings.randomWords) sequentialIndex = index
                trackAudibleWord()

                delay(TICK_MS)
                sinceSave += TICK_MS
                if (sinceSave >= SAVE_INTERVAL_MS) {
                    sinceSave = 0
                    savePosition()
                }
            }
        }
    }

    /**
     * The audible word changing means the one before it has been heard in full, so
     * that's when it joins the title. Words are compared by identity: in random
     * mode the same word can come round again.
     */
    private fun trackAudibleWord() {
        val word = engine.audibleWord ?: return
        val previous = audibleWord
        if (previous === word) return
        audibleWord = word
        if (previous != null) {
            recordPlayed(previous.text)
            wordsPracticed++
            practiceMs += previous.audio.size * 1000L / engine.sampleRate
            nowPlaying.setWordsPracticed(wordsPracticed)
        }
    }

    private fun recordPlayed(text: String) {
        lastPlayedWords.addLast(text)
        while (lastPlayedWords.size > SENDING_WORDS) lastPlayedWords.removeFirst()
        sendingText = if (settings.randomWords) {
            // Unrelated words read fine most recent first, so truncation, ours or
            // the car screen's, drops the oldest.
            lastPlayedWords.reversed().joinToString(" ").take(MAX_RANDOM_SENDING_TEXT_CHARS).trimEnd()
        } else {
            // Prose stays in reading order; drop the oldest words until it fits the
            // car screen, so the latest word is never the one cut off.
            var words = lastPlayedWords.toList()
            while (words.size > 1 && words.joinToString(" ").length > MAX_SENDING_TEXT_CHARS) words = words.drop(1)
            words.joinToString(" ").take(MAX_SENDING_TEXT_CHARS)
        }
        // In random mode, accumulate played words for display on the phone.
        // Chronological order (oldest first) so it reads naturally and auto-scrolls to bottom.
        if (settings.randomWords) {
            if (playedWordsText.isNotEmpty()) playedWordsText.append(" ")
            playedWordsText.append(text)
            nowPlaying.setPlayedWordsText(playedWordsText.toString())
        }
        // Posted, since this can run inside a handle* method, where the state is being updated.
        mainHandler.post { if (!released) invalidateState() }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
        book?.let { publishPosition(it, engine.currentIndex) }
    }

    private fun publishPosition(b: LoadedBook, index: Int) {
        // In random mode, don't update position - the words are played in random order.
        if (settings.randomWords) return
        val rawOffset = b.normalized.rawOffsetOf(index.coerceIn(0, b.normalized.length))
        nowPlaying.setRawPosition(rawOffset)
    }

    private fun renderArtwork(b: LoadedBook) {
        artworkJob?.cancel()
        artworkJob = scope.launch {
            val png = withContext(Dispatchers.Default) { BookArtwork.render(b.title, b.author) }
            if (book !== b) return@launch
            artwork = png
            invalidateState()
        }
    }

    private fun clearArtwork() {
        artworkJob?.cancel()
        artwork = null
        clearPlayedWords()
    }

    private fun clearPlayedWords() {
        sendingText = null
        audibleWord = null
        lastPlayedWords.clear()
        playedWordsText.clear()
        nowPlaying.setPlayedWordsText("")
    }

    private fun savePosition(index: Int = sequentialIndex) {
        val b = book ?: return
        // Random practice isn't reading progress, and PositionStore overwrites
        // blindly, so saving here would discard where the user actually was.
        if (settings.randomWords) return
        val position = SavedPosition(
            b.normalized.rawOffsetOf(index.coerceIn(0, b.normalized.length)),
            b.raw.length,
            SavedPosition.hashOf(b.raw),
        )
        saveScope.launch { positions.save(b.uri.toString(), b.title, position) }
    }

    private fun onPlaybackEnded() {
        if (playbackState != Player.STATE_READY) return  // stopped or reloaded since
        // Nothing follows the last word, so this is the only chance to show it.
        audibleWord?.let { recordPlayed(it.text) }
        audibleWord = null
        playbackState = Player.STATE_ENDED
        savePosition()
        updateEngine()
        focus.abandon()
        invalidateState()
    }

    private fun onPlaybackError(message: String, code: Int) {
        fail(message, code)
        invalidateState()
    }

    private fun fail(message: String, code: Int, cause: Throwable? = null) {
        error = PlaybackException(message, cause, code)
        playbackState = Player.STATE_IDLE
        updateEngine()
    }

    private fun setNoisyReceiverRegistered(register: Boolean) {
        if (register == noisyRegistered) return
        noisyRegistered = register
        if (register) {
            ContextCompat.registerReceiver(
                context, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } else {
            context.unregisterReceiver(noisyReceiver)
        }
    }

    companion object {
        const val SKIP_SHORT_WORDS = 2
        const val SKIP_LONG_WORDS = 3
        private const val TICK_MS = 100L
        private const val SAVE_INTERVAL_MS = 10_000L
        /** Short enough not to be cut off on the car screen; the latest word is always kept. */
        private const val MAX_SENDING_TEXT_CHARS = 48
        /** Random words are shown most recent first, so the car cutting the end off only loses old ones. */
        private const val MAX_RANDOM_SENDING_TEXT_CHARS = 100
        /** How many just-heard words the title line shows. */
        private const val SENDING_WORDS = 8

        private val MEDIA3_AUDIO_ATTRIBUTES = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        private val COMMANDS = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_RELEASE,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
        ).build()
    }
}
