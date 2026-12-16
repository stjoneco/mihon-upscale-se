@file:Suppress("ktlint:standard:max-line-length")

package eu.kanade.tachiyomi.ui.reader.viewer

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.CallSuper
import androidx.annotation.StyleRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.animation.doOnEnd
import androidx.core.os.postDelayed
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import coil3.BitmapImage
import coil3.asDrawable
import coil3.dispose
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.ViewSizeResolver
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.EASE_IN_OUT_QUAD
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.EASE_OUT_QUAD
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE
import com.github.chrisbanes.photoview.PhotoView
import eu.kanade.tachiyomi.data.coil.ImageDecoder
import eu.kanade.tachiyomi.data.coil.cropBorders
import eu.kanade.tachiyomi.data.coil.webtoonStrips
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.pager.BookPageBounds
import eu.kanade.tachiyomi.ui.reader.viewer.pager.BookPageImageSource
import eu.kanade.tachiyomi.ui.reader.viewer.pager.BookPageTurn
import eu.kanade.tachiyomi.ui.reader.viewer.pager.BookPageTurnDrawing
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonStripImageView
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.view.isVisibleOnScreen
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancementCache
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancer
import eu.kanade.tachiyomi.util.waifu2x.DiagnosticStage
import eu.kanade.tachiyomi.util.waifu2x.DiagnosticTrace
import eu.kanade.tachiyomi.util.image.FastRestoration
import eu.kanade.tachiyomi.util.waifu2x.EnhancementDiagnostics
import eu.kanade.tachiyomi.util.waifu2x.EnhancementOutcome
import eu.kanade.tachiyomi.util.waifu2x.EnhancementRecovery
import eu.kanade.tachiyomi.util.waifu2x.Waifu2x
import eu.kanade.tachiyomi.util.waifu2x.SeViewport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchUI
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * A wrapper view for showing page image.
 *
 * Animated image will be drawn by [PhotoView] while [SubsamplingScaleImageView] will take non-animated image.
 *
 * @param isWebtoon if true, [WebtoonStripImageView] will be used instead of [SubsamplingScaleImageView]
 * and [AppCompatImageView] will be used instead of [PhotoView]
 */
open class ReaderPageImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttrs: Int = 0,
    @StyleRes defStyleRes: Int = 0,
    private val isWebtoon: Boolean = false,
) : FrameLayout(context, attrs, defStyleAttrs, defStyleRes) {
    init {
        // Android skips draw() on backgroundless FrameLayouts unless drawing is explicitly enabled.
        setWillNotDraw(false)
    }

    internal var bookPageTurn: BookPageTurn? = null
        set(value) {
            field = value
            invalidate()
        }
    private val bookPageTurnDrawing = BookPageTurnDrawing()
    private val enhancementStatusViews = mutableListOf<View>()
    private val sourcePictureBounds = WeakHashMap<View, List<BookPageBounds>>()

    protected fun addEnhancementStatusView(view: View) {
        enhancementStatusViews += view
        addView(view)
    }

    protected fun bringEnhancementStatusToFront() {
        enhancementStatusViews.forEach { it.bringToFront() }
    }

    internal fun isEnhancementStatusView(view: View): Boolean = view in enhancementStatusViews

    internal fun drawEnhancementStatus(canvas: Canvas) {
        enhancementStatusViews.filter { it.isVisible }.forEach { view ->
            val save = canvas.save()
            canvas.translate(view.left.toFloat(), view.top.toFloat())
            view.draw(canvas)
            canvas.restoreToCount(save)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (bookPageTurn != null && isEnhancementStatusView(child)) return true
        val drawn = super.drawChild(canvas, child, drawingTime)
        if (EnhancementDiagnostics.isRunning && child === pageView) observeDiagnosticDraw(child)
        return drawn
    }

    protected open val diagnosticCanAttributePage: Boolean get() = true
    private var diagnosticDrawnFor: String? = null
    private var diagnosticEnhanced = false
    private var diagnosticPendingSwapConfig: String? = null
    private var diagnosticUnknown = false
    private var diagnosticDisplayConfig: String? = null

    private fun diagnosticTrace(): DiagnosticTrace? {
        if (!EnhancementDiagnostics.isRunning) return null
        return EnhancementDiagnostics.trace(
            readerPage?.chapter?.chapter?.mangaId ?: mangaId,
            readerPage?.chapter?.chapter?.id ?: chapterId,
            readerPage?.index ?: pageIndex,
            enhancementVariant(),
        )
    }

    private fun observeDiagnosticDraw(child: View) {
        val session = EnhancementDiagnostics.sessionId ?: return
        if (diagnosticDrawnFor == session || !hasDisplayedImage || bookPageTurn != null || processedSwapView != null ||
            enhancedOverlay.isVisible || child.alpha != 1f || !hasWindowFocus() || !child.isVisibleOnScreen()
        ) return
        val ready = when (child) {
            is SubsamplingScaleImageView -> child.isImageLoaded
            is WebtoonStripImageView -> child.hasDrawnStrips
            is ImageView -> child.drawable != null
            else -> false
        }
        if (!ready) return
        val trace = diagnosticTrace() ?: return
        if (diagnosticEnhanced) diagnosticDisplayConfig?.let(trace::configured)
        diagnosticDrawnFor = session
        if (!diagnosticCanAttributePage || diagnosticUnknown) {
            trace.record(DiagnosticStage.UNKNOWN, "display_attribution_unavailable", child.width, child.height)
        } else {
            if (!realCuganEnabled) trace.record(DiagnosticStage.DISABLED)
            trace.record(
                if (diagnosticEnhanced) DiagnosticStage.ENHANCED_DRAWN else DiagnosticStage.ORIGINAL_DRAWN,
                if (isWebtoon) "webtoon" else "pager", child.width, child.height,
            )
        }
    }

    private fun resetDiagnosticDisplay(enhanced: Boolean = false) {
        diagnosticDrawnFor = null
        diagnosticEnhanced = enhanced
        diagnosticPendingSwapConfig = null
        diagnosticUnknown = false
        diagnosticDisplayConfig = null
    }

    override fun draw(canvas: Canvas) {
        val turn = bookPageTurn
        if (turn == null) {
            super.draw(canvas)
        } else {
            val pictures = bookPageImageBounds()
            val pictureTurn = turn.copy(
                bounds = turn.bounds ?: bookPageBounds(),
                imageBounds = pictures.takeIf { it.isNotEmpty() && (!turn.spread || it.size == 2) },
            )
            // The pager paints one stationary background below both turning pages.
            bookPageTurnDrawing.draw(canvas, width, height, pictureTurn) { super.dispatchDraw(it) }
        }
    }

    internal fun drawBookBackground(canvas: Canvas) {
        background?.let {
            it.setBounds(0, 0, width, height)
            it.draw(canvas)
        }
    }

    internal open fun bookPageImageBounds(): List<BookPageBounds> {
        val image = pageView as? SubsamplingScaleImageView ?: return listOfNotNull(bookPageBounds())
        val pictures = sourcePictureBounds[image] ?: return listOfNotNull(bookPageBounds())
        if (!image.isReady) return emptyList()
        return pictures.mapNotNull { picture ->
            val start = image.sourceToViewCoord(picture.left, picture.top) ?: return@mapNotNull null
            val end = image.sourceToViewCoord(picture.right, picture.bottom) ?: return@mapNotNull null
            BookPageBounds(start.x + image.left, start.y + image.top, end.x + image.left, end.y + image.top)
        }
    }

    internal fun bookPageBounds(): BookPageBounds? {
        val image = pageView ?: return null
        val rect = when (image) {
            is SubsamplingScaleImageView -> {
                if (!image.isReady) return null
                val start = image.sourceToViewCoord(0f, 0f) ?: return null
                val end = image.sourceToViewCoord(image.sWidth.toFloat(), image.sHeight.toFloat()) ?: return null
                RectF(start.x, start.y, end.x, end.y)
            }
            is ImageView -> displayedImageRect(image) ?: return null
            else -> return null
        }
        return BookPageBounds(
            rect.left + image.left,
            rect.top + image.top,
            rect.right + image.left,
            rect.bottom + image.top,
        ).takeIf { it.width > 0f && it.height > 0f }
    }

    private val viewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var isSettingProcessedImage = false // Flag to prevent recursive processing

    private val preferences: ReaderPreferences by injectLazy()

    private val realCuganEnabled: Boolean
        get() = preferences.realCuganEnabled().get()

    private val realCuganNoiseLevel: Int
        get() = preferences.realCuganNoiseLevel().get()

    private val realCuganScale: Int
        get() = preferences.realCuganScale().get()

    private val preloadSize: Int
        get() = if (preferences.realCuganEnabled().get()) preferences.realCuganPreloadSize().get() else 4
    private val realCuganModel: Int
        get() = preferences.realCuganModel().get()

    private val realCuganMaxSizeWidth: Int
        get() = preferences.realCuganMaxSizeWidth().get()

    private val realCuganMaxSizeHeight: Int
        get() = preferences.realCuganMaxSizeHeight().get()

    private val realCuganSkipMaxSizeWidth: Int
        get() = preferences.realCuganSkipMaxSizeWidth().get()

    private val realCuganSkipMaxSizeHeight: Int
        get() = preferences.realCuganSkipMaxSizeHeight().get()

    private val realCuganShowStatus: Boolean
        get() = preferences.realCuganShowStatus().get()

    private val tileSize: Int
        get() = preferences.realCuganTileSize().get().coerceAtLeast(32)

    private var pageView: View? = null
    private var currentLoadedUri: String? = null
    private var imageRevision = 0
    private var hasDisplayedImage = false
    private var pendingInitialEnhancement: (() -> Unit)? = null
    private var currentCachedFile: java.io.File? = null
    private var currentCacheStamp: ImageEnhancementCache.FileStamp? = null
    private var currentCacheKey: ImageEnhancementCache.CacheKey? = null
    private var originalStreamFn: (() -> java.io.InputStream)? = null
    private var enhancedRecoveryCount = 0
    private val statusUpdateVersion = AtomicInteger()

    var enhancedImageSourceFactory: ((java.io.File) -> BufferedSource?)? = null
    var originalImageSourceFactory: (() -> BufferedSource?)? = null
    var suppressDefaultStatus = false

    private var stripRequest: Disposable? = null

    private var config: Config? = null
    @Volatile private var measuredEnhancementViewport: SeViewport? = null

    protected open fun enhancementSlotWidth(contentWidth: Int): Int = contentWidth

    protected open fun enhancementScaleType(): Int? = config?.minimumScaleType

    protected fun enhancementViewport(): SeViewport? = measuredEnhancementViewport

    private fun updateEnhancementViewport() {
        val fit = if (isWebtoon) {
            SeViewport.Fit.WEBTOON
        } else {
            when (enhancementScaleType()) {
                SCALE_TYPE_CENTER_INSIDE -> SeViewport.Fit.INSIDE
                SubsamplingScaleImageView.SCALE_TYPE_CENTER_CROP -> SeViewport.Fit.FILL
                SubsamplingScaleImageView.SCALE_TYPE_FIT_WIDTH -> SeViewport.Fit.WIDTH
                SubsamplingScaleImageView.SCALE_TYPE_FIT_HEIGHT -> SeViewport.Fit.HEIGHT
                SubsamplingScaleImageView.SCALE_TYPE_ORIGINAL_SIZE -> SeViewport.Fit.ORIGINAL
                // Smart/custom fit depends on the initialized image/view.
                else -> null
            }
        }
        measuredEnhancementViewport = fit?.let {
            SeViewport.capture(enhancementSlotWidth(width - paddingLeft - paddingRight), height - paddingTop - paddingBottom, it)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val previous = measuredEnhancementViewport
        updateEnhancementViewport()
        if (previous == measuredEnhancementViewport || !hasDisplayedImage || !realCuganEnabled || preferences.seProfile() == null) return
        val revision = imageRevision
        post {
            if (revision != imageRevision || !isVisibleOnScreen()) return@post
            val mId = readerPage?.chapter?.chapter?.mangaId ?: mangaId
            val cId = readerPage?.chapter?.chapter?.id ?: chapterId
            val pIdx = readerPage?.index ?: pageIndex
            if (pIdx < 0 || mId == -1L || cId == -1L) return@post
            promoteEnhancementRequest()
            startEnhancementPolling(mId, cId, pIdx, currentEnhancementConfigHash(), streamFn = originalStreamFn)
        }
    }

    private var processingJob: Job? = null
    private var processingKey: EnhancementPollKey? = null
    private var enhancedBitmap: Bitmap? = null
    private var processedSwapView: SubsamplingScaleImageView? = null
    private var outgoingProcessedView: SubsamplingScaleImageView? = null
    private var processedSwapAnimator: ValueAnimator? = null
    private var processedSwapDurationMs = PROCESSED_SWAP_DURATION_MS

    private data class EnhancementPollKey(
        val revision: Int,
        val mangaId: Long,
        val chapterId: Long,
        val pageIndex: Int,
        val pageVariant: String,
        val configHash: String,
    )

    var onImageLoaded: (() -> Unit)? = null
    var onImageLoadError: ((Throwable?) -> Unit)? = null
    var onScaleChanged: ((newScale: Float) -> Unit)? = null
    var onViewClicked: (() -> Unit)? = null

    // Helper properties for Enhancement logic
    var pageIndex: Int = -1
    var mangaId: Long = -1L
    var chapterId: Long = -1L
    var readerPage: ReaderPage? = null
    var enhancementVariantOverride: String? = null
    var enhancementStreamOverride: (() -> java.io.InputStream)? = null
    var processedTransitionStartFraction: Float = 0f
    var processedTransitionEndFraction: Float = 1f
    var controlsCurrentPageSelection: Boolean = true

    private val statusView: TextView by lazy {
        TextView(context).apply {
            layoutParams = LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                setMargins(20, 0, 0, 20)
            }
            setTextColor(Color.WHITE)
            setShadowLayer(5f, 0f, 0f, Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(0, 0, 0, 0)
            isVisible = false
            this@ReaderPageImageView.addEnhancementStatusView(this)
        }
    }

    private val enhancedOverlay: AppCompatImageView by lazy {
        AppCompatImageView(context).apply {
            layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
            scaleType = ImageView.ScaleType.FIT_CENTER
            isVisible = false
            this@ReaderPageImageView.addView(this)
        }
    }

    private fun updateStatus(text: String?, retry: (() -> Unit)? = null) {
        val version = statusUpdateVersion.incrementAndGet()
        val revision = imageRevision
        val applyStatus = Runnable {
            // An older poll may still be posted when a new status or binding arrives.
            if (version == statusUpdateVersion.get() && revision == imageRevision) {
                statusView.updateEnhancementStatus(text.takeIf { !suppressDefaultStatus && realCuganShowStatus })
                val retryVisible = retry != null && statusView.isVisible
                statusView.setOnClickListener(if (retryVisible) View.OnClickListener { retry() } else null)
                statusView.isClickable = retryVisible
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) applyStatus.run() else post(applyStatus)
    }

    /**
     * For automatic background. Will be set as background color when [onImageLoaded] is called.
     */
    var pageBackground: Drawable? = null

    @CallSuper
    open fun onImageLoaded() {
        hasDisplayedImage = true
        onImageLoaded?.invoke()
        background = pageBackground
        notifyVisibleImageDisplayed()

        // Keep the processed preview fully covering the page until the replacement image is ready,
        // then switch instantly to avoid exposing SSIV's blank loading state.
        if (isSettingProcessedImage) {
            pageView?.alpha = 1f
            enhancedOverlay.animate().cancel()
            enhancedOverlay.alpha = 0f
            enhancedOverlay.isVisible = false
            enhancedOverlay.setImageBitmap(null)
            enhancedBitmap?.recycle()
            enhancedBitmap = null
            isSettingProcessedImage = false
        }
    }

    private fun notifyVisibleImageDisplayed() {
        val revision = imageRevision
        // onReady runs before drawing. Leave a complete frame for the original
        // before GPU/NPU work or a cached replacement can occupy the renderer.
        postOnAnimation {
            postOnAnimation displayed@{
                if (revision != imageRevision || !hasDisplayedImage) return@displayed
                val enhance = pendingInitialEnhancement
                pendingInitialEnhancement = null
                enhance?.invoke()
                if (isVisibleOnScreen()) {
                    ImageEnhancer.onVisibleImageDisplayed(
                        readerPage?.index ?: pageIndex,
                        enhancementVariant(),
                    )
                }
            }
        }
    }

    @CallSuper
    open fun onImageLoadError(error: Throwable?) {
        diagnosticTrace()?.record(
            DiagnosticStage.FAILED,
            if (currentCachedFile != null || diagnosticEnhanced) "visual_replacement_load" else "original_view_load",
        )
        if (recoverEnhancedCacheLoad(error)) return
        onImageLoadError?.invoke(error)

        // Hide overlay and recycle temporary bitmap if enhanced image load failed
        if (isSettingProcessedImage) {
            pageView?.alpha = 1f
            enhancedOverlay.setImageBitmap(null)
            enhancedOverlay.isVisible = false
            enhancedBitmap?.recycle()
            enhancedBitmap = null
            isSettingProcessedImage = false
        }
    }

    /** Cache failures must not hide a readable original page. Retry enhancement once per binding. */
    protected fun recoverEnhancedCacheLoad(error: Throwable?): Boolean {
        val file = currentCachedFile ?: return false
        val displayConfig = config ?: return false
        val originalFactory = originalImageSourceFactory ?: run {
            val stream = enhancementStreamOverride ?: originalStreamFn ?: readerPage?.stream ?: return false
            { stream().use { Buffer().readFrom(it) } }
        }
        val revision = imageRevision
        val stamp = currentCacheStamp
        val cachedKey = currentCacheKey
        val recoveryGeneration = ImageEnhancer.recoveryGeneration()
        val mayRetry = enhancedRecoveryCount++ == 0
        currentCachedFile = null
        currentCacheStamp = null
        currentCacheKey = null
        diagnosticUnknown = true
        currentLoadedUri = null
        processingJob?.cancel()
        clearProcessedSwapView()
        pageView?.alpha = 1f
        enhancedOverlay.setImageBitmap(null)
        enhancedOverlay.isVisible = false
        enhancedBitmap?.recycle()
        enhancedBitmap = null
        isSettingProcessedImage = false
        logcat(LogPriority.WARN, error) { "ReaderPageImageView: Restoring original after enhanced cache load failed" }
        viewScope.launchIO {
            val memoryPressure = error is OutOfMemoryError
            val removed = !memoryPressure && stamp != null && ImageEnhancementCache.discardRenderedImage(file, stamp)
            if (cachedKey != null) {
                ImageEnhancer.cacheFailure(
                    cachedKey,
                    recoveryGeneration,
                    when {
                        memoryPressure -> EnhancementOutcome.MEMORY_PRESSURE
                        removed -> EnhancementOutcome.CACHE_INTEGRITY
                        else -> EnhancementOutcome.UNKNOWN
                    },
                    if (removed) "visual_cache_invalidated" else "visual_replacement_failed",
                )
            }
            val original = try {
                originalFactory() ?: throw IllegalStateException("Original image is unavailable")
            } catch (e: Exception) {
                withUIContext { if (revision == imageRevision) onImageLoadError(e) }
                return@launchIO
            }
            withUIContext {
                if (revision != imageRevision) {
                    original.close()
                    return@withUIContext
                }
                resetDiagnosticDisplay()
                if (isWebtoon) {
                    prepareStripImageView()
                    setStripImage(original, displayConfig)
                } else {
                    prepareNonAnimatedImageView()
                    setNonAnimatedImage(original, displayConfig, originalStreamFn, allowEnhancement = false)
                }
                if (mayRetry && cachedKey != null && realCuganEnabled &&
                    cachedKey.configHash == currentEnhancementConfigHash() && cachedKey.pageVariant == enhancementVariant()
                ) {
                    startEnhancementPolling(
                        cachedKey.mangaId, cachedKey.chapterId, cachedKey.pageIndex, cachedKey.configHash,
                        streamFn = originalStreamFn,
                    )
                } else {
                    updateStatus(context.stringResource(MR.strings.reader_status_raw))
                }
            }
        }
        return true
    }

    @CallSuper
    open fun onScaleChanged(newScale: Float) {
        onScaleChanged?.invoke(newScale)

        val animator = processedSwapAnimator
        if (animator?.isRunning == true) {
            // SSIV reports scale changes from onDraw while the parent is traversing its children.
            post {
                if (processedSwapAnimator === animator && animator.isRunning) {
                    completeProcessedSwapTransition(notifyLoaded = true)
                }
            }
        }

        // If zooming, dismiss the static overlay immediately to show the zoomable image
        if (newScale != 1f && isSettingProcessedImage) {
            enhancedOverlay.animate().cancel()
            enhancedOverlay.isVisible = false
            enhancedOverlay.setImageBitmap(null)
            enhancedBitmap?.recycle()
            enhancedBitmap = null
            isSettingProcessedImage = false
            pageView?.alpha = 1f
        }
    }

    private fun createSubsamplingPageView(): SubsamplingScaleImageView {
        return if (isWebtoon) {
            SubsamplingScaleImageView(context)
        } else {
            SubsamplingScaleImageView(context)
        }.apply {
            setMaxTileSize(ImageUtil.hardwareBitmapThreshold)
            setDoubleTapZoomStyle(SubsamplingScaleImageView.ZOOM_FOCUS_CENTER)
            setPanLimit(SubsamplingScaleImageView.PAN_LIMIT_INSIDE)
            setMinimumTileDpi(180)
            setOnStateChangedListener(
                object : SubsamplingScaleImageView.OnStateChangedListener {
                    override fun onScaleChanged(newScale: Float, origin: Int) {
                        this@ReaderPageImageView.onScaleChanged(newScale)
                    }

                    override fun onCenterChanged(newCenter: PointF?, origin: Int) = Unit
                },
            )
            setOnClickListener { this@ReaderPageImageView.onViewClicked() }
        }
    }

    /**
     * Starts a new decode with the current border-crop setting.
     *
     * The subsampling decoder reads this setting when [SubsamplingScaleImageView.setImage] is
     * called. Reapply it at every source swap so the temporary original image and the enhanced
     * replacement cannot be decoded with different crop settings.
     */
    private fun SubsamplingScaleImageView.setImageWithCurrentCrop(
        source: ImageSource,
        pictures: List<BookPageBounds>? = null,
    ) {
        if (pictures == null) sourcePictureBounds.remove(this) else sourcePictureBounds[this] = pictures
        // Each composed picture was already cropped before fitting it into its half.
        setCropBorders(config?.cropBorders == true && pictures == null)
        setImage(source)
    }

    private fun clearProcessedSwapView() {
        processedSwapAnimator?.run {
            removeAllUpdateListeners()
            removeAllListeners()
            cancel()
        }
        processedSwapAnimator = null

        val swapView = processedSwapView
        val outgoingView = outgoingProcessedView
        if (swapView != null) {
            currentLoadedUri = null
            if (pageView === swapView) {
                pageView = outgoingView
            }
            removeSubsamplingPageView(swapView)
        }
        outgoingView?.alpha = 1f
        outgoingView?.clipBounds = null
        processedSwapView = null
        outgoingProcessedView = null
        diagnosticPendingSwapConfig = null
    }

    private fun completeProcessedSwapTransition(notifyLoaded: Boolean) {
        processedSwapAnimator?.run {
            removeAllUpdateListeners()
            removeAllListeners()
            cancel()
        }
        processedSwapAnimator = null

        val swapView = processedSwapView ?: return
        swapView.alpha = 1f
        swapView.clipBounds = null
        pageView = swapView
        diagnosticPendingSwapConfig?.let {
            diagnosticEnhanced = true
            diagnosticDisplayConfig = it
            diagnosticDrawnFor = null
            diagnosticPendingSwapConfig = null
        }

        outgoingProcessedView?.let { outgoingView ->
            if (outgoingView !== swapView) {
                removeSubsamplingPageView(outgoingView)
            }
        }
        processedSwapView = null
        outgoingProcessedView = null

        if (notifyLoaded) {
            onImageLoaded()
        }
    }

    private fun removeSubsamplingPageView(view: SubsamplingScaleImageView) {
        view.setOnStateChangedListener(null)
        view.setOnImageEventListener(null)
        removeView(view)
        view.recycle()
    }

    private fun displayedImageRect(view: SubsamplingScaleImageView): RectF? {
        val center = view.center ?: return null
        val scale = view.scale
        val sourceWidth = view.sWidth
        val sourceHeight = view.sHeight
        if (scale <= 0f || sourceWidth <= 0 || sourceHeight <= 0 || view.width <= 0 || view.height <= 0) {
            return null
        }

        val left = view.width / 2f - center.x * scale
        val top = view.height / 2f - center.y * scale
        return RectF(
            left,
            top,
            left + sourceWidth * scale,
            top + sourceHeight * scale,
        )
    }

    private fun displayedImageRect(view: ImageView): RectF? {
        val drawable = view.drawable ?: return null
        val drawableWidth = drawable.intrinsicWidth
        val drawableHeight = drawable.intrinsicHeight
        if (drawableWidth <= 0 || drawableHeight <= 0 || view.width <= 0 || view.height <= 0) {
            return null
        }

        return RectF(0f, 0f, drawableWidth.toFloat(), drawableHeight.toFloat()).apply {
            view.imageMatrix.mapRect(this)
        }
    }

    private fun animateProcessedSwap(
        activeView: SubsamplingScaleImageView,
        targetConfig: Config?,
        setImageBlock: SubsamplingScaleImageView.() -> Unit,
    ) {
        val targetScale = activeView.scale
        val targetCenter = activeView.center?.let { PointF(it.x, it.y) }
        val targetMinScale = activeView.minScale
        val targetWidth = activeView.sWidth
        val targetHeight = activeView.sHeight
        val revealStart = processedTransitionStartFraction.coerceIn(0f, 1f)
        val revealEnd = processedTransitionEndFraction.coerceIn(revealStart, 1f)
        outgoingProcessedView = activeView
        val swapView = createSubsamplingPageView().apply {
            alpha = 0f
            isVisible = true
            setDoubleTapZoomDuration((targetConfig?.zoomDuration ?: 500).getSystemScaledDuration())
            setMinimumScaleType(targetConfig?.minimumScaleType ?: SCALE_TYPE_CENTER_INSIDE)
            setMinimumDpi(1)
            setCropBorders(targetConfig?.cropBorders ?: false)
            setOnImageEventListener(
                object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                    override fun onReady() {
                        if (processedSwapView !== this@apply) return

                        setupZoom(targetConfig)

                        val wasZoomed =
                            targetScale > 0f &&
                                targetCenter != null &&
                                targetMinScale > 0f &&
                                targetWidth > 0 &&
                                targetHeight > 0 &&
                                targetScale > targetMinScale + 0.01f

                        if (wasZoomed) {
                            val zoomFactor = targetScale / targetMinScale
                            val mappedCenter = PointF(
                                (targetCenter.x / targetWidth) * sWidth,
                                (targetCenter.y / targetHeight) * sHeight,
                            )
                            val mappedScale = (minScale * zoomFactor).coerceIn(minScale, maxScale)
                            setScaleAndCenter(mappedScale, mappedCenter)
                        } else if (isVisibleOnScreen()) {
                            landscapeZoom(true)
                        }

                        // onReady can run during onDraw. Reorder children after drawing returns.
                        val readyView = this@apply
                        this@ReaderPageImageView.post {
                            if (processedSwapView === readyView && readyView.isAttachedToWindow &&
                                processedSwapAnimator == null
                            ) {
                                startProcessedSwapTransition(readyView, revealStart, revealEnd)
                            }
                        }
                    }

                    override fun onImageLoadError(e: Exception) {
                        if (processedSwapView !== this@apply) return
                        clearProcessedSwapView()
                        this@ReaderPageImageView.onImageLoadError(e)
                    }
                },
            )
        }
        processedSwapView = swapView
        addView(swapView, 0, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        swapView.setImageBlock()
    }

    private fun startProcessedSwapTransition(swapView: SubsamplingScaleImageView, revealStart: Float, revealEnd: Float) {
        diagnosticPendingSwapConfig?.let { diagnosticTrace()?.configured(it)?.record(DiagnosticStage.SWAP_STARTED) }
        swapView.bringToFront()
        bringEnhancementStatusToFront()
        pageView = swapView
        val imageRect = displayedImageRect(swapView)
        val contentLeft = imageRect?.left ?: 0f
        val contentWidth = imageRect?.width() ?: swapView.width.toFloat()
        val viewWidth = swapView.width.coerceAtLeast(1)
        val clipLeft = (contentLeft + contentWidth * revealStart)
            .roundToInt()
            .coerceIn(0, viewWidth - 1)
        val clipRight = (contentLeft + contentWidth * revealEnd)
            .roundToInt()
            .coerceIn(clipLeft + 1, viewWidth)
        swapView.clipBounds = Rect(clipLeft, 0, clipRight, swapView.height)

        if (processedSwapDurationMs <= 0L) {
            // Edge differs subtly from its original and is already decoded and laid
            // out under it. Called from a post, never from onDraw.
            diagnosticPendingSwapConfig?.let { diagnosticTrace()?.configured(it)?.record(DiagnosticStage.SWAP_FINISHED) }
            completeProcessedSwapTransition(notifyLoaded = true)
            return
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = processedSwapDurationMs
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { swapView.alpha = it.animatedValue as Float }
            doOnEnd {
                if (processedSwapAnimator === this) {
                    processedSwapAnimator = null
                    diagnosticPendingSwapConfig?.let { diagnosticTrace()?.configured(it)?.record(DiagnosticStage.SWAP_FINISHED) }
                    completeProcessedSwapTransition(notifyLoaded = true)
                }
            }
        }
        processedSwapAnimator = animator
        animator.start()
    }

    protected fun setProcessedSource(
        file: java.io.File,
        transformedSource: BufferedSource,
        forceRefresh: Boolean = false,
        stamp: ImageEnhancementCache.FileStamp? = null,
        cacheKey: ImageEnhancementCache.CacheKey? = null,
    ) {
        val cachedConfig = file.name.substringAfter('_').removeSuffix(".webp")
        val currentConfig = currentEnhancementConfigHash()
        if (!realCuganEnabled || (cachedConfig != currentConfig && !cachedConfig.startsWith("${currentConfig}_"))) {
            diagnosticTrace()?.record(DiagnosticStage.STALE, "disabled_or_configuration_changed")
            transformedSource.close()
            return
        }
        val uriString = file.toURI().toString()
        if (!forceRefresh && currentLoadedUri == uriString) {
            transformedSource.close()
            return
        }
        currentCachedFile = file
        currentCacheStamp = stamp
        currentCacheKey = cacheKey
        updateStatus(context.stringResource(MR.strings.reader_status_processed))

        processedSwapView?.let { pendingView ->
            if (pageView === pendingView) {
                // Keep the enhancement already revealed on this spread as the next outgoing image.
                completeProcessedSwapTransition(notifyLoaded = false)
            } else {
                clearProcessedSwapView()
            }
        }
        val activeView = pageView as? SubsamplingScaleImageView
        if (isWebtoon && pageView is WebtoonStripImageView) {
            // Keep Webtoon's bounded strip renderer for enhanced pages as well. A single
            // full-resolution preview can exceed Canvas's bitmap limit and crash RenderThread.
            setStripImage(
                transformedSource,
                config ?: run {
                    transformedSource.close()
                    return
                },
                enhancedConfig = currentConfig,
            )
            diagnosticTrace()?.configured(currentConfig)?.record(DiagnosticStage.ASSIGNED, "webtoon_strips_requested")
        } else if (activeView != null) {
            diagnosticPendingSwapConfig = currentConfig
            processedSwapDurationMs = if (FastRestoration.isKey(currentConfig)) {
                FastRestoration.swapDurationMs
            } else {
                PROCESSED_SWAP_DURATION_MS
            }
            diagnosticTrace()?.configured(currentConfig)?.record(DiagnosticStage.ASSIGNED, "pager_swap_requested")
            animateProcessedSwap(activeView, config) {
                setImageWithCurrentCrop(
                    ImageSource.inputStream(transformedSource.inputStream()),
                    BookPageImageSource.pictureBounds(transformedSource),
                )
            }
        } else {
            val previewBitmap = try {
                android.graphics.BitmapFactory.decodeStream(transformedSource.peek().inputStream())
            } catch (_: Exception) {
                null
            }

            if (previewBitmap != null) {
                diagnosticUnknown = true
                diagnosticTrace()?.record(DiagnosticStage.ASSIGNED, "fallback_overlay")
                enhancedOverlay.scaleType = ImageView.ScaleType.FIT_CENTER
                enhancedOverlay.bringToFront()
                enhancedOverlay.setImageBitmap(previewBitmap)
                enhancedOverlay.alpha = 1f
                enhancedOverlay.isVisible = true
                bringEnhancementStatusToFront()
                enhancedBitmap = previewBitmap
                isSettingProcessedImage = true
                pageView?.alpha = 0f
            } else {
                diagnosticTrace()?.record(DiagnosticStage.FAILED, "replacement_preview_decode")
                cacheKey?.let {
                    ImageEnhancer.cacheFailure(it, ImageEnhancer.recoveryGeneration(), EnhancementOutcome.UNKNOWN, "replacement_preview_decode")
                }
                pageView?.alpha = 1f
                enhancedOverlay.animate().cancel()
                enhancedOverlay.setImageBitmap(null)
                enhancedOverlay.isVisible = false
                enhancedBitmap?.recycle()
                enhancedBitmap = null
                isSettingProcessedImage = false
                currentCachedFile = null
                currentCacheStamp = null
                currentCacheKey = null
                updateStatus(context.stringResource(MR.strings.reader_status_raw))
                return
            }
        }
        currentLoadedUri = uriString
        isVisible = true
    }

    private fun enhancementVariant(): String {
        return enhancementVariantOverride ?: readerPage?.enhancementKeySuffix.orEmpty()
    }

    protected fun currentEnhancementConfigHash(): String = ImageEnhancementCache.getConfigHash(preferences, enhancementViewport())

    private fun buildEnhancementDataProvider(
        streamFn: (() -> java.io.InputStream)? = null,
        originalData: Any? = null,
    ): (() -> Any?)? {
        fun buffered(stream: (() -> java.io.InputStream)?): (() -> Any?)? {
            return stream?.let { source ->
                {
                    try {
                        source().use { input -> Buffer().readFrom(input) }
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }

        enhancementStreamOverride?.let { enhancedStream ->
            return buffered(enhancedStream)
        }

        readerPage?.let { page ->
            return buffered(page.stream) ?: page.imageUrl?.let { { it } }
        }

        return when (originalData) {
            is ReaderPage -> buffered(originalData.stream) ?: originalData.imageUrl?.let { { it } }
            null -> buffered(streamFn)
            else -> buffered(streamFn) ?: { originalData }
        }
    }

    private fun enqueueEnhancement(
        mId: Long,
        cId: Long,
        pIdx: Int,
        highPriority: Boolean,
        streamFn: (() -> java.io.InputStream)? = null,
        originalData: Any? = null,
        viewport: SeViewport? = enhancementViewport(),
    ): Boolean {
        val dataProvider = buildEnhancementDataProvider(streamFn, originalData) ?: return false
        ImageEnhancer.enhanceLazy(
            context = context.applicationContext,
            mangaId = mId,
            chapterId = cId,
            pageIndex = pIdx,
            highPriority = highPriority,
            pageVariant = enhancementVariant(),
            viewport = viewport,
            dataProvider = dataProvider,
        )
        return true
    }

    fun promoteEnhancementRequest(highPriority: Boolean = true) {
        if (!realCuganEnabled) return

        val mId = readerPage?.chapter?.chapter?.mangaId ?: mangaId
        val cId = readerPage?.chapter?.chapter?.id ?: chapterId
        val pIdx = readerPage?.index ?: pageIndex
        if (pIdx < 0 || mId == -1L || cId == -1L) return

        ImageEnhancementCache.init(context)
        val configHash = currentEnhancementConfigHash()
        val pageVariant = enhancementVariant()

        if (ImageEnhancementCache.getCachedImage(mId, cId, pIdx, configHash, pageVariant) != null) return
        if (ImageEnhancementCache.isSkipped(mId, cId, pIdx, configHash, pageVariant)) return

        enqueueEnhancement(mId, cId, pIdx, highPriority)
    }

    @CallSuper
    open fun onViewClicked() {
        onViewClicked?.invoke()
    }

    open fun onPageSelected(forward: Boolean) {
        // Pruning Logic: Triggered only when this page is actually selected/viewed
        // Pruning Logic: Triggered only when this page is actually selected/viewed
        val mId = readerPage?.chapter?.chapter?.mangaId ?: mangaId
        val cId = readerPage?.chapter?.chapter?.id ?: chapterId
        val pIdx = readerPage?.index ?: pageIndex

        // Update global current page index to help other instances decide if they should self-heal
        if (controlsCurrentPageSelection && pIdx >= 0) {
            currentGlobalPageIndex = pIdx
            ImageEnhancer.reprioritizeAround(pIdx, enhancementVariant())
        }
        if (hasDisplayedImage) notifyVisibleImageDisplayed()

        if (hasDisplayedImage && pIdx >= 0 && mId != -1L && cId != -1L) {
            // 1. Check cache status and update UI
            if (realCuganEnabled) {
                ImageEnhancementCache.init(context)
                val configHash = currentEnhancementConfigHash()

                // Cache reads, validation and spread transforms run on IO through one observer.
                // Selection and the first displayed frame can both arrive for the same binding.
                startEnhancementPolling(mId, cId, pIdx, configHash)
            }

            // 2. Prune others
            ImageEnhancer.cancelRequestsLessThan(context.applicationContext, mId, cId, pIdx)
            ImageEnhancer.cancelRequestsGreaterThan(context.applicationContext, mId, cId, pIdx + preloadSize)
        }

        val readySwapView = processedSwapView?.takeIf { it.isReady }
        with(readySwapView ?: pageView as? SubsamplingScaleImageView) {
            if (this == null) return
            if (isReady) {
                landscapeZoom(forward)
            } else {
                setOnImageEventListener(
                    object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                        override fun onReady() {
                            setupZoom(config)
                            landscapeZoom(forward)
                            this@ReaderPageImageView.onImageLoaded()
                        }

                        override fun onImageLoadError(e: Exception) {
                            this@ReaderPageImageView.onImageLoadError(e)
                        }
                    },
                )
            }
        }
    }

    private fun SubsamplingScaleImageView.landscapeZoom(forward: Boolean) {
        val zoomConfig = config ?: return
        if (
            !zoomConfig.landscapeZoom ||
            zoomConfig.minimumScaleType != SCALE_TYPE_CENTER_INSIDE ||
            sWidth <= sHeight ||
            scale != minScale
        ) {
            return
        }

        val revision = imageRevision
        handler?.postDelayed(500) {
            if (revision != imageRevision || !isAttachedToWindow || !isReady ||
                (pageView !== this && processedSwapView !== this)
            ) {
                return@postDelayed
            }
            val point = when (zoomConfig.zoomStartPosition) {
                ZoomStartPosition.LEFT -> if (forward) PointF(0F, 0F) else PointF(sWidth.toFloat(), 0F)
                ZoomStartPosition.RIGHT -> if (forward) PointF(sWidth.toFloat(), 0F) else PointF(0F, 0F)
                ZoomStartPosition.CENTER -> center ?: return@postDelayed
            }

            val targetScale = height.toFloat() / sHeight.toFloat()
            val animation = animateScaleAndCenter(targetScale, point) ?: return@postDelayed
            animation.withDuration(500)
                .withEasing(EASE_IN_OUT_QUAD)
                .withInterruptible(true)
                .start()
        }
    }

    fun setImage(drawable: Drawable, config: Config) {
        resetDiagnosticDisplay()
        imageRevision++
        hasDisplayedImage = false
        pendingInitialEnhancement = null
        processingJob?.cancel()
        currentCachedFile = null
        enhancedRecoveryCount = 0
        originalStreamFn = null
        currentCacheStamp = null
        currentCacheKey = null
        this.config = config
        updateEnhancementViewport()
        if (drawable is Animatable) {
            prepareAnimatedImageView()
            setAnimatedImage(drawable, config)
        } else {
            prepareNonAnimatedImageView()
            setNonAnimatedImage(drawable, config)
        }
    }

    fun setImage(
        source: BufferedSource,
        isAnimated: Boolean,
        config: Config,
        streamFn: (() -> java.io.InputStream)? = null,
        diagnosticInitialEnhanced: Boolean = false,
        diagnosticInitialConfig: String? = null,
        initialCache: ImageEnhancementCache.DisplayedCache? = null,
    ) {
        resetDiagnosticDisplay(diagnosticInitialEnhanced)
        diagnosticDisplayConfig = diagnosticInitialConfig
        if (diagnosticInitialEnhanced) {
            diagnosticTrace()?.let { trace ->
                diagnosticInitialConfig?.let(trace::configured)
                trace.record(DiagnosticStage.ASSIGNED, "pager_initial")
            }
        }
        imageRevision++
        hasDisplayedImage = false
        pendingInitialEnhancement = null
        processingJob?.cancel()
        currentCachedFile = initialCache?.file
        currentCacheStamp = initialCache?.stamp
        currentCacheKey = initialCache?.key
        enhancedRecoveryCount = 0
        originalStreamFn = streamFn
        this.config = config
        updateEnhancementViewport()
        if (isAnimated) {
            prepareAnimatedImageView()
            setAnimatedImage(source, config)
        } else if (isWebtoon) {
            prepareStripImageView()
            setStripImage(source, config)
        } else {
            prepareNonAnimatedImageView()
            setNonAnimatedImage(source, config, streamFn)
        }
    }

    fun recycle() {
        resetDiagnosticDisplay()
        stripRequest?.dispose()
        stripRequest = null
        imageRevision++
        hasDisplayedImage = false
        pendingInitialEnhancement = null
        updateStatus(null)
        currentCachedFile = null
        currentCacheStamp = null
        currentCacheKey = null
        originalStreamFn = null
        clearProcessedSwapView()
        pageView?.let {
            processingJob?.cancel()
            processingJob = null

            when (it) {
                is SubsamplingScaleImageView -> it.recycle()
                is AppCompatImageView -> it.dispose()
                is WebtoonStripImageView -> it.recycle()
            }
            it.isVisible = false
            enhancedOverlay.setImageBitmap(null)
            enhancedOverlay.isVisible = false
            enhancedBitmap?.recycle()
            enhancedBitmap = null
            isSettingProcessedImage = false
            currentLoadedUri = null
            invalidate()
        }
    }

    /**
     * Check if the image can be panned to the left
     */
    fun canPanLeft(): Boolean = canPan { it.left }

    /**
     * Check if the image can be panned to the right
     */
    fun canPanRight(): Boolean = canPan { it.right }

    /**
     * Check whether the image can be panned.
     * @param fn a function that returns the direction to check for
     */
    private fun canPan(fn: (RectF) -> Float): Boolean {
        (pageView as? SubsamplingScaleImageView)?.let { view ->
            RectF().let {
                view.getPanRemaining(it)
                return fn(it) > 1
            }
        }
        return false
    }

    /**
     * Pans the image to the left by a screen's width worth.
     */
    fun panLeft() {
        pan { center, view -> center.also { it.x -= view.width / view.scale } }
    }

    /**
     * Pans the image to the right by a screen's width worth.
     */
    fun panRight() {
        pan { center, view -> center.also { it.x += view.width / view.scale } }
    }

    /**
     * Pans the image.
     * @param fn a function that computes the new center of the image
     */
    private fun pan(fn: (PointF, SubsamplingScaleImageView) -> PointF) {
        (pageView as? SubsamplingScaleImageView)?.let { view ->

            val target = fn(view.center ?: return, view)
            view.animateCenter(target)!!
                .withEasing(EASE_OUT_QUAD)
                .withDuration(250)
                .withInterruptible(true)
                .start()
        }
    }

    private fun prepareNonAnimatedImageView() {
        clearProcessedSwapView()
        if (pageView is SubsamplingScaleImageView) return
        removeView(pageView)

        pageView = createSubsamplingPageView()
        addView(pageView, MATCH_PARENT, MATCH_PARENT)
        bringEnhancementStatusToFront()
    }

    private fun SubsamplingScaleImageView.setupZoom(config: Config?) {
        // 5x zoom
        maxScale = scale * MAX_ZOOM_SCALE
        setDoubleTapZoomScale(scale * 2)

        when (config?.zoomStartPosition) {
            ZoomStartPosition.LEFT -> setScaleAndCenter(scale, PointF(0F, 0F))
            ZoomStartPosition.RIGHT -> setScaleAndCenter(scale, PointF(sWidth.toFloat(), 0F))
            ZoomStartPosition.CENTER -> setScaleAndCenter(scale, center)
            null -> {}
        }
    }

    private fun setNonAnimatedImage(
        data: Any,
        config: Config,
        streamFn: (() -> java.io.InputStream)? = null,
        allowEnhancement: Boolean = true,
    ) = (pageView as? SubsamplingScaleImageView)?.apply {
        pendingInitialEnhancement = if (allowEnhancement && realCuganEnabled && pageIndex >= 0 && mangaId != -1L) {
            {
                processImageHelper(
                    streamFn = streamFn,
                    originalData = (data as? BitmapDrawable)?.bitmap,
                )
            }
        } else {
            null
        }
        setDoubleTapZoomDuration(config.zoomDuration.getSystemScaledDuration())
        setMinimumScaleType(config.minimumScaleType)
        setMinimumDpi(1) // Just so that very small image will be fit for initial load
        setCropBorders(config.cropBorders)
        setOnImageEventListener(
            object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                override fun onReady() {
                    setupZoom(config)
                    if (isVisibleOnScreen()) landscapeZoom(true)
                    this@ReaderPageImageView.onImageLoaded()
                }

                override fun onImageLoadError(e: Exception) {
                    this@ReaderPageImageView.onImageLoadError(e)
                }
            },
        )

        when (data) {
            is BitmapDrawable -> {
                setImageWithCurrentCrop(ImageSource.bitmap(data.bitmap))
            }
            is BufferedSource -> {
                // Determine hardware config and load stream for SSIV display
                setHardwareConfig(ImageUtil.canUseHardwareBitmap(data))
                setImageWithCurrentCrop(
                    ImageSource.inputStream(data.inputStream()),
                    BookPageImageSource.pictureBounds(data),
                )
                isVisible = true

                return@apply
            }
            else -> {
                throw IllegalArgumentException("Not implemented for class ${data::class.simpleName}")
            }
        }
    }

    private fun SubsamplingScaleImageView.processImageHelper(
        streamFn: (() -> java.io.InputStream)? = null,
        originalData: Any? = null,
    ) {
        if (isSettingProcessedImage) return
        if (!realCuganEnabled) {
            updateStatus(context.stringResource(MR.strings.reader_status_raw))
            return
        }

        // Initialize IDs from readerPage if available, otherwise use properties
        val mId = readerPage?.chapter?.chapter?.mangaId ?: mangaId
        val cId = readerPage?.chapter?.chapter?.id ?: chapterId
        val pIdx = readerPage?.index ?: pageIndex

        if (pIdx < 0 || mId == -1L || cId == -1L) {
            logcat(LogPriority.DEBUG) {
                "ReaderPageImageView: Skipping enhancement, invalid IDs (m=$mId, c=$cId, p=$pIdx)"
            }
            return
        }

        ImageEnhancementCache.init(context)
        val viewport = enhancementViewport()
        val configHash = ImageEnhancementCache.getConfigHash(preferences, viewport)
        val pageVariant = enhancementVariant()

        // The observer also handles an already-cached result. Never decode or transform a cached
        // page inside the UI frame callback, or reset the active image while it is being drawn.
        if (ImageEnhancementCache.isCached(mId, cId, pIdx, configHash, pageVariant)) {
            startEnhancementPolling(mId, cId, pIdx, configHash, originalData, streamFn)
            return
        }

        if (ImageEnhancementCache.isSkipped(mId, cId, pIdx, configHash, pageVariant)) {
            startEnhancementPolling(mId, cId, pIdx, configHash, originalData, streamFn)
            return
        }

        logcat(LogPriority.DEBUG) {
            "ReaderPageImageView: Page $pIdx NOT in cache, starting monitoring (m=$mId, c=$cId, config=$configHash)"
        }

        // Trigger enhancement if it's not already in progress
        val triggerDataProvider = buildEnhancementDataProvider(streamFn, originalData)

        if (triggerDataProvider != null) {
            // A page can have several display variants (Webtoon tall-image segments or
            // split spreads). Only the focused variant is allowed to jump the queue.
            // Treating every variant sharing a page index as visible makes a tall Webtoon
            // image monopolize the worker and delays the pages the reader is scrolling to.
            val isFocusedTarget = ImageEnhancer.isFocusedTarget(pIdx, pageVariant)
            val isInitialTargetPage = currentGlobalPageIndex < 0 && pIdx == ImageEnhancer.targetPageIndex
            val canEnqueueNow = currentGlobalPageIndex >= 0 || isInitialTargetPage

            if (canEnqueueNow) {
                logcat(LogPriority.DEBUG) {
                    "ReaderPageImageView: Triggering enhancement for page $pIdx/$pageVariant. focused=$isFocusedTarget (target=${ImageEnhancer.targetPageIndex})"
                }

                ImageEnhancer.enhanceLazy(
                    context = context.applicationContext,
                    mangaId = mId,
                    chapterId = cId,
                    pageIndex = pIdx,
                    highPriority = isFocusedTarget,
                    pageVariant = pageVariant,
                    viewport = viewport,
                    dataProvider = triggerDataProvider,
                )
            } else {
                logcat(LogPriority.DEBUG) {
                    "ReaderPageImageView: Delaying enhancement enqueue for page $pIdx until initial target page ${ImageEnhancer.targetPageIndex} starts"
                }
            }
        }

        // Simplified polling for the enhanced image in cache
        // Simplified polling for the enhanced image in cache
        startEnhancementPolling(mId, cId, pIdx, configHash, originalData, streamFn)
    }

    /**
     * Start or restart the polling job to monitor enhancement progress and update status.
     */
    private fun startEnhancementPolling(
        mId: Long,
        cId: Long,
        pIdx: Int,
        configHash: String,
        originalData: Any? = null,
        streamFn: (() -> java.io.InputStream)? = null,
    ) {
        val key = EnhancementPollKey(imageRevision, mId, cId, pIdx, enhancementVariant(), configHash)
        val cacheKey = ImageEnhancementCache.CacheKey(mId, cId, pIdx, configHash, key.pageVariant)
        val observedGeneration = ImageEnhancer.recoveryGeneration()
        val profile = preferences.seProfile()
        val viewport = enhancementViewport()
        if (processingKey == key && processingJob?.isActive == true) return
        processingJob?.cancel()
        processingKey = key
        processingJob = viewScope.launchIO {
            val pageVariant = key.pageVariant
            fun bindingIsCurrent() = key.revision == imageRevision && key.pageVariant == enhancementVariant() &&
                observedGeneration == ImageEnhancer.recoveryGeneration() &&
                configHash == currentEnhancementConfigHash() && realCuganEnabled

            fun offerManualRetry(status: EnhancementRecovery.Status) {
                EnhancementDiagnostics.trace(mId, cId, pIdx, pageVariant)?.configured(configHash)
                    ?.record(DiagnosticStage.RETRY, "automatic_rejected;reason=${status.failure.reason};retries=${status.retries}")
                if (status.failure.outcome.persist || status.failure.reason == "recovery_capacity") {
                    updateStatus(context.stringResource(MR.strings.reader_status_raw))
                    return
                }
                updateStatus(context.stringResource(MR.strings.reader_retry_enhancement)) {
                    if (bindingIsCurrent() && ImageEnhancer.reconsider(cacheKey)) {
                        processingJob?.cancel()
                        startEnhancementPolling(mId, cId, pIdx, configHash, originalData, streamFn)
                    }
                }
            }
            val cacheEvents = ImageEnhancementCache.events
                .filter { it.affects(mId, cId, pIdx, configHash, pageVariant) }
                .produceIn(this)
            try {
                var wasEnhancing = false
                var shouldCheckCache = true
                var initialSubmissionAttempted = false
                fun isRelevant(): Boolean {
                    val current = currentGlobalPageIndex
                    return pIdx in current..(current + preloadSize)
                }
                // The queue may legitimately take longer than a minute for a Webtoon page
                // split into several segments. Keep observing while this frame is attached;
                // recycle()/detach cancels this job when it is no longer useful.
                while (isActive && observedGeneration == ImageEnhancer.recoveryGeneration() &&
                    (profile == null || viewport == enhancementViewport())
                ) {
                    val checkedCache = shouldCheckCache
                    if (shouldCheckCache) {
                        shouldCheckCache = false
                        if (ImageEnhancementCache.isSkipped(mId, cId, pIdx, configHash, pageVariant)) {
                            EnhancementDiagnostics.trace(mId, cId, pIdx, pageVariant)?.let { trace ->
                                val marker = ImageEnhancementCache.skipReason(cacheKey)
                                trace.configured(configHash).record(
                                    DiagnosticStage.SKIPPED,
                                    "existing_marker;category=${marker?.outcome?.category};reason=${marker?.reason};retry=not_allowed",
                                )
                            }
                            withUIContext { updateStatus(context.stringResource(MR.strings.reader_status_raw)) }
                            return@launchIO
                        }
                        val file = ImageEnhancementCache.getCachedImage(mId, cId, pIdx, configHash, pageVariant)
                        if (file != null) {
                            val readStatus = ImageEnhancer.recoveryStatus(cacheKey)?.takeIf {
                                when (it.failure.reason) {
                                    "viewer_cache_read", "viewer_cache_out_of_memory", "visual_replacement_failed" -> true
                                    else -> false
                                }
                            }
                            if (readStatus != null) {
                                if (!readStatus.canRetry) {
                                    offerManualRetry(readStatus)
                                    return@launchIO
                                }
                                delay((readStatus.readyAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                                if (!bindingIsCurrent() || !isRelevant() ||
                                    !ImageEnhancer.claimCacheReadRetry(cacheKey, observedGeneration)
                                ) return@launchIO
                            }
                            val stamp = ImageEnhancementCache.fileStamp(file)
                            val alreadyDisplayed = withUIContext {
                                if (key.revision == imageRevision && currentLoadedUri == file.toURI().toString()) {
                                    updateStatus(context.stringResource(MR.strings.reader_status_processed))
                                    true
                                } else {
                                    false
                                }
                            }
                            if (alreadyDisplayed) return@launchIO
                            logcat(LogPriority.DEBUG) {
                                "ReaderPageImageView: Page $pIdx/$pageVariant found in cache after cache event: ${file.absolutePath}"
                            }
                            val diagnostic = EnhancementDiagnostics.trace(mId, cId, pIdx, pageVariant)
                                ?.configured(configHash)
                            diagnostic?.record(DiagnosticStage.READ_STARTED, "viewer_cache")
                            val transformedSource = enhancedImageSourceFactory?.invoke(file)
                            if (transformedSource != null) {
                                ImageEnhancer.cacheReadRecovered(cacheKey, observedGeneration)
                                diagnostic?.record(DiagnosticStage.RECOVERED, "viewer_transformed")
                                withUIContext {
                                    if (bindingIsCurrent()) {
                                        // A composed image can fail independently of this cache file.
                                        setProcessedSource(file, transformedSource = transformedSource, cacheKey = cacheKey)
                                    } else {
                                        diagnostic?.record(DiagnosticStage.STALE, "viewer_revision_changed")
                                        transformedSource.close()
                                    }
                                }
                                return@launchIO
                            }

                            var readFailure: EnhancementOutcome? = null
                            val source = ImageEnhancementCache.readCachedImage(file) { readFailure = it }

                            if (source != null) {
                                ImageEnhancer.cacheReadRecovered(cacheKey, observedGeneration)
                                diagnostic?.record(DiagnosticStage.RECOVERED, "viewer_cache")
                                withUIContext {
                                    if (bindingIsCurrent()) {
                                        setProcessedSource(file, transformedSource = source, stamp = stamp, cacheKey = cacheKey)
                                    } else {
                                        diagnostic?.record(DiagnosticStage.STALE, "viewer_revision_changed")
                                        source.close()
                                    }
                                }
                                return@launchIO
                            } else {
                                diagnostic?.record(DiagnosticStage.FAILED, "viewer_cache_invalid_or_unreadable")
                                readFailure?.let {
                                    val invalidationFailed = it == EnhancementOutcome.CACHE_INTEGRITY &&
                                        ImageEnhancementCache.fileStamp(file)?.let { current -> current == stamp } == true
                                    ImageEnhancer.cacheFailure(
                                        cacheKey, observedGeneration,
                                        if (invalidationFailed) EnhancementOutcome.UNKNOWN else it,
                                        when {
                                            invalidationFailed -> "viewer_cache_read"
                                            it == EnhancementOutcome.CACHE_INTEGRITY -> "cache_corrupt_invalidated"
                                            else -> "viewer_cache_read"
                                        },
                                    )
                                    if (it != EnhancementOutcome.CACHE_INTEGRITY || invalidationFailed) {
                                        shouldCheckCache = true
                                        continue
                                    }
                                }
                            }
                        }
                    }

                    // Check progress status
                    if (ImageEnhancer.isActivelyProcessing(mId, cId, pIdx, pageVariant)) {
                        wasEnhancing = true
                        updateStatus(context.activeEnhancementLabel(mId, cId, pIdx, pageVariant))
                    } else if (ImageEnhancer.hasRequest(mId, cId, pIdx, pageVariant)) {
                        if (!wasEnhancing) {
                            updateStatus(context.stringResource(MR.strings.reader_status_queued))
                        } else {
                            updateStatus(context.stringResource(MR.strings.reader_status_finishing))
                        }
                    } else {
                        if (configHash != currentEnhancementConfigHash() || !realCuganEnabled) return@launchIO
                        // Completion notifications can be lost at a timeout boundary. Check the
                        // committed result before requeueing work or falling back to a RAW label.
                        if (!checkedCache) {
                            shouldCheckCache = true
                            continue
                        }
                        // Not in queue, not cached - might need to re-enqueue
                        val recovery = ImageEnhancer.recoveryStatus(cacheKey)
                        if (recovery != null && !recovery.canRetry) {
                            offerManualRetry(recovery)
                            return@launchIO
                        }
                        if (!isRelevant() || (recovery == null && initialSubmissionAttempted)) {
                            recovery?.let {
                                EnhancementDiagnostics.trace(mId, cId, pIdx, pageVariant)?.configured(configHash)
                                    ?.record(DiagnosticStage.RETRY, "automatic_rejected;reason=outside_preload_window;retries=${it.retries}")
                            }
                            updateStatus(context.stringResource(MR.strings.reader_status_raw))
                            return@launchIO
                        }
                        if (recovery != null) {
                            delay((recovery.readyAt - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                            if (!bindingIsCurrent() || !isRelevant()) return@launchIO
                        }
                        if (!ImageEnhancementCache.isSkipped(mId, cId, pIdx, configHash, pageVariant)) {
                            initialSubmissionAttempted = true
                            val isCurrent = ImageEnhancer.isFocusedTarget(pIdx, pageVariant)
                            if (!enqueueEnhancement(
                                mId,
                                cId,
                                pIdx,
                                highPriority = isCurrent,
                                originalData = originalData,
                                streamFn = streamFn,
                                viewport = viewport,
                            )) {
                                updateStatus(context.stringResource(MR.strings.reader_status_raw))
                                return@launchIO
                            }
                        }
                    }

                    val event = withTimeoutOrNull(500) {
                        cacheEvents.receive()
                    }
                    if (event is ImageEnhancementCache.CacheEvent.Saved) {
                        EnhancementDiagnostics.trace(mId, cId, pIdx, pageVariant)
                            ?.configured(configHash)?.record(DiagnosticStage.VIEWER_CACHE_EVENT)
                    }
                    shouldCheckCache = event is ImageEnhancementCache.CacheEvent.Saved ||
                        event is ImageEnhancementCache.CacheEvent.Skipped ||
                        !ImageEnhancer.hasRequest(mId, cId, pIdx, pageVariant)
                }
            } catch (_: CancellationException) {
                return@launchIO
            } catch (e: Exception) {
                android.util.Log.e("ReaderPageImageView", "Error in polling for page $pIdx", e)
                ImageEnhancer.cacheFailure(cacheKey, observedGeneration, EnhancementOutcome.UNKNOWN, "viewer_cache_read")
                ImageEnhancer.recoveryStatus(cacheKey)?.let(::offerManualRetry)
            } catch (e: OutOfMemoryError) {
                // Enhancement is optional; retain the original if a cached replacement is too large.
                logcat(LogPriority.ERROR, e) { "ReaderPageImageView: Not enough memory for enhanced page $pIdx" }
                ImageEnhancer.cacheFailure(cacheKey, observedGeneration, EnhancementOutcome.MEMORY_PRESSURE, "viewer_cache_out_of_memory")
                ImageEnhancer.recoveryStatus(cacheKey)?.let(::offerManualRetry)
            } finally {
                // SharedFlow never completes. Its producer must not keep a finished observer alive.
                cacheEvents.cancel()
            }
        }
    }

    private fun prepareStripImageView() {
        if (pageView is WebtoonStripImageView) return
        clearProcessedSwapView()
        removeView(pageView)

        pageView = WebtoonStripImageView(context)
        addView(pageView, MATCH_PARENT, WRAP_CONTENT)
        bringEnhancementStatusToFront()
    }

    private fun setStripImage(data: BufferedSource, config: Config, enhancedConfig: String? = null) {
        val view = pageView as? WebtoonStripImageView ?: return
        view.onReload = { requestStrips(view, data, config, isReload = true, enhancedConfig = enhancedConfig) }
        requestStrips(view, data, config, isReload = false, enhancedConfig = enhancedConfig)
    }

    private fun requestStrips(
        view: WebtoonStripImageView,
        data: BufferedSource,
        config: Config,
        isReload: Boolean,
        enhancedConfig: String?,
    ) {
        // A recycled view is reused for another page, where a request still running for the old one must not land
        stripRequest?.dispose()
        val diagnostics = diagnosticTrace()
        enhancedConfig?.let { diagnostics?.configured(it) }
        val revision = imageRevision
        stripRequest = ImageRequest.Builder(context)
            // Peeking leaves the data whole for decoding again after the strips were freed off screen
            .data(data.peek())
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .target(
                onSuccess = { result ->
                    view.setImage(result as ImageDecoder.StripsImage)
                    if (revision == imageRevision && pageView === view) {
                        if (diagnosticDisplayConfig != enhancedConfig) diagnosticDrawnFor = null
                        diagnosticDisplayConfig = enhancedConfig
                        diagnosticEnhanced = enhancedConfig != null
                        if (diagnosticEnhanced) diagnostics?.record(
                            DiagnosticStage.RECOVERED, "webtoon_strips_decoded", result.width, result.height,
                        )
                    } else {
                        diagnostics?.record(DiagnosticStage.STALE, "strip_revision_changed")
                    }
                    if (!isReload) {
                        view.isVisible = true
                        onImageLoaded()
                    }
                },
            )
            .listener(
                onError = { _, result ->
                    onImageLoadError(result.throwable)
                },
            )
            .size(ViewSizeResolver(this))
            .precision(Precision.INEXACT)
            .cropBorders(config.cropBorders)
            .webtoonStrips(true)
            .crossfade(false)
            .build()
            .let(context.imageLoader::enqueue)
    }

    private fun prepareAnimatedImageView() {
        if (pageView is AppCompatImageView) return
        clearProcessedSwapView()
        removeView(pageView)

        pageView = if (isWebtoon) {
            AppCompatImageView(context)
        } else {
            PhotoView(context)
        }.apply {
            adjustViewBounds = true
            if (this is PhotoView) {
                setScaleLevels(1F, 2F, MAX_ZOOM_SCALE)
                setOnDoubleTapListener(
                    object : GestureDetector.SimpleOnGestureListener() {
                        override fun onDoubleTap(e: MotionEvent): Boolean {
                            if (scale > 1F) {
                                setScale(1F, e.x, e.y, true)
                            } else {
                                setScale(2F, e.x, e.y, true)
                            }
                            return true
                        }

                        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                            this@ReaderPageImageView.onViewClicked()
                            return super.onSingleTapConfirmed(e)
                        }
                    },
                )
                setOnScaleChangeListener { _, _, _ ->
                    this@ReaderPageImageView.onScaleChanged(scale)
                }
            }
            setOnClickListener { this@ReaderPageImageView.onViewClicked() }
        }
        addView(pageView, MATCH_PARENT, MATCH_PARENT)
        bringEnhancementStatusToFront()
    }

    private fun setAnimatedImage(
        data: Any,
        config: Config,
    ) = (pageView as? AppCompatImageView)?.apply {
        if (this is PhotoView) {
            setZoomTransitionDuration(config.zoomDuration.getSystemScaledDuration())
        }

        val request = ImageRequest.Builder(context)
            .data(data)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .target(
                onSuccess = { result ->
                    val drawable = result.asDrawable(context.resources)
                    setImageDrawable(drawable)
                    (drawable as? Animatable)?.start()
                    isVisible = true
                    this@ReaderPageImageView.onImageLoaded()
                },
            )
            .listener(
                onError = { _, result ->
                    onImageLoadError(result.throwable)
                },
            )
            .crossfade(false)
            .build()
        context.imageLoader.enqueue(request)
    }

    private fun Int.getSystemScaledDuration(): Int {
        return (this * context.animatorDurationScale).toInt().coerceAtLeast(1)
    }

    /**
     * All of the config except [zoomDuration] will only be used for non-animated image.
     */
    data class Config(
        val zoomDuration: Int,
        val minimumScaleType: Int = SCALE_TYPE_CENTER_INSIDE,
        val cropBorders: Boolean = false,
        val zoomStartPosition: ZoomStartPosition = ZoomStartPosition.CENTER,
        val landscapeZoom: Boolean = false,
    )

    enum class ZoomStartPosition {
        LEFT,
        CENTER,
        RIGHT,
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        imageRevision++
        currentCachedFile = null
        currentCacheStamp = null
        currentCacheKey = null
        processingJob?.cancel()
        processingJob = null

        enhancedOverlay.setImageBitmap(null)
        enhancedBitmap?.recycle()
        enhancedBitmap = null
        isSettingProcessedImage = false
        currentLoadedUri = null
        clearProcessedSwapView()
    }

    companion object {
        var currentGlobalPageIndex: Int = -1

        /**
         * Global semaphore to serialize image decoding.
         * Native HEIF decoders on some devices are not thread-safe and can SIGSEGV if used concurrently.
         */
        val decodeSemaphore = Semaphore(1) // Make public if needed, or keep private if only used here
    }
}

private const val MAX_ZOOM_SCALE = 5F
private const val PROCESSED_SWAP_DURATION_MS = 280L
