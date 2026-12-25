/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.children
import androidx.fragment.app.DialogFragment
import androidx.fragment.compose.content
import androidx.navigation.fragment.findNavController
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import mozilla.components.browser.state.action.ContentAction
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.selector.findTab
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.EngineView
import mozilla.components.lib.state.ext.flow
import mozilla.components.support.ktx.kotlin.isUrl
import org.mozilla.fenix.R
import org.mozilla.fenix.ext.components
import org.mozilla.fenix.ext.requireComponents
import org.mozilla.fenix.theme.FirefoxTheme
import org.mozilla.geckoview.GeckoView

/**
 * The Group view: one search group laid out in two rows of live windows, named U0, U1, … (the upper row of tall
 * windows) and L0, L1, … (the lower row of landscape windows). The three levels are Overview (all tabs and groups,
 * Fenix's tabs tray), the Group view (this), and a Page (one tab full screen). See `docs/design/service-tabs.md`.
 *
 * Each row scrolls on its own and opens on window 1, so U1, U2 and L1 (the sources behind Google's AI answer) are what
 * you see first; U0 (Google's results) and L0 (the AI answer) are one swipe back. Every window is a real tab in the
 * group, created the first time the window is shown, so the group shows in Overview and "Open" simply switches to
 * that tab as a Page. The AI windows (Claude, ChatGPT) only ask when you tap Ask.
 *
 * Like Chrome's tab groups, the Group view is a panel over Overview: Overview stays visible, dimmed, around it, and
 * tapping outside the panel (or Back) closes it. The panel grows in when it opens and shrinks away when it closes.
 *
 * Every group opens here, not only searches: a normal tab group's tabs are laid out by [FoundryRows.forTabs].
 */
class FoundryGroupViewFragment : DialogFragment() {
    private val groupId: String by lazy { arguments?.getString(FoundryResults.ARG_GROUP_ID).orEmpty() }

    /**
     * Whether windows may show their pages. A page can only be shown by one view at a time, and the browser screen we
     * may be coming back from lets go of its page a moment after this screen appears, so pages wait for that.
     */
    private var pagesAllowed by mutableStateOf(false)

    /**
     * Whether U1's own view (the search's images and videos) is open instead of the search's rows. Kept across Open
     * and Back from a Page, so Back lands where you were.
     */
    private var mediaOpen by mutableStateOf(false)

    /**
     * Opens or leaves U0's own view; pages are handed over between the two views like on first showing. Opening at
     * [images]/[videos] starts its rows on the windows U0 was showing (owner, 2026-12-06).
     */
    private fun showMedia(open: Boolean, images: Int? = null, videos: Int? = null) {
        if (open == mediaOpen) return
        if (open && images != null && videos != null) {
            FoundrySearchGroups.savePosition(requireContext(), "$groupId/media", images, videos)
        }
        pagesAllowed = false
        mediaOpen = open
        mediaOpenFor = if (open) groupId else null
        view?.postDelayed({ pagesAllowed = true }, PAGE_HANDOVER_DELAY_MS)
    }

    /** The page views on screen, so [openPage] can hand their pages over without removing views mid-frame. */
    private val liveViews = mutableMapOf<EngineView, String>()

    /**
     * While the panel closes (or follows a back swipe), each live page is swapped for a still picture of itself
     * ([pictures], by tab id): redrawing live pages every frame of the shrink was too slow, so the panel stayed still
     * and then vanished instead of animating.
     */
    private var frozen by mutableStateOf(false)
    private val pictures = mutableStateMapOf<String, ImageBitmap>()

    /**
     * A page can only draw in one place, but U2's stack shows pages that also have their own place (U1u1, U1l1, U3):
     * the window shown last takes the page ([pageOwners], by tab id, holds who has it), and [pageViews] the page view
     * that draws it now, which lets go when another takes it.
     */
    private val pageOwners = mutableStateMapOf<String, Any>()
    private val pageViews = mutableMapOf<String, EngineView>()

    /** How far a back swipe has gone (0 to 1); the panel shrinks with it, like Android's predictive back. */
    private var backDrag by mutableFloatStateOf(0f)

    /** The tab whose window shows its long-press menu (Reload, Open, Close), or null. */
    private var menuFor by mutableStateOf<String?>(null)

    /** Set when the panel should close: [Overlay] plays the closing animation, then dismisses. */
    private var closing by mutableStateOf(false)

    /** A full-screen, see-through window: [Overlay] draws the dimmed surround and the panel itself. */
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        ComponentDialog(requireContext(), android.R.style.Theme_Translucent_NoTitleBar).apply {
            onBackPressedDispatcher.addCallback(
                this@FoundryGroupViewFragment,
                object : OnBackPressedCallback(true) {
                    // Back from U1's view returns to the search's rows; otherwise it closes the panel.
                    override fun handleOnBackStarted(backEvent: BackEventCompat) {
                        if (!mediaOpen) freeze()
                    }

                    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                        if (!mediaOpen) backDrag = backEvent.progress
                    }

                    override fun handleOnBackCancelled() {
                        backDrag = 0f
                        unfreeze()
                    }

                    override fun handleOnBackPressed() = if (mediaOpen) showMedia(false) else close()
                },
            )
            window?.apply {
                setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                @Suppress("DEPRECATION")
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                WindowCompat.setDecorFitsSystemWindows(this, false)
            }
        }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        pagesAllowed = false
        mediaOpen = mediaOpenFor == groupId
        return content {
            FirefoxTheme {
                val context = LocalContext.current
                val searchGroups by FoundrySearchGroups.groups(context).collectAsState()
                val search = searchGroups?.get(groupId)
                val readingIds by FoundrySearchGroups.reading.collectAsState()
                val isReading = groupId in readingIds
                // Google's "unusual traffic" check in place of the AI answer: say so, as the search waits on it.
                val aiTabId = search?.windows?.firstOrNull { it.role == FoundryWindow.Role.AI_MODE }?.tabId
                val aiUrl by produceState<String?>(initialValue = null, aiTabId) {
                    if (aiTabId == null) return@produceState
                    context.components.core.store
                        .flow()
                        .map { it.findTab(aiTabId)?.content?.url }
                        .distinctUntilChanged()
                        .collect { value = it }
                }
                val googleChecks = aiUrl?.let { GOOGLE_CHECK.containsMatchIn(it) } == true
                val tabs by produceState<FoundryGroupTabs?>(initialValue = null, groupId) {
                    FoundrySearchGroups.tabsOf(context, groupId).collect { value = it }
                }
                SideEffect {
                    groupTabIds = tabs?.tabs?.mapNotNull { it.tabId }.orEmpty()
                    keepLoaded = listOfNotNull(search?.windows?.firstOrNull { it.role == FoundryWindow.Role.AI_MODE }?.tabId)
                }
                Overlay(
                    closing = closing,
                    backDrag = backDrag,
                    onOutside = ::close,
                    onClosed = ::closed,
                ) {
                    val plain = tabs?.tabs
                    when {
                        search != null && mediaOpen ->
                            GroupView(
                                groupId = "$groupId/media",
                                rows = search.mediaRows(tabs),
                                upperOpening = MEDIA_OPENING,
                                lowerOpening = MEDIA_OPENING,
                                openAtStart = false,
                                landscapeUpper = true,
                                query = search.query,
                                onSubmit = ::submit,
                                window = { window, isShown, modifier ->
                                    Window(window, isShown, search.query, modifier)
                                },
                            )
                        search != null -> {
                            val searchRows = search.rows(tabs)
                            // K, Google's knowledge card, takes U2's old place when the search has one; U2 follows.
                            val hasCard = searchRows.upper.getOrNull(FoundryRows.UPPER_OPENING)?.panel == true
                            val u2At = FoundryRows.UPPER_OPENING + if (hasCard) 1 else 0
                            GroupView(
                                groupId = groupId,
                                rows = searchRows,
                                status =
                                    when {
                                        googleChecks -> GOOGLE_CHECK_TEXT
                                        isReading -> readingStatus(search)
                                        search.hasNoSources && search.windows.any { it.filler } -> CITED_NOTHING_TEXT
                                        else -> null
                                    },
                                upperOpening = u2At,
                                lowerOpening = FoundryRows.LOWER_OPENING,
                                // Fillers give every row something, so a search no longer jumps to Google's
                                // own windows when the answer cites nothing (U-1 stays off screen).
                                openAtStart = false,
                                // U2 alone is landscape, like L0; the other U windows stay portrait (owner).
                                wideAt = u2At,
                                cardAt = if (u2At > FoundryRows.UPPER_OPENING) FoundryRows.UPPER_OPENING else -1,
                                // U2 is the master result: the best results, one under the other (owner, 2026-12-19).
                                wide = { isShown, modifier -> MasterWindow(search, tabs, u2At, isShown, modifier) },
                                // V, the video strip (owner, 2026-12-25): under K when there is a card, else in K's place.
                                strip =
                                    if (search.mediaRows(tabs).lower.drop(MEDIA_OPENING).any { it != null }) {
                                        { isShown, nested, modifier -> VideoStrip(search, tabs, isShown, nested, modifier) }
                                    } else {
                                        null
                                    },
                                wideNow = { stackNow },
                                stripNow = { stripNow },
                                onPick = ::pick,
                                query = search.query,
                                onSubmit = ::submit,
                                window = { window, isShown, modifier ->
                                    if (window?.role == FoundryWindow.Role.MEDIA) {
                                        MediaWindow(search.mediaRows(tabs), isShown, search.query, modifier)
                                    } else {
                                        Window(
                                            window,
                                            isShown,
                                            search.query,
                                            modifier,
                                            noSources = search.hasNoSources && !isReading,
                                        )
                                    }
                                },
                            )
                        }
                        searchGroups != null && plain != null ->
                            if (plain.isEmpty()) {
                                GoneMessage()
                            } else {
                                GroupView(
                                    groupId = groupId,
                                    rows = FoundryRows.forTabs(plain),
                                    upperOpening = 0,
                                    lowerOpening = 0,
                                    openAtStart = false,
                                    query = "",
                                    onSubmit = ::submit,
                                    window = { window, isShown, modifier ->
                                        Window(window, isShown, "", modifier)
                                    },
                                )
                            }
                    }
                }
            }
        }
    }

    @Composable
    private fun Window(
        window: FoundryWindow?,
        isShown: Boolean,
        query: String,
        modifier: Modifier,
        noSources: Boolean = false,
        onTap: (() -> Unit)? = null,
    ) {
        val tabId = window?.tabId
        if (tabId != null) {
            // A page can sit in two windows (U2's stack and its own place), so each window says only for itself.
            val me = remember { Any() }
            SideEffect { if (isShown) shownTabs[me] = tabId else shownTabs -= me }
            DisposableEffect(me) { onDispose { shownTabs -= me } }
            if (isInteractive(window)) {
                // A link tapped in K or L0 opens as a page of its own: their tabs stay Google's (L0's is read for
                // the sources), and the Group view has no back button for them.
                val url = rememberTabUrl(tabId)
                LaunchedEffect(url) {
                    val address = url ?: return@LaunchedEffect
                    if (!leftGoogle(address)) return@LaunchedEffect
                    val components = requireComponents
                    components.useCases.sessionUseCases.goBack(tabId)
                    val page = components.useCases.tabsUseCases.addTab(url = address, selectTab = false)
                    openPage(page)
                }
            }
        }
        WindowCard(
            window = window,
            query = query,
            noSources = noSources,
            menuOpen = tabId != null && menuFor == tabId,
            modifier = modifier,
            onMenu = { open -> menuFor = if (open) tabId else null },
            onOpen = { id -> onTap?.invoke() ?: openPage(id) },
            // Reloading a copy (Google's answer, a video's picture) brings the live page, not the same copy again.
            onReload = { id ->
                if (!FoundrySearchGroups.goLive(requireContext(), groupId, id)) {
                    requireComponents.useCases.sessionUseCases.reload(id)
                }
            },
            onClose = { id -> requireComponents.useCases.tabsUseCases.removeTab(id) },
            onAsk = { w -> FoundrySearchGroups.ensureTab(requireContext(), groupId, w) },
        ) { w ->
            WindowPage(
                groupId = groupId,
                window = w,
                show = isShown && pagesAllowed,
                picture = if (frozen) w.tabId?.let { pictures[it] } else null,
                liveViews = liveViews,
                pageOwners = pageOwners,
                pageViews = pageViews,
                // A tap opens the page, or does what the caller asks (U0's windows open U0's own view).
                onTap = { tabId -> onTap?.invoke() ?: openPage(tabId) },
                onLongPress = { tabId -> menuFor = tabId },
            )
        }
    }

    /**
     * U0: the search's pictures (above) and videos (below) as two small rows of their own that turn up and down, each
     * with its dots down the right edge; a sideways swipe anywhere on U0 moves the U row (owner, 2026-12-10). Both open
     * on the first picture and video found (U0u1, U0l1); Google's picture and video searches are one swipe back.
     */
    @Composable
    private fun MediaWindow(rows: FoundryRows, isShown: Boolean, query: String, modifier: Modifier) {
        val outer = LocalNestedRows.current
        // U0 and its own view share one remembered position, so each opens where the other was left (owner,
        // 2026-12-06).
        val context = LocalContext.current
        val place = "$groupId/media"
        val saved = remember { FoundrySearchGroups.position(context, place) }
        fun start(saved: Int?, size: Int) = (saved ?: MEDIA_OPENING).coerceIn(0, (size - 1).coerceAtLeast(0))
        val images = rememberPagerState(initialPage = start(saved?.first, rows.upper.size)) { rows.upper.size }
        val videos = rememberPagerState(initialPage = start(saved?.second, rows.lower.size)) { rows.lower.size }
        val imagesMoved = KeepOpeningUntilMoved(images, MEDIA_OPENING, rows.upper.size, alreadyMoved = saved != null)
        val videosMoved = KeepOpeningUntilMoved(videos, MEDIA_OPENING, rows.lower.size, alreadyMoved = saved != null)
        LaunchedEffect(images, videos) {
            snapshotFlow { Triple(images.settledPage, videos.settledPage, imagesMoved.value || videosMoved.value) }
                .collect { (i, v, moved) -> if (moved) FoundrySearchGroups.savePosition(context, place, i, v) }
        }
        // A tap anywhere on U0 (its windows, its frame or the space between them, not its dots) opens U0's own view at
        // the image and video it shows now.
        val open = { showMedia(true, images.currentPage, videos.currentPage) }
        // U0u1 and U0l1 load before U0u0 and U0l0 (owner, 2026-12-09), and the stand-ins only show when swiped to
        // (owner, 2026-12-10: "U0x0 just needs to be crawled through"): the first picture and video are read from page
        // sources ahead (aimode.js prefetchTops) and take the opening place.
        // U0 is a tile like the others, in a frame of its own (owner, 2026-12-09). Its pictures and videos turn up and
        // down, with their dots down the right edge (owner, 2026-12-10): a sideways swipe anywhere on U0 moves the U row,
        // so it never has two meanings (it used to move the inner row or the U row depending on where it started).
        // U0's own view keeps them sideways, where U0u0 and U0l0 can be scrolled.
        Surface(
            modifier = modifier.pointerInput(Unit) { detectTapGestures(onTap = { open() }) },
            shape = CARD_SHAPE,
            color = MaterialTheme.colorScheme.surfaceBright,
            shadowElevation = 4.dp,
            border = if (SERIES_COLOURS) BorderStroke(SERIES_BORDER, SERIES_MEDIA_FRAME) else null,
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(MEDIA_FRAME),
                verticalArrangement = Arrangement.spacedBy(MEDIA_FRAME),
            ) {
                listOf(
                    Triple(images, rows.upper, imagesMoved),
                    Triple(videos, rows.lower, videosMoved),
                ).filter { it.second.isNotEmpty() }.forEach { (state, windows, moved) ->
                    key(state) {
                        val shown by mostlyVisible(state)
                        // Sideways again (owner, 2026-12-19: "turn the scroll back to left and right"): a swipe that
                        // starts on a picture or video (or its dots) moves that row, and past its ends the U row; the
                        // U row leaves those swipes to it.
                        val windowsArea = remember { Any() }
                        val dotsArea = remember { Any() }
                        DisposableEffect(outer) {
                            onDispose {
                                outer?.areas?.remove(windowsArea)
                                outer?.areas?.remove(dotsArea)
                            }
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            WindowRow(
                                state = state,
                                pageSize = PageSize.Fill,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .onGloballyPositioned { outer?.areas?.set(windowsArea, it.boundsInRoot()) },
                                edge = 0.dp,
                            ) { i ->
                                // A stand-in (index 0) shows once it is swiped to. Only a swipe counts: while a
                                // first picture arrives the row still sits on the stand-in for a moment.
                                val loads = i != 0 || (moved.value && state.currentPage == 0)
                                Window(windows[i], isShown && i in shown && loads, query, Modifier.fillMaxSize(), onTap = open)
                            }
                            // U1's own rows take the upside-down L in their top-left corner (owner, 2026-12-19),
                            // so they never meet the U row's dots at its bottom centre.
                            LDots(
                                state = state,
                                count = windows.size,
                                corner = MEDIA_OPENING,
                                shown = shown,
                                modifier =
                                    Modifier
                                        .align(Alignment.TopStart)
                                        .padding(DOTS_INSET)
                                        .onGloballyPositioned { outer?.areas?.set(dotsArea, it.boundsInRoot()) },
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * U2, the master result (owner, 2026-12-19): the search's best results one under the other, U2a, U2b, U2c…, in the
     * order their pages finish loading (whichever loads first is U2a; ideally Google's own answer, not forced). They
     * are the first result or Google's answer box (U2's own window), the first video (U1l1), the first picture (U1u1)
     * and the AI answer's best page after it (U3); kinds the search has none of are left out.
     *
     * All of them start loading as soon as U2 is shown. A result that finishes later joins at the bottom, so the one
     * being read never moves. Up and down swipes move through the stack (its dots down the right edge); sideways swipes
     * move the U row. Until one has loaded, U2's own window shows (still loading).
     */
    @Composable
    private fun MasterWindow(
        search: FoundrySearchGroup,
        tabs: FoundryGroupTabs?,
        u2At: Int,
        isShown: Boolean,
        modifier: Modifier,
    ) {
        val context = LocalContext.current
        val rows = search.rows(tabs)
        val media = search.mediaRows(tabs)
        // The AI answer's first video (usually U1l2, after YouTube's own top result).
        val aiVideo = media.lower.drop(MEDIA_OPENING).firstOrNull { it != null && !it.filler && !it.isStandIn }
        val candidates =
            listOfNotNull(
                rows.upper.getOrNull(u2At),
                media.lower.getOrNull(MEDIA_OPENING),
                aiVideo,
                media.upper.getOrNull(MEDIA_OPENING),
                rows.upper.getOrNull(u2At + 1),
            ).filter { it.role != FoundryWindow.Role.MEDIA && !it.panel }.distinctBy { it.key }
        // Priority (owner, 2026-12-19): the AI answer's own video +1, the rest 0; higher first, and among equals
        // whichever loaded first. Google's knowledge card is K, a window of its own before U2, not part of the stack.
        fun priority(w: FoundryWindow) = if (w.key == aiVideo?.key) 1 else 0
        val order = remember(groupId) { stackOrders.getOrPut(groupId) { mutableStateListOf() } }
        // Every result in the stack loads at once (not only the one on screen), so the order shows which was first.
        // The tabs opened for them, by key: a window's own record can lag behind.
        val ensured = remember(groupId) { mutableStateMapOf<String, String>() }
        val keys = candidates.map { it.key }
        LaunchedEffect(isShown && pagesAllowed, keys) {
            if (!(isShown && pagesAllowed)) return@LaunchedEffect
            context.components.core.store.flow().first { it.restoreComplete }
            candidates.forEach { ensured[it.key] = FoundrySearchGroups.ensureTab(context, groupId, it) }
        }
        val ids = candidates.associate { it.key to (it.tabId ?: ensured[it.key]) }
        LaunchedEffect(ids) {
            context.components.core.store.flow().collect { state ->
                ids.forEach { (key, id) ->
                    val tab = id?.let { state.findTab(it) } ?: return@forEach
                    val content = tab.content
                    val loaded = content.firstContentfulPaint || (!content.loading && content.progress >= FULLY_LOADED)
                    if (key !in order && tab.engineState.engineSession != null && loaded) order += key
                }
            }
        }
        val byKey = candidates.associateBy { it.key }
        val ranked =
            order.filter { it in byKey }
                .sortedWith(compareByDescending<String> { priority(byKey.getValue(it)) }.thenBy { order.indexOf(it) })
        // Until the stack is first moved, it keeps to the priority order as results load; after that a late result joins
        // at the bottom, so the one being read never jumps away.
        val shownKeys = remember(groupId) { mutableStateListOf<String>() }
        var moved by remember(groupId) { mutableStateOf(false) }
        LaunchedEffect(ranked, moved) {
            if (!moved) {
                if (shownKeys.toList() != ranked) {
                    shownKeys.clear()
                    shownKeys.addAll(ranked)
                }
            } else {
                shownKeys.removeAll { it !in byKey }
                ranked.filter { it !in shownKeys }.forEach { shownKeys += it }
            }
        }
        val stack = shownKeys.mapNotNull { byKey[it] }.ifEmpty { candidates.take(1) }
        if (stack.isEmpty()) {
            Window(null, isShown, search.query, modifier)
            return
        }
        val state = rememberPagerState { stack.size }
        LaunchedEffect(state) {
            snapshotFlow { state.currentPage > 0 || state.isScrollInProgress }.collect { if (it) moved = true }
        }
        val shown by mostlyVisible(state)
        SideEffect {
            stackNow = stack.getOrNull(state.currentPage)?.let { w -> w.tabId?.let { w } ?: ensured[w.key]?.let { w.copy(tabId = it) } ?: w }
        }
        Box(modifier = modifier) {
            UpDownRow(
                state = state,
                modifier = Modifier.fillMaxSize(),
                pageScrolls = { towardTop ->
                    stack.getOrNull(state.currentPage)
                        ?.let { it.tabId ?: ensured[it.key] }
                        ?.let { !FoundryReader.atEdge(it, towardTop) } ?: false
                },
            ) { i ->
                Window(stack.getOrNull(i), isShown && i in shown, search.query, Modifier.fillMaxSize())
            }
            if (stack.size > 1) {
                VerticalDots(
                    state = state,
                    count = stack.size,
                    shown = shown,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = DOTS_INSET),
                )
            }
        }
    }

    /** The U2 stack's window on screen now and V's, for [pick]. */
    private var stackNow: FoundryWindow? = null
    private var stripNow: FoundryWindow? = null

    /** Opens [window] full screen: the line between the rows was dragged so the other row left the screen. */
    private fun pick(window: FoundryWindow?) {
        val w = window ?: return
        // AI windows ask only when Ask is tapped (decision 12).
        if (w.isAskWindow && w.tabId == null) return
        openPage(w.tabId ?: FoundrySearchGroups.ensureTab(requireContext(), groupId, w))
    }

    /**
     * V, the video strip (owner, 2026-12-25; asked for as "U2 alt b"): every video of U1's lower row but Google's own
     * video search (U1l1, U1l2…), one beside the other at full width. With a knowledge card it sits under K, so the
     * first screen is K, V and L0; without one it takes K's place in the U row ([nested]: a row inside the U row,
     * which moves the U row past its ends).
     */
    @Composable
    private fun VideoStrip(search: FoundrySearchGroup, tabs: FoundryGroupTabs?, isShown: Boolean, nested: Boolean, modifier: Modifier) {
        val videos = search.mediaRows(tabs).lower.drop(MEDIA_OPENING).filterNotNull()
        if (videos.isEmpty()) {
            SideEffect { stripNow = null }
            Surface(modifier = modifier, shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surfaceBright, shadowElevation = 4.dp) {
                Placeholder(window = null, text = "Finding videos…")
            }
            return
        }
        val state = rememberPagerState(initialPage = (stripPages[groupId] ?: 0).coerceIn(0, videos.size - 1)) { videos.size }
        LaunchedEffect(state) { snapshotFlow { state.settledPage }.collect { stripPages[groupId] = it } }
        SideEffect { stripNow = videos.getOrNull(state.currentPage) }
        val shown by mostlyVisible(state)
        val page: @Composable (Int) -> Unit = { i ->
            Window(videos.getOrNull(i), isShown && i in shown, search.query, Modifier.fillMaxSize())
        }
        if (nested) {
            NestedPairs(state, PageSize.Fill, page)
        } else {
            BoxWithConstraints(modifier = modifier) {
                WindowRow(state = state, pageSize = PageSize.Fixed(maxWidth - EDGE * 2 - PEEK), modifier = Modifier.fillMaxSize(), page = page)
            }
        }
    }

    /** Closes the panel with its animation (tap outside, Back). */
    private fun close() {
        mediaOpenFor = null
        freeze()
        closing = true
    }

    /** The group's tabs, the windows on screen, and tabs never to unload (the AI answer), for [unloadHiddenPages]. */
    private var groupTabIds: List<String> = emptyList()
    private val shownTabs = mutableMapOf<Any, String>()
    private var keepLoaded: List<String> = emptyList()

    /** The closing animation has finished: go, and let go of the pages nobody is looking at. */
    private fun closed() {
        val app = requireContext().applicationContext
        val unload = groupTabIds - shownTabs.values.toSet() - keepLoaded.toSet()
        dismissAllowingStateLoss()
        // After the panel's page views have let go of their pages.
        val job = Runnable { unloadHiddenPages(app, unload) }
        pendingUnload = job
        unloadHandler.postDelayed(job, UNLOAD_DELAY_MS)
    }

    override fun onResume() {
        super.onResume()
        // Reopened before the last panel's pages were let go: keep them (they may be on screen again).
        pendingUnload?.let { unloadHandler.removeCallbacks(it) }
        pendingUnload = null
        view?.postDelayed({ pagesAllowed = true }, PAGE_HANDOVER_DELAY_MS)
    }

    /** A new search starts a new group; an address opens as a normal tab. */
    private fun submit(text: String) {
        val input = text.trim()
        if (input.isEmpty()) return
        if (input.isUrl()) {
            requireComponents.useCases.fenixBrowserUseCases.loadUrlOrSearch(searchTermOrURL = input, newTab = true)
            findNavController().navigate(R.id.browserFragment)
            return
        }
        FoundryResults.openIfSearch(findNavController(), input, private = false)
    }

    /** Lets go of every page first, so the browser screen can show this tab's page. */
    private fun openPage(tabId: String) {
        liveViews.forEach { (view, id) -> pageBitmap(view)?.let { saveThumbnail(requireContext(), id, it) } }
        liveViews.keys.toList().forEach { it.release() }
        liveViews.clear()
        pageViews.clear()
        FoundrySearchGroups.goLive(requireContext(), groupId, tabId)
        requireComponents.useCases.tabsUseCases.selectTab(tabId)
        // The selection watcher misses it when this tab was already the selected one.
        FoundryReader.show(tabId, false)
        FoundryResults.pageOpenedFromGroup(tabId, groupId)
        findNavController().navigate(R.id.browserFragment)
    }

    /** Swaps every live page for a picture of itself (see [frozen]). */
    private fun freeze() {
        if (frozen) return
        liveViews.forEach { (view, tabId) ->
            pageBitmap(view)?.let {
                pictures[tabId] = it.asImageBitmap()
                saveThumbnail(requireContext(), tabId, it)
            }
            view.asView().visibility = View.INVISIBLE
        }
        frozen = true
    }

    /** Shows the live pages again after a back swipe was cancelled. */
    private fun unfreeze() {
        if (!frozen || closing) return
        liveViews.keys.forEach { it.asView().visibility = View.VISIBLE }
        frozen = false
    }

    private companion object {
        /** U0's rows open on the answer's own first image and video; Google Images and YouTube are one swipe back. */
        const val MEDIA_OPENING = 1

        /** Where each search's video strip was left (kept while the app runs). */
        val stripPages = HashMap<String, Int>()

        /** Each search's U2 stack, as the keys of its results in the order they loaded (kept while the app runs). */
        val stackOrders = HashMap<String, androidx.compose.runtime.snapshots.SnapshotStateList<String>>()

        /** A page's load progress when it has finished. */
        const val FULLY_LOADED = 100

        /** The group whose U1 view was open when the panel left for a Page, so Back reopens it there. */
        var mediaOpenFor: String? = null

        /** The unloading the last panel left pending, so a panel reopened at once can call it off. */
        var pendingUnload: Runnable? = null
        val unloadHandler = Handler(Looper.getMainLooper())

        /** How long after the panel closes before its hidden pages are unloaded. */
        const val UNLOAD_DELAY_MS = 600L

        /** How long after this screen appears before its windows take their pages (see [pagesAllowed]). */
        const val PAGE_HANDOVER_DELAY_MS = 250L
    }
}

/** A release faster than this (dp per second) moves the row on even after a short drag. */
private const val FLING_DP_PER_S = 400f

/** Lower-row windows are landscape, but never taller than this share of the space, so the upper row stays tall. */
private const val MAX_LOWER_HEIGHT_FRACTION = 0.42f

/** Height over width of a lower-row window: landscape, close to a video's shape. */
private const val LOWER_ASPECT = 0.75f

private val GAP = 4.dp

/** How much of the next U window shows at the right edge, so U2 and K say there is more. */
private val PEEK = 32.dp

/** Where the line between the U and L rows has been dragged to, from its default (U2's height); kept while the app runs. */
private val dividerShift = mutableStateOf(0.dp)

/** How far the line may be dragged from its default, as last laid out. */
private val shiftLimits = mutableStateOf(-1000.dp..1000.dp)

/** Neither row gets smaller than this when the line between them is dragged. */
private val MIN_ROW_HEIGHT = 120.dp

/** How far the line may go while dragged: to either edge, which pushes that row off the screen. */
private val pickLimits = mutableStateOf(-1000.dp..1000.dp)

/** Whether the line between the rows is being dragged now. */
private val dividerDragging = mutableStateOf(false)

/** Dragged until less than this of a row is left on screen, the line opens the other row's window full screen. */
private val PICK_DISTANCE = 56.dp

/** A sideways swipe this long on the line moves both rows. */
private val STEP_DISTANCE = 48.dp

/** V's band under K, as a share of a landscape window's height. */
private const val STRIP_BAND_SHARE = 0.55f

/** Where the line between K and V has been dragged to, from its default (K as tall as U2); kept while the app runs. */
private val cardSplit = mutableStateOf(0.dp)

/** How far that line may go, as last laid out. */
private val cardSplitLimits = mutableStateOf(-1000.dp..1000.dp)

/** The strip that takes the drag on the line between K and V. */
private val SPLIT_TOUCH = 14.dp

/** Neither K nor V gets smaller than this when the line between them is dragged. */
private val MIN_CARD_HEIGHT = 80.dp
private val MIN_STRIP_HEIGHT = 60.dp

/**
 * K's part of the U row when it has V under it (owner, 2026-12-25): K on top, [cardHeight] high by default, then a line
 * that can be dragged to make one taller and the other shorter (like the line between the U and L rows), then V.
 * Both are part of the U row and swipe with it.
 */
@Composable
private fun CardAndStrip(cardHeight: Dp, card: @Composable () -> Unit, strip: @Composable () -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val most = (maxHeight - SPLIT_TOUCH - MIN_STRIP_HEIGHT).coerceAtLeast(MIN_CARD_HEIGHT)
        val height = (cardHeight + cardSplit.value).coerceIn(MIN_CARD_HEIGHT, most)
        val line = remember { mutableStateOf(0.dp) }
        SideEffect {
            line.value = height
            cardSplitLimits.value = (MIN_CARD_HEIGHT - cardHeight)..(most - cardHeight)
        }
        // Read on the part itself, which doesn't move up or down: the line moves with the finger.
        Column(modifier = Modifier.fillMaxSize().splitDrag(line)) {
            Box(modifier = Modifier.fillMaxWidth().height(height)) { card() }
            Box(modifier = Modifier.fillMaxWidth().height(SPLIT_TOUCH), contentAlignment = Alignment.Center) {
                Box(
                    modifier =
                        Modifier
                            .size(width = 40.dp, height = 4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = DIM_DOT_ALPHA)),
                )
            }
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) { strip() }
        }
    }
}

/** Drags the line between K and V ([line]: K's height) by a press on it; up and down only (sideways moves the U row). */
private fun Modifier.splitDrag(line: State<Dp>): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val middle = line.value.toPx() + SPLIT_TOUCH.toPx() / 2
            if (abs(down.position.y - middle) > SPLIT_TOUCH.toPx() / 2 + 6.dp.toPx()) return@awaitEachGesture
            val start = cardSplit.value
            var upDown = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val d = change.position - down.position
                if (!upDown && abs(d.y) > viewConfiguration.touchSlop && abs(d.y) > abs(d.x)) upDown = true
                if (upDown) {
                    val limits = cardSplitLimits.value
                    cardSplit.value = (start + d.y.toDp()).coerceIn(limits.start, limits.endInclusive)
                    change.consume()
                }
                if (!change.pressed) break
            }
        }
    }

/** The place saved for V when it stands in K's place (a negative number, as it has no U window of its own). */
private const val STRIP_SPOT = -2

/**
 * The line between the U and L rows, for a press within [DIVIDER_TOUCH] (plus a margin) of it, just below the U row
 * ([upper] high). Read here, on the whole view, which doesn't move.
 * - Up and down, it moves with the finger, making one row bigger and the other smaller. Pushed past a row's smallest
 *   size so that row leaves the screen, it opens the other row's window full screen ([pick]: true for U), since taps
 *   on K and L0 are the page's own (owner, 2026-12-25).
 * - Sideways, it moves both rows ([step]: true for forward).
 */
private fun Modifier.dividerDrag(upper: State<Dp>, pick: State<(Boolean) -> Unit>, step: State<(Boolean) -> Unit>): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val line = upper.value.toPx() + GAP.toPx()
            val reach = DIVIDER_TOUCH.toPx() / 2 + 6.dp.toPx()
            if (abs(down.position.y - (line + DIVIDER_TOUCH.toPx() / 2)) > reach) return@awaitEachGesture
            down.consume()
            // The line goes where the finger is, counted from where the drag began: no step can be lost on the way.
            val startShift = dividerShift.value
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            val slop = viewConfiguration.touchSlop
            var upDown = false
            var sideways = false
            var last = down.position
            fun decide(d: Offset) {
                if (upDown || sideways) return
                if (abs(d.x) > slop && abs(d.x) > abs(d.y) * FoundryRowDrag.SIDEWAYS_RATIO) {
                    sideways = true
                } else if (abs(d.y) > slop) {
                    upDown = true
                    dividerDragging.value = true
                }
            }
            fun follow() {
                if (!upDown) return
                val limits = pickLimits.value
                dividerShift.value = (startShift + (last.y - down.position.y).toDp()).coerceIn(limits.start, limits.endInclusive)
            }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    // The lift counts too: on a busy phone a whole drag can arrive as one move and the lift.
                    last = change.position
                    tracker.addPosition(change.uptimeMillis, change.position)
                    decide(last - down.position)
                    follow()
                    change.consume()
                    if (!change.pressed) break
                }
            } finally {
                dividerDragging.value = false
            }
            if (upDown) {
                val limits = shiftLimits.value
                val shiftNow = dividerShift.value
                val edges = pickLimits.value
                val picked =
                    when {
                        shiftNow < edges.start + PICK_DISTANCE -> false
                        shiftNow > edges.endInclusive - PICK_DISTANCE -> true
                        else -> null
                    }
                // Opening is not resizing: Back finds the rows as they were.
                dividerShift.value = if (picked != null) startShift else shiftNow.coerceIn(limits.start, limits.endInclusive)
                picked?.let { pick.value(it) }
            } else if (sideways) {
                val dx = last.x - down.position.x
                val velocity = tracker.calculateVelocity().x
                if (abs(dx) > STEP_DISTANCE.toPx() || abs(velocity) > FLING_DP_PER_S * density) step.value(dx < 0)
            }
        }
    }

/** The strip that takes the drag on the line between the rows. */
private val DIVIDER_TOUCH = 14.dp

/**
 * Space from the panel's edge to a row's windows. It equals the gap between windows, so the neighbouring windows sit
 * exactly at the panel's edges and don't show (owner, 2026-12-01: no slivers at the edges).
 */
private val EDGE = GAP

/** How long, from the start of a search, U0u0 and U0l0 wait for U0u1 and U0l1 to load first. */

/** U0's frame around its images and videos, and the space between them: where a swipe moves the U row. */
private val MEDIA_FRAME = 4.dp
private val CARD_SHAPE = RoundedCornerShape(14.dp)

/**
 * Windows run from edge to edge and to the bottom (owner, 2026-12-10: "extend the boundaries to as much as we can"),
 * with the rows' dots, the search's progress and the search box laid over them instead of on rows of their own.
 * This much of L0's bottom lies under the search box.
 */
private val SEARCH_OVER_L0 = 72.dp

/** How far the dots and the progress line sit inside a row's edge. */
private val DOTS_INSET = 6.dp

/** Behind the dots and the progress line laid over windows: dark enough to read on any page. */
private val OVER_PAGE_SCRIM = Color(0x99000000)

@Composable
private fun GroupView(
    groupId: String,
    rows: FoundryRows,
    status: String? = null,
    upperOpening: Int,
    lowerOpening: Int,
    openAtStart: Boolean,
    query: String,
    onSubmit: (String) -> Unit,
    landscapeUpper: Boolean = false,
    /** The one U window shown landscape, full width, like L0 (U2, owner 2026-12-19); -1 for none. */
    wideAt: Int = -1,
    /** What the wide window shows instead of its own page (U2's stack of best results), or null. */
    wide: (@Composable (isShown: Boolean, modifier: Modifier) -> Unit)? = null,
    /** K, Google's knowledge card, just before [wideAt]: landscape too, and where the search opens; -1 for none. */
    cardAt: Int = -1,
    /** V, the video strip: under K, or in K's place without one ([nested] then); null for none. */
    strip: (@Composable (isShown: Boolean, nested: Boolean, modifier: Modifier) -> Unit)? = null,
    /** The window [wide] and [strip] show now, for [onPick]. */
    wideNow: () -> FoundryWindow? = { null },
    stripNow: () -> FoundryWindow? = { null },
    /** Opens a window full screen: the line between the rows was dragged so the other row left the screen. */
    onPick: (FoundryWindow?) -> Unit = {},
    window: @Composable (window: FoundryWindow?, isShown: Boolean, modifier: Modifier) -> Unit,
) {
    if (!landscapeUpper && wideAt >= 0 && rows.upper.size > wideAt) {
        SplitGroupView(
            groupId, rows, status, wideAt, cardAt, lowerOpening, openAtStart, query, onSubmit, wide, strip, wideNow,
            stripNow, onPick, window,
        )
        return
    }
    // A group opens where you left it: after Back from one of its Pages, from Overview, or after a restart.
    val context = LocalContext.current
    val saved = remember(groupId) { FoundrySearchGroups.position(context, groupId) }
    // A split view keeps V's place as a negative number (STRIP_SPOT).
    val upper = rememberPagerState(initialPage = saved?.first?.coerceAtLeast(0) ?: upperOpening) { rows.upper.size }
    val lower = rememberPagerState(initialPage = saved?.second ?: lowerOpening) { rows.lower.size }
    val upperMoved = KeepOpeningUntilMoved(upper, upperOpening, rows.upper.size, alreadyMoved = saved != null)
    val lowerMoved = KeepOpeningUntilMoved(lower, lowerOpening, rows.lower.size, alreadyMoved = saved != null)
    LaunchedEffect(upper, lower) {
        snapshotFlow { Triple(upper.settledPage, lower.settledPage, upperMoved.value || lowerMoved.value) }
            .collect { (u, l, moved) -> if (moved) FoundrySearchGroups.savePosition(context, groupId, u, l) }
    }

    // A search whose answer cited nothing: open on Google's own windows instead of the empty source windows.
    LaunchedEffect(openAtStart) {
        if (openAtStart && saved == null) {
            if (upper.currentPage == upperOpening) upper.animateScrollToPage(0)
            if (lower.currentPage == lowerOpening) lower.animateScrollToPage(0)
        }
    }

    // Rows run from edge to edge and to the bottom; their dots, the search's progress and the search box lie over the
    // windows (owner, 2026-12-10). The U row's dots sit in its top-right corner, so they never meet the dots U0's own
    // rows have at their bottoms; the L row's sit at its bottom, above the search box.
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val upperWidth = (maxWidth - EDGE * 2 - GAP) / 2
        val landscape = minOf((maxWidth - EDGE * 2) * LOWER_ASPECT, maxHeight * MAX_LOWER_HEIGHT_FRACTION)
        val hasLower = rows.lower.isNotEmpty()
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GAP)) {
            val upperShown by mostlyVisible(upper)
            // U1's own view shows both rows as landscape windows, like the lower row (owner, 2026-12-06).
            Box(modifier = if (landscapeUpper) Modifier.height(landscape) else Modifier.weight(1f)) {
                WindowRow(
                    state = upper,
                    pageSize = if (landscapeUpper) PageSize.Fill else PageSize.Fixed(upperWidth),
                    modifier = Modifier.fillMaxSize(),
                ) { i ->
                    window(rows.upper[i], i in upperShown, Modifier.fillMaxSize())
                }
                // In the row's top-right corner, like a gallery's page count: centred, the dots covered the site icon in
                // the corner of whichever window sat right of the middle.
                // Centred at the bottom of the row's own windows (owner, 2026-12-19: "as they were since start").
                RowDots(
                    state = upper,
                    count = rows.upper.size,
                    shown = upperShown,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = DOTS_INSET),
                )
            }
            if (hasLower) {
                val lowerShown by mostlyVisible(lower)
                Box(modifier = if (landscapeUpper) Modifier.weight(1f) else Modifier.height(landscape + SEARCH_OVER_L0)) {
                    WindowRow(state = lower, pageSize = PageSize.Fill, modifier = Modifier.fillMaxSize()) { i ->
                        window(rows.lower[i], i == lower.settledPage, Modifier.fillMaxSize())
                    }
                    if (status != null) {
                        StatusLine(status, Modifier.align(Alignment.TopCenter).padding(top = DOTS_INSET))
                    }
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        RowDots(
                            state = lower,
                            count = rows.lower.size,
                            shown = lowerShown,
                            // Claude has a fixed slot in the lower row; its dot wears its orange (owner, 2026-12-05).
                            tinted = rows.lower.indexOfFirst { it?.role == FoundryWindow.Role.CLAUDE },
                            tint = CLAUDE_ORANGE,
                        )
                        SearchBar(query = query, onSubmit = onSubmit)
                    }
                }
            }
        }
        if (!hasLower) {
            Column(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (status != null) StatusLine(status, Modifier)
                SearchBar(query = query, onSubmit = onSubmit)
            }
        }
    }
}

/**
 * A search's Group view with U2 landscape (owner, 2026-12-19: "turn only u2 into landscape, keeping other u as
 * portrait"). The U row has three parts, each one swipe apart: the windows before U2 (U0, U1) as a portrait pair, U2
 * alone at full width, and the windows after it (U3…) in portrait pairs that scroll on their own; past their start a
 * swipe goes back to U2. On U2 the U row is as tall as a landscape window and L0 takes the rest of the screen; on the
 * portrait parts the U row is tall again, and the heights follow the swipe. The dots count every U window and jump
 * to any of them.
 */
@Composable
private fun SplitGroupView(
    groupId: String,
    rows: FoundryRows,
    status: String?,
    wideAt: Int,
    cardAt: Int,
    lowerOpening: Int,
    openAtStart: Boolean,
    query: String,
    onSubmit: (String) -> Unit,
    wide: (@Composable (isShown: Boolean, modifier: Modifier) -> Unit)?,
    strip: (@Composable (isShown: Boolean, nested: Boolean, modifier: Modifier) -> Unit)?,
    wideNow: () -> FoundryWindow?,
    stripNow: () -> FoundryWindow?,
    onPick: (FoundryWindow?) -> Unit,
    window: @Composable (window: FoundryWindow?, isShown: Boolean, modifier: Modifier) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val before = if (cardAt >= 0) cardAt else wideAt
    val after = (rows.upper.size - wideAt - 1).coerceAtLeast(0)
    // The U row's parts: before K or U2 (if any), K (or V without a card, if any), U2, after U2 (if any).
    val beforePage = if (before > 0) 0 else -1
    val frontPage = if (cardAt >= 0 || strip != null) beforePage + 1 else -1
    val cardPage = if (cardAt >= 0) frontPage else -1
    val stripPage = if (cardAt < 0) frontPage else -1
    val widePage = maxOf(beforePage, frontPage) + 1
    val afterPage = if (after > 0) widePage + 1 else -1
    val parts = widePage + 1 + (if (after > 0) 1 else 0)
    // A search with a knowledge card opens on it, U2 one swipe on (owner, 2026-12-19); without one, on V (2026-12-25).
    val openingPage = if (frontPage >= 0) frontPage else widePage
    // Positions are kept as the window's place in the whole U row, as before.
    val saved = remember(groupId) { FoundrySearchGroups.position(context, groupId) }
    val savedUpper = saved?.first
    fun partOf(i: Int) = when {
        i == STRIP_SPOT -> if (frontPage >= 0) frontPage else widePage
        i < before -> beforePage.coerceAtLeast(0)
        i == cardAt -> cardPage
        i == wideAt -> widePage
        else -> if (afterPage >= 0) afterPage else widePage
    }
    val outer = rememberPagerState(initialPage = savedUpper?.let(::partOf) ?: openingPage) { parts }
    val afterRow = rememberPagerState(
        initialPage = ((savedUpper ?: 0).coerceAtLeast(0) - wideAt - 1).coerceIn(0, (after - 1).coerceAtLeast(0)),
    ) { after }
    val lower = rememberPagerState(initialPage = saved?.second ?: lowerOpening) { rows.lower.size }
    val outerMoved = KeepOpeningUntilMoved(outer, openingPage, parts, alreadyMoved = saved != null)
    val lowerMoved = KeepOpeningUntilMoved(lower, lowerOpening, rows.lower.size, alreadyMoved = saved != null)
    /** The U window at the row's left edge now, counted along the whole row. */
    fun current(): Int = when (outer.settledPage) {
        beforePage -> 0
        cardPage -> cardAt
        stripPage -> STRIP_SPOT
        afterPage -> wideAt + 1 + afterRow.settledPage
        else -> wideAt
    }
    LaunchedEffect(outer, afterRow, lower) {
        snapshotFlow { Triple(current(), lower.settledPage, outerMoved.value || lowerMoved.value) }
            .collect { (u, l, moved) -> if (moved) FoundrySearchGroups.savePosition(context, groupId, u, l) }
    }
    LaunchedEffect(openAtStart) {
        if (openAtStart && saved == null && beforePage >= 0) outer.animateScrollToPage(beforePage)
    }
    fun jump(i: Int, animate: Boolean) {
        scope.launch {
            val part = partOf(i)
            when (part) {
                afterPage -> afterRow.scrollToPage((i - wideAt - 1).coerceIn(0, after - 1))
            }
            if (animate) outer.animateScrollToPage(part) else outer.scrollToPage(part)
        }
    }

    /** The window the U row shows now (its left one), opened when the L row is dragged off the screen. */
    fun upperNow(): FoundryWindow? = when (outer.settledPage) {
        cardPage -> rows.upper.getOrNull(cardAt)
        stripPage -> stripNow()
        widePage -> if (wide != null) wideNow() else rows.upper.getOrNull(wideAt)
        else -> rows.upper.getOrNull(current())
    }?.takeIf { it.role != FoundryWindow.Role.MEDIA && it.url.isNotEmpty() }
    // A sideways swipe on the line moves both rows (owner, 2026-12-25): L by one window; U by one landscape part, or by
    // two portrait windows (the pair on screen).
    fun step(forward: Boolean) {
        val by = if (forward) 1 else -1
        scope.launch {
            launch { lower.animateScrollToPage((lower.currentPage + by).coerceIn(0, (rows.lower.size - 1).coerceAtLeast(0))) }
            val inAfter = outer.currentPage == afterPage
            when {
                inAfter && forward && afterRow.canScrollForward ->
                    afterRow.animateScrollToPage((afterRow.currentPage + 2).coerceAtMost(after - 1))
                inAfter && !forward && afterRow.currentPage > 0 ->
                    afterRow.animateScrollToPage((afterRow.currentPage - 2).coerceAtLeast(0))
                inAfter && forward -> Unit
                else -> {
                    val to = (outer.currentPage + by).coerceIn(0, parts - 1)
                    if (to == outer.currentPage) return@launch
                    if (to == afterPage) afterRow.scrollToPage(0)
                    outer.animateScrollToPage(to)
                }
            }
        }
    }
    val currentUpper = remember { mutableStateOf(0.dp) }
    val pickState = androidx.compose.runtime.rememberUpdatedState<(Boolean) -> Unit> { upperPicked ->
        onPick(if (upperPicked) upperNow() else rows.lower.getOrNull(lower.currentPage))
    }
    val stepState = androidx.compose.runtime.rememberUpdatedState(::step)
    // How much of V's band shows under K: all of it on K, none a part away, in between during the swipe.
    val bandShare by remember(cardPage, strip != null) {
        derivedStateOf {
            if (cardPage < 0 || strip == null) {
                0f
            } else {
                // Once the swipe settles, not frame by frame: every height change makes the live pages lay out again.
                if (outer.settledPage == cardPage) 1f else 0f
            }
        }
    }
    CompositionLocalProvider(LocalCanPick provides true) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize().dividerDrag(currentUpper, pickState, stepState)) {
        // Each part of the U row is a little narrower than the screen, so the next one shows at the right edge and says
        // there is more (owner, 2026-12-19: "|[=u2=][|").
        val pageWidth = maxWidth - EDGE * 2 - PEEK
        val landscape = minOf(pageWidth * LOWER_ASPECT, maxHeight * MAX_LOWER_HEIGHT_FRACTION)
        val pairWidth = (pageWidth - GAP) / 2
        // One height for the whole U row, U2's, whichever part is on screen (owner, 2026-12-19: "make all u series the
        // same height as u2"); the divider under it moves it, at the L row's expense or gain.
        val shift by dividerShift
        // V sits in K's part of the U row, under a line of its own (owner, 2026-12-25): on K the row is that much taller.
        val band = (landscape * STRIP_BAND_SHARE + SPLIT_TOUCH) * bandShare
        // While the line is dragged, either row can be pushed off the screen (that opens the other); otherwise both
        // keep a usable size.
        val room = (maxHeight - band - DIVIDER_TOUCH - GAP * 3).coerceAtLeast(0.dp)
        // On a short panel (phone sideways) the limits could cross; the smallest size wins then.
        val tallest = (maxHeight - band - MIN_ROW_HEIGHT - SEARCH_OVER_L0).coerceAtLeast(MIN_ROW_HEIGHT)
        val upperHeight =
            if (dividerDragging.value) {
                (landscape + shift).coerceIn(0.dp, room)
            } else {
                (landscape + shift).coerceIn(MIN_ROW_HEIGHT, tallest)
            }
        // Where the line is, and how far it may go, for the drag (which clamps as it goes).
        SideEffect {
            currentUpper.value = upperHeight + band
            shiftLimits.value = (MIN_ROW_HEIGHT - landscape)..(tallest - landscape)
            pickLimits.value = (-landscape)..(room - landscape)
        }
        val outerShown by mostlyVisible(outer)
        val afterShown by mostlyVisible(afterRow)
        val shown =
            buildSet {
                if (beforePage in outerShown) (0 until before).forEach { add(it) }
                if (cardPage >= 0 && cardPage in outerShown) add(cardAt)
                if (widePage in outerShown) add(wideAt)
                if (afterPage in outerShown) afterShown.forEach { add(wideAt + 1 + it) }
            }
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GAP)) {
            Box(modifier = Modifier.fillMaxWidth().height(upperHeight + band)) {
                WindowRow(state = outer, pageSize = PageSize.Fixed(pageWidth), modifier = Modifier.fillMaxSize()) { part ->
                    when (part) {
                        cardPage ->
                            if (strip == null) {
                                window(rows.upper[cardAt], cardAt in shown, Modifier.fillMaxSize())
                            } else {
                                CardAndStrip(
                                    cardHeight = upperHeight,
                                    card = { window(rows.upper[cardAt], cardAt in shown, Modifier.fillMaxSize()) },
                                    strip = { strip(cardAt in shown, true, Modifier.fillMaxSize()) },
                                )
                            }
                        widePage ->
                            if (wide != null) {
                                wide(wideAt in shown, Modifier.fillMaxSize())
                            } else {
                                window(rows.upper[wideAt], wideAt in shown, Modifier.fillMaxSize())
                            }
                        // U0 and U1 fill the screen together: a plain pair, not a row of its own, so every swipe
                        // on them moves the U row.
                        beforePage -> Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
                            for (i in 0 until before) {
                                Box(modifier = Modifier.width(pairWidth).fillMaxHeight()) {
                                    window(rows.upper[i], i in shown, Modifier.fillMaxSize())
                                }
                            }
                        }
                        stripPage -> strip?.invoke(stripPage in outerShown, true, Modifier.fillMaxSize())
                        else -> NestedPairs(afterRow, PageSize.Fixed(pairWidth)) { i ->
                            val at = wideAt + 1 + i
                            window(rows.upper.getOrNull(at), at in shown, Modifier.fillMaxSize())
                        }
                    }
                }
                RowDots(
                    state = outer,
                    count = rows.upper.size,
                    shown = shown,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = DOTS_INSET),
                    jump = ::jump,
                )
            }
            // The line between the U and L rows: drag it to make one bigger and the other smaller (owner, 2026-12-19).
            // The drag is read on the whole view (dividerDrag), which stays put: the line itself moves with the finger.
            Box(
                modifier = Modifier.fillMaxWidth().height(DIVIDER_TOUCH),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(width = 40.dp, height = 4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = DIM_DOT_ALPHA)),
                )
            }
            if (rows.lower.isNotEmpty()) {
                val lowerShown by mostlyVisible(lower)
                Box(modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
                    WindowRow(state = lower, pageSize = PageSize.Fill, modifier = Modifier.fillMaxSize()) { i ->
                        window(rows.lower[i], i == lower.settledPage, Modifier.fillMaxSize())
                    }
                    if (status != null) {
                        StatusLine(status, Modifier.align(Alignment.TopCenter).padding(top = DOTS_INSET))
                    }
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        RowDots(
                            state = lower,
                            count = rows.lower.size,
                            shown = lowerShown,
                            tinted = rows.lower.indexOfFirst { it?.role == FoundryWindow.Role.CLAUDE },
                            tint = CLAUDE_ORANGE,
                        )
                        SearchBar(query = query, onSubmit = onSubmit)
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    if (status != null) StatusLine(status, Modifier)
                    SearchBar(query = query, onSubmit = onSubmit)
                }
            }
        }
    }
    }
}

/**
 * Portrait windows in pairs inside one part of the U row ([SplitGroupView]): a row of its own, which moves the U row
 * once swiped past either end. The U row leaves the swipes that start on it to it.
 */
@Composable
private fun NestedPairs(state: PagerState, pageSize: PageSize, page: @Composable (Int) -> Unit) {
    val outer = LocalNestedRows.current
    val area = remember { Any() }
    DisposableEffect(outer) { onDispose { outer?.areas?.remove(area) } }
    WindowRow(
        state = state,
        pageSize = pageSize,
        modifier = Modifier.fillMaxSize().onGloballyPositioned { outer?.areas?.set(area, it.boundsInRoot()) },
        edge = 0.dp,
        page = page,
    )
}

/** [RowDots] down a line: tap one to jump there, slide along them to scrub. */
@Composable
private fun VerticalDots(state: PagerState, count: Int, shown: Set<Int>, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val slot = with(LocalDensity.current) { (DOT_SIZE + DOT_GAP).toPx() }
    val gap = with(LocalDensity.current) { DOT_GAP.toPx() }
    fun indexAt(y: Float, height: Int): Int {
        val start = (height - (count * slot - gap)) / 2
        return ((y - start) / slot).toInt().coerceIn(0, count - 1)
    }
    Column(
        modifier =
            modifier
                .width(DOT_TOUCH_HEIGHT)
                .clip(RoundedCornerShape(50))
                .background(OVER_PAGE_SCRIM)
                .pointerInput(count, state) {
                    detectTapGestures { at -> scope.launch { state.animateScrollToPage(indexAt(at.y, size.height)) } }
                }
                .pointerInput(count, state) {
                    detectVerticalDragGestures { change, _ ->
                        change.consume()
                        val i = indexAt(change.position.y, size.height)
                        if (i != state.currentPage) scope.launch { state.scrollToPage(i) }
                    }
                }
                .padding(vertical = DOT_END),
        verticalArrangement = Arrangement.spacedBy(DOT_GAP, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        repeat(count) { i ->
            val color = if (i in shown) Color.White else Color.White.copy(alpha = DIM_DOT_ALPHA)
            Box(modifier = Modifier.size(DOT_SIZE).clip(CircleShape).background(color))
        }
    }
}

/**
 * A row that turns up and down, one window per swipe: U2's stack of best results (owner, 2026-12-19; U0's pictures and videos before).
 * Up-and-down drags turn it ([upDownSwipes] on parts Compose draws, [SidewaysSwipeFrame] on live pages); sideways drags
 * move the row it sits in.
 */
@Composable
private fun UpDownRow(
    state: PagerState,
    modifier: Modifier,
    /** Whether the page on screen can still scroll toward its top (true) or bottom: then it takes the swipe. */
    pageScrolls: (towardTop: Boolean) -> Boolean = { false },
    page: @Composable (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val parent = LocalRowDrag.current
    val rowDrag = remember(state, parent) {
        FoundryRowDrag(state, scope, FLING_DP_PER_S * density, parent, vertical = true)
    }
    // The swipe handler outlives recompositions; it asks the latest stack.
    val scrolls by androidx.compose.runtime.rememberUpdatedState(pageScrolls)
    CompositionLocalProvider(LocalRowDrag provides rowDrag) {
        VerticalPager(
            state = state,
            modifier = modifier.upDownSwipes(rowDrag) { towardTop -> scrolls(towardTop) },
            pageSize = PageSize.Fill,
            pageSpacing = GAP,
            beyondViewportPageCount = 1,
            userScrollEnabled = false,
        ) { i -> page(i) }
    }
}

/** Turns an up-and-down row by up-and-down drags on the parts Compose draws (see [sidewaysSwipes]). */
private fun Modifier.upDownSwipes(rowDrag: FoundryRowDrag, pageScrolls: (Boolean) -> Boolean): Modifier =
    pointerInput(rowDrag) {
        val owner = Any()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            rowDrag.down()
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var total = Offset.Zero
            var upDown = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val delta = change.positionChange()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (!upDown) {
                        total += delta
                        val ratio = FoundryRowDrag.SIDEWAYS_RATIO
                        if (abs(total.y) > viewConfiguration.touchSlop && abs(total.y) > abs(total.x) * ratio) {
                            // The page scrolls first; at its end the swipe turns the row (owner, 2026-12-19).
                            if (pageScrolls(total.y > 0)) return@awaitEachGesture
                            // A page's frame may already be turning the row: then leave this swipe to it.
                            if (!rowDrag.begin(owner)) return@awaitEachGesture
                            upDown = true
                            rowDrag.drag(owner, total.y - delta.y)
                        } else if (abs(total.x) > viewConfiguration.touchSlop) {
                            // Sideways: the row this one sits in takes it.
                            return@awaitEachGesture
                        }
                    }
                    if (upDown) {
                        rowDrag.drag(owner, delta.y)
                        event.changes.forEach { it.consume() }
                    }
                }
            } finally {
                if (upDown) rowDrag.end(owner, tracker.calculateVelocity().y)
            }
        }
    }

/** What the search is doing ("Reading Google's AI answer… 7 sources so far"), laid over the windows. */
@Composable
private fun StatusLine(text: String, modifier: Modifier) {
    Text(
        text = text,
        modifier =
            modifier
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(50))
                .background(OVER_PAGE_SCRIM)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * One small dot per window in a row, like the home screen's page dots; the dots of the windows on screen are lit. A
 * small dark pill laid over the row's windows (owner, 2026-12-10; under the row before), shown only when the row has
 * more than one window. Tapping a dot jumps the row to that window, and sliding a finger along the dots scrubs through
 * the row (owner, 2026-12-06). Only the pill takes touches.
 */
@Composable
private fun RowDots(
    state: PagerState,
    count: Int,
    shown: Set<Int>,
    tinted: Int = -1,
    tint: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
    /** For a row made of several parts ([SplitUpperRow]): goes to window [index], animated or not. */
    jump: ((index: Int, animate: Boolean) -> Unit)? = null,
) {
    if (count <= 1) return
    val scope = rememberCoroutineScope()
    val slot = with(LocalDensity.current) { (DOT_SIZE + DOT_GAP).toPx() }
    val gap = with(LocalDensity.current) { DOT_GAP.toPx() }
    /** The window whose dot is under [x] (the nearest end one past either end of the dots). */
    fun indexAt(x: Float, width: Int): Int {
        val start = (width - (count * slot - gap)) / 2
        return ((x - start) / slot).toInt().coerceIn(0, count - 1)
    }
    Row(
        modifier =
            modifier
                .height(DOT_TOUCH_HEIGHT)
                .clip(RoundedCornerShape(50))
                .background(OVER_PAGE_SCRIM)
                .pointerInput(count, state, jump) {
                    detectTapGestures { at ->
                        val i = indexAt(at.x, size.width)
                        if (jump != null) jump(i, true) else scope.launch { state.animateScrollToPage(i) }
                    }
                }
                .pointerInput(count, state, jump) {
                    var last = -1
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val i = indexAt(change.position.x, size.width)
                        if (jump != null) {
                            if (i != last) jump(i, false)
                            last = i
                        } else if (i != state.currentPage) {
                            scope.launch { state.scrollToPage(i) }
                        }
                    }
                }
                .padding(horizontal = DOT_END),
        horizontalArrangement = Arrangement.spacedBy(DOT_GAP, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val lit = if (i == tinted) tint else Color.White
            val color = if (i in shown) lit else lit.copy(alpha = DIM_DOT_ALPHA)
            Box(modifier = Modifier.size(DOT_SIZE).clip(CircleShape).background(color))
        }
    }
}

/**
 * A row's dots as an upside-down L in its top-left corner (owner's option B, 2026-12-19: "inverted dot"), for U1's
 * own picture and video rows. The corner dot is the window the row opens on ([corner]: the first picture or video
 * found); the dots running down are the windows before it (Google's own picture or video search), the dots running
 * along the top the windows after it. The dots stay put; a light mark slides over the windows on
 * screen, showing how many lie each way. Tap a dot to jump to its window; slide along the L to scrub.
 */
@Composable
private fun LDots(
    state: PagerState,
    count: Int,
    corner: Int,
    shown: Set<Int>,
    modifier: Modifier = Modifier,
    tinted: Int = -1,
    tint: Color = Color.Unspecified,
) {
    if (count <= 1) return
    val cornerAt = corner.coerceIn(0, count - 1)
    val before = cornerAt
    val after = count - 1 - cornerAt
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val step = with(density) { (DOT_SIZE + DOT_GAP).toPx() }
    val pad = with(density) { (DOT_TOUCH_HEIGHT / 2).toPx() }
    /** Where window [i]'s dot sits: down the side before the corner, along the top after it. */
    fun at(i: Int): Offset {
        val k = i - cornerAt
        return if (k < 0) Offset(pad, pad - k * step) else Offset(pad + k * step, pad)
    }
    fun nearest(p: Offset): Int = (0 until count).minBy { (at(it) - p).getDistanceSquared() }
    val width = with(density) { (pad * 2 + after * step).toDp() }
    val height = with(density) { (pad * 2 + before * step).toDp() }
    Canvas(
        modifier =
            modifier
                .size(width, height)
                .pointerInput(count, cornerAt, state) {
                    detectTapGestures { p -> scope.launch { state.animateScrollToPage(nearest(p)) } }
                }
                .pointerInput(count, cornerAt, state) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val i = nearest(change.position)
                        if (i != state.currentPage) scope.launch { state.scrollToPage(i) }
                    }
                },
    ) {
        fun line(from: Int, to: Int) =
            Path().apply {
                moveTo(at(from).x, at(from).y)
                for (i in from + 1..to) lineTo(at(i).x, at(i).y)
                // One dot alone: a dot-long stroke, so a round cap still draws it.
                if (from == to) lineTo(at(to).x + 0.01f, at(to).y)
            }
        val join = StrokeJoin.Round
        drawPath(line(0, count - 1), OVER_PAGE_SCRIM, style = Stroke(pad * 2, cap = StrokeCap.Round, join = join))
        if (shown.isNotEmpty()) {
            drawPath(
                line(shown.min(), shown.max()),
                Color.White.copy(alpha = 0.9f),
                style = Stroke(pad * 1.3f, cap = StrokeCap.Round, join = join),
            )
        }
        val radius = DOT_SIZE.toPx() / 2
        for (i in 0 until count) {
            val base = if (i == tinted) tint else Color.White
            val color = if (i in shown) Color(0xFF141417) else base.copy(alpha = DIM_DOT_ALPHA + 0.25f)
            drawCircle(color, radius = if (i == cornerAt) radius * 1.3f else radius, center = at(i))
        }
    }
}

/** Space between dots: wide enough to land a finger on one. */
private val DOT_GAP = 10.dp

/** Height of the strip that takes taps and slides on the dots. */
private val DOT_TOUCH_HEIGHT = 20.dp

/** How far past the end dots a touch still counts as on the dots: the pill's ends. */
private val DOT_END = 10.dp

private val DOT_SIZE = 6.dp

/** How strongly the dots of windows that are off screen show. */
private const val DIM_DOT_ALPHA = 0.35f

/**
 * Keeps a row on its [opening] window while its windows change underneath, until the person moves the row.
 *
 * A group opens before Google's AI answer has been read: the row may hold one window at first (so the pager clamps to
 * window 0), and sources inserted later shift the windows by index. Without this the row opened on U0, or on U2 and U3,
 * instead of U1 and U2.
 *
 * @param alreadyMoved The row reopens where the person left it, so it must not be pulled back to [opening].
 * @return Whether the person has moved the row.
 */
@Composable
private fun KeepOpeningUntilMoved(state: PagerState, opening: Int, size: Int, alreadyMoved: Boolean): State<Boolean> {
    val moved = remember(state) { mutableStateOf(alreadyMoved) }
    var aligning by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collect { scrolling -> if (scrolling && !aligning) moved.value = true }
    }
    LaunchedEffect(state, size) {
        if (moved.value || size <= opening) return@LaunchedEffect
        val target = opening.coerceAtMost(size - 1)
        if (state.currentPage != target || state.currentPageOffsetFraction != 0f) {
            aligning = true
            try {
                state.scrollToPage(target)
            } finally {
                aligning = false
            }
        }
    }
    return moved
}

/**
 * The windows of a row that are more than half on screen (two in the upper row, one in the lower). Only these load
 * their pages, so windows passing by during a swipe stay placeholders (a search only loads what you look at).
 */
@Composable
private fun mostlyVisible(state: PagerState) =
    remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            info.visiblePagesInfo
                .filter { page ->
                    val start = maxOf(page.offset, info.viewportStartOffset)
                    val end = minOf(page.offset + info.pageSize, info.viewportEndOffset)
                    (end - start) * 2 > info.pageSize
                }
                .map { it.index }
                .toSet()
        }
    }

/**
 * One row of windows. Every sideways drag anywhere on the row moves the row (owner's rule: inside a window the page
 * only scrolls up and down), see [sidewaysSwipes]. Each swipe turns the row by exactly one window.
 */
@Composable
private fun WindowRow(
    state: PagerState,
    pageSize: PageSize,
    modifier: Modifier,
    edge: Dp = EDGE,
    page: @Composable (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    // A row inside another row's window (U0's images and videos) hands swipes past its ends to that row.
    val parent = LocalRowDrag.current
    val rowDrag = remember(state, parent) { FoundryRowDrag(state, scope, FLING_DP_PER_S * density, parent) }
    // Rows inside this row's windows (U1's pictures and videos) take the swipes that start on them.
    val inner = remember { NestedRows() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    CompositionLocalProvider(LocalRowDrag provides rowDrag, LocalNestedRows provides inner) {
        HorizontalPager(
            state = state,
            modifier =
                modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { origin = it.positionInRoot() }
                    .sidewaysSwipes(rowDrag) { at -> inner.contains(origin + at) },
            contentPadding = PaddingValues(horizontal = edge),
            pageSize = pageSize,
            pageSpacing = GAP,
            beyondViewportPageCount = 1,
            userScrollEnabled = false,
        ) { i -> page(i) }
    }
}

/** Where rows sit inside a row's windows (on screen), so the outer row leaves the swipes that start there alone. */
private class NestedRows {
    val areas = mutableStateMapOf<Any, Rect>()

    fun contains(at: Offset) = areas.values.any { it.contains(at) }
}

/** The [NestedRows] of the row a window sits in. */
private val LocalNestedRows = compositionLocalOf<NestedRows?> { null }

/** Whether the line between the rows can open windows here ([SplitGroupView]); only then are K and L0 interactive. */
private val LocalCanPick = compositionLocalOf { false }

/** Whether [url] is a web page off Google's own sites (a link followed out of K or L0). */
private fun leftGoogle(url: String): Boolean {
    val host = android.net.Uri.parse(url).host ?: return false
    return url.startsWith("http") && !Regex("(^|\\.)google\\.[a-z.]+$").containsMatchIn(host) &&
        !host.endsWith("gstatic.com") && !host.endsWith("googleusercontent.com")
}

/** K and L0: windows used like the page itself (owner, 2026-12-25). */
private fun isInteractive(window: FoundryWindow?) = window != null && (window.panel || window.role == FoundryWindow.Role.AI_MODE)

/** The row a window sits in, so its page frame ([SidewaysSwipeFrame]) can move it. */
private val LocalRowDrag = compositionLocalOf<FoundryRowDrag?> { null }

/**
 * Moves the row by sideways drags on the parts Compose draws (headers, ask cards, placeholders). Live pages are
 * native views whose touches Compose never sees; [SidewaysSwipeFrame] does the same job for them.
 */
private fun Modifier.sidewaysSwipes(rowDrag: FoundryRowDrag, leave: (Offset) -> Boolean = { false }): Modifier =
    pointerInput(rowDrag) {
        val owner = Any()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // A swipe that starts on a row inside one of this row's windows belongs to that inner row.
            if (leave(down.position)) return@awaitEachGesture
            rowDrag.down()
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var total = Offset.Zero
            var sideways = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val delta = change.positionChange()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (!sideways) {
                        total += delta
                        val ratio = FoundryRowDrag.SIDEWAYS_RATIO
                        if (abs(total.x) > viewConfiguration.touchSlop && abs(total.x) > abs(total.y) * ratio) {
                            // A page's frame may already be moving the row: then leave this swipe to it.
                            if (!rowDrag.begin(owner)) return@awaitEachGesture
                            sideways = true
                            // The way already come before the decision counts too (this event's move is added below).
                            rowDrag.drag(owner, total.x - delta.x)
                        } else if (abs(total.y) > viewConfiguration.touchSlop) {
                            return@awaitEachGesture
                        }
                    }
                    if (sideways) {
                        rowDrag.drag(owner, delta.x)
                        event.changes.forEach { it.consume() }
                    }
                }
            } finally {
                // Also when the gesture is cut short, so the row is never left claimed.
                if (sideways) rowDrag.end(owner, tracker.calculateVelocity().x)
            }
        }
    }

/**
 * The Group view's frame: Overview shows through, dimmed, around a panel. Tapping the dimmed part calls [onOutside].
 * The panel grows in and the dim fades in when it opens; when [closing] turns true they play backwards, then
 * [onClosed] runs.
 */
@Composable
private fun Overlay(
    closing: Boolean,
    backDrag: Float,
    onOutside: () -> Unit,
    onClosed: () -> Unit,
    panel: @Composable () -> Unit,
) {
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { opened = true }
    val progress by animateFloatAsState(
        targetValue = if (opened && !closing) 1f else 0f,
        animationSpec = tween(durationMillis = PANEL_ANIMATION_MS, easing = FastOutSlowInEasing),
        label = "panel",
        finishedListener = { if (closing) onClosed() },
    )
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(SCRIM.copy(alpha = SCRIM.alpha * progress))
                .clickable(interactionSource = null, indication = null, onClick = onOutside)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(start = PANEL_MARGIN, end = PANEL_MARGIN, top = PANEL_TOP_MARGIN, bottom = PANEL_MARGIN),
    ) {
        Surface(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val scale =
                            (PANEL_START_SCALE + (1f - PANEL_START_SCALE) * progress) * (1f - BACK_SHRINK * backDrag)
                        scaleX = scale
                        scaleY = scale
                        alpha = progress
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    // Taps inside the panel that nothing else takes must not close it.
                    .clickable(interactionSource = null, indication = null, onClick = {}),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            shadowElevation = 8.dp,
        ) {
            Box(modifier = Modifier.padding(top = 4.dp)) { panel() }
        }
    }
}

/**
 * Each series of tiles framed in a colour of its own, like a teacher's pens on a blackboard (owner, 2026-12-10: "to help
 * me visualise, put all borders for all different series of tiles in different colours"): the U row's pages orange,
 * U0's frame green, its pictures blue and its videos pink, the L row's AI answers yellow. A way to see the structure
 * while the design is worked out; false turns it off.
 */
private const val SERIES_COLOURS = true
private val SERIES_BORDER = 0.75.dp
private val SERIES_PAGES = Color(0xFFFF9F1C)
private val SERIES_MEDIA_FRAME = Color(0xFF3DDC84)
private val SERIES_PICTURES = Color(0xFF4FC3F7)
private val SERIES_VIDEOS = Color(0xFFFF4F9A)
private val SERIES_AI = Color(0xFFFFD60A)

/** [window]'s series colour (see [SERIES_COLOURS]), or null. */
private fun seriesColour(window: FoundryWindow?): Color? {
    if (!SERIES_COLOURS || window == null) return null
    return when (window.role) {
        FoundryWindow.Role.AI_MODE, FoundryWindow.Role.CLAUDE, FoundryWindow.Role.CHATGPT -> SERIES_AI
        FoundryWindow.Role.MEDIA -> SERIES_MEDIA_FRAME
        FoundryWindow.Role.SOURCE ->
            when {
                window.panel -> SERIES_PAGES
                window.kind == FoundrySource.Kind.IMAGE -> SERIES_PICTURES
                window.kind == FoundrySource.Kind.VIDEO -> SERIES_VIDEOS
                else -> SERIES_PAGES
            }
        FoundryWindow.Role.GOOGLE, FoundryWindow.Role.TAB -> SERIES_PAGES
    }
}

/** How long the panel takes to open or close. */
private const val PANEL_ANIMATION_MS = 260

/** How much smaller the panel gets at the end of a back swipe, before it closes. */
private const val BACK_SHRINK = 0.1f

/** The panel's size when it starts opening or finishes closing, as a share of its full size. */
private const val PANEL_START_SCALE = 0.86f

/** How much of Overview shows beside and below the Group view's panel: little, so the windows get the room. */
private val PANEL_MARGIN = 4.dp

/** The dimmed strip above the panel, the easiest place to tap to close it. */
private val PANEL_TOP_MARGIN = 40.dp

/** Dims Overview behind the panel. */
private val SCRIM = Color(0x99000000)

/** A window's frame around its page (or ask card): the site's icon in a corner and a long-press menu. */
@Composable
private fun WindowCard(
    window: FoundryWindow?,
    query: String,
    noSources: Boolean,
    menuOpen: Boolean,
    modifier: Modifier,
    onMenu: (open: Boolean) -> Unit,
    onOpen: (tabId: String) -> Unit,
    onReload: (tabId: String) -> Unit,
    onClose: (tabId: String) -> Unit,
    onAsk: (FoundryWindow) -> Unit,
    page: @Composable (FoundryWindow) -> Unit,
) {
    val tabId = window?.tabId
    Surface(
        modifier = modifier,
        shape = CARD_SHAPE,
        color = MaterialTheme.colorScheme.surfaceBright,
        shadowElevation = 4.dp,
        border = seriesColour(window)?.let { BorderStroke(SERIES_BORDER, it) },
    ) {
        // No header (owner, 2026-12-05): the page fills the window, with the site's icon small in its corner. Tap
        // opens the page; a long press gives Open, Reload and Close.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(3.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .then(
                        if (tabId == null) {
                            Modifier
                        } else {
                            // Parts Compose draws (placeholders, cards); live pages report taps through their frame.
                            Modifier.pointerInput(tabId) {
                                detectTapGestures(onTap = { onOpen(tabId) }, onLongPress = { onMenu(true) })
                            }
                        },
                    ),
        ) {
            when {
                window == null && noSources -> Placeholder(window = null, text = NO_SOURCES_TEXT, maxLines = 8)
                window == null -> Placeholder(window = null, text = "Reading Google's AI answer…")
                window.isAskWindow && window.tabId == null -> AskCard(window = window, query = query, onAsk = onAsk)
                else -> {
                    page(window)
                    if (window.isAskWindow && tabId != null && needsSignIn(rememberTabUrl(tabId))) {
                        val context = LocalContext.current
                        // Stop a logged-out AI going round its sign-in pages in the background.
                        LaunchedEffect(tabId) { context.components.useCases.sessionUseCases.stopLoading(tabId) }
                        SignInCard(window = window, onSignIn = { onOpen(tabId) })
                    }
                }
            }
            if (window != null) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .shadow(2.dp, CircleShape)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceBright)
                            .then(
                                // K's and L0's long press is the page's own: their icon gives Foundry's menu instead.
                                if (tabId != null && isInteractive(window) && LocalCanPick.current) {
                                    Modifier.pointerInput(tabId) { detectTapGestures(onTap = { onMenu(true) }) }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(2.dp),
                ) {
                    Badge(window = window, size = FAVICON_SIZE)
                }
            }
            // A video's own title, when the answer gave one: its thumbnail often says something else (owner,
            // 2026-12-06: "5 Things You Didn't Know About Ducks!" showed as "CAN'T FLY FOR WEEKS").
            // Without a title from the answer, the video page's own title (owner, 2026-12-06: a Cuddle Buddies video
            // had none and its thumbnail text was unreadable).
            val pageTitle = rememberTabTitle(window?.tabId)
            // The video page's own title by default (owner, 2026-12-06), the answer's title until the page has one.
            val caption =
                pageTitle?.removeSuffix(" - YouTube")?.takeIf { it.isNotBlank() && !it.startsWith("http") }
                    ?: window?.title?.takeIf { it.isNotBlank() }
            if (window?.kind == FoundrySource.Kind.VIDEO && caption != null && window.role == FoundryWindow.Role.SOURCE &&
                !window.key.startsWith("fallback:")
            ) {
                Text(
                    text = caption,
                    modifier =
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.6f))
                            // Room under the words for the row's dots where they lie over the window's bottom edge
                            // (U1's own view); in the Group view they sit in the top-left corner.
                            .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 6.dp + DOT_TOUCH_HEIGHT + DOTS_INSET),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (tabId != null) {
                DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenu(false) }) {
                    DropdownMenuItem(
                        text = { Text("Open") },
                        onClick = {
                            onMenu(false)
                            onOpen(tabId)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Reload") },
                        onClick = {
                            onMenu(false)
                            onReload(tabId)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Close") },
                        onClick = {
                            onMenu(false)
                            onClose(tabId)
                        },
                    )
                }
            }
        }
    }
}

/** The site icon in a window's corner: small, so the page gets the room. */
private val FAVICON_SIZE = 18.dp

/**
 * A window's live page. It starts the first time the window is shown and then stays while the row keeps the window
 * composed: removing a page view in the middle of a swipe crashes Compose, and keeping it avoids reloading.
 */
@Composable
private fun WindowPage(
    groupId: String,
    window: FoundryWindow,
    show: Boolean,
    picture: ImageBitmap?,
    liveViews: MutableMap<EngineView, String>,
    pageOwners: MutableMap<String, Any>,
    pageViews: MutableMap<String, EngineView>,
    onTap: (tabId: String) -> Unit,
    onLongPress: (tabId: String) -> Unit,
) {
    val context = LocalContext.current
    var tabId by remember(window.key) { mutableStateOf<String?>(null) }
    // The search opens the AI answer's tab itself, once Foundry's extension is ready (so the answer can be read). Until
    // then L0 waits: opening it here as well made a second AI Mode tab that asked Google twice and reported twice.
    val waitsForSearch = window.role == FoundryWindow.Role.AI_MODE && window.tabId == null
    LaunchedEffect(window.key, show, waitsForSearch) {
        if (show && tabId == null && !waitsForSearch) {
            context.components.core.store.flow().first { it.restoreComplete }
            tabId = FoundrySearchGroups.ensureTab(context, groupId, window).also {
                if (window.wantsReader) FoundryReader.prepare(context, it)
            }
        }
    }
    val id = tabId
    val session by produceState<EngineSession?>(initialValue = null, id) {
        if (id == null) return@produceState
        context.components.core.store
            .flow()
            .map { it.findTab(id)?.engineState?.engineSession }
            .distinctUntilChanged()
            .collect { value = it }
    }
    val current = session
    // Its page was unloaded while the window is on screen (the panel's delayed unload, or Firefox's own on low
    // memory): ask for it again, or the window stayed a placeholder for good (audit 2026-12-13, item 2).
    LaunchedEffect(id, show, current == null) {
        if (show && id != null && current == null) {
            context.components.core.store.flow().first { it.restoreComplete }
            FoundrySearchGroups.ensureTab(context, groupId, window.copy(tabId = id))
        }
    }
    if (current == null) {
        Placeholder(window = window, text = label(window))
        return
    }
    val liveId = id ?: return
    // Plain pages read as articles; L0 shows just Google's answer (owner, 2026-12-05).
    if (window.wantsReader || window.role == FoundryWindow.Role.AI_MODE) {
        LaunchedEffect(current, liveId) { FoundryReader.attach(context, current, liveId) }
    }
    if (window.role == FoundryWindow.Role.AI_MODE) {
        LaunchedEffect(current) { FoundrySearchGroups.watchAnswer(context, groupId, current) }
    }
    // Google's results, Google Images and YouTube's search report their top results, for kinds the answer leaves empty.
    // Google's own answer box too, so its page can report (and, for testing, save) what it found.
    if (window.role == FoundryWindow.Role.GOOGLE || window.isStandIn || window.panel) {
        LaunchedEffect(current) { FoundrySearchGroups.watchTop(context, groupId, current) }
    }
    var liveView by remember(current) { mutableStateOf<EngineView?>(null) }
    // Overview's card for a group shows its tabs' thumbnails, but the browser only takes them of the selected tab:
    // take one of each window a moment after its page has loaded.
    LaunchedEffect(liveId, liveView) {
        val view = liveView ?: return@LaunchedEffect
        context.components.core.store
            .flow()
            .map { it.findTab(liveId)?.content?.loading }
            .distinctUntilChanged()
            .collectLatest { loading ->
                if (loading == false) {
                    delay(THUMBNAIL_DELAY_MS)
                    if (pageViews[liveId] === view) pageBitmap(view)?.let { saveThumbnail(context, liveId, it) }
                }
            }
    }
    // The window shown last takes the page; one that is only composed (a neighbour) takes it if nobody has it.
    val me = remember { Any() }
    LaunchedEffect(liveId, show) {
        if (show || pageOwners[liveId] == null) pageOwners[liveId] = me
    }
    DisposableEffect(liveId) { onDispose { if (pageOwners[liveId] === me) pageOwners -= liveId } }
    val mine = pageOwners[liveId] === me
    val rowDrag = LocalRowDrag.current
    // Only where the line between the rows can open them, and never a still copy (its links lead nowhere).
    val interactive = isInteractive(window) && LocalCanPick.current && rememberTabUrl(liveId)?.startsWith("data:") != true
    key(current) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                val view = context.components.core.engine.createView(viewContext)
                // Draw through a TextureView, not Gecko's default SurfaceView: a SurfaceView ignores the panel's
                // clipping and fade, so pages drew outside the panel's edge and stayed solid while it closed.
                (view.asView() as? ViewGroup)?.children?.filterIsInstance<GeckoView>()?.firstOrNull()
                    ?.setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
                liveViews[view] = liveId
                liveView = view
                SidewaysSwipeFrame(viewContext, rowDrag).apply { addView(view.asView()) }
            },
            update = { frame ->
                val view = frame.getChildAt(0) as? EngineView
                if (view != null && mine && pageViews[liveId] !== view) {
                    // The other window lets go first: a page draws in one view at a time.
                    pageViews.remove(liveId)?.release()
                    try {
                        view.render(current)
                        pageViews[liveId] = view
                    } catch (e: IllegalStateException) {
                        // Still held elsewhere; it shows here the next time this window is shown.
                    }
                }
                frame.rowDrag = rowDrag
                frame.pageEdge = { towardTop -> FoundryReader.atEdge(liveId, towardTop) }
                frame.onTap = { onTap(liveId) }
                frame.onLongPress = { onLongPress(liveId) }
                // K and L0 are used like the page itself (owner, 2026-12-25); dragging the line opens them.
                frame.interactive = interactive
            },
            onRelease = { frame ->
                (frame.getChildAt(0) as? EngineView)?.let {
                    liveViews -= it
                    if (pageViews[liveId] === it) pageViews -= liveId
                    it.release()
                }
            },
        )
    }
    // Its page is shown in another window now (U2's stack): say what it is instead of a blank page.
    if (!mine && picture == null) Placeholder(window = window, text = label(window))
    if (picture != null) {
        Image(
            bitmap = picture,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds,
        )
    }
}

/**
 * Unloads (suspends) [tabIds]' pages when a group's panel closes, except the selected tab: each search can otherwise
 * keep 10+ pages in memory (about 70 MB each on the emulator). The browser keeps their state; a window reloads its
 * page the next time it is shown. The pages on screen when the panel closed, and the AI answer, stay loaded.
 */
private fun unloadHiddenPages(context: Context, tabIds: List<String>) {
    val store = context.components.core.store
    val selected = store.state.selectedTabId
    tabIds.filter { it != selected && store.state.findTab(it)?.engineState?.engineSession != null }.forEach {
        store.dispatch(EngineAction.SuspendEngineSessionAction(it))
    }
}

/** How long after a window's page has loaded before its thumbnail is taken, so it has drawn. */
private const val THUMBNAIL_DELAY_MS = 1_500L

/** Stores [bitmap] as [tabId]'s thumbnail, as the browser does for the selected tab, so Overview can show it. */
private fun saveThumbnail(context: Context, tabId: String, bitmap: Bitmap) {
    context.components.core.store.dispatch(ContentAction.UpdateThumbnailAction(tabId, bitmap))
}

/** A still picture of what a live page shows now, read from the TextureView it draws into; null if it has none yet. */
internal fun pageBitmap(view: EngineView): Bitmap? {
    fun find(v: View): TextureView? =
        v as? TextureView ?: (v as? ViewGroup)?.children?.firstNotNullOfOrNull { find(it) }
    // At half size: a thumbnail or the still shown while the panel closes needs no more (audit item 9).
    return find(view.asView())?.takeIf { it.isAvailable && it.width > 1 }?.let { it.getBitmap(it.width / 2, it.height / 2) }
}

/** An AI window before it is asked: what you searched, the AI's symbol, and an Ask button. */
@Composable
private fun AskCard(window: FoundryWindow, query: String, onAsk: (FoundryWindow) -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Badge(window = window, size = 56.dp)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "“$query”",
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Button(onClick = { onAsk(window) }) { Text(text = "Ask ${window.title}") }
    }
}

/**
 * The progress line while Google's answer is being read: how many sources the answer itself has cited so far, not
 * counting the search's own Google Images and YouTube windows or the fillers standing in (owner, 2026-12-09: "it says
 * 5, what are they?" and none were the answer's).
 */
private fun readingStatus(search: FoundrySearchGroup): String {
    val sources = search.windows.filter { it.role == FoundryWindow.Role.SOURCE && !it.isStandIn && !it.panel }
    val count = sources.count { !it.filler }
    return when {
        count == 0 && sources.any { it.filler } -> "Reading Google's AI answer… none cited yet; Google's top results stand in"
        count == 0 -> "Reading Google's AI answer…"
        count == 1 -> "Reading Google's AI answer… 1 source so far"
        else -> "Reading Google's AI answer… $count sources so far"
    }
}

/** Google's "unusual traffic" check (a CAPTCHA) instead of the page asked for. */
private val GOOGLE_CHECK = Regex("""^https://www\.google\.[a-z.]+/sorry/""")

private const val GOOGLE_CHECK_TEXT = "Google wants to check you're not a robot: tap L0"

/** Shown in U1 when Google's AI answer cited nothing (yet), instead of an empty space. */
private const val NO_SOURCES_TEXT =
    "Google's AI answer hasn't cited any sources. If it does, they'll appear here. Meanwhile: Google's results (U-1, " +
        "to the left) and the AI answer (L0)."

/** The status line once Google's AI answer is done and cited nothing: the search's own top results stand in. */
private const val CITED_NOTHING_TEXT = "Google's AI answer cites no sources; Google's top results stand in"

@Composable
private fun Placeholder(window: FoundryWindow?, text: String, maxLines: Int = 2) {
    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Badge(window = window, size = 48.dp)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = text,
            textAlign = TextAlign.Center,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun GoneMessage() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = "This group has no open tabs.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A window's symbol: the AI's colours for Claude and ChatGPT, a play sign for videos, else the site's initial. */
@Composable
private fun Badge(window: FoundryWindow?, size: Dp) {
    val colors = MaterialTheme.colorScheme
    val (glyph, background, foreground) =
        when {
            window == null -> Triple("…", colors.surfaceVariant, colors.onSurfaceVariant)
            window.role == FoundryWindow.Role.CLAUDE -> Triple("✳", CLAUDE_ORANGE, Color.White)
            window.role == FoundryWindow.Role.CHATGPT -> Triple("⊛", Color.Black, Color.White)
            window.role == FoundryWindow.Role.AI_MODE -> Triple("G✦", colors.primary, colors.onPrimary)
            window.role == FoundryWindow.Role.GOOGLE -> Triple("G", colors.primary, colors.onPrimary)
            window.kind == FoundrySource.Kind.VIDEO -> Triple("▶", VIDEO_RED, Color.White)
            window.kind == FoundrySource.Kind.IMAGE -> Triple("▣", colors.tertiary, colors.onTertiary)
            else ->
                Triple(
                    siteName(host(window.url)).take(1).uppercase(),
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                )
        }
    val icon = rememberTabIcon(window?.tabId)
    Box(modifier = Modifier.size(size).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        if (icon != null) {
            Image(bitmap = icon, contentDescription = null, modifier = Modifier.fillMaxSize().padding(size / 6))
        } else {
            Text(text = glyph, color = foreground, maxLines = 1, fontSize = (size.value * 0.42f).sp)
        }
    }
}

/**
 * Whether an AI window landed on its sign-in page (a logged-out AI redirects there; in a small window it looked like a
 * broken page, or went round login → new chat → logout for ever). Claude keeps the question in its sign-in address
 * and asks it once you are in.
 */
private fun needsSignIn(url: String?): Boolean {
    val uri = Uri.parse(url ?: return false)
    val host = uri.host.orEmpty()
    val path = uri.path.orEmpty()
    val claudeAuth = listOf("/login", "/logout", "/magic-link").any { path.startsWith(it) }
    return (host == "claude.ai" && claudeAuth) ||
        host == "auth.openai.com" ||
        (host == "chatgpt.com" && path.startsWith("/auth"))
}

/** Covers an AI window that needs you to sign in: says so, and opens the sign-in page full screen. */
@Composable
private fun SignInCard(window: FoundryWindow, onSignIn: () -> Unit) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Badge(window = window, size = 56.dp)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Sign in to ${window.title} to ask it here. Your question is kept: once you are in, " +
                "${window.title} answers it, and Back brings you here.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Button(onClick = onSignIn) { Text(text = "Sign in to ${window.title}") }
    }
}

/** The address of a tab's page, kept up to date. */
@Composable
private fun rememberTabUrl(tabId: String): String? {
    val context = LocalContext.current
    val url by produceState<String?>(initialValue = null, tabId) {
        context.components.core.store
            .flow()
            .map { it.findTab(tabId)?.content?.url }
            .distinctUntilChanged()
            .collect { value = it }
    }
    return url
}

/** The title of a window's tab once its page has one. */
@Composable
private fun rememberTabTitle(tabId: String?): String? {
    val context = LocalContext.current
    val title by produceState<String?>(initialValue = null, tabId) {
        if (tabId == null) return@produceState
        context.components.core.store
            .flow()
            .map { it.findTab(tabId)?.content?.title }
            .distinctUntilChanged()
            .collect { value = it }
    }
    return title
}

/** The site icon of a window's tab once the page has given one, so plain tabs show their site, not a letter. */
@Composable
private fun rememberTabIcon(tabId: String?): ImageBitmap? {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(initialValue = null, tabId) {
        if (tabId == null) return@produceState
        context.components.core.store
            .flow()
            .map { it.findTab(tabId)?.content?.icon }
            .distinctUntilChanged()
            .collect { bitmap -> value = bitmap?.asImageBitmap() }
    }
    return icon
}

/**
 * The part of a host people recognise: "in.trip.com" gives "trip", "www.bbc.co.uk" gives "bbc". Used for a window's
 * letter while its site icon hasn't loaded.
 */
private fun siteName(host: String): String {
    val labels = host.split('.').filter { it.isNotEmpty() }
    if (labels.size < 2) return host
    val secondLevel = labels[labels.size - 2]
    return if (secondLevel in SECOND_LEVEL_SUFFIXES && labels.size >= 3) labels[labels.size - 3] else secondLevel
}

private val SECOND_LEVEL_SUFFIXES = setOf("co", "com", "org", "net", "ac", "gov", "edu")

private val CLAUDE_ORANGE = Color(0xFFD97757)
private val VIDEO_RED = Color(0xFFE62117)

private fun label(window: FoundryWindow): String =
    when (window.role) {
        FoundryWindow.Role.AI_MODE -> "Google AI answer"
        FoundryWindow.Role.GOOGLE -> "Google results"
        FoundryWindow.Role.CLAUDE, FoundryWindow.Role.CHATGPT -> window.title
        FoundryWindow.Role.SOURCE ->
            when {
                window.panel -> "Google's own answer"
                // U0u0 and U0l0 wait while U0u1 and U0l1 load first.
                window.isStandIn && window.kind == FoundrySource.Kind.VIDEO -> "Finding videos…"
                window.isStandIn -> "Finding pictures…"
                else -> sourceLabel(window)
            }
        FoundryWindow.Role.TAB -> window.title.ifBlank { host(window.url) }
        FoundryWindow.Role.MEDIA -> window.title
    }

private fun sourceLabel(window: FoundryWindow): String =
    when (window.kind) {
        FoundrySource.Kind.VIDEO -> "Video · ${host(window.url)}"
        FoundrySource.Kind.IMAGE -> "Image · ${host(window.url)}"
        FoundrySource.Kind.PAGE -> host(window.url)
    }

private fun host(url: String): String = Uri.parse(url).host.orEmpty().removePrefix("www.").removePrefix("m.")

@Composable
private fun SearchBar(query: String, onSubmit: (String) -> Unit) {
    var text by remember(query) { mutableStateOf(TextFieldValue(query)) }
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    // Tapping the box selects the current search, so typing starts a new one instead of adding to it.
    LaunchedEffect(focused) {
        if (focused) {
            delay(SELECT_ALL_DELAY_MS)
            text = text.copy(selection = TextRange(0, text.text.length))
        }
    }
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
        // Over L0's page (owner, 2026-12-10), so it has a ground of its own.
        val ground = MaterialTheme.colorScheme.surfaceContainerHigh
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = ground,
                    unfocusedContainerColor = ground,
                ),
            singleLine = true,
            // Plain tab groups have no search of their own, so say what the box does.
            placeholder = { Text(text = "Search for something new") },
            shape = RoundedCornerShape(30.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(
                    onSearch = {
                        keyboard?.hide()
                        onSubmit(text.text)
                    },
                ),
        )
    }
}

/** Lets the tap that focused the search box place its cursor first, so selecting everything isn't undone. */
private const val SELECT_ALL_DELAY_MS = 50L
