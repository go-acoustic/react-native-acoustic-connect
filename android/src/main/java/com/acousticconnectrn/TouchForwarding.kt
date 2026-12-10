// Copyright (C) 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any intellectual or
// industrial property rights of Acoustic, L.P. except as may be provided in an agreement with
// Acoustic, L.P. Any unauthorized copying or distribution of content from this file is
// prohibited.

package com.acousticconnectrn

import android.app.Activity
import android.os.Build
import android.util.Log
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.Window
import androidx.annotation.RequiresApi
import com.acoustic.connect.android.connectmod.Connect
import com.tl.uic.util.kotlin.CustomTouchEventViewGroup
import java.util.Collections
import java.util.WeakHashMap

internal object TouchForwarding {

    // Another library may wrap the callback after us, so its type cannot tell.
    private val wrapped: MutableSet<Window> = Collections.newSetFromMap(WeakHashMap())

    fun install(activity: Activity) {
        val window = activity.window ?: return
        if (window in wrapped) return
        val delegate = window.callback
        if (delegate == null) {
            Log.w(HybridAcousticConnectRN.TAG, "[bridge] window has no callback; gestures not captured")
            return
        }
        wrapped.add(window)
        window.callback = ForwardingCallback(activity, delegate, hasSdkOverlay(window))
        Log.v(HybridAcousticConnectRN.TAG, "[bridge] touches forwarded to the SDK")
    }

    private fun hasSdkOverlay(window: Window): Boolean {
        val root = window.decorView.rootView as? ViewGroup ?: return false
        return (0 until root.childCount).any { root.getChildAt(it) is CustomTouchEventViewGroup }
    }

    internal class ForwardingCallback(
        private val activity: Activity,
        private val delegate: Window.Callback,
        private val overlayForwardsDown: Boolean,
    ) : Window.Callback by delegate {

        override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
            // The SDK's TouchEventEnabled overlay forwards only the finger-down.
            val forwardedByOverlay = overlayForwardsDown && event?.actionMasked == MotionEvent.ACTION_DOWN
            if (event != null && !forwardedByOverlay && Connect.isEnabled()) {
                try {
                    Connect.dispatchTouchEvent(activity, event)
                } catch (e: Exception) {
                    Log.w(HybridAcousticConnectRN.TAG, "[bridge] dispatchTouchEvent failed: ${e.message}")
                }
            }
            return delegate.dispatchTouchEvent(event)
        }

        // Default methods of Window.Callback: not delegated by `by`.

        @RequiresApi(Build.VERSION_CODES.N)
        override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) {
            delegate.onProvideKeyboardShortcuts(data, menu, deviceId)
        }

        @RequiresApi(Build.VERSION_CODES.O)
        override fun onPointerCaptureChanged(hasCapture: Boolean) {
            delegate.onPointerCaptureChanged(hasCapture)
        }
    }
}
