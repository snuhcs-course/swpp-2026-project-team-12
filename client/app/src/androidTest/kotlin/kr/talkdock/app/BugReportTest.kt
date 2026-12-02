package kr.talkdock.app

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Testers, including elderly users, report a problem from Settings; it is stored on the server with app context. */
@RunWith(AndroidJUnit4::class)
class BugReportTest {
    private val family = room(1, "신고 테스트 가족")
    private companion object { const val FORM_HEADING = "어떤 문제가 있었는지 알려 주세요.\n개발팀이 읽고 고칠게요." }

    /** Exact text only: findAccessibilityNodeInfosByText also matches "지금 화면을 함께 보내기" for "보내기". */
    private fun UiHarness.node(text: String): AccessibilityNodeInfo? =
        test.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)
            ?.firstOrNull { it.text?.toString() == text }

    private fun UiHarness.reportForm(): AccessibilityNodeInfo? = test.uiAutomation.rootInActiveWindow
        ?.let { root -> generateSequence(listOf(root)) { level -> level.flatMap { n -> (0 until n.childCount).mapNotNull(n::getChild) }.ifEmpty { null } }
            .flatten().firstOrNull { it.isEditable } }

    @Test fun settingsReportIsSentWithContextAndWithoutAScreenshotUnlessChosen() {
        MockApi { request -> when (request.path) {
            "/api/families/current/" -> jsonReply(family)
            "/api/reports/" -> jsonReply(JSONObject().put("id", 1), 201)
            else -> emptyFeed()
        } }.use { api -> UiHarness(api, family, tutorialSeen = true, large = true).use { ui ->
            ui.await { ui.has("첫 소식을 기다리고 있어요") }
            ui.openSettings()
            ui.click("문제 신고하기")
            ui.await { ui.node(FORM_HEADING) != null && ui.reportForm() != null }
            assertNotNull("The screenshot is offered, unticked", ui.node("지금 화면을 함께 보내기"))
            ui.screenshot("bug-report-form.png")

            ui.node("보내기")!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)  // empty: asks for a description
            ui.await { ui.node("어떤 문제가 있었는지 적어 주세요.") != null }
            assertTrue(api.requests.none { it.path == "/api/reports/" })

            val description = "글씨 크기를 바꾸면 버튼이 잘려요"
            ui.reportForm()!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, description)
            })
            ui.node("보내기")!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ui.await { api.requests.any { it.path == "/api/reports/" && it.method == "POST" } }
            ui.await { ui.node(FORM_HEADING) == null }  // the form closes after sending
            val sent = api.requests.single { it.path == "/api/reports/" }
            assertTrue(sent.body.contains(description))
            assertTrue(sent.body.contains("\"screen\":\"members\"") && sent.body.contains("\"source\":\"settings\""))
            assertTrue(sent.body.contains("\"elder_mode\":true") && sent.body.contains("\"recent_events\""))
            assertFalse("No screenshot without the tester's choice", sent.body.contains("name=\"screenshot\""))
        } }
    }
}
