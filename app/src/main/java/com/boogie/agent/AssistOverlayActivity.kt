package com.boogie.agent

import kotlinx.coroutines.flow.first

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

class AssistOverlayActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FROM_SESSION = "from_assist_session"
    }

    private lateinit var prefs: PrefsManager
    private lateinit var pal: ExpressivePalette

    private lateinit var rootFrame: FrameLayout
    private lateinit var scrimView: View
    private lateinit var edgeGlowView: AssistEdgeGlowView
    private lateinit var lassoView: AssistLassoView
    private lateinit var lassoHintPill: TextView
    private lateinit var bottomColumn: LinearLayout
    private lateinit var feedScroll: ScrollView
    private lateinit var feedList: LinearLayout
    private lateinit var attachScroll: HorizontalScrollView
    private lateinit var attachRow: LinearLayout
    private lateinit var modeSwitchGroup: Md3eConnectedGroup
    private lateinit var chatsChipBtn: LinearLayout
    private lateinit var chatsChipIconIv: ImageView
    private lateinit var chatsChipLabelTv: TextView
    private lateinit var chatsChipChevronTv: TextView
    private lateinit var newChatIconBtn: FrameLayout
    private lateinit var openInChatIconBtn: Md3eCircleIconButton
    private lateinit var sessionPickerCard: LinearLayout
    private lateinit var sessionPickerCountTv: TextView
    private lateinit var sessionPickerSearchWrap: LinearLayout
    private lateinit var sessionPickerSearchEt: EditText
    private lateinit var sessionPickerSearchClearTv: TextView
    private lateinit var sessionPickerScroll: ScrollView
    private lateinit var sessionPickerList: LinearLayout
    private lateinit var topChipRow: LinearLayout
    private lateinit var dockView: LinearLayout
    private lateinit var lassoBtn: FrameLayout
    private lateinit var lassoIcon: ImageView
    private lateinit var clipBtn: FrameLayout
    private lateinit var micBtn: FrameLayout
    private lateinit var inputEt: EditText
    private lateinit var sendBtn: FrameLayout
    private lateinit var sendIcon: ImageView

    private val pendingAttachments = mutableListOf<ChatAttachment>()
    private var isAgentMode = false
    private var isLassoActive = false
    private var isDismissing = false
    private var hasEntered = false
    private var isImeAnimating = false
    private var topInsetPx = 0
    private var navBottomPx = 0
    private var feedAutoScrollPaused = false
    private var lastFeedAutoScrollY = 0
    private var currentImeLiftPx = 0
    private var feedMaxHeightPx = 0
    private data class PickerRowRef(
        val sessionId: String,
        val isPinned: Boolean,
        val row: LinearLayout,
        val index: Int,
        val count: Int,
        val iconView: View,
        val titleTv: TextView
    )

    private var sessionPickerMaxHeightPx = 0
    private var currentPickerHeightPx = 0
    private var targetPickerHeightPx = 0
    private var pickerHeightAnimator: android.animation.ValueAnimator? = null
    private var pinFeedOnNextLayout = false
    private var isSessionPickerOpen = false
    private var switchAnimGen = 0
    private var sessionPickerQuery = ""
    private val pickerDotAnimators = mutableListOf<android.animation.ObjectAnimator>()
    private val pickerRowRefs = mutableListOf<PickerRowRef>()
    private val pickerTimeFmt = SimpleDateFormat("dd MMM, HH:mm", Locale("ru"))
    private val pickerWsRegex = Regex("\\s+")
    private val homeScreenCueRegex = Regex(
        """(рабоч\w*\s+стол|домашн\w*\s+экран|виджет|иконк|ярлык|\bэкран\w*|какие\s+прилож\w*\s+(?:тут|здесь|на\s+экране|установлен))""",
        RegexOption.IGNORE_CASE
    )
    private val screenContextCueRegex = Regex(
        """(на\s+экране|с\s+экрана|по\s+экрану|что\s+на\s+экране|\bскрин\w*|(?<![А-Яа-яЁёA-Za-z0-9_])(?:тут|здесь|сверху|снизу|выше|ниже)(?![А-Яа-яЁёA-Za-z0-9_])|что\s+(?:тут|здесь|там|это|за\s+(?:прилож|сайт|окно|страниц|чат|пост|текст|бот|ошибк|песн|трек|чел|канал))|кто\s+(?:это|тут|здесь|он|она|они)(?![А-Яа-яЁёA-Za-z0-9_])|(?:этот|эта|это|эти|этого|этой|этом|эту|этих|текущ\w*|открыт\w*)\s+(?:экран\w*|страниц\w*|сайт\w*|вкладк\w*|прилож\w*|пост\w*|чат\w*|диалог\w*|переписк\w*|сообщен\w*|коммент\w*|текст\w*|стать\w*|видео|ролик\w*|фото|картинк\w*|анкет\w*|задач\w*|пример\w*|уравнен\w*|ошибк\w*|код\w*)|(?<![А-Яа-яЁёA-Za-z0-9_])(?:перевед\w*|перевод|перескаж\w*|резюмир\w*|резюме|суммариз\w*)(?![А-Яа-яЁёA-Za-z0-9_])|(?:что\s+(?:ему|ей|им)?\s*ответить|ответь\s+(?:ему|ей|им|на\s+(?:это|сообщен|коммент))|помоги\s+ответить|напиши\s+ответ|подскажи\s+ответ)|(?:объясни|проверь|исправь|реши|разбери|перепиши|оцени)\s+(?:это|что\s+тут|что\s+здесь|текст|задач\w*|пример\w*|уравнен\w*|решени\w*|код|ошибк\w*|сообщен\w*)|^(?:объясни|проверь|исправь|реши|разбери|ответь|кратко|правда\??|норм\??)[\s!?.,]*$|(?<![А-Яа-яЁёA-Za-z0-9_])(?:этот|эта|это|эти|этого|этой|этом|эту|этих)(?![А-Яа-яЁёA-Za-z0-9_]))""",
        RegexOption.IGNORE_CASE
    )
    private val handleTokenRegex = Regex("@[A-Za-z0-9_]{3,}")
    private val domainWordRegex = Regex("[a-z0-9]{4,}")

    private var activeChatJob: Job? = null
    private var activeReveal: CloudRevealController? = null
    private var overlaySessionId: String? = null
    private var overlaySessionTitle: String = ""
    private var handedOffToMain: Boolean = false
    private var minimizedToBackground: Boolean = false
    private var isOverlayStreaming: Boolean = false

    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dpF(v: Float): Float = v * density

    private val pickMediaLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) importPickedUris(uris)
    }

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotEmpty()) {
                val cur = inputEt.text?.toString().orEmpty()
                val next = if (cur.isBlank()) spoken else "$cur $spoken"
                inputEt.setText(next)
                inputEt.setSelection(next.length)
                updateSendState()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        prefs = PrefsManager(this)
        pal = DynamicTheme.getPalette(this)
        feedMaxHeightPx = (resources.displayMetrics.heightPixels * 0.72f).toInt()
        sessionPickerMaxHeightPx = (resources.displayMetrics.heightPixels * 0.22f).toInt().coerceIn(dp(132), dp(215))

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }

        buildUi()
        setContentView(rootFrame)
        setupSmoothInsets()
        val pendingSid = AssistBackgroundManager.getPendingSessionId()
        if (!pendingSid.isNullOrBlank()) {
            restorePendingOverlaySession(pendingSid)
        }
        playEnterAnimation()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val pendingSid = AssistBackgroundManager.getPendingSessionId()
        if (!pendingSid.isNullOrBlank()) {
            closeSessionPicker(animate = false)
            if (overlaySessionId != pendingSid || feedList.childCount == 0) {
                restorePendingOverlaySession(pendingSid)
            } else {
                AssistBackgroundManager.onOverlayOpened(pendingSid)
                updateChatsChipUi(animateActions = false)
            }
            isDismissing = false
            minimizedToBackground = false
            playEnterAnimation()
        } else {
            resetForNewChat(cancelStream = false)
        }
    }

    private fun resetForNewChat(cancelStream: Boolean = false) {
        switchAnimGen++
        feedScroll.animate().cancel()
        feedScroll.alpha = 1f
        feedScroll.translationX = 0f
        for (i in 0 until feedList.childCount) feedList.getChildAt(i)?.animate()?.cancel()
        activeChatJob?.cancel()
        activeChatJob = null
        activeReveal?.cancel()
        activeReveal = null
        val prevSid = overlaySessionId
        if (!prevSid.isNullOrBlank()) {
            AssistBackgroundManager.markSessionViewed(prevSid)
            if (cancelStream && !handedOffToMain) {
                ChatStreamHub.cancel(prevSid, savePartial = true)
            }
        }
        isOverlayStreaming = false
        handedOffToMain = false
        minimizedToBackground = false
        overlaySessionId = null
        overlaySessionTitle = ""
        ChatNotificationManager.clearActiveAssistSession()
        isDismissing = false
        hasEntered = false
        closeSessionPicker(animate = false)
        if (isLassoActive) setLassoMode(false)
        pendingAttachments.clear()
        refreshAttachmentsUi()
        inputEt.setText("")
        feedList.removeAllViews()
        feedScroll.visibility = View.GONE
        updateChatsChipUi(animateActions = false)
        updateSendState()
        playEnterAnimation()
    }

    private fun restorePendingOverlaySession(sessionId: String, animateSwitch: Boolean = false) {
        val sess = ChatHistoryStore.getSession(this, sessionId)
        if (sess == null) {
            AssistBackgroundManager.markSessionViewed(sessionId)
            return
        }
        val prevSid = overlaySessionId
        val shouldAnimateOut = animateSwitch && prevSid != null && prevSid != sessionId && feedList.childCount > 0
        val shouldAnimateIn = animateSwitch && prevSid != sessionId
        val gen = ++switchAnimGen
        val shiftPx = (resources.displayMetrics.widthPixels * 0.30f).coerceAtLeast(dpF(96f))

        feedScroll.animate().cancel()
        AssistBackgroundManager.onOverlayOpened(sessionId)
        activeChatJob?.cancel()
        activeChatJob = null
        activeReveal?.cancel()
        activeReveal = null
        isOverlayStreaming = false
        handedOffToMain = false
        minimizedToBackground = false
        overlaySessionId = sessionId
        overlaySessionTitle = sess.title.trim()
        prefs.lastSessionId = sessionId
        ChatNotificationManager.setActiveAssistSession(this, sessionId)
        if (isAgentMode) {
            isAgentMode = false
            updateModeChip()
        }
        if (isSessionPickerOpen) {
            updatePickerSelectionHighlights(sessionId)
            updateChatsChipUi(animateActions = false)
        }

        fun pinFeedScrollToBottomNow() {
            val child = feedScroll.getChildAt(0) ?: return
            val maxY = (child.bottom + feedScroll.paddingBottom - feedScroll.height).coerceAtLeast(0)
            lastFeedAutoScrollY = maxY
            feedScroll.scrollTo(0, maxY)
        }

        fun applyRestoredSession(animateIncoming: Boolean) {
            if (gen != switchAnimGen || isFinishing || isDestroyed) return
            for (i in 0 until feedList.childCount) feedList.getChildAt(i)?.animate()?.cancel()
            feedList.removeAllViews()

            val msgs = sess.messages.toList()
            for (m in msgs) {
                if (m.role == "user") {
                    appendUserBubbleToFeed(m.body, m.attachments, animate = false)
                } else {
                    val (hTv, contentBox, _) = appendAiCardToFeed(m.header.ifBlank { "Niobi" }, animate = false)
                    contentBox.tag = m.body
                    (hTv.parent as? android.view.ViewGroup)?.findViewWithTag<View>("ai_copy_btn")?.visibility =
                        if (m.body.isNotBlank()) View.VISIBLE else View.GONE
                    if (m.body.isNotBlank()) {
                        MarkdownRenderer.renderInto(this, contentBox, m.body, pal, isSelectable = true)
                    }
                }
            }

            val liveFlow = ChatStreamHub.getStreamFlow(sessionId)
            if (liveFlow != null && liveFlow.value.status == HubStreamStatus.RUNNING) {
                val curState = liveFlow.value
                val (hTv, contentBox, streamTv) = appendAiCardToFeed(
                    curState.header.ifBlank { "Niobi • думаю..." },
                    animate = false
                )
                feedAutoScrollPaused = false
                val reveal = CloudRevealController(
                    scope = lifecycleScope,
                    bodyTv = streamTv,
                    baseTextColor = pal.onSurface,
                    cloudTintColor = pal.primary,
                    density = density,
                    waitingIndicator = true,
                    onContentGrew = { scrollFeedToBottomIfNearEnd() }
                ).start()
                if (curState.snapshot.isNotEmpty()) {
                    reveal.updateTarget(curState.snapshot)
                }
                activeReveal = reveal
                attachOverlayStreamCollector(
                    sid = sessionId,
                    streamFlow = liveFlow,
                    hTv = hTv,
                    contentBox = contentBox,
                    reveal = reveal,
                    fallbackPrompt = curState.userDisplayPrompt,
                    fallbackAtts = curState.attachments
                )
            } else {
                AssistBackgroundManager.markSessionViewed(sessionId)
                updateSendState()
            }

            if (feedList.childCount == 0) {
                feedScroll.visibility = View.GONE
                feedScroll.alpha = 1f
                feedScroll.translationX = 0f
                updateChatsChipUi(animateActions = true)
                if (animateSwitch && isSessionPickerOpen) {
                    closeSessionPicker(animate = true)
                }
                return
            }

            feedAutoScrollPaused = false
            showFeed()
            if (animateIncoming) {
                feedScroll.alpha = 0f
                feedScroll.translationX = -shiftPx
                val vto = feedScroll.viewTreeObserver
                if (vto.isAlive) {
                    vto.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                        override fun onPreDraw(): Boolean {
                            val curVto = feedScroll.viewTreeObserver
                            if (curVto.isAlive) curVto.removeOnPreDrawListener(this)
                            if (gen != switchAnimGen || isFinishing || isDestroyed) return true
                            pinFeedScrollToBottomNow()
                            feedScroll.animate()
                                .alpha(1f)
                                .translationX(0f)
                                .setDuration(240L)
                                .setInterpolator(DecelerateInterpolator(2.4f))
                                .withLayer()
                                .withEndAction {
                                    if (gen != switchAnimGen || isFinishing || isDestroyed) return@withEndAction
                                    feedScroll.alpha = 1f
                                    feedScroll.translationX = 0f
                                    if (isSessionPickerOpen) {
                                        closeSessionPicker(animate = true)
                                    }
                                }
                                .start()
                            return true
                        }
                    })
                    feedScroll.requestLayout()
                } else {
                    feedScroll.alpha = 1f
                    feedScroll.translationX = 0f
                    scrollFeedToBottom()
                    if (isSessionPickerOpen) closeSessionPicker(animate = true)
                }
            } else {
                feedScroll.alpha = 1f
                feedScroll.translationX = 0f
                scrollFeedToBottom()
                if (!animateSwitch && isSessionPickerOpen) closeSessionPicker(animate = false)
            }
        }

        if (shouldAnimateOut) {
            if (feedScroll.visibility != View.VISIBLE) feedScroll.visibility = View.VISIBLE
            feedScroll.animate()
                .alpha(0f)
                .translationX(shiftPx)
                .setDuration(155L)
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.7f))
                .withLayer()
                .withEndAction {
                    if (gen != switchAnimGen || isFinishing || isDestroyed) return@withEndAction
                    applyRestoredSession(animateIncoming = true)
                }
                .start()
        } else {
            applyRestoredSession(animateIncoming = shouldAnimateIn)
        }
    }

    private fun playEnterAnimation() {
        bottomColumn.animate().cancel()
        scrimView.animate().cancel()
        bottomColumn.visibility = View.INVISIBLE
        scrimView.alpha = 0f
        bottomColumn.post {
            val startY = (bottomColumn.height.takeIf { it > 0 } ?: dp(140)) + dp(56)
            bottomColumn.translationY = startY.toFloat()
            bottomColumn.visibility = View.VISIBLE
            edgeGlowView.setVisibleTarget(true)
            scrimView.animate().alpha(1f).setDuration(240L).start()
            bottomColumn.animate()
                .translationY(-currentImeLiftPx.toFloat())
                .setDuration(290L)
                .setInterpolator(DecelerateInterpolator(2.3f))
                .withEndAction { hasEntered = true }
                .start()
        }
    }

    private fun setupSmoothInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInsetPx = sys.top
            navBottomPx = sys.bottom
            bottomColumn.setPadding(dp(12), dp(8), dp(12), navBottomPx + dp(12))
            (lassoHintPill.layoutParams as? FrameLayout.LayoutParams)?.topMargin = topInsetPx + dp(14)
            lassoHintPill.requestLayout()
            if (!isImeAnimating && !isDismissing && hasEntered) {
                val lift = (ime.bottom - navBottomPx).coerceAtLeast(0)
                currentImeLiftPx = lift
                bottomColumn.translationY = -lift.toFloat()
                updateFeedMaxHeight()
            }
            insets
        }

        ViewCompat.setWindowInsetsAnimationCallback(
            rootFrame,
            object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_STOP) {
                override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        isImeAnimating = true
                    }
                }

                override fun onProgress(
                    insets: WindowInsetsCompat,
                    runningAnimations: MutableList<WindowInsetsAnimationCompat>
                ): WindowInsetsCompat {
                    if (!isDismissing) {
                        val imeB = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                        val navB = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
                        val lift = (imeB - navB).coerceAtLeast(0)
                        currentImeLiftPx = lift
                        bottomColumn.animate().cancel()
                        bottomColumn.translationY = -lift.toFloat()
                        updateFeedMaxHeight()
                    }
                    return insets
                }

                override fun onEnd(animation: WindowInsetsAnimationCompat) {
                    if ((animation.typeMask and WindowInsetsCompat.Type.ime()) != 0) {
                        isImeAnimating = false
                        if (currentImeLiftPx > 0 && feedScroll.visibility == View.VISIBLE) {
                            scrollFeedToBottom()
                        }
                    }
                }
            }
        )
    }

    private fun computeAvailableContentHeightPx(): Int {
        val screenH = resources.displayMetrics.heightPixels
        val chipH = if (::topChipRow.isInitialized && topChipRow.height > 0) topChipRow.height else dp(38)
        val dockH = if (::dockView.isInitialized && dockView.height > 0) dockView.height else dp(56)
        val attH = if (::attachScroll.isInitialized && attachScroll.visibility == View.VISIBLE) {
            if (attachScroll.height > 0) attachScroll.height + dp(6) else dp(58)
        } else 0
        val chromeH = chipH + dockH + attH + dp(34)
        return (screenH - topInsetPx - navBottomPx - currentImeLiftPx - chromeH).coerceAtLeast(dp(170))
    }

    private fun computePickerListMaxHeightPx(totalAvail: Int): Int {
        val screenH = resources.displayMetrics.heightPixels
        val hasMessages = ::feedList.isInitialized && feedList.childCount > 0
        val minFeedH = when {
            !hasMessages -> 0
            currentImeLiftPx > 0 -> dp(84)
            else -> dp(126)
        }
        val baseCap = if (hasMessages) {
            (screenH * 0.22f).toInt().coerceIn(dp(132), dp(215))
        } else {
            (screenH * 0.34f).toInt().coerceIn(dp(160), dp(300))
        }
        val overhead = dp(48) + (if (::sessionPickerSearchWrap.isInitialized && sessionPickerSearchWrap.visibility == View.VISIBLE) dp(38) else 0)
        return (totalAvail - minFeedH - overhead).coerceAtLeast(dp(72)).coerceAtMost(baseCap)
    }

    private fun applyFeedMaxHeightForPicker(pickerOccupiedPx: Int, forceRequest: Boolean = false) {
        val screenH = resources.displayMetrics.heightPixels
        val totalAvail = computeAvailableContentHeightPx()
        val cap = (screenH * 0.74f).toInt()
        val minFeed = if (currentImeLiftPx > 0) dp(80) else dp(96)
        val next = (totalAvail - pickerOccupiedPx).coerceIn(minFeed, cap)
        if (forceRequest || abs(next - feedMaxHeightPx) >= dp(2)) {
            feedMaxHeightPx = next
            feedScroll.requestLayout()
        }
    }

    private fun updateFeedMaxHeight() {
        val totalAvail = computeAvailableContentHeightPx()
        val nextPickerListCap = computePickerListMaxHeightPx(totalAvail)
        if (abs(nextPickerListCap - sessionPickerMaxHeightPx) >= dp(4)) {
            sessionPickerMaxHeightPx = nextPickerListCap
            if (::sessionPickerScroll.isInitialized) {
                sessionPickerScroll.requestLayout()
            }
        }
        if (isSessionPickerOpen && pickerHeightAnimator?.isRunning != true && ::sessionPickerCard.isInitialized && sessionPickerCard.visibility == View.VISIBLE) {
            val nextCardH = measurePickerTargetHeightPx()
            if (abs(nextCardH - currentPickerHeightPx) >= dp(4)) {
                currentPickerHeightPx = nextCardH
                targetPickerHeightPx = nextCardH
                (sessionPickerCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    lp.height = nextCardH
                    lp.bottomMargin = dp(6)
                    sessionPickerCard.layoutParams = lp
                }
            }
        }
        val occupied = if (currentPickerHeightPx > 0) currentPickerHeightPx + dp(6) else 0
        applyFeedMaxHeightForPicker(occupied)
    }

    private fun buildUi() {
        rootFrame = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }

        scrimView = View(this).apply {
            setBackgroundColor(Color.argb(42, 0, 0, 0))
            alpha = 0f
            setOnClickListener {
                when {
                    isLassoActive -> setLassoMode(false)
                    isSessionPickerOpen -> closeSessionPicker(animate = true)
                    else -> dismissSmoothly()
                }
            }
        }
        rootFrame.addView(scrimView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        lassoView = AssistLassoView(this, pal) { rectF -> handleLassoSelection(rectF) }.apply {
            visibility = View.GONE
        }
        rootFrame.addView(lassoView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        edgeGlowView = AssistEdgeGlowView(this)
        rootFrame.addView(edgeGlowView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        lassoHintPill = TextView(this).apply {
            text = "Обведи область на экране"
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(pal.onSurface)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.argb(236, Color.red(pal.surfaceContainerHigh), Color.green(pal.surfaceContainerHigh), Color.blue(pal.surfaceContainerHigh)))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), pal.primary)
            }
            elevation = dp(8).toFloat()
            visibility = View.GONE
            alpha = 0f
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = dp(42) }
        }
        rootFrame.addView(lassoHintPill)

        bottomColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(20))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            isClickable = false
        }

        feedScroll = object : ScrollView(this) {
            private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            }
            private val fadeTopPx = dpF(195f)
            private val fadeBotPx = dpF(36f)

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = MeasureSpec.makeMeasureSpec(feedMaxHeightPx.coerceAtLeast(dp(80)), MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }

            override fun dispatchDraw(canvas: Canvas) {
                val child = getChildAt(0)
                val w = width.toFloat()
                val h = height.toFloat()
                if (child == null || w <= 0f || h <= 0f) {
                    super.dispatchDraw(canvas)
                    return
                }
                val maxScroll = (child.height + paddingTop + paddingBottom - height).coerceAtLeast(0)
                val topFrac = (scrollY / dpF(56f)).coerceIn(0f, 1f)
                val botFrac = ((maxScroll - scrollY) / dpF(28f)).coerceIn(0f, 1f)
                if (topFrac <= 0.01f && botFrac <= 0.01f) {
                    super.dispatchDraw(canvas)
                    return
                }
                val sy = scrollY.toFloat()
                val layer = canvas.saveLayer(0f, sy, w, sy + h, null)
                super.dispatchDraw(canvas)
                val effTopFade = fadeTopPx.coerceAtMost(h * 0.48f)
                val effBotFade = fadeBotPx.coerceAtMost(h * 0.14f)
                val p1 = (effTopFade / h).coerceIn(0.04f, 0.48f)
                val p2 = ((h - effBotFade) / h).coerceIn(0.84f, 0.99f)
                fun topAlphaColor(t: Float): Int {
                    // Плавная S-кривая (smoothstep), чтобы верхняя граница растворялась без ступеньки
                    val eased = t * t * (3f - 2f * t)
                    val a = ((1f - topFrac) + topFrac * eased).coerceIn(0f, 1f)
                    return Color.argb((a * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
                }
                val cBot = Color.argb(((1f - botFrac) * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
                fadePaint.shader = LinearGradient(
                    0f, sy, 0f, sy + h,
                    intArrayOf(
                        topAlphaColor(0f),
                        topAlphaColor(0.25f),
                        topAlphaColor(0.55f),
                        topAlphaColor(0.82f),
                        Color.WHITE,
                        Color.WHITE,
                        cBot
                    ),
                    floatArrayOf(
                        0f,
                        p1 * 0.28f,
                        p1 * 0.56f,
                        p1 * 0.82f,
                        p1,
                        p2,
                        1f
                    ),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, sy, w, sy + h, fadePaint)
                fadePaint.shader = null
                canvas.restoreToCount(layer)
            }
        }.apply {
            visibility = View.GONE
            background = null
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = false
            clipToPadding = true
            clipChildren = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        feedList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(2), dp(14), dp(2), dp(18))
        }
        feedScroll.addView(feedList)
        feedScroll.setOnTouchListener { _, ev ->
            if (ev.actionMasked == android.view.MotionEvent.ACTION_MOVE && ev.historySize > 0) {
                val dy = ev.y - ev.getHistoricalY(0)
                if (dy > dp(4)) {
                    feedAutoScrollPaused = true
                }
            }
            false
        }
        feedScroll.viewTreeObserver.addOnScrollChangedListener {
            val child = feedScroll.getChildAt(0) ?: return@addOnScrollChangedListener
            val dist = (child.bottom + feedScroll.paddingBottom - (feedScroll.height + feedScroll.scrollY)).coerceAtLeast(0)
            if (dist <= dp(16)) {
                feedAutoScrollPaused = false
            } else if (feedScroll.scrollY < lastFeedAutoScrollY - dp(8)) {
                feedAutoScrollPaused = true
            }
        }
        feedScroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!feedAutoScrollPaused && (pickerHeightAnimator?.isRunning == true || pinFeedOnNextLayout)) {
                pinFeedOnNextLayout = false
                val child = feedScroll.getChildAt(0) ?: return@addOnLayoutChangeListener
                val maxY = (child.bottom + feedScroll.paddingBottom - feedScroll.height).coerceAtLeast(0)
                if (feedScroll.scrollY != maxY) {
                    lastFeedAutoScrollY = maxY
                    feedScroll.scrollTo(0, maxY)
                }
            }
        }
        bottomColumn.addView(feedScroll)

        sessionPickerCard = buildSessionPickerCard()
        bottomColumn.addView(sessionPickerCard)

        topChipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        modeSwitchGroup = Md3eConnectedGroup(this, pal, fillWidth = false, buttonHeightDp = 32, textSizeSp = 11.5f).apply {
            elevation = dp(4).toFloat()
            setItems(
                listOf(
                    Md3eConnectedGroup.SegmentItem("chat", "Чат"),
                    Md3eConnectedGroup.SegmentItem("agent", "Агент")
                ),
                initialSelectedId = if (isAgentMode) "agent" else "chat"
            )
            onItemSelected = { id, _ ->
                isAgentMode = (id == "agent")
                if (isAgentMode && isSessionPickerOpen) {
                    closeSessionPicker(animate = true)
                }
                updateModeChip()
            }
        }
        val chipSpacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

        chatsChipIconIv = ImageView(this).apply {
            setImageResource(R.drawable.ic_chat)
            setColorFilter(pal.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(5) }
        }
        chatsChipLabelTv = TextView(this).apply {
            text = "Чаты"
            textSize = 11.5f
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(pal.onSurface)
        }
        chatsChipChevronTv = TextView(this).apply {
            text = "▾"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(pal.onSurfaceVariant)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        }
        chatsChipBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(0), dp(10), dp(0))
            minimumHeight = dp(32)
            elevation = dp(4).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.argb(242, Color.red(pal.surfaceContainerHigh), Color.green(pal.surfaceContainerHigh), Color.blue(pal.surfaceContainerHigh)))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), pal.outlineVariant)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)
            )
            contentDescription = "Переключить чат"
            addView(chatsChipIconIv)
            addView(chatsChipLabelTv)
            addView(chatsChipChevronTv)
            Md3eStyle.applySpringPress(this, 0.95f)
            setOnClickListener { toggleSessionPicker() }
        }

        newChatIconBtn = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(242, Color.red(pal.surfaceContainerHigh), Color.green(pal.surfaceContainerHigh), Color.blue(pal.surfaceContainerHigh)))
                setStroke(dp(1), pal.outlineVariant)
            }
            elevation = dp(4).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(6) }
            visibility = View.GONE
            contentDescription = "Новый чат"
            addView(ImageView(this@AssistOverlayActivity).apply {
                setImageResource(R.drawable.ic_add)
                setColorFilter(pal.onSurface)
                layoutParams = FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER)
            })
            Md3eStyle.applySpringPress(this, 0.92f)
            setOnClickListener { resetForNewChat(cancelStream = false) }
        }

        openInChatIconBtn = Md3eCircleIconButton(
            this,
            pal,
            Md3eIcon.ARROW_UP_RIGHT,
            sizeDp = 32,
            bgColor = Color.argb(244, Color.red(pal.secondaryContainer), Color.green(pal.secondaryContainer), Color.blue(pal.secondaryContainer)),
            iconColor = pal.onSecondaryContainer
        ).apply {
            elevation = dp(4).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(6) }
            visibility = View.GONE
            contentDescription = "Открыть в чате"
            onButtonClick = { openCurrentSessionInMain() }
        }

        topChipRow.addView(modeSwitchGroup)
        topChipRow.addView(chipSpacer)
        topChipRow.addView(chatsChipBtn)
        topChipRow.addView(newChatIconBtn)
        topChipRow.addView(openInChatIconBtn)
        bottomColumn.addView(topChipRow)
        updateChatsChipUi(animateActions = false)

        attachScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        attachRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        attachScroll.addView(attachRow)
        bottomColumn.addView(attachScroll)

        dockView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.argb(248, Color.red(pal.surfaceContainer), Color.green(pal.surfaceContainer), Color.blue(pal.surfaceContainer)))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), pal.outlineVariant)
            }
            elevation = dp(12).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        lassoIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_lasso)
            setColorFilter(pal.onSurface)
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        }
        lassoBtn = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.surfaceContainerHigh) }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(4) }
            contentDescription = "Обвести область экрана"
            addView(lassoIcon)
            setOnClickListener { toggleLassoMode() }
        }

        clipBtn = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.surfaceContainerHigh) }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(6) }
            contentDescription = "Прикрепить медиа или файл"
            addView(ImageView(this@AssistOverlayActivity).apply {
                setImageResource(R.drawable.ic_paperclip)
                setColorFilter(pal.onSurface)
                layoutParams = FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER)
            })
            setOnClickListener {
                closeSessionPicker(animate = false)
                setLassoMode(false)
                try { pickMediaLauncher.launch("*/*") } catch (_: Exception) {
                    Toast.makeText(this@AssistOverlayActivity, "Не удалось открыть выбор файлов", Toast.LENGTH_SHORT).show()
                }
            }
        }

        inputEt = EditText(this).apply {
            hint = "Спроси Niobi..."
            setHintTextColor(Color.argb(135, Color.red(pal.onSurfaceVariant), Color.green(pal.onSurfaceVariant), Color.blue(pal.onSurfaceVariant)))
            setTextColor(pal.onSurface)
            textSize = 15f
            background = null
            maxLines = 4
            setPadding(dp(4), dp(8), dp(4), dp(8))
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { updateSendState() }
                override fun afterTextChanged(s: Editable?) {}
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { submitInput(); true } else false
            }
        }

        micBtn = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(2) }
            contentDescription = "Голосовой ввод"
            addView(ImageView(this@AssistOverlayActivity).apply {
                setImageResource(R.drawable.ic_mic)
                setColorFilter(pal.onSurfaceVariant)
                layoutParams = FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER)
            })
            setOnClickListener { launchVoiceInput() }
        }

        sendIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_arrow_up)
            setColorFilter(pal.onSurfaceVariant)
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        }
        sendBtn = FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.surfaceContainerHigh) }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(4) }
            contentDescription = "Отправить"
            addView(sendIcon)
            setOnClickListener {
                if (isOverlayStreaming) stopOverlayStreamExplicitly() else submitInput()
            }
        }

        dockView.addView(lassoBtn)
        dockView.addView(clipBtn)
        dockView.addView(inputEt)
        dockView.addView(micBtn)
        dockView.addView(sendBtn)
        bottomColumn.addView(dockView)
        rootFrame.addView(bottomColumn)

        updateModeChip()
        updateSendState()
    }

    private fun colorLuma(c: Int): Float =
        Color.red(c) * 0.299f + Color.green(c) * 0.587f + Color.blue(c) * 0.114f

    private fun resolvePickerSurfaceColors(): Pair<Int, Int> {
        val outerRaw = pal.bgSurface
        val rowRaw = pal.surfaceContainerHigh
        val isDark = colorLuma(outerRaw) < 128f
        val outerBase = if (abs(colorLuma(outerRaw) - colorLuma(rowRaw)) < 16f) {
            Md3eStyle.blendColors(outerRaw, if (isDark) Color.BLACK else Color.WHITE, 0.30f)
        } else {
            outerRaw
        }
        val rowBase = if (abs(colorLuma(rowRaw) - colorLuma(outerBase)) < 18f) {
            Md3eStyle.blendColors(rowRaw, pal.onSurface, 0.085f)
        } else {
            rowRaw
        }
        return outerBase to rowBase
    }

    private fun buildSessionPickerCard(): LinearLayout {
        val (outerBase, rowBg) = resolvePickerSurfaceColors()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            clipChildren = true
            clipToPadding = true
            setPadding(dp(10), dp(8), dp(10), dp(8))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.argb(248, Color.red(outerBase), Color.green(outerBase), Color.blue(outerBase)))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), pal.outlineVariant)
            }
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    val r = minOf(dpF(22f), view.height * 0.5f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0
            ).apply {
                bottomMargin = 0
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(0), dp(0), dp(6))
        }
        headerRow.addView(TextView(this).apply {
            text = "Чаты"
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(pal.onSurface)
        })
        sessionPickerCountTv = TextView(this).apply {
            text = "0"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(pal.onSecondaryContainer)
            setPadding(dp(7), dp(1), dp(7), dp(1))
            background = GradientDrawable().apply {
                setColor(rowBg)
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(7) }
        }
        headerRow.addView(sessionPickerCountTv)
        headerRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        headerRow.addView(FrameLayout(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(rowBg) }
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            contentDescription = "Закрыть список чатов"
            addView(ImageView(this@AssistOverlayActivity).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(pal.onSurfaceVariant)
                layoutParams = FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER)
            })
            Md3eStyle.applySpringPress(this, 0.92f)
            setOnClickListener { closeSessionPicker(animate = true) }
        })
        card.addView(headerRow)

        sessionPickerSearchClearTv = TextView(this).apply {
            text = "✕"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(pal.onSurfaceVariant)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
            setOnClickListener {
                sessionPickerSearchEt.setText("")
            }
        }
        sessionPickerSearchEt = EditText(this).apply {
            hint = "Поиск по чатам…"
            textSize = 12.5f
            setTextColor(pal.onSurface)
            setHintTextColor(pal.onSurfaceVariant)
            background = null
            isSingleLine = true
            setPadding(dp(10), dp(2), dp(2), dp(2))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString().orEmpty()
                    sessionPickerQuery = q
                    sessionPickerSearchClearTv.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                    renderSessionPickerList()
                    if (isSessionPickerOpen) {
                        val nextH = measurePickerTargetHeightPx()
                        if (abs(nextH - targetPickerHeightPx) >= dp(4)) {
                            animatePickerHeightTo(nextH, opening = true, durationMs = 150L)
                        }
                    }
                }
            })
        }
        sessionPickerSearchWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(2), dp(1), dp(4), dp(1))
            background = GradientDrawable().apply {
                setColor(rowBg)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), pal.outlineVariant)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(34)
            ).apply { bottomMargin = dp(6) }
            addView(sessionPickerSearchEt)
            addView(sessionPickerSearchClearTv)
        }
        card.addView(sessionPickerSearchWrap)

        sessionPickerScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = MeasureSpec.makeMeasureSpec(sessionPickerMaxHeightPx.coerceAtLeast(dp(72)), MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipChildren = true
            clipToPadding = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dpF(16f))
                }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        sessionPickerList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sessionPickerScroll.addView(sessionPickerList)
        card.addView(sessionPickerScroll)
        return card
    }

    private fun measurePickerTargetHeightPx(): Int {
        val totalAvail = computeAvailableContentHeightPx()
        sessionPickerMaxHeightPx = computePickerListMaxHeightPx(totalAvail)
        val padH = if (::bottomColumn.isInitialized) bottomColumn.paddingLeft + bottomColumn.paddingRight else dp(24)
        val colW = if (::bottomColumn.isInitialized && bottomColumn.width > padH) {
            bottomColumn.width - padH
        } else {
            (resources.displayMetrics.widthPixels - dp(24)).coerceAtLeast(dp(200))
        }
        val overhead = dp(48) + (if (sessionPickerSearchWrap.visibility == View.VISIBLE) dp(38) else 0)
        val hasMessages = ::feedList.isInitialized && feedList.childCount > 0
        val minFeedH = when {
            !hasMessages -> 0
            currentImeLiftPx > 0 -> dp(84)
            else -> dp(126)
        }
        val maxCardH = (sessionPickerMaxHeightPx + overhead)
            .coerceAtMost((totalAvail - minFeedH).coerceAtLeast(dp(96)))
        val wSpec = View.MeasureSpec.makeMeasureSpec(colW, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(maxCardH, View.MeasureSpec.AT_MOST)
        sessionPickerCard.measure(wSpec, hSpec)
        return sessionPickerCard.measuredHeight.coerceIn(dp(64), maxCardH)
    }

    private fun animatePickerHeightTo(targetH: Int, opening: Boolean, durationMs: Long = 250L) {
        pickerHeightAnimator?.cancel()
        pickerHeightAnimator = null
        val lp = sessionPickerCard.layoutParams as? LinearLayout.LayoutParams ?: return
        val startH = if (sessionPickerCard.visibility == View.VISIBLE) currentPickerHeightPx else 0
        targetPickerHeightPx = targetH
        sessionPickerCard.visibility = View.VISIBLE
        if (startH == targetH && opening) {
            sessionPickerCard.alpha = 1f
            lp.height = targetH
            lp.bottomMargin = dp(6)
            sessionPickerCard.layoutParams = lp
            applyFeedMaxHeightForPicker(targetH + dp(6))
            return
        }
        val denom = (if (opening) targetH else startH).coerceAtLeast(1).toFloat()
        val anim = android.animation.ValueAnimator.ofInt(startH, targetH).apply {
            duration = durationMs
            interpolator = if (opening) DecelerateInterpolator(2.3f) else DecelerateInterpolator(1.9f)
            addUpdateListener { va ->
                val h = va.animatedValue as Int
                currentPickerHeightPx = h
                val frac = (h / denom).coerceIn(0f, 1f)
                lp.height = h
                lp.bottomMargin = (dp(6) * frac).toInt()
                sessionPickerCard.layoutParams = lp
                sessionPickerCard.alpha = if (opening) (frac * 1.45f).coerceIn(0f, 1f) else (frac * 1.25f).coerceIn(0f, 1f)
                val occupied = if (h > 0) h + lp.bottomMargin else 0
                applyFeedMaxHeightForPicker(occupied)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    canceled = true
                }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (pickerHeightAnimator === animation) pickerHeightAnimator = null
                    if (canceled) return
                    if (!opening && !isSessionPickerOpen) {
                        currentPickerHeightPx = 0
                        targetPickerHeightPx = 0
                        lp.height = 0
                        lp.bottomMargin = 0
                        sessionPickerCard.layoutParams = lp
                        sessionPickerCard.visibility = View.GONE
                        sessionPickerCard.alpha = 1f
                        pinFeedOnNextLayout = true
                        applyFeedMaxHeightForPicker(0)
                    } else if (isSessionPickerOpen) {
                        currentPickerHeightPx = targetH
                        lp.height = targetH
                        lp.bottomMargin = dp(6)
                        sessionPickerCard.layoutParams = lp
                        sessionPickerCard.alpha = 1f
                        pinFeedOnNextLayout = true
                        applyFeedMaxHeightForPicker(targetH + dp(6))
                    }
                }
            })
        }
        pickerHeightAnimator = anim
        anim.start()
    }

    private fun clearPickerDotAnimators() {
        for (anim in pickerDotAnimators) {
            anim.cancel()
        }
        pickerDotAnimators.clear()
    }

    private fun toggleSessionPicker() {
        if (isSessionPickerOpen) {
            closeSessionPicker(animate = true)
        } else {
            openSessionPicker()
        }
    }

    private fun openSessionPicker() {
        if (isDismissing) return
        if (isLassoActive) setLassoMode(false)
        hideKeyboard()
        isSessionPickerOpen = true
        sessionPickerQuery = ""
        if (sessionPickerSearchEt.text?.isNotEmpty() == true) {
            sessionPickerSearchEt.setText("")
        }
        sessionPickerSearchClearTv.visibility = View.GONE
        renderSessionPickerList()
        if (feedList.childCount > 0 && feedScroll.visibility != View.VISIBLE) {
            feedScroll.visibility = View.VISIBLE
        }
        val targetH = measurePickerTargetHeightPx()
        sessionPickerScroll.scrollTo(0, 0)
        animatePickerHeightTo(targetH, opening = true, durationMs = 250L)
        updateChatsChipUi(animateActions = false)
    }

    private fun closeSessionPicker(animate: Boolean) {
        if (!::sessionPickerCard.isInitialized) {
            isSessionPickerOpen = false
            return
        }
        val wasOpen = isSessionPickerOpen
        isSessionPickerOpen = false
        clearPickerDotAnimators()
        if (sessionPickerSearchEt.hasFocus()) {
            sessionPickerSearchEt.clearFocus()
            hideKeyboard()
        }
        sessionPickerQuery = ""
        if (sessionPickerSearchEt.text?.isNotEmpty() == true) {
            sessionPickerSearchEt.setText("")
        }
        sessionPickerSearchClearTv.visibility = View.GONE
        if (animate && wasOpen && sessionPickerCard.visibility == View.VISIBLE && currentPickerHeightPx > 0) {
            animatePickerHeightTo(0, opening = false, durationMs = 210L)
        } else {
            pickerHeightAnimator?.cancel()
            pickerHeightAnimator = null
            currentPickerHeightPx = 0
            targetPickerHeightPx = 0
            (sessionPickerCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = 0
                lp.bottomMargin = 0
                sessionPickerCard.layoutParams = lp
            }
            sessionPickerCard.visibility = View.GONE
            sessionPickerCard.alpha = 1f
            applyFeedMaxHeightForPicker(0)
        }
        if (feedList.childCount > 0 && feedScroll.visibility != View.VISIBLE) {
            feedScroll.visibility = View.VISIBLE
        }
        updateChatsChipUi(animateActions = false)
    }

    private fun updatePickerSelectionHighlights(selectedSid: String?) {
        val (_, rowBg) = resolvePickerSurfaceColors()
        for (ref in pickerRowRefs) {
            val isSel = ref.sessionId == selectedSid
            ref.row.background = Md3eStyle.segmentedDrawable(
                bgColor = if (isSel) pal.secondaryContainer else rowBg,
                index = ref.index,
                count = ref.count,
                density = density,
                outerDp = 16f,
                innerDp = 5f,
                strokeColor = if (isSel) pal.primary else null
            )
            if (!ref.isPinned && ref.iconView is ImageView) {
                ref.iconView.setColorFilter(if (isSel) pal.primary else pal.onSurfaceVariant)
            }
            ref.titleTv.typeface = Typeface.create("sans-serif-medium", if (isSel) Typeface.BOLD else Typeface.NORMAL)
            ref.titleTv.setTextColor(if (isSel) pal.onSecondaryContainer else pal.onSurface)
        }
    }

    private fun findSessionSearchSnippet(session: ChatSession, queryLow: String): String? {
        if (queryLow.isEmpty() || session.title.lowercase().contains(queryLow)) return null
        val matched = session.messages.lastOrNull { it.body.lowercase().contains(queryLow) } ?: return null
        val flat = matched.body.replace("\n", " ").replace(pickerWsRegex, " ").trim()
        val idx = flat.lowercase().indexOf(queryLow)
        if (idx < 0) return flat.take(52)
        val start = (idx - 12).coerceAtLeast(0)
        val end = (idx + queryLow.length + 32).coerceAtMost(flat.length)
        return (if (start > 0) "…" else "") + flat.substring(start, end) + (if (end < flat.length) "…" else "")
    }

    private fun renderSessionPickerList() {
        clearPickerDotAnimators()
        pickerRowRefs.clear()
        sessionPickerList.removeAllViews()
        val (_, rowBg) = resolvePickerSurfaceColors()
        val allSessions = ChatHistoryStore.getAllSessions(this)
        val showSearch = prefs.assistChatSearchEnabled && allSessions.isNotEmpty()
        sessionPickerSearchWrap.visibility = if (showSearch) View.VISIBLE else View.GONE

        val qLow = if (showSearch) sessionPickerQuery.trim().lowercase() else ""
        val filtered = if (qLow.isEmpty()) {
            allSessions
        } else {
            allSessions.filter { s ->
                s.title.lowercase().contains(qLow) ||
                    s.messages.any { it.body.lowercase().contains(qLow) }
            }
        }
        sessionPickerCountTv.text = if (qLow.isEmpty()) {
            allSessions.size.toString()
        } else {
            "${filtered.size}/${allSessions.size}"
        }

        if (filtered.isEmpty()) {
            sessionPickerList.addView(TextView(this).apply {
                text = if (allSessions.isEmpty()) "Сохранённых чатов пока нет" else "Ничего не найдено"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(pal.onSurfaceVariant)
                setPadding(dp(12), dp(18), dp(12), dp(18))
            })
            return
        }

        val pinned = filtered.filter { it.isPinned }
        val regular = filtered.filter { !it.isPinned }
        val curSid = overlaySessionId

        fun addSection(label: String, topDp: Int) {
            sessionPickerList.addView(TextView(this).apply {
                text = label
                textSize = 10f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(pal.onSurfaceVariant)
                setPadding(dp(6), dp(topDp), dp(6), dp(3))
            })
        }

        fun addGroup(group: List<ChatSession>, bottomSpaceDp: Int) {
            val size = group.size
            group.forEachIndexed { idx, s ->
                val isSelected = s.id == curSid
                val isLive = ChatStreamHub.isRunning(s.id)
                val snippet = findSessionSearchSnippet(s, qLow)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = Md3eStyle.segmentedDrawable(
                        bgColor = if (isSelected) pal.secondaryContainer else rowBg,
                        index = idx,
                        count = size,
                        density = density,
                        outerDp = 16f,
                        innerDp = 5f,
                        strokeColor = if (isSelected) pal.primary else null
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (idx < size - 1) dp(3) else dp(bottomSpaceDp)
                    }
                    Md3eStyle.applySpringPress(this, 0.975f)
                    setOnClickListener {
                        if (s.id == overlaySessionId) {
                            closeSessionPicker(animate = true)
                        } else {
                            hideKeyboard()
                            restorePendingOverlaySession(s.id, animateSwitch = true)
                        }
                    }
                }

                val iconView: View = if (s.isPinned) {
                    Md3eHeartIconView(this, pal, filled = true, sizeDp = 16, tintColor = pal.primary).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(9) }
                    }
                } else {
                    ImageView(this).apply {
                        setImageResource(R.drawable.ic_chat)
                        setColorFilter(if (isSelected) pal.primary else pal.onSurfaceVariant)
                        layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(9) }
                    }
                }
                row.addView(iconView)

                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = if (isLive) dp(8) else 0
                    }
                }
                val titleTv = TextView(this).apply {
                    text = s.title.ifBlank { "Новый чат" }
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (isSelected) pal.onSecondaryContainer else pal.onSurface)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                textCol.addView(titleTv)
                val userCount = s.messages.count { it.role == "user" }
                textCol.addView(TextView(this).apply {
                    text = snippet ?: "${pickerTimeFmt.format(Date(s.updatedAt))} • $userCount сообщ."
                    textSize = 10.6f
                    setTextColor(if (snippet != null) pal.primary else pal.onSurfaceVariant)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(textCol)

                if (isLive) {
                    val liveWrap = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val dot = View(this).apply {
                        contentDescription = "Идёт генерация"
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(pal.primary)
                        }
                        layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(4) }
                    }
                    val pulse = android.animation.ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.25f).apply {
                        duration = 650L
                        repeatCount = android.animation.ValueAnimator.INFINITE
                        repeatMode = android.animation.ValueAnimator.REVERSE
                        start()
                    }
                    pickerDotAnimators.add(pulse)
                    liveWrap.addView(dot)
                    liveWrap.addView(TextView(this).apply {
                        text = "идёт"
                        textSize = 10.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(pal.primary)
                    })
                    row.addView(liveWrap)
                }

                pickerRowRefs.add(PickerRowRef(s.id, s.isPinned, row, idx, size, iconView, titleTv))
                sessionPickerList.addView(row)
            }
        }

        if (pinned.isNotEmpty()) {
            addSection("Закреплённые", topDp = 0)
            addGroup(pinned, bottomSpaceDp = if (regular.isNotEmpty()) 8 else 0)
            if (regular.isNotEmpty()) {
                addSection("Недавние", topDp = 2)
                addGroup(regular, bottomSpaceDp = 0)
            }
        } else {
            addGroup(regular, bottomSpaceDp = 0)
        }
    }

    private fun updateChatsChipUi(animateActions: Boolean) {
        if (!::chatsChipBtn.isInitialized) return
        val hasSession = overlaySessionId != null
        val screenW = resources.displayMetrics.widthPixels
        val reserved = if (hasSession) dp(272) else dp(196)
        chatsChipLabelTv.maxWidth = (screenW - reserved).coerceIn(dp(48), dp(164))
        val label = when {
            isSessionPickerOpen -> "Чаты"
            hasSession && overlaySessionTitle.isNotBlank() -> overlaySessionTitle
            else -> "Чаты"
        }
        chatsChipLabelTv.text = label
        chatsChipChevronTv.text = if (isSessionPickerOpen) "▴" else "▾"

        val bg = chatsChipBtn.background as? GradientDrawable
        if (isSessionPickerOpen) {
            bg?.setColor(pal.secondaryContainer)
            bg?.setStroke(dp(1), pal.primary)
            chatsChipIconIv.setColorFilter(pal.primary)
            chatsChipLabelTv.setTextColor(pal.onSecondaryContainer)
            chatsChipChevronTv.setTextColor(pal.primary)
        } else {
            bg?.setColor(Color.argb(242, Color.red(pal.surfaceContainerHigh), Color.green(pal.surfaceContainerHigh), Color.blue(pal.surfaceContainerHigh)))
            bg?.setStroke(dp(1), pal.outlineVariant)
            chatsChipIconIv.setColorFilter(if (hasSession) pal.primary else pal.onSurfaceVariant)
            chatsChipLabelTv.setTextColor(pal.onSurface)
            chatsChipChevronTv.setTextColor(pal.onSurfaceVariant)
        }

        if (hasSession) {
            if (newChatIconBtn.visibility != View.VISIBLE) {
                newChatIconBtn.visibility = View.VISIBLE
                if (animateActions) {
                    newChatIconBtn.alpha = 0f
                    newChatIconBtn.animate().alpha(1f).setDuration(200L).start()
                } else {
                    newChatIconBtn.alpha = 1f
                }
            }
            if (openInChatIconBtn.visibility != View.VISIBLE) {
                openInChatIconBtn.visibility = View.VISIBLE
                if (animateActions) {
                    openInChatIconBtn.alpha = 0f
                    openInChatIconBtn.animate().alpha(1f).setDuration(200L).start()
                } else {
                    openInChatIconBtn.alpha = 1f
                }
            }
        } else {
            newChatIconBtn.animate().cancel()
            openInChatIconBtn.animate().cancel()
            newChatIconBtn.visibility = View.GONE
            openInChatIconBtn.visibility = View.GONE
        }
    }

    private fun showFeed() {
        updateFeedMaxHeight()
        if (feedScroll.visibility != View.VISIBLE) {
            feedScroll.visibility = View.VISIBLE
        }
        updateChatsChipUi(animateActions = true)
    }

    private fun scrollFeedToBottom() {
        feedAutoScrollPaused = false
        feedScroll.post {
            val child = feedScroll.getChildAt(0) ?: return@post
            val maxY = (child.bottom + feedScroll.paddingBottom - feedScroll.height).coerceAtLeast(0)
            lastFeedAutoScrollY = maxY
            feedScroll.scrollTo(0, maxY)
        }
    }

    private fun scrollFeedToBottomIfNearEnd() {
        if (feedAutoScrollPaused) return
        val child = feedScroll.getChildAt(0) ?: return
        val dist = (child.bottom + feedScroll.paddingBottom - (feedScroll.height + feedScroll.scrollY)).coerceAtLeast(0)
        if (dist <= dp(64)) {
            feedScroll.post {
                if (feedAutoScrollPaused) return@post
                val c = feedScroll.getChildAt(0) ?: return@post
                val maxY = (c.bottom + feedScroll.paddingBottom - feedScroll.height).coerceAtLeast(0)
                if (maxY > feedScroll.scrollY) {
                    lastFeedAutoScrollY = maxY
                    feedScroll.scrollTo(0, maxY)
                }
            }
        }
    }

    private fun animateBubbleEntry(v: View) {
        v.alpha = 0f
        v.translationY = dpF(16f)
        v.scaleX = 0.96f
        v.scaleY = 0.96f
        v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(240L).setInterpolator(DecelerateInterpolator(2.2f)).start()
    }

    private fun appendUserBubbleToFeed(text: String, atts: List<ChatAttachment>, animate: Boolean = true) {
        val row = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val maxW = (resources.displayMetrics.widthPixels * 0.74f).toInt()
        val bubbleBg = GradientDrawable().apply {
            setColor(pal.primary)
            cornerRadii = floatArrayOf(
                dpF(20f), dpF(20f), dpF(20f), dpF(20f),
                dpF(6f), dpF(6f), dpF(20f), dpF(20f)
            )
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(9), dp(13), dp(9))
            background = bubbleBg
            elevation = dp(7).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END
            )
        }
        val imgs = atts.filter { it.isImage }
        if (imgs.isNotEmpty()) {
            val imgRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { if (text.isNotBlank()) bottomMargin = dp(6) }
            }
            imgs.take(3).forEachIndexed { i, att ->
                val iv = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dpF(12f))
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply {
                        if (i < imgs.lastIndex) marginEnd = dp(6)
                    }
                    setOnClickListener { AttachmentManager.openAttachment(this@AssistOverlayActivity, att, pal) }
                }
                lifecycleScope.launch {
                    val b = withContext(Dispatchers.IO) { AttachmentManager.loadThumbnail(att.localPath, 280) }
                    if (b != null && !isFinishing) iv.setImageBitmap(b)
                }
                imgRow.addView(iv)
            }
            box.addView(imgRow)
        }
        if (text.isNotBlank()) {
            box.addView(TextView(this).apply {
                this.text = text
                textSize = 14.5f
                setTextColor(pal.onPrimary)
                maxWidth = (maxW - dp(26)).coerceAtLeast(dp(120))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            })
        }
        row.addView(box)
        feedList.addView(row)
        if (animate) animateBubbleEntry(row)
        scrollFeedToBottom()
    }

    private fun appendAiCardToFeed(header: String, animate: Boolean = true): Triple<TextView, LinearLayout, TextView> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(9), dp(13), dp(10))
            elevation = dp(7).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.argb(242, Color.red(pal.surfaceContainer), Color.green(pal.surfaceContainer), Color.blue(pal.surfaceContainer)))
                cornerRadii = floatArrayOf(
                    dpF(20f), dpF(20f), dpF(20f), dpF(20f),
                    dpF(20f), dpF(20f), dpF(6f), dpF(6f)
                )
                setStroke(dp(1), pal.outlineVariant)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8); marginEnd = dp(26) }
        }
        val maxHeaderW = (resources.displayMetrics.widthPixels - dp(120)).coerceAtLeast(dp(120))
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val hTv = TextView(this).apply {
            text = header
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(pal.primary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = maxHeaderW
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val copyBtn = ImageView(this).apply {
            tag = "ai_copy_btn"
            setImageResource(R.drawable.ic_copy)
            setColorFilter(pal.onSurfaceVariant)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Скопировать ответ"
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.surfaceContainerHigh)
            }
            visibility = if (header.contains("думаю", ignoreCase = true)) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(8) }
            setOnClickListener {
                val txt = (contentBox.tag as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: extractCardText(contentBox).trim()
                if (txt.isEmpty() || txt == "•••") return@setOnClickListener
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Niobi Reply", txt))
                setImageResource(R.drawable.ic_check)
                setColorFilter(pal.primary)
                Toast.makeText(this@AssistOverlayActivity, "Ответ скопирован", Toast.LENGTH_SHORT).show()
                postDelayed({
                    if (!isFinishing && !isDestroyed) {
                        setImageResource(R.drawable.ic_copy)
                        setColorFilter(pal.onSurfaceVariant)
                    }
                }, 1300L)
            }
        }
        val streamTv = TextView(this).apply {
            textSize = 14.5f
            setTextColor(pal.onSurface)
            setLineSpacing(dpF(2f), 1.08f)
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        headerRow.addView(hTv)
        headerRow.addView(copyBtn)
        contentBox.addView(streamTv)
        card.addView(headerRow)
        card.addView(contentBox)
        feedList.addView(card)
        if (animate) animateBubbleEntry(card)
        scrollFeedToBottom()
        return Triple(hTv, contentBox, streamTv)
    }

    private fun extractCardText(view: View): String {
        if (view.tag == "agent_switch_btn") return ""
        if (view is TextView) return view.text?.toString().orEmpty()
        if (view is android.view.ViewGroup) {
            val parts = mutableListOf<String>()
            for (i in 0 until view.childCount) {
                val t = extractCardText(view.getChildAt(i)).trim()
                if (t.isNotEmpty()) parts.add(t)
            }
            return parts.joinToString("\n")
        }
        return ""
    }

    private fun updateModeChip() {
        modeSwitchGroup.selectById(if (isAgentMode) "agent" else "chat", animate = true, notify = false)
        inputEt.hint = if (isAgentMode) "Задача для агента..." else "Спроси Niobi..."
    }

    private fun updateSendState() {
        if (isOverlayStreaming) {
            sendIcon.setImageResource(R.drawable.ic_pause)
            (sendBtn.background as? GradientDrawable)?.setColor(pal.errorContainer)
            sendIcon.setColorFilter(pal.onErrorContainer)
            sendBtn.contentDescription = "Остановить ответ"
            return
        }
        sendIcon.setImageResource(R.drawable.ic_arrow_up)
        val ready = !inputEt.text.isNullOrBlank() || pendingAttachments.isNotEmpty()
        (sendBtn.background as? GradientDrawable)?.setColor(if (ready) pal.primary else pal.surfaceContainerHigh)
        sendIcon.setColorFilter(if (ready) pal.onPrimary else pal.onSurfaceVariant)
        sendBtn.contentDescription = "Отправить"
    }

    private fun stopOverlayStreamExplicitly() {
        val sid = overlaySessionId
        isOverlayStreaming = false
        minimizedToBackground = false
        activeChatJob?.cancel()
        activeChatJob = null
        activeReveal?.cancel()
        activeReveal = null
        if (!sid.isNullOrBlank()) {
            ChatStreamHub.cancel(sid, savePartial = true)
            AssistBackgroundManager.markSessionViewed(sid)
        }
        updateSendState()
        Toast.makeText(this, "Генерация остановлена", Toast.LENGTH_SHORT).show()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(inputEt.windowToken, 0)
    }

    private fun toggleLassoMode() {
        if (isSessionPickerOpen) closeSessionPicker(animate = false)
        if (isLassoActive) { setLassoMode(false); return }
        hideKeyboard()
        lifecycleScope.launch {
            var bmp = AssistScreenshotHolder.getFresh()
            if (bmp == null && intent.getBooleanExtra(EXTRA_FROM_SESSION, false)) {
                delay(220L)
                bmp = AssistScreenshotHolder.getFresh()
            }
            if (bmp == null) {
                val svc = AgentAccessibilityService.instance
                if (svc != null) {
                    rootFrame.alpha = 0f
                    try {
                        delay(55L)
                        bmp = svc.captureRawScreenshot()
                    } finally {
                        rootFrame.alpha = 1f
                    }
                    if (bmp != null) AssistScreenshotHolder.put(bmp)
                }
            }
            if (isFinishing || isDestroyed) return@launch
            if (bmp == null) {
                Toast.makeText(
                    this@AssistOverlayActivity,
                    "Нет снимка экрана — включи «Использовать скриншот» в Цифровом помощнике",
                    Toast.LENGTH_LONG
                ).show()
                return@launch
            }
            setLassoMode(true)
        }
    }

    private fun setLassoMode(active: Boolean) {
        isLassoActive = active
        (lassoBtn.background as? GradientDrawable)?.setColor(if (active) pal.primary else pal.surfaceContainerHigh)
        lassoIcon.setColorFilter(if (active) pal.onPrimary else pal.onSurface)
        lassoView.animate().cancel()
        lassoHintPill.animate().cancel()
        if (active) {
            lassoView.resetPath()
            lassoView.alpha = 0f
            lassoView.visibility = View.VISIBLE
            lassoView.animate().alpha(1f).setDuration(180L).start()
            lassoHintPill.visibility = View.VISIBLE
            lassoHintPill.translationY = -dpF(24f)
            lassoHintPill.alpha = 0f
            lassoHintPill.animate().alpha(1f).translationY(0f).setDuration(220L).start()
        } else {
            lassoView.animate().alpha(0f).setDuration(180L)
                .withEndAction { lassoView.visibility = View.GONE; lassoView.alpha = 1f }.start()
            lassoHintPill.animate().alpha(0f).translationY(-dpF(18f)).setDuration(180L)
                .withEndAction { lassoHintPill.visibility = View.GONE }.start()
        }
    }

    private fun handleLassoSelection(selRect: RectF) {
        val bmp = AssistScreenshotHolder.getFresh(maxAgeMs = 120_000L)
        val vw = lassoView.width.toFloat().coerceAtLeast(1f)
        val vh = lassoView.height.toFloat().coerceAtLeast(1f)
        if (bmp == null || bmp.isRecycled || bmp.width < 2 || bmp.height < 2) { setLassoMode(false); return }
        lifecycleScope.launch {
            val att = withContext(Dispatchers.IO) {
                try {
                    val sx = bmp.width.toFloat() / vw
                    val sy = bmp.height.toFloat() / vh
                    val pad = dpF(12f)
                    val l = ((selRect.left - pad) * sx).toInt().coerceIn(0, bmp.width - 2)
                    val t = ((selRect.top - pad) * sy).toInt().coerceIn(0, bmp.height - 2)
                    val r = ((selRect.right + pad) * sx).toInt().coerceIn(l + 1, bmp.width)
                    val b = ((selRect.bottom + pad) * sy).toInt().coerceIn(t + 1, bmp.height)
                    val crop = Bitmap.createBitmap(bmp, l, t, r - l, b - t)
                    val tmp = File(cacheDir, "assist_crop_${System.currentTimeMillis()}.jpg")
                    try {
                        tmp.outputStream().use { out -> crop.compress(Bitmap.CompressFormat.JPEG, 90, out) }
                    } finally {
                        if (!crop.isRecycled) crop.recycle()
                    }
                    AttachmentManager.importCameraFile(this@AssistOverlayActivity, tmp)
                } catch (_: Exception) { null }
            }
            delay(280L)
            setLassoMode(false)
            if (att != null) {
                if (pendingAttachments.size >= 6) pendingAttachments.removeAt(0)
                pendingAttachments.add(att)
                refreshAttachmentsUi()
                inputEt.requestFocus()
            } else {
                Toast.makeText(this@AssistOverlayActivity, "Не удалось вырезать область", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun importPickedUris(uris: List<Uri>) {
        lifecycleScope.launch {
            for (u in uris) {
                if (pendingAttachments.size >= 6) break
                val att = withContext(Dispatchers.IO) { AttachmentManager.importFromUri(this@AssistOverlayActivity, u) }
                if (att != null) pendingAttachments.add(att)
            }
            refreshAttachmentsUi()
        }
    }

    private fun refreshAttachmentsUi() {
        attachRow.removeAllViews()
        if (pendingAttachments.isEmpty()) {
            attachScroll.visibility = View.GONE
            updateSendState()
            return
        }
        attachScroll.visibility = View.VISIBLE
        for (att in pendingAttachments) {
            val wrap = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
            }
            if (att.isImage) {
                val box = FrameLayout(this).apply {
                    background = GradientDrawable().apply {
                        setColor(pal.surfaceContainerHigh)
                        cornerRadius = dp(14).toFloat()
                        setStroke(dp(1), pal.primary)
                    }
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dp(14).toFloat())
                        }
                    }
                    layoutParams = FrameLayout.LayoutParams(dp(58), dp(58))
                    setOnClickListener { AttachmentManager.openAttachment(this@AssistOverlayActivity, att, pal) }
                }
                val iv = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                lifecycleScope.launch {
                    val b = withContext(Dispatchers.IO) { AttachmentManager.loadThumbnail(att.localPath, 180) }
                    if (b != null && !isFinishing) iv.setImageBitmap(b)
                }
                box.addView(iv)
                wrap.addView(box)
            } else {
                wrap.addView(TextView(this).apply {
                    text = att.name
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    maxWidth = dp(150)
                    setTextColor(pal.onSurface)
                    setPadding(dp(10), dp(10), dp(24), dp(10))
                    background = GradientDrawable().apply {
                        setColor(pal.surfaceContainerHigh)
                        cornerRadius = dp(14).toFloat()
                        setStroke(dp(1), pal.outlineVariant)
                    }
                })
            }
            wrap.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(pal.onPrimary)
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(210, Color.red(pal.primary), Color.green(pal.primary), Color.blue(pal.primary)))
                }
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(2); marginEnd = dp(2)
                }
                setOnClickListener { pendingAttachments.remove(att); refreshAttachmentsUi() }
            })
            attachRow.addView(wrap)
        }
        updateSendState()
    }

    private fun launchVoiceInput() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Говори, Niobi слушает...")
            }
            voiceLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Голосовой ввод недоступен на устройстве", Toast.LENGTH_SHORT).show()
        }
    }

    private fun submitInput() {
        val rawText = inputEt.text?.toString()?.trim().orEmpty()
        val atts = pendingAttachments.toList()
        if (rawText.isEmpty() && atts.isEmpty()) return

        hideKeyboard()
        if (isSessionPickerOpen) closeSessionPicker(animate = false)
        if (isLassoActive) setLassoMode(false)

        if (isAgentMode) {
            val goal = rawText.ifEmpty { "Проанализируй выделенную область экрана и выполни задачу" }
            launchAgentAndDismiss(goal, atts)
            return
        }

        val prompt = rawText.ifEmpty { "Что изображено на этом фрагменте? Объясни кратко и по сути." }
        inputEt.setText("")
        pendingAttachments.clear()
        refreshAttachmentsUi()
        runOverlayChat(prompt, atts)
    }

    private fun shouldAttachScreenContext(prompt: String, ctx: AssistScreenContext): Boolean {
        if (ctx.packageName == packageName) return false
        val p = prompt.trim()
        if (p.isEmpty()) return true
        if (ctx.isHomeScreen) return homeScreenCueRegex.containsMatchIn(p)
        if (screenContextCueRegex.containsMatchIn(p)) return true

        val pLow = p.lowercase(Locale.ROOT)
        val screenLow = ctx.screenText.lowercase(Locale.ROOT)
        if (screenLow.isNotEmpty()) {
            for (m in handleTokenRegex.findAll(pLow)) {
                if (screenLow.contains(m.value)) return true
            }
        }
        val host = try {
            android.net.Uri.parse(ctx.webUrl).host?.lowercase(Locale.ROOT).orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (host.isNotEmpty()) {
            val genericHostParts = setOf("www", "com", "org", "net", "http", "https", "html", "mobile", "apps", "google", "play")
            for (part in domainWordRegex.findAll(host).map { it.value }) {
                if (part !in genericHostParts && pLow.contains(part)) return true
            }
        }
        return false
    }

    private fun runOverlayChat(prompt: String, atts: List<ChatAttachment>) {
        switchAnimGen++
        feedScroll.animate().cancel()
        feedScroll.alpha = 1f
        feedScroll.translationX = 0f
        activeChatJob?.cancel()
        activeReveal?.cancel()
        handedOffToMain = false
        val sid = overlaySessionId ?: ChatHistoryStore.createNewSession(this).id.also { overlaySessionId = it; prefs.lastSessionId = it }
        ChatNotificationManager.setActiveAssistSession(this, sid)
        val prior = ChatHistoryStore.getSession(this, sid)?.messages?.toList().orEmpty()
        ChatHistoryStore.appendUserMessage(this, sid, prompt, atts)
        overlaySessionTitle = ChatHistoryStore.getSession(this, sid)?.title?.trim().orEmpty()
            .ifEmpty { prompt.replace("\n", " ").trim() }

        showFeed()
        appendUserBubbleToFeed(prompt, atts, animate = true)
        val (hTv, contentBox, streamTv) = appendAiCardToFeed("Niobi • думаю...", animate = true)

        feedAutoScrollPaused = false
        val reveal = CloudRevealController(
            scope = lifecycleScope,
            bodyTv = streamTv,
            baseTextColor = pal.onSurface,
            cloudTintColor = pal.primary,
            density = density,
            waitingIndicator = true,
            onContentGrew = { scrollFeedToBottomIfNearEnd() }
        ).start()
        activeReveal = reveal

        val assistCtx = if (prior.isEmpty()) AssistContextHolder.getFresh(maxAgeMs = 90_000L) else null
        val attachScreenCtx = assistCtx != null && shouldAttachScreenContext(prompt, assistCtx)
        val promptForModel = if (attachScreenCtx) {
            "${assistCtx!!.formatForPrompt()}\n\nЗапрос пользователя: $prompt"
        } else {
            prompt
        }

        val streamFlow = ChatStreamHub.startStream(
            appContext = applicationContext,
            sessionId = sid,
            priorHistory = prior,
            promptForModel = promptForModel,
            userDisplayPrompt = prompt,
            attachments = atts,
            initialHeader = "Niobi • думаю..."
        )
        attachOverlayStreamCollector(
            sid = sid,
            streamFlow = streamFlow,
            hTv = hTv,
            contentBox = contentBox,
            reveal = reveal,
            fallbackPrompt = prompt,
            fallbackAtts = atts
        )
    }

    private fun attachOverlayStreamCollector(
        sid: String,
        streamFlow: kotlinx.coroutines.flow.StateFlow<HubStreamState>,
        hTv: TextView,
        contentBox: LinearLayout,
        reveal: CloudRevealController,
        fallbackPrompt: String,
        fallbackAtts: List<ChatAttachment>
    ) {
        isOverlayStreaming = true
        updateSendState()
        activeChatJob = lifecycleScope.launch {
            val finalState = streamFlow.first { state ->
                if (state.status == HubStreamStatus.RUNNING) {
                    if (state.snapshot.isNotEmpty()) {
                        reveal.updateTarget(state.snapshot)
                    }
                    false
                } else {
                    true
                }
            }
            reveal.cancel()
            isOverlayStreaming = false
            updateSendState()
            if (isFinishing || isDestroyed || handedOffToMain || minimizedToBackground) return@launch

            AssistBackgroundManager.markSessionViewed(sid)
            val finalReply = finalState.snapshot
            hTv.text = finalState.header.ifBlank { "Niobi" }
            contentBox.tag = finalReply
            (hTv.parent as? android.view.ViewGroup)?.findViewWithTag<View>("ai_copy_btn")?.visibility =
                if (finalReply.isNotBlank()) View.VISIBLE else View.GONE
            if (finalReply.isNotBlank()) {
                MarkdownRenderer.renderInto(this@AssistOverlayActivity, contentBox, finalReply, pal, isSelectable = true)
            }
            val res = finalState.result
            if (res != null && res.suggestSwitchToAgent && !res.isError) {
                val goalToRun = res.suggestedAgentGoal.ifBlank { fallbackPrompt }
                contentBox.addView(TextView(this@AssistOverlayActivity).apply {
                    tag = "agent_switch_btn"
                    text = "Запустить задачу в Агенте →"
                    textSize = 12.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(pal.onPrimary)
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = GradientDrawable().apply {
                        setColor(pal.primary)
                        cornerRadius = dp(14).toFloat()
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                    setOnClickListener { launchAgentAndDismiss(goalToRun, fallbackAtts) }
                })
            }
            scrollFeedToBottomIfNearEnd()
        }
    }

    private fun launchAgentAndDismiss(goal: String, atts: List<ChatAttachment>) {
        val svc = AgentAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "Сначала включи Спец. возможности для Агента", Toast.LENGTH_LONG).show()
            return
        }
        if (isDismissing) return
        switchAnimGen++
        isDismissing = true
        hideKeyboard()
        if (isSessionPickerOpen) closeSessionPicker(animate = false)
        handedOffToMain = false
        activeChatJob?.cancel()
        activeReveal?.cancel()
        overlaySessionId?.let { ChatStreamHub.cancel(it, savePartial = false) }
        if (isLassoActive) setLassoMode(false)

        val prevMsgs = overlaySessionId?.let { ChatHistoryStore.getSession(this, it)?.messages }?.takeLast(4).orEmpty()
        if (prevMsgs.isNotEmpty()) {
            val chatBlock = buildString {
                appendLine("[КОНТЕКСТ ТЕКУЩЕГО МИНИ-ЧАТА NIOBI]")
                for (m in prevMsgs) {
                    val who = if (m.role == "user") "Пользователь" else "Niobi"
                    appendLine("$who: ${m.body.take(420)}")
                }
            }.trim()
            AssistContextHolder.setOverlayChatContext(chatBlock)
        }
        val sid = overlaySessionId ?: ChatHistoryStore.createNewSession(this).id.also { overlaySessionId = it }
        prefs.lastSessionId = sid
        ChatHistoryStore.appendUserMessage(this, sid, goal, atts)
        AssistContextHolder.setPendingTaskSessionId(sid)

        val fadeList = listOf(scrimView, feedScroll, topChipRow, attachScroll)
        AssistMorphAnimator.morphDockToControlPanel(
            ctx = this, pal = pal, rootFrame = rootFrame, fadeViews = fadeList,
            dockView = dockView, lassoBtn = lassoBtn, clipBtn = clipBtn, micBtn = micBtn, sendBtn = sendBtn
        ) { targetLeft, dockBottom ->
            if (Settings.canDrawOverlays(this)) {
                OverlayService.pendingStartAnchorX = targetLeft
                OverlayService.pendingStartBottomY = dockBottom
                val ovIntent = Intent(this, OverlayService::class.java)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(ovIntent)
                    else startService(ovIntent)
                } catch (_: Exception) {}
            }
            rootFrame.postDelayed({
                svc.startGoal(goal, attachments = atts)
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }, 90L)
        }
    }

    private fun openCurrentSessionInMain() {
        val sid = overlaySessionId
        if (!sid.isNullOrBlank()) {
            prefs.lastSessionId = sid
            AssistBackgroundManager.markSessionViewed(sid)
        }
        dismissSmoothly(keepStreamAlive = true) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (!sid.isNullOrBlank()) putExtra(MainActivity.EXTRA_OPEN_SESSION_ID, sid)
            }
            startActivity(intent)
        }
    }

    private fun dismissSmoothly(keepStreamAlive: Boolean = false, afterDismiss: (() -> Unit)? = null) {
        if (isDismissing) return
        isDismissing = true
        val sid = overlaySessionId
        val streamRunningNow = !sid.isNullOrBlank() && ChatStreamHub.isRunning(sid)
        handedOffToMain = keepStreamAlive
        switchAnimGen++
        minimizedToBackground = !keepStreamAlive && streamRunningNow
        pickerHeightAnimator?.cancel()
        pickerHeightAnimator = null
        feedScroll.animate().cancel()
        feedScroll.alpha = 1f
        feedScroll.translationX = 0f
        hideKeyboard()
        if (isSessionPickerOpen) closeSessionPicker(animate = false)
        activeChatJob?.cancel()
        activeChatJob = null
        activeReveal?.cancel()
        activeReveal = null
        isOverlayStreaming = false
        ChatNotificationManager.clearActiveAssistSession(sid)
        if (minimizedToBackground && !sid.isNullOrBlank()) {
            AssistBackgroundManager.enterBackgroundWaiting(applicationContext, sid)
        }
        if (isLassoActive) setLassoMode(false)
        edgeGlowView.setVisibleTarget(false)
        scrimView.animate().alpha(0f).setDuration(240L).start()
        val endY = (bottomColumn.height.takeIf { it > 0 } ?: dp(220)) + dp(64)
        bottomColumn.animate()
            .translationY(endY.toFloat())
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(1.7f))
            .withEndAction {
                afterDismiss?.invoke()
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            .start()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (isLassoActive) { setLassoMode(false); return }
        if (isSessionPickerOpen) { closeSessionPicker(animate = true); return }
        dismissSmoothly()
    }

    override fun onStop() {
        super.onStop()
        val sid = overlaySessionId
        if (!isChangingConfigurations &&
            !isFinishing &&
            !isDismissing &&
            !handedOffToMain &&
            !minimizedToBackground &&
            !sid.isNullOrBlank() &&
            ChatStreamHub.isRunning(sid)
        ) {
            minimizedToBackground = true
            isOverlayStreaming = false
            activeChatJob?.cancel()
            activeChatJob = null
            activeReveal?.cancel()
            activeReveal = null
            ChatNotificationManager.clearActiveAssistSession(sid)
            AssistBackgroundManager.enterBackgroundWaiting(applicationContext, sid)
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        switchAnimGen++
        pickerHeightAnimator?.cancel()
        pickerHeightAnimator = null
        feedScroll.animate().cancel()
        clearPickerDotAnimators()
        activeChatJob?.cancel()
        activeReveal?.cancel()
        val sid = overlaySessionId
        ChatNotificationManager.clearActiveAssistSession(sid)
        if (!handedOffToMain && !minimizedToBackground && !sid.isNullOrBlank() && ChatStreamHub.isRunning(sid)) {
            minimizedToBackground = true
            AssistBackgroundManager.enterBackgroundWaiting(applicationContext, sid)
        }
        super.onDestroy()
    }
}
