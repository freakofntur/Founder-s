/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
import android.util.Base64
import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.action.EngineAction
import mozilla.components.browser.state.selector.findTab
import mozilla.components.concept.engine.EngineSession
import mozilla.components.feature.tabgroups.storage.data.TabGroup
import mozilla.components.lib.state.ext.flow
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.fenix.ext.components
import java.io.File
import java.util.UUID

/**
 * One window of a search group. Its tab is created the first time the window is shown (or, for an AI, asked), so a
 * search only loads what you look at.
 *
 * @param key Stable within a group: "aimode", "google", "claude", "chatgpt", or "src:" plus the source's address.
 * @param tabId The tab showing this window, or null until it is first shown.
 */
data class FoundryWindow(
    val key: String,
    val role: Role,
    val url: String,
    val title: String,
    val kind: FoundrySource.Kind = FoundrySource.Kind.PAGE,
    val tabId: String? = null,
    /** See [FoundrySource.labelled]. */
    val labelled: Boolean = false,
    /**
     * Not from the AI answer: the top result of the search's own Google, Google Images or YouTube window, standing in
     * because the answer cited nothing of its kind (owner, 2026-12-09). Always placed after the answer's own.
     */
    val filler: Boolean = false,
    /**
     * 0 if this window is the one result the search's own windows put first for its kind (the filler, or the answer's
     * source with the same address), else -1. That one comes first in its row (owner, 2026-12-09).
     */
    val topRank: Int = -1,
    /** The sentence the answer cites from this source, or "" (see [FoundrySource.passage]). */
    val passage: String = "",
    /** Google's own answer (a quick answer box, a knowledge panel) isolated from its "All" page: always U1. */
    val panel: Boolean = false,
) {
    /**
     * What the window holds; [FoundrySearchGroup.rows] places windows by role. [TAB] is a tab of a normal group.
     * [MEDIA] is not a tab: it is U1, the search's images and videos as a group of their own (owner, 2026-12-06).
     */
    enum class Role { AI_MODE, GOOGLE, SOURCE, CLAUDE, CHATGPT, TAB, MEDIA }

    /** Whether this window shows its page as a reading view: a plain web page, not an AI, Google or a video. */
    val wantsReader: Boolean
        get() = (role == Role.SOURCE || role == Role.TAB) && kind == FoundrySource.Kind.PAGE && !panel

    /** Whether this is an AI that is only asked when the user says so. */
    val isAskWindow: Boolean
        get() = role == Role.CLAUDE || role == Role.CHATGPT

    /** Whether the page shows as a reading view in its window: not a video site, a social post or a thread. */
    val readsInWindow: Boolean
        get() = !NO_READING_VIEW.containsMatchIn(Uri.parse(url).host.orEmpty())

    /** U0u0 or U0l0: Google Images or YouTube's video search for the search, kept as windows of their own. */
    val isStandIn: Boolean
        get() = key.startsWith(FALLBACK)
}

/**
 * The two rows of a search group's view. A null entry is a window still waiting for Google's AI answer to be read.
 *
 * @param upper U0, U1, …: tall windows. U0 is Google's results, U1 the images and videos the AI answer cites (as one
 *   window that opens into their own view), then the pages it cites.
 * @param lower L0, L1, …: landscape windows. L0 is the AI answer, then the AI ask windows.
 */
data class FoundryRows(val upper: List<FoundryWindow?>, val lower: List<FoundryWindow?>) {
    /** Drops any window whose tab is already shown in an earlier window: a page can only be shown in one place. */
    fun shownOnce(): FoundryRows {
        val used = HashSet<String>()
        fun List<FoundryWindow?>.once() = filter { w -> w?.tabId == null || used.add(w.tabId) }
        return FoundryRows(upper.once(), lower.once())
    }

    companion object {
        /**
         * The window a search group's upper row opens on: U2, the first result or Google's own answer, with U3 beside
         * it. Names since 2026-12-19 (owner: "do the shift and rename"): U0 = Google's results, U1 = the pictures and
         * videos frame, U2 = the first result / answer box, U3… = the AI answer's sources; one swipe back shows U1.
         */
        const val UPPER_OPENING = 2

        /** The lower row opens on L0, Google's AI answer: often good enough as a first read (owner, 2026-12-01). */
        const val LOWER_OPENING = 0

        /**
         * Lays out a normal tab group (no search, no AI answer) the same way a search group lays out its sources:
         * pages in the upper row and videos and images in the lower row, each in the group's tab order. With no
         * videos or images there is no lower row and the pages get the whole height.
         */
        fun forTabs(tabs: List<FoundryWindow>): FoundryRows {
            val media = tabs.filter { it.kind != FoundrySource.Kind.PAGE }
            val pages = tabs.filter { it.kind == FoundrySource.Kind.PAGE }
            return if (pages.isEmpty()) FoundryRows(upper = media, lower = emptyList()) else FoundryRows(pages, media)
        }
    }
}

/**
 * A search shown as a tab group: Fenix's own tab group (so it appears in the tabs view like any other group) plus
 * what Foundry needs to lay it out.
 *
 * @param id Also the Fenix tab group's id.
 * @param sourcesRead Whether Google's AI answer has been read (or reading gave up).
 */
data class FoundrySearchGroup(
    val id: String,
    val query: String,
    val windows: List<FoundryWindow>,
    val sourcesRead: Boolean,
    val created: Long,
) {
    /**
     * Places the windows in the U and L rows (see `docs/design/service-tabs.md`, "What goes where").
     *
     * The browser's tab group decides what is in the group ([live]): a window whose tab was closed or moved to another
     * group leaves the rows (an AI window goes back to its Ask card instead), and tabs added to the group in Overview
     * join the rows after the search's own windows, pages above and videos and images below.
     */
    fun rows(live: FoundryGroupTabs? = null): FoundryRows {
        val placed = windows.mapNotNullTo(HashSet()) { it.tabId }
        val kept =
            windows.mapNotNull { w ->
                when {
                    live == null || w.tabId == null || live.holds(w.tabId) -> w
                    w.isAskWindow -> w.copy(tabId = null)
                    else -> null
                }
            }
        fun window(role: FoundryWindow.Role) = kept.firstOrNull { it.role == role }
        val ai = listOfNotNull(window(FoundryWindow.Role.AI_MODE))
        val google = listOfNotNull(window(FoundryWindow.Role.GOOGLE))
        val asks = listOfNotNull(window(FoundryWindow.Role.CLAUDE), window(FoundryWindow.Role.CHATGPT))
        // A stray copy of the search's own Google pages (left by an older build) is not a source.
        val added = live?.tabs.orEmpty().filter { it.tabId !in placed && !isGoogleSearch(it.url) }
        val addedPages = added.filter { it.kind == FoundrySource.Kind.PAGE }
        val addedMedia = added.filter { it.kind != FoundrySource.Kind.PAGE }
        if (!sourcesRead) {
            return FoundryRows(
                upper = google + listOf(MEDIA_WINDOW) + listOf(null) + addedPages,
                lower = ai + asks + addedMedia,
            )
                .shownOnce()
        }

        // Pages that read in the window come before videos, social posts and threads, which have no reading view
        // (owner, 2026-12-09: every swipe to get past one counts).
        // Google's own answer, when it has one, comes first of all (owner, 2026-12-09).
        val pages =
            kept.filter { it.panel } +
                kept.filter { it.role == FoundryWindow.Role.SOURCE && it.kind == FoundrySource.Kind.PAGE && !it.panel }
                    .inOrder { rest -> rest.sortedBy { !it.readsInWindow } }
        // U1 is always the search's images and videos, as one window that opens into their own view (owner,
        // 2026-12-06): as single windows in the lower row they looked good but didn't help. When the answer cites
        // none, Google's own Images and Videos results stand in (see [mediaRows]).
        // No cited pages: the window after U1 says so, instead of leaving a blank space.
        // U0 is the images and videos (inline, their own rows), U1 Google's results, then the cited pages (owner,
        // 2026-12-06: the split window sits leftmost, so it doesn't get in the way of swiping the U row).
        // U-1 is Google's results, off screen to the left (owner, 2026-12-09: "like we had it in the beginning"), then
        // U0 and the pages from U1 on. L-1 is kept free for a dictionary.
        return FoundryRows(
            upper = google + listOf(MEDIA_WINDOW) + pages.ifEmpty { listOf(null) } + addedPages,
            lower = ai + asks + addedMedia,
        ).shownOnce()
    }

    /**
     * The rows of U1, the images and videos the answer cites: images above and videos below, both as landscape
     * windows like the lower row (owner, 2026-12-06). With only one kind, it takes the upper row.
     */
    fun mediaRows(live: FoundryGroupTabs? = null): FoundryRows {
        val media =
            windows.filter {
                it.role == FoundryWindow.Role.SOURCE &&
                    it.kind != FoundrySource.Kind.PAGE &&
                    !it.key.startsWith(FALLBACK) &&
                    (live == null || it.tabId == null || live.holds(it.tabId))
            }
        // U1u0 is always Google Images and U1l0 always YouTube's video search; the answer's own images and videos
        // follow, in the answer's order (owner, 2026-12-06).
        // Plain order (owner, 2026-12-19, replacing the earlier "labelled first" and "fillers last" rules): U1x1 is the
        // top result of U1x0 (Google Images, YouTube), then the answer's own in the answer's order (U1x2 its first).
        val images = listOf(fallback(IMAGES)) + media.filter { it.kind == FoundrySource.Kind.IMAGE }.topFirst()
        val videos = listOf(fallback(VIDEOS)) + media.filter { it.kind == FoundrySource.Kind.VIDEO }.topFirst()
        return FoundryRows(images, videos)
    }

    /**
     * A row's sources in order (owner, 2026-12-09): the answer's source that is also the search's own first result,
     * then the answer's other sources ([rest] may order them), then the filler.
     */
    private fun List<FoundryWindow>.inOrder(
        rest: (List<FoundryWindow>) -> List<FoundryWindow> = { it },
    ): List<FoundryWindow> {
        val cited = filterNot { it.filler }
        return cited.filter { it.topRank >= 0 }.sortedBy { it.topRank } +
            rest(cited.filter { it.topRank < 0 }) +
            filter { it.filler }
    }

    /** U1's order: the search's own top result (a filler, or the answer's source at the same address), then the rest. */
    private fun List<FoundryWindow>.topFirst(): List<FoundryWindow> {
        val top = filter { it.topRank >= 0 }.sortedBy { it.topRank }.take(1)
        return top + filterNot { it in top || it.filler } + filter { it.filler && it !in top }
    }

    /** Google Images or YouTube's video results for this search, as kept once first shown. */
    private fun fallback(which: String): FoundryWindow {
        val key = FALLBACK + which
        windows.firstOrNull { it.key == key }?.let { return it }
        val images = which == IMAGES
        return FoundryWindow(
            key = key,
            role = FoundryWindow.Role.SOURCE,
            // Images: Google Images for photos on flickr.com (tbs=itp:photo), fitted to the window by our page script
            // (foundry=u1, aimode.js fitResults). Videos: Google's plain results (udm=14) on youtube.com. Their top
            // results stand in for the answer's (owner, 2026-12-09).
            url =
                if (images) {
                    "https://www.google.com/search?udm=2&tbs=itp:photo&foundry=u1&q=${Uri.encode("$query site:flickr.com")}"
                } else {
                    "https://www.google.com/search?udm=14&q=${Uri.encode("$query site:youtube.com")}"
                },
            title = if (images) "Google Images" else "YouTube",
            kind = if (images) FoundrySource.Kind.IMAGE else FoundrySource.Kind.VIDEO,
        )
    }

    /** U1 while closed: Google Images above YouTube's video search. */
    fun mediaPreview(live: FoundryGroupTabs? = null): Pair<FoundryWindow?, FoundryWindow?> {
        val rows = mediaRows(live)
        return rows.upper.first() to rows.lower.first()
    }

    private fun isGoogleSearch(url: String): Boolean {
        val uri = Uri.parse(url)
        return uri.host.orEmpty().matches(GOOGLE_HOST) && uri.path == "/search"
    }

    /** Whether the answer was read and cited nothing, so the view should open on Google's own windows instead. */
    val hasNoSources: Boolean
        get() = sourcesRead &&
            windows.none { it.role == FoundryWindow.Role.SOURCE && !it.isStandIn && !it.filler && !it.panel }
}

/**
 * What an address points to, for telling duplicates apart: the same YouTube video, or the same page or picture without
 * its tracking parameters, counts as one.
 */
internal fun sourceIdentity(url: String): String =
    runCatching {
        val uri = Uri.parse(url)
        val host = uri.host.orEmpty().lowercase().removePrefix("www.").removePrefix("m.")
        val video =
            when (host) {
                "youtu.be" -> uri.path?.trim('/')
                "youtube.com" -> uri.getQueryParameter("v") ?: uri.path?.substringAfter("/shorts/", "")?.trim('/')
                else -> null
            }
        if (!video.isNullOrBlank()) return@runCatching "yt:$video"
        val query =
            uri.queryParameterNames.filterNot { it.startsWith("utm_") }.sorted()
                .joinToString("&") { "$it=${uri.getQueryParameter(it)}" }
        host + uri.path.orEmpty().trimEnd('/') + if (query.isEmpty()) "" else "?$query"
    }.getOrDefault(url)

/** Key prefix of U1's stand-in windows: Google's own Images and Videos results. */
private const val FALLBACK = "fallback:"
private const val IMAGES = "images"
private const val VIDEOS = "videos"

/** U1 of a search: not a tab, a door to the search's images and videos. */
val MEDIA_WINDOW = FoundryWindow(key = "media", role = FoundryWindow.Role.MEDIA, url = "", title = "Images and videos")

private val GOOGLE_HOST = Regex("""(www\.)?google\.[a-z.]+""")

/** Sites whose pages don't read in a window: videos, social posts and threads. */
private val NO_READING_VIEW =
    Regex(
        """(^|\.)(youtube\.com|youtu\.be|facebook\.com|instagram\.com|tiktok\.com|x\.com|twitter\.com|""" +
            """reddit\.com|pinterest\.[a-z.]+|threads\.net)$""",
    )

/**
 * What the browser's own tab group holds right now, for laying out a search group by it.
 *
 * @param tabs The group's open tabs as windows, in tab order.
 * @param open Every open tab's id.
 * @param elsewhere Ids of tabs that belong to another group.
 * @param restored Whether the browser has restored its tabs; before that no tab counts as closed.
 */
data class FoundryGroupTabs(
    val tabs: List<FoundryWindow>,
    val open: Set<String>,
    val elsewhere: Set<String>,
    val restored: Boolean,
) {
    /** Whether [tabId] is still open and still in this group. */
    fun holds(tabId: String): Boolean = !restored || (tabId in open && tabId !in elsewhere)
}

/**
 * Creates search groups and remembers their layout. Fenix stores the group and its tabs; this keeps which tab is
 * which window, in a small JSON file, so the group view survives an app restart.
 */
object FoundrySearchGroups {
    private const val FILE_NAME = "foundry-search-groups.json"

    /** Where each group's rows were left, by group id; kept for every kind of group, search or not. */
    /** Where groups were left. A new name on 2026-12-09: U-1 shifted the upper row, so old positions were one off. */
    private const val POSITIONS_FILE = "foundry-group-positions-2.json"

    /** The most groups whose row positions are remembered; the least recently moved are dropped first. */
    private const val MAX_POSITIONS = 100

    /** The most groups remembered; older ones fall back to Fenix's plain group view. */
    private const val MAX_GROUPS = 50

    /** The most cited sources kept per search. */
    private const val MAX_SOURCES = 16

    /** How many of the answer's images and videos a search keeps (U1), apart from its pages. */
    private const val MAX_MEDIA = 16

    private fun FoundryWindow.isPage() = kind == FoundrySource.Kind.PAGE

    /** How long to wait for Google's AI answer before showing the group without sources. */
    private const val GIVE_UP_MS = 45_000L

    /**
     * The one result each search's own windows put first, by kind: Google's (U1), Google Images on flickr.com (U0u0)
     * and Google on youtube.com (U0l0). The first report is kept: the pages reshuffle as they load. Not saved.
     */
    private val tops = HashMap<String, MutableMap<FoundrySource.Kind, FoundrySource>>()

    /**
     * Each search's still copy of Google's own answer (aimode.js answerSnapshot), until U1's tab is made from it. Not
     * saved: after a restart the tab already holds it, or U1 loads the live page.
     */
    private val answerCopies = HashMap<String, String>()


    /** How long after a search starts its card page joins the search's tab group (made with the AI tab, just before). */
    private const val CARD_PAGE_GROUP_DELAY_MS = 1_500L

    /** A card page with no card goes after this long even if it gave no first result. */
    private const val CARD_PAGE_MAX_MS = 60_000L

    /** How long a search shows that it is still reading Google's answer, at most (sources can come later still). */
    private const val STOP_READING_MS = 200_000L

    /** Searches whose AI answer is still being read, for the Group view's progress line. Not saved. */
    val reading = MutableStateFlow<Set<String>>(emptySet())

    private fun stopReading(id: String) {
        reading.value -= id
    }

    /** How long to wait for a new tab's page session. */
    private const val SESSION_TIMEOUT_MS = 10_000L

    private const val GROUP_THEME = "Blue"

    /** How long an emptied search group waits before it is deleted: a little longer than the "Undo" message shows. */
    private const val UNDO_GRACE_MS = 8_000L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val state = MutableStateFlow<Map<String, FoundrySearchGroup>?>(null)

    /** The tabs of every search group's windows: hidden from the address bar's tab switcher (audit item 12). */
    fun windowTabIds(context: Context): Set<String> =
        groups(context).value?.values?.flatMapTo(HashSet()) { g -> g.windows.mapNotNull { it.tabId } }.orEmpty()

    /** Every remembered group by id, once loaded. */
    fun groups(context: Context): StateFlow<Map<String, FoundrySearchGroup>?> {
        load(context)
        return state
    }

    /**
     * Starts a search group for [query]: remembers it, opens AI Mode in a background tab once the AI Mode reader is
     * ready, and fills in the sources when the answer has been read.
     *
     * @return The new group's id.
     */
    @MainThread
    fun start(context: Context, query: String): String {
        val app = context.applicationContext
        val id = UUID.randomUUID().toString()
        val group =
            FoundrySearchGroup(
                id = id,
                query = query,
                windows =
                    listOf(
                        FoundryWindow("aimode", FoundryWindow.Role.AI_MODE, aiModeUrl(query), "AI Mode"),
                        FoundryWindow("google", FoundryWindow.Role.GOOGLE, googleUrl(query), "Google"),
                        FoundryWindow("claude", FoundryWindow.Role.CLAUDE, claudeUrl(query), "Claude"),
                        FoundryWindow("chatgpt", FoundryWindow.Role.CHATGPT, chatGptUrl(query), "ChatGPT"),
                    ),
                sourcesRead = false,
                created = System.currentTimeMillis(),
            )
        put(app, group)

        val engine = app.components.core.engine
        FoundryAiMode.withExtension(engine) {
            // Only the AI answer loads at once. U1's fallback is fetched ahead by the answer's page (aimode.js), so
            // U-1, Google's results, waits until it is swiped to: U1 loads before U-1 (owner, 2026-12-09).
            val tabId = openTab(app, id, group.windows.first())
            scope.launch {
                val session = awaitSession(app, tabId) ?: return@launch
                watchAnswer(app, id, session)
            }
            openCardPage(app, id, query)
        }
        lookUpOwn(app, id, query)
        reading.value += id
        main.postDelayed({ addSources(app, id, emptyList()) }, GIVE_UP_MS)
        main.postDelayed({ stopReading(id) }, STOP_READING_MS)
        return id
    }

    /**
     * Takes the sources from group [groupId]'s AI Mode page in [session] whenever it reports them. Called when a search
     * starts, and again whenever its L0 window shows the page: after an app restart, or a reload, nothing else would be
     * listening, and the sources were lost.
     */
    @MainThread
    fun watchAnswer(context: Context, groupId: String, session: EngineSession) {
        val app = context.applicationContext
        FoundryAiMode.checkDebugPages(app)
        FoundryAiMode.watch(
            app.components.core.engine,
            session,
            onTop = { kind, sources -> takeTop(app, groupId, kind, sources) },
            onPanel = { url, title, copy -> addPanel(app, groupId, url, title, copy) },
            // A picture or video the quick read couldn't find stays a stand-in that loads only when swiped to (owner,
            // 2026-12-10: U0x1 is found by reading page sources, never by loading U0x0's pages).
            onTopMissing = { kind -> if (kind == FoundrySource.Kind.PAGE) openGoogleBehind(app, groupId) },
        ) { sources, done ->
            addSources(app, groupId, sources)
            if (done) stopReading(groupId)
        }
    }

    /**
     * Takes the top results that group [groupId]'s own Google, Google Images or YouTube window (in [session]) reports,
     * for kinds the AI answer cites nothing of (see [fill]).
     */
    @MainThread
    fun watchTop(context: Context, groupId: String, session: EngineSession) {
        val app = context.applicationContext
        FoundryAiMode.watchTop(app.components.core.engine, session) { kind, sources -> takeTop(app, groupId, kind, sources) }
    }

    /**
     * U1's fallback couldn't be fetched ahead: U-1, Google's results, loads in the background after all, so its page
     * can report its first result (it is otherwise only loaded when swiped to).
     */
    @MainThread
    private fun openGoogleBehind(context: Context, groupId: String) {
        val google = load(context)[groupId]?.windows?.firstOrNull { it.role == FoundryWindow.Role.GOOGLE } ?: return
        if (google.tabId != null) return
        val tabId = openTab(context, groupId, google)
        scope.launch {
            val session = awaitSession(context, tabId) ?: return@launch
            watchTop(context, groupId, session)
        }
    }

    /** Each new search's Google card page, by group, until it says whether there is a card. */
    private val cardPages = HashMap<String, String>()

    /**
     * Opens Google's "All" page for [query], made to show only Google's own card, beside the AI answer as the search
     * starts. It says within seconds whether there is a card (K then shows this very tab) and gives the first result;
     * read from the AI answer's page, both waited ~15 s for Google's AI to start answering (2026-12-19).
     */
    @MainThread
    private fun openCardPage(context: Context, groupId: String, query: String) {
        val components = context.components
        val tabId =
            components.useCases.tabsUseCases.addTab(
                url = "https://www.google.com/search?foundry=panel&foundry-probe=1&q=${enc(query)}",
                selectTab = false,
                startLoading = true,
                flags = CARD_LOAD_FLAGS,
                title = "Google",
            )
        cardPages[groupId] = tabId
        scope.launch {
            // In the search's tab group, so it never shows as a stray tab (the group is made with the AI tab).
            delay(CARD_PAGE_GROUP_DELAY_MS)
            withContext(io) { components.core.tabGroupRepository.addTabsToTabGroup(groupId, listOf(tabId)) }
        }
        // With no card, the page goes once it has also given the first result (or after a minute).
        var noCard = false
        var topDone = false
        fun closeIfDone(force: Boolean = false) {
            if ((force || (noCard && topDone)) && cardPages[groupId] == tabId) {
                cardPages.remove(groupId)
                components.useCases.tabsUseCases.removeTab(tabId)
            }
        }
        scope.launch {
            val session = awaitSession(context, tabId) ?: return@launch
            FoundryAiMode.watch(
                components.core.engine,
                session,
                onTop = { kind, sources ->
                    takeTop(context, groupId, kind, sources)
                    if (kind == FoundrySource.Kind.PAGE) {
                        topDone = true
                        closeIfDone()
                    }
                },
                onPanel = { url, title, copy -> addPanel(context, groupId, url, title, copy) },
                onNoPanel = {
                    cardKnown += groupId
                    noCard = true
                    closeIfDone()
                },
            ) { _, _ -> }
        }
        main.postDelayed({ if (noCard) closeIfDone(force = true) }, CARD_PAGE_MAX_MS)
    }

    /** Google's own answer for the search, isolated from its "All" page ([url]), as K; once per search. */
    @MainThread
    private fun addPanel(context: Context, groupId: String, url: String, title: String, copy: String) {
        cardKnown += groupId
        val own = load(context)[groupId]?.windows?.firstOrNull { it.key == OWN_PANEL }
        // Foundry's own card's copy must never stand in for Google's.
        if (own != null) answerCopies.remove(groupId)
        if (copy.isNotBlank()) answerCopies[groupId] = copy
        // The card page opened with the search becomes K's own tab: nothing loads twice.
        val cardTab = cardPages.remove(groupId)
        // Google stays the main source: its card takes the place of Foundry's own.
        val ownTab = own?.tabId
        update(context, groupId) { group ->
            if (group.windows.any { it.panel && it.key != OWN_PANEL }) return@update group
            val panel =
                FoundryWindow("panel", FoundryWindow.Role.SOURCE, url, title.ifBlank { "Google" }, panel = true, tabId = cardTab)
            group.copy(windows = group.windows.filter { it.key != OWN_PANEL } + panel, sourcesRead = true)
        }
        // Not a page the user is reading full screen now: that one stays open, as a tab of its own.
        ownTab?.takeIf { it != context.components.core.store.state.selectedTabId }
            ?.let { context.components.useCases.tabsUseCases.removeTab(it) }
    }

    /** Searches whose Google card page has said whether there is a card. Not saved. */
    private val cardKnown = HashSet<String>()

    /** Foundry's own card and first results for each search (see [FoundryOpenSearch]). Not saved. */
    private val ownCards = HashMap<String, FoundryOpenSearch.Card>()
    private val ownResults = HashMap<String, List<FoundrySource>>()

    /**
     * Looks the search up in Foundry's own sources as it starts (owner, 2026-12-29: "if they gatekeep, we build our
     * own"). Google stays the main source; Foundry's own card shows as K if Google hasn't said within [OWN_CARD_MS]
     * whether it has one (and goes when Google's comes), and its first result fills U2 if Google gave none within
     * [OWN_TOP_MS]: blocked, or slow.
     */
    @MainThread
    private fun lookUpOwn(context: Context, groupId: String, query: String) {
        // Only once Google is late: the search goes to other sites only when it has to (code review, 2026-12-29).
        main.postDelayed({
            if (groupId in cardKnown || load(context)[groupId]?.windows?.any { it.panel } != false) return@postDelayed
            scope.launch {
                withContext(Dispatchers.IO) { FoundryOpenSearch.card(query) }?.let { ownCards[groupId] = it }
                useOwn(context, groupId)
            }
        }, OWN_CARD_MS)
        main.postDelayed({
            if (tops[groupId]?.containsKey(FoundrySource.Kind.PAGE) == true || load(context)[groupId] == null) return@postDelayed
            scope.launch {
                ownResults[groupId] = withContext(Dispatchers.IO) { FoundryOpenSearch.results(query) }
                useOwn(context, groupId)
            }
        }, OWN_TOP_MS)
    }

    @MainThread
    private fun useOwn(context: Context, groupId: String) {
        val group = load(context)[groupId] ?: return
        val card = ownCards[groupId]
        if (card != null && groupId !in cardKnown && group.windows.none { it.panel }) {
            ownCards.remove(groupId)
            answerCopies[groupId] = card.html
            update(context, groupId) { g ->
                if (g.windows.any { it.panel }) return@update g
                val own = FoundryWindow(OWN_PANEL, FoundryWindow.Role.SOURCE, card.url, card.title, panel = true)
                g.copy(windows = g.windows + own, sourcesRead = true)
            }
        }
        val first = ownResults.remove(groupId)?.firstOrNull()
        if (first != null && tops[groupId]?.containsKey(FoundrySource.Kind.PAGE) != true) {
            takeTop(context, groupId, FoundrySource.Kind.PAGE, listOf(first))
            ownTops += groupId
        }
    }

    /** Searches whose first result (U2) is Foundry's own, until Google's takes its place. Not saved. */
    private val ownTops = HashSet<String>()

    /** K's key when it shows Foundry's own card (Google's is "panel"). */
    private const val OWN_PANEL = "panel-own"

    /** How long Google gets to say whether it has a card before Foundry's own shows (it is replaced if Google's comes). */
    private const val OWN_CARD_MS = 4_000L

    /** How long Google gets to give the first result before Foundry's own fills U2. */
    private const val OWN_TOP_MS = 10_000L

    /**
     * Before a window opens as a Page, or when it is reloaded: if its tab still shows a copy (of Google's own answer,
     * or a video's picture), the live page takes its place (widgets and videos work there; a tap in the Group view
     * never reaches the page), replacing the copy in the tab's history.
     *
     * @return Whether the live page was loaded (false: the tab shows its own page already).
     */
    @MainThread
    fun goLive(context: Context, groupId: String, tabId: String): Boolean {
        val window = load(context)[groupId]?.windows?.firstOrNull { it.tabId == tabId } ?: return false
        val store = context.components.core.store
        if (store.state.findTab(tabId)?.content?.url?.startsWith(COPY_ADDRESS) != true) return false
        store.dispatch(EngineAction.LoadUrlAction(tabId, window.url, LIVE_LOAD_FLAGS))
        return true
    }

    /**
     * A still page for a video's window, until the video is opened (goLive): a YouTube or Dailymotion video's picture
     * (2026-12-09: each video window loaded YouTube's whole page, several MB, to show a still picture over it). Other
     * video sites (Facebook, Instagram, TikTok, Vimeo) give no picture without their page, which plays the video in
     * the window, muted but downloading (2026-12-10: a Facebook video in U0l1, "Tap to unmute"): a play sign and the
     * site's name, under the title the Group view writes over video windows. Null for other windows, and for U0l0
     * (Google's video results stand in: a video window too, 2026-12-10, it showed "google.com" with a play sign).
     */
    private fun videoPicture(window: FoundryWindow): String? {
        if (window.kind != FoundrySource.Kind.VIDEO || window.isStandIn) return null
        val uri = Uri.parse(window.url)
        val host = uri.host.orEmpty().removePrefix("www.").removePrefix("m.")
        val path = uri.path.orEmpty()
        val youtube =
            when (host) {
                "youtube.com" -> uri.getQueryParameter("v") ?: path.substringAfter("/shorts/", "")
                "youtu.be" -> path.trim('/')
                else -> null
            }?.takeIf { YOUTUBE_ID.matches(it) }
        val dailymotion =
            when (host) {
                "dailymotion.com" -> path.substringAfter("/video/", "")
                "dai.ly" -> path.trim('/')
                else -> null
            }?.substringBefore('/')?.takeIf { DAILYMOTION_ID.matches(it) }
        val picture =
            when {
                youtube != null -> "https://i.ytimg.com/vi/$youtube/hqdefault.jpg"
                dailymotion != null -> "https://www.dailymotion.com/thumbnail/video/$dailymotion"
                // Only the video sites named here: any other address loads as it is.
                host !in VIDEO_SITES -> return null
                else -> null
            }
        val style =
            if (picture != null) {
                "body{background:#000 url(\"$picture\") center/contain no-repeat}"
            } else {
                // In the window's upper part: the Group view writes the video's title over the lower third.
                "body{height:66%;display:flex;align-items:center;justify-content:center;color:#ddd;" +
                    "font:600 18px sans-serif;text-align:center}b{display:block;font-size:44px;line-height:1.2}"
            }
        val sign = if (picture == null) "<div><b>&#9654;</b>${escape(VIDEO_SITES.getValue(host))}</div>" else ""
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>${escape(window.title)}</title>" +
            "<style>html,body{margin:0;height:100%;background:#000}$style</style></head><body>$sign</body></html>"
    }

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** [html] as a page address of its own (base64: the page's "#"s would otherwise end it). */
    private fun pageAddress(html: String): String =
        COPY_ADDRESS + Base64.encodeToString(html.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    /** The first of the search's own results for [kind], wherever it was read first; the first report is kept. */
    @MainThread
    private fun takeTop(context: Context, groupId: String, kind: FoundrySource.Kind, sources: List<FoundrySource>) {
        val byKind = tops.getOrPut(groupId) { HashMap() }
        val own = byKind[kind]?.takeIf { kind == FoundrySource.Kind.PAGE && groupId in ownTops }
        if (kind in byKind && own == null) return
        if (own != null) {
            // Google's first result came after all: it takes the place of Foundry's own (Google stays the main source).
            ownTops -= groupId
            if (sourceIdentity(own.url) == sourceIdentity(sources.first().url)) return
            val selected = context.components.core.store.state.selectedTabId
            var gone: String? = null
            update(context, groupId) { g ->
                val old = g.windows.firstOrNull { it.filler && it.kind == kind && sourceIdentity(it.url) == sourceIdentity(own.url) }
                if (old == null || (old.tabId != null && old.tabId == selected)) return@update g
                gone = old.tabId
                g.copy(windows = g.windows - old)
            }
            gone?.let { context.components.useCases.tabsUseCases.removeTab(it) }
        }
        byKind[kind] = sources.first()
        fill(context, groupId)
    }

    /**
     * Gives each row an option straight away, before the AI answer's sources are in (owner, 2026-12-09): the top result
     * of the search's own window for its kind, as a filler (a page for U2, a picture for U0u1, a video for U0l1). The
     * answer's sources push fillers along as they arrive; one the search's results also rank goes first
     * ([FoundryWindow.topRank]).
     */
    @MainThread
    private fun fill(context: Context, groupId: String) {
        val found = tops[groupId] ?: return
        update(context, groupId) { group ->
            val present =
                group.windows.filter { it.role == FoundryWindow.Role.SOURCE && !it.isStandIn && !it.panel }
                    .mapTo(HashSet()) { sourceIdentity(it.url) }
            val added =
                found.mapNotNull { (kind, top) ->
                    // One filler per kind, unless the answer already cites that very result (then it goes first).
                    if (sourceIdentity(top.url) in present || group.windows.any { it.filler && it.kind == kind }) {
                        return@mapNotNull null
                    }
                    FoundryWindow("src:${top.url}", FoundryWindow.Role.SOURCE, top.url, top.title, kind, filler = true)
                }
            val windows = ranked(group.windows + added, found)
            if (windows == group.windows) group else group.copy(windows = windows, sourcesRead = true)
        }
    }

    /** [windows] with [FoundryWindow.topRank] 0 on the one that is its kind's first result in [found], if known. */
    private fun ranked(
        windows: List<FoundryWindow>,
        found: Map<FoundrySource.Kind, FoundrySource>?,
    ): List<FoundryWindow> {
        if (found == null) return windows
        return windows.map { w ->
            if (w.role != FoundryWindow.Role.SOURCE || w.isStandIn) return@map w
            val top = found[w.kind]
            val rank = if (top != null && sourceIdentity(top.url) == sourceIdentity(w.url)) 0 else -1
            if (rank == w.topRank) w else w.copy(topRank = rank)
        }
    }

    /**
     * Makes sure [window] has a tab with a live page, creating the tab (and adding it to the group) the first time.
     *
     * @return The tab's id.
     */
    @MainThread
    fun ensureTab(context: Context, groupId: String, window: FoundryWindow): String {
        val store = context.components.core.store
        val tab = window.tabId?.let { store.state.findTab(it) }
        // Before the browser has restored its tabs, a remembered tab isn't gone, just not back yet: opening a new tab
        // for it here left the old one in the group, so the same page showed in two windows.
        if (tab == null && window.tabId != null && !store.state.restoreComplete) return window.tabId
        if (tab != null) {
            if (tab.engineState.engineSession == null) {
                store.dispatch(EngineAction.CreateEngineSessionAction(tab.id))
            }
            return tab.id
        }
        return openTab(context, groupId, window)
    }

    /**
     * What the browser's tab group [groupId] holds, kept up to date as tabs are added, closed, moved or change page.
     * Empty [FoundryGroupTabs.tabs] means the group is gone or has no open tabs.
     */
    @MainThread
    fun tabsOf(context: Context, groupId: String): Flow<FoundryGroupTabs> {
        val components = context.components
        return combine(components.core.tabGroupRepository.tabGroupDataFlow, components.core.store.flow()) { data, state ->
            val ids = data.tabGroups.firstOrNull { it.id == groupId }?.tabIds?.toSet().orEmpty()
            FoundryGroupTabs(
                tabs =
                    state.tabs
                        .filter { it.id in ids }
                        .map { tab ->
                            FoundryWindow(
                                key = "tab:${tab.id}",
                                role = FoundryWindow.Role.TAB,
                                url = tab.content.url,
                                title = tab.content.title,
                                kind = FoundrySource.kindOf(tab.content.url),
                                tabId = tab.id,
                            )
                        },
                open = state.tabs.mapTo(HashSet()) { it.id },
                elsewhere = data.tabGroupAssignments.filterValues { it != groupId }.keys,
                restored = state.restoreComplete,
            )
        }.distinctUntilChanged()
    }

    /**
     * Reopens [groupId] if Overview's "close group" had put it away, as the browser's own group view does, and starts
     * [cleanUpEmptyGroups].
     */
    @MainThread
    fun reopen(context: Context, groupId: String) {
        val app = context.applicationContext
        cleanUpEmptyGroups(app)
        scope.launch(io) {
            val repository = app.components.core.tabGroupRepository
            if (repository.tabGroupDataFlow.first().tabGroups.any { it.id == groupId && it.closed }) {
                repository.openTabGroup(groupId)
            }
        }
    }

    /**
     * Deletes groups whose tabs are all gone (closed, or lost in a restart), open or closed, so Overview doesn't keep
     * listing them with "0 tabs". Only after the browser has restored its tabs. It waits [UNDO_GRACE_MS] first,
     * because closing a tab can be undone and the tab should come back to its group. Runs for the life of the app once
     * started.
     */
    @MainThread
    fun cleanUpEmptyGroups(context: Context) {
        if (cleaning) return
        cleaning = true
        val app = context.applicationContext
        val components = app.components
        scope.launch {
            components.core.store.flow().first { it.restoreComplete }
            // Only the set of open tabs matters here, not every page-load tick of every tab (audit item 3).
            val openTabs = components.core.store.flow().map { it.tabs.mapTo(HashSet()) { t -> t.id } }.distinctUntilChanged()
            combine(components.core.tabGroupRepository.tabGroupDataFlow, openTabs, state) {
                    data,
                    open,
                    searches,
                ->
                data.tabGroups
                    .filter { g ->
                        val isSearch = searches?.containsKey(g.id) == true
                        // A normal group is only cleaned up once it had tabs and they are all gone (a group just
                        // made in Overview may be empty on purpose). A closed group's tabs stay open (closing only
                        // hides it), so a closed group with none left is empty too.
                        g.tabIds.none { it in open } && (isSearch || g.tabIds.isNotEmpty())
                    }
                    .map { it.id }
                    .toSet()
            }
                .distinctUntilChanged()
                .collectLatest { empty ->
                    if (empty.isEmpty()) return@collectLatest
                    delay(UNDO_GRACE_MS)
                    withContext(io) { components.core.tabGroupRepository.deleteTabGroupsById(empty.toList()) }
                    forget(app, empty)
                }
        }
    }

    private var cleaning = false

    /** Waits for the page session of [tabId], or null if it doesn't come. */
    suspend fun awaitSession(context: Context, tabId: String): EngineSession? =
        withTimeoutOrNull(SESSION_TIMEOUT_MS) {
            context.components.core.store
                .flow()
                .mapNotNull { it.findTab(tabId)?.engineState?.engineSession }
                .first()
        }

    private fun openTab(context: Context, groupId: String, window: FoundryWindow): String {
        val components = context.components
        // U1's copy of Google's own answer, and a YouTube video's picture, show at once without loading the page: a
        // tap in the Group view only opens a window, so the live page loads when it is opened ([goLive]).
        val copy =
            when {
                window.panel -> answerCopies.remove(groupId)
                // The first result loads its real page in the window, as the crawler first did (owner, 2026-12-19:
                // "revert to original plan"; Google's snippet card stood in for it from e92d290 on).
                else -> videoPicture(window)
            }
        val tabId =
            components.useCases.tabsUseCases.addTab(
                url = copy?.let(::pageAddress) ?: window.url,
                selectTab = false,
                startLoading = true,
                flags = if (copy != null) COPY_LOAD_FLAGS else CARD_LOAD_FLAGS,
                title = window.title,
            )
        val group = update(context, groupId) { g ->
            // A window the group doesn't hold yet (U1's fallback Google Images/Videos) is kept from its first tab on.
            if (g.windows.none { it.key == window.key }) {
                g.copy(windows = g.windows + window.copy(tabId = tabId))
            } else {
                g.copy(windows = g.windows.map { if (it.key == window.key) it.copy(tabId = tabId) else it })
            }
        } ?: return tabId
        val repository = components.core.tabGroupRepository
        val isFirstTab = group.windows.count { it.tabId != null } == 1
        scope.launch(io) {
            if (isFirstTab) {
                repository.createTabGroupWithTabs(
                    TabGroup(
                        id = groupId,
                        title = group.query,
                        theme = GROUP_THEME,
                        lastModified = System.currentTimeMillis(),
                        tabIds = listOf(tabId),
                    ),
                )
            } else {
                repository.addTabsToTabGroup(groupId, listOf(tabId))
            }
        }
        return tabId
    }

    /** Adds newly cited sources after the ones already placed, so windows never move under the user. */
    @MainThread
    private fun addSources(context: Context, groupId: String, sources: List<FoundrySource>) {
        update(context, groupId) { group ->
            val known = group.windows.mapTo(HashSet()) { it.key }
            val identities =
                group.windows.mapTo(HashSet()) {
                    if (it.role == FoundryWindow.Role.SOURCE) sourceIdentity(it.url) else it.key
                }
            val new =
                sources
                    .map {
                        FoundryWindow(
                            "src:${it.url}",
                            FoundryWindow.Role.SOURCE,
                            it.url,
                            it.title,
                            it.kind,
                            labelled = it.labelled,
                            passage = it.passage,
                        )
                    }
                    .filter { it.key !in known && sourceIdentity(it.url) !in identities }
                    .distinctBy { sourceIdentity(it.url) }
            // Pages and media have separate limits, so a long list of pages (and the pictures Google pairs with them)
            // can't crowd out the videos listed after them (owner, 2026-12-06: a duck video went missing at #18).
            fun room(isPage: Boolean, limit: Int) =
                (limit - group.windows.count { it.role == FoundryWindow.Role.SOURCE && it.isPage() == isPage })
                    .coerceAtLeast(0)
            val added =
                new.filter { it.isPage() }.take(room(isPage = true, MAX_SOURCES)) +
                    new.filterNot { it.isPage() }.take(room(isPage = false, MAX_MEDIA))
            // A source already placed (say, from a citation) may turn out later to be a labelled card: keep that, and
            // its title, so it moves up in U1's video row.
            val updated =
                group.windows.map { w ->
                    // The same source under another address (a filler the answer cites too) is the same window.
                    val id = if (w.role == FoundryWindow.Role.SOURCE && !w.isStandIn) sourceIdentity(w.url) else null
                    val seen =
                        sources.firstOrNull { "src:${it.url}" == w.key || (id != null && sourceIdentity(it.url) == id) }
                    // The latest report names a source best (see aimode.js): take its title and its label.
                    when {
                        seen == null -> w
                        else ->
                            w.copy(
                                labelled = w.labelled || seen.labelled,
                                filler = false,
                                title = seen.title.ifBlank { w.title },
                                passage = w.passage.ifBlank { seen.passage },
                                // A source placed as a page turns into a video once its video card is read, or a
                                // picture once the site says it serves one (owner, 2026-12-08).
                                kind = if (seen.kind != FoundrySource.Kind.PAGE) seen.kind else w.kind,
                            )
                    }
                }
            val windows = ranked(updated + added, tops[groupId])
            if (added.isEmpty() && group.sourcesRead && windows == group.windows) return@update group
            group.copy(windows = windows, sourcesRead = true)
        }
    }

    /** Where [groupId]'s rows were last left (upper, lower window), or null if it was never moved. */
    @MainThread
    fun position(context: Context, groupId: String): Pair<Int, Int>? = loadPositions(context)[groupId]

    /** Remembers where [groupId]'s rows were left, for good (a small file next to the groups'). */
    @MainThread
    fun savePosition(context: Context, groupId: String, upper: Int, lower: Int) {
        val all = loadPositions(context)
        if (all[groupId] == upper to lower) return
        all.remove(groupId)
        all[groupId] = upper to lower
        while (all.size > MAX_POSITIONS) all.remove(all.keys.first())
        savePositions(context, all)
    }

    private var positions: LinkedHashMap<String, Pair<Int, Int>>? = null

    private fun loadPositions(context: Context): LinkedHashMap<String, Pair<Int, Int>> {
        positions?.let { return it }
        val policy = StrictMode.allowThreadDiskReads()
        val loaded = LinkedHashMap<String, Pair<Int, Int>>()
        try {
            val file = File(context.filesDir, POSITIONS_FILE)
            if (file.exists()) {
                val json = JSONObject(file.readText())
                json.keys().forEach { id ->
                    val pair = json.getJSONArray(id)
                    loaded[id] = pair.getInt(0) to pair.getInt(1)
                }
            }
        } catch (e: Exception) {
            loaded.clear()
        } finally {
            StrictMode.setThreadPolicy(policy)
        }
        positions = loaded
        return loaded
    }

    private fun savePositions(context: Context, all: Map<String, Pair<Int, Int>>) {
        val text =
            JSONObject().apply { all.forEach { (id, p) -> put(id, JSONArray(listOf(p.first, p.second))) } }.toString()
        val dir = context.applicationContext
        scope.launch(io) { File(dir.filesDir, POSITIONS_FILE).writeText(text) }
    }

    private fun forget(context: Context, ids: Set<String>) {
        // Per-search leftovers of a group that is gone (audit item 11).
        ids.forEach { id ->
            tops.remove(id)
            answerCopies.remove(id)
            cardKnown.remove(id)
            ownCards.remove(id)
            ownResults.remove(id)
            ownTops.remove(id)
        }
        val remembered = loadPositions(context)
        if (ids.any { remembered.remove(it) != null }) savePositions(context, remembered)
        val all = load(context)
        if (ids.none { it in all }) return
        val left = all - ids
        state.value = left
        save(context, left)
    }

    private fun put(context: Context, group: FoundrySearchGroup) {
        val all = load(context) + (group.id to group)
        val trimmed = all.values.sortedByDescending { it.created }.take(MAX_GROUPS).associateBy { it.id }
        state.value = trimmed
        save(context, trimmed)
    }

    private fun update(
        context: Context,
        groupId: String,
        transform: (FoundrySearchGroup) -> FoundrySearchGroup,
    ): FoundrySearchGroup? {
        val all = load(context)
        val old = all[groupId] ?: return null
        val new = transform(old)
        if (new != old) {
            val updated = all + (groupId to new)
            state.value = updated
            save(context, updated)
        }
        return new
    }

    /** Reads the file once. It is small, and this runs after startup, so a short main-thread read is acceptable. */
    private fun load(context: Context): Map<String, FoundrySearchGroup> {
        state.value?.let { return it }
        val policy = StrictMode.allowThreadDiskReads()
        val loaded =
            try {
                val file = File(context.filesDir, FILE_NAME)
                if (file.exists()) decode(file.readText()) else emptyMap()
            } catch (e: Exception) {
                emptyMap()
            } finally {
                StrictMode.setThreadPolicy(policy)
            }
        state.value = loaded
        return loaded
    }

    private fun save(context: Context, groups: Map<String, FoundrySearchGroup>) {
        val text = encode(groups.values)
        val dir = context.applicationContext
        scope.launch(io) { File(dir.filesDir, FILE_NAME).writeText(text) }
    }

    private fun encode(groups: Collection<FoundrySearchGroup>): String =
        JSONArray(
            groups.map { g ->
                JSONObject()
                    .put("id", g.id)
                    .put("query", g.query)
                    .put("sourcesRead", g.sourcesRead)
                    .put("created", g.created)
                    .put(
                        "windows",
                        JSONArray(
                            g.windows.map { w ->
                                JSONObject()
                                    .put("key", w.key)
                                    .put("role", w.role.name)
                                    .put("url", w.url)
                                    .put("title", w.title)
                                    .put("kind", w.kind.name)
                                    .put("tabId", w.tabId ?: JSONObject.NULL)
                                    .put("labelled", w.labelled)
                                    .put("filler", w.filler)
                                    .put("topRank", w.topRank)
                                    .put("passage", w.passage)
                                    .put("panel", w.panel)
                            },
                        ),
                    )
            },
        ).toString()

    private fun decode(text: String): Map<String, FoundrySearchGroup> {
        val array = JSONArray(text)
        return (0 until array.length()).map { i ->
            val g = array.getJSONObject(i)
            val windows = g.getJSONArray("windows")
            FoundrySearchGroup(
                id = g.getString("id"),
                query = g.getString("query"),
                sourcesRead = g.getBoolean("sourcesRead"),
                created = g.getLong("created"),
                windows =
                    (0 until windows.length()).map { j ->
                        val w = windows.getJSONObject(j)
                        FoundryWindow(
                            key = w.getString("key"),
                            role = FoundryWindow.Role.valueOf(w.getString("role")),
                            url = w.getString("url"),
                            title = w.getString("title"),
                            kind = FoundrySource.Kind.valueOf(w.getString("kind")),
                            tabId = if (w.isNull("tabId")) null else w.getString("tabId"),
                            labelled = w.optBoolean("labelled"),
                            filler = w.optBoolean("filler"),
                            topRank = w.optInt("topRank", -1),
                            passage = w.optString("passage"),
                            panel = w.optBoolean("panel"),
                        )
                    },
            )
        }.associateBy { it.id }
    }

    private fun enc(query: String) = Uri.encode(query)

    private fun aiModeUrl(query: String) = "https://www.google.com/search?udm=50&q=${enc(query)}"

    /** Google's plain "Web" results (udm=14): links only, no AI overview or panels, so it reads well in a window. */
    private fun googleUrl(query: String) = "https://www.google.com/search?udm=14&q=${enc(query)}"

    private fun claudeUrl(query: String) = "https://claude.ai/new?q=${enc(query)}"

    private fun chatGptUrl(query: String) = "https://chatgpt.com/?q=${enc(query)}"
}

/**
 * Group windows are not the selected tab, so the "open in the YouTube app?" check (app links) has nowhere to ask and
 * would leave the window blank: load their pages the way "Stay in Foundry" does, without that check.
 */
internal val CARD_LOAD_FLAGS: EngineSession.LoadUrlFlags =
    EngineSession.LoadUrlFlags.select(EngineSession.LoadUrlFlags.LOAD_FLAGS_BYPASS_LOAD_URI_DELEGATE)

/** How U1's copy of Google's own answer loads: as a window's page, and as a page address of its own (data:). */
private val COPY_LOAD_FLAGS: EngineSession.LoadUrlFlags =
    EngineSession.LoadUrlFlags.select(
        EngineSession.LoadUrlFlags.LOAD_FLAGS_BYPASS_LOAD_URI_DELEGATE,
        EngineSession.LoadUrlFlags.LOAD_FLAGS_FORCE_ALLOW_DATA_URI,
    )

/** How the live page replaces that copy: in its place in the tab's history, so Back doesn't return to the copy. */
private val LIVE_LOAD_FLAGS: EngineSession.LoadUrlFlags =
    EngineSession.LoadUrlFlags.select(
        EngineSession.LoadUrlFlags.LOAD_FLAGS_BYPASS_LOAD_URI_DELEGATE,
        EngineSession.LoadUrlFlags.LOAD_FLAGS_REPLACE_HISTORY,
    )

/** The start of the copy's address. */
private const val COPY_ADDRESS = "data:text/html;charset=utf-8;base64,"

/** A YouTube video's id. */
private val YOUTUBE_ID = Regex("""[\w-]{11}""")
private val DAILYMOTION_ID = Regex("""[A-Za-z0-9]{5,12}""")

/** Video sites' names, for a video window's still page. */
private val VIDEO_SITES =
    mapOf(
        "facebook.com" to "Facebook",
        "fb.watch" to "Facebook",
        "instagram.com" to "Instagram",
        "tiktok.com" to "TikTok",
        "vimeo.com" to "Vimeo",
        "x.com" to "X",
        "twitter.com" to "X",
    )
