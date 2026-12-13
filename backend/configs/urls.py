from django.http import JsonResponse
from django.urls import path

from apps.accounts import views as accounts
from apps.families import views as families
from apps.posts import views as posts
from apps.posts import daily_questions
from apps.replies import views as replies
from apps.digests import views as digests
from apps.searching import views as searching
from apps.notifications import views as notifications
from apps.reports import views as reports
from integrations.speech import views as speech
from configs import web

def test_reply(request):
    return JsonResponse({"status": "ok"})


urlpatterns = [
    path("", web.index, name="web-index"),
    path("web/assets/<str:name>", web.asset, name="web-asset"),
    path("api/test_reply/", test_reply, name="test_reply"),
    path("api/accounts/register/", accounts.register, name="account-register"),
    path("api/accounts/login/", accounts.login, name="account-login"),
    path("api/accounts/logout/", accounts.logout, name="account-logout"),
    path("api/accounts/me/", accounts.me, name="account-me"),
    path("api/notifications/device/", notifications.device, name="push-device"),
    path("api/reports/", reports.create, name="bug-report"),
    path("api/families/", families.rooms, name="family-rooms"),
    path("api/families/create/", families.create, name="family-create"),
    path("api/families/lookup/", families.lookup, name="family-lookup"),
    path("api/families/join/", families.join, name="family-join"),
    path("api/families/current/", families.current, name="family-current"),
    path("api/posts/", posts.feed, name="post-feed"),
    path("api/daily-questions/today/", daily_questions.today, name="daily-question-today"),
    path("api/daily-questions/history/", daily_questions.history, name="daily-question-history"),
    path("api/daily-questions/<int:pk>/", daily_questions.detail, name="daily-question-detail"),
    path("api/daily-questions/<int:pk>/answer/", daily_questions.answer, name="daily-question-answer"),
    path("api/posts/<int:pk>/", posts.detail, name="post-detail"),
    path("api/posts/<int:pk>/image/", posts.photo, name="post-image"),
    path("api/posts/<int:pk>/images/<int:image_index>/", posts.photo, name="post-indexed-image"),
    path("api/posts/<int:pk>/message/", posts.message, name="post-message"),
    path("api/posts/<int:pk>/questions/", posts.question, name="post-question"),
    path("api/posts/<int:pk>/comments/", replies.text_comment, name="post-comment"),
    path("api/posts/<int:pk>/replies/prepare/", replies.prepare, name="reply-prepare"),
    path("api/posts/<int:pk>/replies/transcribe/", speech.transcribe, name="reply-transcribe"),
    path("api/speech/", speech.speak, name="speech"),
    path("api/speech/transcribe/", speech.transcribe_post, name="post-transcribe"),
    path("api/speech/voices/", speech.voice_options, name="speech-voices"),
    path("api/speech/voices/<str:key>/sample/", speech.voice_sample, name="speech-voice-sample"),
    path("api/replies/<int:pk>/send/", replies.send, name="reply-send"),
    path("api/digests/", digests.daily, name="digest-daily"),
    path("api/digests/history/", digests.history, name="digest-history"),
    path("api/searching/history/", searching.history, name="search-family-history"),
    path("api/searching/memories/", searching.memories, name="search-family-memories"),
]
