package kr.talkdock.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.core.content.FileProvider
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kr.talkdock.app.data.*
import kr.talkdock.app.notifications.PushRegistration
import kr.talkdock.app.notifications.TodakNotifications
import kr.talkdock.app.device.Recorder
import kr.talkdock.app.device.TutorialLine
import kr.talkdock.app.device.TutorialNarrator
import kr.talkdock.app.device.Speaker
import kr.talkdock.app.ui.PhotoLetterDeck
import kr.talkdock.app.ui.VoiceRecordingView
import kr.talkdock.app.ui.IconView
import kr.talkdock.app.ui.FeedCalendarSheet
import kr.talkdock.app.ui.CommentComposer
import kr.talkdock.app.ui.CommentSheetView
import kr.talkdock.app.ui.ElderReplyPanel
import kr.talkdock.app.ui.BugReportDialog
import kr.talkdock.app.ui.PostQuestionPanel
import kr.talkdock.app.ui.FamilyMemoryPanel
import kr.talkdock.app.ui.FloatingAssistantView
import kr.talkdock.app.ui.AssistantBubbleMenu
import kr.talkdock.app.ui.ReplyAudioButton
import kr.talkdock.app.ui.InlinePostAudio
import kr.talkdock.app.ui.Ui
import kr.talkdock.app.ui.FamilyTreeView
import kr.talkdock.app.ui.PhotoPickerActivity
import kr.talkdock.app.ui.PhotoAttachmentSheet
import kr.talkdock.app.ui.PhotoCarousel
import kr.talkdock.app.ui.ViewportPhotoLoader
import kr.talkdock.app.ui.DraftPhotoStrip
import kr.talkdock.app.ui.PostVoiceInput
import kr.talkdock.app.ui.TodakArtView
import kr.talkdock.app.ui.TodakWaitingView
import kr.talkdock.app.ui.PostingStatusView
import kr.talkdock.app.ui.DailyQuestionPanel
import kr.talkdock.app.ui.DailyQuestionEntryView
import kr.talkdock.app.ui.FeedPostCard
import kr.talkdock.app.ui.TutorialCue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** One activity owns navigation; all remote work runs away from the UI thread. */
class MainActivity : ComponentActivity() {
    private lateinit var ui: Ui
    private lateinit var sessions: SessionStore
    /** Unfinished posts, unsent comments and past questions, kept only on this phone. */
    private lateinit var drafts: LocalDrafts
    /** Family room the open post draft was started in, so a room switch saves it there. */
    private var postDraftScope: PostingScope? = null
    private lateinit var root: FrameLayout
    private lateinit var page: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var speaker: Speaker
    private var recorder: Recorder? = null
    private var recording: File? = null
    private val network = Executors.newSingleThreadExecutor()
    // Its own queue, so a report still goes out while a slow request holds `network`.
    private val reportSender = Executors.newSingleThreadExecutor()
    // Slow AI explanations must not queue ordinary comment requests behind them.
    private val summaries = Executors.newFixedThreadPool(2)
    private val questions = Executors.newFixedThreadPool(2)
    private var activePostAudio: InlinePostAudio? = null
    private var detailPostAudio: InlinePostAudio? = null
    private enum class PostAudioAction { LISTEN, SUMMARY }
    private var replyPreview: ReplyAudioButton? = null
    private var memoryPanel: FamilyMemoryPanel? = null
    private var memoryTabState: Bundle? = null
    private var memoryReturn: Bundle? = null
    private var calendarDialog: Dialog? = null
    private var assistant: FloatingAssistantView? = null
    private var assistantDialog: Dialog? = null
    private var assistantMenu: AssistantBubbleMenu? = null
    private var assistantViewport: View? = null
    private var assistantPost: JSONObject? = null
    private var detailCard: View? = null
    private val feedPostTargets = mutableListOf<Pair<View, JSONObject>>()
    private lateinit var imageLoader: ViewportPhotoLoader
    private var session: JSONObject? = null
    private var room = JSONObject()
    private var screen = "welcome"
    private lateinit var startupOperation: Telemetry.Operation
    private var voiceOperation: Telemetry.Operation? = null
    private var awaitingVoicePermission = false
    private var pushDestination: Pair<Telemetry.Operation, String>? = null
    private var firstFeedObserved = false
    private val pendingPostTelemetry = mutableMapOf<Int, Telemetry.Operation>()
    private val voiceSamples = Executors.newFixedThreadPool(2)
    private val sampleCache = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Future<ByteArray>>()
    private var sampleGeneration = 0
    private var resetVoicePreview: (() -> Unit)? = null
    private fun stopVoicePreview() {
        sampleGeneration++
        resetVoicePreview?.invoke()
        speaker.stop()
    }
    private var pageNumber = 0
    private var busy = false
    private var pendingPush: Map<String, String>? = null
    private var feedNotice: View? = null
    private val pushPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        PushRegistration.sync(this)
    }
    private var maintenanceDialog: Dialog? = null
    private var foreground = false
    private val feedCards = mutableListOf<FeedPostCard>()
    private val feedCommentCache = mutableMapOf<Int, List<JSONObject>>()
    private val feedComments = Executors.newFixedThreadPool(2)
    private val feedUpdates = Executors.newSingleThreadExecutor()
    private var feedSnapshot: JSONObject? = null
    private var feedSnapshotScope: String? = null
    private var feedRequest = 0
    private fun feedScope() = "${sessions.serverUrl()}:${session?.optInt("user_id")}:${session?.optString("token")}:${room.optInt("id")}"
    private fun clearFeedSnapshot() { feedSnapshot = null; feedSnapshotScope = null; feedRequest++ }
    private var commentsDialog: Dialog? = null
    private lateinit var outgoing: OutgoingPosts
    private var pagePostingStatus: PostingStatusView? = null
    private var sheetPostingStatus: PostingStatusView? = null
    private class CommentTarget(val postId: Int, val composer: CommentComposer, val update: (List<JSONObject>) -> Unit)
    private var commentTarget: CommentTarget? = null
    private var pendingCommentNotice: Int? = null
    private val commentRefreshes = mutableMapOf<Int, Int>()
    private var commentRefresh = 0
    private var pendingReplyPanel: ElderReplyPanel? = null
    private var pendingMemoryPanel: FamilyMemoryPanel? = null
    /** Elderly tab tour step: day-listen, day-previous, memory-example, memory-listen or memory-voice. */
    private var tabTour: String? = null
    /** Elderly guide: the 댓글 달기 cue waits until the first post has been heard (or stopped). */
    private var listenCueWaiting = false
    // LISTEN, LISTEN_COMMENT and ASK are the elderly first guide: listen, reply, ask, then write.
    private enum class GuideStep { READ, READING, COMPOSE, WRITING, REPLY, REPLYING, LISTEN, LISTEN_COMMENT, ASK }
    private var guideStep: GuideStep? = null
    /** Elderly first guide: the reply opened from 댓글 달기 leads on to 소식 물어보기 once sent or closed. */
    private var askAfterReply = false
    private var guideRoom = ""
    private var guidePostId = -1
    private var guideCue: TutorialCue? = null
    private var guideHelp: View? = null
    private var guideControls: LinearLayout? = null
    private var guideVolume: ImageButton? = null
    private lateinit var narrator: TutorialNarrator
    private var feedReady = false
    /** Where Back from a post opened in the day view goes: "digest" (the day tab) or "story" (that day's story). */
    private var digestReturn: String? = null
    private var feedPostId: Int? = null
    private var feedScrollY = 0
    private var feedAnchorId: Int? = null
    private var feedAnchorOffset = 0
    private var restoreFeedScroll = false
    private var pageScroll: ScrollView? = null
    private var dailyPanel: DailyQuestionPanel? = null
    private var dailyQuestionState: Bundle? = null
    private var dailyVoicePurpose: String? = null
    private var dailyEntry: DailyQuestionEntryView? = null
    private var dailyStatus: JSONObject? = null
    private var profileMenuDialog: Dialog? = null
    private var assistantShade: View? = null
    private var voiceControlLabel: TextView? = null
    private var voiceWave: VoiceRecordingView? = null
    private var voiceStartedAt = 0L
    private var selectedPost: JSONObject? = null
    private var photo: File? = null
    private val extraPhotos = mutableListOf<File>()
    private var pendingPhoto: File? = null
    private var photoAttachmentSheet: PhotoAttachmentSheet? = null
    private var caption = ""
    private var captionInput: EditText? = null
    private var postVoiceInput: PostVoiceInput? = null
    private var postVoiceText = ""
    private var draftPhotoIndex = 0
    private var recognized = ""
    private var voiceFromDetail = false
    private var voiceStatus: TextView? = null
    private var voiceText: TextView? = null
    private var voiceButton: Button? = null
    private var joinRoom = JSONObject()
    private var invitation = JSONObject()
    private var treeDraft: FamilyTreeDraft? = null
    private var digestDate = LocalDate.now(ZoneId.of("Asia/Seoul")).toString()
    private var currentBack: (() -> Unit)? = null
    /** The tab behind settings and account/room screens, scoped to the same signed-in family. */
    private var mainTab = "home"
    private var mainTabScope: String? = null
    // Refreshing the same account's authentication token must not discard its tab history.
    private fun mainTabOwner() = "${sessions.serverUrl()}:${session?.optInt("user_id")}:${room.optInt("id")}"
    private val large get() = session?.optBoolean("large", false) ?: false
    private val api get() = apiClient(session?.optString("token", "") ?: "", sessions.serverUrl(),
        room.optInt("id").takeIf { room.has("id") })
    private fun apiClient(token: String = "", baseUrl: String = sessions.serverUrl(), roomId: Int? = null) =
        ApiClient(token, baseUrl, roomId) { runOnUiThread { showMaintenance() } }
    private val cameraCode = 10
    // Photos have no byte limit (the server re-encodes them); this only matches the server's pixel guard.
    private val maxPhotoPixels = 100_000_000L
    private val microphoneCode = 12
    private val photoPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val uris = result.data?.getStringArrayListExtra(PhotoPickerActivity.RESULT_URIS)
            .orEmpty().map { Uri.parse(it) }.distinct()
        acceptPickedPhotos(uris)
    }

    private fun acceptPickedPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        caption = captionInput?.text?.toString() ?: caption
        // Preserve the gallery's tap order all the way through multipart upload.
        if (selectedPhotos().size + uris.size > 5) {
            toast("사진은 모두 5장까지 추가할 수 있어요. 먼저 첨부 사진을 빼 주세요.")
            return
        }
        async({ copyGalleryPhotos(uris) }, "선택한 사진을 확인하고 있어요.", task = ApiFailureMessages.Task.PHOTO_PICK) { files ->
            val combined = selectedPhotos() + files
            photo = combined.first(); extraPhotos.clear(); extraPhotos.addAll(combined.drop(1)); composer()
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Telemetry.initialize(applicationContext)
        // Restore the saved screen mode first, so app_start's events already carry elder_mode.
        sessions = SessionStore(this); session = sessions.current()
        Telemetry.mode(session?.optBoolean("large", false))
        startupOperation = Telemetry.start("app_start")
        startupOperation.stage("app_created", fields = mapOf("reason" to if (state == null) "cold" else "recreated"))
        ui = Ui(this); drafts = LocalDrafts(this)
        outgoing = ViewModelProvider(this)[OutgoingPosts::class.java]
        outgoing.onChange = ::updatePosting
        pendingPush = state?.getString("pendingPush")?.let { saved ->
            val data = JSONObject(saved); data.keys().asSequence().associateWith { data.getString(it) }
        } ?: if (state == null) pushData(intent) else null
        TodakNotifications.channels(this)
        session?.optJSONObject("room")?.let { room = it }
        root = FrameLayout(this).apply { setBackgroundColor(ui.milk) }
        setContentView(root)
        imageLoader = ViewportPhotoLoader(root)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, maxOf(safe.bottom, keyboard.bottom))
                insets
            }
        } else {
            root.fitsSystemWindows = true
        }
        speaker = Speaker { toast(it) }
        narrator = TutorialNarrator(this, currentClient = { api }) {
            foreground && activePostAudio?.isPlaying != true && replyPreview?.isSelected != true &&
                recorder?.active != true && !isFinishing && !isDestroyed
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (assistantDialog?.isShowing == true) { assistantDialog?.dismiss(); return }
                if (profileMenuDialog?.isShowing == true) { profileMenuDialog?.dismiss(); return }
                if (assistantMenu != null) { closeAssistantMenu(); return }
                if (busy) { toast("잠시만 기다려 주세요."); return }
                currentBack?.invoke() ?: finish()
            }
        })
        photo = state?.getString("photo")?.let { File(it) }?.takeIf { it.exists() }
        extraPhotos.addAll(state?.getStringArrayList("extraPhotos").orEmpty().map { File(it) }.filter { it.exists() })
        pendingPhoto = state?.getString("pendingPhoto")?.let { File(it) }
        caption = state?.getString("caption", "") ?: ""
        postVoiceText = state?.getString("postVoiceText", "") ?: ""
        draftPhotoIndex = state?.getInt("draftPhotoIndex") ?: 0
        selectedPost = state?.getString("post")?.let { JSONObject(it) }
        feedPostId = state?.getInt("feedPostId", -1)?.takeIf { it > 0 }
        feedScrollY = state?.getInt("feedScrollY") ?: 0
        feedAnchorId = state?.getInt("feedAnchorId", -1)?.takeIf { it > 0 }
        feedAnchorOffset = state?.getInt("feedAnchorOffset") ?: 0
        digestReturn = state?.getString("digestReturn")
        restoreFeedScroll = state?.getBoolean("restoreFeedScroll", false) ?: false
        dailyQuestionState = state?.getBundle("dailyQuestion")?.takeIf {
            it.getInt("userId", -1) == session?.optInt("user_id") && it.getInt("roomId", -1) == room.optInt("id", -1) &&
                it.getString("server") == sessions.serverUrl()
        }
        dailyVoicePurpose = state?.getString("dailyVoicePurpose")
        digestDate = state?.getString("digestDate") ?: digestDate
        mainTab = state?.getString("mainTab")?.takeIf { it in setOf("home", "digest", "memories") } ?: "home"
        mainTabScope = state?.getString("mainTabScope")
        if (state != null && state.getString("guideRoom") == replyKey()) {
            guideRoom = replyKey()
            guideStep = state.getString("guideStep")?.let { GuideStep.valueOf(it) }
            guidePostId = state.getInt("guidePostId", -1)
            askAfterReply = state.getBoolean("askAfterReply", false)
        }
        val restoredScreen = state?.getString("screen")
        memoryTabState = matchingMemoryState(state?.getBundle("memories"))
        val restoredMemoryReturn = matchingMemoryState(state?.getBundle("memoryReturn"))
        if (restoredScreen in listOf("tree", "profile") && state?.getString("joinRoom") != null) {
            joinRoom = JSONObject(state.getString("joinRoom")!!)
            invitation = JSONObject(state.getString("invitation")!!)
            treeDraft = FamilyTreeDraft(joinRoom.getJSONObject("tree")).apply {
                state.getString("treeDraft")?.let { restore(JSONObject(it)) }
            }
        }
        fun restoreScreen() {
            if (treeDraft != null) {
                if (restoredScreen == "tree") { tree(); return }
                if (restoredScreen == "profile" && treeDraft?.selectedId != null) { profile(); return }
            }
            if (!room.has("id")) { stashPostDraft(); selectedPost = null; roomChoice(); return }
            when {
            restoredScreen == "dailyQuestion" || (restoredScreen == "voice" && dailyVoicePurpose != null) -> {
                dailyVoicePurpose = null; dailyQuestions(dailyQuestionState)
            }
            restoredScreen == "memories" -> familyMemories()
            restoredScreen == "digest" -> digest()
            restoredScreen == "story" -> digestStory()
            restoredScreen == "members" -> members()
            restoredScreen == "familyTree" -> familyTree()
            restoredScreen == "post" || restoredScreen == "camera" -> composer()
            restoredScreen == "detail" && selectedPost != null -> detail(selectedPost!!, returnToMemories = restoredMemoryReturn)
            restoredScreen == "senior" && selectedPost != null -> detail(selectedPost!!, returnToMemories = restoredMemoryReturn)
            session != null && session?.optJSONObject("room") != null -> home()
            session != null -> roomChoice()
            else -> welcome()
            }
        }
        val savedAccount = session
        if (savedAccount == null) {
            welcome()
            network.execute { runCatching { apiClient().request("test_reply/", readTimeoutMillis = 10_000) } }
        }
        else {
            val previousRoom = room.optInt("id", -1)
            val big = large
            navigation("가족방 확인", name = "roomSync")
            async({ loadRoom(JSONObject(savedAccount.toString())) }, "가족방을 확인하고 있어요.") { current ->
                saveSession(current, big)
                if (previousRoom != room.optInt("id", -1)) {
                    stashPostDraft(); selectedPost = null
                    if (room.has("id")) home() else roomChoice()
                } else restoreScreen()
            }
        }
        updatePosting()
    }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        pendingPush?.let { out.putString("pendingPush", JSONObject(it).toString()) }
        out.putString("guideRoom", guideRoom)
        out.putString("guideStep", guideStep?.name)
        out.putInt("guidePostId", guidePostId)
        out.putBoolean("askAfterReply", askAfterReply)
        out.putString("screen", screen); out.putString("photo", photo?.absolutePath)
        out.putStringArrayList("extraPhotos", ArrayList(extraPhotos.map { it.absolutePath }))
        out.putString("pendingPhoto", pendingPhoto?.absolutePath)
        out.putString("caption", captionInput?.text?.toString() ?: caption)
        out.putString("postVoiceText", postVoiceText)
        out.putInt("draftPhotoIndex", draftPhotoIndex)
        out.putString("post", selectedPost?.toString())
        out.putInt("feedPostId", feedPostId ?: -1)
        out.putInt("feedScrollY", if (screen == "home") pageScroll?.scrollY ?: 0 else feedScrollY)
        val readingAnchor = if (screen == "home") feedCards.firstOrNull { it.bottom > (pageScroll?.scrollY ?: 0) } else null
        out.putInt("feedAnchorId", readingAnchor?.post?.optInt("id") ?: feedAnchorId ?: -1)
        out.putInt("feedAnchorOffset", readingAnchor?.let { it.top - (pageScroll?.scrollY ?: 0) } ?: feedAnchorOffset)
        out.putString("digestReturn", digestReturn)
        out.putBoolean("restoreFeedScroll", restoreFeedScroll || screen == "home")
        out.putBundle("dailyQuestion", dailyPanel?.snapshot() ?: dailyQuestionState)
        out.putString("dailyVoicePurpose", dailyVoicePurpose)
        out.putString("digestDate", digestDate)
        out.putString("mainTab", mainTab)
        out.putString("mainTabScope", mainTabScope)
        rememberMemories()?.let { out.putBundle("memories", it) }
        matchingMemoryState(memoryReturn)?.let { out.putBundle("memoryReturn", it) }
        if (screen in listOf("tree", "profile")) {
            out.putString("joinRoom", joinRoom.toString()); out.putString("invitation", invitation.toString())
            out.putString("treeDraft", treeDraft?.payload()?.toString())
        }
    }
    override fun onResume() {
        super.onResume()
        foreground = true
        PushRegistration.sync(this)
        root.post { openPushIfReady() }
        updateAssistantContext()
        if (screen == "home" && feedReady && guideCue == null) offerHelp()
        scheduleReplyCheck()
    }
    override fun onStop() {
        if (screen == "post") savePostDraft()
        super.onStop()
    }
    override fun onPause() {
        postVoiceInput?.pauseRecording()
        narrator.interrupt()
        closeAssistantMenu()
        guideHandler.removeCallbacks(checkForReply)
        foreground = false
        stopVoicePreview()
        if (recorder?.active == true) {
            voiceState("말하기 시작", false)
            voiceStatus?.text = "녹음이 중단됐어요. 다시 말하기 시작을 눌러 주세요."
        }
        super.onPause(); stopPostAudio(); replyPreview?.stop(); speaker.stop(); recorder?.cancel()
    }
    override fun onDestroy() {
        outgoing.onChange = null
        clearCue()
        narrator.close()
        photoAttachmentSheet?.dismiss(); photoAttachmentSheet = null
        maintenanceDialog?.dismiss(); maintenanceDialog = null
        closeAssistantMenu()
        assistantDialog?.dismiss(); profileMenuDialog?.dismiss(); calendarDialog?.dismiss(); commentsDialog?.dismiss()
        stopPostAudio(); replyPreview?.stop(); summaries.shutdownNow(); questions.shutdownNow(); feedComments.shutdownNow(); feedUpdates.shutdownNow()
        voiceSamples.shutdownNow(); sampleCache.clear()
        speaker.close(); recorder?.close(); recording?.delete(); network.shutdownNow(); reportSender.shutdownNow(); imageLoader.close()
        super.onDestroy()
    }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingPush = pushData(intent)
        openPushIfReady()
    }

    private fun pushData(intent: Intent?): Map<String, String>? {
        if (intent?.getBooleanExtra(TodakNotifications.EXTRA, false) != true) return null
        return listOf("event_id", "binding", "user_id", "room_id", "post_id", "question_id", "kind")
            .associateWith { intent.getStringExtra(it).orEmpty() }
    }

    private fun configurePush() {
        PushRegistration.sync(this)
        if (session == null || android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val preferences = getSharedPreferences("talkdock-push-permission", MODE_PRIVATE)
        if (!preferences.getBoolean("asked", false)) {
            preferences.edit().putBoolean("asked", true).apply()
            pushPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openPushIfReady() {
        val data = pendingPush ?: return
        if (busy || session == null || screen in setOf("roomSync", "login", "register", "welcome")) return
        pendingPush = null
        if (!TodakNotifications.matchesAccount(this, data)) return
        val targetRoom = data["room_id"]?.toIntOrNull()?.takeIf { it > 0 } ?: return
        val targetPost = data["post_id"]?.toIntOrNull()?.takeIf { it > 0 } ?: return
        val targetQuestion = data["question_id"]?.toIntOrNull()?.takeIf { it > 0 }
        val pushOperation = Telemetry.start("notification_open")
        pushOperation.stage("notification_opened", fields = mapOf("notification_id" to data["event_id"].orEmpty()))
        val account = JSONObject(session!!.toString())
        val client = apiClient(account.getString("token"), roomId = targetRoom).tracked(pushOperation)
        async({
            val target = client.request("families/current/")
            val post = if (targetQuestion == null) client.request("posts/$targetPost/") else null
            target to post
        }, "알림의 이야기를 열고 있어요.", task = ApiFailureMessages.Task.NOTIFICATION, failure = handled@{ error ->
            if (error is ApiException && error.status == 401) return@handled false  // shared re-login flow
            // The current screen stays. A connection or server failure can reopen the same notification;
            // a server explanation (e.g. the post was deleted) is shown as is.
            val task = ApiFailureMessages.Task.NOTIFICATION
            val failure = ApiFailureMessages.failure(task, error)
            val dialog = AlertDialog.Builder(this).setTitle(task.title)
            if (error is ApiException && failure == null) dialog.setMessage(error.message).setPositiveButton("확인", null)
            else dialog.setMessage(failure?.body ?: (ApiFailureMessages.UNEXPECTED + "\n" + task.next))
                .setPositiveButton("다시 열기") { _, _ -> pendingPush = data; openPushIfReady() }
                .setNegativeButton("닫기", null)
                .setNeutralButton("문제 신고") { _, _ -> openBugReport("notification_error", failure) }
            dialog.show()
            true
        }) { (target, post) ->
            if (room.optInt("id") != targetRoom) resetRoomState()
            saveSession(account.put("room", target), large)
            if (targetQuestion != null) {
                pushDestination = pushOperation to data["event_id"].orEmpty()
                dailyQuestions(saved = null, questionId = targetQuestion)
            }
            else if (post != null) detail(post, focusComment = data["kind"] == "comment")
            if (targetQuestion == null) root.post { pushOperation.stage("destination_shown", fields = mapOf("notification_id" to data["event_id"].orEmpty())) }
        }
    }
    private fun json(vararg pairs: Pair<String, Any>) = JSONObject().apply { pairs.forEach { put(it.first, it.second) } }
    private fun objects(array: JSONArray): List<JSONObject> = (0 until array.length()).map { array.getJSONObject(it) }
    private fun navigation(title: String, back: (() -> Unit)? = null, name: String) {
        if (name in setOf("home", "digest", "memories")) {
            mainTab = name
            mainTabScope = mainTabOwner()
        }
        postVoiceInput?.close(); postVoiceInput = null
        guideHandler.removeCallbacks(checkForReply)
        rememberMemories()
        if (screen == "home" && name != "home") rememberFeedScroll()
        dailyPanel?.let { dailyQuestionState = it.snapshot() }; dailyPanel = null; dailyEntry = null
        photoAttachmentSheet?.dismiss(); photoAttachmentSheet = null
        closeAssistantMenu(); detailCard = null; detailPostAudio = null; commentTarget = null
        pendingCommentNotice = null
        sheetPostingStatus = null
        assistantDialog?.dismiss(); profileMenuDialog?.dismiss(); commentsDialog?.dismiss()
        // Leaving the screen ends a tab tour, and the first guide on screens it does not continue on.
        val leavesGuide = name !in setOf("home", "post", "detail", "voice", "review", "roomSync") && guideStep != null
        if (tabTour != null || leavesGuide) endTutorial(GuideEnd.INTERRUPTED)
        clearCue(); tabTour = null
        feedCards.clear()
        assistant = null; assistantPost = null; assistantViewport = null; feedPostTargets.clear()
        stopPostAudio(); replyPreview?.stop(); replyPreview = null
        if (leavesGuide) guideStep = null
        feedReady = false
        stopVoicePreview(); resetVoicePreview = null
        Telemetry.screen(name)
        screen = name; pageNumber++; captionInput = null; currentBack = back
        voiceButton = null; voiceControlLabel = null; voiceWave = null
        speaker.stop(); recorder?.close(); recorder = null
        recording?.delete(); recording = null
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        imageLoader.clearViews(); root.removeAllViews(); memoryPanel = null
        if (name !in setOf("detail", "voice", "review")) memoryReturn = null
        calendarDialog?.dismiss()
        page = ui.column(); root.addView(page, FrameLayout.LayoutParams(-1, -1))
        val header = ui.row().apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(16), ui.dp(4)); minimumHeight = ui.dp(64) }
        if (name == "dailyQuestion" && !large) {
            header.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(4)); header.minimumHeight = ui.dp(56)
        }
        // Every bottom-tab destination shares the brand header and gutters; system Back still uses [back].
        val mainPage = name in setOf("home", "digest", "memories")
        if (mainPage) {
            header.addView(ImageView(this).apply {
                setImageResource(R.drawable.todak_logo); adjustViewBounds = true; contentDescription = "토닥"
            }, LinearLayout.LayoutParams(ui.dp(58), ui.dp(52)))
            val heading = ui.column().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
            val brand = ui.label(heading, "토닥", if (large) 28f else 25f, true)
            val family = ui.label(heading, room.optString("name"), if (large) 16f else 14f, color = ui.muted)
            for (label in listOf(brand, family)) {
                label.maxLines = 1
                label.ellipsize = TextUtils.TruncateAt.END
            }
            header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        } else {
            if (back != null) header.addView(ui.iconButton("back", "이전 화면") { back() }.apply { tag = "guide-back" })
            header.addView(ui.text(title, if (name == "dailyQuestion" && !large) 18f else 21f, true).apply {
                if (name == "dailyQuestion") gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (name == "dailyQuestion") header.addView(View(this), LinearLayout.LayoutParams(ui.dp(48), 1))
        }
        guideHelp = if (large && (mainPage || name == "detail")) elderHelpButton() else null
        val helpSlot = guideHelp?.let { help ->
            FrameLayout(this).apply {
                addView(help, FrameLayout.LayoutParams(-2, -2).apply { marginEnd = ui.dp(8) })
                header.addView(this, LinearLayout.LayoutParams(-2, -2))
            }
        }
        if (mainPage) header.addView(ui.iconButton("settings", "설정으로 이동") { if (!busy) members() })
        if (name != "welcome") page.addView(header)
        guideControls = null
        guideVolume = null
        if (name in setOf("home", "detail", "post", "review", "voice") || (large && name in setOf("digest", "memories"))) {
            val controls = ui.row().apply { visibility = View.GONE }
            guideControls = controls
            guideVolume = ImageButton(this).apply {
                background = ui.shape(ui.milk, 12)
                setColorFilter(ui.ink)
                setOnClickListener { narrator.toggle(); updateGuideVolume() }
                controls.addView(this, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
            }
            updateGuideVolume()
            controls.addView(ui.iconButton("close", "안내 닫기") { closeGuide(GuideEnd.DISMISSED) }.apply { tag = "guide-close" })
            if (helpSlot != null) {
                helpSlot.addView(controls, FrameLayout.LayoutParams(-2, -2))
            } else {
                header.addView(controls)
            }
        }
        pagePostingStatus = if (postingScope() != null && name !in setOf("welcome", "login", "register", "roomSync")) {
            newPostingStatus().also {
                page.addView(it, LinearLayout.LayoutParams(-1, -2).apply {
                    marginStart = ui.dp(16); marginEnd = ui.dp(16)
                })
                it.bind(currentUploads())
            }
        } else null
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        pageScroll = scroll
        if (name == "home") scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            updateAssistantContext(); loadVisibleFeedComments()
        }
        content = ui.column().apply {
            setPadding(ui.dp(if (mainPage) 16 else 20), ui.dp(8), ui.dp(if (mainPage) 16 else 20), ui.dp(if (name == "home") 8 else 24))
            clipChildren = false; clipToPadding = false
        }
        scroll.addView(content)
        val body = if (name == "home") SwipeRefreshLayout(this).apply {
            setColorSchemeColors(ui.coralDeep); setProgressBackgroundColorSchemeColor(ui.paper)
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            setOnChildScrollUpCallback { _, _ -> busy || scroll.canScrollVertically(-1) }
            setOnRefreshListener { home(this) }
        } else scroll
        page.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        if (name in setOf("home", "digest", "memories")) bottomBar(name)
        assistantViewport = body
        // The elderly screen reaches every feature from the card or the bottom tabs instead.
        if (!large && session != null && room.has("id") && name in setOf("home", "detail")) {
            assistant = FloatingAssistantView(this, ui, { assistantBounds() }, { updateAssistantContext() },
                onMoveStarted = { closeAssistantMenu() }, fixedRight = large, showLabel = large) { openAssistant() }
                .also { root.addView(it) }
        }
    }

    private fun elderHelpButton() = ui.text("도움말", 18f, true, ui.ink).apply {
        tag = "elder-help"; contentDescription = "도움말 보기"
        gravity = Gravity.CENTER; minHeight = ui.dp(48); minWidth = ui.dp(72)
        setPadding(ui.dp(12), 0, ui.dp(12), 0)
        background = ui.shape(ui.milk, 24, stroke = true)
        isClickable = true; isFocusable = true
        setOnClickListener { if (!busy) showHelp() }
    }

    private fun questionEntry() = DailyQuestionEntryView(this, ui, large) { if (!busy) dailyQuestions(openToday = true) }.apply {
        dailyEntry = this
        post { updateDailyEntry() }
    }

    private fun dailySeenKey() = "${sessions.serverUrl()}:${session?.optInt("user_id")}:${room.optInt("id")}"

    private fun updateDailyEntry() {
        val entry = dailyEntry ?: return
        val today = LocalDate.now(ZoneId.of("Asia/Seoul")).toString()
        val status = dailyStatus?.takeIf { it.optString("date") == today }
        val prefs = getSharedPreferences("talkdock-daily-questions", MODE_PRIVATE)
        val seen = prefs.getString(dailySeenKey(), "")
        val unread = if (status == null) !seen.orEmpty().startsWith("$today|") else seen != "$today|${status.optString("version")}"
        entry.bind(status?.optString("title").orEmpty(), unread)
    }

    private fun loadDailyPreview(client: ApiClient) {
        val number = pageNumber
        questions.execute {
            val result = runCatching { client.request("daily-questions/today/", readTimeoutMillis = 10_000) }
            runOnUiThread {
                if (!isDestroyed && screen == "home" && pageNumber == number) result.getOrNull()?.let {
                    dailyStatus = it; updateDailyEntry()
                }
            }
        }
    }

    private fun dailyQuestions(saved: Bundle? = dailyQuestionState, openToday: Boolean = false, questionId: Int? = null) {
        val restored = saved?.takeIf {
            it.getInt("userId", -1) == session?.optInt("user_id") && it.getInt("roomId", -1) == room.optInt("id", -1) &&
                it.getString("server") == sessions.serverUrl()
        }?.let { Bundle(it) }
        if (screen == "home") { feedScrollY = pageScroll?.scrollY ?: 0; restoreFeedScroll = true }
        navigation("오늘의 질문", { home() }, name = "dailyQuestion")
        dailyQuestionState = restored
        dailyPanel = DailyQuestionPanel(this, ui, large, api, questions, session!!.getInt("user_id"), room.getInt("id"),
            sessions.serverUrl(), restored, openToday,
            onSeen = { data ->
                pushDestination?.let { (operation, notificationId) ->
                    pushDestination = null
                    root.post { operation.stage("destination_shown", fields = mapOf("notification_id" to notificationId)) }
                }
                if (data.optString("date") == LocalDate.now(ZoneId.of("Asia/Seoul")).toString()) {
                    dailyStatus = data
                    getSharedPreferences("talkdock-daily-questions", MODE_PRIVATE).edit()
                        .putString(dailySeenKey(), "${data.optString("date")}|${data.optString("version")}").apply()
                }
            }, onVoice = { postId, purpose ->
                dailyQuestionState = dailyPanel?.snapshot(); dailyVoicePurpose = purpose
                voice(json("id" to postId, "caption" to (dailyQuestionState?.getString("title") ?: "가족에게 들려줄 이야기를 편하게 말씀해 주세요."),
                    "author_name" to "토닥", "relationship" to "오늘의 질문", "images" to JSONArray()), true)
            }, initialQuestionId = questionId).also { content.addView(it, LinearLayout.LayoutParams(-1, -2)) }
    }

    private fun openProfileMenu() {
        if (profileMenuDialog != null || busy) return
        closeAssistantMenu()
        val dialog = Dialog(this)
        profileMenuDialog = dialog
        val box = ui.column(24).apply { background = ui.shape(ui.paper, 32) }
        ui.label(box, session?.optString("name").orEmpty() + "님", if (large) 28f else 24f, true)
        ui.label(box, room.optString("name", "우리 가족"), 16f, color = ui.muted)
        ui.gap(box, 20)
        ui.button(box, "설정", false) { dialog.dismiss(); members() }
        ui.ghost(box, "가족방 바꾸기") { dialog.dismiss(); roomChoice() }
        ui.ghost(box, "계정 전환") { dialog.dismiss(); accounts() }
        ui.ghost(box, "닫기") { dialog.dismiss() }
        dialog.setContentView(box)
        dialog.setOnDismissListener { profileMenuDialog = null; updateAssistantContext() }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.BOTTOM); setLayout(-1, -2); setDimAmount(.2f)
        }
        updateAssistantContext()
    }

    /** Coordinates in the root overlay, clipped by system bars, keyboard and page chrome. */
    private fun assistantBounds(): Rect? {
        val bounds = Rect()
        if (assistantViewport?.getGlobalVisibleRect(bounds) != true) return null
        val origin = IntArray(2); root.getLocationOnScreen(origin)
        bounds.offset(-origin[0], -origin[1])
        // Dock against the screen edge; the image view keeps the complete mascot visible.
        bounds.inset(0, ui.dp(8))
        return bounds.takeIf { it.width() > 0 && it.height() > 0 }
    }

    private fun updateAssistantContext() {
        val button = assistant ?: return
        updateAssistantVisibility()
        val previousPost = assistantPost?.optInt("id")
        assistantPost = when {
            busy -> null
            screen == "detail" -> selectedPost
            screen == "home" -> centeredFeedPost()
            else -> null
        }
        if (previousPost != assistantPost?.optInt("id") && assistantMenu != null) closeAssistantMenu()
        if (screen == "home") feedPostId = assistantPost?.optInt("id")
        val target = assistantPost
        button.contentDescription = if (target == null) "토닥 도우미, 가족 추억 질문하기. 끌어서 위치 옮기기"
            else "토닥 도우미, ${target.optString("author_name")}님의 소식에 질문하기. 끌어서 위치 옮기기"
        // A post-scoped tag also makes the selected context inspectable without exposing credentials.
        button.tag = target?.optInt("id")
        if (busy) closeAssistantMenu()
        else assistantMenu?.let { menu ->
            menu.setPostAvailable(target != null)
            menu.setAudioActive(detailPostAudio?.isPlaying == true ||
                feedCards.firstOrNull { it.post.optInt("id") == target?.optInt("id") }?.audio?.isPlaying == true)
            assistantBounds()?.let { menu.follow(button, it) }
        }
    }

    private fun updateAssistantVisibility() {
        val guideOnScreen = guideControls?.visibility == View.VISIBLE
        val hidden = busy || assistantDialog != null || profileMenuDialog != null || calendarDialog != null ||
            commentsDialog != null || (guideOnScreen && assistantMenu == null)
        assistant?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    private fun closeAssistantMenu() {
        assistantShade?.let { root.removeView(it) }; assistantShade = null
        assistantMenu?.let { root.removeView(it) }
        assistantMenu = null
        updateAssistantVisibility()
        assistant?.isSelected = false
        assistant?.let { androidx.core.view.ViewCompat.setStateDescription(it, "메뉴 닫힘") }
    }

    private fun openAssistant() {
        if (assistantMenu != null) { closeAssistantMenu(); return }
        if (busy || assistantDialog != null || !room.has("id")) return
        updateAssistantContext()
        val button = assistant ?: return
        // The elderly screen asks about a post from the card, right after listening to it.
        val menu = AssistantBubbleMenu(this, ui, large,
            askPost = if (large) null else ({
                updateAssistantContext()
                val target = assistantPost?.let { JSONObject(it.toString()) }
                if (target != null) {
                    closeAssistantMenu()
                    openAssistantConversation(target, api)
                }
            }),
            findMemories = {
                closeAssistantMenu()
                familyMemories()
            },
            listenPost = { openPostAudio(PostAudioAction.LISTEN) },
            summarizePost = { openPostAudio(PostAudioAction.SUMMARY) },
            showDay = { closeAssistantMenu(); digest() },
            showHelp = { closeAssistantMenu(); showHelp() })
        assistantMenu = menu
        assistantShade = View(this).apply {
            tag = "assistant-menu-shade"
            setBackgroundColor(ui.overlayScrim); isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { closeAssistantMenu() }
        }.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(menu, FrameLayout.LayoutParams(-2, -2))
        button.bringToFront(); button.isSelected = true
        androidx.core.view.ViewCompat.setStateDescription(button, "메뉴 열림, 다시 누르면 닫기")
        updateAssistantContext()
    }

    private fun openPostAudio(action: PostAudioAction) {
        updateAssistantContext()
        val target = assistantPost?.let { JSONObject(it.toString()) } ?: return
        closeAssistantMenu()
        val audio = detailPostAudio
        if (screen == "detail" && audio != null) {
            if (action == PostAudioAction.LISTEN) audio.togglePlayback() else audio.showSummary()
        } else {
            val card = feedCards.firstOrNull { it.post.optInt("id") == target.optInt("id") }
            if (card != null) {
                if (action == PostAudioAction.LISTEN) card.audio.togglePlayback() else card.audio.showSummary()
            } else detail(target, audioAction = action)
        }
    }

    /** Capture the post and client only when an option is chosen, then keep them fixed. */
    private fun openAssistantConversation(target: JSONObject, client: ApiClient) {
        stopPostAudio()
        val dialog = Dialog(this); assistantDialog = dialog
        val box = ui.column(22).apply { background = ui.shape(ui.paper, 32) }
        val header = ui.row()
        header.addView(ImageView(this).apply { setImageResource(R.drawable.assistant_character); scaleType = ImageView.ScaleType.FIT_CENTER },
            LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)))
        header.addView(ui.text("토닥에게 물어보기", if (large) 23f else 20f, true), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(8) })
        header.addView(ui.iconButton("close", "도우미 닫기") { dialog.dismiss() })
        box.addView(header); ui.gap(box, 16)
        val context = ui.row().apply { background = ui.shape(ui.sky, 22); setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12)) }
        var thumbnail: ImageView? = null
        photoItems(target).firstOrNull()?.let { photo ->
            thumbnail = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = ui.shape(ui.coral, 14); clipToOutline = true }
            context.addView(thumbnail, LinearLayout.LayoutParams(ui.dp(60), ui.dp(60)))
            remotePhoto(thumbnail!!, target, photo.getString("url"), thumbnail = true)
        }
        context.addView(ui.text(target.optString("author_name") + "의 소식", if (large) 21f else 17f, true),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(12) })
        box.addView(context); ui.gap(box, 12)
        val scroll = ScrollView(this)
        val questionScope = postingScope()
        val postId = target.getInt("id")
        val panel = PostQuestionPanel(this, ui, postId, large, client, questions, embedded = true,
            history = questionScope?.let { drafts.questions(it, postId) }.orEmpty(),
            remember = { asked, answered -> questionScope?.let { drafts.addQuestion(it, postId, asked, answered) } })
        scroll.addView(panel)
        box.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        panel.open()
        dialog.setContentView(box)
        dialog.setOnDismissListener {
            thumbnail?.let { imageLoader.release(it) }
            if (assistantDialog === dialog) assistantDialog = null
            updateAssistantContext()
            if (guideStep == GuideStep.READING && screen == "home" && large) offerHelp()
        }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent); setGravity(Gravity.BOTTOM)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setLayout(-1, (root.height * .72f).toInt()); setDimAmount(.25f)
        }
        updateAssistantContext()
    }

    private fun bottomBar(selected: String) {
        val row = ui.row().apply {
            tag = "main-bottom-navigation"
            setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(8))
        }
        val tabs = if (large) listOf("소식" to "home", "오늘 하루" to "digest", "가족 추억" to "memories")
            else listOf("소식" to "home", "하루" to "digest", "추억" to "memories")
        tabs.forEach { (title, destination) ->
            val active = selected == destination
            val item = ui.column(6).apply {
                gravity = Gravity.CENTER; minimumHeight = ui.dp(if (large) 76 else 56)
                // Large, always-labelled tabs; the selected one is filled so it reads at a glance.
                if (large) background = ui.shape(if (active) ui.blush else Color.TRANSPARENT, 20)
                tag = "main-tab:$destination"
                isClickable = true; isFocusable = true; isSelected = active
                contentDescription = if (destination == "memories") "가족 추억 찾기" else title
                setOnClickListener {
                    if (!busy && screen != destination) when (destination) {
                        "home" -> home()
                        "digest" -> digest()
                        "memories" -> familyMemories()
                    }
                }
            }
            item.addView(ui.text(title, if (large) 22f else 18f, active || large, if (active) ui.ink else ui.muted).apply {
                gravity = Gravity.CENTER
            })
            ui.gap(item, 5)
            item.addView(View(this).apply { background = ui.shape(if (active) ui.coralDeep else Color.TRANSPARENT, 4) },
                LinearLayout.LayoutParams(ui.dp(6), ui.dp(6)))
            row.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply { if (large) marginEnd = ui.dp(4) })
        }
        page.addView(row)
    }

    private fun heading(text: String, sub: String? = null) {
        ui.label(content, text, if (large) 30f else 26f, true); ui.gap(content, 12)
        if (sub != null) { ui.label(content, sub, if (large) 21f else 17f, color = ui.muted); ui.gap(content, 24) }
    }
    private fun showMaintenance() {
        if (isDestroyed || isFinishing || maintenanceDialog?.isShowing == true) return
        stopPostAudio(); replyPreview?.stop(); speaker.stop()
        val notice = ui.column(24).apply { setBackgroundColor(ui.milk) }
        ui.art(notice, "grandchild_sad", 180); ui.gap(notice, 20)
        ui.label(notice, "잠시 이용이 어려워요", if (large) 30f else 26f, true)
        ui.gap(notice, 12)
        ui.label(notice, ApiFailureMessages.UNAVAILABLE, if (large) 21f else 17f, color = ui.muted)
        val extra = ui.label(notice, "", if (large) 21f else 17f, color = ui.muted).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        ui.gap(notice, 24)
        val dialog = Dialog(this).apply {
            setCancelable(false)
            setContentView(ScrollView(this@MainActivity).apply { addView(notice) })
        }
        val retry = ui.button(notice, "다시 연결하기") { }
        retry.setOnClickListener {
            retry.isEnabled = false
            // Check connectivity with a safe GET; never resubmit a failed POST.
            network.execute {
                val ready = runCatching {
                    ApiClient(baseUrl = sessions.serverUrl()).request("test_reply/", readTimeoutMillis = 10_000)
                }.isSuccess
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    retry.isEnabled = true
                    if (ready) {
                        dialog.dismiss(); maintenanceDialog = null
                        if (session != null) recreate()
                    }
                }
            }
        }
        maintenanceDialog = dialog
        dialog.show()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(ui.milk))
        dialog.window?.setLayout(-1, -1)
        network.execute {
            val message = runCatching { ApiClient(baseUrl = sessions.serverUrl()).maintenanceMessage() }.getOrDefault("")
            runOnUiThread {
                if (!isDestroyed && dialog.isShowing && message.isNotBlank()) {
                    extra.text = "\n$message"; extra.visibility = View.VISIBLE
                }
            }
        }
    }
    private fun <T> async(work: () -> T, message: String = "잠시만 기다려 주세요.", refresh: SwipeRefreshLayout? = null, showLoading: Boolean = true, failure: ((Throwable) -> Boolean)? = null, blockNavigation: Boolean = true, task: ApiFailureMessages.Task? = null, waitHint: String = TodakWaitingView.DEFAULT_HINT, complete: (T) -> Unit) {
        if (blockNavigation && busy) { refresh?.isRefreshing = false; return }
        if (blockNavigation) busy = true
        val number = pageNumber
        val cover = if (refresh == null && showLoading) TodakWaitingView(this, message, waitHint) else null
        if (cover != null) root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        refresh?.isRefreshing = true
        network.execute {
            val result = runCatching { work() }
            runOnUiThread {
                if (blockNavigation) busy = false
                if (cover != null) root.removeView(cover)
                refresh?.isRefreshing = false
                if (isDestroyed || number != pageNumber) return@runOnUiThread
                result.fold({ complete(it) }, { error ->
                    if (error is ApiException && error.isMaintenance) { showMaintenance(); return@runOnUiThread }
                    if (failure?.invoke(error) == true) return@runOnUiThread
                    if (error is ApiException && error.status == 401 && screen !in listOf("login", "register")) {
                        val username = session?.optString("username").orEmpty()
                        val userId = session?.optInt("user_id")
                        val big = large
                        sessions.removeCurrent(); session = null; room = JSONObject(); imageLoader.clear()
                        login(username, userId, big)
                        AlertDialog.Builder(this).setTitle("로그인이 만료되었어요")
                            .setMessage("비밀번호를 입력해 다시 로그인해 주세요.")
                            .setPositiveButton("확인", null).show()
                    } else {
                        val failedTask = task ?: ApiFailureMessages.taskFor(screen)
                        // Network and generic server failures name the failed task and the next step;
                        // a server's own explanation (validation etc.) keeps its wording.
                        val failure = ApiFailureMessages.failure(failedTask, error)
                        val message = failure?.body ?: (error as? ApiException)?.message
                            ?: (ApiFailureMessages.UNEXPECTED + "\n" + failedTask.next)
                        // Only a failed feed request may replace the feed; other requests started on home
                        // (a notification, a room switch) keep the feed and report in a dialog.
                        if (screen == "home" && refresh == null && failedTask == ApiFailureMessages.Task.FEED) {
                            feedError(message); return@runOnUiThread
                        }
                        if (screen == "roomSync") {
                            content.removeAllViews()
                            ui.art(content, "grandchild_sad", 180); ui.gap(content, 20)
                            heading(failure?.title ?: "잠시 이용이 어려워요", message)
                            ui.button(content, "다시 연결하기") { recreate() }
                            ui.ghost(content, "문제 신고하기") { openBugReport("room_sync_error", failure) }
                            return@runOnUiThread
                        }
                        val title = when {
                            failure != null -> failure.title
                            error !is ApiException -> failedTask.title
                            else -> ApiFailureMessages.actionTitle(screen, error.status)
                        }
                        AlertDialog.Builder(this).setTitle(title).setMessage(message)
                            .setPositiveButton("확인", null)
                            .setNeutralButton("문제 신고") { _, _ -> openBugReport("error_dialog", failure) }.show()
                    }
                })
                root.post { openPushIfReady() }
            }
        }
    }
    private fun postingScope(): PostingScope? {
        val user = session?.optInt("user_id") ?: return null
        val family = room.optInt("id").takeIf { it > 0 } ?: return null
        return PostingScope(sessions.serverUrl(), user, family)
    }

    private fun postingClient() = ApiClient(session?.optString("token").orEmpty(), sessions.serverUrl(), postingScope()?.roomId)
    private fun currentUploads() = postingScope()?.let(outgoing::inScope).orEmpty()

    private fun newPostingStatus() = PostingStatusView(ui, large,
        retry = { if (it.scope == postingScope()) outgoing.retry(it, postingClient()) },
        editPost = ::editFailedPost,
        dismiss = outgoing::dismiss)

    private fun editFailedPost(upload: OutgoingPosts.Upload) {
        if (upload.scope != postingScope() || upload.kind != OutgoingPosts.Kind.POST) return
        if (selectedPhotos().isNotEmpty() || (captionInput?.text?.toString() ?: caption).isNotBlank() || postVoiceText.isNotBlank()) {
            toast("지금 쓰는 소식을 마친 뒤 수정해 주세요.")
            return
        }
        if (!outgoing.takeFailed(upload)) return
        resetPhotoDraft()
        caption = upload.text
        photo = upload.files.firstOrNull()
        extraPhotos.addAll(upload.files.drop(1))
        composer()
    }

    private fun updatePosting() {
        val scope = postingScope()
        val items = currentUploads()
        pagePostingStatus?.bind(items)
        sheetPostingStatus?.bind(items)
        commentTarget?.let { target ->
            val upload = items.lastOrNull { it.postId == target.postId && it.kind == OutgoingPosts.Kind.TEXT_COMMENT }
            if (upload != null) {
                if (target.composer.input.text.isEmpty()) target.composer.input.setText(upload.text)
                if (upload.running) target.composer.setSending(true, showProgress = false)
                else upload.error?.let { error ->
                    val message = if ((error as? ApiException)?.status == 401)
                        "로그인이 만료되었어요. 작성한 댓글은 유지돼요. 다시 로그인해 주세요."
                    else ApiFailureMessages.failure(ApiFailureMessages.Task.COMMENT, error)?.text
                        ?: (error as? ApiException)?.message ?: ApiFailureMessages.Task.COMMENT.let { it.title + "\n" + it.next }
                    target.composer.showError(message)
                }
            }
        }
        outgoing.takeCompleted().forEach { (upload, response) ->
            if (scope != upload.scope) return@forEach
            if (upload.kind == OutgoingPosts.Kind.POST) {
                pendingPostTelemetry[response.optInt("id")] = upload.operation
                if (screen == "home") loadFeed(background = true)
                else if (feedSnapshotScope == feedScope() && response.optInt("id") > 0) {
                    feedSnapshot?.let { snapshot ->
                        val posts = objects(snapshot.getJSONArray("posts")).filter { it.optInt("id") != response.optInt("id") }
                        snapshot.put("posts", JSONArray((listOf(response) + posts).take(100)))
                    }
                }
            } else {
                val postId = upload.postId ?: return@forEach
                if (upload.kind == OutgoingPosts.Kind.TEXT_COMMENT) drafts.clearCommentIfSent(upload.scope, postId, upload.text)
                val target = commentTarget?.takeIf { it.postId == postId }
                if (target != null && upload.kind == OutgoingPosts.Kind.TEXT_COMMENT) {
                    if (target.composer.input.text.toString() == upload.text) target.composer.input.setText("")
                    target.composer.setSending(false)
                }
                when {
                    target != null -> target.composer.showSaved()
                    screen == "detail" && selectedPost?.optInt("id") == postId -> pendingCommentNotice = postId
                    screen == "home" && large -> feedCards.firstOrNull { it.post.optInt("id") == postId }?.showCommentSaved()
                }
                if (guideStep == GuideStep.REPLYING && selectedPost?.optInt("id") == postId) closeGuide(GuideEnd.SUCCESS)
                refreshPostedComments(postId, scope)
            }
        }
    }

    private fun textComment(postId: Int, text: String) {
        val scope = postingScope() ?: return
        val previous = currentUploads().lastOrNull { it.postId == postId && it.kind == OutgoingPosts.Kind.TEXT_COMMENT }
        if (previous?.running == true) return
        narrator.interrupt()
        if (previous?.text == text) {
            outgoing.retry(previous, postingClient())
            return
        }
        previous?.let(outgoing::dismiss)
        val body = json("text" to text)
        outgoing.submit(OutgoingPosts.Upload(scope, OutgoingPosts.Kind.TEXT_COMMENT, text, postId) { client, _ ->
            client.request("posts/$postId/comments/", "POST", body)
        }, postingClient())
    }

    private fun refreshPostedComments(postId: Int, scope: PostingScope) {
        feedCommentCache.remove(postId)
        val request = ++commentRefresh
        commentRefreshes[postId] = request
        val client = postingClient()
        feedComments.execute {
            val result = runCatching { objects(client.request("posts/$postId/").getJSONArray("comments")) }
            runOnUiThread {
                if (isDestroyed || commentRefreshes[postId] != request || postingScope() != scope) return@runOnUiThread
                result.getOrNull()?.let { items ->
                    feedCommentCache[postId] = items
                    feedCards.firstOrNull { it.post.optInt("id") == postId }?.showComments(items)
                    commentTarget?.takeIf { it.postId == postId }?.update?.invoke(items)
                }
            }
        }
    }
    private fun latestComments(postId: Int, revision: Int?, comments: List<JSONObject>): List<JSONObject> {
        if (revision != commentRefreshes[postId]) feedCommentCache[postId]?.let { return it }
        return comments
    }
    private fun remotePhoto(view: ImageView, post: JSONObject, url: String = post.getString("image_url"), thumbnail: Boolean = false) {
        if (view.contentDescription?.toString()?.startsWith("사진 ") != true)
            view.contentDescription = post.optString("author_name") + "님의 사진"
        imageLoader.bind(view, api, url, thumbnail)
    }
    private fun saveSession(value: JSONObject, big: Boolean) {
        if (session?.optInt("user_id") != value.optInt("user_id") || room.optInt("id", -1) != value.optJSONObject("room")?.optInt("id", -1)) {
            feedCommentCache.clear(); feedAnchorId = null; clearFeedSnapshot()
        }
        sessions.save(value, big); session = value; room = value.optJSONObject("room") ?: JSONObject()
        Telemetry.mode(big)
        configurePush()
        imageLoader.clear()
    }
    private fun saveRoom(value: JSONObject, big: Boolean = large, complete: () -> Unit) {
        // Switch to the room just created or joined.
        val account = JSONObject((session ?: return).toString()).put("room", value.getJSONObject("room"))
        val expected = value.getJSONObject("room").getInt("id")
        val previous = room.optInt("id", -1)
        async({ loadRoom(account) }, "가족방을 확인하고 있어요.", task = ApiFailureMessages.Task.ROOM_OPEN) { current ->
            saveSession(current, big)
            if (previous != room.optInt("id", -1)) resetRoomState()
            if (room.optInt("id", -1) == expected) complete()
            else {
                if (room.has("id")) home() else roomChoice()
                AlertDialog.Builder(this).setTitle("가족방을 다시 확인했어요")
                    .setMessage("서버에서 확인한 현재 가족방을 사용해요. 다른 가족방으로 소식을 보내지 않았어요.")
                    .setPositiveButton("확인", null).show()
            }
        }
    }
    /** Drafts, the open post and the digest date belong to one room, so drop them when switching. */
    private fun resetRoomState() {
        mainTab = "home"; mainTabScope = null
        stashPostDraft(); selectedPost = null
        dailyStatus = null; dailyQuestionState = null; dailyVoicePurpose = null; dailyPanel = null
        memoryTabState = null; memoryPanel = null; memoryReturn = null
        feedPostId = null; feedScrollY = 0; restoreFeedScroll = false
        feedCommentCache.clear(); feedAnchorId = null; clearFeedSnapshot()
        digestDate = LocalDate.now(ZoneId.of("Asia/Seoul")).toString()
    }
    /**
     * Keeps the account's saved room while it is still joined, or opens the only joined room.
     * With several rooms and no saved choice the account is left without a room for [roomChoice].
     */
    private fun loadRoom(account: JSONObject): JSONObject {
        val token = account.getString("token")
        val rooms = objects(apiClient(token).request("families/").getJSONArray("rooms"))
        val saved = account.optJSONObject("room")?.optInt("id", -1)
        val chosen = rooms.firstOrNull { it.getInt("id") == saved } ?: rooms.singleOrNull()
        val currentRoom = chosen?.let {
            try { apiClient(token, roomId = it.getInt("id")).request("families/current/") }
            catch (error: ApiException) { if (error.status == 403) null else throw error }
        }
        account.remove("room")
        if (currentRoom != null) account.put("room", currentRoom)
        return account
    }
    private fun roomChoice() {
        val inRoom = room.has("id")
        navigation("우리 가족방", if (inRoom) ({ returnToMainTab() }) else ({ welcome() }), name = "roomChoice")
        val client = api
        async({ objects(client.request("families/").getJSONArray("rooms")) }, "가족방을 불러오고 있어요.", failure = {
            ui.ghost(content, "가족방 다시 불러오기") { roomChoice() }; false
        }) { rooms ->
            ui.label(content, "나를 반기는 작은 공간", 14f, color = ui.muted); ui.gap(content, 16)
            heading("오늘은 누구의 하루가\n궁금한가요?", when {
                rooms.isEmpty() -> "가족방을 만들거나 초대 코드로 참여해 주세요."
                inRoom -> "다른 가족방을 누르면 그 가족의 소식으로 바뀌어요."
                else -> "들어갈 가족방을 골라 주세요."
            })
            rooms.forEach { roomCard(it); ui.gap(content, 12) }
            if (rooms.isNotEmpty()) ui.gap(content, 8)
            ui.button(content, "새 가족방 만들기", height = if (large) 76 else 56) { create() }
            ui.button(content, "초대 코드로 참여하기", false, if (large) 76 else 56) { join() }
            ui.gap(content)
            if (!inRoom) {
                ui.ghost(content, "내 계정 수정") { editAccount() }
                ui.ghost(content, "다른 계정으로 로그인") { login() }
            }
        }
    }
    private fun roomCard(item: JSONObject) {
        val current = item.getInt("id") == room.optInt("id", -1)
        val name = item.getString("name")
        val card = ui.card(content).apply {
            // A white card keeps the illustration's white background seamless; the current room gets a coral outline.
            if (current) background = ui.shape(ui.paper, 20).apply { setStroke(ui.dp(2), ui.coralDeep) }
            isClickable = true; isFocusable = true
            contentDescription = if (current) "$name, 지금 보고 있는 가족방" else "$name 가족방으로 이동"
            setOnClickListener { enterRoom(item.getInt("id")) }
        }
        val intro = ui.row().apply { minimumHeight = ui.dp(if (large) 96 else 80) }
        intro.addView(TodakArtView(this, "grandmother", 56), LinearLayout.LayoutParams(ui.dp(56), ui.dp(67)))
        val labels = ui.column().apply { setPadding(ui.dp(12), 0, ui.dp(8), 0) }
        if (current) { ui.label(labels, "지금 보는 가족방", if (large) 17f else 14f, true, ui.coralDeep); ui.gap(labels, 4) }
        ui.label(labels, name, if (large) 26f else 22f, true)
        val details = listOfNotNull("내가 만든 방".takeIf { item.optBoolean("is_owner") }, "${item.optInt("member_count")}명")
        ui.label(labels, details.joinToString(" · "), if (large) 19f else 15f, color = ui.muted)
        intro.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        intro.addView(IconView(this, "next", if (current) ui.coralDeep else ui.ink), LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
        card.addView(intro)
    }
    private fun enterRoom(id: Int) {
        if (room.optInt("id", -1) == id) return home()
        val account = JSONObject((session ?: return login()).toString()).put("room", JSONObject().put("id", id))
        val big = large
        async({ loadRoom(account) }, "가족방을 열고 있어요.", task = ApiFailureMessages.Task.ROOM_OPEN) { current ->
            saveSession(current, big); resetRoomState()
            if (room.has("id")) home() else roomChoice()
        }
    }
    private fun welcome() {
        navigation("토닥", name = "welcome")
        ui.gap(content, 20)
        ui.label(content, "토닥", 34f, true).apply { gravity = Gravity.CENTER; typeface = ui.titleFont }
        ui.gap(content, 20)
        ui.label(content, "가족의 하루에\n마음을 건네는 시간", 26f, true).gravity = Gravity.CENTER
        ui.gap(content, 20); ui.art(content); ui.gap(content, 20)
        ui.label(content, "사진 한 장, 짧은 한마디로\n오늘도 서로의 곁에 있어요.", 18f, color = ui.muted).gravity = Gravity.CENTER
        ui.gap(content, 20)
        ui.button(content, "토닥 시작하기") { register() }
        ui.gap(content, 12)
        ui.ghost(content, "이미 계정이 있어요") { login() }
        if (sessions.all().isNotEmpty()) ui.ghost(content, "이 휴대폰의 계정으로 돌아가기") { accounts() }
    }
    private fun inputError(input: EditText): (String?) -> Unit {
        val message = ui.label(content, "", 18f, true, ui.coralDeep).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        input.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isContentInvalid = message.text.isNotBlank()
                info.error = message.text.takeIf { it.isNotBlank() }
            }
        }
        fun show(text: String?) {
            input.error = null
            message.text = text.orEmpty()
            message.visibility = if (text == null) View.GONE else View.VISIBLE
            if (text != null) {
                input.requestFocus()
                message.post { message.requestRectangleOnScreen(Rect(0, 0, message.width, message.height), false) }
            }
        }
        content.removeView(message)
        content.addView(message, content.indexOfChild(input) + 1)
        input.doAfterTextChanged { show(null) }
        return ::show
    }

    private fun register() {
        navigation("계정 만들기", { welcome() }, name = "register")
        heading("어떻게 불러드릴까요?", "가족에게 보일 이름을 알려주세요.")
        val name = ui.input(content, "내 이름", "예: 홍정아")
        val username = ui.input(content, "아이디", "로그인할 아이디", identifier = true)
        val password = ui.input(content, "계정 비밀번호", "숫자를 포함한 10자 이상", password = true).apply { typeface = ui.font; setHintTextColor(ui.hintGray) }
        val passwordError = inputError(password)
        val confirmation = ui.input(content, "비밀번호 확인", "비밀번호를 한 번 더 입력해 주세요", password = true).apply {
            typeface = ui.font; setHintTextColor(ui.hintGray)
        }
        val confirmationError = inputError(confirmation)
        ui.label(content, "성별 (필수)", 16f, true); ui.gap(content, 8)  // same title gap as ui.input
        val genders = Spinner(this)
        genders.contentDescription = "성별 (필수)"
        genders.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("성별을 선택해 주세요", "남성", "여성"))
        addBoxedSpinner(content, genders)
        ui.gap(content)
        val voice = voicePicker(apiClient(), "소식을 읽어 줄 목소리 (선택)", null, registering = true)
        val elderChoice = CheckBox(this).apply { text = "어르신 화면으로 시작하기"; textSize = 18f; typeface = ui.font; minHeight = ui.dp(48) }
        content.addView(elderChoice)
        ui.button(content, "계정 만들기") {
            if (username.text.isBlank() || password.text.isBlank() || name.text.isBlank()) {
                toast("아이디, 비밀번호, 이름을 입력해 주세요."); return@button
            }
            if (genders.selectedItemPosition == 0) { toast("성별을 선택해 주세요."); return@button }
            val reasons = mutableListOf<String>()
            if (password.text.length < 10) reasons.add("비밀번호는 10자 이상으로 입력해 주세요.")
            if (password.text.length > 128) reasons.add("비밀번호는 최대 128자까지 입력할 수 있어요.")
            if (password.text.none { it in '0'..'9' }) reasons.add("비밀번호에 숫자를 한 개 이상 포함해 주세요.")
            if (password.text.isNotEmpty() && password.text.all { it in '0'..'9' }) reasons.add("숫자만으로는 만들 수 없어요. 문자도 함께 넣어 주세요.")
            if (reasons.isNotEmpty()) { passwordError(reasons.joinToString("\n")); return@button }
            passwordError(null); confirmationError(null)
            if (confirmation.text.isEmpty() || password.text.toString() != confirmation.text.toString()) {
                confirmationError(if (confirmation.text.isEmpty()) "비밀번호를 한 번 더 입력해 주세요."
                    else "비밀번호가 일치하지 않아요. 다시 확인해 주세요.")
                return@button
            }
            if (name.text.toString().trim().length > 40) { name.error = "이름은 40자까지 입력해 주세요."; return@button }
            val data = json("username" to username.text.toString().trim(), "password" to password.text.toString(),
                "name" to name.text.toString().trim(), "gender" to listOf("", "male", "female")[genders.selectedItemPosition])
            voice()?.let { data.put("tts_voice", it) }
            val client = apiClient()
            async({ client.request("accounts/register/", "POST", data) }, failure = { error ->
                if (error is ApiException && error.field == "password") {
                    passwordError(error.message); true
                } else false
            }) {
                saveSession(it, elderChoice.isChecked); roomChoice()
            }
        }
    }
    private fun login(initialUsername: String = "", expiredUserId: Int? = null, expiredLarge: Boolean = false) {
        navigation("로그인", { welcome() }, name = "login")
        ui.label(content, "다시 만나 반가워요", 14f, color = ui.muted); ui.gap(content, 16)
        heading("가족이 기다리고 있어요", "내 계정으로 소식을 이어보세요.")
        val username = ui.input(content, "아이디", "계정 아이디", initial = initialUsername, identifier = true)
        val password = ui.input(content, "비밀번호", "계정 비밀번호", password = true)
        ui.button(content, "로그인") {
            if (username.text.isBlank() || password.text.isBlank()) {
                toast("아이디와 비밀번호를 입력해 주세요."); return@button
            }
            val data = json("username" to username.text.toString().trim(), "password" to password.text.toString())
            val client = apiClient()
            async({
                val account = client.request("accounts/login/", "POST", data)
                loadRoom(account)
            }) { account ->
                val big = sessions.all().firstOrNull { it.getInt("user_id") == account.getInt("user_id") }?.optBoolean("large")
                    ?: (expiredUserId == account.getInt("user_id") && expiredLarge)
                saveSession(account, big)
                if (room.has("id")) home() else roomChoice()
            }
        }
        ui.button(content, "새 계정 만들기", false) { register() }
        ui.gap(content, 8)
        // Testers stuck before signing in can still report; the server accepts reports without a login.
        ui.ghost(content, "로그인이 안 되나요? 문제 신고하기") { openBugReport("login") }
    }
    private fun create() {
        navigation("우리 가족 방", { roomChoice() }, name = "create")
        ui.art(content, width = 200); ui.gap(content, 20)
        heading("우리 가족만의\n공간을 만들어요", "초대 코드와 가족방 비밀번호로 함께할 수 있어요.")
        val roomName = ui.input(content, "가족 방 이름", "예: 정아네 가족")
        val password = ui.input(content, "가족 방 비밀번호", "가족에게 공유할 비밀번호", password = true)
        ui.gap(content)
        var at = "21:00"
        val time = ui.button(content, "하루 요약 시간  ·  밤 9시", false) {
            TimePickerDialog(this, { _, h, m -> at = "%02d:%02d".format(h, m) }, 21, 0, true).show()
        }
        // Reflect the selected value when returning from the picker.
        time.setOnClickListener {
            val parts = at.split(":")
            TimePickerDialog(this, { _, h, m -> at = "%02d:%02d".format(h, m); time.text = "하루 요약 시간  ·  " + at }, parts[0].toInt(), parts[1].toInt(), true).show()
        }
        ui.gap(content)
        ui.button(content, "가족 방 만들기") {
            if (roomName.text.isBlank() || password.text.isBlank()) { toast("가족 방 이름과 비밀번호를 입력해 주세요."); return@button }
            val data = json("room_name" to roomName.text.toString(), "password" to password.text.toString(), "digest_time" to at)
            val client = api
            async({ client.request("families/create/", "POST", data) }) {
                saveRoom(it) { invite(password.text.toString()) }
            }
        }
    }
    private fun invite(password: String? = null) {
        navigation("가족 초대", { returnToMainTab() }, name = "invite")
        heading("가족 방이 준비됐어요.", "초대코드와 가족 방 비밀번호를 가족에게 알려 주세요.")
        ui.note(content, room.getString("name"))
        ui.gap(content, 24)
        ui.label(content, "초대코드", 16f, color = ui.muted)
        ui.label(content, room.getString("invite_code"), 36f, true, ui.green)
        ui.gap(content, 24)
        if (password != null) ui.note(content, "가족 방 비밀번호  ·  " + password)
        else ui.label(content, "방을 만들 때 정한 비밀번호도 함께 알려 주세요.", 18f)
        ui.gap(content, 24)
        ui.button(content, "초대코드 복사", false) {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("토닥 가족 초대코드", room.getString("invite_code")))
            toast("초대코드를 복사했어요.")
        }
        ui.button(content, "가족 소식으로 가기") { home() }
    }
    private fun join() {
        navigation("가족 방에 들어가기", { roomChoice() }, name = "join")
        ui.label(content, "초대받으셨나요?", 14f, color = ui.muted); ui.gap(content, 16)
        heading("가족이 보낸 코드를\n입력해 주세요.", "초대 코드와 가족방 비밀번호를 입력해 주세요.")
        val code = ui.input(content, "초대코드", "예: ABC123").apply {
            filters = arrayOf(android.text.InputFilter.AllCaps())
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val password = ui.input(content, "가족 방 비밀번호", "가족이 알려준 비밀번호", password = true)
        ui.button(content, "가족 방 확인하기") {
            if (code.text.isBlank() || password.text.isBlank()) { toast("초대코드와 비밀번호를 입력해 주세요."); return@button }
            invitation = json("invite_code" to code.text.toString().trim().uppercase(), "password" to password.text.toString())
            async({ apiClient().request("families/lookup/", "POST", invitation) }) {
                val userId = session?.optInt("user_id")
                if (objects(it.getJSONArray("members")).any { member -> member.optInt("id") == userId }) {
                    toast("이미 참여한 가족방이에요."); return@async
                }
                joinRoom = it; treeDraft = FamilyTreeDraft(it.getJSONObject("tree")); tree()
            }
        }
    }
    private fun tree() {
        val draft = treeDraft ?: return
        navigation("가족에서 내 자리", { cancelTree() }, name = "tree")
        ui.label(content, "내 자리를 선택해 주세요", if (large) 28f else 24f, true)
        ui.gap(content, 8)
        ui.label(content, "가족을 누른 뒤 ‘+ 가족 추가’로 연결해요.\n자녀는 부모당 10명까지 추가할 수 있어요.", if (large) 18f else 16f, color = ui.muted)
        ui.gap(content, 12)
        val selected = ui.text("", 17f, true, ui.coralDeep)
        val next = ui.button(ui.column(), "선택한 자리로 계속하기") { profile() }
        lateinit var board: FamilyTreeView
        lateinit var undo: Button
        fun update() {
            selected.text = if (draft.selectedId == null) "아직 내 자리를 선택하지 않았어요." else session!!.getString("name") + "님의 자리를 선택했어요."
            next.isEnabled = draft.selectedId != null; next.alpha = if (next.isEnabled) 1f else .45f
            undo.isEnabled = draft.additions.isNotEmpty(); undo.alpha = if (undo.isEnabled) 1f else .45f
            board.render()
        }
        board = FamilyTreeView(this, ui, draft, session!!.getString("name"), onAdd = { action ->
            runCatching { draft.add(action.anchor, action.relation, action.coParent) }.fold({ id ->
                update(); toast("가족을 추가했어요. 빈자리가 나라면 눌러 선택해 주세요.")
            }, { toast(it.message ?: "가족을 추가하지 못했어요.") })
        }, onPerson = { id ->
            val person = draft.people.getValue(id)
            if (person.occupied) toast("이 가족을 기준으로 ‘+ 가족 추가’를 누를 수 있어요.") else {
                val accountGender = session!!.optString("gender", "unknown")
                if (person.gender != "unknown" && accountGender != "unknown" && person.gender != accountGender) {
                    toast("선택한 자리와 계정의 성별이 달라요. 다른 자리를 선택해 주세요.")
                } else AlertDialog.Builder(this).setTitle("이 자리가 나인가요?")
                    .setMessage(session!!.getString("name") + "님의 계정 정보를 이 자리에 연결해요. 가입 완료 전까지는 저장되지 않아요.")
                    .setPositiveButton("내 자리로 선택") { _, _ -> draft.selectedId = id; update() }
                    .setNegativeButton("닫기", null).show()
            }
        })
        val screenHeightDp = (resources.displayMetrics.heightPixels / resources.displayMetrics.density).toInt()
        content.addView(board, LinearLayout.LayoutParams(-1, ui.dp((screenHeightDp - if (large) 420 else 360).coerceIn(240, 440))))
        val controls = ui.row()
        val reset = ui.button(ui.column(), "전체 보기", false, 52) { board.fit() }
        undo = ui.button(ui.column(), "추가 취소", false, 52) { draft.undo(); update() }
        (reset.parent as LinearLayout).removeView(reset); (undo.parent as LinearLayout).removeView(undo)
        controls.addView(reset, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(8) })
        controls.addView(undo, LinearLayout.LayoutParams(0, -2, 1f)); content.addView(controls)
        ui.gap(content, 16); content.addView(selected)
        ui.label(content, "한 손가락: 이동 · 두 손가락: 확대·축소\n살구색: 가입한 가족 · 흰색: 선택할 수 있는 빈 가족", 14f, color = ui.muted)
        val footer = ui.column(16).apply { background = ui.shape(ui.paper, 0) }
        (selected.parent as LinearLayout).removeView(selected); footer.addView(selected)
        (next.parent as LinearLayout).removeView(next); footer.addView(next)
        next.tag = "tree-continue"
        page.addView(footer, LinearLayout.LayoutParams(-1, -2))
        update()
    }

    private fun cancelTree() {
        if (treeDraft?.additions?.isNotEmpty() == true || treeDraft?.selectedId != null) {
            AlertDialog.Builder(this).setTitle("가계도 설정을 취소할까요?").setMessage("추가한 빈 가족과 선택한 자리는 저장되지 않아요.")
                .setPositiveButton("설정 취소") { _, _ -> treeDraft = null; join() }.setNegativeButton("계속 설정", null).show()
        } else { treeDraft = null; join() }
    }

    private fun profile() {
        val draft = treeDraft ?: return
        if (draft.selectedId == null) return
        navigation("가족 방 참여", { tree() }, name = "profile")
        heading(session!!.getString("name") + "님의 자리로\n가족 방에 함께해요.", "가입을 완료하면 추가한 가족과 관계가 함께 저장돼요.")
        val big = Switch(this).apply { text = "어르신 화면으로 보기"; textSize = 20f; typeface = ui.font; isChecked = draft.people.getValue(draft.selectedId!!).generation >= 2; minimumHeight = ui.dp(64) }
        content.addView(big); ui.gap(content, 24)
        ui.button(content, "가족 방에 들어가기") {
            val data = draft.payload().put("invite_code", invitation.getString("invite_code")).put("password", invitation.getString("password"))
            val joinOperation = Telemetry.start("family_join")
            val client = api.tracked(joinOperation)
            async({ client.request("families/join/", "POST", data) }, failure = { error ->
                if (error is ApiException && error.status == 409) {
                    AlertDialog.Builder(this).setTitle("가계도가 변경되었어요")
                        .setMessage("변경 사항은 저장되지 않았어요. 최신 가계도에서 내 자리를 다시 선택해 주세요.")
                        .setCancelable(false).setPositiveButton("다시 시작") { _, _ ->
                            treeDraft = null
                            join()
                            async({ apiClient().request("families/lookup/", "POST", invitation) }) {
                                joinRoom = it; treeDraft = FamilyTreeDraft(it.getJSONObject("tree")); tree()
                            }
                        }.show()
                    true
                } else false
            }) {
                treeDraft = null; invitation = JSONObject()
                joinOperation.stage("server_saved")
                saveRoom(it, big.isChecked) { home(); root.post { joinOperation.stage("room_shown") } }
            }
        }
    }
    private fun home(refresh: SwipeRefreshLayout? = null) = loadFeed(refresh)

    private fun loadFeed(refresh: SwipeRefreshLayout? = null, background: Boolean = false, afterSubmit: Boolean = false) {
        if (refresh != null) feedCommentCache.clear()
        if (refresh == null && !background) navigation("토닥", name = "home")
        val client = if (!firstFeedObserved) api.tracked(startupOperation) else api
        val scope = feedScope()
        val cached = feedSnapshot?.takeIf { feedSnapshotScope == scope }
        if (cached != null && refresh == null && !background) displayHome(JSONObject(cached.toString()), client)
        if (afterSubmit && cached != null) return
        val number = pageNumber
        val request = ++feedRequest
        val cover = if (cached == null && refresh == null && !background && !afterSubmit)
            TodakWaitingView(this, "소식을 불러오고 있어요.") else null
        cover?.let { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        refresh?.isRefreshing = true
        feedUpdates.execute {
            val result = runCatching { client.request("posts/") }
            runOnUiThread {
                cover?.let { root.removeView(it) }; refresh?.isRefreshing = false
                if (isDestroyed || number != pageNumber || request != feedRequest || scope != feedScope()) return@runOnUiThread
                result.fold({ data ->
                    val changed = cached?.toString() != data.toString()
                    feedSnapshot = JSONObject(data.toString()); feedSnapshotScope = scope; hideFeedNotice()
                    // Keep a live player or open comment sheet intact; the next visit uses the fresh snapshot.
                    // An elderly reply being written or recorded inside a card is also kept intact.
                    if (cached == null || refresh != null || (changed && commentsDialog == null && activePostAudio?.isPlaying != true &&
                            feedCards.none { it.replyInUse })) {
                        if (cached != null && refresh == null) rememberFeedScroll()
                        displayHome(data, client)
                    }
                }, { error ->
                    if (error is ApiException && error.isMaintenance) { showMaintenance(); return@runOnUiThread }
                    if (error is ApiException && error.status in setOf(401, 403)) {
                        clearFeedSnapshot(); feedCommentCache.clear()
                        if (error.status == 401) {
                            val username = session?.optString("username").orEmpty()
                            val userId = session?.optInt("user_id"); val big = large
                            sessions.removeCurrent(); session = null; room = JSONObject(); imageLoader.clear()
                            login(username, userId, big)
                        } else roomChoice()
                    } else if (cached != null) feedRefreshFailed(error)
                    else feedError(ApiFailureMessages.failure(ApiFailureMessages.Task.FEED, error)?.body
                        ?: (error as? ApiException)?.message ?: (ApiFailureMessages.UNEXPECTED + "\n" + ApiFailureMessages.Task.FEED.next))
                })
                root.post { openPushIfReady() }
            }
        }
    }

    private fun rememberFeedScroll() {
        feedScrollY = pageScroll?.scrollY ?: 0
        restoreFeedScroll = true
        val anchor = feedCards.firstOrNull { feedScrollY > 0 && it.bottom > feedScrollY }
        feedAnchorId = anchor?.post?.optInt("id")
        feedAnchorOffset = anchor?.let { it.top - feedScrollY } ?: 0
    }

    private fun displayHome(data: JSONObject, client: ApiClient) {
        feedReady = true
        root.post {
            if (!firstFeedObserved && screen == "home") {
                firstFeedObserved = true
                startupOperation.stage("first_feed_shown")
            }
            objects(data.getJSONArray("posts")).forEach { post ->
                pendingPostTelemetry.remove(post.optInt("id"))?.stage("feed_shown")
            }
        }
        dailyStatus = data.optJSONObject("daily_question"); updateDailyEntry()
        if (dailyStatus != null && dailyStatus?.optString("title").isNullOrBlank()) loadDailyPreview(client)
        feedPostTargets.clear(); feedCards.clear(); content.removeAllViews()
        val posts = objects(data.getJSONArray("posts")).sortedWith(
            compareByDescending<JSONObject> {
                runCatching { OffsetDateTime.parse(it.optString("created_at")).toInstant() }.getOrDefault(java.time.Instant.MIN)
            }.thenByDescending { it.optLong("id") }
        )
        if (posts.isEmpty()) {
            content.addView(questionEntry()); updateDailyEntry()
            ui.art(content, width = 220); ui.gap(content, 20)
            heading("첫 소식을 기다리고 있어요", "짧은 한마디도 우리 가족에게는 반가운 편지가 돼요.")
            ui.action(content, "첫 소식 쓰기", "plus", large) { composer() }.tag = "home-compose"
            ui.ghost(content, "가족 초대 코드 보기") { invite() }
            updateAssistantContext()
            offerHelp()
            return
        }
        if (large) {
            // Writing moved from the bottom bar (now tabs) to the top of the feed.
            ui.action(content, "가족에게 소식 남기기", "plus", true) { if (!busy) composer() }.apply {
                tag = "elder-compose"; contentDescription = "소식 쓰기"
            }
            ui.gap(content, 16)
        }
        content.addView(questionEntry(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(16) })
        updateDailyEntry()
        val label = ui.row()
        label.addView(ui.text("가족의 소식", if (large) 22f else 19f, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (!large) {
            label.addView(ui.iconButton("write", "소식 쓰기") { composer() }.apply { tag = "home-compose" })
        }
        content.addView(label); ui.gap(content, 12)
        posts.forEach { post ->
            lateinit var card: FeedPostCard
            card = FeedPostCard(this, ui, post, large, ::author, ::postPhotos, postAudio(post),
                comment = { if (large) toggleInlineReply(card) else openComments(post) },
                voice = { voice(post) }, open = {
                    detail(post, focusComment = guideStep == GuideStep.REPLY && guidePostId == post.optInt("id"))
                })
            feedCards.add(card); feedPostTargets.add(card to post)
            if (large) feedCommentCache[post.optInt("id")]?.let { card.showComments(it) }
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(20) })
        }
        content.post {
            if (restoreFeedScroll) {
                restoreFeedScroll = false
                val anchor = feedCards.firstOrNull { it.post.optInt("id") == feedAnchorId }
                pageScroll?.scrollTo(0, anchor?.let { it.top - feedAnchorOffset } ?: feedScrollY)
            }
            updateAssistantContext(); assistant?.refreshPosition(); loadVisibleFeedComments()
            offerHelp()
        }
    }

    private fun centeredFeedPost(): JSONObject? {
        val viewport = Rect()
        if (pageScroll?.getGlobalVisibleRect(viewport) != true) return null
        return feedPostTargets.mapNotNull { (view, post) ->
            val visible = Rect()
            if (view.getGlobalVisibleRect(visible) && visible.intersect(viewport))
                kotlin.math.abs(visible.exactCenterY() - viewport.exactCenterY()) to post else null
        }.minByOrNull { it.first }?.second
    }

    private fun loadVisibleFeedComments() {
        if (!large || screen != "home") return
        val viewport = Rect()
        if (pageScroll?.getGlobalVisibleRect(viewport) != true) return
        val number = pageNumber; val client = api
        feedCards.filter { !it.commentsLoaded && !it.commentsLoading }.forEach { card ->
            val visible = Rect()
            if (!card.getGlobalVisibleRect(visible) || !visible.intersect(viewport)) return@forEach
            card.commentsLoading = true
            val postId = card.post.getInt("id")
            val revision = commentRefreshes[postId]
            feedComments.execute {
                val result = runCatching { objects(client.request("posts/$postId/").getJSONArray("comments")) }
                runOnUiThread {
                    if (isDestroyed || number != pageNumber || !card.isAttachedToWindow) return@runOnUiThread
                    result.fold({ comments ->
                        val items = latestComments(postId, revision, comments)
                        feedCommentCache[postId] = items; card.showComments(items)
                    }, {
                        card.commentsFailed { loadVisibleFeedComments() }
                    })
                }
            }
        }
    }

    /** A dialog leaves the scroll view and its reading position intact. */
    private fun openComments(post: JSONObject) {
        if (commentsDialog != null || busy) return
        val dialog = Dialog(this, R.style.Theme_TalkDock_CommentSheet); commentsDialog = dialog
        val sheet = CommentSheetView(this, ui) { dialog.dismiss() }
        val body = sheet.body; val footer = sheet.footer
        val status = newPostingStatus().also { sheetPostingStatus = it; sheet.statusHost.addView(it); it.bind(currentUploads()) }
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(sheet); dialog.setOnDismissListener {
            if (commentsDialog === dialog) commentsDialog = null
            if (sheetPostingStatus === status) {
                sheetPostingStatus = null
                commentTarget = null
            }
            updateAssistantContext()
        }
        dialog.show(); dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent); setGravity(Gravity.BOTTOM)
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
            setLayout(-1, -1)
            // CommentSheetView positions the entire panel above IME insets. A second window
            // resize/pan can otherwise push its title and close button off the top edge.
            setSoftInputMode(if (android.os.Build.VERSION.SDK_INT >= 30)
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            else android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        val client = api; val number = pageNumber
        val postId = post.getInt("id")
        fun refresh() {
            body.removeAllViews(); ui.label(body, "댓글을 가져오고 있어요.", 18f)
            val revision = commentRefreshes[postId]
            feedComments.execute {
                val result = runCatching {
                    val data = client.request("posts/$postId/")
                    data to objects(data.getJSONArray("comments"))
                }
                runOnUiThread {
                    if (isDestroyed || number != pageNumber || !dialog.isShowing) return@runOnUiThread
                    body.removeAllViews()
                    result.fold({ (data, comments) ->
                        fun showComments(comments: List<JSONObject>) {
                            body.removeAllViews(); sheet.showCount(comments.size)
                            ui.gap(body, 16); commentBubbles(body, comments)
                            post.put("comment_count", comments.size)
                            feedCards.firstOrNull { it.post.optInt("id") == postId }?.showComments(comments)
                        }
                        val composer = CommentComposer(this, ui, large, title = "", hintText = "댓글 남기기", compact = true,
                            onVoice = { dialog.dismiss(); voice(data) }) { text -> textComment(postId, text) }
                        footer.removeAllViews(); footer.addView(composer)
                        dialog.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                        composer.tag = "sheet-comment"
                        keepCommentDraft(postId, composer)
                        showComments(latestComments(postId, revision, comments))
                        commentTarget = CommentTarget(postId, composer, ::showComments)
                        updatePosting()
                    }, { ui.label(body, "댓글을 불러오지 못했어요.", 18f); ui.ghost(body, "다시 불러오기") { refresh() } })
                }
            }
        }
        refresh(); updateAssistantContext()
    }

    private fun helpKey() = "help-v3:${sessions.serverUrl()}:${session?.optInt("user_id")}"
    private fun replyKey() = "${helpKey()}:reply:${room.optInt("id")}"
    private fun seen(key: String) = getPreferences(MODE_PRIVATE).getBoolean(key, false)
    private fun markSeen(key: String) = getPreferences(MODE_PRIVATE).edit().putBoolean(key, true).apply()
    private fun otherPost(posts: List<JSONObject>): JSONObject? {
        val me = session?.optInt("user_id") ?: return null
        return posts.firstOrNull { it.optInt("author_id") > 0 && it.optInt("author_id") != me }

    }

    private val guideHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val checkForReply = Runnable { checkForFirstFamilyPost() }

    private fun scheduleReplyCheck() {
        guideHandler.removeCallbacks(checkForReply)
        if (foreground && screen == "home" && large && !seen(replyKey()) && !isDestroyed &&
            otherPost(feedCards.map { it.post }) == null)
            guideHandler.postDelayed(checkForReply, 20_000)
    }

    private fun checkForFirstFamilyPost() {
        if (!foreground || screen != "home" || !large || seen(replyKey())) return
        if (busy || assistantMenu != null || assistantDialog != null ||
            profileMenuDialog != null || calendarDialog != null || commentsDialog != null || !hasWindowFocus() ||
            feedCards.any { it.replyInUse }) {
            scheduleReplyCheck()
            return
        }
        val client = api
        val page = pageNumber
        val scope = replyKey()
        network.execute {
            val data = runCatching { client.request("posts/") }.getOrNull()
            runOnUiThread {
                if (isDestroyed || page != pageNumber || scope != replyKey() || !foreground || !large) return@runOnUiThread
                val posts = data?.optJSONArray("posts")?.let(::objects).orEmpty()
                if (data != null && otherPost(posts) != null && !busy && hasWindowFocus() &&
                    assistantMenu == null && assistantDialog == null && profileMenuDialog == null && calendarDialog == null && commentsDialog == null && !seen(scope)) {
                    feedScrollY = pageScroll?.scrollY ?: 0
                    val anchor = feedCards.firstOrNull { it.bottom > feedScrollY }
                    feedAnchorId = anchor?.post?.optInt("id")
                    feedAnchorOffset = (anchor?.top ?: 0) - feedScrollY
                    restoreFeedScroll = true
                    displayHome(data, client)
                } else scheduleReplyCheck()
            }
        }
    }

    private fun updateGuideVolume() {
        guideVolume?.apply {
            val soundOn = narrator.enabled
            contentDescription = if (soundOn) "튜토리얼 음성 끄기" else "튜토리얼 음성 켜기"
            setImageResource(if (soundOn) android.R.drawable.ic_lock_silent_mode_off else android.R.drawable.ic_lock_silent_mode)
        }
    }

    private fun clearCue() {
        narrator.clear()
        guideCue?.clear()
        guideCue = null
    }

    private fun setGuideControlsVisible(visible: Boolean) {
        guideControls?.visibility = if (visible) View.VISIBLE else View.GONE
        guideHelp?.visibility = if (visible) View.GONE else View.VISIBLE
    }

    /** One tutorial run, from its first cue until the guide closes; each cue shown is a stage. */
    private var tutorialOperation: Telemetry.Operation? = null

    /**
     * How a tutorial run ended, recorded as the `closed` stage's result:
     * - success: the user did the step the last cue asked for (posted, sent the reply, tapped the tour's last button).
     * - dismissed: closed with 안내 닫기.
     * - interrupted: anything else that ended it (another post's reply opened, reply closed unsent, left the screen).
     */
    private enum class GuideEnd(val result: String) { SUCCESS("success"), DISMISSED("dismissed"), INTERRUPTED("interrupted") }

    /** Records the open tutorial run as ended; a no-op when no cue was shown. */
    private fun endTutorial(end: GuideEnd) {
        tutorialOperation?.stage("closed", result = end.result)
        tutorialOperation = null
    }

    private fun closeGuide(end: GuideEnd) {
        endTutorial(end)
        clearCue()
        listenCueWaiting = false
        askAfterReply = false
        guideStep = null
        tabTour = null
        setGuideControlsVisible(false)
        updateAssistantVisibility()
        scheduleReplyCheck()
    }

    private fun showCue(target: View, line: TutorialLine, example: String? = null,
                        tapFirst: Boolean = false, reveal: Boolean = false) {
        if (foreground) narrator.present(line)
        if (guideCue?.target === target && androidx.core.view.ViewCompat.getStateDescription(target) == line.description) return
        val tutorial = tutorialOperation ?: Telemetry.start("tutorial").also { tutorialOperation = it }
        tutorial.stage(line.name.lowercase())  // e.g. elder_listen, comment, send_comment, elder_day
        guideCue?.clear()
        setGuideControlsVisible(true)
        val cue = TutorialCue(target, line.description, example, tapFirst)
        guideCue = cue
        updateAssistantVisibility()
        if (reveal) target.doOnLayout {
            if (guideCue === cue) target.requestRectangleOnScreen(
                Rect(0, 0, target.width, minOf(target.height, ui.dp(104))), true)
        }
    }

    private fun offerHelp(manual: Boolean = false) {
        if (!foreground || (!large && !manual) || screen != "home" || isDestroyed) return
        if (guideRoom != replyKey()) {
            guideRoom = replyKey()
            guidePostId = -1
            guideStep = null
        }
        val cards = feedCards
        val other = cards.firstOrNull { it.post.optInt("author_id") > 0 &&
            it.post.optInt("author_id") != session?.optInt("user_id") }
        val starting = manual || !seen(helpKey())
        // The guided reply's card was redrawn (its reply area closed): go on to 소식 물어보기.
        if (!starting && guideStep == GuideStep.REPLYING && askAfterReply) {
            if (cards.any { it.replyOpen && it.post.optInt("id") == guidePostId }) return
            askAfterReply = false
            guideStep = GuideStep.ASK
        }
        guideStep = when {
            starting -> if (cards.isEmpty()) GuideStep.COMPOSE else if (large) GuideStep.LISTEN else GuideStep.READ
            guideStep == GuideStep.READING -> GuideStep.COMPOSE
            // A feed refresh in the middle of the elderly guide keeps its place.
            guideStep in setOf(GuideStep.LISTEN, GuideStep.LISTEN_COMMENT, GuideStep.ASK) && cards.isNotEmpty() -> guideStep
            other != null && (!seen(replyKey()) || guideStep == GuideStep.REPLY) -> GuideStep.REPLY
            guideStep == GuideStep.READ && cards.isNotEmpty() -> GuideStep.READ
            guideStep in setOf(GuideStep.COMPOSE, GuideStep.READ) -> GuideStep.COMPOSE
            else -> null
        }
        if (starting) markSeen(helpKey())
        when (guideStep) {
            GuideStep.READ -> showCue(cards.first(), TutorialLine.READ, reveal = true)
            GuideStep.LISTEN -> {
                val card = cards.first()
                guidePostId = card.post.getInt("id")
                showCue(card.listenAction ?: card, TutorialLine.ELDER_LISTEN, reveal = true)
            }
            GuideStep.LISTEN_COMMENT -> {
                val card = cards.firstOrNull { it.post.optInt("id") == guidePostId } ?: cards.first()
                guidePostId = card.post.getInt("id")
                // Still reading the post aloud: the cue follows when it ends.
                if (card.audio.isPlaying) listenCueWaiting = true
                else { listenCueWaiting = false; showCue(card.replyAction ?: card, TutorialLine.ELDER_LISTEN_COMMENT, reveal = true) }
            }
            GuideStep.ASK -> {
                val card = cards.firstOrNull { it.post.optInt("id") == guidePostId }
                val ask = card?.findViewWithTag<View>("post-audio-ask")
                when {
                    ask != null -> showCue(ask, TutorialLine.ELDER_ASK, reveal = true)
                    // Still preparing the summary: wait, the button is pointed at as soon as it is drawn.
                    card?.audio?.visibility == View.VISIBLE -> Unit
                    // A redrawn feed has no summary open; move on to writing rather than loop back.
                    else -> { guideStep = GuideStep.COMPOSE; offerHelp(); return }
                }
            }
            GuideStep.COMPOSE -> {
                val top = page.findViewWithTag<View>("elder-compose")
                if (top != null) showCue(top, TutorialLine.ELDER_COMPOSE, reveal = true)
                else showCue(page.findViewWithTag<View>("home-compose") ?: return, TutorialLine.COMPOSE)
            }
            GuideStep.REPLY -> {
                val card = other ?: return
                guidePostId = card.post.getInt("id")
                // The elderly screen replies inside the card, so point at its 댓글 달기.
                val reply = if (large) card.replyAction else null
                if (reply != null) showCue(reply, TutorialLine.ELDER_REPLY, reveal = true)
                else showCue(card, TutorialLine.REPLY, reveal = true)
                markSeen(replyKey())
            }
            // No step applies any more (e.g. the composer was left unposted): the run did not finish.
            else -> closeGuide(GuideEnd.INTERRUPTED)
        }
        scheduleReplyCheck()
    }

    private fun showHelp() {
        guideRoom = replyKey()
        if (screen == "home") offerHelp(manual = true)
        else if (screen == "digest") {
            val listen = page.findViewWithTag<View>("elder-day-listen")
            if (listen != null) tourCue("day-listen", listen, TutorialLine.ELDER_DAY)
            else page.findViewWithTag<View>("elder-day-previous")?.let { tourCue("day-previous", it, TutorialLine.ELDER_DAY_PREVIOUS) }
        }
        else if (screen == "memories") {
            page.findViewWithTag<View>("memory-example")?.let { tourCue("memory-example", it, TutorialLine.ELDER_MEMORY_EXAMPLE) }
        }
        else if (screen == "detail") {
            val field = page.findViewWithTag<CommentComposer>("detail-comment") ?: return
            guideStep = GuideStep.REPLYING
            guidePostId = selectedPost?.optInt("id") ?: -1
            guideComment(field, reveal = true)
        }
    }

    private fun guideComment(field: CommentComposer, reveal: Boolean = false) {
        if (guideStep != GuideStep.REPLYING) return
        when {
            field.input.text.isEmpty() -> showCue(field.input, TutorialLine.COMMENT, "하고 싶은 말씀을 적어보세요", reveal = reveal)
            field.input.text.isNotBlank() -> showCue(field.sendButton, TutorialLine.SEND_COMMENT, reveal = reveal)
            else -> clearCue()
        }
    }

    private fun digest(date: String = digestDate, retry: Boolean = false) {
        digestDate = date
        navigation("하루", { home() }, name = "digest")
        val client = api; val chosen = LocalDate.parse(date)
        // One digest visit: screen_shown carries the summary state (ready, pending or empty), then listening.
        val digestOperation = Telemetry.start("daily_digest")
        heading("우리 가족의 하루", if (large) "가족이 보낸 하루 이야기를 들어 보세요." else "달력에서 함께한 날을 골라 보세요.")
        async({
            val history = client.request("digests/history/")
            val dates = history.getJSONArray("dates")
            val days = (0 until dates.length()).mapNotNull {
                runCatching { LocalDate.parse(dates.getString(it)) }.getOrNull()
            }.toSet()
            val summary = client.request("digests/?date=$date")
            val posts = if (summary.optString("status") == "ready") objects(summary.getJSONArray("posts"))
                else objects(client.request("posts/").getJSONArray("posts")).filter {
                    runCatching { OffsetDateTime.parse(it.optString("created_at")).atZoneSameInstant(ZoneId.of("Asia/Seoul")).toLocalDate() == chosen }.getOrDefault(false)
                }
            Triple(days, summary, posts)
        }, "가족의 하루 이야기를 정리하고 있어요.", waitHint = TodakWaitingView.SLOW_HINT) { (days, summary, posts) ->
            digestOperation.stage("screen_shown", fields = mapOf("reason" to summary.optString("status", "unknown"),
                "count" to posts.size))
            if (large) { elderDigest(chosen, summary, posts, client, digestOperation); return@async }
            content.addView(FeedCalendarSheet(this, ui, large, chosen, LocalDate.now(ZoneId.of("Asia/Seoul")), days,
                allowEmptyDays = true) { picked -> digest(picked.toString()) })
            ui.gap(content, 20); ui.label(content, "${chosen.monthValue}월 ${chosen.dayOfMonth}일의 소식", 22f, true)
            ui.gap(content, 12)  // the thumbnails would otherwise touch the heading
            val strip = ui.row(); val slider = HorizontalScrollView(this).apply { addView(strip) }
            posts.forEach { post ->
                strip.addView(dayThumbnail(post), LinearLayout.LayoutParams(ui.dp(108), ui.dp(122)).apply { marginEnd = ui.dp(8) })
            }
            content.addView(slider); ui.gap(content, 18)
            if (posts.isEmpty()) ui.note(content, "이날은 아직 올라온 소식이 없어요.", large)
            ui.button(content, "오늘 이야기 보기", height = 56) { digestStory(date) }.apply {
                tag = "digest-story-action"
                layoutParams.height = ui.dp(56)
            }
            ui.gap(content, 12)
            val text = summary.optString("text")
            if (text.isNotBlank() && summary.optString("status") == "ready") {
                content.addView(ReplyAudioButton(this, ui, digestSpeech(summary), client, speaker, summaries, large,
                    playLabel = "오늘 이야기 듣기", stopLabel = "듣기 중지", primary = true,
                    onPlay = { digestOperation.stage("playback_started") },
                    onFinished = { digestOperation.stage("playback_ended") }, compactPrimary = true).also {
                        replyPreview = it; it.tag = "digest-listen-action"
                    })
            } else {
                ui.ghost(content, "오늘 이야기 듣기", 56) { toast("하루 요약이 준비되면 들을 수 있어요.") }.apply {
                    tag = "digest-listen-action"
                    layoutParams = LinearLayout.LayoutParams(-1, ui.dp(56))
                }
                ui.gap(content, 12)
                ui.note(content, if (summary.optString("status") == "pending") "오늘 " + summary.optString("digest_time", room.optString("digest_time", "21:00")) + "에 하루 요약이 도착해요." else "하루 요약이 준비되면 들을 수 있어요.", large)
            }
        }
    }

    /**
     * One post in the day screen's thumbnail row. A post without photos shows its author's name, the same
     * way the written story's tiles do, instead of an empty box.
     */
    private fun dayThumbnail(post: JSONObject): View = FrameLayout(this).apply {
        background = ui.shape(ui.blush, 18); clipToOutline = true
        contentDescription = post.optString("author_name") + "님의 소식 보기"; isClickable = true; isFocusable = true
        setOnClickListener { digestReturn = "digest"; detail(post) }
        val photo = photoItems(post).firstOrNull()
        if (photo != null) {
            val image = ImageView(this@MainActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(image, FrameLayout.LayoutParams(-1, -1))
            remotePhoto(image, post, photo.getString("url"), thumbnail = true)
        } else addView(ui.text(post.optString("author_name").takeLast(2), if (large) 24f else 20f, true).apply {
            gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
    }

    /** A spinner in the same bordered box as ui.input, keeping the spinner's own dropdown arrow. */
    private fun addBoxedSpinner(parent: LinearLayout, spinner: Spinner) {
        val frame = FrameLayout(this).apply {
            background = ui.shape(Color.WHITE, stroke = true); setPadding(ui.dp(8), 0, ui.dp(4), 0)
        }
        frame.addView(spinner, FrameLayout.LayoutParams(-1, -1))
        parent.addView(frame, LinearLayout.LayoutParams(-1, ui.dp(56)))
    }

    /** Shared day navigation for the elderly preview and written story. */
    private fun elderDaySteps(parent: LinearLayout, chosen: LocalDate, select: (LocalDate) -> Unit): View {
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        val steps = ui.row()
        val previous = ui.ghost(steps, "◀ 전날", 64) {
            if (!busy) select(chosen.minusDays(1))
        }.apply {
            tag = "elder-day-previous"; contentDescription = "전날 이야기"
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(8) }
        }
        ui.ghost(steps, "다음 날 ▶", 64) { if (!busy && chosen.isBefore(today)) select(chosen.plusDays(1)) }.apply {
            tag = "elder-day-next"; contentDescription = "다음 날 이야기"
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            isEnabled = chosen.isBefore(today); alpha = if (isEnabled) 1f else .4f
        }
        parent.addView(steps, LinearLayout.LayoutParams(-1, -2))
        return previous
    }

    /** Elderly day view: browse the photos first, then listen to or read the same day's story. */
    private fun elderDigest(chosen: LocalDate, summary: JSONObject, posts: List<JSONObject>, client: ApiClient,
                            digestOperation: Telemetry.Operation) {
        val day = if (chosen == LocalDate.now(ZoneId.of("Asia/Seoul"))) "오늘" else "${chosen.monthValue}월 ${chosen.dayOfMonth}일"
        val previous = elderDaySteps(content, chosen) { picked ->
            if (picked.isBefore(chosen) && (tabTour == "day-previous" || tabTour == "day-listening")) closeGuide(GuideEnd.SUCCESS)
            digest(picked.toString())
        }
        ui.gap(content, 20)
        ui.label(content, "${day}의 이야기", 26f, true).tag = "elder-day-title"
        ui.gap(content, 12)
        if (posts.isNotEmpty()) {
            ui.label(content, "${day} 올라온 소식 ${posts.size}개", 22f, true)
            ui.gap(content, 8)
            val strip = ui.row()
            val slider = HorizontalScrollView(this).apply { tag = "elder-day-photos"; addView(strip) }
            posts.forEach { post ->
                strip.addView(dayThumbnail(post), LinearLayout.LayoutParams(ui.dp(120), ui.dp(136)).apply { marginEnd = ui.dp(8) })
            }
            content.addView(slider)
            ui.gap(content, 20)
        }
        val text = summary.optString("text")
        if (text.isNotBlank() && summary.optString("status") == "ready") {
            content.addView(ReplyAudioButton(this, ui, digestSpeech(summary), client, speaker, summaries, true,
                playLabel = "${day} 이야기 듣기", stopLabel = "듣기 중지", primary = true,
                onPlay = {
                    digestOperation.stage("playback_started")
                    if (tabTour == "day-listen") { tabTour = "day-listening"; clearCue() }
                },
                onFinished = {
                    digestOperation.stage("playback_ended")
                    if (tabTour == "day-listening") tourCue("day-previous", previous, TutorialLine.ELDER_DAY_PREVIOUS)
                }).also {
                    replyPreview = it; it.tag = "elder-day-listen"
                    if (startTabTour("digest")) tourCue("day-listen", it, TutorialLine.ELDER_DAY)
                })
        } else ui.note(content, when (summary.optString("status")) {
            "pending" -> "오늘 " + summary.optString("digest_time", room.optString("digest_time", "21:00")) + "에 하루 이야기가 도착해요."
            "empty" -> "이날은 가족이 남긴 소식이 없어요."
            else -> "하루 이야기가 준비되면 들을 수 있어요."
        }, true)
        // Like the standard tab, the written day can always be opened; it explains a pending summary itself.
        ui.gap(content, 12)  // the beige note and this beige button would otherwise read as one block
        ui.button(content, "오늘 이야기 보기", false, 76) { digestStory(chosen.toString()) }.apply { textSize = 23f }
        // Without a summary to listen to, the tour starts at stepping back a day.
        if (tabTour == null && startTabTour("digest")) tourCue("day-previous", previous, TutorialLine.ELDER_DAY_PREVIOUS)
    }

    /**
     * Three elderly memory examples. The first names the family member who posted most recently,
     * by the viewer-side relationship the server already resolved (or their name when that is generic).
     */
    private fun memoryExamples(): List<String> {
        val me = session?.optInt("user_id")
        val posts = feedSnapshot?.takeIf { feedSnapshotScope == feedScope() }?.optJSONArray("posts")?.let(::objects).orEmpty()
        val subject = posts.firstNotNullOfOrNull { post ->
            val relation = post.optString("relationship").trim()
            val name = post.optString("author_name").trim()
            when {
                post.optInt("author_id", -1) == me || relation in setOf("나", "오늘의 질문") -> null
                relation.isNotEmpty() && relation !in setOf("가족", "인척", "공동 부모 쪽 가족") -> relation
                name.isNotEmpty() -> name
                else -> null
            }
        }
        val first = subject?.let { "$it${topicParticle(it)} 요즘 어떻게 지내?" } ?: "가족들은 요즘 어떻게 지내?"
        return listOf(first, "지난 명절에 가족끼리 뭐 했었지?", "최근에 가족 중에 생일이나 기념일이 있었어?")
    }

    /** 은/는 by the final consonant of the last Hangul syllable. */
    private fun topicParticle(word: String): String {
        val last = word.lastOrNull() ?: return "는"
        return if (last in '가'..'힣' && (last - '가') % 28 != 0) "은" else "는"
    }

    private fun matchingMemoryState(saved: Bundle?): Bundle? = saved?.takeIf {
        session != null && room.has("id") &&
            it.getInt("userId", -1) == session?.optInt("user_id") &&
            it.getInt("roomId", -1) == room.optInt("id", -1) && it.getString("server") == sessions.serverUrl()
    }?.let { Bundle(it) }

    private fun rememberMemories(): Bundle? {
        // Retain the panel's original owner when saving, including during an account change.
        memoryTabState?.let { owner ->
            memoryPanel?.let { panel -> memoryTabState = Bundle(owner).apply { putAll(panel.snapshot()) } }
        }
        memoryTabState = matchingMemoryState(memoryTabState)
        return memoryTabState?.let { Bundle(it) }
    }

    private fun familyMemories(saved: Bundle? = null) {
        if (!room.has("id")) { roomChoice(); return }
        val restored = matchingMemoryState(saved) ?: rememberMemories()
        navigation("가족 추억 찾기", { home() }, name = "memories")
        memoryTabState = restored ?: Bundle().apply {
            putInt("userId", session!!.getInt("user_id")); putInt("roomId", room.getInt("id"))
            putString("server", sessions.serverUrl())
        }
        // Match the daily tab: same inset as its letter card, a 48dp first row, and centered text.
        ui.gap(content, if (large) 20 else 22)
        ui.label(content, "함께 쌓아온 추억 찾기", if (large) 30f else 26f, true).apply {
            gravity = Gravity.CENTER; minimumHeight = ui.dp(48)
        }
        ui.gap(content, 12)
        ui.label(content, "가족이 남긴 소식을 바탕으로\n궁금한 이야기를 찾아드려요.", if (large) 21f else 17f, color = ui.muted).gravity = Gravity.CENTER
        ui.gap(content, 24)
        val memoryScope = postingScope()
        memoryPanel = FamilyMemoryPanel(this, ui, large, api, questions, restored,
            renderPost = { parent, post ->
                val deck = PhotoLetterDeck(this, ui, listOf(post), large, post.getInt("id"),
                    load = { image, source, url -> remotePhoto(image, source, url, thumbnail = true) },
                    release = { imageLoader.release(it) },
                    open = { source -> detail(source, returnToMemories = rememberMemories()) },
                    reply = {}, changed = {}, showPagination = false, showReply = false)
                deck.currentCard.tag = "feed-post:${post.getInt("id")}"
                parent.addView(deck, LinearLayout.LayoutParams(-1, -2))
            },
            history = memoryScope?.let { drafts.memorySearches(it) }.orEmpty(),
            remember = { asked, found -> memoryScope?.let { drafts.addMemorySearch(it, asked, found.toJson()) } },
            examples = if (large) memoryExamples() else emptyList(),
            voice = if (large) kr.talkdock.app.ui.MemoryVoiceAccess(
                hasMicrophone = { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
                requestMicrophone = { panel ->
                    pendingMemoryPanel = panel; narrator.interrupt()
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), microphoneCode)
                },
                beforeRecording = { if (tabTour == "memory-voice" || tabTour == "memory-listening") closeGuide(GuideEnd.SUCCESS); narrator.interrupt(); speaker.stop(); replyPreview?.stop() }) else null,
            listen = if (large) ({ parent, answer ->
                ui.gap(parent, 12)
                parent.addView(ReplyAudioButton(this, ui, answer, api, speaker, summaries, true,
                    playLabel = "답변 듣기", stopLabel = "듣기 중지", primary = true,
                    onPlay = { if (tabTour == "memory-listen") { tabTour = "memory-listening"; clearCue() } },
                    onFinished = { if (tabTour == "memory-listening") tourCue("memory-voice", memoryPanel?.findViewWithTag("memory-voice-start"), TutorialLine.ELDER_MEMORY) }).also {
                        replyPreview = it
                        if (tabTour == "memory-example") tourCue("memory-listen", it, TutorialLine.ELDER_MEMORY_LISTEN)
                    })
            }) else null) {
            val username = session?.optString("username").orEmpty()
            val userId = session?.optInt("user_id")
            val big = large
            sessions.removeCurrent(); session = null; room = JSONObject(); imageLoader.clear()
            login(username, userId, big)
        }.also { panel ->
            content.addView(panel, LinearLayout.LayoutParams(-1, -2))
            if (startTabTour("memories")) tourCue("memory-example", panel.findViewWithTag("memory-example"), TutorialLine.ELDER_MEMORY_EXAMPLE)
        }
    }

    /** Elderly tabs run a short hands-on tour once, on their first visit; the header ✕ ends it. */
    private fun startTabTour(tab: String): Boolean {
        val key = "${helpKey()}:tab:$tab"
        if (!large || seen(key)) return false
        markSeen(key)
        return true
    }

    private fun tourCue(step: String, target: View?, line: TutorialLine) {
        tabTour = step
        val view = target ?: return
        view.post { if (tabTour == step && view.isAttachedToWindow && foreground) showCue(view, line, reveal = true) }
    }
    /**
     * A refresh failed while an earlier feed is on screen: the feed stays, and the user is told how to retry.
     * The banner (not a toast, which disappears and is cut to two lines on Android 12+) is pinned above
     * the feed, so the cause and the retry button stay visible at any restored scroll position.
     */
    private fun feedRefreshFailed(error: Throwable) {
        val task = ApiFailureMessages.Task.FEED_REFRESH
        hideFeedNotice()
        val body = (assistantViewport as? SwipeRefreshLayout) ?: return
        val cause = ApiFailureMessages.cause(error)?.line ?: (error as? ApiException)?.message ?: ApiFailureMessages.UNEXPECTED
        // Stacked, not one row: beside a button and the close icon the text would be squeezed to a narrow
        // column of many lines, especially in large-text mode.
        val notice = ui.column().apply {
            tag = "feed-refresh-notice"
            background = ui.shape(ui.blush, 16)
            setPadding(ui.dp(16), ui.dp(8), ui.dp(4), ui.dp(14))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val top = ui.row()
        top.addView(ui.text(task.title, if (large) 20f else 16f, true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(ui.iconButton("close", "안내 닫기") { hideFeedNotice() })
        notice.addView(top)
        notice.addView(ui.text(cause, if (large) 18f else 14f, color = ui.muted),
            LinearLayout.LayoutParams(-1, -2).apply { marginEnd = ui.dp(12) })
        ui.ghost(notice, "다시 불러오기", if (large) 56 else 44) { home(body) }.layoutParams =
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12); marginEnd = ui.dp(12) }
        page.addView(notice, page.indexOfChild(body), LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = ui.dp(16); marginEnd = ui.dp(16); bottomMargin = ui.dp(4)
        })
        feedNotice = notice
    }

    private fun hideFeedNotice() {
        feedNotice?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; feedNotice = null
    }

    /** Opens 문제 신고 over the current screen; [source] says where from, [failure] the error it came with. */
    private fun openBugReport(source: String, failure: ApiFailureMessages.Failure? = null) {
        if (isDestroyed || isFinishing) return
        val shot = runCatching { captureScreen() }.getOrNull()  // offered only; sent when the tester ticks the box
        BugReportDialog(this, ui, large, { if (session != null) api else apiClient() }, reportSender,
            screen = screen, source = source, failure = failure, screenshot = shot).show()
    }

    /** The activity's own window at most 720 px wide; dialogs on top are separate windows and are not included. */
    private fun captureScreen(): Bitmap? {
        val view = window.decorView.rootView
        if (view.width == 0 || view.height == 0) return null
        val scale = minOf(1f, 720f / view.width)
        val bitmap = Bitmap.createBitmap((view.width * scale).toInt(), (view.height * scale).toInt(), Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).apply { scale(scale, scale); view.draw(this) }
        return bitmap
    }

    private fun feedError(message: String) {
        content.removeAllViews()
        ui.art(content, "grandchild_sad", 180); ui.gap(content, 20)
        heading("소식을 불러오지 못했어요", message)
        ui.button(content, "다시 불러오기") { home() }
        ui.button(content, "가족방으로", false) { roomChoice() }
        ui.ghost(content, "문제 신고하기") { openBugReport("feed_error") }
    }
    private fun photoItems(post: JSONObject): List<JSONObject> {
        post.optJSONArray("images")?.let { return objects(it).filter { image -> image.optString("url").isNotBlank() } }
        val legacy = post.optString("image_url").takeIf { it.isNotBlank() && it != "null" }
        return if (legacy == null) emptyList() else listOf(json("url" to legacy))
    }

    private fun postPhotos(parent: LinearLayout, post: JSONObject) {
        val photos = photoItems(post)
        if (photos.isEmpty()) return
        parent.addView(PhotoCarousel(this, photos.size, large,
            load = { image, index -> remotePhoto(image, post, photos[index].getString("url")) },
            open = { index -> fullPhoto(post, index) },
            loadThumbnail = { image, index -> remotePhoto(image, post, photos[index].getString("url"), thumbnail = true) },
            release = { image -> imageLoader.release(image) }), LinearLayout.LayoutParams(-1, -2))
    }

    private fun fullPhoto(post: JSONObject, initial: Int = 0) {
        val photos = photoItems(post)
        if (photos.isEmpty()) return
        var index = initial.coerceIn(0, photos.lastIndex)
        val dialog = Dialog(this)
        val container = ui.column(16).apply { setBackgroundColor(Color.WHITE) }
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        val label = ui.label(container, "", 20f, true)
        container.addView(image, LinearLayout.LayoutParams(-1, 0, 1f))
        val controls = ui.row(); container.addView(controls)
        lateinit var previous: Button; lateinit var next: Button
        fun refresh() {
            remotePhoto(image, post, photos[index].getString("url"))
            label.text = "사진 ${index + 1} / ${photos.size}"
            previous.isEnabled = index > 0; next.isEnabled = index < photos.lastIndex
            previous.alpha = if (previous.isEnabled) 1f else 0.4f
            next.alpha = if (next.isEnabled) 1f else 0.4f
        }
        previous = ui.button(controls, "이전 사진", false) { if (index > 0) { index--; refresh() } }
        next = ui.button(controls, "다음 사진", false) { if (index < photos.lastIndex) { index++; refresh() } }
        previous.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(4) }
        next.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(4) }
        controls.visibility = if (photos.size > 1) View.VISIBLE else View.GONE
        ui.button(container, "닫기") { dialog.dismiss() }
        dialog.setContentView(container)
        dialog.setOnDismissListener { imageLoader.release(image) }
        dialog.show(); dialog.window?.setLayout(-1, -1)
        refresh()
    }

    private fun author(parent: LinearLayout, post: JSONObject) {
        val row = ui.row()
        val initials = post.getString("author_name").takeLast(2)
        val badge = ui.text(initials, 16f, true, ui.green).apply {
            gravity = Gravity.CENTER; background = ui.shape(ui.sage, 24); contentDescription = post.getString("author_name")
        }
        row.addView(badge, LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)))
        val labels = ui.column().apply { setPadding(ui.dp(12), 0, 0, 0) }
        ui.label(labels, post.getString("author_name"), if (large) 23f else 19f, true)
        val time = runCatching {
            OffsetDateTime.parse(post.getString("created_at")).format(DateTimeFormatter.ofPattern("M월 d일 HH:mm"))
        }.getOrDefault("")
        ui.label(labels, post.getString("relationship") + " · " + time, 14f, color = ui.muted)
        row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f)); parent.addView(row); ui.gap(parent, 14)
    }
    private fun detail(post: JSONObject, focusComment: Boolean = false, focusQuestion: Boolean = false,
                       audioAction: PostAudioAction? = null, returnToMemories: Bundle? = memoryReturn,
                       afterSubmit: Boolean = false) {
        val guidedReply = guideStep == GuideStep.REPLY && guidePostId == post.optInt("id")
        if (large && focusComment && post.optInt("author_id") > 0 && post.optInt("author_id") != session?.optInt("user_id"))
            markSeen(replyKey())
        if (screen == "home") guideStep = when {
            focusComment && (guidedReply || guideStep == GuideStep.READ) -> GuideStep.REPLYING
            guideStep == GuideStep.READ -> GuideStep.READING
            else -> null
        }
        selectedPost = post
        navigation("가족의 소식", {
            if (returnToMemories != null) familyMemories(returnToMemories) else if (digestReturn != null) {
                val story = digestReturn == "story"; digestReturn = null
                if (story) digestStory() else digest()
            } else home()
        }, name = "detail")
        memoryReturn = returnToMemories
        val client = api
        val postId = post.getInt("id")
        val revision = commentRefreshes[postId]
        async({ client.request("posts/$postId/") }, showLoading = !afterSubmit, blockNavigation = !afterSubmit) { data ->
            selectedPost = data
            val card = ui.card(content)
            detailCard = card
            author(card, data)
            ui.label(card, data.getString("caption").ifBlank { "사진으로 남긴 오늘의 하루" }, if (large) 23f else 18f)
            ui.gap(card, 12); postPhotos(card, data)
            val audio = postAudio(data).also { detailPostAudio = it }
            // Without the assistant menu, the elderly detail screen listens from its own button.
            if (large) card.addView(audio.toggle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            card.addView(audio, LinearLayout.LayoutParams(-1, -2))
            when (audioAction) {
                PostAudioAction.LISTEN -> audio.togglePlayback()
                PostAudioAction.SUMMARY -> audio.showSummary()
                null -> Unit
            }
            if (focusQuestion) card.post { openAssistantConversation(data, client) }
            val commentList = ui.column().also { content.addView(it) }
            fun showComments(comments: List<JSONObject>) {
                commentList.removeAllViews()
                feedCommentCache[postId] = comments
                ui.gap(commentList, 24)
                ui.label(commentList, "댓글 ${comments.size}", if (large) 24f else 20f, true)
                ui.gap(commentList, 20)
                commentBubbles(commentList, comments)
            }
            showComments(latestComments(postId, revision, objects(data.getJSONArray("comments"))))
            ui.gap(content, 12)
            val composer = CommentComposer(this, ui, large, title = "", hintText = "댓글 남기기", compact = true,
                onVoice = { voice(data, fromDetail = true) }) { comment -> textComment(postId, comment) }
            val footer = ui.column(12).apply { setBackgroundColor(ui.paper) }
            footer.addView(composer, LinearLayout.LayoutParams(-1, -2))
            page.addView(footer, LinearLayout.LayoutParams(-1, -2))
            composer.tag = "detail-comment"
            keepCommentDraft(postId, composer)
            val text = composer.input
            text.doAfterTextChanged { guideComment(composer) }
            commentTarget = CommentTarget(postId, composer, ::showComments)
            if (pendingCommentNotice == postId) {
                composer.showSaved()
                pendingCommentNotice = null
            }
            updatePosting()
            if (guideStep == GuideStep.REPLYING) guideComment(composer)
            if (guideStep == GuideStep.READING)
                page.findViewWithTag<View>("guide-back")?.let { showCue(it, TutorialLine.BACK) }
            if (focusComment) {
                val number = pageNumber
                text.requestFocus()
                text.post {
                    if (number == pageNumber && text.isAttachedToWindow) {
                        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(text, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            }
        }
    }
    private fun launchPhotoChooser() {
        if (photoAttachmentSheet?.isShowing == true) return
        if (selectedPhotos().size >= 5) { toast("사진은 5장까지 추가할 수 있어요. 먼저 첨부 사진을 빼 주세요."); return }
        caption = captionInput?.text?.toString() ?: caption
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        val sheet = PhotoAttachmentSheet(ui, large, 5 - selectedPhotos().size,
            takePhoto = { launchCamera() }, openGallery = { launchGallery() }, choosePhotos = { acceptPickedPhotos(it) })
        photoAttachmentSheet = sheet
        sheet.setOnDismissListener { if (photoAttachmentSheet === sheet) photoAttachmentSheet = null }
        sheet.show()
    }
    private fun launchGallery() {
        // Snapshot the draft before opening the gallery, including on rotation.
        caption = captionInput?.text?.toString() ?: caption
        runCatching {
            photoPicker.launch(Intent(this, PhotoPickerActivity::class.java).putExtra(PhotoPickerActivity.MAX_PHOTOS, 5 - selectedPhotos().size))
        }.onFailure { toast("사진첩을 열 수 없어요.") }
    }
    private fun launchCamera() {
        val directory = File(filesDir, "camera").apply { mkdirs() }
        val output = File.createTempFile("capture-", ".jpg", directory)
        val uri = FileProvider.getUriForFile(this, packageName + ".photos", output)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("사진 저장", uri)
        }
        pendingPhoto = output
        try { startActivityForResult(intent, cameraCode) }
        catch (_: android.content.ActivityNotFoundException) { output.delete(); pendingPhoto = null; toast("카메라를 열 수 없어요. 사진첩에서 골라 주세요.") }
    }
    @Deprecated("Platform result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == cameraCode) {
            caption = captionInput?.text?.toString() ?: caption
            val output = pendingPhoto; pendingPhoto = null
            if (resultCode == RESULT_OK && output != null && output.length() > 0) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(output.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > maxPhotoPixels) {
                    output.delete(); toast("사진이 너무 크거나 읽을 수 없어요. 다른 사진을 선택해 주세요.")
                    composer()
                    return
                }
                if (selectedPhotos().size >= 5) {
                    output.delete(); toast("사진은 5장까지 추가할 수 있어요.")
                } else if (photo == null) photo = output else extraPhotos.add(output)
                composer()
            } else { output?.delete(); composer() }
        }
    }
    private fun selectedPhotos(): List<File> = listOfNotNull(photo) + extraPhotos
    /** Saves the unfinished post for the room it was written in, then empties the composer (photos stay on disk). */
    private fun stashPostDraft() {
        caption = captionInput?.text?.toString() ?: caption
        val scope = postDraftScope
        if (scope != null && (selectedPhotos().isNotEmpty() || caption.isNotBlank())) drafts.savePost(scope, caption, selectedPhotos())
        resetPhotoDraft()
    }
    private fun savePostDraft() {
        caption = captionInput?.text?.toString() ?: caption
        postDraftScope?.let { drafts.savePost(it, caption, selectedPhotos()) }
    }
    /** Opening the composer with nothing in it continues the post saved on this phone. */
    private fun restorePostDraft() {
        val scope = postingScope() ?: return
        val saved = drafts.post(scope) ?: return
        caption = saved.text; photo = saved.photos.firstOrNull(); extraPhotos.clear(); extraPhotos.addAll(saved.photos.drop(1).take(4))
        toast("임시 저장한 소식을 불러왔어요.")
    }
    /** Unsent comment text survives closing the app; the field is restored when the same post is opened again. */
    private fun keepCommentDraft(postId: Int, composer: CommentComposer) {
        val scope = postingScope() ?: return
        if (composer.input.text.isEmpty()) drafts.comment(scope, postId)?.let { saved ->
            composer.input.setText(saved); composer.input.setSelection(saved.length)
        }
        composer.input.doAfterTextChanged { if (postingScope() == scope) drafts.saveComment(scope, postId, it?.toString().orEmpty()) }
    }
    private fun clearPhotoDraft() {
        selectedPhotos().forEach { it.delete() }
        resetPhotoDraft()
    }
    private fun resetPhotoDraft() {
        photo = null; extraPhotos.clear(); caption = ""; postVoiceText = ""; draftPhotoIndex = 0
    }
    private fun copyGalleryPhotos(uris: List<Uri>): List<File> {
        val directory = File(filesDir, "camera").apply { mkdirs() }
        val files = mutableListOf<File>()
        try {
            uris.forEach { uri ->
                val output = File.createTempFile("picked-", ".jpg", directory)
                files.add(output)
                contentResolver.openInputStream(uri)?.use { source ->
                    output.outputStream().use { destination ->
                        source.copyTo(destination)
                    }
                } ?: throw ApiException("사진을 읽지 못했어요.")
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(output.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > maxPhotoPixels) {
                    throw ApiException("읽을 수 없거나 너무 큰 사진이에요. 다른 사진을 선택해 주세요.")
                }
            }
            return files
        } catch (error: Exception) {
            files.forEach { it.delete() }
            if (error is SecurityException) throw ApiException("사진 접근 권한이 바뀌었어요. 사진첩에서 다시 선택해 주세요.")
            throw error
        }
    }
    private fun composer() {
        if (screen == "home" && guideStep != null) guideStep = GuideStep.WRITING
        if (screen != "post") {
            if (selectedPhotos().isEmpty() && caption.isBlank() && postVoiceText.isBlank() && guideStep != GuideStep.WRITING) restorePostDraft()
            postDraftScope = postingScope()
        }
        val files = selectedPhotos()
        draftPhotoIndex = draftPhotoIndex.coerceIn(0, files.lastIndex.coerceAtLeast(0))
        navigation("소식 쓰기", { discardPhoto() }, name = "post")
        ui.note(content, "글만 써도 괜찮아요.\n사진은 최대 5장까지 함께 보낼 수 있어요.", large)
        ui.gap(content, 20)
        val text = ui.input(content, "가족에게 전할 이야기", "오늘은 어떤 하루였나요?\n가족에게 전하고 싶은 이야기를 적어보세요.", multiline = true, initial = caption)
        text.layoutParams = text.layoutParams.apply { height = ui.dp(if (large) 220 else 180) }
        captionInput = text
        postVoiceInput = PostVoiceInput(ui, large, api, summaries,
            requestPermission = { narrator.interrupt(); requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), microphoneCode) },
            initial = postVoiceText, remember = { postVoiceText = it },
            beforeRecording = { narrator.interrupt(); speaker.stop() }, insert = { recognizedText ->
                val combined = listOf(text.text.toString().trimEnd(), recognizedText).filter { it.isNotBlank() }.joinToString("\n")
                if (combined.length > 2000) false else {
                    text.setText(combined); text.setSelection(combined.length); caption = combined; true
                }
            }).also { content.addView(it) }
        val previews = files.map { localPreview(it) }
        val hasInvalidPhoto = previews.any { it == null }
        content.addView(DraftPhotoStrip(this, previews, large,
            remove = { index ->
                caption = captionInput?.text?.toString() ?: caption
                val file = files[index]
                val remaining = selectedPhotos().filter { it != file }
                file.delete(); photo = remaining.firstOrNull(); extraPhotos.clear(); extraPhotos.addAll(remaining.drop(1))
                draftPhotoIndex = index.coerceAtMost(remaining.lastIndex.coerceAtLeast(0)); composer()
            }, choose = { caption = text.text.toString(); launchPhotoChooser() }), LinearLayout.LayoutParams(-1, -2))
        if (hasInvalidPhoto) ui.label(content, "읽을 수 없는 사진이 있어요. 빼거나 다시 선택해 주세요.", 18f)
        ui.gap(content, 16)
        ui.label(content, "사진 ${files.size} / 5장", 14f, color = ui.muted)
        ui.gap(content, 12)
        ui.button(content, "가족에게 전하기", height = if (large) 76 else 56) {
            if (captionInput !== text) return@button
            val draft = text.text.toString().trim()
            if (draft.length > 2000) { toast("이야기는 2,000자까지 남길 수 있어요."); return@button }
            if (files.isEmpty() && draft.isBlank()) { toast("글이나 사진을 하나 이상 남겨 주세요."); return@button }
            if (hasInvalidPhoto) { toast("읽을 수 없는 사진을 다시 선택해 주세요."); return@button }
            val scope = postingScope() ?: return@button
            narrator.interrupt()
            if (guideStep == GuideStep.WRITING) closeGuide(GuideEnd.SUCCESS)
            resetPhotoDraft(); drafts.clearPost(scope)
            outgoing.submit(OutgoingPosts.Upload(scope, OutgoingPosts.Kind.POST, draft,
                thumbnail = previews.firstOrNull(), files = files) { client, progress ->
                client.uploadPost(files, draft, progress)
            }, postingClient())
            loadFeed(afterSubmit = true)
        }
        ui.gap(content, 16); ui.label(content, "작성한 소식은 이 가족방에만 보여요.", 14f, color = ui.muted)
        if (guideStep == GuideStep.WRITING) {
            fun updateWritingCue() {
                if (guideStep != GuideStep.WRITING) return
                setGuideControlsVisible(true)
                if (text.text.isEmpty() && files.isEmpty())
                    showCue(text, TutorialLine.WRITE, "오늘 있었던 일을 적어보세요", tapFirst = true)
                else clearCue()
            }
            updateWritingCue()
            text.doAfterTextChanged { updateWritingCue() }
        }
    }
    private fun localPreview(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 20_000_000) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 640) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, options)
        if (bitmap == null) return null
        val orientation = runCatching {
            android.media.ExifInterface(file.absolutePath).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)
        }.getOrDefault(1)
        val matrix = android.graphics.Matrix()
        when (orientation) {
            2 -> matrix.setScale(-1f, 1f)
            3 -> matrix.setRotate(180f)
            4 -> matrix.setScale(1f, -1f)
            5 -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            6 -> matrix.setRotate(90f)
            7 -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            8 -> matrix.setRotate(-90f)
        }
        val upright = if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }
    private fun discardPhoto() {
        caption = captionInput?.text?.toString() ?: caption
        if (selectedPhotos().isEmpty() && caption.isBlank()) { home(); return }
        AlertDialog.Builder(this).setTitle("소식 작성을 그만할까요?")
            .setMessage("임시 저장하면 다음에 소식 쓰기를 열 때 이어서 쓸 수 있어요.")
            .setPositiveButton("그만하기") { _, _ -> postDraftScope?.let(drafts::clearPost); clearPhotoDraft(); home() }
            .setNeutralButton("임시 저장") { _, _ -> stashPostDraft(); toast("소식을 임시 저장했어요."); home() }
            .setNegativeButton("계속 쓰기", null).show()
    }
    private fun stopPostAudio() {
        activePostAudio?.stop()
        activePostAudio = null
    }
    /** Elderly feed: open the reply area inside the card; a second tap closes it. */
    /** Ends a guided reply: the elderly first guide goes on to 소식 물어보기, any other reply guide closes. */
    /** sent = the reply area closed because the reply was sent, not because it was closed unsent. */
    private fun finishReplyGuide(postId: Int, sent: Boolean) {
        if (guideStep != GuideStep.REPLYING) return
        if (!askAfterReply || postId != guidePostId) { closeGuide(if (sent) GuideEnd.SUCCESS else GuideEnd.INTERRUPTED); return }
        askAfterReply = false
        guideStep = GuideStep.ASK
        clearCue()
        // The summary stays open during the guide; if its button is redrawn, askShown points at it again.
        feedCards.firstOrNull { it.post.optInt("id") == guidePostId }?.audio
            ?.findViewWithTag<View>("post-audio-ask")?.let { showCue(it, TutorialLine.ELDER_ASK, reveal = true) }
    }

    private fun toggleInlineReply(card: FeedPostCard) {
        if (busy || screen != "home") return
        if (card.replyOpen) { card.hideReply(); finishReplyGuide(card.post.optInt("id"), sent = false); return }
        feedCards.filter { it !== card && it.replyOpen }.forEach { it.hideReply() }
        val post = card.post
        val tour = guideStep == GuideStep.LISTEN_COMMENT && guidePostId == post.optInt("id")
        // Cancel playback on another card so its pending summary cannot close this reply.
        if (activePostAudio !== card.audio) stopPostAudio()
        // During the elderly guide the summary stays, because 소식 물어보기 below it comes next.
        if (!tour) card.audio.dismiss()
        if (post.optInt("author_id") > 0 && post.optInt("author_id") != session?.optInt("user_id")) markSeen(replyKey())
        // The reply tutorial continues inside the card: comment field, then send.
        // In the elderly first guide it also leads on to 소식 물어보기 after the comment is sent or closed.
        val guided = tour || guideStep in setOf(GuideStep.REPLY, GuideStep.REPLYING) && guidePostId == post.optInt("id")
        if (guided) { askAfterReply = tour || askAfterReply; guideStep = GuideStep.REPLYING; clearCue() }
        // Opening another post's reply leaves the guided step unfinished.
        else if (guideStep != null) closeGuide(GuideEnd.INTERRUPTED)
        val panel = card.reply ?: ElderReplyPanel(this, ui, post, api, summaries,
            hasMicrophone = { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
            requestMicrophone = { pending ->
                pendingReplyPanel = pending; narrator.interrupt()
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), microphoneCode)
            },
            beforeRecording = { narrator.interrupt(); stopPostAudio() },
            close = { card.hideReply(); finishReplyGuide(post.optInt("id"), sent = false) },
            login = {
                val username = session?.optString("username").orEmpty()
                val userId = session?.optInt("user_id"); val big = large
                sessions.removeCurrent(); session = null; room = JSONObject(); imageLoader.clear()
                login(username, userId, big)
            },
            // Same background queue as other comments: the status bar shows progress and retry,
            // and the card's comments refresh when the send completes.
            submitText = { text ->
                // textComment interrupts the narrator, so the next cue's voice starts after it.
                card.hideReply(); textComment(post.getInt("id"), text)
                finishReplyGuide(post.optInt("id"), sent = true)
            },
            submitVoice = { draft, text ->
                val scope = postingScope()
                if (scope != null) {
                    card.hideReply(); narrator.interrupt()
                    finishReplyGuide(post.optInt("id"), sent = true)
                    enqueueVoiceComment(scope, post.getInt("id"), draft, text,
                        Telemetry.resume(draft.optString("_telemetry_operation_id"), "voice_reply"))
                }
            })
        if (card.reply == null) keepCommentDraft(post.getInt("id"), panel.composer)
        if (card.reply == null) panel.composer.input.doAfterTextChanged {
            if (guideStep == GuideStep.REPLYING && guidePostId == post.optInt("id")) guideComment(panel.composer)
        }
        card.showReply(panel)
        if (guided) panel.post { if (panel.isAttachedToWindow) guideComment(panel.composer, reveal = true) }
        panel.post {
            if (panel.isAttachedToWindow)
                panel.requestRectangleOnScreen(Rect(0, 0, panel.width, minOf(panel.height, ui.dp(260))), false)
        }
    }

    private fun postAudio(post: JSONObject): InlinePostAudio = InlinePostAudio(
        this, ui, post, large, api, speaker, summaries,
        activate = { audio ->
            narrator.interrupt()
            if (activePostAudio !== audio) stopPostAudio()
            activePostAudio = audio
            // Listening moves on from replying: close any reply area left open in the feed.
            feedCards.filter { it.replyOpen }.forEach { it.hideReply(); finishReplyGuide(it.post.optInt("id"), sent = false) }
            if (guideStep == GuideStep.LISTEN && screen == "home" && post.optInt("id") == guidePostId) {
                // Point at 댓글 달기 only after the summary has been read (see playbackChanged).
                guideStep = GuideStep.LISTEN_COMMENT
                listenCueWaiting = true
                clearCue()
            }
        },
        login = {
            val username = session?.optString("username").orEmpty()
            val userId = session?.optInt("user_id"); val big = large
            sessions.removeCurrent(); session = null; room = JSONObject(); imageLoader.clear()
            login(username, userId, big)
        },
        playbackChanged = { updateAssistantContext() },
        finished = {
            if (listenCueWaiting && guideStep == GuideStep.LISTEN_COMMENT && screen == "home" && post.optInt("id") == guidePostId) {
                listenCueWaiting = false
                feedCards.firstOrNull { it.post.optInt("id") == guidePostId }?.replyAction?.let {
                    showCue(it, TutorialLine.ELDER_LISTEN_COMMENT, reveal = true)
                }
            }
        },
        ask = if (large) ({ if (!busy) {
            // Elderly guide: asking is the last step before writing, shown once the question window closes.
            // Asking before the guided comment is sent also counts as this step.
            val replyingFirst = guideStep == GuideStep.REPLYING && askAfterReply
            if ((guideStep == GuideStep.ASK || replyingFirst) && guidePostId == post.optInt("id")) {
                askAfterReply = false
                guideStep = GuideStep.READING; clearCue()
                feedCards.firstOrNull { it.post.optInt("id") == guidePostId }?.hideReply()
            }
            closeAssistantMenu(); openAssistantConversation(JSONObject(post.toString()), api)
        } }) else null,
        askShown = if (large) ({ button ->
            if (guideStep == GuideStep.ASK && screen == "home" && guidePostId == post.optInt("id")) showCue(button, TutorialLine.ELDER_ASK, reveal = true)
        }) else null,
        speechClosing = if (large) kr.talkdock.app.data.ReplyPrompt.forPost(post, session?.optInt("user_id")) else null,
    )
    private fun voice(post: JSONObject, fromDetail: Boolean = false) {
        selectedPost = post; recognized = ""; voiceFromDetail = fromDetail; voiceStartedAt = 0L
        navigation("말로 답장", { leaveVoice(post) }, name = "voice")
        val photo = photoItems(post).firstOrNull()
        if (photo != null) {
            val preview = ui.photo(content, height = 190).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            remotePhoto(preview, post, photo.getString("url"), thumbnail = true)
            ui.gap(content, 12)
        }
        ui.label(content, post.optString("caption").ifBlank { "사진으로 남긴 오늘의 하루" }, if (large) 25f else 22f, true).apply {
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        ui.gap(content, 20)
        val sheet = ui.card(content, ui.paper, padding = 24, stroke = false)
        ui.label(sheet, post.optString("author_name") + "님에게 답장", if (large) 26f else 22f, true).gravity = Gravity.CENTER
        ui.gap(sheet, 20)
        voiceStatus = ui.label(sheet, "버튼을 누르고 말씀해 주세요", if (large) 25f else 22f, true).apply { gravity = Gravity.CENTER }
        voiceText = ui.label(sheet, "말하기 시작을 누르면 녹음이 시작돼요.", if (large) 20f else 16f, color = ui.muted).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(10), 0, ui.dp(12))
        }
        voiceWave = VoiceRecordingView(this, ui, { recorder?.active == true }, { voiceStartedAt }).also {
            sheet.addView(it, LinearLayout.LayoutParams(-1, ui.dp(90)))
        }
        voiceButton = Button(this).apply {
            text = "●"; textSize = 30f; setTextColor(Color.WHITE); isAllCaps = false
            background = ui.shape(ui.coralDeep, 48); elevation = 0f; stateListAnimator = null
            contentDescription = "말하기 시작"
            setOnClickListener {
                if (recognized.isNotBlank()) prepareVoice(post)
                else if (recorder?.active == true || recording != null) {
                    if (recorder?.active == true) finishRecording()
                    val audio = recording
                    if (audio == null) toast("조금 더 길게 다시 말씀해 주세요.")
                    else {
                        val client = api
                        async({ client.tracked(voiceOperation ?: Telemetry.start("voice_reply")).transcribe(post.getInt("id"), audio) }, "말씀을 글로 바꾸고 있어요.", failure = { error ->
                            val status = (error as? ApiException)?.status ?: 0
                            if (status in setOf(401, 403, 404) || (error as? ApiException)?.isMaintenance == true) false
                            else {
                                val rerecord = status in setOf(400, 413, 415, 422)
                                val failure = ApiFailureMessages.failure(ApiFailureMessages.Task.VOICE_REPLY, error)
                                val title = failure?.title ?: if (error is ApiException) ApiFailureMessages.actionTitle("voice", status)
                                    else ApiFailureMessages.Task.VOICE_REPLY.title
                                AlertDialog.Builder(this@MainActivity).setTitle(title)
                                    .setMessage(failure?.body ?: (error as? ApiException)?.message
                                        ?: (ApiFailureMessages.UNEXPECTED + "\n" + ApiFailureMessages.Task.VOICE_REPLY.next))
                                    .setPositiveButton(if (rerecord) "다시 말하기" else "다시 시도") { _, _ ->
                                        if (rerecord) voice(post, voiceFromDetail) else voiceButton?.performClick()
                                    }.setNegativeButton("나중에", null).show()
                                true
                            }
                        }) {
                            voiceOperation?.stage("stt_completed")
                            recognized = it.getString("recognized"); voiceText?.text = recognized
                            voiceStatus?.text = "이렇게 들었어요."
                            audio.delete(); recording = null; prepareVoice(post)
                        }
                    }
                } else startVoice(post)
            }
        }.also { sheet.addView(it, LinearLayout.LayoutParams(ui.dp(88), ui.dp(88)).apply { gravity = Gravity.CENTER_HORIZONTAL }) }
        ui.gap(sheet, 8)
        voiceControlLabel = ui.label(sheet, "말하기 시작", 17f, color = ui.muted).apply { gravity = Gravity.CENTER }
    }
    private fun voiceState(label: String, recording: Boolean) {
        voiceButton?.text = if (recording) "■" else "●"
        voiceButton?.contentDescription = label
        voiceControlLabel?.text = label; voiceWave?.invalidate()
    }

    private fun leaveVoice(post: JSONObject) {
        if (dailyVoicePurpose != null) { dailyVoicePurpose = null; dailyQuestions(dailyQuestionState); return }
        if (voiceFromDetail) detail(post) else home()
    }
    private fun finishRecording() {
        recording = runCatching { recorder?.finish() }.getOrNull()
        voiceState(if (recording == null) "다시 말하기" else "보낼 내용 확인하기", false)
        voiceStatus?.text = if (recording == null) "조금 더 길게 다시 말씀해 주세요." else "녹음을 마쳤어요. 보낼 내용을 확인해 주세요."
    }
    private fun startVoice(post: JSONObject) {
        narrator.interrupt()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceOperation = Telemetry.start("voice_reply"); awaitingVoicePermission = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), microphoneCode); return
        }
        if (!awaitingVoicePermission) voiceOperation = Telemetry.start("voice_reply")
        awaitingVoicePermission = false
        recognized = ""; speaker.stop(); recording?.delete(); recording = null
        recorder?.close()
        val number = pageNumber
        recorder = Recorder(this) { runOnUiThread { if (number == pageNumber) finishRecording() } }
        runCatching { recorder?.start(voiceOperation); voiceOperation = recorder?.operation }.fold({
            voiceStartedAt = android.os.SystemClock.elapsedRealtime()
            voiceState("말하기 마치기", true)
            voiceStatus?.text = "듣고 있어요"
            voiceText?.text = "최대 1분 · 마치기 버튼을 누르면 글로 바꿔요."
        }, { voiceStatus?.text = "녹음을 시작하지 못했어요. 마이크 사용을 확인해 주세요." })
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (permissions.contains(Manifest.permission.RECORD_AUDIO) && pendingReplyPanel == null && pendingMemoryPanel == null) {
            voiceOperation?.stage("microphone_permission", if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) "success" else "error",
                fields = mapOf("error_code" to if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) "none" else "permission_denied"))
        }
        if (code == microphoneCode) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED && screen == "post" && foreground) postVoiceInput?.start()
            else if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED && screen == "voice" && foreground) selectedPost?.let { startVoice(it) }
            else if (pendingMemoryPanel != null && screen == "memories") {
                val panel = pendingMemoryPanel; pendingMemoryPanel = null
                if (panel?.isAttachedToWindow == true) {
                    if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED && foreground) panel.startVoice()
                    else { panel.microphoneDenied(); toast("앱 설정에서 마이크 사용을 허용할 수 있어요.") }
                }
            }
            else if (pendingReplyPanel != null && screen == "home") {
                val panel = pendingReplyPanel; pendingReplyPanel = null
                if (panel?.isAttachedToWindow == true) {
                    if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED && foreground) panel.startRecording()
                    else { panel.microphoneDenied(); toast("앱 설정에서 마이크 사용을 허용할 수 있어요.") }
                }
            }
            else { voiceStatus?.text = "말로 답장하려면 마이크 사용을 허용해 주세요."; toast("앱 설정에서 마이크 사용을 허용할 수 있어요.") }
        }
    }
    private fun prepareVoice(post: JSONObject) {
        recorder?.cancel()
        dailyVoicePurpose?.let { purpose ->
            dailyQuestionState = (dailyQuestionState ?: Bundle()).apply {
                putString(if (purpose == "answer") "draftText" else "commentDraft", recognized)
                if (purpose == "answer") { putString("source", "voice"); putBoolean("editing", true) }
            }
            dailyVoicePurpose = null; dailyQuestions(dailyQuestionState)
            toast("글로 바꿨어요. 내용을 확인한 뒤 보내 주세요.")
            return
        }
        val client = api.tracked(voiceOperation ?: Telemetry.start("voice_reply")); val data = json("recognized" to recognized)
        async({ client.request("posts/" + post.getInt("id") + "/replies/prepare/", "POST", data) }, "가족에게 전할 댓글을 정리하고 있어요.", task = ApiFailureMessages.Task.REPLY_PREPARE, waitHint = TodakWaitingView.SLOW_HINT) { review(post, it) }
    }
    private fun review(post: JSONObject, draft: JSONObject) {
        voiceOperation?.stage("draft_shown")
        navigation("답장 확인", { voice(post, voiceFromDetail) }, name = "review")
        heading("이렇게 전할까요?", "보내기를 누르면 가족 모두가 볼 수 있어요.")
        author(content, post); postPhotos(content, post); ui.gap(content, 24)
        if (post.optString("caption").isNotBlank()) { ui.note(content, post.getString("caption"), large); ui.gap(content, 20) }
        ui.label(content, "내가 한 말", 18f, color = ui.muted); ui.gap(content, 8)
        ui.note(content, draft.getString("recognized"), true); ui.gap(content, 24)
        val replyHeading = ui.row(); content.addView(replyHeading)
        replyHeading.addView(ui.text("가족에게 전할 댓글", if (large) 22f else 18f, color = ui.muted),
            LinearLayout.LayoutParams(0, -2, 1f))
        val suggested = draft.optString("converted").ifBlank { draft.optString("recognized") }
        val commentInput = ui.voiceCommentInput(content, suggested, large)
        val preview = ReplyAudioButton(this, ui, suggested, api, speaker, summaries, large,
            onPlay = narrator::interrupt, editedText = { commentInput.text.toString() })
        replyHeading.addView(preview)
        replyPreview = preview
        val send = ui.button(content, "가족에게 보내기", height = 76) {
            if (screen != "review") return@button
            val scope = postingScope() ?: return@button
            val text = commentInput.text.toString()
            if (text.isBlank() || text.length > 2000) {
                commentInput.error = "댓글을 1자 이상 2,000자 이하로 입력해 주세요."
                return@button
            }
            narrator.interrupt()
            if (guideStep == GuideStep.REPLYING) closeGuide(GuideEnd.SUCCESS)
            enqueueVoiceComment(scope, post.getInt("id"), draft, text, voiceOperation ?: Telemetry.start("voice_reply"))
            detail(post, afterSubmit = true)
        }
        if (guideStep == GuideStep.REPLYING) showCue(send, TutorialLine.SEND_VOICE)
        ui.button(content, "다시 말하기", false, 76) { voice(post, voiceFromDetail) }
    }
    private fun enqueueVoiceComment(scope: PostingScope, postId: Int, draft: JSONObject, text: String,
                                    operation: Telemetry.Operation) {
        val draftId = draft.getInt("id")
        val suggested = draft.optString("converted").ifBlank { draft.optString("recognized") }
        operation.stage("draft_confirmed", fields = mapOf("draft_edited" to (text != suggested)))
        outgoing.submit(OutgoingPosts.Upload(scope, OutgoingPosts.Kind.VOICE_REPLY, text, postId,
            operation = operation) { client, _ ->
            client.request("replies/$draftId/send/", "POST", json("text" to text))
        }, postingClient())
    }

    /** Calendar shortcut from the main header: any past or current day opens that day's collected posts. */
    private fun pickFeedDate(select: (LocalDate) -> Unit = { digest(it.toString()) }) {
        val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
        val selected = runCatching { LocalDate.parse(digestDate) }.getOrDefault(today).let { if (it.isAfter(today)) today else it }
        if (calendarDialog != null) return
        closeAssistantMenu()
        val client = api
        // Only days the server can build a digest for (today, days with posts, existing digests) are offered.
        // A failed date list must not replace the feed with the home error screen; maintenance and 401 keep their shared handling.
        async({ client.request("digests/history/") }, showLoading = false, failure = { error ->
            val handled = !(error is ApiException && error.status == 401)
            // Two-line toast: a longer one is cut off before the next step on Android 12+.
            if (handled) toast(if (ApiFailureMessages.cause(error) != null) ApiFailureMessages.DIGEST_DATES_TOAST
                else (error as? ApiException)?.message ?: ApiFailureMessages.DIGEST_DATES_TOAST)
            handled
        }) { data ->
            val list = data.optJSONArray("dates") ?: org.json.JSONArray()
            val available = (0 until list.length()).mapNotNull { runCatching { LocalDate.parse(list.getString(it)) }.getOrNull() }.toSet()
            showFeedCalendar(selected, today, available + today, select)
        }
    }

    private fun showFeedCalendar(selected: LocalDate, today: LocalDate, available: Set<LocalDate>, select: (LocalDate) -> Unit) {
        if (calendarDialog != null) return
        val dialog = Dialog(this)
        calendarDialog = dialog
        dialog.setContentView(FeedCalendarSheet(this, ui, large, selected, today, available) { day ->
            dialog.dismiss(); select(day)
        })
        dialog.setOnDismissListener { if (calendarDialog === dialog) calendarDialog = null; updateAssistantContext() }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.BOTTOM); setLayout(-1, -2); setDimAmount(.25f)
        }
        updateAssistantContext()
    }

    /** Spoken digest: names in plain words, since the TTS model skips the bracketed "[관계 - 이름]" tag. */
    private fun digestSpeech(digest: JSONObject): String =
        digest.optString("speech_text").ifBlank { digest.optString("text") }

    /** Post comments in the post detail screen and the feed's comment sheet. */
    private fun commentBubbles(parent: LinearLayout, comments: List<JSONObject>) {
        if (comments.isEmpty()) {
            ui.label(parent, "첫 댓글을 남겨 주세요.", 17f, color = ui.muted)
            ui.gap(parent, 16)
        }
        comments.forEach { c ->
            ui.commentBubble(parent, c.optString("author_name") + " · " + c.optString("relationship"),
                c.optString("text"), if (large) 23f else 18f, if (large) 20f else 16f)
        }
    }

    /**
     * The server separates each author's paragraph with a blank line; show them one line apart instead and
     * bold the leading "[관계 - 이름]" tag. Speech still reads the server text unchanged.
     */
    private fun digestParagraphs(text: String): CharSequence {
        val out = android.text.SpannableStringBuilder()
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { paragraph ->
            if (out.isNotEmpty()) out.append('\n')
            val start = out.length
            out.append(paragraph)
            val tagEnd = if (paragraph.startsWith("[")) paragraph.indexOf(']') else -1
            if (tagEnd > 0) out.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                start, start + tagEnd + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    private fun digestStory(date: String = digestDate, retry: Boolean = false) {
        digestDate = date
        navigation("오늘의 이야기", { digest(date) }, name = "story")
        val client = api
        val chosen = LocalDate.parse(date)
        if (large) {
            elderDaySteps(content, chosen) { digestStory(it.toString()) }
            ui.gap(content, 12)
        }
        val letter = ui.card(content, ui.paper, padding = if (large) 20 else 22, stroke = false)
        val formattedDate = runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("M월 d일 EEEE", java.util.Locale.KOREAN)) }.getOrDefault(date)
        val datePicker = ui.row().apply {
            gravity = Gravity.CENTER; minimumHeight = ui.dp(48); isClickable = true; isFocusable = true
            tag = "digest-story-date"
            contentDescription = "하루 요약 날짜 선택, $formattedDate"
            // Keep day stepping and a direct calendar jump in both screen modes.
            setOnClickListener { if (!busy) pickFeedDate { digestStory(it.toString()) } }
        }
        datePicker.addView(ui.text(formattedDate, if (large) 20f else 16f, color = ui.muted).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val arrowSize = ui.dp(if (large) 20 else 16)
        datePicker.addView(IconView(this, "next", ui.muted).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(arrowSize, arrowSize).apply { marginStart = ui.dp(6) })
        letter.addView(datePicker, LinearLayout.LayoutParams(-1, -2)); ui.gap(letter, 12)
        ui.label(letter, "오늘도, 함께", if (large) 36f else 32f, true).gravity = Gravity.CENTER
        val postCount = ui.label(letter, "", if (large) 18f else 14f, color = ui.muted).apply {
            gravity = Gravity.CENTER; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) }
        }
        ui.gap(letter, 24)
        async({ if (retry) client.request("digests/", "POST", json("date" to date)) else client.request("digests/?date=" + date) }, "가족의 하루 이야기를 정리하고 있어요.",
            waitHint = TodakWaitingView.SLOW_HINT) { data ->
            when (data.getString("status")) {
                "ready" -> {
                    val posts = objects(data.getJSONArray("posts"))
                    postCount.text = "이날의 소식 ${posts.size}개"
                    postCount.visibility = View.VISIBLE
                    if (posts.isNotEmpty()) {
                        val strip = ui.row()
                        val slider = object : HorizontalScrollView(this) {
                            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                                // Keep the existing three portrait covers visible, with all other
                                // digest posts continuing in the same horizontally scrollable row.
                                val slots = minOf(3, posts.size)
                                val coverWidth = ((View.MeasureSpec.getSize(widthMeasureSpec) -
                                    ui.dp(6) * (slots - 1)) / slots).coerceAtLeast(1)
                                for (index in 0 until strip.childCount) {
                                    val cover = strip.getChildAt(index)
                                    if (cover.layoutParams.width != coverWidth) {
                                        cover.layoutParams = cover.layoutParams.apply { width = coverWidth }
                                    }
                                }
                                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                            }
                        }.apply {
                            tag = "digest-post-strip"
                            isHorizontalScrollBarEnabled = false
                        }
                        slider.addView(strip)
                        letter.addView(slider, LinearLayout.LayoutParams(-1, ui.dp(if (large) 190 else 170)))
                        posts.forEachIndexed { index, post ->
                            val tile = FrameLayout(this).apply {
                                background = ui.shape(ui.blush, 22); clipToOutline = true
                                isClickable = true; isFocusable = true
                                contentDescription = post.optString("author_name") + "의 소식 보기"
                                setOnClickListener { digestReturn = "story"; detail(post) }
                            }
                            val image = photoItems(post).firstOrNull()
                            if (image != null) {
                                val preview = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                                tile.addView(preview, FrameLayout.LayoutParams(-1, -1)); remotePhoto(preview, post, image.getString("url"), thumbnail = true)
                            } else tile.addView(ui.text(post.optString("author_name").takeLast(2), if (large) 24f else 20f, true).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
                            strip.addView(tile, LinearLayout.LayoutParams(ui.dp(90), -1).apply { if (index > 0) marginStart = ui.dp(6) })
                        }
                        if (posts.size > 3) {
                            ui.gap(letter, 8)
                            ui.label(letter, "좌우로 넘겨 보세요", if (large) 16f else 13f, color = ui.muted).gravity = Gravity.CENTER
                        }
                        ui.gap(letter, 24)
                    }
                    ui.label(letter, "", if (large) 25f else 21f).apply {
                        setLineSpacing(ui.dp(5).toFloat(), 1.25f); text = digestParagraphs(data.getString("text"))
                    }
                    ui.gap(letter, 26)
                    val playback = ReplyAudioButton(this, ui, digestSpeech(data), client, speaker, summaries, large,
                        playLabel = "오늘 이야기 듣기", stopLabel = "하루 요약 듣기 중지", primary = true).also { replyPreview = it }
                    letter.addView(playback)
                }
                "pending" -> ui.note(letter, "오늘 " + data.optString("digest_time", room.optString("digest_time", "21:00")) + "에 하루 요약이 도착해요.", large)
                "processing" -> { ui.note(letter, "가족의 하루를 모으고 있어요.", large); ui.ghost(letter, "다시 확인하기") { digest(date) } }
                "empty" -> ui.note(letter, "이날은 아직 가족이 남긴 소식이 없어요.", large)
                else -> { ui.note(letter, "하루 요약을 준비하지 못했어요.", large); ui.ghost(letter, "요약 다시 준비하기") { digest(date, true) } }
            }
        }
    }

    private fun editAccount() {
        val account = session ?: return login()
        navigation("내 계정 수정", { if (room.has("id")) members() else roomChoice() }, name = "editAccount")
        heading("내 정보를 수정해요.")
        ui.label(content, "아이디: " + account.getString("username") + " · 변경할 수 없어요.", 16f, color = ui.muted)
        ui.gap(content)
        val name = ui.input(content, "이름", "가족에게 표시할 이름", initial = account.getString("name"))
        name.filters = arrayOf(android.text.InputFilter.LengthFilter(40))
        val voice = voicePicker(api, "소식을 읽어 줄 목소리", account.optString("tts_voice"))
        ui.label(content, "비밀번호를 바꿀 때만 아래 두 칸을 입력해 주세요. 변경하면 다른 기기에서는 다시 로그인해야 해요.", 17f, color = ui.muted)
        ui.gap(content, 12)  // the hint and the next field title would otherwise touch
        val current = ui.input(content, "현재 비밀번호", "변경할 때만 입력", password = true)
        val replacement = ui.input(content, "새 비밀번호", "숫자를 포함한 10자 이상", password = true).apply { typeface = ui.font; setHintTextColor(ui.hintGray) }
        ui.button(content, "수정 내용 저장하기") {
            if (name.text.isBlank()) { name.error = "이름을 입력해 주세요."; return@button }
            val changingPassword = current.text.isNotEmpty() || replacement.text.isNotEmpty()
            if (changingPassword && (current.text.isEmpty() || replacement.text.length !in 10..128 || replacement.text.none { it in '0'..'9' })) {
                replacement.error = "현재 비밀번호를 입력하고, 새 비밀번호는 10자 이상·숫자 포함으로 만들어 주세요."; return@button
            }
            val data = json("name" to name.text.toString().trim())
            voice()?.let { data.put("tts_voice", it) }
            if (changingPassword) data.put("current_password", current.text.toString()).put("new_password", replacement.text.toString())
            val client = api; val saved = JSONObject(account.toString()); val big = large
            async({ client.request("accounts/me/", "PATCH", data) }) { updated ->
                // Persist a rotated token before a separate room request can fail.
                updated.keys().forEach { key -> saved.put(key, updated.get(key)) }
                saveSession(saved, big); toast("계정 정보를 수정했어요.")
                if (room.has("id")) members() else roomChoice()
            }
        }
    }

    /**
     * Adds a voice picker filled from the server's voice list, so new voices need no app update.
     * It stays hidden unless there is a real choice; the returned getter then gives null and the
     * server keeps the account's current or default voice.
     */
    private fun voicePicker(client: ApiClient, title: String, selected: String?, registering: Boolean = false): () -> String? {
        val box = ui.column().apply { visibility = View.GONE }
        ui.label(box, title, if (registering) 16f else 18f, true)
        val note = if (registering) ui.label(box, "", 15f, color = ui.muted) else null
        ui.gap(box, 8)  // same title gap as ui.input
        val spinner = Spinner(this).apply { contentDescription = title }
        addBoxedSpinner(box, spinner)
        var keys = emptyList<String>()
        val status = ui.label(box, "", 17f, color = ui.muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        lateinit var preview: Button
        fun reset() { preview.isEnabled = true; preview.text = "선택한 목소리 미리 듣기"; status.text = "" }
        preview = ui.button(box, "선택한 목소리 미리 듣기", false) {
            val key = keys.getOrNull(spinner.selectedItemPosition) ?: return@button
            stopVoicePreview()
            resetVoicePreview = ::reset
            val generation = sampleGeneration
            val number = pageNumber
            preview.isEnabled = false; status.text = "목소리 예시를 준비하고 있어요."
            val future = cachedVoiceSample(client, key)
            // The cache future is already queued before this waiter.
            voiceSamples.execute {
                val result = runCatching { future.get() }
                if (result.isFailure) sampleCache.remove(client.baseUrl + key, future)
                runOnUiThread {
                    if (isDestroyed || number != pageNumber || generation != sampleGeneration || !foreground) return@runOnUiThread
                    reset()
                    result.fold({ bytes ->
                        val file = File.createTempFile("voice-sample-", ".mp3", cacheDir)
                        runCatching {
                            file.writeBytes(bytes)
                            status.text = "목소리 예시를 듣고 있어요."
                            speaker.play(file, completed = { if (generation == sampleGeneration) reset() }, failed = {
                                if (generation == sampleGeneration) status.text = "재생하지 못했어요. 미리 듣기를 다시 눌러 주세요."
                            })
                        }.onFailure { file.delete(); status.text = "재생하지 못했어요. 미리 듣기를 다시 눌러 주세요." }
                    }, { status.text = "목소리 예시를 불러오지 못했어요. 미리 듣기를 다시 눌러 주세요." })
                }
            }
        }.apply { visibility = View.GONE }
        ui.gap(box)
        content.addView(box, LinearLayout.LayoutParams(-1, -2))
        val number = pageNumber
        network.execute {
            val loaded = runCatching {
                val data = client.request("speech/voices/")
                objects(data.getJSONArray("voices")) to data.getString("default")
            }.getOrNull()
            runOnUiThread {
                if (loaded == null || isDestroyed || number != pageNumber) return@runOnUiThread
                val (voices, fallback) = loaded
                if (voices.size < 2) return@runOnUiThread
                keys = voices.map { it.getString("key") }
                // Options show what each voice sounds like; a voice without a description shows its name.
                val titles = voices.map { it.optString("description").ifBlank { it.getString("name") } }
                val samples = voices.map { it.optBoolean("sample") }
                spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, titles)
                spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        stopVoicePreview(); reset()
                        resetVoicePreview = ::reset
                        preview.visibility = if (samples[position]) View.VISIBLE else View.GONE
                        if (samples[position]) cachedVoiceSample(client, keys[position])
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
                spinner.setSelection(keys.indexOf(selected?.takeIf { it in keys } ?: fallback).coerceAtLeast(0))
                note?.text = "기본값: " + (titles.getOrNull(keys.indexOf(fallback)) ?: titles.first()) + " · 내 계정 수정에서 언제든 바꿀 수 있어요."
                box.visibility = View.VISIBLE
            }
        }
        return { keys.getOrNull(spinner.selectedItemPosition) }
    }

    private fun cachedVoiceSample(client: ApiClient, key: String): java.util.concurrent.Future<ByteArray> {
        val cacheKey = client.baseUrl + key
        // Failed downloads are evicted so the next click can retry.
        return sampleCache.computeIfAbsent(cacheKey) {
            voiceSamples.submit<ByteArray> { client.voiceSample(key) }
        }
    }

    private fun familyTree() {
        navigation("우리 가족 가계도", { members() }, name = "familyTree")
        heading("우리 가족의 연결을\n한눈에 살펴보세요.", "한 손가락으로 이동하고, 두 손가락으로 확대·축소하세요.")
        val draft = FamilyTreeDraft(room.getJSONObject("tree"))
        draft.selectedId = objects(room.getJSONArray("members"))
            .firstOrNull { it.getInt("id") == session?.optInt("user_id") }?.optString("person_id")
        val board = FamilyTreeView(this, ui, draft, session!!.getString("name"),
            onAdd = {}, onPerson = {}, editable = false)
        content.addView(board, LinearLayout.LayoutParams(-1, ui.dp(440)))
        ui.gap(content, 12)
        ui.button(content, "내 자리로", false) { board.centerOn(draft.selectedId ?: draft.ownerId) }
        ui.label(content, "진한 살구색: 나 · 살구색: 가입한 가족 · 흰색: 빈 가족", 14f, color = ui.muted)
        board.post { board.centerOn(draft.selectedId ?: draft.ownerId) }
    }

    private fun returnToMainTab() {
        if (session == null) { welcome(); return }
        if (!room.has("id")) { roomChoice(); return }
        when (mainTab.takeIf { mainTabScope == mainTabOwner() }) {
            "digest" -> digest(digestDate)
            "memories" -> familyMemories()
            else -> home()
        }
    }

    private fun members() {
        navigation("설정", { returnToMainTab() }, name = "members")
        val client = api
        async({ client.request("families/current/") }) { data ->
            room = data
            session?.put("room", data)?.let { sessions.save(it, large) }
            val profile = ui.card(content, stroke = false)
            val intro = ui.row()
            intro.addView(TodakArtView(this, if (large) "grandmother" else "grandchild", 68), LinearLayout.LayoutParams(ui.dp(68), ui.dp(82)))
            val labels = ui.column().apply { setPadding(ui.dp(16), 0, 0, 0) }
            ui.label(labels, session?.optString("name").orEmpty() + "님", if (large) 30f else 26f, true)
            ui.label(labels, room.getString("name"), 16f, color = ui.muted)
            intro.addView(labels, LinearLayout.LayoutParams(0, -2, 1f)); profile.addView(intro)
            ui.gap(content, 20)
            val preferences = ui.card(content)
            val fontChoice = ui.row().apply {
                minimumHeight = ui.dp(if (large) 76 else 56)
                isClickable = true; isFocusable = true
                contentDescription = if (large) "기본 화면으로 보기" else "어르신 화면으로 보기"
                setOnClickListener { saveSession(session!!, !large); members() }
            }
            fontChoice.addView(ui.text(if (large) "기본 화면으로 보기" else "어르신 화면으로 보기", if (large) 23f else 18f), LinearLayout.LayoutParams(0, -2, 1f))
            fontChoice.addView(IconView(this, "next", ui.ink), LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
            preferences.addView(fontChoice)
            ui.label(preferences, "어르신 화면은 글씨와 버튼을 크게 보여주고, 소식마다 듣기와 댓글 버튼을 바로 보여줘요.", 14f, color = ui.muted)
            ui.button(preferences, "가족방 전환", false) { roomChoice() }
            ui.button(preferences, "계정 전환", false) { accounts() }
            ui.gap(content, 20)
            val invitationCard = ui.card(content, ui.blush, padding = 20, stroke = false)
            ui.label(invitationCard, "가족을 초대해 보세요", 20f, true, ui.coralDeep)
            ui.gap(invitationCard, 8)
            ui.label(invitationCard, "초대 코드  " + room.optString("invite_code"), 18f, color = ui.coralDeep)
            ui.button(invitationCard, "초대 코드 확인") { invite() }
            ui.gap(content, 20)
            ui.label(content, "우리 가족", 20f, true)
            ui.button(content, "가계도 보기", false) { familyTree() }
            ui.gap(content, 12)
            objects(room.getJSONArray("members")).forEach { m ->
                val row = ui.column(16).apply { background = ui.shape(ui.paper, 20, stroke = true) }
                ui.label(row, m.getString("name"), 22f, true)
                ui.label(row, m.getString("relationship"), 17f, color = ui.muted)
                content.addView(row); ui.gap(content, 12)
            }
            ui.gap(content)
            ui.button(content, "내 계정 수정", false) { editAccount() }
            ui.button(content, "알림 설정", false) {
                startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
            }
            val owner = objects(room.getJSONArray("members")).firstOrNull { it.getBoolean("is_owner") }
            if (owner?.getInt("id") == session?.getInt("user_id")) {
                ui.button(content, "하루 요약 시간  ·  " + room.getString("digest_time"), false) {
                    val parts = room.getString("digest_time").split(":")
                    TimePickerDialog(this, { _, h, m ->
                        val time = "%02d:%02d".format(h, m)
                        async({ client.request("families/current/", "PATCH", json("digest_time" to time)) }, task = ApiFailureMessages.Task.DIGEST_TIME) { room = it; members() }
                    }, parts[0].toInt(), parts[1].toInt(), true).show()
                }
            }
            ui.button(content, "문제 신고하기", false) { openBugReport("settings") }
            ui.button(content, "로그아웃", false) {
                val client = api
                async({ client.request("accounts/logout/", "POST", JSONObject()) }, task = ApiFailureMessages.Task.LOGOUT) {
                    session?.optInt("user_id")?.let { user -> drafts.clearAccount(sessions.serverUrl(), user).forEach { it.delete() } }
                    resetPhotoDraft(); postDraftScope = null
                    sessions.removeCurrent(); session = null; room = JSONObject(); imageLoader.clear(); welcome()
                }
            }
        }
    }
    private fun accounts() {
        navigation("이 휴대폰의 계정", { returnToMainTab() }, name = "accounts")
        heading("누구의 화면을 볼까요?", "이 휴대폰에서 로그인한 계정만 보여요.")
        sessions.all().forEach { account ->
            val name = account.getString("name") + " (" + account.getString("username") + ")" +
                (account.optJSONObject("room")?.let { " · " + it.optString("name") } ?: "")
            ui.button(content, name, false) {
                saveSession(account, account.optBoolean("large"))
                async({ loadRoom(account) }) { updated ->
                    saveSession(updated, updated.optBoolean("large"))
                    if (room.has("id")) home() else roomChoice()
                }
            }
        }
        ui.gap(content, 24)
        ui.button(content, "다른 계정으로 로그인", false) { login() }
        ui.button(content, "새 계정 만들기", false) { register() }
    }
}
