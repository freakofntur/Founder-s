/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.foundry.results

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.compose.foundation.pager.PagerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Moves one row of the Group view by a sideways drag. Used both by the row itself and by [SidewaysSwipeFrame] around
 * each live page.
 *
 * Each swipe turns the row by exactly one window (owner, 2026-12-01): past half a window, or with a clear flick.
 *
 * @param flingPxPerS A release faster than this moves the row on even after a short drag.
 */
class FoundryRowDrag(
    private val state: PagerState,
    private val scope: CoroutineScope,
    private val flingPxPerS: Float,
) {
    private var start = 0
    private var settling: Job? = null

    /** Where the row is settling to, so a swipe that starts before it gets there counts from there. */
    private var settlingTo = 0

    /**
     * Who is moving the row now. Over a live page, both the row's Compose gesture and the page's [SidewaysSwipeFrame]
     * see the same swipe; only the first to claim it moves the row, or the row moved twice as far, or stopped half
     * way when the other one gave up (QA, 2026-12-02).
     */
    private var owner: Any? = null

    /**
     * A sideways drag started; it stops any fling or settling still running.
     *
     * @return Whether [who] now moves the row (false if another handler already does).
     */
    fun begin(who: Any): Boolean {
        if (owner != null && owner !== who) return false
        owner = who
        // A quick second swipe used to count from the page half way through the first one's settling, and could
        // skip a window.
        start = if (settling?.isActive == true) settlingTo else state.currentPage
        settling?.cancel()
        return true
    }

    /**
     * A finger went down on the row. A swipe whose end never arrived (its page view was replaced mid-swipe, on a busy
     * phone) left the row claimed, and the next swipes were ignored; a new touch frees it.
     */
    fun down() {
        owner = null
    }

    /** The finger moved [dx] pixels sideways. */
    fun drag(who: Any, dx: Float) {
        if (owner === who) state.dispatchRawDelta(-dx)
    }

    /** The finger lifted, moving sideways at [velocity] pixels per second. */
    fun end(who: Any, velocity: Float) {
        if (owner !== who) return
        owner = null
        val moved = state.currentPage + state.currentPageOffsetFraction - start
        val target =
            when {
                velocity < -flingPxPerS || moved > TURN_THRESHOLD -> start + 1
                velocity > flingPxPerS || moved < -TURN_THRESHOLD -> start - 1
                else -> start
            }
        settlingTo = target.coerceIn(0, state.pageCount - 1)
        settling = scope.launch { state.animateScrollToPage(settlingTo) }
    }

    companion object {
        /** How far a drag must go, as a share of a window's width, before releasing it moves the row on. */
        const val TURN_THRESHOLD = 0.5f

        /** A drag counts as sideways once it is this much more horizontal than vertical. */
        const val SIDEWAYS_RATIO = 1.2f
    }
}

/**
 * Holds a window's live page. Touches on a page view go straight to it, so Compose never sees them; this frame
 * watches them first and, once a drag is clearly sideways, cancels the page's touch and moves the row instead. The
 * page only ever gets up and down scrolling and taps (owner's rule).
 */
@SuppressLint("ViewConstructor")
class SidewaysSwipeFrame(context: Context, var rowDrag: FoundryRowDrag?) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var decided = false
    private var sideways = false
    private var tracker: VelocityTracker? = null

    @Suppress("ReturnCount")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val drag = rowDrag ?: return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drag.down()
                downX = event.x
                downY = event.y
                decided = false
                sideways = false
                tracker?.recycle()
                tracker = VelocityTracker.obtain().apply { addMovement(event) }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(event)
                if (!decided) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (abs(dx) > slop && abs(dx) > abs(dy) * FoundryRowDrag.SIDEWAYS_RATIO) {
                        decided = true
                        if (!drag.begin(this)) {
                            // The row's own gesture already moves it.
                            return super.dispatchTouchEvent(event)
                        }
                        sideways = true
                        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                        // Count the way the finger has already come: on a busy phone the moves arrive in big batches,
                        // and the whole swipe could otherwise be lost to the decision.
                        drag.drag(this, event.x - downX)
                        lastX = event.x
                        return true
                    } else if (abs(dy) > slop) {
                        decided = true
                    }
                }
                if (sideways) {
                    drag.drag(this, event.x - lastX)
                    lastX = event.x
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasSideways = sideways
                sideways = false
                if (wasSideways) {
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(MS_PER_S)
                    drag.end(this, tracker?.xVelocity ?: 0f)
                }
                tracker?.recycle()
                tracker = null
                if (wasSideways) return true
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private companion object {
        const val MS_PER_S = 1000
    }
}
