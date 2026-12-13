package kr.talkdock.app.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** A vertically scrolling post; expanding text never rebuilds or moves the feed. */
class FeedPostCard(
    context: Context, private val ui: Ui, val post: JSONObject, private val elder: Boolean,
    author: (LinearLayout, JSONObject) -> Unit,
    photos: (LinearLayout, JSONObject) -> Unit,
    val audio: InlinePostAudio,
    comment: () -> Unit, voice: () -> Unit, open: () -> Unit,
) : LinearLayout(context) {
    val comments = ui.column()
    var commentsLoaded = false
    var commentsLoading = false
    private val commentLabel = ui.text("", if (elder) 21f else 16f)
    private var commentAction: View? = null
    /** Standard mode shows the comment count inside the comment icon's speech bubble. */
    private var commentIcon: IconView? = null
    /** The card's 댓글 달기 button, for the elderly reply tutorial. */
    val replyAction: View? get() = commentAction
    /** The card's 소식 듣기 button, for the elderly tutorial. */
    var listenAction: View? = null
        private set
    /** Elderly mode replies inside the card instead of opening the detail screen. */
    private val replySlot = ui.column()
    var reply: ElderReplyPanel? = null
        private set
    val replyOpen get() = reply?.parent != null
    val replyInUse get() = replyOpen && reply?.inUse == true

    private val commentSaved = CommentSavedNotice(ui, true)

    init {
        isClickable = true; isFocusable = true; contentDescription = "소식과 댓글 자세히 보기"
        setOnClickListener { open() }
        orientation = VERTICAL
        tag = "feed-post:${post.getInt("id")}"; background = ui.shape(ui.paper, 24, stroke = true)
        setPadding(ui.dp(16), ui.dp(18), ui.dp(16), ui.dp(18))
        author(this, post); photos(this, post)
        val caption = ui.text(post.optString("caption"), if (elder) 23f else 18f).apply {
            tag = "feed-caption"
            setLineSpacing(ui.dp(3).toFloat(), 1.2f)
        }
        val actions = ui.row().apply { setPadding(0, ui.dp(12), 0, ui.dp(10)) }
        fun action(label: String, symbol: String, callback: () -> Unit): View {
            val box = ui.column(8).apply {
                gravity = Gravity.CENTER; minimumHeight = ui.dp(if (elder) 94 else 48)
                isClickable = true; isFocusable = true; contentDescription = label
                if (elder) background = ui.shape(if (symbol == "listen") ui.sky else ui.coral, 20)
                setOnClickListener { callback() }
            }
            val icon = IconView(context, symbol, if (symbol == "listen") ui.skyDeep else ui.coralDeep)
            if (!elder && symbol == "comment") { commentIcon = icon; icon.badge = countBadge(post.optInt("comment_count")) }
            box.addView(icon, LayoutParams(ui.dp(if (elder) 34 else 26), ui.dp(if (elder) 34 else 26)))
            if (elder && symbol == "comment") {
                commentLabel.text = label; commentLabel.gravity = Gravity.CENTER
                box.addView(commentLabel)
            } else if (elder) box.addView(ui.text(label, 21f).apply { gravity = Gravity.CENTER })
            actions.addView(box, LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(4) })
            return box
        }
        commentAction = action(if (elder) "댓글 달기" else "댓글 ${post.optInt("comment_count")}", "comment", comment)
        if (!elder) action("말로 댓글", "mic", voice)
        listenAction = action("소식 듣기", "listen") { audio.togglePlayback() }
        if (!elder) addView(actions)
        if (caption.text.isNotBlank()) {
            addView(caption, LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            if (!elder) {
                var expanded = false
                caption.maxLines = 2; caption.ellipsize = android.text.TextUtils.TruncateAt.END
                val more = ui.text("더보기", 17f, true, ui.coralDeep).apply {
                    visibility = GONE
                    minimumHeight = ui.dp(44); gravity = Gravity.CENTER_VERTICAL
                    isClickable = true; isFocusable = true; contentDescription = "게시글 전체 보기"
                    setOnClickListener { expanded = true; caption.maxLines = Int.MAX_VALUE; caption.ellipsize = null; visibility = GONE }
                    addView(this)
                }
                caption.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    if (!expanded) caption.layout?.let { layout ->
                        val overflow = layout.lineCount > 2 || (layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0)
                        more.visibility = if (overflow) VISIBLE else GONE
                    }
                }
            }
        }
        if (elder) addView(actions)
        addView(audio, LayoutParams(-1, -2))
        if (elder) {
            addView(replySlot, LayoutParams(-1, -2))
            addView(commentSaved, LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
            addView(comments, LayoutParams(-1, -2).apply { topMargin = ui.dp(14) })
            ui.label(comments, "가족의 댓글을 불러올게요.", 18f, color = ui.muted)
        }
    }

    fun showCommentSaved() {
        if (elder) commentSaved.show()
    }

    fun showReply(panel: ElderReplyPanel) {
        commentSaved.dismiss()
        reply = panel
        if (panel.parent !== replySlot) { (panel.parent as? LinearLayout)?.removeView(panel); replySlot.addView(panel, LayoutParams(-1, -2)) }
        commentAction?.isSelected = true
    }

    fun hideReply() {
        reply?.cancel(); replySlot.removeAllViews()
        commentAction?.isSelected = false
    }

    fun showComments(items: List<JSONObject>) {
        commentsLoaded = true; commentsLoading = false; comments.removeAllViews()
        ui.label(comments, "댓글 ${items.size}", 22f, true)
        ui.gap(comments, 12)
        if (items.isEmpty()) ui.label(comments, "첫 댓글을 남겨 주세요.", 19f, color = ui.muted)
        items.forEach { item ->
            ui.commentBubble(comments, item.optString("author_name") + " · " + item.optString("relationship"),
                item.optString("text"), 21f, if (elder) 20f else 16f)
        }
        commentLabel.text = if (elder) "댓글 달기" else "댓글 ${items.size}"
        commentAction?.contentDescription = commentLabel.text
        commentIcon?.badge = countBadge(items.size)
    }

    /** Nothing for no comments, so an empty bubble still reads as "write a comment". */
    private fun countBadge(count: Int) = when {
        count <= 0 -> null
        count > 99 -> "99+"
        else -> count.toString()
    }

    fun commentsFailed(retry: () -> Unit) {
        commentsLoading = false; commentsLoaded = true; comments.removeAllViews()
        ui.label(comments, "댓글을 불러오지 못했어요.", 18f, color = ui.muted)
        ui.ghost(comments, "댓글 다시 불러오기") { commentsLoaded = false; retry() }
    }
}
