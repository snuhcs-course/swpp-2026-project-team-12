package kr.talkdock.app.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import kr.talkdock.app.BuildConfig
import kr.talkdock.app.data.ApiClient
import kr.talkdock.app.data.ApiException
import kr.talkdock.app.data.ApiFailureMessages
import kr.talkdock.app.data.Telemetry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService

/**
 * Full-screen 문제 신고 form. What happened is the tester's own words; the app adds version, device,
 * screen and recent telemetry IDs, and the screenshot only when the tester ticks the box.
 */
class BugReportDialog(
    private val activity: Activity,
    private val ui: Ui,
    private val large: Boolean,
    private val client: () -> ApiClient,
    private val executor: ExecutorService,
    /** Where the report was opened: the screen name, and for an error dialog the failed task and its cause. */
    private val screen: String,
    private val source: String,
    private val failure: ApiFailureMessages.Failure? = null,
    private val screenshot: Bitmap? = null,
) {
    private companion object { const val EMPTY_DESCRIPTION = "어떤 문제가 있었는지 적어 주세요." }
    private val dialog = Dialog(activity)
    private val page = ui.column(24).apply { setBackgroundColor(ui.milk) }
    private val input = ui.input(LinearLayout(activity), "", "예: 사진을 올리면 화면이 멈춰요", multiline = true).apply {
        (parent as? LinearLayout)?.removeView(this)
        filters = arrayOf(InputFilter.LengthFilter(2000))
        minLines = 4; textSize = if (large) 22f else 18f
        // "적어 주세요" no longer applies once something is written.
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                val message = this@BugReportDialog.error  // not EditText.error, which `this` would resolve to
                if (!s.isNullOrBlank() && message.text.toString() == EMPTY_DESCRIPTION) message.visibility = View.GONE
            }
        })
    }
    private val attach = CheckBox(activity).apply {
        text = "지금 화면을 함께 보내기"; textSize = if (large) 20f else 16f; setTextColor(ui.ink)
        isChecked = false; minHeight = ui.dp(48)
    }
    private val error = ui.text("", if (large) 20f else 16f, color = ui.coralDeep).apply {
        visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private lateinit var send: android.widget.Button
    private var waiting: View? = null

    fun show() {
        val title = ui.row()
        title.addView(ui.text("문제 신고하기", if (large) 28f else 24f, true), LinearLayout.LayoutParams(0, -2, 1f))
        title.addView(ui.iconButton("close", "신고 닫기") { dialog.dismiss() })
        page.addView(title)
        ui.gap(page, 8)
        ui.label(page, "어떤 문제가 있었는지 알려 주세요.\n개발팀이 읽고 고칠게요.", if (large) 21f else 17f, color = ui.muted)
        failure?.let {
            ui.gap(page, 12)
            ui.note(page, "방금 생긴 문제: ${it.title}", large)
        }
        ui.gap(page, 16)
        page.addView(input, LinearLayout.LayoutParams(-1, -2))
        ui.gap(page, 16)
        if (screenshot != null) {
            // The preview sits beside the checkbox and its notice, so ticking the box adds little height
            // and 보내기 stays on the first screen, also with large text.
            val row = ui.row().apply { gravity = Gravity.TOP }
            val left = ui.column()
            left.addView(attach)
            ui.gap(left, 4)
            ui.label(left, "화면에 가족 사진이나 글이 보이면 그대로 전송돼요.", if (large) 18f else 14f, color = ui.muted)
            row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            val preview = ImageView(activity).apply {
                setImageBitmap(screenshot); adjustViewBounds = true; visibility = View.GONE
                maxHeight = ui.dp(if (large) 150 else 130)
                contentDescription = "함께 보낼 화면"
                background = ui.shape(ui.paper, 8, stroke = true); setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3))
            }
            row.addView(preview, LinearLayout.LayoutParams(-2, -2).apply { marginStart = ui.dp(12) })
            page.addView(row, LinearLayout.LayoutParams(-1, -2))
            attach.setOnCheckedChangeListener { _, checked -> preview.visibility = if (checked) View.VISIBLE else View.GONE }
            ui.gap(page, 20)
        }
        ui.label(page, "앱 버전, 휴대폰 종류, 최근 오류 기록이 함께 전송돼요. 개발팀만 볼 수 있어요.",
            if (large) 18f else 14f, color = ui.muted)
        page.addView(error, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(16) })
        ui.gap(page, 16)
        send = ui.button(page, "보내기", height = if (large) 76 else 56) { submit() }
        ui.gap(page, 8)
        ui.ghost(page, "취소", if (large) 64 else 48) { dialog.dismiss() }

        dialog.setContentView(ScrollView(activity).apply { addView(page) })
        dialog.show()
        dialog.window?.setBackgroundDrawable(ColorDrawable(ui.milk))
        dialog.window?.setLayout(-1, -1)
    }

    private fun context(): JSONObject = JSONObject()
        .put("screen", screen).put("source", source)
        .put("app_version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        .put("os_version", "Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})")
        .put("elder_mode", large)
        .put("failed_task", failure?.task?.name.orEmpty())
        .put("failure_cause", failure?.cause?.name.orEmpty())
        .put("recent_events", JSONArray(Telemetry.recentEvents().map { JSONObject(it) }))

    private fun submit() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) { showError(EMPTY_DESCRIPTION); input.requestFocus(); return }
        setSending(true)
        val image = if (attach.isChecked) screenshot else null
        executor.execute {
            val result = runCatching {
                val file = image?.let { bitmap ->
                    File.createTempFile("report-", ".jpg", activity.cacheDir).also { file ->
                        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    }
                }
                try { client().report(text, context(), file) } finally { file?.delete() }
            }
            activity.runOnUiThread {
                if (activity.isDestroyed || !dialog.isShowing) return@runOnUiThread
                setSending(false)
                result.fold({
                    dialog.dismiss()
                    Toast.makeText(activity, "신고를 보냈어요. 고맙습니다!", Toast.LENGTH_LONG).show()
                }, { problem ->
                    val task = ApiFailureMessages.Task.BUG_REPORT
                    showError(ApiFailureMessages.failure(task, problem)?.text
                        ?: (problem as? ApiException)?.message ?: (task.title + "\n" + task.next))
                })
            }
        }
    }

    private fun showError(message: String) {
        error.text = message; error.visibility = View.VISIBLE
    }

    private fun setSending(value: Boolean) {
        input.isEnabled = !value; attach.isEnabled = !value; send.isEnabled = !value
        if (value) {
            error.visibility = View.GONE
            waiting = ui.waiting(page, "신고를 보내고 있어요.", large).also { row ->
                page.removeView(row); page.addView(row, page.indexOfChild(send))
            }
        } else waiting?.let { page.removeView(it) }.also { waiting = null }
    }
}
