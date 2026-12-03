package kr.talkdock.app.ui

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.text.InputFilter
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import kr.talkdock.app.data.Telemetry
import kr.talkdock.app.data.ApiClient
import kr.talkdock.app.data.ApiException
import kr.talkdock.app.data.ApiFailureMessages
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/** Post-scoped QA, kept separate from the public comment composer and its requests. */
class PostQuestionPanel(
    private val activity: Activity,
    private val ui: Ui,
    private val postId: Int,
    private val large: Boolean,
    private val client: ApiClient,
    private val executor: ExecutorService,
    private val embedded: Boolean = false,
    /** Questions asked about this post before, kept only on this device. */
    private val history: List<Pair<String, String>> = emptyList(),
    private val remember: ((String, String) -> Unit)? = null
) : LinearLayout(activity) {
    private val turns = mutableListOf<Pair<String, String>>()
    private val pastList = ui.column().apply { visibility = GONE; tag = "question-history-list" }
    private var generation = 0
    private var pending = false
    private var telemetryOperation: Telemetry.Operation? = null
    private var telemetryQuestion: String? = null
    private var task: Future<*>? = null
    private var waiting: View? = null
    private val body = ui.column().apply { visibility = GONE }
    private val dialogue = ui.column()
    val composer = CommentComposer(activity, ui, large,
        title = if (embedded) "" else "AI에게 질문하기", hintText = "궁금한 걸 물어보세요",
        compact = embedded,
        inputLabel = "추가 질문 입력", sendLabel = "질문 보내기", pendingLabel = "답변 준비 중",
        onSend = { ask(it) }
    )
    private val toggle = ui.button(this, "궁금한 점을 물어보세요", false, if (large) 76 else 56) {
        if (body.visibility == VISIBLE) {
            composer.input.clearFocus()
            keyboard().hideSoftInputFromWindow(windowToken, 0)
            body.visibility = GONE
            updateToggle()
        } else open(focus = true)
    }

    init {
        orientation = VERTICAL
        composer.input.filters = arrayOf(InputFilter.LengthFilter(1000))
        ui.gap(body, 12)
        if (!embedded) ui.label(body, "질문과 답변은 가족 댓글로 등록되지 않아요.", if (large) 18f else 14f, color = ui.muted)
        ui.gap(body, 12)
        if (history.isNotEmpty()) addHistory()
        body.addView(dialogue, LayoutParams(-1, -2))
        body.addView(composer, LayoutParams(-1, -2))
        addView(body, LayoutParams(-1, -2))
    }

    /** One collapsed toggle instead of listing every earlier question. */
    private fun addHistory() {
        val label = { open: Boolean -> "이전에 물어본 질문 ${history.size}개 " + if (open) "닫기 ▴" else "보기 ▾" }
        val toggle = ui.ghost(body, label(false)) {}
        toggle.tag = "question-history-toggle"
        toggle.setOnClickListener {
            val open = pastList.visibility != VISIBLE
            pastList.visibility = if (open) VISIBLE else GONE
            toggle.text = label(open)
            toggle.contentDescription = label(open)
        }
        toggle.contentDescription = label(false)
        history.forEachIndexed { index, (asked, answered) ->
            ui.gap(pastList, if (index > 0) 16 else 12)
            val bubble = ui.column(12).apply { background = ui.shape(ui.blush, 18) }
            ui.label(bubble, asked, if (large) 20f else 16f, true)
            pastList.addView(bubble, LayoutParams(-1, -2).apply { marginStart = ui.dp(28) })
            ui.gap(pastList, 8)
            ui.label(pastList, answered, if (large) 20f else 16f, color = ui.muted)
        }
        body.addView(pastList, LayoutParams(-1, -2))
        ui.gap(body, 16)
    }

    private fun keyboard() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    fun open(focus: Boolean = false) {
        body.visibility = VISIBLE
        updateToggle()
        if (focus) composer.input.post {
            if (isAttachedToWindow && body.visibility == VISIBLE && !activity.isDestroyed) {
                composer.input.requestFocus()
                keyboard().showSoftInput(composer.input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun updateToggle() {
        if (embedded) toggle.visibility = GONE
        toggle.text = if (body.visibility == VISIBLE) "닫기" else "궁금한 점을 물어보세요"
    }

    private fun ask(question: String) {
        if (pending || question.isBlank()) return
        if (telemetryOperation == null || telemetryQuestion != question) {
            telemetryOperation = Telemetry.start("post_qa")
            telemetryQuestion = question
        }
        val operation = telemetryOperation!!
        pending = true
        composer.setSending(true)
        showWaiting()
        val request = ++generation
        // The API accepts at most ten prior messages, each at most 1,000 characters.
        val prior = JSONArray()
        (history + turns).takeLast(5).forEach { (asked, answered) ->
            prior.put(JSONObject().put("role", "user").put("text", asked.take(1000)))
            prior.put(JSONObject().put("role", "assistant").put("text", answered.take(1000)))
        }
        val input = JSONObject().put("question", question).put("prior_dialogue", prior)
        task = executor.submit {
            val result = runCatching {
                client.tracked(operation).request("posts/$postId/questions/", "POST", input).getString("text").also {
                    check(it.isNotBlank()) { "Empty answer" }
                }
            }
            activity.runOnUiThread {
                if (request != generation || !isAttachedToWindow || activity.isDestroyed) return@runOnUiThread
                task = null; pending = false; hideWaiting()
                result.fold({ answer ->
                    operation.stage("answer_received")
                    post { operation.stage("screen_shown") }
                    telemetryOperation = null
                    turns.add(question to answer)
                    remember?.invoke(question, answer)
                    if (turns.size > 1) ui.gap(dialogue, 16)
                    val answerHeading = if (embedded) {
                        val questionBubble = ui.column(14).apply { background = ui.shape(ui.blush, 22) }
                        ui.label(questionBubble, question, if (large) 23f else 18f)
                        dialogue.addView(questionBubble, LayoutParams(-1, -2).apply { marginStart = ui.dp(36) })
                        ui.gap(dialogue, 18)
                        ui.label(dialogue, answer, if (large) 23f else 18f).apply {
                            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                        }
                    } else {
                        ui.label(dialogue, "나의 질문", if (large) 20f else 16f, true); ui.gap(dialogue, 8)
                        ui.note(dialogue, question, large); ui.gap(dialogue, 16)
                        ui.label(dialogue, "AI 답변", if (large) 20f else 16f, true, ui.skyDeep).also {
                            ui.gap(dialogue, 8)
                            ui.note(dialogue, answer, large).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                        }
                    }
                    ui.gap(dialogue, 16)
                    composer.input.setText("")
                    composer.setSending(false)
                    composer.input.clearFocus()
                    keyboard().hideSoftInputFromWindow(windowToken, 0)
                    answerHeading.post {
                        if (isAttachedToWindow && body.visibility == VISIBLE) {
                            answerHeading.requestRectangleOnScreen(Rect(0, 0, answerHeading.width, answerHeading.height), true)
                        }
                    }
                }, { error ->
                    operation.stage("answer_received", "error")
                    val message = if (error is ApiException && error.status == 401)
                        "로그인이 만료되었어요. 질문은 유지돼요. 다시 로그인해 주세요."
                    else ApiFailureMessages.failure(ApiFailureMessages.Task.POST_QUESTION, error)?.text
                        ?: (error as? ApiException)?.message ?: ApiFailureMessages.Task.POST_QUESTION.let { it.title + "\n" + it.next }
                    composer.showError(message)
                })
            }
        }
    }

    override fun onDetachedFromWindow() {
        if (pending) telemetryOperation?.stage("screen_shown", "cancelled")
        generation++; task?.cancel(true); task = null
        pending = false; hideWaiting()
        composer.setSending(false)
        super.onDetachedFromWindow()
    }

    /** The answer can take several seconds, so the wait is shown where the answer will appear. */
    private fun showWaiting() {
        hideWaiting()
        waiting = ui.waiting(dialogue, "토닥이가 답변을 찾고 있어요.", large).also { row ->
            row.post { if (row.isAttachedToWindow) row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true) }
        }
    }

    private fun hideWaiting() {
        waiting?.let { dialogue.removeView(it) }; waiting = null
    }
}
