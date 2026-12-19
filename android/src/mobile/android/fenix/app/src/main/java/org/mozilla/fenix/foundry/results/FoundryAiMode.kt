/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import mozilla.components.concept.engine.Engine
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.WebExtension
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.WeakHashMap

/**
 * A page that Google's AI answer cites, in the order the answer cites it.
 *
 * @param kind Videos and images go in the lower (landscape) row; pages fill the upper row.
 */
/**
 * @param labelled Found by the answer's spoken labels ("title, video, watch on YouTube"): such videos come first in U1's
 *   video row, right after the YouTube search (owner, 2026-12-06).
 */
data class FoundrySource(
    val url: String,
    val title: String,
    val kind: Kind,
    val labelled: Boolean = false,
    /** The sentence the answer cites from this source (its link's #:~:text=), or "": its window opens there. */
    val passage: String = "",
) {
    /** What a source is, read from its address. */
    enum class Kind { PAGE, VIDEO, IMAGE }

    companion object {
        private val VIDEO_HOSTS = setOf("youtube.com", "youtu.be", "vimeo.com", "dai.ly")
        private val IMAGE_FILE = Regex("""\.(jpe?g|png|webp|gif|avif)$""", RegexOption.IGNORE_CASE)

        /** The same rule as `aimode.js`'s `kindOf`, for tabs that were not read from an AI answer. */
        fun kindOf(url: String): Kind {
            val uri = Uri.parse(url)
            val host = uri.host.orEmpty().removePrefix("www.").removePrefix("m.")
            val path = uri.path.orEmpty()
            return when {
                host == "youtube.com" && (path == "/watch" || path.startsWith("/shorts/")) -> Kind.VIDEO
                host in VIDEO_HOSTS && host != "youtube.com" -> Kind.VIDEO
                host == "dailymotion.com" && path.startsWith("/video/") -> Kind.VIDEO
                host == "tiktok.com" && path.contains("/video/") -> Kind.VIDEO
                host == "instagram.com" && path.startsWith("/reel") -> Kind.VIDEO
                IMAGE_FILE.containsMatchIn(path) -> Kind.IMAGE
                else -> Kind.PAGE
            }
        }
    }
}

/**
 * Reads Google AI Mode's answer in the background: Foundry's built-in web extension runs a content script on AI Mode
 * pages (`assets/extensions/foundry/aimode.js`) that sends the cited links to the app, and this hands them to whoever
 * watches that page's session.
 */
object FoundryAiMode {
    private const val EXTENSION_ID = "foundry-results@foundry.browser"
    private const val EXTENSION_URL = "resource://android/assets/extensions/foundry/"

    /** The "application" name the content script sends to; it must match `aimode.js`. */
    private const val APP_NAME = "foundry"
    private const val LOG_TAG = "FoundryAiMode"

    /**
     * The longest copy of Google's own answer shown as a page of its own (characters). It becomes the window tab's
     * address, which the browser keeps with its tabs; a longer one waits for the live page instead.
     */
    // A copy becomes the tab's address and stays in the saved session until opened (audit item 4): 150 KB at most.
    private const val MAX_COPY_LENGTH = 150_000

    private val main = Handler(Looper.getMainLooper())

    /**
     * For testing Google's pages on the Mac without searching Google again: with a file `foundry-debug-pages` in the
     * app's files, the AI page saves each Google page it reads ahead into this folder (`files/foundry-debug`, see
     * aimode.js savePage). Null when off; set once by [checkDebugPages].
     */
    @Volatile
    private var debugDir: File? = null
    private var debugChecked = false

    private var extension: WebExtension? = null
    private var installing = false
    private val waiting = mutableListOf<(WebExtension) -> Unit>()
    private val watched: MutableSet<EngineSession> = Collections.newSetFromMap(WeakHashMap())
    private val watchedTop: MutableSet<EngineSession> = Collections.newSetFromMap(WeakHashMap())
    private val progress = WeakHashMap<EngineSession, Progress>()

    /**
     * What one AI Mode page has reported so far. Each report could arrive twice, and sometimes from two copies of the
     * reader with different counts (seen on the emulator), so only a report that adds sources, or the first "done",
     * is taken.
     */
    private class Progress {
        private var most = 0
        private var finished = false
        private var last = ""

        @Synchronized
        fun takes(json: JSONObject): Boolean {
            val done = json.optBoolean("done")
            val list = json.optJSONArray("sources")
            val count = list?.length() ?: 0
            val content = list?.toString().orEmpty()
            // A shorter list is a stale copy; the same list again is a repeat. A list as long as the last but
            // different (a source turned out to be a video card, or got its title) is news (owner, 2026-12-06).
            if (count < most || (content == last && !(done && !finished))) return false
            most = count
            last = content
            finished = finished || done
            return true
        }
    }

    /**
     * Runs [block] once Foundry's extension is installed. Built-in extensions are registered again on every app start,
     * so the first search after a start waits for that (a few hundred ms) before loading AI Mode: a page loaded
     * earlier would not get the content script.
     */
    @MainThread
    fun withExtension(engine: Engine, block: (WebExtension) -> Unit) {
        extension?.let {
            block(it)
            return
        }
        waiting += block
        if (installing) return
        installing = true
        engine.installBuiltInWebExtension(
            EXTENSION_ID,
            EXTENSION_URL,
            onSuccess = { installed ->
                main.post {
                    extension = installed
                    installing = false
                    waiting.toList().forEach { it(installed) }
                    waiting.clear()
                }
            },
            onError = { throwable ->
                Log.e(LOG_TAG, "Couldn't install the AI Mode reader", throwable)
                // The jobs waiting on it would otherwise run on a later install, opening tabs for old searches.
                main.post {
                    installing = false
                    waiting.clear()
                }
            },
        )
    }

    /**
     * Calls [onSources] on the main thread each time the AI Mode page in [session] reports its cited sources: first as
     * soon as the answer cites some (the list grows as the answer streams), then once more with `done` when it has
     * finished or given up.
     */
    @MainThread
    fun watch(
        engine: Engine,
        session: EngineSession,
        onTop: ((FoundrySource.Kind, List<FoundrySource>) -> Unit)? = null,
        onPanel: ((url: String, title: String, copy: String) -> Unit)? = null,
        onTopMissing: ((FoundrySource.Kind) -> Unit)? = null,
        onCard: ((host: String, title: String, site: String, snippet: String, thumb: String) -> Unit)? = null,
        /** Google's card page (opened with the search) found no card. */
        onNoPanel: (() -> Unit)? = null,
        onSources: (List<FoundrySource>, done: Boolean) -> Unit,
    ) {
        // One listener per page: the search start and the L0 window both ask, and two listeners made every message
        // arrive twice (registering is not visible to hasContentMessageHandler straight away, so keep our own list).
        if (!watched.add(session)) return
        withExtension(engine) { installed ->
            installed.registerContentMessageHandler(
                session,
                APP_NAME,
                object : MessageHandler {
                    override fun onMessage(message: Any, source: EngineSession?): Any? {
                        val json = message as? JSONObject ?: return null
                        // For testing on the Mac (see debugDir): whether to save the pages read ahead, and one page.
                        if (json.optString("type") == "debug-pages-wanted") return debugDir != null
                        if (json.optString("type") == "debug-page") {
                            debugDir?.let { savePage(it, json.optString("name"), json.optString("html")) }
                            return null
                        }
                        if (json.optString("type") == "aimode-debug") {
                            Log.i(LOG_TAG, "AI Mode reader found nothing yet: ${json.optJSONObject("info")}")
                            return null
                        }
                        if (json.optString("type") == "panel-none") {
                            Log.i(LOG_TAG, "Google has no card of its own for this search")
                            main.post { onNoPanel?.invoke() }
                            return null
                        }
                        // Google's own answer box or knowledge panel for the search (see aimode.js answerArea).
                        if (json.optString("type") == "panel") {
                            val url = json.optString("url").takeIf { it.startsWith("https://www.google.") }
                            // A still copy of the answer to show at once (aimode.js answerSnapshot); "" if none.
                            val copy = json.optString("snapshot").takeIf { it.length <= MAX_COPY_LENGTH }.orEmpty()
                            Log.i(
                                LOG_TAG,
                                "Google answers itself (${json.optInt("words")} words, copy ${copy.length / 1024} KB): " +
                                    json.optString("title"),
                            )
                            if (url != null) main.post { onPanel?.invoke(url, json.optString("title"), copy) }
                            return null
                        }
                        // Google's own title, site, snippet and thumbnail of its first result (aimode.js topCard).
                        if (json.optString("type") == "top-card") {
                            val thumb = json.optString("thumb").takeIf { it.startsWith("data:image/") }.orEmpty()
                            main.post {
                                onCard?.invoke(
                                    json.optString("host"),
                                    json.optString("title"),
                                    json.optString("site"),
                                    json.optString("snippet"),
                                    thumb,
                                )
                            }
                            return null
                        }
                        // The search's own first results, fetched ahead by the answer's page (see aimode.js).
                        if (json.optString("type") == "top-results") {
                            val top = parseTop(json)
                            if (top != null) {
                                main.post { onTop?.invoke(top.first, top.second) }
                            } else if (json.optString("debug").startsWith("fetched ahead")) {
                                // Fetching ahead found nothing (Google's redirects can stall, or it has nothing of
                                // that kind): that kind's own window (U-1, U0u0 or U0l0) loads to show or find it.
                                val kind =
                                    when (json.optString("kind")) {
                                        "page" -> FoundrySource.Kind.PAGE
                                        "image" -> FoundrySource.Kind.IMAGE
                                        "video" -> FoundrySource.Kind.VIDEO
                                        else -> null
                                    }
                                kind?.let { main.post { onTopMissing?.invoke(it) } }
                            }
                            return null
                        }
                        if (!progress.getOrPut(session) { Progress() }.takes(json)) return null
                        val sources = parse(message) ?: return null
                        val done = json.optBoolean("done")
                        main.post { onSources(sources, done) }
                        return null
                    }
                },
            )
        }
    }

    /**
     * Calls [onTop] on the main thread with the top results that a search's own Google, Google Images or YouTube
     * window (in [session]) reports: `aimode.js` (reportTop) and `tidy.js` (reportTopVideos). Used where the AI answer
     * cites nothing of a kind (owner, 2026-12-09).
     */
    @MainThread
    fun watchTop(engine: Engine, session: EngineSession, onTop: (FoundrySource.Kind, List<FoundrySource>) -> Unit) {
        if (!watchedTop.add(session)) return
        withExtension(engine) { installed ->
            installed.registerContentMessageHandler(
                session,
                APP_NAME,
                object : MessageHandler {
                    override fun onMessage(message: Any, source: EngineSession?): Any? {
                        val json = message as? JSONObject ?: return null
                        parseTop(json)?.let { (kind, sources) -> main.post { onTop(kind, sources) } }
                        return null
                    }
                },
            )
        }
    }

    /** Turns saving Google's pages on if the app's files hold `foundry-debug-pages` (see [debugDir]). */
    @MainThread
    fun checkDebugPages(context: Context) {
        if (debugChecked) return
        debugChecked = true
        val files = context.filesDir
        Thread {
            if (File(files, "foundry-debug-pages").exists()) debugDir = File(files, "foundry-debug")
        }.start()
    }

    private fun savePage(dir: File, name: String, html: String) {
        val file = File(dir, name.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(80) + ".html")
        Thread {
            runCatching {
                dir.mkdirs()
                file.writeText(html)
                Log.i(LOG_TAG, "Saved ${html.length / 1024} KB as ${file.name}")
            }
        }.start()
    }

    /** A "top-results" message: its kind and its sources, logged; null if it isn't one or holds none. */
    private fun parseTop(json: JSONObject): Pair<FoundrySource.Kind, List<FoundrySource>>? {
        if (json.optString("type") != "top-results") return null
        val kind =
            when (json.optString("kind")) {
                "video" -> FoundrySource.Kind.VIDEO
                "image" -> FoundrySource.Kind.IMAGE
                else -> FoundrySource.Kind.PAGE
            }
        val list = json.optJSONArray("sources") ?: return null
        val sources =
            (0 until list.length()).mapNotNull { i ->
                val item = list.optJSONObject(i) ?: return@mapNotNull null
                val url = item.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
                FoundrySource(url = url, title = item.optString("title"), kind = kind)
            }
        Log.i(LOG_TAG, "Top ${kind.name.lowercase()} results: ${sources.joinToString { it.url }} ${json.optString("debug")}".trim())
        return if (sources.isEmpty()) null else kind to sources
    }

    private fun parse(message: Any): List<FoundrySource>? {
        val json = message as? JSONObject ?: return null
        if (json.optString("type") != "aimode-sources") return null
        val list = json.optJSONArray("sources") ?: return null
        val via = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optString("via") }.groupingBy { it }.eachCount()
        return (0 until list.length()).mapNotNull { i ->
            val item = list.optJSONObject(i) ?: return@mapNotNull null
            val url = item.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val kind =
                when (item.optString("kind")) {
                    "video" -> FoundrySource.Kind.VIDEO
                    "image" -> FoundrySource.Kind.IMAGE
                    else -> FoundrySource.Kind.PAGE
                }
            FoundrySource(
                url = url,
                title = item.optString("title"),
                kind = kind,
                labelled = item.optBoolean("labelled"),
                passage = item.optString("passage"),
            )
        }.also {
            val passages = it.count { s -> s.passage.isNotEmpty() }
            Log.i(LOG_TAG, "AI Mode cited ${it.size} $via, $passages with passages: ${it.joinToString { s -> "${s.kind} ${s.url}" }}")
        }
    }
}
