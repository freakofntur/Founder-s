/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.Port
import mozilla.components.lib.state.ext.flow
import org.json.JSONObject
import org.mozilla.fenix.ext.components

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

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ports = HashMap<String, Port>()
    private val wanted = HashMap<String, Boolean>()
    private var watchingSelection = false

    /** Shows [tabId]'s page (in [session]) as a reading view, if it is an article, while it sits in a window. */
    @MainThread
    fun attach(context: Context, session: EngineSession, tabId: String) {
        watchSelection(context)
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
                            main.post { if (ports[tabId] === port) ports.remove(tabId) }
                        }

                        override fun onPortMessage(message: Any, port: Port) {
                            val json = message as? JSONObject ?: return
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

    /** Turns [tabId]'s reading view on or off. */
    @MainThread
    fun show(tabId: String, on: Boolean) {
        if (wanted[tabId] == on) return
        wanted[tabId] = on
        ports[tabId]?.let { post(it, on) }
    }

    private fun post(port: Port, on: Boolean) {
        runCatching { port.postMessage(JSONObject().put("reader", on)) }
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
