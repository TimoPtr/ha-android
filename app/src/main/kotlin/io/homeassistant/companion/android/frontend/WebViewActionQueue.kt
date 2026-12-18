package io.homeassistant.companion.android.frontend

import android.webkit.WebView
import androidx.annotation.MainThread
import timber.log.Timber

/**
 * Runs each [WebViewAction] on the view currently displaying a page that outlives its views, and
 * keeps the actions sent in between for the next view.
 */
@MainThread
internal class WebViewActionQueue {
    private val pending = ArrayDeque<WebViewAction>()
    private var currentView: WebView? = null

    /** Runs [action] now when a view is attached, otherwise keeps or drops it, see [WebViewAction.waitsForView]. */
    fun send(action: WebViewAction) {
        val view = currentView
        when {
            view != null -> action.run(view)
            action.waitsForView -> pending.addLast(action)
            else -> action.onDropped()
        }
    }

    /**
     * Makes [webView] run the actions from now on.
     *
     * @param isSamePage Whether the page is still the one the pending actions were sent to. They
     * are dropped otherwise, so they never run on the page of another server.
     */
    fun attach(webView: WebView, isSamePage: Boolean) {
        currentView = webView
        Timber.d("View attached with ${pending.size} pending actions, isSamePage=$isSamePage")
        while (pending.isNotEmpty()) {
            val action = pending.removeFirst()
            if (isSamePage) action.run(webView) else action.onDropped()
        }
    }

    /** Stops using [webView]. Does nothing when a newer view is already attached. */
    fun detach(webView: WebView) {
        if (currentView === webView) currentView = null
    }
}
