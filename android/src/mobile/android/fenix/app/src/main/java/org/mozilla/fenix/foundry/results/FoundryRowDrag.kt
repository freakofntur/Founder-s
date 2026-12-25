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
 * Moves one row of the Group view by a drag along it: sideways, or up and down for a [vertical] row. Used both by the
 * row itself and by [SidewaysSwipeFrame] around each live page.
 *
 * Each swipe turns the row by exactly one window (owner, 2026-12-01): past half a window, or with a clear flick.
 *
 * @param flingPxPerS A release faster than this moves the row on even after a short drag.
 */
class FoundryRowDrag(
    private val state: PagerState,
    private val scope: CoroutineScope,
    private val flingPxPerS: Float,
    /** The row this row sits in (U0's images and videos sit in the U row), or null. */
    val parent: FoundryRowDrag? = null,
    /**
     * A row that turns up and down (U0's pictures and videos in the Group view, owner 2026-12-10): sideways swipes on
     * it move [parent] instead, so a swipe on U0 never has two meanings.
     */
    val vertical: Boolean = false,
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

    /** Whether the current swipe's way is known yet, and whether it moves [parent] instead of this row. */
    private var decided = false
    private var handedOff = false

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
        decided = false
        handedOff = false
        return true
    }

    /**
     * A finger went down on the row. A swipe whose end never arrived (its page view was replaced mid-swipe, on a busy
     * phone) left the row claimed, and the next swipes were ignored; a new touch frees it.
     */
    fun down() {
        owner = null
        // Over a live page in U2's stack only the stack hears the press; a U row left claimed ignored sideways swipes
        // there (2026-12-19).
        parent?.down()
    }

    /**
     * The finger moved [dx] pixels along the row. In a sideways row, on the first window, a swipe further back, or on the
     * last, a swipe further on, moves the row this one sits in instead (owner, 2026-12-09: on U0's last dot, swiping on
     * moves the U row). An up-and-down row just stops at its ends.
     */
    fun drag(who: Any, dx: Float) {
        if (owner !== who) return
        if (!decided && dx != 0f) {
            decided = true
            // "Can't move further that way", not "on the first/last window": a row whose windows all fit on screen
            // (U0 and U1 as a pair, 2026-12-19) can't move at all, and must pass every swipe on.
            val atFirst = !state.canScrollBackward
            val atLast = !state.canScrollForward
            val outward = (dx > 0 && atFirst) || (dx < 0 && atLast)
            handedOff = !vertical && outward && parent?.begin(who) == true
        }
        if (handedOff) parent?.drag(who, dx) else state.dispatchRawDelta(-dx)
    }

    /** The finger lifted, moving along the row at [velocity] pixels per second. */
    fun end(who: Any, velocity: Float) {
        if (owner !== who) return
        owner = null
        if (handedOff) {
            handedOff = false
            parent?.end(who, velocity)
            return
        }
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
 * watches them first:
 * - the page hears of a touch only once the finger moves: a press that stays put (a tap or a long press) is the
 *   window's alone, so the page never selects a word or opens its own menu under Foundry's (the handles stayed after
 *   the menu closed, critique F5, 2026-12-10; the page's long press could win the race on a busy phone);
 * - once a drag is clearly sideways, it moves the row instead of the page;
 * - in a row that turns up and down ([FoundryRowDrag.vertical]), a sideways drag moves the row that row sits in, and
 *   an up-and-down drag turns the window's own row: the page doesn't scroll there (owner, 2026-12-10);
 * - a tap never reaches the page (no links or buttons in the Group view, owner 2026-12-05): it calls [onTap], which
 *   opens the page;
 * - a long press calls [onLongPress] instead of the page's own menu.
 * Elsewhere the page only ever gets up and down scrolling.
 */
@SuppressLint("ViewConstructor")
class SidewaysSwipeFrame(context: Context, var rowDrag: FoundryRowDrag?) : FrameLayout(context) {
    var onTap: (() -> Unit)? = null
    var onLongPress: (() -> Unit)? = null

    /**
     * In an up-and-down row (U2's stack): whether the page can't scroll further toward its top (true) or bottom
     * (false). The page scrolls until then, and the swipe after that moves the row (owner, 2026-12-19).
     */
    var pageEdge: ((towardTop: Boolean) -> Boolean)? = null

    /**
     * A window you use like the page itself (K and L0, owner 2026-12-25): taps, long presses and links are the
     * page's; only a clearly sideways drag still moves the row. Such a window is opened by dragging the line between
     * the rows so the other row leaves the screen.
     */
    var interactive = false

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var last = 0f
    private var decided = false

    /** The row this drag moves, once decided, and whether along y. */
    private var moving: FoundryRowDrag? = null
    private var alongY = false
    private var moved = false
    private var longPressed = false
    private var tracker: VelocityTracker? = null

    /** The finger's press, kept from the page until the touch turns out to be the page's (a scroll). */
    private var held: MotionEvent? = null

    private val longPress =
        Runnable {
            if (!moved) {
                longPressed = true
                cancelPageTouch()
                onLongPress?.invoke()
            }
        }

    /** Ends the page's own touch without a tap or a long press reaching it (if it has heard of the touch at all). */
    private fun cancelPageTouch() {
        if (held != null) return
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    /** Passes [event] to the page, after the press it hasn't heard of yet. */
    private fun pageGets(event: MotionEvent): Boolean {
        held?.let { down ->
            held = null
            super.dispatchTouchEvent(down)
            down.recycle()
        }
        return super.dispatchTouchEvent(event)
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val drag = rowDrag
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drag?.down()
                downX = event.x
                downY = event.y
                decided = false
                moving = null
                moved = false
                longPressed = false
                tracker?.recycle()
                tracker = VelocityTracker.obtain().apply { addMovement(event) }
                held?.recycle()
                held = null
                if (interactive) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return super.dispatchTouchEvent(event)
                }
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                held = MotionEvent.obtain(event)
                // The page view claimed each touch as it began, so this frame heard the moves before the rows around
                // it; it claims the touch itself now that the page hears of it only later.
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger (pinching): the page's, unless a row is already moving.
                if (moving != null || longPressed) return true
                removeCallbacks(longPress)
                moved = true
                decided = true
                return pageGets(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (longPressed) return true
                tracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                    moved = true
                    removeCallbacks(longPress)
                }
                if (!decided && drag != null) {
                    val ratio = FoundryRowDrag.SIDEWAYS_RATIO
                    val sideways = abs(dx) > slop && abs(dx) > abs(dy) * ratio
                    val upright = abs(dy) > slop && abs(dy) > abs(dx) * ratio
                    val upDown = drag.vertical && upright && (pageEdge?.invoke(dy > 0) ?: true)
                    val target =
                        when {
                            sideways -> if (drag.vertical) drag.parent else drag
                            upDown -> drag
                            else -> null
                        }
                    if (target != null) {
                        decided = true
                        if (!target.begin(this)) {
                            // The row's own gesture already moves it.
                            return pageGets(event)
                        }
                        moving = target
                        alongY = upDown
                        if (held == null) {
                            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                        }
                        // Count the way the finger has already come: on a busy phone the moves arrive in big batches,
                        // and the whole swipe could otherwise be lost to the decision.
                        target.drag(this, if (alongY) dy else dx)
                        last = if (alongY) event.y else event.x
                        return true
                    } else if (abs(dy) > slop && (!drag.vertical || upright)) {
                        // Up and down: the page scrolls.
                        decided = true
                    }
                }
                moving?.let { row ->
                    val now = if (alongY) event.y else event.x
                    row.drag(this, now - last)
                    last = now
                    return true
                }
                // Until the finger has really moved, the touch may still be a tap or a long press: not the page's.
                if (!moved && !interactive) return true
                return pageGets(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                val row = moving
                moving = null
                if (row != null) {
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(MS_PER_S)
                    row.end(this, (if (alongY) tracker?.yVelocity else tracker?.xVelocity) ?: 0f)
                }
                tracker?.recycle()
                tracker = null
                val pageHeard = held == null
                held?.recycle()
                held = null
                if (!pageHeard) parent?.requestDisallowInterceptTouchEvent(false)
                if (row != null || longPressed) return true
                // On a busy phone the moves can arrive only with the lift, so also check where the finger lifted.
                val liftedAway = abs(event.x - downX) > slop || abs(event.y - downY) > slop
                if (event.actionMasked == MotionEvent.ACTION_UP && !moved && !liftedAway && !interactive) {
                    if (pageHeard) cancelPageTouch()
                    onTap?.invoke()
                    return true
                }
                // The page never heard of this touch: nothing to end there.
                if (!pageHeard) return true
            }
            // Anything else of a touch the page hasn't heard of stays away from it too.
            else -> if (held != null) return true
        }
        return super.dispatchTouchEvent(event)
    }

    private companion object {
        const val MS_PER_S = 1000
    }
}
