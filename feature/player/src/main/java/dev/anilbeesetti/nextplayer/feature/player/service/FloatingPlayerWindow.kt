package dev.anilbeesetti.nextplayer.feature.player.service

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.CaptioningManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import dev.anilbeesetti.nextplayer.core.model.PlayerPreferences
import dev.anilbeesetti.nextplayer.feature.player.extensions.toTypeface
import dev.anilbeesetti.nextplayer.core.ui.R as coreUiR
import kotlin.math.abs

internal const val ACTION_SHOW_FLOATING_WINDOW =
    "dev.anilbeesetti.nextplayer.SHOW_FLOATING_WINDOW"
internal const val ACTION_HIDE_FLOATING_WINDOW =
    "dev.anilbeesetti.nextplayer.HIDE_FLOATING_WINDOW"

/** Playback position the full screen player should resume at when leaving the floating window. */
internal const val EXTRA_FLOATING_RESUME_POSITION =
    "dev.anilbeesetti.nextplayer.FLOATING_RESUME_POSITION"

private const val CONTROLS_AUTO_HIDE_DELAY_MS = 3000L
private const val PROGRESS_UPDATE_INTERVAL_MS = 500L
private const val WINDOW_HORIZONTAL_MARGIN_DP = 10
private const val WINDOW_BOTTOM_MARGIN_DP = 5
private const val WINDOW_MIN_HEIGHT_DP = 72
/** The border is drawn in pixels on purpose: one hairline, the same width on every screen. */
private const val WINDOW_BORDER_WIDTH_PX = 1
private val WINDOW_BORDER_COLOR = 0xFF9E9E9E.toInt()
private const val TOP_BUTTON_SIZE_DP = 36
private const val TOP_BUTTON_PADDING_DP = 11
/**
 * 顶部那排（全屏/裁剪/循环/标题/关闭）离窗口上边缘的距离。
 *
 * 横屏视频的小窗很矮（1080 宽的 16:9 窗口只有 215dp 高），居中那排 128dp 一放，
 * 顶部按钮与它只剩几 dp 间隙，看着像挤在中心。这里压到 1dp 让整排贴住上边缘；
 * 再往上就会超出窗口被裁掉，所以这已经是纯靠边距能做到的极限。
 */
private const val TOP_BUTTON_MARGIN_DP = 1
private const val CENTER_BUTTON_SIZE_DP = 128
/**
 * 居中播放/暂停图标的实际绘制尺寸。
 *
 * 这些 vector 图标都声明成 24dp，而 ImageButton 默认的 FIT_CENTER 只会按固有尺寸绘制、
 * 不会放大 —— 所以按钮容器即使做到 128dp，图标看着还是 24dp。这里显式指定 48dp，
 * padding 由 (容器 - 图标) / 2 反推，图标居中且不拉伸。
 */
private const val CENTER_ICON_SIZE_DP = 48
/**
 * 中间一排还有【上一个／减 n 秒／播放暂停／加 n 秒／下一个】五个按钮，窄窗口（竖屏视频，
 * 宽约 245dp）放不下 4×48dp + 128dp，所以两侧按钮的宽度按窗口宽度算：
 * 宽窗口用 48dp，窄窗口压缩到 [MIN, MAX] 区间，居中按钮同时按 [CENTER_WIDTH_RATIO]
 * 收窄但图标仍按 48dp 画。
 */
private const val SIDE_BUTTON_MAX_SIZE_DP = 48
private const val SIDE_BUTTON_MIN_SIZE_DP = 28
private const val SIDE_ICON_SIZE_DP = 24
/**
 * 按钮不可用时的透明度，和应用内（Material IconButton 的 disabled 态）大致一致。
 * 【上一个】【下一个】【播放/暂停】【循环】都跟随各自的命令可用性，避免按下去没反应
 * 却看不出原因。
 */
private const val CONTROL_DISABLED_ALPHA = 0.38f
private const val CENTER_BUTTON_MIN_SIZE_DP = 72
private const val CENTER_WIDTH_RATIO = 0.42f
/** 顶部标题的文字大小；标题和左右两角的按钮同处一行。 */
private const val TITLE_TEXT_SIZE_SP = 12f
private const val PROGRESS_BAR_HEIGHT_DP = 3f
private const val PROGRESS_TOUCH_HEIGHT_DP = 18
private const val PROGRESS_HORIZONTAL_MARGIN_DP = 8
/**
 * 进度条离窗口下边缘的距离。条本身贴在触摸带的下沿（见 [SeekProgressView.onDraw]），
 * 所以这个值就是肉眼看到的「进度条到窗口底边」的间距，压到 1dp 让它下沉到底。
 * 触摸带仍靠 [PROGRESS_TOUCH_HEIGHT_DP] 撑开 18dp，手指不会因为条变低而不好按。
 */
private const val PROGRESS_BOTTOM_MARGIN_DP = 4
private const val TRACK_COLOR = 0x66FFFFFF
private val SURFACE_ATTACH_RETRY_DELAYS_MS = longArrayOf(120, 360, 900)
private const val DEFAULT_ASPECT_RATIO = 16f / 9f
/** A video wider than this gets the crop button and is shown cropped to this ratio by default. */
private const val CROP_TARGET_ASPECT_RATIO = 16f / 9f
/** How small and how large the subtitles may get relative to the window height. */
private const val MIN_TEXT_SIZE_FRACTION = 0.03f
private const val MAX_TEXT_SIZE_FRACTION = 0.12f

/** Where the last window position is kept, so the next window opens in the same place. */
private const val POSITION_PREFERENCES = "floating_player_window"
private const val KEY_WINDOW_X = "window_x"
private const val KEY_WINDOW_Y = "window_y"

internal fun Context.requestShowFloatingWindow() {
    runCatching {
        startService(
            Intent(this, PlayerService::class.java).setAction(ACTION_SHOW_FLOATING_WINDOW),
        )
    }
}

internal fun Context.requestHideFloatingWindow() {
    runCatching {
        startService(
            Intent(this, PlayerService::class.java).setAction(ACTION_HIDE_FLOATING_WINDOW),
        )
    }
}

/**
 * A movable overlay window that renders the session player through a [SurfaceView].
 *
 * A surface view is composited straight by SurfaceFlinger, so the app does no per frame work. It is
 * its own layer, so it cannot be clipped: the window is a plain rectangle and the border is painted
 * by a view on top of the video instead of a window outline.
 *
 * The controls follow the usual miniature player layout: full screen in the top start corner, close
 * in the top end corner, a large play/pause in the middle and a seek bar along the bottom edge. The
 * bar and the buttons are one set: they appear and disappear together. Subtitles are drawn by a
 * subtitle view over the video, fed by the cues of the session player, so whatever track was picked
 * in the full screen player keeps showing here without being selected twice.
 *
 * A video wider than 16:9 is cropped to 16:9 by default and gets an extra button in the top start
 * corner to switch back to its own ratio. The window is rebuilt for whichever ratio is on show, so
 * the picture always fills it edge to edge. The rest of the sizing is picked by the orientation of
 * the video: a landscape or square video is as wide as the screen minus a small margin, a portrait
 * video is half of the screen tall, and the other dimension always follows the aspect ratio, so the
 * border sits on the edge of the video.
 *
 *
 * The window starts where it was left last time: the last position is stored when a drag finishes,
 * so the next window opens in the same place. A landscape video is as wide as the screen allows, so
 * while it is dragged it stays horizontally centered (5dp on each side) and only moves vertically.
 * While playing the window keeps the screen on, and unlike picture in picture it is owned by the
 * playback service, so it outlives the player activity and keeps the video on screen when the
 * device screen is turned off.
 */
@OptIn(UnstableApi::class)
internal class FloatingPlayerWindow(
    private val context: Context,
    private val player: Player,
    private val preferences: PlayerPreferences,
    private val onClose: () -> Unit,
    private val onOpenFullScreen: () -> Unit,
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /**
     * 一次【加/减 n 秒】跳多少。n 跟应用内播放器共用同一个设置项
     * （`PlayerPreferences.seekIncrement`，默认 10 秒），所以两处行为一致。
     */
    private val seekIncrementMs: Long = preferences.seekIncrement.coerceAtLeast(1) * 1000L

    private val positionPreferences =
        context.getSharedPreferences(POSITION_PREFERENCES, Context.MODE_PRIVATE)

    private var rootView: FrameLayout? = null
    private var videoView: SurfaceView? = null
    private var subtitleView: SubtitleView? = null
    private var controlsView: View? = null
    private var playPauseButton: ImageButton? = null
    private var previousButton: ImageButton? = null
    private var nextButton: ImageButton? = null
    private var progressView: SeekProgressView? = null
    private var cropButton: ImageButton? = null
    private var repeatButton: ImageButton? = null
    private var titleView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    /** The window width the controls were sized for, so they can be rebuilt when it changes. */
    private var controlsWindowWidthPx = 0

    /** False when the video plays at its own ratio, true when it is cropped to 16:9. */
    private var isCropped: Boolean = false

    /** The ratio the default crop state was picked for, so a new video starts from the default. */
    private var videoAspectForCrop: Float = DEFAULT_ASPECT_RATIO

    /** Current window offsets, in the [Gravity.BOTTOM] or [Gravity.CENTER_HORIZONTAL] frame. */
    private var windowX = 0
    private var windowY = 0

    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartX = 0
    private var dragStartY = 0
    private var isDragging = false

    private val attachSurfaceRunnable = Runnable { attachSurface() }
    private val hideControlsRunnable = Runnable { hideControls() }
    private val updateProgressRunnable = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, PROGRESS_UPDATE_INTERVAL_MS)
        }
    }

    var isShowing: Boolean = false
        private set

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            val aspect = aspectRatio(
                videoWidth = videoSize.width,
                videoHeight = videoSize.height,
            )
            // A different video starts out in the default state: cropped when it is wider than
            // 16:9. While the same video keeps playing, whatever the user picked stays.
            if (abs(aspect - videoAspectForCrop) > 0.001f) {
                videoAspectForCrop = aspect
                isCropped = supportsCrop(aspect = aspect)
            }
            updateCropButton()
            applyVideoScalingMode()
            resizeWindow(videoWidth = videoSize.width, videoHeight = videoSize.height)
        }

        override fun onCues(cueGroup: CueGroup) {
            subtitleView?.setCues(cueGroup.cues)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateTitle()
            updateSkipButtons()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            updateRepeatButton()
            // 循环模式会影响命令的可用性（有下一项/没有下一项），跟着刷新按钮状态。
            updateSkipButtons()
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            updateSkipButtons()
            updateRepeatButton()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayPauseButton()
            updateProgress()
            // The screen is only held awake while something is actually playing.
            applyKeepScreenOn(keepScreenOn = isPlaying)
            // Controls stay put while paused, they only fade out during playback.
            handler.removeCallbacks(hideControlsRunnable)
            if (isPlaying) {
                handler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_DELAY_MS)
            } else {
                showControls()
            }
        }

        // 图标的判定看 playWhenReady，不看 isPlaying：从暂停点播放到真正出声之前（缓冲阶段）
        // isPlaying 一直是 false，只有 playWhenReady 变了。不在这里刷新的话，
        // 点了播放以后图标会一直停在“播放”上，直到缓冲结束。
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            updatePlayPauseButton()
        }

        // 音频焦点被别的应用抢走时 playbackSuppressionReason 变化、isPlaying 也可能不变。
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            updatePlayPauseButton()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) hide() else updateProgress()
            // IDLE / ENDED / BUFFERING 都会改变 shouldShowPlayButton 的结论。
            updatePlayPauseButton()
        }
    }

    fun show() {
        if (isShowing || rootView != null) return

        restoreWindowPosition()
        val videoAspect = aspectRatio()
        videoAspectForCrop = videoAspect
        // A video wider than 16:9 opens cropped, everything else plays at its own ratio.
        isCropped = supportsCrop(aspect = videoAspect)
        val params = createLayoutParams(
            videoWidth = player.videoSize.width,
            videoHeight = player.videoSize.height,
        )
        val root = buildRootView(windowWidthPx = params.width)
        if (runCatching { windowManager.addView(root, params) }.isFailure) return

        rootView = root
        layoutParams = params
        isShowing = true
        player.addListener(playerListener)
        updatePlayPauseButton()
        updateCropButton()
        updateRepeatButton()
        updateSkipButtons()
        updateTitle()
        updateProgress()
        applyKeepScreenOn(keepScreenOn = player.isPlaying)
        applyVideoScalingMode()
        // Subtitles are already selected in the full screen player, they just need to be drawn here.
        subtitleView?.setCues(player.currentCues?.cues.orEmpty())
        attachSurface()
        // The player activity clears the surface while it is torn down, so re-attach a few times.
        for (delay in SURFACE_ATTACH_RETRY_DELAYS_MS) {
            handler.postDelayed(attachSurfaceRunnable, delay)
        }
        showControls()
        handler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_DELAY_MS)
        handler.postDelayed(updateProgressRunnable, PROGRESS_UPDATE_INTERVAL_MS)
    }

    fun hide() {
        if (!isShowing) return
        isShowing = false
        persistWindowPosition()
        handler.removeCallbacksAndMessages(null)
        player.removeListener(playerListener)
        // The full screen player can be narrower than the crop, so the video goes back uncropped.
        setVideoScalingMode(cropped = false)
        // The surface is left alone on purpose: whoever hides this window either already owns the
        // surface (the full screen player) or stops the whole session right after.
        rootView?.let { view -> runCatching { windowManager.removeView(view) } }
        rootView = null
        videoView = null
        subtitleView = null
        controlsView = null
        playPauseButton = null
        previousButton = null
        nextButton = null
        progressView = null
        cropButton = null
        repeatButton = null
        titleView = null
        controlsWindowWidthPx = 0
        layoutParams = null
    }

    private fun attachSurface() {
        if (!isShowing) return
        val view = videoView ?: return
        if (!view.holder.surface.isValid) return
        runCatching { player.setVideoSurfaceView(view) }
    }

    private fun buildRootView(windowWidthPx: Int): FrameLayout {
        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            setOnTouchListener { view, event -> handleTouch(view, event) }
        }

        val video = SurfaceView(context).apply {
            holder.addCallback(
                object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = attachSurface()

                    override fun surfaceChanged(
                        holder: SurfaceHolder,
                        format: Int,
                        width: Int,
                        height: Int,
                    ) = attachSurface()

                    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                },
            )
        }
        // The window carries the aspect ratio of the video, so the surface fills it edge to edge.
        root.addView(
            video,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        // Subtitles sit right above the video and are driven by the same cues the player emits, so
        // whatever track is selected in the full screen player shows up here unchanged. The view
        // stops above the seek bar, which keeps the text from landing on top of it.
        val subtitles = SubtitleView(context).apply {
            setStyle(createCaptionStyle())
            setApplyEmbeddedStyles(preferences.applyEmbeddedStyles)
            // The window is much smaller than the screen, so the text is sized as a fraction of the
            // window instead of the absolute size that was picked for the full screen player.
            setFractionalTextSize(subtitleTextSizeFraction())
            // The subtitles sit over the whole video, so the touches have to reach the window and
            // keep dragging it instead of being eaten by this layer.
            isClickable = false
            isFocusable = false
        }
        root.addView(
            subtitles,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply {
                bottomMargin = ((PROGRESS_BOTTOM_MARGIN_DP + PROGRESS_TOUCH_HEIGHT_DP) * density)
                    .toInt()
            },
        )

        val controls = buildControlsView(windowWidthPx = windowWidthPx)
        root.addView(
            controls,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        // A surface view is its own layer, so it would cover any border painted by the window
        // background. Drawing the frame as a view on top keeps it visible on the window edge.
        val border = buildBorderView()
        root.addView(
            border,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        videoView = video
        subtitleView = subtitles
        controlsView = controls
        return root
    }

    /**
     * Mirrors the caption style of the full screen player, so the subtitles look the same in both.
     * The window keeps the fractional sizing of the subtitle view, which rescales the text to the
     * window instead of using the absolute size picked for the full screen player.
     */
    private fun createCaptionStyle(): CaptionStyleCompat {
        val captioningManager = context.getSystemService(CaptioningManager::class.java)
        if (preferences.useSystemCaptionStyle && captioningManager != null) {
            return CaptionStyleCompat.createFromCaptionStyle(captioningManager.userStyle)
        }
        return CaptionStyleCompat(
            Color.WHITE,
            Color.BLACK.takeIf { preferences.subtitleBackground } ?: Color.TRANSPARENT,
            Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
            Color.BLACK,
            Typeface.create(
                preferences.subtitleFont.toTypeface(),
                Typeface.BOLD.takeIf { preferences.subtitleTextBold } ?: Typeface.NORMAL,
            ),
        )
    }

    /**
     * The subtitle view sizes its text as a fraction of its own height, so the text shrinks with
     * the window instead of keeping the absolute size that was picked for the full screen player.
     * The user setting is applied as a multiplier over the default fraction, which keeps a larger
     * setting visibly larger here too.
     */
    private fun subtitleTextSizeFraction(): Float {
        val relativeSize = preferences.subtitleTextSize.toFloat() /
            PlayerPreferences.DEFAULT_SUBTITLE_TEXT_SIZE
        return (SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * relativeSize)
            .coerceIn(MIN_TEXT_SIZE_FRACTION, MAX_TEXT_SIZE_FRACTION)
    }

    private fun buildBorderView(): View = View(context).apply {
        background = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(WINDOW_BORDER_WIDTH_PX, WINDOW_BORDER_COLOR)
        }
        isClickable = false
        isFocusable = false
    }

    /** Drags the window around; a touch without movement toggles the controls as before. */
    private fun handleTouch(view: View, event: MotionEvent): Boolean {
        val params = layoutParams ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartRawX = event.rawX
                dragStartRawY = event.rawY
                dragStartX = params.x
                dragStartY = params.y
                isDragging = false
                // Do not let the controls disappear while the window is being dragged.
                handler.removeCallbacks(hideControlsRunnable)
            }

            MotionEvent.ACTION_MOVE -> {
                val deltaX = event.rawX - dragStartRawX
                val deltaY = event.rawY - dragStartRawY
                if (!isDragging &&
                    (abs(deltaX) > touchSlop || abs(deltaY) > touchSlop)
                ) {
                    isDragging = true
                    hideControls()
                }
                if (isDragging) {
                    // A landscape video already spans the screen width, so it snaps back to the
                    // horizontal center (5dp on each side) and the drag becomes a vertical move.
                    windowX = if (isLandscapeWindow()) {
                        0
                    } else {
                        clampX(
                            value = (dragStartX + deltaX).toInt(),
                            windowWidth = params.width,
                        )
                    }
                    // Y grows upwards from the bottom edge, hence the inverted delta.
                    windowY = clampY(
                        value = (dragStartY - deltaY).toInt(),
                        windowHeight = params.height,
                    )
                    params.x = windowX
                    params.y = windowY
                    runCatching { windowManager.updateViewLayout(view, params) }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    persistWindowPosition()
                } else {
                    toggleControls()
                }
            }
        }
        return true
    }

    /**
     * Builds an empty full size container that hosts the buttons, the title and the seek bar, so the
     * icons sit straight on the video without a scrim behind them. Everything lives in the same
     * container on purpose: the bar, the title and the buttons appear and disappear as one set. The
     * container itself is not clickable, which lets a touch that misses a control fall through to
     * the window and start a drag.
     *
     * @param windowWidthPx 窗口宽度。中间一排有五颗按钮，竖屏视频的小窗（宽约 245dp）放不下
     *   4×48dp + 128dp，所以两侧按钮和居中按钮都按这个宽度分配尺寸，见 [controlsMetrics]。
     */
    private fun buildControlsView(windowWidthPx: Int): FrameLayout {
        val container = FrameLayout(context)
        val metrics = controlsMetrics(windowWidthPx = windowWidthPx)
        controlsWindowWidthPx = windowWidthPx

        val progress = SeekProgressView().apply {
            setFraction(currentFraction())
        }
        container.addView(
            progress,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                (PROGRESS_TOUCH_HEIGHT_DP * density).toInt(),
                Gravity.BOTTOM,
            ).apply {
                val margin = (PROGRESS_HORIZONTAL_MARGIN_DP * density).toInt()
                marginStart = margin
                marginEnd = margin
                bottomMargin = (PROGRESS_BOTTOM_MARGIN_DP * density).toInt()
            },
        )

        val centerIconPx = (CENTER_ICON_SIZE_DP * density).toInt()
        val sideIconPx = (SIDE_ICON_SIZE_DP * density).toInt()

        val playPause = createIconButton(
            iconRes = coreUiR.drawable.ic_pause,
            sizePx = metrics.centerPx,
            iconPx = centerIconPx,
            onClick = { togglePlayback() },
        )
        playPauseButton = playPause
        // 【上一个】【下一个】用与应用内完全相同的图标和语义：media3 的 Previous/Next 按钮
        // 点击时先判断 COMMAND_SEEK_TO_* 是否可用，可用才调 seekToPrevious()/seekToNext()
        // （javap 反编译 NextButtonState/PreviousButtonState 确认），这里照抄同一套判定。
        val previous = createIconButton(
            iconRes = coreUiR.drawable.ic_skip_prev,
            sizePx = metrics.sidePx,
            iconPx = sideIconPx,
            onClick = { skipToPrevious() },
        )
        previousButton = previous
        val next = createIconButton(
            iconRes = coreUiR.drawable.ic_skip_next,
            sizePx = metrics.sidePx,
            iconPx = sideIconPx,
            onClick = { skipToNext() },
        )
        nextButton = next
        // 【减 n 秒】【加 n 秒】：与应用内快进反馈同源的 ic_fast，后退那个水平镜像成双左箭头。
        // 图标保持 24dp（不放大），跟左上/右上那些小按钮一个视觉层级。
        val seekBackButton = createIconButton(
            iconRes = coreUiR.drawable.ic_fast,
            sizePx = metrics.sidePx,
            iconPx = sideIconPx,
            onClick = { seekBy(deltaMs = -seekIncrementMs) },
        ).apply {
            // 镜像只影响绘制，触摸区域和布局都不变。
            scaleX = -1f
        }
        val seekForwardButton = createIconButton(
            iconRes = coreUiR.drawable.ic_fast,
            sizePx = metrics.sidePx,
            iconPx = sideIconPx,
            onClick = { seekBy(deltaMs = seekIncrementMs) },
        )
        val fullScreenButton = createButton(
            // 与应用内「切小窗」图标同源，箭头改为指向左上（表示回到应用）。
            iconRes = coreUiR.drawable.ic_pip_exit,
            sizeDp = TOP_BUTTON_SIZE_DP,
            paddingDp = TOP_BUTTON_PADDING_DP,
            onClick = { onOpenFullScreen() },
        )
        cropButton = createButton(
            // 初始图标按当前状态给，避免闪一下；updateCropButton() 之后会保持一致。
            iconRes = if (isCropped) {
                coreUiR.drawable.ic_width_wide
            } else {
                coreUiR.drawable.ic_fit_screen
            },
            sizeDp = TOP_BUTTON_SIZE_DP,
            paddingDp = TOP_BUTTON_PADDING_DP,
            onClick = { toggleCrop() },
        )
        repeatButton = createButton(
            // 与应用内循环按钮同图标，初始态也在 build 时就取当前值，避免闪一下。
            iconRes = repeatIconRes(),
            sizeDp = TOP_BUTTON_SIZE_DP,
            paddingDp = TOP_BUTTON_PADDING_DP,
            onClick = { toggleRepeatMode() },
        )
        val closeButton = createButton(
            iconRes = coreUiR.drawable.ic_close,
            sizeDp = TOP_BUTTON_SIZE_DP,
            paddingDp = TOP_BUTTON_PADDING_DP,
            onClick = { onClose() },
        )

        val margin = (TOP_BUTTON_MARGIN_DP * density).toInt()
        val topButtonPx = (TOP_BUTTON_SIZE_DP * density).toInt()
        // 中间一排：上一个 | 减 n 秒 | 播放/暂停 | 加 n 秒 | 下一个
        val centerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        centerRow.addView(
            previous,
            LinearLayout.LayoutParams(metrics.sidePx, metrics.sidePx),
        )
        centerRow.addView(
            seekBackButton,
            LinearLayout.LayoutParams(metrics.sidePx, metrics.sidePx),
        )
        centerRow.addView(
            playPause,
            LinearLayout.LayoutParams(metrics.centerPx, metrics.centerPx),
        )
        centerRow.addView(
            seekForwardButton,
            LinearLayout.LayoutParams(metrics.sidePx, metrics.sidePx),
        )
        centerRow.addView(
            next,
            LinearLayout.LayoutParams(metrics.sidePx, metrics.sidePx),
        )
        container.addView(
            centerRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )

        // 标题夹在左上、右上两角按钮之间，和它们同处一行；宽度不够时截断加省略号。
        // 左上三颗（全屏 / 裁剪 / 循环）、右上只有关闭一颗，两侧留白不同，
        // 所以不居中到整个窗口，而是居中到被按钮夹出来的这条通道。
        val titleInsetStart = margin + topButtonPx * 3 + margin
        val titleInsetEnd = margin + topButtonPx + margin
        titleView = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = TITLE_TEXT_SIZE_SP
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            // 视频画面可能是亮的，加一层很浅的阴影保证白字能读。
            setShadowLayer(2f, 0f, 1f, Color.BLACK)
            text = currentTitle()
        }
        container.addView(
            titleView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                topButtonPx,
                Gravity.TOP,
            ).apply {
                marginStart = titleInsetStart
                marginEnd = titleInsetEnd
                topMargin = margin
            },
        )

        // 左上角三颗按钮（全屏 / 裁剪 / 循环）排成一行。用 LinearLayout 而不是逐个
        // FrameLayout 定位：裁剪按钮在不适用的视频上会被设成 GONE，行内自动收拢，
        // 不会在中间留一个 36dp 的空洞。
        val topLeftRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topLeftRow.addView(fullScreenButton, LinearLayout.LayoutParams(topButtonPx, topButtonPx))
        // Sits right next to the full screen button, still in the top start corner. It is hidden
        // unless the video is wider than 16:9, which is the only case where cropping applies.
        topLeftRow.addView(cropButton, LinearLayout.LayoutParams(topButtonPx, topButtonPx))
        topLeftRow.addView(repeatButton, LinearLayout.LayoutParams(topButtonPx, topButtonPx))
        container.addView(
            topLeftRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                topButtonPx,
                Gravity.TOP or Gravity.START,
            ).apply {
                marginStart = margin
                topMargin = margin
            },
        )
        container.addView(
            closeButton,
            FrameLayout.LayoutParams(topButtonPx, topButtonPx, Gravity.TOP or Gravity.END).apply {
                marginEnd = margin
                topMargin = margin
            },
        )
        progressView = progress
        return container
    }

    /**
     * 中间一排五颗按钮的尺寸。
     *
     * 宽窗口（横屏视频，宽度接近屏宽）按设计值：居中 128dp + 两侧各 48dp，多余宽度留白。
     * 窄窗口（竖屏视频，宽约屏高一半）五颗按钮加起来本来就超过窗宽，于是居中按钮按
     * [CENTER_WIDTH_RATIO] 收窄（图标仍是 48dp，只是点击区变小），剩下四个均分余量。
     */
    private fun controlsMetrics(windowWidthPx: Int): ControlsMetrics {
        val marginPx = (TOP_BUTTON_MARGIN_DP * 2 * density).toInt()
        val availablePx = (windowWidthPx - marginPx).coerceAtLeast(1)
        val maxSidePx = (SIDE_BUTTON_MAX_SIZE_DP * density).toInt()
        val minSidePx = (SIDE_BUTTON_MIN_SIZE_DP * density).toInt()
        val maxCenterPx = (CENTER_BUTTON_SIZE_DP * density).toInt()
        val minCenterPx = (CENTER_BUTTON_MIN_SIZE_DP * density).toInt()

        val roomAfterSides = availablePx - maxSidePx * 4
        if (roomAfterSides >= minCenterPx) {
            // 宽窗口：居中取 128dp 与剩余宽度的小者，两侧固定 48dp。
            return ControlsMetrics(
                centerPx = roomAfterSides.coerceAtMost(maxCenterPx),
                sidePx = maxSidePx,
            )
        }
        // 窄窗口：先给居中按钮分 [CENTER_WIDTH_RATIO]，余量四等分给两侧。
        val centerPx = (availablePx * CENTER_WIDTH_RATIO).toInt()
            .coerceIn(minCenterPx, maxCenterPx)
        val sidePx = ((availablePx - centerPx) / 4).coerceIn(minSidePx, maxSidePx)
        return ControlsMetrics(centerPx = centerPx, sidePx = sidePx)
    }

    private data class ControlsMetrics(val centerPx: Int, val sidePx: Int)

    /**
     * 左上/右上两角的小按钮：容器 [sizeDp]，图标按 drawable 的固有尺寸居中（不放大）。
     */
    private fun createButton(
        iconRes: Int,
        sizeDp: Int,
        paddingDp: Int,
        onClick: () -> Unit,
    ): ImageButton = ImageButton(context).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        background = null
        val size = (sizeDp * density).toInt()
        val padding = (paddingDp * density).toInt()
        layoutParams = FrameLayout.LayoutParams(size, size)
        setPadding(padding, padding, padding, padding)
        setOnClickListener { onClick() }
    }

    /**
     * 中间一排用的按钮：容器和图标尺寸都直接给像素，图标用 FIT_XY 撑到指定大小。
     *
     * ImageButton 默认的 FIT_CENTER 是按 drawable 的固有尺寸（这些图标都声明成 24dp）居中
     * 绘制，只在超出边界时缩小、**永远不会放大** —— 1.0.5 把居中按钮容器从 64dp 改到 128dp
     * 时只有点击区翻倍了，图标一个像素都没变（ffmpeg 实测仍是 24dp）。这里显式给图标尺寸，
     * padding 由 (容器 - 图标) / 2 反推，图标既居中又不拉伸。
     */
    private fun createIconButton(
        iconRes: Int,
        sizePx: Int,
        iconPx: Int,
        onClick: () -> Unit,
    ): ImageButton = ImageButton(context).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        background = null
        scaleType = ImageView.ScaleType.FIT_XY
        val padding = ((sizePx - iconPx) / 2).coerceAtLeast(0)
        layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
        setPadding(padding, padding, padding, padding)
        setOnClickListener { onClick() }
    }

    /**
     * 播放/暂停走 media3 自己的 [Util.handlePlayPauseButtonAction]，应用内的
     * PlayPauseButton 点击时调的就是它（javap 反编译 PlayPauseButtonState.onClick 确认）。
     *
     * 之前这里写的是 `if (player.isPlaying) pause() else play()`，在缓冲（STATE_BUFFERING）
     * 或音频焦点被压制时 isPlaying 为 false 但 playWhenReady 已是 true，会调成 play() ——
     * 点了没反应。改用同一个方法后，判定条件（playWhenReady / playbackState /
     * playbackSuppressionReason）和应用内完全一致。
     */
    private fun togglePlayback() {
        Util.handlePlayPauseButtonAction(player)
        updateProgress()
    }

    /**
     * Jumps [deltaMs] forward or backward, clamped to the video. The step is the same one the full
     * screen player uses for its skip gestures, so both feel alike.
     *
     * The controls stay on screen for another auto hide delay, so a tap does not disappear from
     * under the finger while something is playing.
     */
    private fun seekBy(deltaMs: Long) {
        val duration = player.duration
        var target = player.currentPosition + deltaMs
        if (target < 0) target = 0
        if (duration > 0 && target > duration) target = duration
        player.seekTo(target)
        updateProgress()
        keepControlsVisible()
    }

    /**
     * Same semantics as the full screen player: media3 的 Previous/Next 按钮就是调这两个方法，
     * 前者在开头附近会回到上一项、否则回到本项开头，后者切到下一项。
     *
     * 和应用内同一个判定（media3 的 PreviousButtonState / NextButtonState）：命令不可用时
     * 什么都不做、按钮同时变灰。
     *
     * 注意 media3 的语义里 REPEAT_MODE_ONE 并不会让 Next/Previous 变成"循环当前项"——
     * 官方注释写明"Previous/Next 行为与 REPEAT_MODE_OFF 相同"（BasePlayer 里
     * getRepeatModeForNavigation() 把 ONE 归一成 OFF 再算 hasNextMediaItem）。所以
     * 单曲循环下能否跳到下一项，只取决于队列里还有没有下一项，两处完全一样。
     */
    private fun skipToPrevious() {
        if (!player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)) return
        runCatching { player.seekToPrevious() }
        updateProgress()
        keepControlsVisible()
    }

    private fun skipToNext() {
        if (!player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT)) return
        runCatching { player.seekToNext() }
        updateProgress()
        keepControlsVisible()
    }

    /** 没有上一项/下一项时把对应按钮置灰，和应用内的 disabled 态一致。 */
    private fun updateSkipButtons() {
        val canSkipPrevious = player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)
        val canSkipNext = player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT)
        previousButton?.apply {
            isEnabled = canSkipPrevious
            alpha = if (canSkipPrevious) 1f else CONTROL_DISABLED_ALPHA
        }
        nextButton?.apply {
            isEnabled = canSkipNext
            alpha = if (canSkipNext) 1f else CONTROL_DISABLED_ALPHA
        }
    }

    /**
     * 循环模式按 OFF → ALL → ONE 轮转，与应用内 RepeatButton 的顺序一致
     * （media3 的 toggleModeSequence = [REPEAT_MODE_OFF, REPEAT_MODE_ALL, REPEAT_MODE_ONE]）。
     */
    private fun toggleRepeatMode() {
        // 和应用内 LoopButton 一样，命令不可用时不做任何事（RepeatButtonState 的 isEnabled
        // 就是 isCommandAvailable(COMMAND_SET_REPEAT_MODE)）。
        if (!player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) return
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        updateRepeatButton()
        keepControlsVisible()
    }

    private fun updateRepeatButton() {
        val button = repeatButton ?: return
        val enabled = player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)
        button.setImageResource(repeatIconRes())
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else CONTROL_DISABLED_ALPHA
    }

    private fun repeatIconRes(): Int = when (player.repeatMode) {
        Player.REPEAT_MODE_OFF -> coreUiR.drawable.ic_loop_off
        Player.REPEAT_MODE_ONE -> coreUiR.drawable.ic_loop_one
        else -> coreUiR.drawable.ic_loop_all
    }

    /** Keeps the controls on screen for another auto hide delay after a tap on one of them. */
    private fun keepControlsVisible() {
        showControls()
        handler.removeCallbacks(hideControlsRunnable)
        if (player.isPlaying) {
            handler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_DELAY_MS)
        }
    }

    /** 标题取当前 MediaItem 的标题，和应用内播放器显示的是同一个字段。 */
    private fun currentTitle(): String = player.mediaMetadata.title?.toString().orEmpty()

    private fun updateTitle() {
        titleView?.text = currentTitle()
    }

    /**
     * Switches between the original ratio of the video and 16:9. The window is rebuilt for the new
     * ratio at the same time: with cropping on, the video is cut at the sides and the window takes
     * the 16:9 shape it now shows, so the picture still fills the window edge to edge.
     */
    private fun toggleCrop() {
        if (!supportsCrop(aspect = aspectRatio())) return
        isCropped = !isCropped
        applyVideoScalingMode()
        updateCropButton()
        resizeWindow(
            videoWidth = player.videoSize.width,
            videoHeight = player.videoSize.height,
        )
        keepControlsVisible()
    }

    /**
     * Cropping is done by the video renderer, not by the window: with the scaling mode set to crop,
     * the video is scaled until it fills the surface and the parts that do not fit are cut off on
     * both sides, which turns a wider than 16:9 video into a 16:9 picture.
     */
    private fun applyVideoScalingMode() {
        setVideoScalingMode(cropped = isCropped && supportsCrop(aspect = aspectRatio()))
    }

    private fun setVideoScalingMode(cropped: Boolean) {
        val exoPlayer = player as? ExoPlayer ?: return
        val mode = if (cropped) {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
        } else {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT
        }
        runCatching { exoPlayer.setVideoScalingMode(mode) }
    }

    /** The crop button only makes sense for a video that is wider than the 16:9 target. */
    private fun supportsCrop(aspect: Float): Boolean =
        aspect > CROP_TARGET_ASPECT_RATIO + 0.01f

    /**
     * Keeps the crop button in sync with the current state: hidden for videos that need no
     * cropping, and the icon reflects what the button will do next.
     *
     * 图标语义（按需求指定，与播放器内 VideoContentScale 的映射不同）：
     *   正在裁剪 → ic_width_wide（宽框 + 左右双竖线，表示铺满宽度、裁掉两侧）
     *   原始比例 → ic_fit_screen（四角外扩 + 居中方框，表示完整显示）
     */
    private fun updateCropButton() {
        val button = cropButton ?: return
        val showCrop = supportsCrop(aspect = aspectRatio())
        button.visibility = if (showCrop) View.VISIBLE else View.GONE
        if (showCrop) {
            button.setImageResource(
                if (isCropped) {
                    coreUiR.drawable.ic_width_wide
                } else {
                    coreUiR.drawable.ic_fit_screen
                },
            )
        }
        updateTitleStartInset(cropVisible = showCrop)
    }

    /**
     * 标题的左留白要跟左上角实际显示的按钮数一致。
     *
     * 裁剪按钮在不支持的视频上是 GONE，左上角那一行自动收拢成两颗；标题如果仍按三颗
     * 留白，文字就会整体偏右一格。
     */
    private fun updateTitleStartInset(cropVisible: Boolean) {
        val title = titleView ?: return
        val params = title.layoutParams as? FrameLayout.LayoutParams ?: return
        val buttonCount = if (cropVisible) 3 else 2
        val inset = ((TOP_BUTTON_MARGIN_DP * 2 + TOP_BUTTON_SIZE_DP * buttonCount) * density).toInt()
        if (params.marginStart == inset) return
        params.marginStart = inset
        title.layoutParams = params
    }

    /**
     * 图标取 [Util.shouldShowPlayButton] 的结论，和应用内 PlayPauseButtonState.showPlay 同一个
     * 判定：它看的是 playWhenReady + playbackState + 压制原因，而不是 isPlaying。
     * 缓冲时 isPlaying 为 false 但播放意愿仍在，此时应该显示暂停图标，不能用 isPlaying 反推。
     *
     * 可用性同理走 [Util.shouldEnablePlayPauseButton]，和应用内 `enabled = state.isEnabled` 一致。
     */
    private fun updatePlayPauseButton() {
        val button = playPauseButton ?: return
        val showPlay = Util.shouldShowPlayButton(player)
        val enabled = Util.shouldEnablePlayPauseButton(player)
        button.setImageResource(if (showPlay) coreUiR.drawable.ic_play else coreUiR.drawable.ic_pause)
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else CONTROL_DISABLED_ALPHA
    }

    private fun currentFraction(): Float {
        val duration = player.duration
        if (duration <= 0) return 0f
        return (player.currentPosition.toFloat() / duration).coerceIn(0f, 1f)
    }

    private fun updateProgress() {
        val progress = progressView ?: return
        // While the user is scrubbing the bar the thumb follows the finger, not the player.
        if (progress.isScrubbing) return
        progress.setFraction(currentFraction())
    }

    private fun toggleControls() {
        val controls = controlsView ?: return
        if (controls.visibility == View.VISIBLE) {
            hideControls()
        } else {
            showControls()
            handler.postDelayed(hideControlsRunnable, CONTROLS_AUTO_HIDE_DELAY_MS)
        }
    }

    private fun showControls() {
        controlsView?.visibility = View.VISIBLE
    }

    private fun hideControls() {
        controlsView?.visibility = View.GONE
    }

    private fun resizeWindow(videoWidth: Int, videoHeight: Int) {
        val root = rootView ?: return
        val params = createLayoutParams(videoWidth = videoWidth, videoHeight = videoHeight)
        // The video fills the window, which already carries the new aspect ratio.
        layoutParams = params
        runCatching { windowManager.updateViewLayout(root, params) }
        // 中间一排的按钮尺寸是按窗口宽度算的，换视频/切裁剪改变宽度后要跟着重算。
        rebuildControlsIfNeeded(windowWidthPx = params.width)
    }

    /**
     * 中间一排五颗按钮的尺寸来自 [controlsMetrics]，是窗口宽度的函数。窗口宽度变了（换视频、
     * 切换裁剪）就按新宽度重建控件层，否则窄窗口里这一排会挤出画面、两侧按钮被裁掉。
     * 宽度没变就什么都不做，避免每次都重建。
     */
    private fun rebuildControlsIfNeeded(windowWidthPx: Int) {
        val root = rootView ?: return
        if (windowWidthPx == controlsWindowWidthPx) return
        val previous = controlsView ?: return
        val wasVisible = previous.visibility
        root.removeView(previous)
        val controls = buildControlsView(windowWidthPx = windowWidthPx)
        controls.visibility = wasVisible
        // 子 View 顺序是：视频、字幕、控件、边框 —— 控件插回第三个位置，保持在边框下面。
        root.addView(
            controls,
            2,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        controlsView = controls
        updatePlayPauseButton()
        updateCropButton()
        updateRepeatButton()
        updateSkipButtons()
        updateTitle()
        updateProgress()
    }

    /**
     * The ratio the window is built for: the original ratio of the video, or 16:9 while a video
     * wider than that is being shown cropped.
     */
    private fun layoutAspectRatio(
        videoWidth: Int = player.videoSize.width,
        videoHeight: Int = player.videoSize.height,
    ): Float {
        val aspect = aspectRatio(videoWidth = videoWidth, videoHeight = videoHeight)
        return if (isCropped && supportsCrop(aspect = aspect)) {
            CROP_TARGET_ASPECT_RATIO
        } else {
            aspect
        }
    }

    private fun createLayoutParams(
        videoWidth: Int,
        videoHeight: Int,
    ): WindowManager.LayoutParams {
        val screenWidth = screenSize().first
        val screenHeight = screenSize().second
        // A video wider than 16:9 shrinks to the 16:9 target while it is shown cropped.
        val aspect = layoutAspectRatio(videoWidth = videoWidth, videoHeight = videoHeight)
        // The widest window the screen allows, and the tallest a window is allowed to get.
        val maxWidth = (screenWidth - WINDOW_HORIZONTAL_MARGIN_DP * density)
            .toInt()
            .coerceAtLeast(1)
        val halfHeight = (screenHeight / 2).coerceAtLeast(1)
        val minHeight = (WINDOW_MIN_HEIGHT_DP * density).toInt()

        // A landscape or square video always takes the full available width, a portrait video
        // always takes half of the screen height; the other dimension follows the aspect ratio, so
        // the video fills the window edge to edge without being stretched.
        var width: Int
        var height: Int
        if (aspect >= 1f) {
            width = maxWidth
            height = (width / aspect).toInt()
        } else {
            height = halfHeight
            width = (height * aspect).toInt()
        }
        // Keep the window usable and inside the screen; both dimensions are recomputed together so
        // the window never drifts away from the aspect ratio of the video.
        if (height < minHeight) {
            height = minHeight
            width = (height * aspect).toInt()
        }
        if (height > screenHeight) {
            height = screenHeight
            width = (height * aspect).toInt()
        }
        if (width > maxWidth) {
            width = maxWidth
            height = (width / aspect).toInt()
        }
        width = width.coerceAtLeast(1)
        height = height.coerceAtLeast(1)

        return WindowManager.LayoutParams(
            width,
            height,
            windowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = if (isLandscapeWindow()) 0 else clampX(value = windowX, windowWidth = width)
            y = clampY(value = windowY, windowHeight = height)
            if (player.isPlaying) flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }
    }

    /** Adds or removes the keep screen on flag without rebuilding the window. */
    private fun applyKeepScreenOn(keepScreenOn: Boolean) {
        val params = layoutParams ?: return
        val root = rootView ?: return
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val flags = if (keepScreenOn) params.flags or flag else params.flags and flag.inv()
        if (flags == params.flags) return
        params.flags = flags
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun restoreWindowPosition() {
        windowX = positionPreferences.getInt(KEY_WINDOW_X, 0)
        windowY = positionPreferences.getInt(
            KEY_WINDOW_Y,
            (WINDOW_BOTTOM_MARGIN_DP * density).toInt(),
        )
    }

    private fun persistWindowPosition() {
        positionPreferences.edit()
            .putInt(KEY_WINDOW_X, windowX)
            .putInt(KEY_WINDOW_Y, windowY)
            .apply()
    }

    private fun clampX(value: Int, windowWidth: Int): Int {
        val limit = ((screenSize().first - windowWidth) / 2).coerceAtLeast(0)
        return value.coerceIn(-limit, limit)
    }

    private fun clampY(value: Int, windowHeight: Int): Int {
        val limit = (screenSize().second - windowHeight).coerceAtLeast(0)
        return value.coerceIn(0, limit)
    }

    private fun aspectRatio(
        videoWidth: Int = player.videoSize.width,
        videoHeight: Int = player.videoSize.height,
    ): Float = if (videoWidth > 0 && videoHeight > 0) {
        videoWidth.toFloat() / videoHeight
    } else {
        DEFAULT_ASPECT_RATIO
    }

    /**
     * A landscape (or square) window already spans the available width, so it cannot slide
     * sideways. This follows the window ratio, not the video ratio: a wide video shown uncropped is
     * full width too, while the same video cropped to 16:9 is a little shorter.
     */
    private fun isLandscapeWindow(): Boolean = layoutAspectRatio() >= 1f

    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val metrics = context.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun windowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    /**
     * The thin bar along the bottom edge. It is only a few dp tall but grabs a taller touch band, so
     * dragging the bar scrubs the video while the rest of the window keeps moving the window. It is
     * part of the controls container, so it fades out together with the buttons.
     */
    private inner class SeekProgressView : View(context) {

        private val barHeight = PROGRESS_BAR_HEIGHT_DP * density
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TRACK_COLOR }
        private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        private var fraction = 0f

        /** True while a finger is on the bar, so the periodic refresh does not fight the drag. */
        var isScrubbing = false
            private set

        fun setFraction(value: Float) {
            val clamped = value.coerceIn(0f, 1f)
            if (abs(clamped - fraction) < 0.001f) return
            fraction = clamped
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val radius = barHeight / 2f
            // 条贴在触摸带的下沿，而不是垂直居中：触摸带（18dp）要留够高度好拖，
            // 但视觉上条应该压到窗口底边，别浮在离底边十几个 dp 的地方。
            val centerY = height - radius
            canvas.drawRoundRect(
                0f,
                centerY - radius,
                width.toFloat(),
                centerY + radius,
                radius,
                radius,
                trackPaint,
            )
            val filled = width * fraction
            if (filled > 0f) {
                canvas.drawRoundRect(
                    0f,
                    centerY - radius,
                    filled.coerceAtLeast(barHeight),
                    centerY + radius,
                    radius,
                    radius,
                    progressPaint,
                )
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isScrubbing = true
                    setFraction(fractionAt(x = event.x))
                }

                MotionEvent.ACTION_MOVE -> setFraction(fractionAt(x = event.x))

                MotionEvent.ACTION_UP -> {
                    val target = fractionAt(x = event.x)
                    setFraction(target)
                    isScrubbing = false
                    seekTo(target)
                }

                MotionEvent.ACTION_CANCEL -> isScrubbing = false
            }
            return true
        }

        private fun fractionAt(x: Float): Float =
            if (width <= 0) 0f else (x / width).coerceIn(0f, 1f)

        private fun seekTo(target: Float) {
            val duration = player.duration
            if (duration <= 0) return
            runCatching { player.seekTo((duration * target).toLong()) }
            updateProgress()
        }
    }
}
