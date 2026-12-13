package kr.talkdock.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import kr.talkdock.app.ui.FamilyMemoryPanel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

/** Settings and its shortcuts return to the tab that opened them, in either screen mode. */
@RunWith(AndroidJUnit4::class)
class TabNavigationTest {
    private val family = room(77, "우리 가족")
    private val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
    private fun server() = MockApi { request -> jsonReply(when {
        request.path == "/api/families/current/" -> family
        request.path == "/api/posts/" -> JSONObject().put("posts", JSONArray())
        request.path == "/api/digests/history/" -> JSONObject().put("dates", JSONArray().put(today.toString()))
        request.path.startsWith("/api/digests/?") -> JSONObject().put("status", "empty").put("posts", JSONArray())
        request.path == "/api/accounts/me/" && request.method == "PATCH" -> JSONObject().put("name", "새 이름").put("token", "rotated-token")
        else -> JSONObject()
    }) }

    private fun tab(ui: UiHarness, name: String) {
        ui.test.runOnMainSync { ui.all().single { it.tag == "main-tab:$name" }.performClick() }
        ui.await { ui.currentScreen() == name && !ui.isBusy() }
        ui.dismissHelp()
    }

    private fun back(ui: UiHarness, toolbar: Boolean = false) {
        ui.await { !ui.isBusy() }
        ui.test.runOnMainSync {
            if (toolbar) ui.all().single { it.contentDescription == "이전 화면" }.performClick()
            else ui.activity.onBackPressedDispatcher.onBackPressed()
        }
    }

    @Test fun settingsBackReturnsToEachTabAndPreservesItsState() {
        for (large in listOf(false, true)) server().use { api ->
            UiHarness(api, family, large = large, tutorialSeen = true).use { ui ->
                ui.await { ui.has("첫 소식을 기다리고 있어요") }
                for (origin in listOf("home", "digest", "memories")) {
                    tab(ui, origin)
                    if (origin == "digest" && large) {
                        ui.test.runOnMainSync { ui.all().single { it.tag == "elder-day-previous" }.performClick() }
                        ui.await { !ui.isBusy() }
                    }
                    if (origin == "memories") ui.test.runOnMainSync {
                        ui.all().filterIsInstance<FamilyMemoryPanel>().single().input.setText("지난 가족 여행은 어디였지?")
                    }
                    val selectedDate = if (origin == "digest") api.paths().last { it.startsWith("/api/digests/?") } else null
                    ui.test.runOnMainSync { ui.all().single { it.contentDescription == "설정으로 이동" }.performClick() }
                    ui.await { ui.currentScreen() == "members" && !ui.isBusy() }
                    back(ui, toolbar = !large)
                    ui.await { ui.currentScreen() == origin && !ui.isBusy() }
                    if (selectedDate != null) assertEquals(selectedDate, api.paths().last { it.startsWith("/api/digests/?") })
                    if (origin == "memories") ui.test.runOnMainSync {
                        assertEquals("지난 가족 여행은 어디였지?", ui.all().filterIsInstance<FamilyMemoryPanel>().single().input.text.toString())
                    }
                }
            }
        }
    }

    @Test fun settingsShortcutsKeepTheOriginalTab() {
        for (large in listOf(false, true)) server().use { api ->
            UiHarness(api, family, large = large, tutorialSeen = true).use { ui ->
                ui.await { ui.has("첫 소식을 기다리고 있어요") }
                for (origin in listOf("digest", "memories")) {
                    tab(ui, origin)
                    for ((label, destination) in listOf("계정 전환" to "accounts", "가족방 전환" to "roomChoice", "초대 코드 확인" to "invite", "내 계정 수정" to "editAccount")) {
                        ui.test.runOnMainSync { ui.all().single { it.contentDescription == "설정으로 이동" }.performClick() }
                        ui.await { ui.currentScreen() == "members" && !ui.isBusy() }
                        ui.click(label)
                        ui.await { ui.currentScreen() == destination && !ui.isBusy() }
                        back(ui)
                        // Profile editing first goes back to settings; the next Back restores the tab.
                        if (destination == "editAccount") {
                            ui.await { ui.currentScreen() == "members" && !ui.isBusy() }
                            back(ui, toolbar = true)
                        }
                        ui.await { ui.currentScreen() == origin && !ui.isBusy() }
                    }
                }
            }
        }
    }

    @Test fun savingTheSameAccountWithARotatedTokenKeepsItsTab() {
        for (origin in listOf("digest", "memories")) server().use { api ->
            UiHarness(api, family, tutorialSeen = true).use { ui ->
                ui.await { ui.has("첫 소식을 기다리고 있어요") }
                tab(ui, origin)
                ui.test.runOnMainSync { ui.all().single { it.contentDescription == "설정으로 이동" }.performClick() }
                ui.await { ui.currentScreen() == "members" && !ui.isBusy() }
                ui.click("내 계정 수정")
                ui.await { ui.currentScreen() == "editAccount" && ui.has("수정 내용 저장하기") }
                ui.click("수정 내용 저장하기")
                ui.await { ui.currentScreen() == "members" && !ui.isBusy() }
                assertEquals("rotated-token", api.requests.last { it.path == "/api/families/current/" }.token)
                back(ui)
                ui.await { ui.currentScreen() == origin && !ui.isBusy() }
            }
        }
    }
}
