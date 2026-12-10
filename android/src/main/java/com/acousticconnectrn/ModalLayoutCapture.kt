// Copyright (C) 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any intellectual or
// industrial property rights of Acoustic, L.P. except as may be provided in an agreement with
// Acoustic, L.P. Any unauthorized copying or distribution of content from this file is
// prohibited.

package com.acousticconnectrn

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView

/**
 * Lays out the dialog window of each React Native `<Modal>` the bridge is told
 * about.
 *
 * A `<Modal>` is an `android.app.Dialog` window of its own, outside the
 * activity's view tree, so the screen capture never sees it: before this, a
 * modal posted no layout and none of its text. The decided rule:
 *
 * - **On show:** the modal is laid out once it has been on screen for the
 *   screen's `CaptureLayoutDelay` with no change, so the layout shows its
 *   content, not a half-mounted tree.
 * - **After a change:** a layout pass of the modal's window, or a change of any
 *   text in it (typing; a status line updating), arms the same delay again;
 *   the layout is taken once that delay passes with no further change.
 * - **A tap inside the modal** sends a layout still waiting at once. The tap
 *   reaches the bridge (`logClickEvent`, on touch down) before the press
 *   handler runs, and that handler may close the modal.
 * - **Before the modal closes** ([flush]) a layout still waiting is sent, and
 *   the caller is told once every layout of the modal has been taken. A layout
 *   is taken on a background thread from the dialog's views, and only while
 *   the dialog is showing (`DialogLogScreenTask` checks `isShowing`), so the
 *   close has to wait for it: once dismissed, the dialog can no longer be laid
 *   out. Every close of a React Native modal, the back button's included, goes
 *   through JS setting `visible` to false, so the JS `Modal` wrapper calls this
 *   and holds the close until it answers.
 * - **On dismiss** (the window's decor view detaches) every listener is
 *   removed, nothing more is scheduled, and a caller still waiting is told.
 *
 * Nothing here replaces a listener React Native owns: RN delivers `onShow` to
 * JS through the dialog's `OnShowListener`, so the bridge is called from JS
 * after the show and only adds observers to the dialog's window.
 *
 * Every method runs on the main looper.
 *
 * @param settleDelayMs The `CaptureLayoutDelay` to wait for, read at each change.
 * @param captureAllowed Whether a layout may be taken now (SDK enabled, screen
 *   captured), read when the layout is due.
 * @param logLayout Starts laying out [Dialog] for [Activity] ([DialogLayout.log])
 *   and calls its last argument on the main looper once the layout was taken.
 *   Returns false when no layout was started.
 */
internal class ModalLayoutCapture(
    private val settleDelayMs: () -> Long,
    private val captureAllowed: () -> Boolean,
    private val logLayout: (Activity, Dialog, () -> Unit) -> Boolean,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    /** The modals on screen, by their window's decor view. */
    private val modals = HashMap<View, Modal>()

    /**
     * Starts laying out [dialog], which has just been shown.
     *
     * @return False when the dialog has no window on screen. A dialog already
     *   tracked (its `onShow` delivered again) counts as a change.
     */
    fun track(activity: Activity, dialog: Dialog): Boolean {
        val decor = dialog.window?.decorView ?: return false
        modals[decor]?.let {
            it.changed()
            return true
        }
        if (!decor.isAttachedToWindow) {
            Log.v(HybridAcousticConnectRN.TAG, "logModalLayout: the modal's window is not on screen; skipped")
            return false
        }
        val modal = Modal(activity, dialog, decor)
        modals[decor] = modal
        modal.start()
        return true
    }

    /** A tap on [view]: when it is inside a tracked modal, send its waiting layout now. */
    fun onTap(view: View) {
        modals[view.rootView]?.sendPending()
    }

    /**
     * The modal whose window has [decor] as its decor view is about to close:
     * sends a layout still waiting, then calls [done] once no layout of the
     * modal is being taken. [done] gets whether the close waited for a layout;
     * it is called at once, with false, for a modal not tracked.
     */
    fun flush(decor: View, done: (Boolean) -> Unit) {
        val modal = modals[decor]
        if (modal == null) {
            done(false)
        } else {
            modal.flush(done)
        }
    }

    /** Whether a modal whose window has [decor] as its decor view is tracked. */
    fun isTracking(decor: View): Boolean = modals.containsKey(decor)

    private inner class Modal(
        private val activity: Activity,
        private val dialog: Dialog,
        private val decor: View,
    ) {
        private var observer: ViewTreeObserver? = null
        private var texts = textSignature(decor)
        private val layoutDue = Runnable { send() }
        private var pending = false

        /** Layouts started and not yet taken. */
        private var inFlight = 0

        /** Callers of [flush] waiting for [inFlight] to reach 0. */
        private val waiting = mutableListOf<(Boolean) -> Unit>()

        private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { changed() }

        // Cursor blinks and animations draw without changing what a layout shows,
        // so a draw counts only when the modal's text differs.
        private val drawListener = ViewTreeObserver.OnDrawListener {
            val now = textSignature(decor)
            if (now != texts) {
                texts = now
                // Not inside the draw: arming the timer posts to the handler.
                handler.post { changed() }
            }
        }

        private val detachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit

            override fun onViewDetachedFromWindow(v: View) = stop()
        }

        fun start() {
            observer = decor.viewTreeObserver.also {
                it.addOnGlobalLayoutListener(layoutListener)
                it.addOnDrawListener(drawListener)
            }
            decor.addOnAttachStateChangeListener(detachListener)
            changed()
        }

        /** Arms the layout for [settleDelayMs] from now, dropping any armed before. */
        fun changed() {
            handler.removeCallbacks(layoutDue)
            pending = true
            handler.postDelayed(layoutDue, settleDelayMs().coerceAtLeast(0))
        }

        fun sendPending() {
            if (pending) {
                handler.removeCallbacks(layoutDue)
                send()
            }
        }

        fun flush(done: (Boolean) -> Unit) {
            sendPending()
            if (inFlight == 0) {
                done(false)
            } else {
                waiting += done
            }
        }

        private fun send() {
            if (!dialog.isShowing) {
                pending = false
                return
            }
            // Capture not allowed now (the SDK disabled, the screen blocked):
            // the layout stays waiting, so a later tap or the close sends it
            // once capture is allowed again. The content has not changed, so
            // nothing else would arm it.
            if (!captureAllowed()) return
            pending = false
            try {
                if (logLayout(activity, dialog) { handler.post { taken() } }) {
                    inFlight++
                }
            } catch (e: Exception) {
                Log.v(HybridAcousticConnectRN.TAG, "logModalLayout: layout failed: ${e.message}", e)
            }
        }

        private fun taken() {
            if (inFlight > 0) {
                inFlight--
            }
            if (inFlight == 0) {
                answerWaiting(true)
            }
        }

        private fun answerWaiting(waited: Boolean) {
            val callers = waiting.toList()
            waiting.clear()
            callers.forEach { it(waited) }
        }

        private fun stop() {
            handler.removeCallbacks(layoutDue)
            pending = false
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(layoutListener)
                it.removeOnDrawListener(drawListener)
            }
            observer = null
            decor.removeOnAttachStateChangeListener(detachListener)
            modals.remove(decor)
            // Dismissed by something other than JS (the activity going away):
            // no layout can be taken now, so nobody waits for one.
            answerWaiting(false)
        }
    }

    internal companion object {
        /** A hash of every text shown under [view], and of the tree's shape. */
        fun textSignature(view: View): Int {
            var hash = 1
            fun visit(v: View) {
                if (v is TextView) {
                    hash = 31 * hash + v.text.toString().hashCode()
                }
                if (v is ViewGroup) {
                    hash = 31 * hash + v.childCount
                    for (i in 0 until v.childCount) {
                        visit(v.getChildAt(i))
                    }
                }
            }
            visit(view)
            return hash
        }
    }
}
