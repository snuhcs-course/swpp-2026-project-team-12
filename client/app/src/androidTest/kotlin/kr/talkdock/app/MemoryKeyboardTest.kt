package kr.talkdock.app

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kr.talkdock.app.ui.FamilyMemoryPanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** A visible app control dismisses the real IME without navigating or discarding the question. */
@RunWith(AndroidJUnit4::class)
class MemoryKeyboardTest {
    private fun UiHarness.panel() = all().filterIsInstance<FamilyMemoryPanel>().single()
    private fun UiHarness.closeButton() = all().single { it.tag == "memory-hide-keyboard" }
    private fun UiHarness.keyboardVisible() = ViewCompat.getRootWindowInsets(activity.window.decorView)
        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
    private fun UiHarness.showKeyboard() {
        val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        test.runOnMainSync { panel().input.requestFocus() }
        await { activity.hasWindowFocus() && panel().input.hasFocus() && keyboard.isActive(panel().input) }
        test.runOnMainSync {
            keyboard.showSoftInput(panel().input, InputMethodManager.SHOW_IMPLICIT)
        }
        // IME visibility alone can become true while a previous frame is still visible.
        // Wait for the real animation to finish before checking the final layout.
        try {
            await {
                val button = closeButton()
                val bounds = Rect()
                keyboardVisible() && !panel().isKeyboardAnimating && !button.isLayoutRequested &&
                    button.visibility == View.VISIBLE && button.height > 0 &&
                    button.getGlobalVisibleRect(bounds) && bounds.height() == button.height
            }
        } catch (failure: AssertionError) {
            var details = ""
            test.runOnMainSync {
                val button = closeButton()
                val bounds = Rect()
                val visible = button.getGlobalVisibleRect(bounds)
                details = "ime=${keyboardVisible()}, animating=${panel().isKeyboardAnimating}, buttonVisibility=${button.visibility}, " +
                    "buttonHeight=${button.height}, visible=$visible, bounds=$bounds, " +
                    "windowFocus=${activity.hasWindowFocus()}, inputFocus=${panel().input.hasFocus()}, " +
                    generateSequence(button as View) { it.parent as? View }.joinToString(" -> ") {
                        "${it.javaClass.simpleName}[top=${it.top},height=${it.height},scroll=${it.scrollY},padding=${it.paddingTop}/${it.paddingBottom}]"
                    }
            }
            throw AssertionError("Keyboard close control did not become fully visible: $details", failure)
        }
    }

    @Test fun hideButtonIsVisibleAboveKeyboardAndKeepsTheQuestionInBothModes() {
        for (large in listOf(false, true)) MockApi { request -> when (request.path) {
            "/api/families/current/" -> jsonReply(room(77, "우리 가족"))
            else -> emptyFeed()
        } }.use { api -> UiHarness(api, room(77, "우리 가족"), large = large, tutorialSeen = true).use { ui ->
            ui.await { ui.has("첫 소식을 기다리고 있어요") }
            ui.test.runOnMainSync { ui.all().single { it.tag == "main-tab:memories" }.performClick() }
            ui.await { ui.currentScreen() == "memories" && ui.all().any { it is FamilyMemoryPanel } }
            ui.dismissHelp()
            assertEquals(View.GONE, ui.closeButton().visibility)
            val draft = "지난 가족 여행은 어디로 갔었지?"
            ui.test.runOnMainSync { ui.panel().input.setText(draft) }
            ui.showKeyboard()
            ui.test.runOnMainSync {
                val button = ui.closeButton()
                val bounds = Rect()
                assertTrue("Close control is on screen", button.getGlobalVisibleRect(bounds))
                assertEquals("Close control is not clipped", button.height, bounds.height())
                val imeBottom = ViewCompat.getRootWindowInsets(button)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom
                assertTrue("Close control stays above the keyboard", bounds.bottom <= ui.activity.resources.displayMetrics.heightPixels - imeBottom)
            }
            ui.screenshot(if (large) "memory-keyboard-elder.png" else "memory-keyboard-standard.png")
            ui.click("키보드 닫기")
            ui.await { !ui.keyboardVisible() && !ui.panel().isKeyboardAnimating && ui.closeButton().visibility == View.GONE }
            assertEquals("memories", ui.currentScreen())
            assertEquals(draft, ui.panel().input.text.toString())
            assertFalse("Dismissing the keyboard must not run a search", api.paths().any { it.startsWith("/api/searching/") })
            // An empty question still needs a close control even though searching is disabled.
            ui.test.runOnMainSync { ui.panel().input.setText("") }
            ui.showKeyboard()
            assertFalse(ui.panel().searchButton.isEnabled)
            assertTrue(ui.closeButton().isEnabled)
            ui.click("키보드 닫기")
            ui.await { !ui.keyboardVisible() && !ui.panel().isKeyboardAnimating && ui.closeButton().visibility == View.GONE }
            assertEquals("memories", ui.currentScreen())
        } }
    }

    @Test fun hidingKeyboardStillAllowsSearchingAndRestoringTheAnswer() {
        val question = "지난 가족 여행은 어디였지?"
        val answer = "가족과 부산으로 여행을 갔어요."
        for (large in listOf(false, true)) MockApi { request -> when {
            request.path == "/api/families/current/" -> jsonReply(room(77, "우리 가족"))
            request.path == "/api/searching/history/" -> jsonReply(JSONObject().put("text", answer).put("evidence_posts", JSONArray()))
            else -> emptyFeed()
        } }.use { api -> UiHarness(api, room(77, "우리 가족"), large = large, tutorialSeen = true).use { ui ->
            ui.await { ui.has("첫 소식을 기다리고 있어요") }
            ui.test.runOnMainSync { ui.all().single { it.tag == "main-tab:memories" }.performClick() }
            ui.await { ui.all().any { it is FamilyMemoryPanel } }; ui.dismissHelp()
            ui.test.runOnMainSync { ui.panel().input.setText(question) }
            ui.showKeyboard(); ui.click("키보드 닫기"); ui.await { !ui.keyboardVisible() && !ui.panel().isKeyboardAnimating }
            ui.click("추억 찾기"); ui.await { ui.has(answer) && ui.panel().searchButton.isEnabled }
            val searches = { api.requests.filter { it.path == "/api/searching/history/" } }
            assertEquals(1, searches().size)
            assertEquals(question, JSONObject(searches().single().body).getString("question"))
            ui.test.runOnMainSync { ui.all().single { it.tag == "main-tab:home" }.performClick() }
            ui.await { ui.currentScreen() == "home" }
            ui.test.runOnMainSync { ui.all().single { it.tag == "main-tab:memories" }.performClick() }
            ui.await { ui.has(answer) }
            assertEquals(question, ui.panel().input.text.toString())
            assertEquals(View.GONE, ui.closeButton().visibility)
            assertEquals("Returning to the tab reuses the answer", 1, searches().size)
        } }
    }
}
