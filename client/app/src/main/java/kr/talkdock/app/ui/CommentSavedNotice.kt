package kr.talkdock.app.ui

import android.widget.FrameLayout

internal class CommentSavedNotice(ui: Ui, large: Boolean) : FrameLayout(ui.context) {
    private val fade = Runnable {
        animate().alpha(0f).setDuration(250L).withEndAction {
            visibility = GONE
            alpha = 1f
        }.start()
    }

    init {
        visibility = GONE
        addView(ui.savedNotice("댓글을 남겼어요", large), LayoutParams(-1, -2))
    }

    fun show() {
        removeCallbacks(fade)
        animate().cancel()
        alpha = 1f
        visibility = VISIBLE
        postDelayed(fade, 3_000L)
    }

    fun dismiss() {
        removeCallbacks(fade)
        animate().cancel()
        visibility = GONE
        alpha = 1f
    }

    override fun onDetachedFromWindow() {
        dismiss()
        super.onDetachedFromWindow()
    }
}
