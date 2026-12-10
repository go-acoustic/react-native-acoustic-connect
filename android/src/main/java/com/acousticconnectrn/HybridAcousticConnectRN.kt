// Copyright (C) 2025, 2026 Acoustic, L.P. All rights reserved.
//
// NOTICE: This file contains material that is confidential and proprietary to
// Acoustic, L.P. and/or other developers. No license is granted under any intellectual or
// industrial property rights of Acoustic, L.P. except as may be provided in an agreement with
// Acoustic, L.P. Any unauthorized copying or distribution of content from this file is
// prohibited.
//
//
//  Created on 5/9/25.
//

package com.acousticconnectrn

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.view.View
import android.view.View.OnFocusChangeListener
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.fragment.app.DialogFragment
import com.acoustic.connect.android.connectmod.Connect
import com.acoustic.connect.android.connectmod.Connect.TLF_ON_FOCUS_CHANGE_IN
import com.acoustic.connect.android.connectmod.Connect.enable
import com.acoustic.connect.android.connectmod.Connect.getApplication
import com.acoustic.connect.android.connectmod.Connect.init
import com.acoustic.connect.android.connectmod.Connect.isEnabled
import com.acoustic.connect.android.connectmod.Connect.logEvent
import com.acoustic.connect.android.connectmod.Connect.logGeolocation
import com.acoustic.connect.android.connectmod.Connect.logLocationUpdateEventWithLatitude
import com.acoustic.connect.android.connectmod.Connect.logScreenLayout
import com.acoustic.connect.android.connectmod.Connect.logScreenview
import com.acoustic.connect.android.connectmod.Connect.onResume
import com.acoustic.connect.android.connectmod.Connect.registerFormField
import com.acoustic.connect.android.connectmod.Connect.resumeConnect
import com.acoustic.connect.android.connectmod.model.ConnectMonitoringLevel
import com.acoustic.connect.android.connectmod.model.ConnectScreenviewType
import com.acoustic.connect.android.connectmod.push.PushPermissionState
import com.acoustic.connect.android.connectmod.push.core.MobileServiceType
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.views.modal.ReactModalHostView
import com.margelo.nitro.NitroModules.Companion.applicationContext
import com.margelo.nitro.acousticconnectrn.HybridAcousticConnectRNSpec
import com.margelo.nitro.acousticconnectrn.PushErrorInfo
import com.margelo.nitro.acousticconnectrn.PushPermissionResult
import com.margelo.nitro.acousticconnectrn.Variant_Boolean_String_Double
import com.margelo.nitro.acousticconnectrn.Variant_Boolean_NullType
import com.margelo.nitro.acousticconnectrn.Variant_NullType_String
import com.margelo.nitro.core.AnyMap
import com.margelo.nitro.core.ArrayBuffer
import com.margelo.nitro.core.NullType
import com.margelo.nitro.core.Promise
import com.tl.uic.util.kotlin.DecoratorOnFocusChangeListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Collections
import java.util.Objects
import java.util.WeakHashMap


class HybridAcousticConnectRN : HybridAcousticConnectRNSpec(),
    LifecycleEventListener {

    // The Nitro C++ factory (`AcousticConnectRNOnLoad.cpp`) instantiates this
    // class with `getConstructor<()>()` — i.e. it expects a zero-arg
    // constructor. The React context can therefore not be passed in at
    // construction time; we resolve it lazily via `NitroModules.applicationContext`
    // (which is nullable until the React context attaches), guard every
    // access, and retry the lifecycle-listener registration on each
    // `enable()` call until it succeeds.

    // Touched only on the main looper. All read/write goes through
    // `runOnMain { ... }` (called from `init`, `enable()`, etc.), so the
    // unsynchronised access pattern is safe — the field's mutating thread
    // and reading thread are the same.
    private var lifecycleListenerRegistered = false

    init {
        Log.v(TAG, "[bridge] HybridAcousticConnectRN constructed")
        runOnMain {
            tryRegisterLifecycleListenerOnMain()
            // Cold-start auto-init: mirrors the iOS bridge's behaviour, where
            // `load()` runs inside the constructor's `Task { @MainActor in … }`
            // and initialises the SDK without waiting for an explicit JS
            // call. Without this, an Android cold start where the first
            // activity `onResume` fires before the lifecycle listener was
            // registered (slow JS bundle, RAM-bundle apps, dev hot reload)
            // would leave the SDK uninitialised until the next resume.
            if (startAllowed) maybeAutoInitOnMain()
        }
    }

    /**
     * Posts to the main looper. Used by every operation that touches
     * `lifecycleListenerRegistered`, registers a `LifecycleEventListener`,
     * or calls into `Connect.init`/`Connect.enable`/`Connect.disable` — so
     * all of those operations execute single-threaded on main, eliminating
     * read-then-write races on the registration flag.
     */
    private fun runOnMain(block: () -> Unit) {
        Handler(Looper.getMainLooper()).post(block)
    }

    /**
     * Idempotent: registers this hybrid as a React lifecycle listener the
     * first time `NitroModules.applicationContext` is non-null, then no-ops.
     *
     * MUST be called on the main looper. Callers funnel through
     * [runOnMain]; the read-then-write of `lifecycleListenerRegistered` is
     * therefore single-threaded by construction.
     */
    private fun tryRegisterLifecycleListenerOnMain() {
        if (lifecycleListenerRegistered) return
        val ctx = applicationContext
        if (ctx == null) {
            Log.v(TAG, "[bridge] React context not ready; lifecycle listener registration deferred")
            return
        }
        ctx.addLifecycleEventListener(this)
        lifecycleListenerRegistered = true
        Log.v(TAG, "[bridge] Lifecycle listener registered")
    }

    /**
     * Cold-start auto-init helper. Calls `Connect.init` + `Connect.enable`
     * if the SDK isn't already running and the React context is attached.
     * MUST be called on the main looper.
     *
     * Idempotent at every level:
     * - If the SDK is already enabled, returns immediately.
     * - If the context isn't ready, returns without acting (the subsequent
     *   `onHostResume` lifecycle callback or an explicit `enable()` from JS
     *   will retry).
     * - `Connect.init` and `Connect.enable` are themselves idempotent in
     *   the native SDK, so this co-existing with a later JS-driven
     *   `enable()` is safe.
     */
    private fun maybeAutoInitOnMain() {
        if (Connect.isEnabled()) return
        val app = resolveApplication() ?: return
        if (Connect.getApplication() == null) {
            Connect.init(app)
        }
        Connect.enable()
        identifyControlsByTestId()
        maybeEnablePushOnMain(app)
        Log.i(TAG, "[bridge] SDK auto-initialised at bridge construction")
    }

    /**
     * Has the native SDK identify a control by its `testID` rather than by its
     * React tag. A React Native view's id is its React tag, a number that names
     * no id resource, so without this every control is posted with that number
     * as its id. React Native keeps the `testID` as a view tag, which the SDK
     * reads once `ViewTagForId` is on (off by default, as in other apps the plain
     * tag may hold anything). An SDK older than the setting ignores the key.
     *
     * Set after every `Connect.init` / `Connect.enable`: `Connect.init` reloads
     * the module's configuration from its files, which drops the value.
     * MUST be called on the main looper.
     */
    private fun identifyControlsByTestId() {
        if (!Connect.updateConfig(VIEW_TAG_FOR_ID_KEY, "true", TEALEAF_MODULE)) {
            Log.w(TAG, "[bridge] $VIEW_TAG_FOR_ID_KEY not set; controls keep their React tag as id")
        }
    }

    /**
     * Bootstraps the native Connect push transport when the push variant is
     * present. This is REQUIRED — it is not automatic. The `connect` /
     * `connect-push-fcm` AARs declare no ContentProvider or `Startup`
     * initializer, so nothing self-bootstraps `ConnectPush`. Its
     * `enable(...)` is the sole entry point that creates the FCM
     * [com.acoustic.connect.android.connectmod.push.PushService] transport,
     * sets `isInitialized = true`, registers the activity-lifecycle
     * callbacks, and constructs the `TokenUpdaterReceiver` that turns the
     * FCM `onNewToken` broadcast into a Connect PushRegistration. Without
     * this call the token broadcast is dropped and `sendToken()` no-ops on
     * `isInitialized == false`, so no registration ever reaches Connect.
     *
     * Gated by [isConnectPushFcmAvailable] so analytics-only
     * (`PushEnabled=false`) builds — which bundle no Firebase — never touch
     * the FCM transport classes. Idempotent: short-circuits once
     * `Connect.push.isInitialized()` is true, so it is safe to call from
     * every init path (construction auto-init, JS `enable()`, lifecycle
     * resume). `MobileServiceType.FCM` is hard-coded: FCM is the only push
     * provider on the JS surface (HMS was dropped — see deviation 4).
     *
     * MUST be called on the main looper, after `Connect.enable()`.
     */
    private fun maybeEnablePushOnMain(application: Application) {
        if (!isConnectPushFcmAvailable()) return
        if (Connect.push.isInitialized()) return
        val smallIconRes = resolvePushSmallIconRes(application)
        Connect.push.enable(application, true, smallIconRes, MobileServiceType.FCM) { e ->
            Log.w(TAG, "[bridge] push enable failed — ${e.message}")
        }
        Log.i(TAG, "[bridge] Connect push transport enabled (FCM)")
    }

    /**
     * Resolves the status-bar notification small-icon drawable for push.
     * Looks up `ic_stat_push` (the demo's committed monochrome icon, also
     * the `AndroidNotificationIconResName` convention) and falls back to the
     * app's launcher icon when absent, so consumers that didn't add a
     * dedicated push icon still get a valid resource rather than `0`.
     */
    private fun resolvePushSmallIconRes(application: Application): Int {
        val byName = application.resources.getIdentifier(
            "ic_stat_push",
            "drawable",
            application.packageName,
        )
        return if (byName != 0) byName else application.applicationInfo.icon
    }

    /**
     * Resolves the host app's `Application` from
     * `NitroModules.applicationContext`. Returns `null` (with a logged
     * warning) when the React context isn't attached yet — callers must
     * bail rather than NPE. Replaces the previous direct deref through a
     * constructor-injected `ReactApplicationContext` field, which was unsafe
     * because Nitro's factory passes a null JNI handle through Kotlin's
     * non-null platform type.
     */
    private fun resolveApplication(): Application? {
        val app = applicationContext?.applicationContext as? Application
        if (app == null) {
            Log.w(TAG, "[bridge] Application not yet available (NitroModules.applicationContext is null or its applicationContext is not an Application)")
        }
        return app
    }

    // region Gate-keeper API

    /**
     * Re-enables the Connect SDK after a prior `disable()`. All configuration
     * comes from `ConnectConfig.json` at the consumer's project root, which
     * `config.gradle` bakes into `ConnectBasicConfig.properties` /
     * `TealeafBasicConfig.properties` at build time.
     *
     * Idempotency is owned by the native SDK. `Connect.init` is safe to call
     * multiple times, and `Connect.enable` short-circuits once the SDK is
     * running. The bridge does not track its own enable signature — subsequent
     * JS calls just post another runnable that the native side will treat as
     * a no-op.
     *
     * Push wiring on Android is gated at build time by `Connect.PushEnabled`
     * in `ConnectConfig.json`, which `android/build.gradle` consults to
     * include the `connect-push-fcm` artifact. Token forwarding to Connect
     * runs through the host app's `FirebaseMessagingService`.
     *
     * @return true on accepted dispatch, false if no application context.
     */
    override fun enable(): Boolean {
        Log.i(TAG, "[bridge] enable() called from JS")
        logResolvedPushAvailability()

        // All work happens on the main looper so the lifecycle-listener
        // registration flag is touched single-threaded and we don't race
        // with the `init { runOnMain { … } }` registration path. Returning
        // `true` reflects "accepted dispatch", not "succeeded"; the actual
        // work logs its own success or failure on main.
        runOnMain {
            startAllowed = true
            tryRegisterLifecycleListenerOnMain()
            val application = resolveApplication() ?: run {
                Log.w(TAG, "[bridge] enable() bailed — Application still null on main thread")
                return@runOnMain
            }
            val wasEnabled = Connect.isEnabled()
            Connect.init(application)
            Connect.enable()
            identifyControlsByTestId()
            maybeEnablePushOnMain(application)
            // The activity on screen resumed while the SDK was off, so it was
            // never handed to the SDK; without this, capture waits for the
            // next resume.
            if (!wasEnabled) {
                getCurrentActivity()?.let { activity ->
                    onResume(activity, null)
                    TouchForwarding.install(activity)
                    screenOnDisplay?.let { logScreenLayout(it, -1.0) }
                }
            }
            Log.i(TAG, "[bridge] SDK initialised")
        }
        return true
    }

    /**
     * Disables the Connect SDK. Idempotent — the underlying `Connect.disable()`
     * is safe to call repeatedly on the native side; this override always
     * returns `true` for an accepted dispatch.
     */
    override fun disable(): Boolean {
        Log.i(TAG, "[bridge] disable() called from JS")
        forgetRoute()
        runOnMain {
            startAllowed = false
            Connect.disable()
            Log.i(TAG, "[bridge] SDK disabled")
        }
        return true
    }

    // region Push (Android)
    //
    // The shared Nitro spec declares these push methods on both platforms.
    // Once the bridge bootstraps the native push transport via
    // [maybeEnablePushOnMain] (`Connect.push.enable(..., MobileServiceType.FCM)`
    // at SDK init), the native SDK owns the rest of the push lifecycle:
    // Connect's own FirebaseMessagingService (shipped in connect-push-fcm)
    // handles inbound delivery and PushReceived / PushAction logging, and the
    // `TokenUpdaterReceiver` registered by `enable(...)` turns the FCM
    // `onNewToken` broadcast into a Connect PushRegistration. That bootstrap
    // is NOT automatic — the AARs declare no ContentProvider / Startup
    // initializer, so without the `enable(...)` call no token ever registers.
    //
    // After bootstrap there is no manual JS-forwarding API on Android (unlike
    // iOS), so every JS→native forwarder below is a no-op that reports
    // "handled", kept only for cross-platform API symmetry:
    //   - pushDidReceiveNotification, pushDidReceiveResponse,
    //     pushDidRegisterWithToken, pushDidFailToRegister,
    //     pushDidReceiveAuthorization
    //
    // The only Android-relevant runtime interaction is permission wiring:
    //   - pushRequestPermission / pushGetPermissionState — POST_NOTIFICATIONS
    //
    // pushGetToken / pushGetTokenAsync are intentionally NOT on the surface —
    // parked (the native transport registers the token with Connect once
    // enabled; no JS accessor is needed). None of these methods reject.

    /**
     * iOS-primary forwarder. On Android the FCM token is captured and
     * registered with Connect by the native transport once it is bootstrapped
     * via [maybeEnablePushOnMain] (the `TokenUpdaterReceiver` set up by
     * `Connect.push.enable(...)` consumes the `onNewToken` broadcast), so this
     * JS forwarder is a no-op that reports "handled". Never rejects.
     */
    override fun pushDidRegisterWithToken(deviceToken: ArrayBuffer): Promise<Boolean> {
        Log.d(TAG, "[bridge] pushDidRegisterWithToken: no-op on Android (native transport owns token registration once enabled)")
        return Promise.resolved(true)
    }

    /**
     * iOS-primary forwarder. Android surfaces registration failures through the
     * native SDK's own error path, so this is a no-op. Never rejects.
     */
    override fun pushDidFailToRegister(error: PushErrorInfo): Promise<Boolean> {
        Log.d(TAG, "[bridge] pushDidFailToRegister: no-op on Android (domain=${error.domain}, code=${error.code})")
        return Promise.resolved(true)
    }

    /**
     * iOS-primary forwarder. Android has **no** manual push-delivery API: the
     * native SDK's own `FirebaseMessagingService` (shipped in `connect-push-fcm`)
     * receives inbound messages and logs the PushReceived signal automatically.
     * There is no sanctioned JS-forwarding entry point on Android — and outside
     * Connect's push transport there is no registered device to attribute a
     * PushReceived to — so this is a no-op that reports "handled". Kept for
     * cross-platform API symmetry with iOS (where it forwards to the SDK in
     * manual mode). Never rejects.
     */
    override fun pushDidReceiveNotification(userInfo: Map<String, Variant_Boolean_String_Double>): Promise<Boolean> {
        Log.d(TAG, "[bridge] pushDidReceiveNotification: no-op on Android (native FCM service owns delivery + logging)")
        return Promise.resolved(true)
    }

    /**
     * iOS-primary forwarder. Tap (PushAction) handling on Android routes through
     * the native SDK's `NotificationActionActivity`, so this is a no-op. Never
     * rejects.
     */
    override fun pushDidReceiveResponse(
        actionIdentifier: String,
        userInfo: Map<String, Variant_Boolean_String_Double>,
    ): Promise<Boolean> {
        Log.d(TAG, "[bridge] pushDidReceiveResponse: no-op on Android (native SDK handles tap actions)")
        return Promise.resolved(true)
    }

    /**
     * No-op on Android. Permission state is auto-detected on every activity
     * start by the SDK's ActivityLifecycleHandler, so an externally-supplied
     * authorization result needs no forwarding. Kept for API symmetry with iOS
     * (where it forwards to the native SDK). Never rejects.
     */
    override fun pushDidReceiveAuthorization(granted: Variant_Boolean_NullType?, error: PushErrorInfo?): Promise<Boolean> {
        Log.d(TAG, "[bridge] pushDidReceiveAuthorization: no-op on Android (state self-heals via lifecycle)")
        return Promise.resolved(true)
    }

    /**
     * Requests the POST_NOTIFICATIONS permission. Delegates to
     * [com.acoustic.connect.android.connectmod.push.PushApi.requestNotificationPermission],
     * which fully manages the system dialog and the Activity Result registration,
     * then resolves from its one-shot callback. On pre-TIRAMISU devices the SDK
     * resolves `granted = true` immediately.
     *
     * **Never rejects.** If no foreground [ComponentActivity] is available, or
     * the SDK call throws, it resolves `{ granted: false, error: <reason> }`.
     *
     * Intentionally NOT gated by [isConnectPushFcmAvailable]. The permission
     * API ([PushApi]/`ConnectPush` and the `NotificationPermission*` classes)
     * ships in the core `connect` artifact, which is always on the classpath —
     * the `connect-push-fcm` variant pulls `connect` in transitively (see
     * `android/build.gradle`). So `Connect.push` is a non-null core object, not
     * a stub, and accessing it cannot raise `NoClassDefFoundError` from a
     * missing FCM artifact. POST_NOTIFICATIONS is an OS-level concern that is
     * meaningful regardless of whether FCM message delivery is bundled; gating
     * it on the FCM probe would wrongly disable a working capability in
     * analytics-only (`PushEnabled=false`) builds. The only FCM-adjacent path
     * the SDK runs from here — `sendToken()` in the result callback — is itself
     * guarded by the SDK's `isInitialized()` and no-ops when transport is absent.
     */
    override fun pushRequestPermission(): Promise<PushPermissionResult> {
        val promise = Promise<PushPermissionResult>()
        runOnMain {
            // Re-read the foreground activity inside the main-looper block: it can
            // change between the bridge call and this dispatch (e.g. a rotation /
            // configuration change). Guard against a finishing or destroyed
            // activity, not just null — handing such an activity to the SDK lets it
            // register an ActivityResultLauncher whose result callback never fires,
            // which would hang this Promise forever. Resolving deterministically
            // here is preferable to a silent never-resolving Promise.
            val activity = getCurrentActivity() as? ComponentActivity
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                Log.w(TAG, "[bridge] pushRequestPermission: no usable foreground ComponentActivity")
                promise.resolve(
                    PushPermissionResult(false, Variant_NullType_String.create("no-foreground-activity")),
                )
                return@runOnMain
            }
            try {
                // The `granted` callback is always delivered on the main thread:
                // either synchronously here (pre-TIRAMISU / already-granted paths,
                // still on this looper) or via AndroidX ActivityResultRegistry,
                // which dispatches results on the main thread. Promise.resolve is
                // additionally thread-agnostic — it delegates to native, which
                // marshals onto the JS thread — so resolution is safe regardless of
                // the calling thread.
                Connect.push.requestNotificationPermission(activity) { granted ->
                    promise.resolve(PushPermissionResult(granted, null))
                }
            } catch (e: Exception) {
                Log.w(TAG, "[bridge] pushRequestPermission: request failed — ${e.message}")
                promise.resolve(
                    PushPermissionResult(false, Variant_NullType_String.create(e.message ?: "permission-request-failed")),
                )
            }
        }
        return promise
    }

    /**
     * Returns the current POST_NOTIFICATIONS permission as the cross-platform
     * tri-state: `true` granted, `false` denied, `null` not yet
     * determined. Maps [PushPermissionState] from the native SDK. Does not
     * prompt. Never rejects — resolves `null` if the context is unavailable or
     * the SDK call throws.
     *
     * Runs on the main looper (via [runOnMain]), matching every other
     * `Connect.push.*` invocation in this bridge rather than executing on the
     * Nitro bridge thread the HybridObject method is dispatched on. Besides
     * keeping the threading contract consistent, this serialises the call with
     * [pushRequestPermission]'s SDK callback: both ultimately touch the same
     * notification-permission `SharedPreferences` store (the SDK's
     * `getPushPermissionState` does a read-then-write to reconcile a
     * Settings-side revocation), so funnelling both through main avoids an
     * interleaved read/write across threads.
     *
     * Like [pushRequestPermission], this is intentionally NOT gated by
     * [isConnectPushFcmAvailable] — the permission API lives in the core
     * `connect` artifact (always on the classpath) and never touches the FCM
     * transport classes, so there is no missing-artifact / stub-object risk.
     */
    override fun pushGetPermissionState(): Promise<Variant_Boolean_NullType> {
        val promise = Promise<Variant_Boolean_NullType>()
        runOnMain {
            val context = applicationContext?.applicationContext
            if (context == null) {
                promise.resolve(Variant_Boolean_NullType.create(NullType.NULL))
                return@runOnMain
            }
            try {
                // Redundant against today's 3-value enum, but kept deliberately
                // for forward-compatibility with future SDK enum values (see the
                // `else` branch below), so silence the redundancy warning.
                @Suppress("REDUNDANT_ELSE_IN_WHEN")
                val triState = when (Connect.push.getPushPermissionState(context)) {
                    PushPermissionState.GRANTED -> Variant_Boolean_NullType.create(true)
                    PushPermissionState.DENIED -> Variant_Boolean_NullType.create(false)
                    PushPermissionState.NOT_DETERMINED -> Variant_Boolean_NullType.create(NullType.NULL)
                    // PushPermissionState is a Connect-SDK enum that may gain
                    // values in a future release. An explicit `else` keeps this
                    // forward-compatible: it avoids a compile break if the bridge
                    // is rebuilt against an SDK with a new state, and replaces the
                    // synthetic NoWhenBranchMatchedException (binary-incompat case:
                    // bridge built against the old enum, run against a newer one)
                    // with a deliberate fallback. Any unknown/new state maps to the
                    // tri-state `null` ("not determined") — the safest default.
                    else -> Variant_Boolean_NullType.create(NullType.NULL)
                }
                promise.resolve(triState)
            } catch (e: Exception) {
                Log.w(TAG, "[bridge] pushGetPermissionState: query failed — ${e.message}")
                promise.resolve(Variant_Boolean_NullType.create(NullType.NULL))
            }
        }
        return promise
    }

    // endregion

    /**
     * Checks whether the `connect-push-fcm` artifact is on the classpath and
     * logs the result. The artifact is gated by `Connect.PushEnabled` in
     * `ConnectConfig.json` via `android/build.gradle`'s conditional
     * `implementation` clause. A missing artifact when `PushEnabled` was set
     * to true points at a build-pipeline issue (didn't run `config.gradle`
     * or the conditional didn't fire). This method also gates the push
     * wire-up against the resolved Connect push API on Android.
     */
    private fun logResolvedPushAvailability() {
        val pushAvailable = isConnectPushFcmAvailable()
        Log.i(TAG, "[config] connect-push-fcm on classpath: $pushAvailable")
        if (!pushAvailable) {
            Log.i(TAG, "[config] Push is not active on Android in this build. To enable, set Connect.PushEnabled=true in ConnectConfig.json and re-sync Gradle to include connect-push-fcm.")
        }
    }

    private fun isConnectPushFcmAvailable(): Boolean {
        // Probe a known class shipped by the connect-push-fcm artifact. The
        // exact class lives in the Connect Android SDK's push module. This
        // Class.forName probe is robust to
        // package-name changes because it falls through silently when the
        // class is missing (which is the default in a no-push build).
        return try {
            Class.forName(CONNECT_PUSH_FCM_PROBE_CLASS)
            true
        } catch (e: ClassNotFoundException) {
            false
        }
    }

    // endregion

    /**
     * Sets the module's boolean configuration item from AdvancedConfig.json or BasicConfig.properties that matches the specified key.
     *
     * @param key        Map Key.
     * @param value      Boolean Value.
     * @param moduleName The class name of the module's EOLifecycleObject for which the configuration item is referencing.
     * @return True if the operation was successful, false otherwise.
     */
    override fun setBooleanConfigItemForKey(
        key: String,
        value: Boolean,
        moduleName: String
    ): Boolean {
        val result: Boolean =
            Connect.updateConfig(key, value.toString(), moduleName)
        return result
    }

    /**
     * Sets the module's string configuration item from AdvancedConfig.json or BasicConfig.properties that matches the specified key.
     *
     * @param key        Map Key.
     * @param value      String Value.
     * @param moduleName The class name of the module's EOLifecycleObject for which the configuration item is referencing.
     * @return True if the operation was successful, false otherwise.
     */
    override fun setStringItemForKey(
        key: String,
        value: String,
        moduleName: String
    ): Boolean {
        val result = Connect.updateConfig(key, value, moduleName)
        return result
    }

    /**
     * Sets the module's number configuration item from AdvancedConfig.json or BasicConfig.properties that matches the specified key.
     *
     * @param key        Map Key.
     * @param value      Number Value.
     * @param moduleName The class name of the module's EOLifecycleObject for which the configuration item is referencing.
     * @return True if the operation was successful, false otherwise.
     */
    override fun setNumberItemForKey(
        key: String,
        value: Double,
        moduleName: String
    ): Boolean {
        // Rendered through formatJsNumber, not Double.toString: EOCore stores
        // config items as strings, and a JS 0 spelled "0.0" is not the same
        // token as the "0" the JSON config files carry, so a consumer setting
        // a whole-number item at runtime wrote a value that no longer matched
        // what the same key looks like on iOS (a native number) or on disk.
        val result = Connect.updateConfig(key, formatJsNumber(value), moduleName)
        return result
    }

    /**
     * Sets the module's configuration item from AdvancedConfig.json or BasicConfig.properties that matches the specified key.
     *
     * @param key        Map Key.
     * @param value      Map Value.
     * @param moduleName The class name of the module's EOLifecycleObject for which the configuration item is referencing.
     * @param promise    Javascript Promise interface.
     */
    override fun setConfigItemForKey(
        key: String,
        value: Variant_Boolean_String_Double,
        moduleName: String
    ): Boolean {
        val result =
            Connect.updateConfig(key, variantToString(value), moduleName)
        return result
    }

    /**
     * Gets the module's configuration item from AdvancedConfig.json or BasicConfig.properties that matches the specified key as a BOOL value.
     *
     * @param theDefault In case no value if found, use this value as default.
     * @param key        Key value.
     * @param moduleName The class name of the module's EOLifecycleObject for which the configuration item is referencing.
     * @return True if the operation was successful, false otherwise.
     */
    override fun getBooleanConfigItemForKey(
        theDefault: Boolean,
        key: String,
        moduleName: String
    ): Boolean {
        val result = Connect.getConfigItemBoolean(key, moduleName)
        if (result == false) {
            return theDefault
        }
        return result
    }

    /**
     * Gets the module's configuration item from AdvancedConfig.json or BasicConfig.properties that matches the specified key as a String value.
     *
     * @param theDefault In case no value if found, use this value as default.
     * @param key        Key value.
     * @param moduleName The class name of the module's EOLifecycleObject for which the configuration item is referencing.
     * @return String value if the operation was successful, null otherwise.
     */
    override fun getStringItemForKey(theDefault: String, key: String, moduleName: String): Variant_NullType_String? {
        var result = Connect.getConfigItemString(key, moduleName)
        if (TextUtils.isEmpty(result)) {
            result = theDefault
        }
        return if (result != null) Variant_NullType_String.create(result) else null
    }

    /**
     * Gets the module's configuration item from AdvancedConfig.json or BasicConfig.properties that matches the specified key as a double value.
     *
     * @param theDefault In case no value if found, use this value as default.
     * @param key        Key value.
     * @param moduleName The class name of the module's EOLifecycleObject for which the configuration item is referencing.
     * @return Double value if the operation was successful, 0.0 otherwise.
     */
    override fun getNumberItemForKey(theDefault: Double, key: String, moduleName: String): Double {
        var result = Connect.getConfigItemDouble(key, moduleName)
        if (result == -1.0) {
            result = theDefault
        }
        return result
    }

    /**
     * Logs a custom event with the specified name and values.
     *
     * @param eventName The name of the event to be logged this will appear in the posted json.
     * @param values    A map of values associated with the event.
     * @param level     Set a custom log level to the event. This will override the configured log level for that event.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logCustomEvent(
        eventName: String,
        values: Map<String, Variant_Boolean_String_Double>,
        level: Double
    ): Boolean {
        val result = Connect.logCustomEvent(eventName, convertToMap(values), level.toInt())
        return warnIfRejected(result, "logCustomEvent", eventName)
    }

    /**
     * Logs a signal with the specified values.
     *
     * Takes an [AnyMap] rather than a map of Nitro variants so JS callers can
     * send arbitrary JSON — nested objects and arrays included. See
     * [toSignalPayload] for why the nesting has to be rebuilt as
     * [JSONObject]/[JSONArray] rather than handed over as plain Kotlin
     * collections.
     *
     * @param values The signal payload; objects, arrays and scalars are all carried through.
     * @param level  Set a custom log level to the event. This will override the configured log level for that event.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logSignal(
        values: AnyMap,
        level: Double
    ): Boolean {
        val result = Connect.logSignal(toSignalPayload(values.toHashMap()), level.toInt())
        return warnIfRejected(result, "logSignal")
    }

    /**
     * Surfaces a `false` returned by a native logging call, and passes it
     * through unchanged.
     *
     * The bridge's boolean means "the SDK accepted this for delivery", never
     * "the collector received it" — nothing on the device knows the latter. But
     * the *accepted* half was itself invisible: a `false` propagated to JS as a
     * bare return value that the wrapper's callers almost never inspect, with
     * nothing in logcat. Callers reporting "the event never arrived" had no way
     * to tell a rejected call from a delivery problem. One line at warn level
     * distinguishes them.
     *
     * Deliberately does not change the return value or throw: an analytics
     * bridge must not turn a rejected event into an app-visible failure.
     *
     * @param result The value the native call returned.
     * @param api    Name of the bridge method, for the log line.
     * @param detail Optional extra identifier, e.g. an event name.
     * @return [result], unchanged.
     */
    private fun warnIfRejected(result: Boolean, api: String, detail: String? = null): Boolean {
        if (!result) {
            val suffix = if (detail != null) " ($detail)" else ""
            Log.w(
                TAG,
                "[bridge] $api$suffix: the Connect SDK did not accept the event; nothing was queued " +
                    "for delivery. Check that the SDK is enabled and the payload is valid."
            )
        }
        return result
    }

    /**
     * Logs a user identity so device activity can be associated with a known
     * Connect contact. Wraps [Connect.logIdentificationEvent].
     *
     * Returns a [Promise] to match the cross-platform spec — the iOS identity
     * API is main-actor isolated and async. The native call is synchronous and
     * returns false (emitting no signal) when either identifier is blank, so no
     * extra guard is needed here.
     *
     * A `"url"` entry in [additionalParameters] is routed to the SDK's explicit
     * `url` parameter so the JS surface matches iOS, where `url` rides inside the
     * parameter map. When absent, the SDK's own default URL applies.
     *
     * @param identifierName Identifier name, e.g. "Email".
     * @param identifierValue Identifier value, e.g. "user@example.com".
     * @param signalType Optional signal type; defaults to "loggedIn" when omitted.
     * @param additionalParameters Optional extra key/value pairs merged into the
     *   signal. Defaults, only when null (omitted), to the method attribute the
     *   resolved signal type requires — `{ "loginMethod": "email" }` for
     *   `loggedIn`, `{ "registrationMethod": "email" }` otherwise (see
     *   [defaultIdentityParameters]). An explicit map — including an empty one
     *   — is used as-is.
     * @return A promise resolving to true if the signal was queued, false otherwise.
     */
    override fun logIdentity(
        identifierName: String,
        identifierValue: String,
        signalType: String?,
        additionalParameters: Map<String, String>?
    ): Promise<Boolean> {
        val resolvedSignalType = signalType ?: "loggedIn"
        val params = additionalParameters ?: defaultIdentityParameters(resolvedSignalType)
        val result = params["url"]?.let { url ->
            Connect.logIdentificationEvent(
                identifierName,
                identifierValue,
                url,
                resolvedSignalType,
                params - "url"
            )
        } ?: Connect.logIdentificationEvent(
            identifierName = identifierName,
            identifierValue = identifierValue,
            signalType = resolvedSignalType,
            additionalParameters = params
        )
        // An identity signal that the SDK accepts can still be rejected
        // downstream by schema validation — a mismatched method attribute has
        // cost a customer 22 signals while every call reported success. The
        // bridge cannot see that; it can at least report the half it does see.
        return Promise.resolved(warnIfRejected(result, "logIdentity", resolvedSignalType))
    }

    /**
     * Logs an exception event with the specified message and stack information.
     *
     * @param message    The message associated with the exception.
     * @param stackInfo  The stack information associated with the exception.
     * @param unhandled  Indicates whether the exception is unhandled.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logExceptionEvent(message: String, stackInfo: String, unhandled: Boolean): Boolean {
        val result = Connect.logExceptionEvent("React Plugin", message, stackInfo, unhandled)
        return result
    }

    /**
     * Logs the current location.
     *
     * @return True if the operation was successful, false otherwise.
     */
    override fun logLocation(): Boolean {
        val result = logGeolocation(ConnectMonitoringLevel.INFO.value)
        return result
    }

    /**
     * Logs the current location with the specified latitude and longitude.
     *
     * @param latitude  The latitude of the location.
     * @param longitude The longitude of the location.
     * @param level     Set a custom log level to the event. This will override the configured log level for that event.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logLocationWithLatitudeLongitude(
        latitude: Double,
        longitude: Double,
        level: Double
    ): Boolean {
        val result = logLocationUpdateEventWithLatitude(latitude, longitude, level.toInt())
        return result
    }

    /**
     * Log click events on react native control.
     *
     * The view lookup and the SDK call both run on the main looper — see
     * [withResolvedView].
     *
     * @param target    Target id of the control.
     * @param controlId Accessibility ID(virtual id).
     * @return True if the event was handed to the main looper, false without a
     *   React context. It cannot report whether the view resolved.
     */
    override fun logClickEvent(target: Double, controlId: String): Boolean {
        return withResolvedView(target.toInt(), "logClickEvent") { view, activity ->
            // A tap may close a modal: send its waiting layout before it can.
            modalLayouts.onTap(view)
            if (view is EditText) {
                addFocusAndRegister(view, activity)
            } else if (TextUtils.isEmpty(controlId)) {
                logEvent(view, "click")
            } else {
                logEvent(view, "click", controlId)
            }
        }
    }

    /**
     * Log click events on react native control.
     *
     * @param target    Target id of the control.
     * @return True if the event was handed to the main looper, false without a
     *   React context. It cannot report whether the view resolved.
     */
    fun logClickEvent(target: Double): Boolean {
        return withResolvedView(target.toInt(), "logClickEvent") { view, activity ->
            // A tap may close a modal: send its waiting layout before it can.
            modalLayouts.onTap(view)
            if (view is EditText) {
                addFocusAndRegister(view, activity)
            } else {
                logEvent(view, "click")
            }
        }
    }

    /**
     * Log EditText change event.
     *
     * @param target    A valid native View Id for lookup.
     * @param controlId Accessibility ID(virtual id).
     * @param text      The input string.
     * @return True if the event was handed to the main looper, false without a
     *   React context. It cannot report whether the view resolved.
     */
    override fun logTextChangeEvent(target: Double, controlId: String, text: Variant_NullType_String?): Boolean {
        return withResolvedView(target.toInt(), "logTextChangeEvent") { view, activity ->
            if (view is EditText && view.onFocusChangeListener == null) {
                logEvent(view, TLF_ON_FOCUS_CHANGE_IN, controlId)
                addFocusAndRegister(view, activity)
            }
        }
    }

    /**
     * Resolves the native view behind a React tag and hands it to [block], with
     * the lookup and the block both running on the main looper.
     *
     * Nitro calls arrive on the JS thread, and Fabric's `resolveView` must run
     * on the UI thread. The bridge used to resolve first and post second, so
     * every tap logged `AssertionException: Expected to run on UI thread!` in
     * debug builds. That assertion is soft — the view still came back — but
     * the lookup was reading the mounting layer's view map while the UI thread
     * mutates it.
     *
     * The whole block is guarded, not just the lookup. `getView` throws when
     * the view was unmounted between the tap and this post running, and an
     * exception escaping a posted block is uncaught on the main thread — a
     * crash, where the old off-thread lookup only returned false.
     *
     * @param viewTag React tag of the touched view.
     * @param api     Name of the bridge method, for the log line.
     * @param block   Work to do with the resolved view and current activity;
     *   skipped when either is unavailable.
     * @return False without a React context, true once the work is posted.
     */
    private fun withResolvedView(
        viewTag: Int,
        api: String,
        onSkipped: () -> Unit = {},
        block: (View, Activity) -> Unit
    ): Boolean {
        val ctx = applicationContext ?: return false
        runOnMain {
            try {
                val view = UIManagerHelper.getUIManagerForReactTag(ctx, viewTag)
                    ?.resolveView(viewTag)
                val activity = getCurrentActivity()
                if (view == null || activity == null) {
                    onSkipped()
                } else {
                    block(view, activity)
                }
            } catch (e: Exception) {
                Log.v(TAG, "$api error: ${e.message}", e)
                onSkipped()
            }
        }
        return true
    }

    /**
     * Whether the bridge may touch capture at all.
     *
     * `disable()` reaches `Tealeaf.disable()`, which unregisters the activity
     * lifecycle callbacks and clears the enabled flag — enough on iOS, where
     * `<Connect>` only advances the current screen name. On Android the same
     * component also drives capture explicitly on every navigation
     * (`logScreenViewPageName` + `logScreenLayout`), and those paths used to run
     * regardless of the flag: `setCurrentScreenName` called through to
     * `Tealeaf.resumeTealeaf`, which resumes logging, and `logScreenLayout`
     * captured a full layout. The net effect was that `disable()` silenced
     * capture on iOS but not on Android, for an app doing nothing unusual.
     *
     * Checked here rather than in JS so every caller is covered, including apps
     * that call the bridge methods directly.
     */
    private fun isCaptureAllowed(): Boolean = Connect.isEnabled()

    // The route `<Connect>` last navigated to, so the bridge can post its
    // UNLOAD when the next one is entered.
    private val routeLock = Any()
    private var currentRoute: String? = null

    @Volatile
    private var screenOnDisplay: String? = null

    /**
     * Requests that the framework save the current application page name.
     *
     * Sets the name and nothing else, which is what the name promises and what
     * iOS has always done — `TLFApplicationHelper.setCurrentScreenName:` just
     * assigns `TLFScreenViewManager`'s current screen view name.
     *
     * `<Connect>` calls this on every touch: `onStartShouldSetResponderCapture`
     * needs the name current so the click that follows is attributed to the
     * right screen. It therefore has to be cheap, and on Android it was not. It
     * used to be `Connect.resumeConnect` → `Tealeaf.resumeTealeaf`, which does
     * four things at once: sets the name, emits a screenview LOAD, re-arms
     * capture, and **captures a full screen layout**. Only the first is wanted
     * here. The layout put a message of tens to hundreds of KB on the wire per
     * tap on Android, where the same call on iOS sends nothing.
     *
     * That volume is not merely wasteful. EOCore's disk cache holds at most
     * `MaxNumberOfFilesToCache` (5) chunks between post cycles and silently
     * discards the rest while posting is healthy, so a tap-heavy screen loses
     * whole batches: in a customer session, a `DeliveryOptionsScreen` LOAD and
     * the first 8 s of capture on it went missing that way.
     *
     * Dropping the re-arm with it is safe, and was verified on-device rather
     * than assumed: `logScreenLayout` below still calls `resumeConnect` on
     * every navigation and on first paint, which arms capture before any touch
     * can reach this method. Measured on the bare-workflow sample, twelve taps
     * on one screen went from 21 layout messages (586 KB) to 4 (67 KB) with all
     * twelve clicks still captured.
     *
     * Screenview and layout belong to the navigation path, which goes through
     * `logScreenLayout` below and is unchanged.
     *
     * @param logicalPageName The logical page name to be set.
     * @return True if the operation was successful, false otherwise.
     */
    override fun setCurrentScreenName(logicalPageName: String): Boolean {
        if (logicalPageName.isNotBlank()) screenOnDisplay = logicalPageName
        // Nothing should advance capture state while disabled. Cheaper than it
        // was — this no longer captures a layout — but still the wrong thing to
        // do behind a `disable()`.
        if (!isCaptureAllowed()) return false
        // Guarded because of where this runs, not because the call is expected to
        // fail: `<Connect>` invokes it from `onStartShouldSetResponderCapture`, so
        // this is the one bridge method on the per-touch path. An exception out of
        // the SDK here would surface inside React's responder negotiation on every
        // tap, taking touch handling down with it. Report the failure instead — the
        // click that follows is then attributed to the previous screen, which is
        // wrong but survivable.
        return try {
            Connect.setCurrentLogicalPageName(logicalPageName)
            true
        } catch (e: Exception) {
            Log.v(TAG, "setCurrentScreenName error: ${e.message}")
            false
        }
    }

    /**
     * Requests that the framework logs an screen load event.
     *
     * @param logicalPageName The logical page name to be set.
     * @param referrer        The referrer for the screen view.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logScreenViewContextLoad(logicalPageName: Variant_NullType_String?, referrer: Variant_NullType_String?): Boolean {
        // Emits a screenview message; nothing should reach the queue while disabled.
        if (!isCaptureAllowed()) return false
        // No activity means nothing to log a screenview against. This used to be
        // a force-unwrap, which turned a backgrounded or not-yet-attached activity
        // into a crash; the sample now calls this method directly, so the path is
        // easy to reach from JS.
        val activity = getCurrentActivity() ?: return false
        // A null name is refused, as on iOS. It used to be stringified, so a
        // screen named "null" reached analytics (CA-161120).
        val pageName = logicalPageName?.asSecondOrNull() ?: return false
        return logScreenview(activity, pageName, ConnectScreenviewType.LOAD, referrer?.asSecondOrNull())
    }

    /**
     * Requests that the framework logs an screen unload event.
     *
     * @param logicalPageName The logical page name to be set.
     * @param referrer        The referrer for the screen view.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logScreenViewContextUnload(logicalPageName: Variant_NullType_String?, referrer: Variant_NullType_String?): Boolean {
        // Emits a screenview message; nothing should reach the queue while disabled.
        if (!isCaptureAllowed()) return false
        // No activity means nothing to log a screenview against. This used to be
        // a force-unwrap, which turned a backgrounded or not-yet-attached activity
        // into a crash; the sample now calls this method directly, so the path is
        // easy to reach from JS.
        val activity = getCurrentActivity() ?: return false
        // A null name is refused, as on iOS. It used to be stringified, so a
        // screen named "null" reached analytics (CA-161120).
        val pageName = logicalPageName?.asSecondOrNull() ?: return false
        return logScreenview(activity, pageName, ConnectScreenviewType.UNLOAD, referrer?.asSecondOrNull())
    }

    /**
     * Log Current Screen Layout using native side background thread.
     *
     * @param name  Page name or title e.g. "Login View Controller"; Must not be empty.
     * @param delay The delay in milliseconds before logging the event. A negative
     *              value means "use the `CaptureLayoutDelay` configured for this
     *              screen", which is what the JS wrapper sends when the caller
     *              names no delay.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logScreenLayout(name: String, delay: Double): Boolean {
        // The wrapper calls this on every Android navigation.
        if (!isCaptureAllowed()) return false
        // Resume explicitly rather than via `setCurrentScreenName`, which now only
        // sets the name. Navigation is where resuming belongs: `resumeTealeaf`
        // re-enables capture for the screen being entered (`_isCaptureScreenContentsEnabled`)
        // after a `pauseTealeaf`, honouring the screen's layout config. Calling it
        // here keeps this path byte-identical to what it did before that split.
        //
        // The result is advisory on purpose: a false means the resume did not take,
        // which is not a reason to skip the screenview and layout that follow — they
        // are what the caller asked for. Treating it as fatal would suppress capture
        // in cases that capture fine today.
        logRouteScreenviews(getCurrentActivity(), name)
        var result = false
        // The layout capture below needs a real activity: it used to go through
        // Objects.requireNonNull, which threw when the activity had gone away
        // between the check above and here. Skip the capture instead and report
        // false — this runs on every Android navigation, so a throw here is a
        // crash on an ordinary screen change.
        val activity = getCurrentActivity()
        if (activity != null && Connect.canCaptureUserEvents(null, name)) {
            result = logAutomaticScreenLayout(
                activity,
                name,
                resolveCaptureLayoutDelayMs(name, delay)
            )
        }
        return result
    }

    /**
     * Resumes capture for [name], first posting an UNLOAD of the route left
     * when [name] is a different route (CA-161120). Nothing else here is the
     * bridge's: the LOAD and its referrer stay the SDK's.
     *
     * The UNLOAD names the route left as its own referrer, as iOS does. That
     * also makes the SDK name it as the referrer of the LOAD `resumeConnect`
     * posts next: the SDK takes a missing referrer from the last referrer it
     * was given (`Logger.logScreenview`), and an UNLOAD sets that even when the
     * queue refuses it. Before, the last referrer was whatever the app last
     * passed to `logScreenViewContextLoad`, so every route carried it. Connect
     * Android SDKs with the native fix name the screen on display instead,
     * which is the same route.
     *
     * Only routes count: a direct screen view is the app's own call. With no
     * activity no UNLOAD can be posted (the four-argument overload needs one),
     * but the route is still recorded.
     */
    private fun logRouteScreenviews(activity: Activity?, name: String) {
        val left: String?
        synchronized(routeLock) {
            left = currentRoute.takeIf { it != name }
            currentRoute = name
        }
        if (activity != null && left != null) {
            logScreenview(activity, left, ConnectScreenviewType.UNLOAD, left)
        }
        resumeConnect(activity, name, false)
        // The 3-arg overload takes a nullable Activity, so this one is safe to pass
        // through — unlike the 4-arg overload the context methods use.
        logScreenview(activity, name, ConnectScreenviewType.LOAD)
    }

    /** Forgets the route, so nothing navigated before a `disable()` is unloaded after it. */
    private fun forgetRoute() {
        synchronized(routeLock) {
            currentRoute = null
        }
    }

    /**
     * Captures a layout of the screen on display, with no screen view and no
     * resume: what `logScreenLayout` does after its navigation half.
     *
     * The wrapper calls it when the keyboard hides (CA-161119). Android posted
     * a layout only on a route change or a return to the foreground, so what
     * the user typed reached no layout unless one of those followed while the
     * field was on screen.
     */
    override fun captureLayout(name: String, delay: Double): Boolean {
        if (!isCaptureAllowed()) return false
        val activity = getCurrentActivity() ?: return false
        if (!Connect.canCaptureUserEvents(null, name)) return false
        return logAutomaticScreenLayout(activity, name, resolveCaptureLayoutDelayMs(name, delay))
    }

    /**
     * Captures the layout of [activity] as an *automatic* capture — the kind
     * the wrapper triggers itself, on navigation or behind a dialog — rather
     * than a manual `logScreenLayout` API call from the host app.
     *
     * Every wrapper-initiated capture must go through here, because the
     * distinction is what makes the configured `ScreenShot` value reach the
     * native screenshot gate at all:
     *
     * - `Connect`'s four-argument overload hardcodes `manualLog = true`, and
     *   the native gate reads the configured `ScreenShot` only on the
     *   `manualLog = false` branch. Passing a literal `true` for the screenshot
     *   flag — which every wrapper call site used to do — therefore took the
     *   manual branch unconditionally, so `ScreenShot: false` could not be
     *   honoured from config and a full-page image shipped in every layout
     *   message regardless. Hence the five-argument overload, with
     *   `manualLog = false`.
     * - [Connect.canTakeScreenShot] resolves the same merged layout rule the
     *   native automatic path uses (global settings as a baseline, any
     *   per-screen rule applied over them). It is preferred over reading
     *   `ScreenShot` directly because it is `has()`-guarded: a per-screen rule
     *   that omits the key defaults to capturing rather than throwing a
     *   `JSONException`, which higher up is swallowed and costs the whole
     *   layout message. Its first argument may be null while the page name is
     *   non-empty, the same pattern as `canCaptureUserEvents(null, name)`.
     *
     * Note `CaptureScreenshotOn` is not consulted anywhere on Android: its only
     * native reader has no callers, so `ScreenShot` is the one wired-up switch.
     *
     * [activity] is nullable to match the five-argument overload; callers that
     * need a non-null one check or assert before calling.
     */
    private fun logAutomaticScreenLayout(
        activity: Activity?,
        name: String,
        delayMs: Int
    ): Boolean {
        return logScreenLayout(
            activity,
            name,
            delayMs,
            false,
            Connect.canTakeScreenShot(name)
        )
    }

    /**
     * Resolves the capture delay, in milliseconds, to apply for [name].
     *
     * A non-negative [delay] is the caller's explicit choice and passes
     * straight through. A negative one defers to `CaptureLayoutDelay` in the
     * layout config, which is what makes that setting reach the React Native
     * wrapper at all — the wrapper used to hardcode 0 here, so the capture
     * fired at the start of the screen transition and the configured value
     * was inert.
     *
     * [Connect.getLayoutInfo] returns the merged rule for the screen: the
     * global settings as a baseline with any per-screen rule applied over
     * them, so this picks up either without re-implementing the precedence.
     * It reads the config off disk, so a malformed or absent block falls back
     * to [DEFAULT_CAPTURE_LAYOUT_DELAY_MS] rather than propagating a throw
     * into a logging call.
     */
    internal fun resolveCaptureLayoutDelayMs(name: String, delay: Double): Int {
        if (delay >= 0) {
            return delay.toInt()
        }
        return try {
            Connect.getLayoutInfo(name)
                ?.optInt(CAPTURE_LAYOUT_DELAY_KEY, DEFAULT_CAPTURE_LAYOUT_DELAY_MS)
                ?.coerceAtLeast(0)
                ?: DEFAULT_CAPTURE_LAYOUT_DELAY_MS
        } catch (e: Exception) {
            Log.w(TAG, "Could not read $CAPTURE_LAYOUT_DELAY_KEY for \"$name\"; using ${DEFAULT_CAPTURE_LAYOUT_DELAY_MS}ms.", e)
            DEFAULT_CAPTURE_LAYOUT_DELAY_MS
        }
    }

    /**
     * Logs a dialog show event with the specified dialog information.
     *
     * @param dialogId    Unique identifier for the dialog.
     * @param dialogTitle The title of the dialog.
     * @param dialogType  The type of dialog (alert, custom, modal).
     * @return True if the operation was successful, false otherwise.
     */
    override fun logDialogShowEvent(dialogId: String, dialogTitle: String, dialogType: String): Boolean {
        var result: Boolean

        try {
            // Your existing logging code...
            val values = HashMap<String?, String?>()
            values["dialogId"] = dialogId
            values["dialogTitle"] = dialogTitle
            values["dialogType"] = dialogType
            values["eventType"] = "dialog_show"
            values["timestamp"] = System.currentTimeMillis().toString()

            // For Alert dialogs, use delayed capture to ensure dialog is rendered
            if (dialogType == "alert") {
                // Schedule delayed capture to allow dialog to render
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        val dialog = findMostRecentDialog()
                        if (dialog != null) {
                            val activity = getCurrentActivity()
                            if (activity != null) {
                                Connect.logDialogLayout(activity, dialog)
//                                Tealeaf.logScreenLayoutSetOnShowListener(activity, dialog, dialogId, true)
                                Log.v(TAG, "Delayed screenshot capture successful for dialog: $dialogId")
                            }
                        } else {
                            Log.v(TAG, "Warning: Could not find dialog object for $dialogId after delay")
                            // Fallback to regular screen layout capture
                            logAutomaticScreenLayout(Objects.requireNonNull<Activity?>(getCurrentActivity()), dialogTitle, 0)
                        }
                    } catch (e: Exception) {
                        Log.v(TAG, "Error in delayed dialog capture: ${e.message}")
                        // Fallback to regular screen layout capture
                        logAutomaticScreenLayout(Objects.requireNonNull<Activity?>(getCurrentActivity()), dialogTitle, 0)
                    }
                }, DIALOG_CAPTURE_DELAY_MS) // Use configurable delay

                // Return true immediately since we're handling capture asynchronously
                result = true
            } else {
                // For non-alert dialogs, try immediate capture first
                val dialog = findMostRecentDialog()
                if (dialog != null) {
                    val activity = getCurrentActivity()
                    if (activity != null) {
                        Connect.logDialogLayout(activity, dialog)
                        return true
                    } else {
                        result = false
                    }
                } else {
                    // Default fallback
                    result = logAutomaticScreenLayout(Objects.requireNonNull<Activity?>(getCurrentActivity()), dialogTitle, 300)
                }
            }
        } catch (e: Exception) {
            Log.v(TAG, "Error logging dialog show event: ${e.message}")
            result = false
        }
        return result
    }

    private fun findMostRecentDialog(): Dialog? {
        val activity = getCurrentActivity() ?: return null

        // Check fragments first
        val fragmentDialog = findDialogFromFragments(activity)
        if (fragmentDialog != null) return fragmentDialog

        // Check window manager for Alert dialogs with retry logic
        return findLatestDialogFromWindowManager(activity)
    }

    private fun findDialogFromFragments(activity: Activity): Dialog? {
        try {
            // Check support fragments first (more common in modern apps)
            if (activity is androidx.fragment.app.FragmentActivity) {
                val supportFm = activity.supportFragmentManager
                for (frag in supportFm.fragments) {
                    if (frag is androidx.fragment.app.DialogFragment) {
                        val dialog = frag.dialog
                        if (dialog != null && dialog.isShowing) {
                            return dialog
                        }
                    }
                }
            }

            // Check legacy fragments
            // Note: fm.fragments is only available in API 26+, so we'll skip this for older versions
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val fm = activity.fragmentManager
                if (fm != null) {
                    for (frag in fm.fragments) {
                        if (frag is DialogFragment) {
                            val dialog = frag.dialog
                            if (dialog != null && dialog.isShowing) {
                                return dialog
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.v(TAG, "Error checking fragments: ${e.message}")
        }
        return null
    }

    private fun findLatestDialogFromWindowManager(activity: Activity): Dialog? {
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wmgInstance = wmgClass.getMethod("getInstance").invoke(null)

            val viewsField = wmgClass.getDeclaredField("mViews")
            viewsField.isAccessible = true
            val views = viewsField.get(wmgInstance) as ArrayList<View>

            val paramsField = wmgClass.getDeclaredField("mParams")
            paramsField.isAccessible = true
            val params = paramsField.get(wmgInstance) as ArrayList<WindowManager.LayoutParams>

            // Find the most recent dialog window (last in the list)
            for (i in views.indices.reversed()) {
                val view = views[i]
                val param = params[i]

                if (isDialogWindow(param)) {
                    // Try to get dialog from view context
                    var context = view.context
                    while (context is ContextWrapper) {
                        if (context is Dialog && context.isShowing) {
                            Log.v(TAG, "Found dialog in WindowManager: ${context.javaClass.simpleName}")
                            return context
                        }
                        context = context.baseContext
                    }

                    // Additional check: look for AlertDialog specifically
                    if (view.javaClass.name.contains("AlertController")) {
                        Log.v(TAG, "Found AlertController view, attempting to get dialog")
                        // Try to find the dialog through the view's parent or other means
                        val parent = view.parent
                        if (parent is View) {
                            var parentContext = parent.context
                            while (parentContext is ContextWrapper) {
                                if (parentContext is Dialog && parentContext.isShowing) {
                                    Log.v(TAG, "Found AlertDialog through parent context")
                                    return parentContext
                                }
                                parentContext = parentContext.baseContext
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.v(TAG, "Error accessing WindowManager: ${e.message}")
        }
        return null
    }

    private fun isDialogWindow(params: WindowManager.LayoutParams): Boolean {
        return params.type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
                params.type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL ||
                (params.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) != 0
    }

    /**
     * Logs a dialog dismiss event with the specified dialog information.
     *
     * @param dialogId      Unique identifier for the dialog.
     * @param dismissReason The reason for dismissing the dialog.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logDialogDismissEvent(dialogId: String, dismissReason: String): Boolean {
        var result = false
        try {
            val values = HashMap<String?, String?>()
            values["dialogId"] = dialogId
            values["dismissReason"] = dismissReason
            values["eventType"] = "dialog_dismiss"
            values["timestamp"] = System.currentTimeMillis().toString()

            result =
                Connect.logCustomEvent("DialogDismissEvent", values, ConnectMonitoringLevel.INFO.value)
        } catch (e: Exception) {
            Log.v(TAG, "Error logging dialog dismiss event: ${e.message}")
            result = false
        }
        return result
    }

    /**
     * Logs a dialog button click event with the specified button information.
     *
     * @param dialogId    Unique identifier for the dialog.
     * @param buttonText  The text of the clicked button.
     * @param buttonIndex The index of the clicked button.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logDialogButtonClickEvent(dialogId: String, buttonText: String, buttonIndex: Double): Boolean {
        var result: Boolean

        try {
            val values = HashMap<String?, String?>()
            values["dialogId"] = dialogId
            values["buttonText"] = buttonText
            values["buttonIndex"] = buttonIndex.toInt().toString()
            values["eventType"] = "dialog_button_click"
            values["timestamp"] = System.currentTimeMillis().toString()

            result = Connect.logCustomEvent("DialogButtonClickEvent", values, ConnectMonitoringLevel.INFO.value)

            // TODO:  JS pass button id
            // Simple approach: find the most recently shown dialog
//            val dialog = findMostRecentDialog()
//            if (dialog != null) {
//                val activity = getCurrentActivity()
//                if (activity != null) {
//                    val view = when (dialog) {
//                        is AlertDialog -> dialog.getButton(id)
//                        is androidx.appcompat.app.AlertDialog -> dialog.getButton(id)
//                        else -> null
//                    }
//
//                    if (view == null) {
//                        return false
//                    }
//
//                    Connect.logDialogEvent(dialog, 1)
//                }
//            }
        } catch (e: Exception) {
            Log.v(TAG, "Error logging dialog button click event: ${e.message}")
            result = false
        }
        return result
    }

    /**
     * Logs a custom dialog event with the specified event information.
     *
     * @param dialogId   Unique identifier for the dialog.
     * @param eventName  The name of the custom event.
     * @param values     A map of values associated with the event.
     * @return True if the operation was successful, false otherwise.
     */
    override fun logDialogCustomEvent(
        dialogId: String,
        eventName: String,
        values: Map<String, Variant_Boolean_String_Double>
    ): Boolean {
        var result = false
        try {
            val eventValues = HashMap<String?, String?>()
            eventValues["dialogId"] = dialogId
            eventValues["customEventName"] = eventName
            eventValues["eventType"] = "dialog_custom_event"
            eventValues["timestamp"] = System.currentTimeMillis().toString()

            // Add the custom values
            for (key in values.keys) {
                val value = values[key]
                if (value != null) {
                    eventValues[key] = variantToString(value)
                }
            }

            result =
                Connect.logCustomEvent("DialogCustomEvent", eventValues, ConnectMonitoringLevel.INFO.value)
        } catch (e: Exception) {
            Log.v(TAG, "Error logging dialog custom event: ${e.message}")
            result = false
        }
        return result
    }

    /**
     * Lays out the dialog of the React Native `<Modal>` whose native host view
     * is [viewTag]. The JS side calls it from every `<Modal>`'s `onShow`.
     *
     * A `<Modal>` is a dialog window of its own, outside the activity's view
     * tree, so the screen capture never laid it out. When to lay
     * it out is [ModalLayoutCapture]'s; each layout goes through
     * [DialogLayout.log], as `Connect.logDialogLayout` would, named after the
     * current screen, with no screen view of its own.
     *
     * `logScreenLayoutSetOnShowListener` is not used: it replaces the dialog's
     * `OnShowListener`, which is how React Native delivers `onShow` to JS.
     *
     * @param viewTag React tag of the modal's host view (`ReactModalHostView`).
     * @return False while the SDK is disabled or without a React context; true
     *   once the lookup was handed to the main looper. A tag that does not
     *   resolve to a showing modal is skipped there, and logged.
     */
    override fun logModalLayout(viewTag: Double): Boolean {
        if (!isCaptureAllowed()) return false
        return withResolvedView(viewTag.toInt(), "logModalLayout") { view, activity ->
            val dialog = (view as? ReactModalHostView)?.dialog
            if (dialog == null) {
                Log.v(TAG, "logModalLayout: tag ${viewTag.toInt()} is not a shown modal (${view.javaClass.simpleName})")
            } else {
                modalLayouts.track(activity, dialog)
            }
        }
    }

    /**
     * Called by the JS `<Modal>` wrapper before the modal whose host view is
     * [viewTag] closes: sends its layout still waiting, and resolves once every
     * layout of the modal has been taken, so the close can wait for it. Once
     * dismissed, a dialog can no longer be laid out. Every close of a React
     * Native modal, the back button's included, goes through JS.
     *
     * @return Resolves true when the close waited for a layout; false when
     *   nothing was waiting, the SDK is disabled, there is no React context, or
     *   the tag is not a tracked modal.
     */
    override fun flushModalLayout(viewTag: Double): Promise<Boolean> {
        if (!isCaptureAllowed()) return Promise.resolved(false)
        val promise = Promise<Boolean>()
        val handed = withResolvedView(
            viewTag.toInt(),
            "flushModalLayout",
            onSkipped = { promise.resolve(false) },
        ) { view, _ ->
            val decor = (view as? ReactModalHostView)?.dialog?.window?.decorView
            if (decor == null) {
                promise.resolve(false)
            } else {
                modalLayouts.flush(decor) { waited -> promise.resolve(waited) }
            }
        }
        if (!handed) promise.resolve(false)
        return promise
    }

    /**
     * When to lay out each `<Modal>` [logModalLayout] was told about. Touched on
     * the main looper only.
     */
    private val modalLayouts = ModalLayoutCapture(
        settleDelayMs = {
            resolveCaptureLayoutDelayMs(Connect.getCurrentLogicalPageName(), -1.0).toLong()
        },
        captureAllowed = {
            isCaptureAllowed() && Connect.canCaptureUserEvents(null, Connect.getCurrentLogicalPageName())
        },
        logLayout = { activity, dialog, onDone -> DialogLayout.log(activity, dialog, onDone) },
    )

    /**
     * Unwraps a Nitro variant to the underlying JS value it carries — a
     * [Boolean], [String], or [Double].
     *
     * The generated `Variant_*` type is a sealed **data** class, so calling
     * `toString()` on the variant itself yields the case wrapper
     * (`"Second(value=pro)"`) instead of the value (`"pro"`). Every conversion
     * that reads a variant must unwrap it first. Mirrors the iOS bridge's
     * `ConnectRNParsing.convertVariantToAny`, keeping emitted payloads
     * identical across platforms.
     *
     * @param value The variant to unwrap.
     * @return The wrapped Boolean, String, or Double.
     */
    private fun unwrapVariant(value: Variant_Boolean_String_Double): Any =
        value.match(first = { it }, second = { it }, third = { it })

    /**
     * Unwraps a Nitro variant (see [unwrapVariant]) and renders it as a string,
     * for the SDK entry points that take `HashMap<String, String>` payloads.
     *
     * Booleans render as `"true"`/`"false"`, strings pass through unchanged,
     * and numbers go through [formatJsNumber] so they read the way the same
     * JS value reads on iOS.
     *
     * @param value The variant to stringify.
     * @return The wrapped value's string form.
     */
    private fun variantToString(value: Variant_Boolean_String_Double): String =
        when (val unwrapped = unwrapVariant(value)) {
            is Double -> formatJsNumber(unwrapped)
            else -> unwrapped.toString()
        }

    /**
     * Renders a JS number the way JS itself — and therefore the iOS bridge —
     * renders it: `2` stays `"2"`, `2.5` stays `"2.5"`.
     *
     * Every JS number crosses Nitro as a [Double], so a JS `2` arrives as
     * `2.0`, and Kotlin's [Double.toString] spells that `"2.0"`. iOS hands the
     * same value to the SDK as a native number, which `NSJSONSerialization`
     * writes as `2`. The result was a cross-platform payload split on any
     * whole number — `"seats": "2.0"` on Android against `"seats": 2` on iOS —
     * which breaks dashboards and Composer rules that compare the two.
     * Dropping the trailing `.0` closes the *textual* half of that gap.
     *
     * It does not close the *type* half on the custom-event path: the SDK's
     * `logCustomEvent` chain is typed `HashMap<String, String>` end to end, so
     * an Android custom-event number is a JSON string (`"2"`) where iOS sends a
     * JSON number (`2`). Only `logSignal` carries native types on Android, and
     * that path deliberately does not come through here — see [toSignalPayload].
     *
     * Integral values are rendered through [Long] only below 2^53, which spans
     * every integer JS itself represents exactly; beyond that the [Double] form
     * is kept rather than inventing digits a `Long` round-trip would imply.
     * Non-finite values keep Kotlin's spelling (`"NaN"`, `"Infinity"`) — there
     * is no JSON representation to match, and stringifying is strictly safer
     * than throwing out of an analytics call.
     *
     * @param value The number to render.
     * @return Its string form, without a trailing `.0` for whole numbers.
     */
    internal fun formatJsNumber(value: Double): String {
        if (!value.isFinite()) {
            return value.toString()
        }
        if (value == Math.floor(value) && Math.abs(value) < 9007199254740992.0) {
            return value.toLong().toString()
        }
        return value.toString()
    }

    /**
     * Converts a map of Variant_Boolean_String_Double to a HashMap<String?, String?>.
     *
     * Values are unwrapped before stringifying (see [variantToString]).
     *
     * @param values The map to be converted.
     * @return A HashMap<String?, String?> representation of the input map which library can use.
     */
    // internal (not private) so the unit tests in src/test can exercise it.
    internal fun convertToMap(values: Map<String, Variant_Boolean_String_Double>): HashMap<String?, String?> {
        val map = HashMap<String?, String?>()
        for (key in values.keys) {
            val value = values[key]
            if (value != null) {
                map[key] = variantToString(value)
            }
        }
        return map
    }

    /**
     * Converts an [AnyMap]-derived map into the payload `Connect.logSignal`
     * expects, rebuilding nested structures as [JSONObject] / [JSONArray].
     *
     * The rebuild is mandatory, not cosmetic. The SDK serializes the signal
     * through EOCore's `JsonUtil.getHashValues`, which walks the top-level
     * entries and accumulates only `String`, `Boolean`, `Number` (from Connect
     * Android 11.0.24-beta), `JSONObject`, `JSONArray` and `ByteArray` —
     * anything else is **silently dropped**. So a nested `Map`/`List` handed
     * over as-is would vanish from the emitted signal without any error.
     * Converting here is what makes nested payloads survive the wire.
     *
     * `null` becomes [JSONObject.NULL] rather than a Kotlin `null`, which
     * `org.json` requires for an explicit JSON `null`.
     *
     * Version boundary — **top-level** numbers. `getHashValues` gained a
     * `Number` branch in Connect Android 11.0.24-beta and accumulates the boxed
     * value as-is, so a top-level number now reaches the wire. On earlier builds
     * its `instanceof` ladder had no such branch, the entry was skipped with no
     * error, and nothing here could rescue it. Numbers nested inside an object
     * or array were never affected — the enclosing [JSONObject]/[JSONArray] is
     * built here, so `org.json` serializes them normally — and iOS has always
     * carried top-level numbers. Both sides of the boundary sit below the
     * `[11.1.16-beta, 12.0.0)` range this bridge accepts, so every supported
     * version carries a top-level number; nesting a number stays portable.
     *
     * A [JSONException] aborts the whole payload rather than escaping to the
     * caller. Non-finite numbers are the case that raises it: `org.json`
     * rejects them, and [toJsonValue] raises them explicitly so a top-level one
     * behaves like a nested one. Either way a JS `Infinity` or `NaN` would
     * otherwise throw straight out of `logSignal` and take the host app's call
     * site down — unacceptable for an analytics SDK, and a behaviour change
     * from the scalar-only bridge, which could not throw. Dropping the whole
     * payload also matches iOS, where a single non-finite value fails
     * `isValidJSONObject:` and the `signal` key is omitted entirely.
     *
     * @param values The map from [AnyMap.toHashMap].
     * @return A HashMap the SDK's signal serializer can consume, or an empty
     *   map if the payload could not be represented as JSON.
     */
    // internal (not private) so the unit tests in src/test can exercise it.
    internal fun toSignalPayload(values: Map<String, Any?>): java.util.HashMap<String?, Any?> {
        val map = HashMap<String?, Any?>(values.size)
        try {
            for ((key, value) in values) {
                map[key] = toJsonValue(value)
            }
        } catch (e: JSONException) {
            Log.w(TAG, "[bridge] logSignal payload is not representable as JSON — dropping it: ${e.message}")
            return HashMap()
        }
        return map
    }

    /**
     * Recursive helper for [toSignalPayload]. Maps Kotlin containers onto their
     * `org.json` equivalents and leaves scalars alone.
     *
     * Nitro's JNI layer converts the whole tree to plain Java types before it
     * reaches Kotlin — a JS object becomes a `HashMap`, a JS array an
     * `ArrayList`, and scalars become `Double` / `Boolean` / `Long` / `String`
     * — so there are no `AnyValue` wrappers left to unwrap here. [List] is
     * therefore the branch a JS array actually takes; [Array] is handled too,
     * to guard against a future Nitro representation change.
     *
     * @param value A value from an [AnyMap]-derived container.
     * @return The `org.json`-compatible equivalent.
     */
    private fun toJsonValue(value: Any?): Any =
        when (value) {
            null -> JSONObject.NULL
            is Map<*, *> -> JSONObject().apply {
                for ((nestedKey, nestedValue) in value) {
                    put(nestedKey.toString(), toJsonValue(nestedValue))
                }
            }
            is Array<*> -> JSONArray().apply {
                for (element in value) put(toJsonValue(element))
            }
            is List<*> -> JSONArray().apply {
                for (element in value) put(toJsonValue(element))
            }
            // Checked here rather than left to `org.json`. A non-finite number
            // nested in an object or array is rejected by that container's
            // `put`, but a TOP-LEVEL one is only ever handed to `HashMap.put`,
            // which accepts anything — so without this the payload would reach
            // the SDK, and what happened there would depend on the resolved
            // Connect version: before 11.0.24-beta it lost just that one key
            // while the nested case lost everything; from 11.0.24-beta the
            // SDK's own `Number` branch rejects it and drops the whole payload.
            // Raising it here keeps the two cases consistent across the
            // supported range and matches iOS, where one non-finite value fails
            // `isValidJSONObject:` for the entire signal.
            is Double -> if (value.isFinite()) {
                value
            } else {
                throw JSONException("non-finite number: $value")
            }
            else -> value
        }

    /**
     * Gets the current activity from the ReactApplicationContext.
     *
     * @return The current activity or null if not available.
     */
    private fun getCurrentActivity(): android.app.Activity? {
        return applicationContext?.currentActivity
    }

    private val keyboardDecorators: MutableSet<DecoratorOnFocusChangeListener> =
        Collections.newSetFromMap(WeakHashMap())

    /**
     * Add focus listener to handle EditText UI control.
     *
     * @param textView        Input TextView.
     * @param activity        Current activity.
     */
    fun addFocusAndRegister(textView: TextView, activity: Activity) {
        val existing = textView.onFocusChangeListener
        val listener = existing as? DecoratorOnFocusChangeListener
            ?: DecoratorOnFocusChangeListener().also { decorator ->
                existing?.let { decorator.add(it) }
                textView.onFocusChangeListener = decorator
            }
        if (keyboardDecorators.add(listener)) {
            listener.add(OnFocusChangeListener { v: View, hasFocus: Boolean ->
                val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                if (hasFocus) {
                    imm.showSoftInput(v, InputMethodManager.SHOW_FORCED)
                } else {
                    imm.hideSoftInputFromWindow(v.windowToken, 0)
                }
            })
        }

        registerFormField(textView, activity)
    }

//  override fun onWindowFocusChanged(hasFocus: Boolean) {
//    if (!reactContext.hasActiveCatalystInstance()) {
//      logEvent("WindowFocus", "Context is not ready. Skipping onWindowFocusChanged.")
//      return
//    }
//
//    // Handle window focus change
//    if (hasFocus) {
//      logEvent("WindowFocus", "Window gained focus")
//    } else {
//      logEvent("WindowFocus", "Window lost focus")
//    }
//  }

//  override fun onWindowFocusChanged(hasFocus: Boolean) {
//    super.onWindowFocusChanged(hasFocus)
//
//    val reactHost = (application as MainApplication).reactHost
//    if (reactHost != null) {
//      reactHost.onWindowFocusChange(hasFocus)
//    }
//  }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (applicationContext == null) {
//      logEvent("WindowFocus", "Context is not ready. Skipping onWindowFocusChanged.")
            return
        }

        // Handle window focus change
        if (hasFocus) {
//      logEvent("WindowFocus", "Window gained focus")
        } else {
//      logEvent("WindowFocus", "Window lost focus")
        }
    }

    /**
     * Used when host resumes.
     */
    override fun onHostResume() {
        // Initialize Connect library, and hook into activity lifecycle events to help detect if app is in background
        if (applicationContext == null) {
//      logEvent("Lifecycle", "onHostResume skipped: ReactContext is not ready")
            return
        }

        val activity = getCurrentActivity()
        if (activity == null) {
//      logEvent("Lifecycle", "onHostResume skipped: Activity is null")
            return
        }

        if (!startAllowed) {
            // Connect's push service starts the SDK by itself when a push
            // arrives, whatever the app's choice; stop it before it captures.
            if (isEnabled()) Connect.disable()
            return
        }
        if (!isEnabled()) {
            if (getApplication() == null) {
                val app = resolveApplication() ?: return
                init(app)
            }
            // Qualified to bypass the `enable()` override on this class —
            // call the native SDK's `Connect.enable()` directly so the
            // log line "called from JS" doesn't fire on lifecycle wake-ups.
            Connect.enable()
            identifyControlsByTestId()
            resolveApplication()?.let { maybeEnablePushOnMain(it) }
        }
        onResume(activity, null)
        TouchForwarding.install(activity)
    }

    /**
     * Used when host gets paused.
     */
    override fun onHostPause() {
        val activity = getCurrentActivity()
        if (activity == null) {
//      logEvent("Lifecycle", "onHostPause skipped: Activity is null")
            return
        }

        Connect.onPause(activity, null)
    }

    /**
     * Used when host gets destroyed.
     */
    override fun onHostDestroy() {
        val activity = getCurrentActivity()
        if (activity == null) {
//      logEvent("Lifecycle", "onHostDestroy skipped: Activity is null")
            return
        }

        Connect.onDestroy(activity, null)
    }

    companion object {
        const val TAG = "AcousticConnectRN"

        /**
         * Whether the bridge may start the SDK on its own: `Connect.AutoStart`
         * until the app calls `enable()` (true) or `disable()` (false). Kept
         * for the process, so a JS reload or the next resume cannot undo the
         * app's `disable()`. Touched only on the main looper.
         */
        @JvmStatic
        internal var startAllowed: Boolean = BuildConfig.AUTO_START

        /**
         * Native SDK setting naming a control by its String view tag (the
         * `testID`). A literal rather than `Connect.TLF_VIEW_TAG_FOR_ID`, so the
         * bridge still builds against an SDK that predates the constant.
         */
        const val VIEW_TAG_FOR_ID_KEY = "ViewTagForId"

        /** The native SDK module whose configuration holds [VIEW_TAG_FOR_ID_KEY]. */
        const val TEALEAF_MODULE = "Tealeaf"
        const val DIALOG_CAPTURE_DELAY_MS = 500L // Configurable delay for dialog screenshot capture

        /** Key holding the per-screen capture delay, in milliseconds, inside a layout-config rule. */
        const val CAPTURE_LAYOUT_DELAY_KEY = "CaptureLayoutDelay"

        /**
         * Delay applied when the layout config names none. Matches the value the
         * Connect SDK ships in its own `TealeafLayoutConfig.json`.
         */
        const val DEFAULT_CAPTURE_LAYOUT_DELAY_MS = 500

        // Class probed at runtime to detect whether the connect-push-fcm
        // transport artifact was included in the build (i.e. automatic mode,
        // where Connect's own FirebaseMessagingService is the PushReceived
        // sink). Points at the FCM messaging service shipped
        // by the connect-push-fcm artifact.
        private const val CONNECT_PUSH_FCM_PROBE_CLASS =
            "com.acoustic.connect.android.connectmod.push.services.fcm.FCMPushService"

        /**
         * Default `additionalParameters` for an identity signal, matched to the
         * signal type the bridge will actually send.
         *
         * Connect's signal schema requires a *method* attribute on identity
         * signals, and the required key differs per type: `loggedIn` requires
         * `loginMethod`, `accountRegistered` requires `registrationMethod`.
         * Supplying the wrong one fails schema validation and the signal is
         * discarded, while [Connect.logIdentificationEvent] still reports
         * success — so the caller sees nothing wrong. Before this mapping
         * existed the bridge paired its `loggedIn` default with
         * `registrationMethod`, which meant every defaulted identity call was
         * silently dropped.
         *
         * Only consulted when the caller omits `additionalParameters`
         * entirely; an explicitly-provided map is passed through untouched.
         */
        internal fun defaultIdentityParameters(signalType: String): Map<String, String> =
            when (signalType) {
                "loggedIn" -> mapOf("loginMethod" to "email")
                else -> mapOf("registrationMethod" to "email")
            }
    }
}
