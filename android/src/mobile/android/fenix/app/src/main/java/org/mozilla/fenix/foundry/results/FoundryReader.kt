/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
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
 * How pages look in the Group view's windows (owner, 2026-12-19, reading view removed 2026-12-29): the page itself,
 * laid out at a phone's width and shrunk into the window, past its header, in the browser's theme. Drawn by Foundry's
 * built-in extension (`assets/extensions/foundry/reader.js`). Each page connects to the app over a native port, and
 * this tells it whether its tab is in a Group view window ([show]). A tab that becomes the selected tab (Open, or
 * switching to it any other way) goes back to the untouched page.
 */
object FoundryReader {
    /** The port name `reader.js` connects to. */
    private const val APP_NAME = "foundryReader"

    /** How long [prepare] waits for a tab's page to start (a tab closed first never gets one). */
    private const val PREPARE_TIMEOUT_MS = 30_000L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ports = HashMap<String, Port>()
    private val wanted = HashMap<String, Boolean>()
    private var watchingSelection = false

    /**
     * "fit" (the default) or "page" (the page at the window's own width): a file `foundry-preview-mode` in the app's
     * files holding "page" picks that, for comparing.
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

    /** Lays out [tabId]'s page (in [session]) for its window while it sits in one. */
    @MainThread
    fun attach(context: Context, session: EngineSession, tabId: String) {
        watchSelection(context)
        if (previewMode == null) {
            previewMode = context.components.strictMode.allowViolation(StrictMode::allowThreadDiskReads) {
                runCatching { File(context.filesDir, "foundry-preview-mode").readText().trim() }.getOrNull()
            }?.takeIf { it == "page" } ?: "fit"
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
                                post(port, wanted[tabId] == true)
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
                            if (json.optString("type") == "edges") {
                                edges[tabId] = json.optBoolean("top", true) to json.optBoolean("bottom", true)
                            }
                        }
                    },
                )
            }
            show(tabId, true)
        }
    }

    /**
     * Gets [tabId]'s page ready for its window as soon as the tab has a page, not once the window has been drawn, so
     * it is laid out for the window from the start.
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

    /** Turns [tabId]'s window layout on or off. */
    @MainThread
    fun show(tabId: String, on: Boolean) {
        if (wanted[tabId] == on) return
        wanted[tabId] = on
        ports[tabId]?.let { post(it, on) }
    }

    private fun post(port: Port, on: Boolean) {
        runCatching { port.postMessage(JSONObject().put("reader", on).put("mode", previewMode ?: "fit")) }
    }

    /** The selected tab is a full-screen Page: it always shows the untouched page. */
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
