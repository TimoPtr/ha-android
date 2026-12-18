# Home Assistant feedback: WebContent + WebSurface 1.0.0-alpha02

## What we tried

We replaced the `AndroidView` + `WebView` of our main screen (the Home Assistant frontend) with a `WebSurface` showing a `WebContent` kept in a ViewModel. The old path stays as the fallback, and we ran both on the same device to compare.

* App: Home Assistant Companion for Android, Compose BOM 2026.12.00, compileSdk 37.2
* Device: emulator, API 35, arm64 (API 28 for one fallback check)
* WebView: Chromium trunk snapshot 162.0.8223.0
* Benchmark only: Pixel 6, Android 17, WebView Beta 161.0.8219.7
* Result: it works, but it cannot replace our `WebView` code. We support Android 7, so we would have to maintain both paths for years. HTML fullscreen is also missing.

## Summary

| | |
| :-- | :-- |
| **Main blocker** | We cannot remove our `WebView` code. We support Android 7, and Android 7 to 9 cannot get WebView M160, so this API adds a second path to maintain instead of replacing one. |
| **Second blocker** | HTML fullscreen is disabled. We use it for video and for picture in picture. |
| **Gain for us today** | Small. The page survives an activity recreation caused by a configuration change, but we already avoid most of those with `configChanges`. |
| **Biggest design request** | A controller API on `WebContent` for commands (`loadUrl`, `evaluateJavascript`, `goBack`...), usable without a view. Without it, our page lost replies while its view was being recreated. |
| **Main robustness concern** | A failure to create the WebView inside `WebSurface` cannot be caught by the app. |

## Main blocker: we have to keep our `WebView` code

Our minSdk is 24 (Android 7), and many of our users run old devices such as wall tablets. Both features need WebView M160, which Android 7 to 9 cannot get. So we cannot migrate: we can only add `WebSurface` next to the `AndroidView` + `WebView` path we have today.

* **Two paths for years.** Every change to the screen has to be written and tested twice, until our minimum WebView version reaches M160.
* **The gain does not pay for it.** On the devices that get `WebSurface`, we measured no visible difference in our case and only a small functional gain (see the summary).
* **Fixing fullscreen would not change this.** It would only remove the second blocker.

**Request:** make `WebContent` and `WebSurface` work on every WebView version, hosting a regular `WebView` internally when the features are missing. The page would not survive recreation there, but we would have one code path and could adopt the API now. Details are under "Backward compatibility" below.

## Second blocker: HTML fullscreen

We rely on `onShowCustomView()` for fullscreen video, and it is also one of the triggers for our picture in picture. The guide says a separate fullscreen `View` is not needed with this design, but there is no replacement yet.

**Request:** let the page go fullscreen inside the `WebSurface`, and report it as state (is fullscreen, video aspect ratio, a way to exit) so the app can hide the system bars, resize the surface or enter picture in picture.

## Design feedback

### 1. Commands need an API on `WebContent`

Our ViewModel sends commands to the page: reload, go forward, clear history, evaluate a script and await its result. The guide asks us to call the bridge from `bridgeUpdate`, driven by state, but commands are events. The `pendingReload` + `onReloadConsumed` pattern needs one flag per command and has no good way to return a result.

**Keeping the page alive makes this more important.** While no view is attached, the page keeps running and keeps sending us messages through its JavaScript bridge, but our code sends every command through the bridge, and there is none. Before, the page went away with its view, so there was nobody to reply to.

A reply is still possible from inside a callback: we checked that the `DetachedWebContentView` a `WebMessageListener` receives while detached runs `evaluateJavascript()`, and that its `JavaScriptReplyProxy` works too. That does not help for commands the app starts itself, and the guide says not to keep a reference to that view.

We measured it with a page sending about 100 requests per second while the activity is recreated (font scale change), 8 times per version:

| | Recreations that lost replies | Replies lost |
| :-- | :-- | :-- |
| Commands run by the composable | 5 of 8 | 6 in total, up to 2 each time |
| Commands kept in a queue next to the `WebContent` | 0 of 8 | 0 |

Each lost reply leaves the page waiting forever. Our access token is sent this way too.

**Where this API could really help us: native screens that report back to the page.** Our frontend asks the app to show native UI, such as a barcode scanner or a Bluetooth device setup sheet, and that UI reports back to the page through the JavaScript bridge while it is open (devices found, scan result, cancelled). Today we have to draw this UI on top of the `WebView`, inside the same screen, because the page is lost as soon as its screen leaves the composition. We would like these to be normal navigation destinations.

`WebContent` is close to making that possible. The guide says a detached page keeps running, and we saw it receive bridge messages while detached. What is missing is the other direction:

* **Sending while detached.** The guide says to queue calls until the next bridge attaches ("Queue calls while detached"). That works for a result sent when the native screen closes, but not for messages the app sends while it stays open, which then arrive late and all at once. We need to send at any time, not only from inside a callback. This is the command API requested here, and the guide already notes that `WebContent` does not have its own `loadUrl()` yet.
* **Control of the detached page.** A way to tell the page whether it should behave as visible or hidden, and to pause it explicitly.

Without this, we keep the overlays, and the API changes nothing for this part of our app.

**Our workaround** is a small queue kept with the `WebContent`:

```kotlin
internal class WebViewActionQueue {
    private val pending = ArrayDeque<WebViewAction>()
    private var currentView: WebView? = null

    fun send(action: WebViewAction) {
        val view = currentView
        when {
            view != null -> action.run(view)
            action.waitsForView -> pending.addLast(action)
            else -> action.onDropped() // For example a vibration: useless when late
        }
    }

    fun attach(webView: WebView, isSamePage: Boolean) {
        currentView = webView
        while (pending.isNotEmpty()) {
            val action = pending.removeFirst()
            if (isSamePage) action.run(webView) else action.onDropped()
        }
    }

    fun detach(webView: WebView) {
        if (currentView === webView) currentView = null
    }
}
```

It works, but it stores the bridge, which the guide discourages, and every app that talks to its page has to write it. It also only delays the commands: a page detached for a long time gets no reply until a view is back.

**Request:** put these on `WebContent`, working with or without a view:

```kotlin
webContent.loadUrl(url)
webContent.goBack()
val result: String? = webContent.evaluateJavascript(script) // suspend
```

Please also document what happens to an `evaluateJavascript()` callback when its bridge is released before the result arrives. We have not tested that case.

### 2. A creation failure cannot be handled

Broken or incompatible WebView providers exist in the field. We catch the exception in the `AndroidView` factory and show a screen asking the user to update WebView. From reading the source (not reproduced):

* `WebSurface` calls `bridgeFactory` from `RememberObserver.onRemembered()`, so an exception there reaches the Compose runtime and the app cannot catch it or show something else.
* `WebFeature.isFeatureSupported()` rethrows anything that is not a reflection error, so even the check can throw.

**Request:** an `onError` callback or a result type, and a feature check that never throws.

### 3. Zero size is silent, and the guide is misleading about it

Our first run showed a blank screen while the page was running normally. The surface was 1080 x 0 px: inside a `Row`, `Modifier.weight(1f)` only sets the width. `AndroidView` filled the height, `WebSurface` takes the minimum constraints. The guide lists `weight()` as enough to give it a size.

**Request:** log a warning when a `WebSurface` is placed with a zero dimension, and mention in the guide that `weight()` only covers one axis.

### 4. "Set once" state has no place to be set once

Settings, clients, listeners and document start scripts belong to the `WebContent`, but can only be set through a bridge, which is recreated on each attach. Every app has to keep its own "already configured" flags. We needed three: settings applied, listener registered, and last requested URL.

Getting it wrong crashes. After a re-attach, registering our listener again throws `IllegalArgumentException: jsObjectName ... was already added for world`. Our code used the `WebView` instance as the identity of the page, which was always true before. Others will likely hit this.

**Request:** configure these in `WebContent { }` (the builder has no public option today), and add this case to the migration guide.

### 5. No lifecycle on `WebContent`

A detached page keeps running. Our page holds a WebSocket and can stream cameras, so we must be able to stop it. `onPause()` and `onResume()` are only on the bridge, and `pauseTimers()` affects the whole process.

**Request:** pause and resume on `WebContent`, and a documented default for detached content.

### 6. Touch observation needs an experimental API

We detect multi-finger swipes and edge swipes without consuming the touches. The suggested `pointerInput` gives no `MotionEvent`, so reusing our detector required `Modifier.motionEventSpy`, which is experimental. It works well.

**Request:** mention it in the guide, for apps that migrate an `OnTouchListener`.

## Answers to your questions

**Compose timeline.** This screen is already in Compose, the WebView is one of its last Views. When could we ship this? In the current state we can't in a near future, it's too much maintenance to keep the 2 APIs.

**Clarity and documentation.** The guide was good enough to migrate from. To improve: `weight()` (3), re-registering listeners (4), what is safe to do in `bridgeFactory` compared to the first `bridgeUpdate`, and loading a URL that changes over time. The sample only loads when `bridge.url == null`.

**API expectations.** Mostly as described. The surprises were the zero height, the listener crash, and `fullscreenEnabled` being `false`.

**Use cases and fit.** One long-lived page that is the main UI of the app. A possible next step for us would be one `WebContent` per server, to switch servers without a reload. Another is turning the native UI we draw on top of the page into navigation destinations, if the page can stay usable in the background.

**APIs needed on `WebContent` without a view based on our current usages:**
* Navigation: `loadUrl`, `reload`, `stopLoading`, `url`, `canGoBack`, `goBack`, `canGoForward`, `goForward`, `clearHistory`
* Scripts: `evaluateJavascript` with a result, and `addWebMessageListener` / `addDocumentStartJavaScript` from `androidx.webkit`, which take a `WebView`
* Setup: settings, clients, download listener, `setInitialScale`, third-party cookies (`CookieManager` also takes a `WebView`)
* Lifecycle: pause and resume

**Backward compatibility.** We keep our current `AndroidView` + `WebView` code as the fallback, and choose once, when the screen's ViewModel is created. Both paths share the same settings, clients, JavaScript bridge and commands. Only hosting the view, touch detection and the command queue differ.

| Device | Path |
| :-- | :-- |
| Android 10+ with WebView M160 or later | `WebSurface` |
| Android 10+ with an older WebView | `WebView`, until WebView is updated |
| Android 7 to 9 | `WebView`, permanently, since they cannot get M160 |

* **We would skip the middle tier** (`WebContent` in an `AndroidView`). Both features require M160, so we know of no WebView version that would use it, and a third path is one more to test.
* **The fallback stays for years.** We support Android 7 and devices without Google Play updates, such as wall tablets. We can only remove it when our minimum WebView version reaches M160, so for a long time this API adds a path instead of replacing one.
* **Users on the fallback lose nothing compared to today**, but they do not get the improvements either: the page still reloads when the activity is recreated.

**What would make it easier**,`WebContent` and `WebSurface` working on every WebView version, hosting a regular `WebView` internally when the features are missing. The page would not survive recreation there, but we would have one code path.

**AI-assisted migration.** Done with Claude Code and the guide as Markdown, going directly to `WebSurface` instead of the two suggested steps. The published sources jar was as useful as the guide. The agent caused the zero height problem, and found it by inspecting the page size through DevTools. It expected the listener crash from reading the code and confirmed it on device.

### WebSurface

* **View APIs we could not replace:** `onShowCustomView()`. `setOnTouchListener()` only through an experimental API. We also still use the bridge as a `View` for `performHapticFeedback()` and `postDelayed()`.
* **Keyboard and insets:** yes. With `imePadding()` the page went from 916 to 579 CSS px, identical to `AndroidView`.
* **Nested scrolling:** not used on this screen, not tested.
* **Navigation:** the page is not shared between screens, not tested.
* **Performance:** no visible difference for our full-screen page, see "Benchmark" below.

## Benchmark

Jetpack Macrobenchmark 1.5.0 on a Pixel 6, Android 17, WebView Beta 161.0.8219.7. Same profileable release build for both paths, `CompilationMode.Full`, 10 iterations per run. Each test ran twice, with the order of the two paths reversed. The page is a Home Assistant dashboard with 120 static cards, served over USB, and it scrolls itself.

| Median, run 1 / run 2 | `AndroidView` + `WebView` | `WebSurface` |
| :-- | :-- | :-- |
| Cold startup, `timeToInitialDisplayMs` | 358.8 / 355.7 | 355.6 / 358.5 |
| Scroll, `frameDurationCpuMs` P50 | 6.8 / 6.9 | 6.7 / 6.8 |
| Scroll, `frameDurationCpuMs` P99 | 11.3 / 11.3 | 11.3 / 11.6 |
| Scroll, `frameOverrunMs` P99 | -4.3 / -4.2 | -4.3 / -4.1 |
| Scroll, late frames | 6 of 8685 / 3 of 8691 | 4 of 8691 / 1 of 8639 |
| Scroll, `Record View#draw()` sum | 652 / 663 ms | 521 / 512 ms |

* **Startup and frame times are the same**, within the variation between runs.
* **`Record View#draw()` is about 20% lower** with `WebSurface`, which is consistent across both runs. It is about 0.15 ms per frame, too little to change the frame times here.
* **`AndroidOwner:measureAndLayout` was never recorded** on either path while scrolling, probably because our page scrolls inside itself and the Compose layout does not change.
* **Limits:** one fast device that was already smooth with `AndroidView`. `timeToInitialDisplayMs` is the first frame of the app, not the moment the page shows. We did not test web content inside a scrolling Compose container, where the guide expects the biggest gains, or a low-end device.

The `benchmarkData.json` files are available.

## Scenario results

WebView 162.0.8223.0 on the emulator, `WebSurface` path unless noted. WS-13 ran on the Pixel 6.

| Scenario | Result |
| :-- | :-- |
| WC-1 Rotation | Pass. Our activity handles rotation itself, so it was not recreated. |
| WC-2 Dark mode | Pass, not recreated either |
| WC-4 Font scale | Pass, activity recreated, no reload |
| WC-6 Back stack | Partial: Back inside the page works, leaving and returning to the screen not tested |
| WC-8 JavaScript state | Pass, including after recreation |
| WC-9 JavaScript bridge | Pass, including during and after recreation, with our command queue. Replies were lost without it. |
| WC-13, WS-12 Fallback | Pass with the flag forced and with a real WebView 124, straight to a regular WebView. On Android 9 with WebView 66 the fallback is chosen, but our frontend does not support that version. |
| WS-1 Display and size | Pass after fixing the height |
| WS-5 Keyboard | Pass |
| WS-6 Edge to edge | Pass in portrait and landscape, no display cutout tested |
| WS-9 Touch | Taps, scroll and three-finger swipes pass. Text selection not tested. |
| WS-13 Performance | Pass: same startup and scrolling. Switching between pages does not apply to us. |
| HTML fullscreen | **Fail** on WebView 162, not checked on Beta 161 |
| Other scenarios | Not tested |
