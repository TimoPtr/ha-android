package io.homeassistant.companion.android.frontend

import android.webkit.ValueCallback
import android.webkit.WebView
import io.homeassistant.companion.android.frontend.externalbus.incoming.HapticType
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(EvaluateJavascriptUsage::class)
class WebViewActionQueueTest {

    private val queue = WebViewActionQueue()
    private val firstView: WebView = mockk(relaxed = true)
    private val secondView: WebView = mockk(relaxed = true)

    @Test
    fun `Given an attached view when sending an action then it runs immediately`() {
        queue.attach(firstView, isSamePage = true)

        queue.send(WebViewAction.Reload())

        verify(exactly = 1) { firstView.reload() }
    }

    @Test
    fun `Given actions sent without a view when the next view attaches to the same page then they run once in order`() {
        queue.attach(firstView, isSamePage = true)
        queue.detach(firstView)
        queue.send(WebViewAction.EvaluateScript("first"))
        queue.send(WebViewAction.EvaluateScript("second"))

        queue.attach(secondView, isSamePage = true)
        queue.attach(secondView, isSamePage = true)

        verifyOrder {
            secondView.evaluateJavascript("first", any())
            secondView.evaluateJavascript("second", any())
        }
        verify(exactly = 2) { secondView.evaluateJavascript(any(), any()) }
        verify(exactly = 0) { firstView.evaluateJavascript(any(), any()) }
    }

    @Test
    fun `Given an action sent without a view when the next view answers then the action completes`() {
        val callback = slot<ValueCallback<String>>()
        every { firstView.evaluateJavascript(any(), capture(callback)) } just Runs
        val action = WebViewAction.EvaluateScript("script")
        queue.send(action)

        queue.attach(firstView, isSamePage = true)
        callback.captured.onReceiveValue("result")

        assertTrue(action.result.isCompleted)
        assertFalse(action.result.isCancelled)
    }

    @Test
    fun `Given an action sent without a view when another page is displayed then it is cancelled and never runs`() {
        val action = WebViewAction.EvaluateScript("script")
        queue.send(action)

        queue.attach(firstView, isSamePage = false)

        assertTrue(action.result.isCancelled)
        verify(exactly = 0) { firstView.evaluateJavascript(any(), any()) }
    }

    @Test
    fun `Given no view when sending a haptic then it is cancelled instead of kept`() {
        val action = WebViewAction.Haptic(HapticType.Success)

        queue.send(action)

        assertTrue(action.result.isCancelled)
    }

    @Test
    fun `Given a newer view attached when the older one detaches then actions still run on the newer one`() {
        queue.attach(firstView, isSamePage = true)
        queue.attach(secondView, isSamePage = true)

        queue.detach(firstView)
        queue.send(WebViewAction.Reload())

        verify(exactly = 1) { secondView.reload() }
        verify(exactly = 0) { firstView.reload() }
    }
}
