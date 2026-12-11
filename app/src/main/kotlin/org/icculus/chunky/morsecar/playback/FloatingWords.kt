package org.icculus.chunky.morsecar.playback

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.Player
import org.icculus.chunky.morsecar.MainActivity
import org.icculus.chunky.morsecar.settings.PlaybackSettings
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.media3.session.R as Media3R

/**
 * A one-line bar of the words being sent (the same text the car's title line
 * shows), floating over other apps while MorseCar is in the background, with
 * play/pause and close buttons. Drag it to move it; tap the words to open the app.
 *
 * It appears when a book is playing with the app out of sight, and stays when
 * paused so playing again is one tap away. Closing it hides it until playback
 * next starts or the app is next opened.
 */
class FloatingWords(private val context: Context, private val player: Player) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var settings = PlaybackSettings.DEFAULT
    private var appInForeground = true
    private var dismissed = false
    private var view: Bar? = null
    /** Where the bar was last dragged to, kept for the next time it appears. */
    private var position: Pair<Int, Int>? = null

    private val playerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) dismissed = false
            update()
        }

        override fun onEvents(player: Player, events: Player.Events) = update()
    }

    private val appLifecycle = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            appInForeground = true
            dismissed = false
            update()
        }

        override fun onStop(owner: LifecycleOwner) {
            appInForeground = false
            update()
        }
    }

    init {
        player.addListener(playerListener)
        // Debounced by the library, so rotating the screen doesn't flash the bar.
        ProcessLifecycleOwner.get().lifecycle.addObserver(appLifecycle)
    }

    fun applySettings(settings: PlaybackSettings) {
        this.settings = settings
        update()
    }

    fun release() {
        player.removeListener(playerListener)
        ProcessLifecycleOwner.get().lifecycle.removeObserver(appLifecycle)
        hide()
    }

    private fun update() {
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        val wanted = settings.floatingWords && !appInForeground && !dismissed &&
            player.currentMediaItem != null && (playing || view != null) &&
            Settings.canDrawOverlays(context)
        if (!wanted) return hide()
        val bar = view ?: show()
        bar.render(player.mediaMetadata.title?.toString().orEmpty(), playing, settings.randomWords)
    }

    private fun show(): Bar {
        val bar = Bar()
        val metrics = context.resources.displayMetrics
        val width = minOf(dp(BAR_WIDTH_DP), metrics.widthPixels - dp(16))
        val (x, y) = position ?: (((metrics.widthPixels - width) / 2) to (metrics.heightPixels * 3 / 4))
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Touches outside the bar, and the keyboard, go to whatever is underneath.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        windowManager.addView(bar, params)
        view = bar
        return bar
    }

    private fun hide() {
        view?.let { windowManager.removeView(it) }
        view = null
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private inner class Bar : LinearLayout(context) {
        private val words = TextView(context).apply {
            setTextColor(TEXT_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            isSingleLine = true
            setPadding(dp(12), 0, dp(4), 0)
            setOnTouchListener(DragToMove())
        }
        private val playPause = button(Media3R.drawable.media3_icon_pause, "Pause") {
            if (player.playWhenReady) player.pause() else player.play()
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(BACKGROUND_COLOR)
                cornerRadius = dp(24).toFloat()
            }
            addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(playPause, LayoutParams(dp(48), dp(48)))
            addView(
                button(org.icculus.chunky.morsecar.R.drawable.ic_close, "Close floating words") {
                    dismissed = true
                    hide()
                },
                LayoutParams(dp(48), dp(48)),
            )
        }

        fun render(text: String, playing: Boolean, newestFirst: Boolean) {
            // When it doesn't fit, lose the oldest words: random words come newest
            // first, prose in reading order.
            words.ellipsize = if (newestFirst) TextUtils.TruncateAt.END else TextUtils.TruncateAt.START
            words.text = text
            playPause.setImageResource(if (playing) Media3R.drawable.media3_icon_pause else Media3R.drawable.media3_icon_play)
            playPause.contentDescription = if (playing) "Pause" else "Play"
        }

        private fun button(icon: Int, label: String, onClick: () -> Unit) = ImageButton(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(TEXT_COLOR)
            background = null
            contentDescription = label
            setOnClickListener { onClick() }
        }

        /** Moves the bar with the finger; a touch that doesn't move is a tap, which opens the app. */
        private inner class DragToMove : OnTouchListener {
            private val slop = ViewConfiguration.get(context).scaledTouchSlop
            private var startX = 0f
            private var startY = 0f
            private var startParams = 0 to 0
            private var dragging = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val params = layoutParams as WindowManager.LayoutParams
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        startParams = params.x to params.y
                        dragging = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - startX
                        val dy = event.rawY - startY
                        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                        if (dragging) {
                            params.x = startParams.first + dx.roundToInt()
                            params.y = startParams.second + dy.roundToInt()
                            windowManager.updateViewLayout(this@Bar, params)
                            position = params.x to params.y
                        }
                    }
                    MotionEvent.ACTION_UP -> if (!dragging) {
                        context.startActivity(
                            Intent(context, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        )
                    }
                }
                return true
            }
        }
    }

    private companion object {
        /** A third wider than the picture-in-picture window it replaced. */
        const val BAR_WIDTH_DP = 330
        const val TEXT_COLOR = 0xFFFFFFFF.toInt()
        const val BACKGROUND_COLOR = 0xE0202020.toInt()
    }
}
