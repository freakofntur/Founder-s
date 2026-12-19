/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
import android.util.Log
import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import mozilla.components.browser.state.selector.findTab
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.Port
import mozilla.components.lib.state.ext.flow
import org.json.JSONObject
import org.mozilla.fenix.ext.components
import java.io.File

/**
 * Reader mode for the Group view's windows (owner, 2026-12-01): pages are built for a full screen, not a narrow
 * window, so an article in a window is shown as a clean, centred reading view.
 *
 * The reading view is drawn by Foundry's built-in extension (`assets/extensions/foundry/reader.js`, with Mozilla's
 * Readability) as a cover over the page; the page underneath is untouched. Each page connects to the app over a native
 * port, and this tells it whether its tab is in a Group view window ([show]). A tab that becomes the selected tab
 * (Open, or switching to it any other way) goes back to the normal page.
 */
object FoundryReader {
    /** The port name `reader.js` connects to. */
    private const val APP_NAME = "foundryReader"
    private const val LOG_TAG = "FoundryReader"

    /** How long [prepare] waits for a tab's page to start (a tab closed first never gets one). */
    private const val PREPARE_TIMEOUT_MS = 30_000L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ports = HashMap<String, Port>()
    private val wanted = HashMap<String, Boolean>()
    private var watchingSelection = false

    /**
     * How a window shows a page. "lite" stops the page and builds a reading view from its HTML (half the data, the
     * least memory); "style" lets the page load and restyles the page itself as the reading view (the least CPU, shows
     * soonest, keeps the exact line); "cover" (the old way) lets the page load and covers it with a reading view.
     * Measured 2026-12-09, see CLAUDE.md. "auto" (the default, owner 2026-12-09): lite on metered connections (mobile
     * data), style on Wi-Fi. Either way a page that has already loaded (opened before, say) is restyled.
     * A file `foundry-preview-mode` in the app's files overrides it, for measuring.
     */
    private var previewMode: String? = null

    /** Whether each window's page is scrolled to its top and to its bottom, as its page last said. */
    private val edges = java.util.concurrent.ConcurrentHashMap<String, Pair<Boolean, Boolean>>()

    /**
     * Whether [tabId]'s page can't scroll further toward its top ([towardTop]) or its bottom: then an up-and-down swipe
     * in U2's stack moves the stack instead (owner, 2026-12-19). A page that never said (a picture, a video) can't.
     */
    fun atEdge(tabId: String, towardTop: Boolean): Boolean =
        edges[tabId]?.let { if (towardTop) it.first else it.second } ?: true
    private val previewModes = setOf("auto", "lite", "cover", "style", "page", "fit")
    private var connectivity: ConnectivityManager? = null

    /** Shows [tabId]'s page (in [session]) as a reading view, if it is an article, while it sits in a window. */
    @MainThread
    fun attach(context: Context, session: EngineSession, tabId: String) {
        watchSelection(context)
        if (connectivity == null) {
            connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        }
        if (previewMode == null) {
            previewMode = context.components.strictMode.allowViolation(StrictMode::allowThreadDiskReads) {
                runCatching { File(context.filesDir, "foundry-preview-mode").readText().trim() }.getOrNull()
            }?.takeIf { it in previewModes } ?: "auto"
        }
        val engine = context.components.core.engine
        FoundryAiMode.withExtension(engine) { extension ->
            if (!extension.hasContentMessageHandler(session, APP_NAME)) {
                extension.registerContentMessageHandler(
                    session,
                    APP_NAME,
                    object : MessageHandler {
                        override fun onPortConnected(port: Port) {
                            main.post {
                                ports[tabId] = port
                                post(port, tabId, wanted[tabId] == true)
                            }
                        }

                        override fun onPortDisconnected(port: Port) {
                            main.post {
                                if (ports[tabId] === port) {
                                    // Nothing is kept for a tab that's gone (audit item 11).
                                    ports.remove(tabId)
                                    wanted.remove(tabId)
                                    edges.remove(tabId)
                                }
                            }
                        }

                        override fun onPortMessage(message: Any, port: Port) {
                            val json = message as? JSONObject ?: return
                            if (json.optString("type") == "ai-answer") {
                                val text = json.optString("text")
                                main.post {
                                    // Every window of the search hears it, to find its passage.
                                    FoundrySearchGroups.setAnswer(tabId, text).forEach { other ->
                                        ports[other]?.let { post(it, other, wanted[other] == true) }
                                    }
                                }
                                return
                            }
                            if (json.optString("type") == "edges") {
                                edges[tabId] = json.optBoolean("top", true) to json.optBoolean("bottom", true)
                                return
                            }
                            if (json.optString("type") == "reader-result") {
                                Log.i(
                                    LOG_TAG,
                                    "${json.optString("reason")} in ${json.optLong("ms")} ms: ${json.optString("url")}",
                                )
                            }
                        }
                    },
                )
            }
            show(tabId, true)
        }
    }

    /**
     * Gets [tabId]'s page ready for its window as soon as the tab has a page, not once the window has been drawn: on
     * the emulator a page heard it was in a window only 5–10 s after it started loading, so lite mode stopped a page
     * that had mostly loaded already (measured 2026-12-09).
     */
    @MainThread
    fun prepare(context: Context, tabId: String) {
        val store = context.components.core.store
        if (store.state.selectedTabId == tabId) return
        scope.launch {
            val session = withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
                store.flow().mapNotNull { it.findTab(tabId)?.engineState?.engineSession }.first()
            } ?: return@launch
            if (store.state.selectedTabId != tabId) attach(context, session, tabId)
        }
    }

    /** Turns [tabId]'s reading view on or off. */
    @MainThread
    fun show(tabId: String, on: Boolean) {
        if (wanted[tabId] == on) return
        wanted[tabId] = on
        ports[tabId]?.let { post(it, tabId, on) }
    }

    private fun post(port: Port, tabId: String, on: Boolean) {
        runCatching {
            port.postMessage(
                JSONObject()
                    .put("reader", on)
                    .put("mode", modeNow())
                    // The search the window belongs to: its reading view opens at the passage that answers it.
                    .put("query", FoundrySearchGroups.queryOf(tabId).orEmpty())
                    // The sentence the answer cites from it, if any: better still than the search's words.
                    .put("passage", FoundrySearchGroups.passageOf(tabId).orEmpty())
                    // The opening of the AI answer: its facts and numbers find the passage that backs them up.
                    .put("answer", FoundrySearchGroups.answerOf(tabId).orEmpty()),
            )
        }
    }

    /** The mode a page should use now: "auto" picks by the connection, as data costs money only when metered. */
    private fun modeNow(): String {
        val chosen = previewMode ?: "auto"
        if (chosen != "auto") return chosen
        // The page itself, laid out at a phone's width and shrunk into the window, past its header (owner, 2026-12-19:
        // "reader mode is bloating"; of the reader, the page at the window's width and this, this read best).
        return "fit"
    }

    /** The selected tab is a full-screen Page: it always shows the normal page. */
    private fun watchSelection(context: Context) {
        if (watchingSelection) return
        watchingSelection = true
        val store = context.applicationContext.components.core.store
        scope.launch {
            store.flow().map { it.selectedTabId }.distinctUntilChanged().collect { id ->
                if (id != null && wanted[id] == true) show(id, false)
            }
        }
    }
}
