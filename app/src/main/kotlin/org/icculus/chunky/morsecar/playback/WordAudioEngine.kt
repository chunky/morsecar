package org.icculus.chunky.morsecar.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Plays whole words from a [WordSource].
 *
 * A renderer thread stays a few words ahead; a playback thread writes each word
 * to the track in a single blocking call, so nothing can split a word partway
 * through. Each word's audio already ends with its word gap, so words play
 * back-to-back with correct spacing and no seeking.
 *
 * The renderer thread is the only caller of [WordSource.nextWord], which is why
 * sources don't need to be thread-safe.
 */
class WordAudioEngine(private val listener: Listener) {
    interface Listener {
        fun onEnded()
        fun onError(message: String)
    }

    /** A word handed to the track, and the frame count at which it finishes. */
    private class InFlight(val word: RenderedWord, val endFrame: Long)

    val sampleRate: Int =
        AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48000

    private val main = Handler(Looper.getMainLooper())
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()

    // Guarded by lock.
    private var track: AudioTrack = createTrack()
    private var source: WordSource? = null
    private var playing = false
    private var released = false
    private var ended = false
    /** The source has no more words; what's queued is the last of it. */
    private var exhausted = false
    /** Bumped on load/seek, so callbacks for discarded audio are dropped. */
    private var generation = 0
    private val queue = ArrayDeque<RenderedWord>()
    /**
     * Words written to the track but not necessarily heard yet. Writing runs about
     * a buffer ahead of the speaker, so what's audible has to be resolved from the
     * track's head position rather than from what was last written.
     */
    private val inFlight = ArrayDeque<InFlight>()
    /** Where playback starts, until a word has actually been written. */
    private var startIndex = 0
    /** Frames handed to the track since the last flush. */
    private var framesWritten = 0L
    /**
     * The track's head position at the last flush. Some devices reset it on
     * flush and some don't, so progress is always measured as a delta from here
     * rather than read absolutely.
     */
    private var headBaseline = 0L
    private var deadTrackRetries = 0

    private val renderThread = Thread(::renderLoop, "WordRenderer").apply { start() }
    private val playThread = Thread(::playbackLoop, "WordAudio").apply { start() }

    /**
     * Starts over with [source] (or nothing) at [startIndex], discarding anything
     * already queued or playing. For loads and seeks; a settings change should use
     * [replaceSource] so the current word isn't cut off.
     */
    fun load(source: WordSource?, startIndex: Int = 0): Unit = lock.withLock {
        if (released) return
        this.source = source
        queue.clear()
        inFlight.clear()
        generation++
        ended = false
        exhausted = false
        this.startIndex = startIndex
        track.pause()
        track.flush()
        framesWritten = 0
        headBaseline = rawHead()
        if (playing && source != null) track.play()
        wake.signalAll()
    }

    /**
     * Swaps in [source] for everything not yet played, leaving the track alone so
     * the word already in the buffer finishes at the speed it was rendered with.
     * Words queued from the old source are dropped, so the change is heard on the
     * next word rather than after the whole queue.
     */
    fun replaceSource(source: WordSource): Unit = lock.withLock {
        if (released) return
        this.source = source
        queue.clear()
        exhausted = false
        wake.signalAll()
    }

    fun setPlaying(play: Boolean): Unit = lock.withLock {
        if (released || play == playing) return
        playing = play
        if (play) {
            deadTrackRetries = 0
            if (source != null && !ended) track.play()
        } else {
            // A blocking write stays parked while paused, so the word resumes
            // from where it stopped rather than being dropped.
            track.pause()
        }
        wake.signalAll()
    }

    /** Where the audible word sits in the normalized text. */
    val currentIndex: Int get() = lock.withLock { audible()?.normalizedIndex ?: startIndex }

    /** The word coming out of the speaker right now, which lags what's been written. */
    val audibleWord: RenderedWord? get() = lock.withLock { audible() }

    val isAtEnd: Boolean get() = lock.withLock { ended }

    /**
     * Discards words the speaker has finished with and returns the one now
     * audible. The last word is kept once it finishes, so this keeps reporting it
     * instead of going blank. Call under [lock].
     */
    private fun audible(): RenderedWord? {
        if (released || inFlight.isEmpty()) return null
        val played = framesPlayed()
        while (inFlight.size > 1 && inFlight.first().endFrame <= played) inFlight.removeFirst()
        return inFlight.first().word
    }

    private fun rawHead(): Long = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL

    /** Frames the speaker has got through since the last flush. Call under [lock]. */
    private fun framesPlayed(): Long = (rawHead() - headBaseline) and 0xFFFFFFFFL

    fun release() {
        lock.withLock {
            if (released) return
            released = true
            // Unparks a playback thread sitting in a blocking write.
            track.pause()
            track.flush()
            wake.signalAll()
        }
        renderThread.join(THREAD_JOIN_MS)
        playThread.join(THREAD_JOIN_MS)
        // Releasing under a still-live playback thread risks a native crash in
        // write(); leaking the track is the lesser evil, and the process is
        // normally going away anyway.
        if (!playThread.isAlive) lock.withLock { track.release() }
    }

    /** Keeps [queue] topped up, so playback never waits on synthesis. */
    private fun renderLoop() {
        while (true) {
            val current = lock.withLock {
                while (!released && (source == null || exhausted || queue.size >= QUEUE_DEPTH)) {
                    wake.await()
                }
                if (released) return
                // The wait only ends with a source, or released, which returned above.
                source!!
            }

            // Synthesis is arithmetic on untrusted book text, so a failure here
            // must surface as a playback error rather than killing the process
            // from a bare thread.
            val word = try {
                current.nextWord()
            } catch (e: Throwable) {
                lock.withLock { fail("Couldn't render the Morse: ${e.message}") }
                return
            }

            lock.withLock {
                // A load or settings change since we started makes this word stale.
                if (source !== current) return@withLock
                if (word == null) exhausted = true else queue.addLast(word)
                wake.signalAll()
            }
        }
    }

    private fun playbackLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        while (true) {
            val word = lock.withLock {
                while (!released && (!playing || ended || (queue.isEmpty() && !exhausted))) {
                    wake.await()
                }
                if (released) return
                queue.removeFirstOrNull()?.also {
                    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                    // The queue has room now, so rendering can resume.
                    wake.signalAll()
                }
            }

            if (word == null) {
                finish()
                continue
            }

            // Written outside the lock, and in one call: nothing can split a word.
            // The write blocks until the track has room, which is what paces this
            // loop — deliberately staying a buffer ahead so the track never runs dry.
            val startedAt = lock.withLock { generation }
            val result = try {
                track.write(word.audio, 0, word.audio.size, AudioTrack.WRITE_BLOCKING)
            } catch (e: Throwable) {
                // An IllegalStateException here means the track went away under us.
                lock.withLock { fail("Audio output failed: ${e.message}") }
                return
            }
            when {
                result == AudioTrack.ERROR_DEAD_OBJECT -> lock.withLock { recreateTrack() }
                result < 0 -> lock.withLock { fail("Audio output failed (error $result)") }
                else -> lock.withLock {
                    // A load or seek during the write flushed this audio away, so it
                    // must not count towards what's playing.
                    if (generation == startedAt) {
                        framesWritten += result
                        inFlight.addLast(InFlight(word, framesWritten))
                    }
                    deadTrackRetries = 0
                }
            }
        }
    }

    /** Nothing left to play: let the buffer empty before stopping, or the last word is cut off. */
    private fun finish() {
        awaitPlayedOut()
        val finished = lock.withLock {
            if (released || ended) return
            ended = true
            track.pause()
            true
        }
        if (finished) post { listener.onEnded() }
    }

    /**
     * Waits until the track has played everything written to it. The head position
     * is 32-bit and wraps after about a day of audio, so the timeout — not the
     * comparison — is what guarantees this returns.
     */
    private fun awaitPlayedOut() {
        val deadline = System.nanoTime() + PLAY_OUT_TIMEOUT_MS * 1_000_000
        while (System.nanoTime() < deadline) {
            val done = lock.withLock {
                if (released || !playing) return
                framesPlayed() >= framesWritten
            }
            if (done) return
            try {
                Thread.sleep(PLAY_OUT_POLL_MS)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    /**
     * The output device or audio server went away (e.g. a Bluetooth route change);
     * start a new track, backing off while the audio server restarts. The old track
     * is released only once a new one exists: a dead track is safe to call, a
     * released one isn't.
     */
    private fun recreateTrack() {
        while (!released) {
            if (++deadTrackRetries > MAX_DEAD_TRACK_RETRIES) {
                fail("Lost the audio output")
                return
            }
            if (deadTrackRetries > 1) wake.await(DEAD_TRACK_BACKOFF_MS, TimeUnit.MILLISECONDS)
            val replacement = try {
                createTrack()
            } catch (e: UnsupportedOperationException) {
                continue
            }
            track.release()
            track = replacement
            framesWritten = 0
            headBaseline = rawHead()
            inFlight.clear()
            if (playing && !ended) track.play()
            return
        }
    }

    private fun fail(message: String) {
        playing = false
        track.pause()
        post { listener.onError(message) }
    }

    /** Runs [action] on the main thread unless a load or seek has happened since. */
    private fun post(action: () -> Unit) {
        val expected = lock.withLock { generation }
        main.post {
            val current = lock.withLock { generation == expected && !released }
            if (current) action()
        }
    }

    private fun createTrack(): AudioTrack {
        val minBytes = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val targetBytes = sampleRate * 2 * BUFFER_MS / 1000
        return AudioTrack.Builder()
            .setAudioAttributes(AUDIO_ATTRIBUTES)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes, targetBytes))
            .build()
    }

    companion object {
        /** Speech, not music: the system then leaves pausing for prompts to us instead of ducking. */
        val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        private const val BUFFER_MS = 1000
        private const val QUEUE_DEPTH = 3
        private const val PLAY_OUT_POLL_MS = 20L
        /** Longer than any single word, so a stalled head can't wedge playback. */
        private const val PLAY_OUT_TIMEOUT_MS = 60_000L
        private const val THREAD_JOIN_MS = 1000L
        private const val MAX_DEAD_TRACK_RETRIES = 5
        private const val DEAD_TRACK_BACKOFF_MS = 200L
    }
}
