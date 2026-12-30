package com.boogie.agent

import kotlinx.coroutines.flow.first

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import androidx.core.content.ContextCompat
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
    private lateinit var landscapeZoneBlurView: LandscapeZoneBlurView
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
    private lateinit var chatsChipLabelView: ChatsChipCylinderLabelView
    private lateinit var chatsChipChevronTv: TextView
    private var chatsChipColorAnimator: android.animation.ValueAnimator? = null
    private var chatsChipCurBgColor: Int = Color.TRANSPARENT
    private var chatsChipCurStrokeColor: Int = Color.TRANSPARENT
    private var chatsChipCurIconColor: Int = Color.TRANSPARENT
    private var chatsChipCurChevronColor: Int = Color.TRANSPARENT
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
    private lateinit var micIcon: ImageView
    private lateinit var voiceController: Md3eVoiceInputController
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
    private var leftInsetPx = 0
    private var rightInsetPx = 0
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
    private var awaitingExternalResult: Boolean = false
    private var pendingCameraFile: File? = null
    private var backdropBlurJob: Job? = null

    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dpF(v: Float): Float = v * density

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri>? ->
        awaitingExternalResult = false
        if (!uris.isNullOrEmpty()) importPickedUris(uris)
    }

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        awaitingExternalResult = false
        if (!isFinishing && !isDestroyed) {
            openMediaPickerSheet()
        }
    }

    private val takePhotoLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok: Boolean ->
        awaitingExternalResult = false
        val camFile = pendingCameraFile
        pendingCameraFile = null
        if (ok && camFile != null) {
            lifecycleScope.launch {
                val att = withContext(Dispatchers.IO) {
                    AttachmentManager.importCameraFile(this@AssistOverlayActivity, camFile)
                }
                if (att != null) {
                    if (pendingAttachments.size >= 6) pendingAttachments.removeAt(0)
                    pendingAttachments.add(att)
                    refreshAttachmentsUi()
                } else {
                    Toast.makeText(this@AssistOverlayActivity, "Не удалось обработать фото", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            camFile?.delete()
        }
    }

    private val recordAudioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        awaitingExternalResult = false
        if (::voiceController.isInitialized) voiceController.onRecordPermissionResult(granted)
    }

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        awaitingExternalResult = false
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
        applyOrientationLayout()
        refreshLandscapeBackdropAsync()
        val pendingSid = AssistBackgroundManager.getPendingSessionId()
        if (!pendingSid.isNullOrBlank()) {
            restorePendingOverlaySession(pendingSid)
        }
        playEnterAnimation()
    }

    override fun onResume() {
        super.onResume()
        awaitingExternalResult = false
        if (::bottomColumn.isInitialized) {
            applyOrientationLayout()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::bottomColumn.isInitialized) {
            applyOrientationLayout()
            refreshLandscapeBackdropAsync(recaptureOnMismatch = true)
            updateExistingFeedWidthsForOrientation()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyOrientationLayout()
        refreshLandscapeBackdropAsync()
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
        if (::voiceController.isInitialized) voiceController.cancelIfActive(restoreBaseText = false)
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
        landscapeZoneBlurView.animate().cancel()
        bottomColumn.visibility = View.INVISIBLE
        scrimView.alpha = 0f
        landscapeZoneBlurView.alpha = 0f
        bottomColumn.post {
            val startY = (bottomColumn.height.takeIf { it > 0 } ?: dp(140)) + dp(56)
            bottomColumn.translationY = startY.toFloat()
            bottomColumn.visibility = View.VISIBLE
            syncLandscapeBackdropZone()
            edgeGlowView.setVisibleTarget(true)
            scrimView.animate().alpha(1f).setDuration(240L).start()
            if (!isLassoActive) {
                landscapeZoneBlurView.animate().alpha(1f).setDuration(250L).start()
            }
            bottomColumn.animate()
                .translationY(-currentImeLiftPx.toFloat())
                .setDuration(290L)
                .setInterpolator(DecelerateInterpolator(2.3f))
                .withEndAction {
                    hasEntered = true
                    syncLandscapeBackdropZone()
                }
                .start()
        }
    }

    private fun isLandscapeMode(): Boolean {
        val dm = resources.displayMetrics
        return dm.widthPixels > dm.heightPixels
    }

    private fun computeLandscapeColumnWidthPx(pos: String): Int {
        val screenW = resources.displayMetrics.widthPixels
        val safeW = (screenW - leftInsetPx - rightInsetPx).coerceAtLeast(dp(280))
        val targetFrac = if (pos == "center") 0.54f else 0.49f
        val minW = if (pos == "center") dp(356) else dp(332)
        val maxW = if (pos == "center") dp(500) else dp(460)
        val upperBound = (safeW - dp(16)).coerceAtLeast(dp(260))
        return (safeW * targetFrac).toInt().coerceIn(minW.coerceAtMost(upperBound), maxW.coerceAtMost(upperBound))
    }

    private fun effectiveColumnWidthPx(): Int {
        if (!isLandscapeMode()) {
            return (resources.displayMetrics.widthPixels - leftInsetPx - rightInsetPx).coerceAtLeast(dp(280))
        }
        return computeLandscapeColumnWidthPx(prefs.assistLandscapePosition)
    }

    private fun applyOrientationLayout() {
        val land = isLandscapeMode()
        val pos = prefs.assistLandscapePosition
        val lp = (bottomColumn.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
        )
        if (land) {
            val colW = computeLandscapeColumnWidthPx(pos)
            lp.width = colW
            lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.gravity = Gravity.BOTTOM or when (pos) {
                "left" -> Gravity.START
                "center" -> Gravity.CENTER_HORIZONTAL
                else -> Gravity.END
            }
            lp.leftMargin = when (pos) {
                "left" -> leftInsetPx + dp(6)
                "center" -> leftInsetPx
                else -> 0
            }
            lp.rightMargin = when (pos) {
                "right" -> rightInsetPx + dp(6)
                "center" -> rightInsetPx
                else -> 0
            }
            bottomColumn.setPadding(dp(10), dp(6), dp(10), navBottomPx + dp(8))
            scrimView.setBackgroundColor(Color.argb(24, 0, 0, 0))
            landscapeZoneBlurView.visibility = View.VISIBLE
            landscapeZoneBlurView.alpha = if (hasEntered && !isLassoActive && !isDismissing) 1f else landscapeZoneBlurView.alpha
        } else {
            lp.width = FrameLayout.LayoutParams.MATCH_PARENT
            lp.height = FrameLayout.LayoutParams.WRAP_CONTENT
            lp.gravity = Gravity.BOTTOM
            lp.leftMargin = leftInsetPx
            lp.rightMargin = rightInsetPx
            bottomColumn.setPadding(dp(12), dp(8), dp(12), navBottomPx + dp(12))
            scrimView.setBackgroundColor(Color.argb(24, 0, 0, 0))
            landscapeZoneBlurView.visibility = View.VISIBLE
            landscapeZoneBlurView.alpha = if (hasEntered && !isLassoActive && !isDismissing) 1f else landscapeZoneBlurView.alpha
        }
        bottomColumn.layoutParams = lp
        if (::feedScroll.isInitialized) {
            (feedScroll.layoutParams as? LinearLayout.LayoutParams)?.let { flp ->
                val targetBm = if (land) dp(4) else dp(6)
                if (flp.bottomMargin != targetBm) {
                    flp.bottomMargin = targetBm
                    feedScroll.layoutParams = flp
                }
            }
        }
        if (::feedList.isInitialized) {
            feedList.setPadding(dp(2), if (land) dp(8) else dp(14), dp(2), if (land) dp(10) else dp(14))
        }
        updateChatsChipUi(animateActions = false)
        updateFeedMaxHeight()
        bottomColumn.post { syncLandscapeBackdropZone() }
    }

    private fun syncLandscapeBackdropZone() {
        if (!::landscapeZoneBlurView.isInitialized || !::bottomColumn.isInitialized) return
        val w = bottomColumn.width
        val h = bottomColumn.height
        if (w <= 0 || h <= 0) return
        val liftShift = -currentImeLiftPx.toFloat()
        val mode = if (isLandscapeMode()) prefs.assistLandscapePosition else "full"
        landscapeZoneBlurView.updateZone(
            pos = mode,
            left = bottomColumn.left.toFloat(),
            top = bottomColumn.top.toFloat() + liftShift,
            right = bottomColumn.right.toFloat(),
            bottom = bottomColumn.bottom.toFloat() + liftShift
        )
    }

    private fun refreshLandscapeBackdropAsync(recaptureOnMismatch: Boolean = false) {
        backdropBlurJob?.cancel()
        backdropBlurJob = null
        if (!::landscapeZoneBlurView.isInitialized) return
        val wantLandscape = isLandscapeMode()
        backdropBlurJob = lifecycleScope.launch {
            var bmp = AssistScreenshotHolder.getFresh(maxAgeMs = 120_000L)
            if (bmp == null && intent.getBooleanExtra(EXTRA_FROM_SESSION, false)) {
                repeat(3) {
                    if (bmp != null) return@repeat
                    delay(160L)
                    bmp = AssistScreenshotHolder.getFresh(maxAgeMs = 120_000L)
                }
            }
            if (isFinishing || isDestroyed || isLandscapeMode() != wantLandscape) return@launch
            var matching = bmp?.takeIf { !it.isRecycled && (it.width > it.height) == wantLandscape }
            if (matching == null) {
                landscapeZoneBlurView.setBlurredBackdrop(null, isLandscape = wantLandscape)
                if (recaptureOnMismatch && !isDismissing && !isLassoActive) {
                    val svc = AgentAccessibilityService.instance
                    if (svc != null) {
                        delay(260L)
                        for (attempt in 0 until 2) {
                            if (isFinishing || isDestroyed || isDismissing || isLassoActive || isLandscapeMode() != wantLandscape) {
                                return@launch
                            }
                            var fresh: Bitmap? = null
                            rootFrame.alpha = 0f
                            try {
                                delay(55L)
                                fresh = svc.captureRawScreenshot()
                            } finally {
                                if (!isDismissing) rootFrame.alpha = 1f
                            }
                            if (fresh != null && !fresh.isRecycled && (fresh.width > fresh.height) == wantLandscape) {
                                AssistScreenshotHolder.put(fresh)
                                matching = fresh
                                break
                            }
                            if (attempt == 0) delay(240L)
                        }
                    }
                }
            }
            val finalSrc = matching ?: return@launch
            if (isFinishing || isDestroyed || isLandscapeMode() != wantLandscape) return@launch
            val blurred = withContext(Dispatchers.Default) {
                buildSoftBlurredBackdrop(finalSrc)
            }
            if (!isFinishing && !isDestroyed && isLandscapeMode() == wantLandscape) {
                landscapeZoneBlurView.setBlurredBackdrop(blurred, isLandscape = wantLandscape)
                syncLandscapeBackdropZone()
            } else {
                blurred?.let { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun buildSoftBlurredBackdrop(src: Bitmap): Bitmap? {
        if (src.isRecycled || src.width < 16 || src.height < 16) return null
        var softSrc: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val readable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.config == Bitmap.Config.HARDWARE) {
                src.copy(Bitmap.Config.ARGB_8888, false)?.also { softSrc = it } ?: return null
            } else {
                src
            }
            val maxSide = maxOf(readable.width, readable.height).coerceAtLeast(1)
            val scale = (220f / maxSide).coerceAtMost(0.12f)
            val targetW = (readable.width * scale).toInt().coerceIn(64, 220)
            val targetH = (readable.height * scale).toInt().coerceIn(64, 220)
            val rawScaled = Bitmap.createScaledBitmap(readable, targetW, targetH, true)
            scaled = rawScaled
            val work = if (rawScaled.isMutable && rawScaled.config == Bitmap.Config.ARGB_8888) {
                rawScaled
            } else {
                rawScaled.copy(Bitmap.Config.ARGB_8888, true).also {
                    if (rawScaled !== readable && !rawScaled.isRecycled) rawScaled.recycle()
                    scaled = it
                }
            }
            boxBlurInPlace(work, radius = 4, passes = 3)
            scaled = null
            work
        } catch (_: Throwable) {
            scaled?.let { if (it !== src && !it.isRecycled) it.recycle() }
            null
        } finally {
            softSrc?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun boxBlurInPlace(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        if (w < 3 || h < 3 || radius < 1) return
        val pix = IntArray(w * h)
        val tmp = IntArray(w * h)
        bmp.getPixels(pix, 0, w, 0, 0, w, h)
        val div = radius * 2 + 1
        repeat(passes) {
            // Horizontal pass
            for (y in 0 until h) {
                val rowOff = y * w
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val c = pix[rowOff + i.coerceIn(0, w - 1)]
                    rSum += (c ushr 16) and 0xFF
                    gSum += (c ushr 8) and 0xFF
                    bSum += c and 0xFF
                }
                for (x in 0 until w) {
                    tmp[rowOff + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outIdx = (x - radius).coerceIn(0, w - 1)
                    val inIdx = (x + radius + 1).coerceIn(0, w - 1)
                    val cOut = pix[rowOff + outIdx]
                    val cIn = pix[rowOff + inIdx]
                    rSum += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                    gSum += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                    bSum += (cIn and 0xFF) - (cOut and 0xFF)
                }
            }
            // Vertical pass
            for (x in 0 until w) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (i in -radius..radius) {
                    val c = tmp[i.coerceIn(0, h - 1) * w + x]
                    rSum += (c ushr 16) and 0xFF
                    gSum += (c ushr 8) and 0xFF
                    bSum += c and 0xFF
                }
                for (y in 0 until h) {
                    pix[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outY = (y - radius).coerceIn(0, h - 1)
                    val inY = (y + radius + 1).coerceIn(0, h - 1)
                    val cOut = tmp[outY * w + x]
                    val cIn = tmp[inY * w + x]
                    rSum += ((cIn ushr 16) and 0xFF) - ((cOut ushr 16) and 0xFF)
                    gSum += ((cIn ushr 8) and 0xFF) - ((cOut ushr 8) and 0xFF)
                    bSum += (cIn and 0xFF) - (cOut and 0xFF)
                }
            }
        }
        bmp.setPixels(pix, 0, w, 0, 0, w, h)
    }

    private fun updateExistingFeedWidthsForOrientation() {
        if (!::feedList.isInitialized) return
        val colW = effectiveColumnWidthPx()
        val userTextMaxW = ((colW * 0.78f).toInt() - dp(26)).coerceAtLeast(dp(120))
        val aiHeaderMaxW = (colW - dp(96)).coerceAtLeast(dp(110))
        val aiEndMargin = if (isLandscapeMode()) dp(8) else dp(26)
        for (i in 0 until feedList.childCount) {
            val child = feedList.getChildAt(i)
            child.findViewWithTag<TextView>("user_bubble_tv")?.maxWidth = userTextMaxW
            val aiHeader = child.findViewWithTag<TextView>("ai_header_tv")
            if (aiHeader != null) {
                aiHeader.maxWidth = aiHeaderMaxW
                (child.layoutParams as? LinearLayout.LayoutParams)?.let { clp ->
                    if (clp.marginEnd != aiEndMargin) {
                        clp.marginEnd = aiEndMargin
                        child.layoutParams = clp
                    }
                }
            }
        }
    }

    private fun setupSmoothInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInsetPx = safe.top
            navBottomPx = sys.bottom
            leftInsetPx = safe.left
            rightInsetPx = safe.right
            applyOrientationLayout()
            (lassoHintPill.layoutParams as? FrameLayout.LayoutParams)?.topMargin = topInsetPx + dp(14)
            lassoHintPill.requestLayout()
            if (!isImeAnimating && !isDismissing && hasEntered) {
                val lift = (ime.bottom - navBottomPx).coerceAtLeast(0)
                currentImeLiftPx = lift
                bottomColumn.translationY = -lift.toFloat()
                updateFeedMaxHeight()
                syncLandscapeBackdropZone()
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
                        syncLandscapeBackdropZone()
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
        val land = isLandscapeMode()
        val chipH = if (::topChipRow.isInitialized && topChipRow.height > 0) topChipRow.height else dp(36)
        val dockH = if (::dockView.isInitialized && dockView.height > 0) dockView.height else dp(54)
        val attH = if (::attachScroll.isInitialized && attachScroll.visibility == View.VISIBLE) {
            if (attachScroll.height > 0) attachScroll.height + dp(6) else dp(58)
        } else 0
        val chromeH = chipH + dockH + attH + if (land) dp(38) else dp(36)
        val minAvail = if (land) dp(92) else dp(170)
        return (screenH - topInsetPx - navBottomPx - currentImeLiftPx - chromeH).coerceAtLeast(minAvail)
    }

    private fun computePickerListMaxHeightPx(totalAvail: Int): Int {
        val screenH = resources.displayMetrics.heightPixels
        val land = isLandscapeMode()
        val hasMessages = ::feedList.isInitialized && feedList.childCount > 0
        val minFeedH = when {
            !hasMessages -> 0
            land -> if (currentImeLiftPx > 0) dp(56) else dp(76)
            currentImeLiftPx > 0 -> dp(84)
            else -> dp(126)
        }
        val baseCap = when {
            land -> (totalAvail * 0.62f).toInt().coerceIn(dp(84), dp(190))
            hasMessages -> (screenH * 0.22f).toInt().coerceIn(dp(132), dp(215))
            else -> (screenH * 0.34f).toInt().coerceIn(dp(160), dp(300))
        }
        val overhead = dp(48) + (if (::sessionPickerSearchWrap.isInitialized && sessionPickerSearchWrap.visibility == View.VISIBLE) dp(38) else 0)
        return (totalAvail - minFeedH - overhead).coerceAtLeast(dp(64)).coerceAtMost(baseCap)
    }

    private fun applyFeedMaxHeightForPicker(pickerOccupiedPx: Int, forceRequest: Boolean = false) {
        val screenH = resources.displayMetrics.heightPixels
        val land = isLandscapeMode()
        val totalAvail = computeAvailableContentHeightPx()
        val cap = if (land) totalAvail.coerceAtLeast(dp(72)) else (screenH * 0.74f).toInt()
        val minFeed = when {
            land -> if (currentImeLiftPx > 0) dp(56) else dp(72)
            currentImeLiftPx > 0 -> dp(80)
            else -> dp(96)
        }
        val next = (totalAvail - pickerOccupiedPx).coerceIn(minFeed.coerceAtMost(cap), cap)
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

        landscapeZoneBlurView = LandscapeZoneBlurView(this, pal).apply {
            visibility = View.VISIBLE
            alpha = 0f
            isClickable = false
            isFocusable = false
        }
        rootFrame.addView(landscapeZoneBlurView, FrameLayout.LayoutParams(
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
        bottomColumn.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncLandscapeBackdropZone()
        }

        feedScroll = object : ScrollView(this) {
            private val fadePaint = Paint().apply {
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
                val land = isLandscapeMode()
                val topFrac = (scrollY / dpF(18f)).coerceIn(0f, 1f)
                val botFrac = ((maxScroll - scrollY) / dpF(14f)).coerceIn(0f, 1f)
                if (topFrac <= 0.01f && botFrac <= 0.01f) {
                    super.dispatchDraw(canvas)
                    return
                }
                val sy = scrollY.toFloat()
                val layer = canvas.saveLayer(0f, sy, w, sy + h, null)
                super.dispatchDraw(canvas)
                val effTopFade = (if (land) dpF(88f) else fadeTopPx).coerceAtMost(h * if (land) 0.34f else 0.48f)
                val effBotFade = (if (land) dpF(52f) else dpF(68f)).coerceAtMost(h * if (land) 0.24f else 0.20f)
                val p1 = (effTopFade / h).coerceIn(0.04f, if (land) 0.34f else 0.48f)
                val p2 = ((h - effBotFade) / h).coerceIn(if (land) 0.72f else 0.76f, 0.95f)
                val bSpan = (1f - p2).coerceAtLeast(0.02f)
                fun smoothAlphaColor(t: Float, strength: Float): Int {
                    val eased = t * t * (3f - 2f * t)
                    val a = ((1f - strength) + strength * eased).coerceIn(0f, 1f)
                    return Color.argb((a * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
                }
                val gTop = sy + 2f
                val gBot = (sy + h - 2f).coerceAtLeast(gTop + 2f)
                fadePaint.shader = LinearGradient(
                    0f, gTop, 0f, gBot,
                    intArrayOf(
                        smoothAlphaColor(0f, topFrac),
                        smoothAlphaColor(0.16f, topFrac),
                        smoothAlphaColor(0.45f, topFrac),
                        smoothAlphaColor(0.78f, topFrac),
                        Color.WHITE,
                        Color.WHITE,
                        smoothAlphaColor(0.78f, botFrac),
                        smoothAlphaColor(0.45f, botFrac),
                        smoothAlphaColor(0.16f, botFrac),
                        smoothAlphaColor(0f, botFrac)
                    ),
                    floatArrayOf(
                        0f,
                        p1 * 0.22f,
                        p1 * 0.48f,
                        p1 * 0.76f,
                        p1,
                        p2,
                        p2 + bSpan * 0.24f,
                        p2 + bSpan * 0.52f,
                        p2 + bSpan * 0.78f,
                        1f
                    ),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(-1f, sy - 1f, w + 1f, sy + h + 1f, fadePaint)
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
        chatsChipLabelView = ChatsChipCylinderLabelView(this, pal.onSurface).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT
            )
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
        chatsChipCurBgColor = Color.argb(242, Color.red(pal.surfaceContainerHigh), Color.green(pal.surfaceContainerHigh), Color.blue(pal.surfaceContainerHigh))
        chatsChipCurStrokeColor = pal.outlineVariant
        chatsChipCurIconColor = pal.onSurfaceVariant
        chatsChipCurChevronColor = pal.onSurfaceVariant
        chatsChipBtn = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(0), dp(10), dp(0))
            minimumHeight = dp(32)
            elevation = dp(4).toFloat()
            background = GradientDrawable().apply {
                setColor(chatsChipCurBgColor)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), chatsChipCurStrokeColor)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(32)
            )
            contentDescription = "Переключить чат"
            addView(chatsChipIconIv)
            addView(chatsChipLabelView)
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
            clipChildren = false
            clipToPadding = false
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
                hideKeyboard()
                if (hasGalleryPermission()) {
                    openMediaPickerSheet()
                } else {
                    requestGalleryPermissionAndOpen()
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

        micIcon = ImageView(this@AssistOverlayActivity).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(pal.onSurfaceVariant)
            layoutParams = FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER)
        }
        micBtn = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(2) }
            contentDescription = "Голосовой ввод"
            addView(micIcon)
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

        val inputSlot = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            minimumHeight = dp(40)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        inputEt.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL
        )
        inputSlot.addView(inputEt)

        dockView.addView(lassoBtn)
        dockView.addView(clipBtn)
        dockView.addView(inputSlot)
        dockView.addView(micBtn)
        dockView.addView(sendBtn)
        bottomColumn.addView(dockView)
        rootFrame.addView(bottomColumn)

        voiceController = Md3eVoiceInputController(
            activity = this,
            pal = pal,
            overlayHost = rootFrame,
            inputSlot = inputSlot,
            editText = inputEt,
            micBtn = micBtn,
            micIcon = micIcon,
            onRequestRecordPermission = {
                awaitingExternalResult = true
                try {
                    recordAudioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } catch (_: Exception) {
                    awaitingExternalResult = false
                }
            },
            onFallbackSystemVoice = { launchVoiceInput() },
            onBeforeStartRecording = {
                closeSessionPicker(animate = false)
                if (isLassoActive) setLassoMode(false)
                hideKeyboard()
            }
        )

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
            (effectiveColumnWidthPx() - dp(20)).coerceAtLeast(dp(200))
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
        if (::voiceController.isInitialized) voiceController.stopAndCommit(animate = true)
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
        updateChatsChipUi(animateActions = false, animateChip = true)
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
        updateChatsChipUi(animateActions = false, animateChip = animate)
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

    private fun updateChatsChipUi(animateActions: Boolean, animateChip: Boolean = animateActions) {
        if (!::chatsChipBtn.isInitialized) return
        val hasSession = overlaySessionId != null
        val colW = effectiveColumnWidthPx()
        val reserved = if (hasSession) dp(256) else dp(180)
        val maxLabelW = (colW - reserved).coerceIn(dp(44), dp(164))
        val label = when {
            isSessionPickerOpen -> "Чаты"
            hasSession && overlaySessionTitle.isNotBlank() -> overlaySessionTitle
            else -> "Чаты"
        }
        val shouldAnim = animateChip && hasEntered && !isDismissing

        val targetBg = if (isSessionPickerOpen) {
            pal.secondaryContainer
        } else {
            Color.argb(242, Color.red(pal.surfaceContainerHigh), Color.green(pal.surfaceContainerHigh), Color.blue(pal.surfaceContainerHigh))
        }
        val targetStroke = if (isSessionPickerOpen) pal.primary else pal.outlineVariant
        val targetIcon = if (isSessionPickerOpen || hasSession) pal.primary else pal.onSurfaceVariant
        val targetLabelColor = if (isSessionPickerOpen) pal.onSecondaryContainer else pal.onSurface
        val targetChevronColor = if (isSessionPickerOpen) pal.primary else pal.onSurfaceVariant

        chatsChipLabelView.setLabel(
            text = label,
            maxWidthPx = maxLabelW,
            textColor = targetLabelColor,
            animate = shouldAnim
        )

        val targetChevronRot = if (isSessionPickerOpen) 180f else 0f
        chatsChipChevronTv.animate().cancel()
        if (shouldAnim) {
            chatsChipChevronTv.animate()
                .rotation(targetChevronRot)
                .setDuration(280L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.25f))
                .start()
        } else {
            chatsChipChevronTv.rotation = targetChevronRot
        }

        val bg = chatsChipBtn.background as? GradientDrawable
        chatsChipColorAnimator?.cancel()
        chatsChipColorAnimator = null
        val colorsDiffer = chatsChipCurBgColor != targetBg ||
            chatsChipCurStrokeColor != targetStroke ||
            chatsChipCurIconColor != targetIcon ||
            chatsChipCurChevronColor != targetChevronColor
        if (shouldAnim && colorsDiffer) {
            val fromBg = chatsChipCurBgColor
            val fromStroke = chatsChipCurStrokeColor
            val fromIcon = chatsChipCurIconColor
            val fromChevron = chatsChipCurChevronColor
            chatsChipColorAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 250L
                interpolator = DecelerateInterpolator(1.8f)
                addUpdateListener { anim ->
                    val f = anim.animatedValue as Float
                    chatsChipCurBgColor = Md3eStyle.blendColors(fromBg, targetBg, f)
                    chatsChipCurStrokeColor = Md3eStyle.blendColors(fromStroke, targetStroke, f)
                    chatsChipCurIconColor = Md3eStyle.blendColors(fromIcon, targetIcon, f)
                    chatsChipCurChevronColor = Md3eStyle.blendColors(fromChevron, targetChevronColor, f)
                    bg?.setColor(chatsChipCurBgColor)
                    bg?.setStroke(dp(1), chatsChipCurStrokeColor)
                    chatsChipIconIv.setColorFilter(chatsChipCurIconColor)
                    chatsChipChevronTv.setTextColor(chatsChipCurChevronColor)
                }
                start()
            }
        } else {
            chatsChipCurBgColor = targetBg
            chatsChipCurStrokeColor = targetStroke
            chatsChipCurIconColor = targetIcon
            chatsChipCurChevronColor = targetChevronColor
            bg?.setColor(targetBg)
            bg?.setStroke(dp(1), targetStroke)
            chatsChipIconIv.setColorFilter(targetIcon)
            chatsChipChevronTv.setTextColor(targetChevronColor)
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
        val maxW = (effectiveColumnWidthPx() * if (isLandscapeMode()) 0.78f else 0.74f).toInt()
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
                tag = "user_bubble_tv"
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
            ).apply { bottomMargin = dp(8); marginEnd = if (isLandscapeMode()) dp(8) else dp(26) }
        }
        val maxHeaderW = (effectiveColumnWidthPx() - dp(96)).coerceAtLeast(dp(110))
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val hTv = TextView(this).apply {
            tag = "ai_header_tv"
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
        if (::voiceController.isInitialized) voiceController.stopAndCommit(animate = true)
        if (isSessionPickerOpen) closeSessionPicker(animate = false)
        if (isLassoActive) { setLassoMode(false); return }
        hideKeyboard()
        lifecycleScope.launch {
            val wantLand = isLandscapeMode()
            var bmp = AssistScreenshotHolder.getFresh()?.takeIf { !it.isRecycled && (it.width > it.height) == wantLand }
            if (bmp == null && intent.getBooleanExtra(EXTRA_FROM_SESSION, false)) {
                delay(220L)
                bmp = AssistScreenshotHolder.getFresh()?.takeIf { !it.isRecycled && (it.width > it.height) == wantLand }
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
        if (::landscapeZoneBlurView.isInitialized) {
            landscapeZoneBlurView.animate().cancel()
            landscapeZoneBlurView.animate().alpha(if (active) 0f else 1f).setDuration(180L).start()
        }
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

    private fun hasGalleryPermission(): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            }
            else -> {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
        }
    }

    private fun isPartialGalleryAccess(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val full = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        val partial = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        return !full && partial
    }

    private fun requestGalleryPermissionAndOpen() {
        val perms = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES
            )
            else -> arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE
            )
        }
        awaitingExternalResult = true
        try {
            mediaPermissionLauncher.launch(perms)
        } catch (_: Exception) {
            awaitingExternalResult = false
            openMediaPickerSheet()
        }
    }

    private fun openMediaPickerSheet() {
        val remaining = (6 - pendingAttachments.size).coerceAtLeast(0)
        MediaPickerSheet.show(
            activity = this,
            pal = pal,
            hasGalleryAccess = hasGalleryPermission(),
            maxSelectable = remaining,
            isPartialAccess = isPartialGalleryAccess(),
            onRequestGalleryPermission = { requestGalleryPermissionAndOpen() },
            onPickFiles = {
                awaitingExternalResult = true
                try {
                    pickFilesLauncher.launch(arrayOf("*/*"))
                } catch (_: Exception) {
                    awaitingExternalResult = false
                    Toast.makeText(this, "Не удалось открыть выбор файлов", Toast.LENGTH_SHORT).show()
                }
            },
            onTakePhoto = {
                try {
                    val (uri, file) = AttachmentManager.createTempCameraTarget(this)
                    pendingCameraFile = file
                    awaitingExternalResult = true
                    takePhotoLauncher.launch(uri)
                } catch (_: Exception) {
                    awaitingExternalResult = false
                    pendingCameraFile = null
                    Toast.makeText(this, "Камера недоступна на устройстве", Toast.LENGTH_SHORT).show()
                }
            },
            onDone = { uris ->
                if (uris.isNotEmpty()) importPickedUris(uris)
            }
        )
    }

    private fun importPickedUris(uris: List<Uri>) {
        lifecycleScope.launch {
            var added = 0
            var failed = 0
            for (u in uris) {
                if (pendingAttachments.size >= 6) {
                    failed++
                    continue
                }
                val att = withContext(Dispatchers.IO) { AttachmentManager.importFromUri(this@AssistOverlayActivity, u) }
                if (att != null) {
                    pendingAttachments.add(att)
                    added++
                } else {
                    failed++
                }
            }
            refreshAttachmentsUi()
            if (failed > 0 && added == 0) {
                val msg = if (pendingAttachments.size >= 6) {
                    "Максимум 6 вложений на сообщение"
                } else {
                    "Не удалось прикрепить файл (слишком большой или недоступен)"
                }
                Toast.makeText(this@AssistOverlayActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshAttachmentsUi() {
        attachRow.removeAllViews()
        if (pendingAttachments.isEmpty()) {
            attachScroll.visibility = View.GONE
            updateSendState()
            updateFeedMaxHeight()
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
        updateFeedMaxHeight()
    }

    private fun launchVoiceInput() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Говори, Niobi слушает...")
            }
            awaitingExternalResult = true
            voiceLauncher.launch(intent)
        } catch (_: Exception) {
            awaitingExternalResult = false
            Toast.makeText(this, "Голосовой ввод недоступен на устройстве", Toast.LENGTH_SHORT).show()
        }
    }

    private fun submitInput() {
        if (::voiceController.isInitialized) voiceController.stopAndCommit(animate = false)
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

        val fadeList = listOf(scrimView, landscapeZoneBlurView, feedScroll, topChipRow, attachScroll)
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
        if (::voiceController.isInitialized) voiceController.cancelIfActive(restoreBaseText = false)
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
        landscapeZoneBlurView.animate().cancel()
        landscapeZoneBlurView.animate().alpha(0f).setDuration(220L).start()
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
        if (::voiceController.isInitialized && voiceController.isActive) { voiceController.stopAndCommit(animate = true); return }
        if (isLassoActive) { setLassoMode(false); return }
        if (isSessionPickerOpen) { closeSessionPicker(animate = true); return }
        dismissSmoothly()
    }

    override fun onStop() {
        super.onStop()
        val sid = overlaySessionId
        if (!isChangingConfigurations &&
            !awaitingExternalResult &&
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
        chatsChipColorAnimator?.cancel()
        chatsChipColorAnimator = null
        if (::chatsChipLabelView.isInitialized) chatsChipLabelView.cancelAnimation()
        if (::voiceController.isInitialized) voiceController.release()
        feedScroll.animate().cancel()
        clearPickerDotAnimators()
        backdropBlurJob?.cancel()
        backdropBlurJob = null
        if (::landscapeZoneBlurView.isInitialized) landscapeZoneBlurView.release()
        activeReveal?.cancel()
        val sid = overlaySessionId
        ChatNotificationManager.clearActiveAssistSession(sid)
        if (!handedOffToMain && !minimizedToBackground && !sid.isNullOrBlank() && ChatStreamHub.isRunning(sid)) {
            minimizedToBackground = true
            AssistBackgroundManager.enterBackgroundWaiting(applicationContext, sid)
        }
        super.onDestroy()
    }

    /**
     * Плавный 3D-барабан (горизонтальный цилиндр) для текста пилюли «Чаты»:
     * рисует пред-обрезанные строки напрямую на Canvas (ноль пересчётов TextView и троеточия на кадр),
     * пока ширина пилюли синхронно и без рывков раскрывается под новую надпись.
     */
    private class ChatsChipCylinderLabelView(
        ctx: Context,
        initialTextColor: Int
    ) : View(ctx) {
        private val d = resources.displayMetrics.density
        private fun dp(v: Int): Int = (v * d).toInt()

        private val textPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP,
                11.5f,
                resources.displayMetrics
            )
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            color = initialTextColor
        }

        private var rawText: String = "Чаты"
        private var currentStr: String = "Чаты"
        private var currentColor: Int = initialTextColor
        private var outgoingStr: String = ""
        private var outgoingColor: Int = initialTextColor

        private var measuredWidthPx: Int = 0
        private var isRolling: Boolean = false
        private var rollProgress: Float = 1f
        private var rollAnimator: android.animation.ValueAnimator? = null

        init {
            measuredWidthPx = measureStringWidth(currentStr, dp(164))
        }

        private fun ellipsizeOnce(label: String, maxW: Int): String {
            val safeMax = maxW.coerceAtLeast(dp(36))
            if (label.isEmpty()) return ""
            return TextUtils.ellipsize(label, textPaint, safeMax.toFloat(), TextUtils.TruncateAt.END).toString()
        }

        private fun measureStringWidth(ellipsized: String, maxW: Int): Int {
            val safeMax = maxW.coerceAtLeast(dp(36))
            if (ellipsized.isEmpty()) return dp(24)
            val w = ceil(textPaint.measureText(ellipsized).toDouble()).toInt()
            return (w + dp(2)).coerceIn(dp(24), safeMax)
        }

        private fun setAnimatedWidthPx(wPx: Int) {
            val clamped = wPx.coerceAtLeast(dp(20))
            if (measuredWidthPx != clamped) {
                measuredWidthPx = clamped
                requestLayout()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                MeasureSpec.getSize(heightMeasureSpec)
            } else {
                dp(32)
            }
            val w = resolveSize(measuredWidthPx, widthMeasureSpec)
            setMeasuredDimension(w, h)
        }

        fun cancelAnimation() {
            rollAnimator?.cancel()
            rollAnimator = null
            isRolling = false
            rollProgress = 1f
        }

        fun setLabel(text: String, maxWidthPx: Int, textColor: Int, animate: Boolean) {
            val safeMaxW = maxWidthPx.coerceAtLeast(dp(44))
            val nextEllipsized = ellipsizeOnce(text, safeMaxW)
            val targetW = measureStringWidth(nextEllipsized, safeMaxW)
            val textChanged = text != rawText
            val startW = (if (measuredWidthPx > 0) measuredWidthPx else width).takeIf { it > 0 } ?: targetW
            val canAnimate = animate && isLaidOut && width > 0

            if (!canAnimate) {
                cancelAnimation()
                rawText = text
                currentStr = nextEllipsized
                currentColor = textColor
                outgoingStr = ""
                setAnimatedWidthPx(targetW)
                invalidate()
                return
            }

            if (!textChanged) {
                val colorChanged = currentColor != textColor
                currentColor = textColor
                if (nextEllipsized != currentStr) {
                    currentStr = nextEllipsized
                }
                if (!isRolling && abs(startW - targetW) >= dp(2)) {
                    rollAnimator?.cancel()
                    rollAnimator = android.animation.ValueAnimator.ofInt(startW, targetW).apply {
                        duration = 240L
                        interpolator = android.view.animation.PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
                        addUpdateListener { anim ->
                            setAnimatedWidthPx(anim.animatedValue as Int)
                        }
                        addListener(object : android.animation.AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: android.animation.Animator) {
                                if (rollAnimator === animation) rollAnimator = null
                                setAnimatedWidthPx(targetW)
                            }
                        })
                        start()
                    }
                } else if (!isRolling) {
                    setAnimatedWidthPx(targetW)
                }
                if (colorChanged) invalidate()
                return
            }

            val prevStr = currentStr
            val prevCol = currentColor
            cancelAnimation()

            rawText = text
            outgoingStr = prevStr
            outgoingColor = prevCol
            currentStr = nextEllipsized
            currentColor = textColor
            isRolling = true
            rollProgress = 0f

            rollAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 310L
                interpolator = android.view.animation.PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    rollProgress = t
                    val curW = (startW + (targetW - startW) * t).roundToInt()
                    setAnimatedWidthPx(curW)
                    invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (rollAnimator === animation) rollAnimator = null
                        isRolling = false
                        rollProgress = 1f
                        outgoingStr = ""
                        setAnimatedWidthPx(targetW)
                        invalidate()
                    }
                })
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val cy = h * 0.5f
            val fm = textPaint.fontMetrics
            val baselineOffset = -(fm.ascent + fm.descent) * 0.5f

            canvas.save()
            canvas.clipRect(0f, 0f, w, h)

            if (!isRolling || outgoingStr.isEmpty()) {
                textPaint.color = currentColor
                textPaint.alpha = Color.alpha(currentColor)
                canvas.drawText(currentStr, 0f, cy + baselineOffset, textPaint)
                canvas.restore()
                return
            }

            val t = rollProgress.coerceIn(0f, 1f)
            val halfPi = (PI * 0.5).toFloat()
            val radius = h * 0.42f

            // Старый текст прокручивается вверх по поверхности горизонтального цилиндра
            val tOut = (t * 1.15f).coerceIn(0f, 1f)
            val aOut = tOut * halfPi
            val cosOut = cos(aOut).coerceIn(0f, 1f)
            val alphaOut = (cosOut.pow(1.35f) * Color.alpha(outgoingColor)).toInt().coerceIn(0, 255)
            if (alphaOut > 2) {
                canvas.save()
                canvas.translate(0f, cy - radius * sin(aOut))
                canvas.scale(1f, cosOut.coerceAtLeast(0.06f))
                textPaint.color = outgoingColor
                textPaint.alpha = alphaOut
                canvas.drawText(outgoingStr, 0f, baselineOffset, textPaint)
                canvas.restore()
            }

            // Новый текст выкручивается снизу по поверхности горизонтального цилиндра
            val tIn = ((t - 0.06f) / 0.94f).coerceIn(0f, 1f)
            val aIn = (1f - tIn) * halfPi
            val cosIn = cos(aIn).coerceIn(0f, 1f)
            val alphaIn = (cosIn.pow(1.25f) * Color.alpha(currentColor)).toInt().coerceIn(0, 255)
            if (alphaIn > 2) {
                canvas.save()
                canvas.translate(0f, cy + radius * sin(aIn))
                canvas.scale(1f, cosIn.coerceAtLeast(0.06f))
                textPaint.color = currentColor
                textPaint.alpha = alphaIn
                canvas.drawText(currentStr, 0f, baselineOffset, textPaint)
                canvas.restore()
            }

            canvas.restore()
        }
    }

    /**
     * Мягкая подложка-размытие под колонкой в альбомной ориентации:
     * прогрессивно растворяется по открытым краям зоны (S-кривая smoothstep) без жёсткой рамки.
     */
    private class LandscapeZoneBlurView(
        ctx: Context,
        private val pal: ExpressivePalette
    ) : View(ctx) {
        private val d = resources.displayMetrics.density
        private fun dpF(v: Float): Float = v * d

        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val maskPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        private val zoneRect = RectF()
        private val dstScreenRect = RectF()

        private var positionMode: String = "right"
        private var colLeftPx: Float = 0f
        private var colTopPx: Float = 0f
        private var colRightPx: Float = 0f
        private var colBottomPx: Float = 0f

        private var blurredBackdrop: Bitmap? = null
        private var backdropLandscape: Boolean = true

        fun updateZone(pos: String, left: Float, top: Float, right: Float, bottom: Float) {
            if (positionMode == pos &&
                abs(colLeftPx - left) < 0.5f &&
                abs(colTopPx - top) < 0.5f &&
                abs(colRightPx - right) < 0.5f &&
                abs(colBottomPx - bottom) < 0.5f
            ) return
            positionMode = pos
            colLeftPx = left
            colTopPx = top
            colRightPx = right
            colBottomPx = bottom
            invalidate()
        }

        fun setBlurredBackdrop(bmp: Bitmap?, isLandscape: Boolean) {
            val prev = blurredBackdrop
            blurredBackdrop = bmp
            backdropLandscape = isLandscape
            if (prev != null && prev !== bmp && !prev.isRecycled) {
                prev.recycle()
            }
            invalidate()
        }

        fun release() {
            val prev = blurredBackdrop
            blurredBackdrop = null
            if (prev != null && !prev.isRecycled) {
                prev.recycle()
            }
        }

        private fun maskColor(t: Float): Int {
            val eased = t * t * (3f - 2f * t)
            return Color.argb((eased * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f || colRightPx <= colLeftPx || colBottomPx <= colTopPx) return

            val isFullWidth = positionMode == "full"
            val featherSide = dpF(62f)
            val featherTop = if (isFullWidth) dpF(78f) else dpF(54f)
            val zLeft = floor(
                when (positionMode) {
                    "full", "left" -> 0f
                    "center" -> (colLeftPx - featherSide).coerceAtLeast(0f)
                    else -> (colLeftPx - featherSide).coerceAtLeast(0f)
                }
            )
            val zRight = ceil(
                when (positionMode) {
                    "full", "right" -> w
                    "center" -> (colRightPx + featherSide).coerceAtMost(w)
                    else -> (colRightPx + featherSide).coerceAtMost(w)
                }
            ).coerceAtMost(w)
            val needTopFade = !isFullWidth || colTopPx > dpF(12f)
            val zTop = if (needTopFade) floor((colTopPx - featherTop).coerceAtLeast(0f)) else 0f
            val zBottom = h
            val zw = zRight - zLeft
            val zh = zBottom - zTop
            if (zw < 4f || zh < 4f) return

            zoneRect.set(zLeft, zTop, zRight, zBottom)
            val layer = canvas.saveLayer(zoneRect, null)

            val bmp = blurredBackdrop?.takeIf { !it.isRecycled && backdropLandscape == (width > height) }
            if (bmp != null) {
                dstScreenRect.set(0f, 0f, w, h)
                canvas.drawBitmap(bmp, null, dstScreenRect, bmpPaint)
            }
            val veilAlpha = if (bmp != null) 96 else 156
            veilPaint.color = Color.argb(veilAlpha, Color.red(pal.bgSurface), Color.green(pal.bgSurface), Color.blue(pal.bgSurface))
            canvas.drawRect(zoneRect, veilPaint)

            // 1. Горизонтальное прогрессивное растворение по открытым краям зоны (только для колонки в ландшафте)
            if (!isFullWidth) {
                val gxLeft = if (positionMode == "left") zLeft else (zLeft + 2f).coerceAtMost(zRight - 2f)
                val gxRight = if (positionMode == "right") zRight else (zRight - 2f).coerceAtLeast(gxLeft + 2f)
                when (positionMode) {
                "left" -> {
                    val fadeLen = (featherSide + dpF(14f)).coerceAtMost(zw * 0.92f)
                    val p = (1f - fadeLen / zw).coerceIn(0.04f, 0.95f)
                    val span = 1f - p
                    maskPaint.shader = LinearGradient(
                        gxLeft, zTop, gxRight, zTop,
                        intArrayOf(
                            Color.WHITE,
                            Color.WHITE,
                            maskColor(0.75f),
                            maskColor(0.50f),
                            maskColor(0.25f),
                            Color.TRANSPARENT
                        ),
                        floatArrayOf(
                            0f,
                            p,
                            p + span * 0.25f,
                            p + span * 0.50f,
                            p + span * 0.75f,
                            1f
                        ),
                        Shader.TileMode.CLAMP
                    )
                }
                "center" -> {
                    val fadeLen = (featherSide + dpF(10f)).coerceAtMost(zw * 0.44f)
                    val pL = (fadeLen / zw).coerceIn(0.05f, 0.44f)
                    val pR = 1f - pL
                    maskPaint.shader = LinearGradient(
                        gxLeft, zTop, gxRight, zTop,
                        intArrayOf(
                            Color.TRANSPARENT,
                            maskColor(0.33f),
                            maskColor(0.66f),
                            Color.WHITE,
                            Color.WHITE,
                            maskColor(0.66f),
                            maskColor(0.33f),
                            Color.TRANSPARENT
                        ),
                        floatArrayOf(
                            0f,
                            pL * 0.33f,
                            pL * 0.66f,
                            pL,
                            pR,
                            pR + pL * 0.34f,
                            pR + pL * 0.67f,
                            1f
                        ),
                        Shader.TileMode.CLAMP
                    )
                }
                else -> {
                    val fadeLen = (featherSide + dpF(14f)).coerceAtMost(zw * 0.92f)
                    val p = (fadeLen / zw).coerceIn(0.05f, 0.96f)
                    maskPaint.shader = LinearGradient(
                        gxLeft, zTop, gxRight, zTop,
                        intArrayOf(
                            Color.TRANSPARENT,
                            maskColor(0.25f),
                            maskColor(0.50f),
                            maskColor(0.75f),
                            Color.WHITE,
                            Color.WHITE
                        ),
                        floatArrayOf(
                            0f,
                            p * 0.25f,
                            p * 0.50f,
                            p * 0.75f,
                            p,
                            1f
                        ),
                        Shader.TileMode.CLAMP
                    )
                }
            }
                canvas.drawRect(zLeft - 1f, zTop - 1f, zRight + 1f, zBottom + 1f, maskPaint)
                maskPaint.shader = null
            }

            // 2. Верхнее прогрессивное растворение (перемножается с боковым -> мягкий угол без рамки)
            if (needTopFade) {
                val rawTopLen = if (!isFullWidth && colTopPx < featherTop) {
                    (colTopPx + dpF(26f)).coerceAtLeast(dpF(38f))
                } else {
                    featherTop + dpF(16f)
                }
                val topLen = rawTopLen.coerceAtMost(zh * if (!isFullWidth) 0.45f else 0.92f)
                val pT = (topLen / zh).coerceIn(0.05f, 0.96f)
                val gyTop = (zTop + 2f).coerceAtMost(zBottom - 2f)
                maskPaint.shader = LinearGradient(
                    zLeft, gyTop, zLeft, zBottom,
                    intArrayOf(
                        Color.TRANSPARENT,
                        maskColor(0.25f),
                        maskColor(0.50f),
                        maskColor(0.75f),
                        Color.WHITE,
                        Color.WHITE
                    ),
                    floatArrayOf(
                        0f,
                        pT * 0.25f,
                        pT * 0.50f,
                        pT * 0.75f,
                        pT,
                        1f
                    ),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(zLeft - 1f, zTop - 1f, zRight + 1f, zBottom + 1f, maskPaint)
                maskPaint.shader = null
            }

            canvas.restoreToCount(layer)
        }
    }
}
