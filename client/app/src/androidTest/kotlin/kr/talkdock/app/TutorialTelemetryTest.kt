package kr.talkdock.app

import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import kr.talkdock.app.data.Telemetry
import kr.talkdock.app.ui.FeedPostCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/** Telemetry the beta relies on: startup carries the screen mode, and a tutorial run ends with how it ended. */
@RunWith(AndroidJUnit4::class)
class TutorialTelemetryTest {
    private val events = Collections.synchronizedList(mutableListOf<Pair<String, Map<String, Any>>>())

    @Before fun record() {
        Telemetry.mode(null)
        Telemetry.sink = { name, fields -> events.add(name to fields) }
    }

    @After fun stop() {
        Telemetry.sink = null
        Telemetry.mode(null)
    }

    private fun post(id: Int) = JSONObject().put("id", id).put("author_id", 40 + id).put("author_name", "지우$id")
        .put("relationship", "손녀").put("caption", "오늘 공원에서 단풍을 봤어요!").put("created_at", "2026-11-20T10:00:00+09:00")
        .put("images", JSONArray()).put("comment_count", 0)

    private fun server() = MockApi { r -> when {
        r.path == "/api/families/current/" -> jsonReply(room(1, "우리 가족"))
        r.path == "/api/posts/" -> jsonReply(JSONObject().put("posts", JSONArray().put(post(1)).put(post(2))))
        r.path.matches(Regex("/api/posts/\\d+/")) -> jsonReply(post(r.path.split('/')[3].toInt()).put("comments", JSONArray()))
        else -> jsonReply(JSONObject())
    } }

    private fun descendants(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()

    private fun cue(view: View?) = view?.let { androidx.core.view.ViewCompat.getStateDescription(it)?.toString() }

    private fun tutorialEnds() = synchronized(events) {
        events.filter { (name, fields) -> name == "feature_stage" && fields["feature"] == "tutorial" && fields["stage"] == "closed" }
            .map { it.second["result"] }
    }

    @Test fun startupEventsCarryTheSavedScreenMode() = server().use { api ->
        UiHarness(api, room(1, "우리 가족"), large = true, tutorialSeen = true).use { ui ->
            ui.await { ui.all().filterIsInstance<FeedPostCard>().size == 2 }
            val startup = synchronized(events) {
                events.filter { (_, fields) -> fields["feature"] == "app_start" }.map { it.first to it.second["elder_mode"] }
            }
            assertTrue("app_start was recorded", startup.any { it.first == "feature_used" })
            assertTrue("every app_start event carries the saved mode: $startup", startup.all { it.second == true })
        }
    }

    @Test fun openingAnotherPostsReplyDuringTheGuideIsRecordedAsInterrupted() = server().use { api ->
        UiHarness(api, room(1, "우리 가족"), large = true, tutorialSeen = false).use { ui ->
            ui.await { ui.all().filterIsInstance<FeedPostCard>().any { cue(it.listenAction) == "안내: 소식 듣기" } }
            ui.test.runOnMainSync {
                val other = ui.all().filterIsInstance<FeedPostCard>().first { cue(it.listenAction) != "안내: 소식 듣기" }
                descendants(other).first { it.contentDescription == "댓글 달기" && it.isShown }.performClick()
            }
            ui.await { tutorialEnds().isNotEmpty() }
            assertEquals(listOf("interrupted"), tutorialEnds())
        }
    }

    @Test fun closingTheGuideIsRecordedAsDismissed() = server().use { api ->
        UiHarness(api, room(1, "우리 가족"), large = true, tutorialSeen = false).use { ui ->
            ui.await { ui.all().any { it.contentDescription == "안내 닫기" && it.isShown } }
            ui.test.runOnMainSync { ui.all().first { it.contentDescription == "안내 닫기" && it.isShown }.performClick() }
            ui.await { tutorialEnds().isNotEmpty() }
            assertEquals(listOf("dismissed"), tutorialEnds())
        }
    }
}
