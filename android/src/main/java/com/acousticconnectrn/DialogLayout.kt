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
import android.view.ViewGroup
import com.acoustic.connect.android.connectmod.Connect
import com.tl.uic.Tealeaf
import com.tl.uic.model.Layout
import com.tl.uic.util.DialogLogScreenTask
import com.tl.uic.util.DialogUtil
import com.tl.uic.util.TaskRunner

/**
 * Lays out a dialog as `Connect.logDialogLayout` does, and says when the
 * layout was taken.
 *
 * `Connect.logDialogLayout` starts a `DialogLogScreenTask` on a background
 * thread and returns at once; the task reads the dialog's views only while
 * the dialog is showing. A modal about to close has to wait for that, which
 * the public call gives no way to know, so this runs the same task and hears
 * its `onPostCall`, which the SDK's task runner delivers on the main looper.
 */
internal object DialogLayout {
    private const val TEALEAF_MODULE = "Tealeaf"

    /**
     * Starts laying out [dialog] for [activity], named after the current
     * screen, with no screen view of its own.
     *
     * @param onDone Called on the main looper once the layout was taken. Not
     *   called when the task fails before it ends, nor when this returns false.
     * @return False when the task could not be started; [onDone] is then never
     *   called, so a caller counts the layout only on true.
     */
    fun log(activity: Activity, dialog: Dialog, onDone: () -> Unit): Boolean {
        // As Connect.logDialogLayout: with ClickEventEnabled on, the dialog's
        // views log their own clicks.
        if (Connect.getConfigItemBoolean(Connect.TLF_CLICK_EVENT_ENABLED, TEALEAF_MODULE)) {
            val decor = dialog.window?.decorView as? ViewGroup
            if (decor != null) {
                for (i in 0 until decor.childCount) {
                    DialogUtil.setListenersOnChildren(decor.getChildAt(i))
                }
            }
        }
        val task = object : DialogLogScreenTask(
            activity,
            Tealeaf.getCurrentLogicalPageName(),
            dialog,
            Tealeaf.getCurrentSessionId(),
            true,
            true,
        ) {
            override fun onPostCall(result: Layout?) {
                super.onPostCall(result)
                onDone()
            }
        }
        return TaskRunner.execute(task) != null
    }
}
