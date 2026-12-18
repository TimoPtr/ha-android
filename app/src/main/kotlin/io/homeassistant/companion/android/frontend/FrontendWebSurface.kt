package io.homeassistant.companion.android.frontend

import android.util.Log
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.web.WebContent
import androidx.web.WebFeature
import androidx.web.compose.WebSurface
import androidx.web.compose.WebViewBridge
import io.homeassistant.companion.android.common.data.prefs.NightModeTheme
import io.homeassistant.companion.android.common.util.GestureDirection
import io.homeassistant.companion.android.frontend.gesture.FrontendSwipeListener
import io.homeassistant.companion.android.util.compose.webview.HA_WEBVIEW_TAG
import io.homeassistant.companion.android.util.compose.webview.WebViewLifecycleEffect
import io.homeassistant.companion.android.util.compose.webview.applyWebContentsDebugging
import io.homeassistant.companion.android.util.compose.webview.defaultSettings
import io.homeassistant.companion.android.util.compose.webview.setNightModeTheme
import timber.log.Timber

/**
 * PoC switch to compare both paths on one device:
 * `adb shell setprop log.tag.HAWebSurface ERROR` forces the `AndroidView` path at the next start.
 */
private const val WEB_SURFACE_TAG = "HAWebSurface"

/** A [WebContent] and what the app must remember about its page, because `WebContent` does not expose it. */
internal class FrontendWebContentState(val webContent: WebContent) {
    /** Actions for the page, kept while no view displays it. */
    val actionQueue = WebViewActionQueue()

    /** Last URL the app asked to load, compared by the screen to not reload when a view is recreated. */
    var loadedUrl: String? = null

    /** Whether the settings kept by the [WebContent] were applied. */
    var areSettingsApplied = false

    /** Whether the history listener was registered, which can only be done once per [WebContent]. */
    var isHistoryObserved = false
}

/**
 * Creates the state of a new page, or returns null when the screen must use the `AndroidView` path.
 * The caller owns the [WebContent] and must close it.
 */
internal fun createFrontendWebContentState(): FrontendWebContentState? = try {
    val isSupported = WebFeature.isFeatureSupported(WebFeature.WEB_CONTENT) &&
        WebFeature.isFeatureSupported(WebFeature.WEB_SURFACE)
    val isEnabled = Log.isLoggable(WEB_SURFACE_TAG, Log.INFO)
    Timber.i("WebSurface supported=$isSupported enabled=$isEnabled")
    if (isSupported && isEnabled) FrontendWebContentState(WebContent()) else null
} catch (t: Throwable) {
    // A broken WebView provider throws here, the AndroidView path then reports it to the user.
    Timber.e(t, "Failed to create WebContent, falling back to WebView")
    null
}

/**
 * Displays the frontend with a [WebSurface] instead of a [WebView] inside an `AndroidView`.
 *
 * @param onBridgeAttached Called with each new [WebViewBridge]. A new one is created every time the
 * surface enters the composition, while the page stays the same.
 * @param onBridgeReleased Called when a bridge must not be used anymore. A newer bridge may already
 * be attached.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun FrontendWebSurface(
    state: FrontendWebContentState,
    nightModeTheme: NightModeTheme?,
    debuggingEnabled: Boolean?,
    onBridgeAttached: (WebViewBridge) -> Unit,
    onBridgeReleased: (WebView) -> Unit,
    onGesture: (GestureDirection, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var currentBridge by remember { mutableStateOf<WebViewBridge?>(null) }
    val uiMode = LocalConfiguration.current.uiMode

    val hostView = LocalView.current
    val currentOnGesture by rememberUpdatedState(onGesture)
    val swipeListener = remember(hostView) {
        FrontendSwipeListener(view = hostView) { direction, pointers -> currentOnGesture(direction, pointers) }
    }

    WebSurface(
        content = state.webContent,
        bridgeFactory = { context ->
            applyWebContentsDebugging(debuggingEnabled)
            WebViewBridge(context)
        },
        modifier = modifier
            .testTag(HA_WEBVIEW_TAG)
            .motionEventSpy { event: MotionEvent -> swipeListener.onTouch(hostView, event) },
        bridgeUpdate = { bridge ->
            // First update after an attach: the bridge is now bound to the WebContent.
            if (currentBridge !== bridge) {
                Timber.d("WebSurface bridge attached, url=${bridge.url != null}")
                if (!state.areSettingsApplied) {
                    bridge.defaultSettings()
                    state.areSettingsApplied = true
                }
                onBridgeAttached(bridge)
                currentBridge = bridge
            }
            nightModeTheme?.let { bridge.settings.setNightModeTheme(it, uiMode) }
        },
        bridgeRelease = { released ->
            Timber.d("WebSurface bridge released")
            onBridgeReleased(released)
            if (currentBridge === released) currentBridge = null
        },
    )

    WebViewLifecycleEffect(webView = currentBridge)
}
