"""Bug reports from the app: stored with controlled context, with or without a valid login."""
import io
import json
import tempfile
from pathlib import Path

from django.contrib.auth import get_user_model
from django.contrib.auth.hashers import make_password
from django.core.files.storage import default_storage
from django.core.management import call_command
from django.test import TestCase, override_settings

from apps.accounts.models import AccessToken
from apps.families.models import FamilyRoom
from apps.reports.models import BugReport
from apps.reports.views import USER_LIMIT

from .family_fixtures import add_member, auth_headers
from .upload_fixtures import corrupt_upload, image_upload

User = get_user_model()
URL = "/api/reports/"


class BugReportTests(TestCase):
    def setUp(self):
        media = tempfile.TemporaryDirectory()
        self.addCleanup(media.cleanup)
        override = override_settings(MEDIA_ROOT=Path(media.name))
        override.enable()
        self.addCleanup(override.disable)
        self.user = User.objects.create_user("tester", password="Valid-passphrase1!", display_name="테스터")
        self.room = FamilyRoom.objects.create(name="신고 가족", invite_code="BUG001",
                                              password_hash=make_password("Room-passphrase1!"), owner=self.user)
        add_member(self.room, self.user)
        self.token = AccessToken.issue(self.user)

    def context(self, **extra):
        return {"screen": "home", "app_version": "1.4.0 (14)", "device": "Google Pixel 8", "os_version": "Android 15 (35)",
                "elder_mode": True, "source": "error_dialog", "failed_task": "POST", "failure_cause": "CONNECTION",
                "recent_events": [{"name": "api_result", "route": "/api/posts/", "http_status": 502,
                                   "request_id": "a" * 32, "message": "must be dropped"}], **extra}

    def test_logged_in_report_keeps_context_and_drops_free_text_fields(self):
        response = self.client.post(URL, data=json.dumps({"description": " 사진을 올리면 멈춰요 ", "context": self.context()}),
                                    content_type="application/json", **auth_headers(self.token, self.room))
        self.assertEqual(201, response.status_code)
        report = BugReport.objects.get(pk=response.json()["id"])
        self.assertEqual((self.user, self.room, "사진을 올리면 멈춰요"), (report.user, report.room, report.description))
        self.assertEqual(("home", "POST", "CONNECTION", True), (report.screen, report.failed_task, report.failure_cause, report.elder_mode))
        self.assertEqual([{"name": "api_result", "route": "/api/posts/", "http_status": 502, "request_id": "a" * 32}],
                         report.context["recent_events"])
        self.assertTrue(report.request_id)
        self.assertEqual("new", report.status)

    def test_report_without_login_is_accepted_without_an_account(self):
        response = self.client.post(URL, data=json.dumps({"description": "로그인이 안 돼요"}), content_type="application/json",
                                    HTTP_AUTHORIZATION="Bearer expired-token", HTTP_X_FAMILY_ROOM=str(self.room.pk))
        self.assertEqual(201, response.status_code)
        report = BugReport.objects.get()
        self.assertIsNone(report.user)
        self.assertIsNone(report.room)  # a room is only linked for its signed-in member

    def test_screenshot_is_reencoded_and_a_broken_one_is_rejected(self):
        response = self.client.post(URL, {"description": "화면이 깨져요", "context": json.dumps(self.context()),
                                          "screenshot": image_upload()}, **auth_headers(self.token, self.room))
        self.assertEqual(201, response.status_code)
        saved = BugReport.objects.get().screenshot
        self.assertTrue(saved.startswith("reports/") and saved.endswith(".jpg"))
        self.assertTrue(default_storage.exists(saved))
        broken = self.client.post(URL, {"description": "x", "screenshot": corrupt_upload()}, **auth_headers(self.token))
        self.assertEqual(400, broken.status_code)
        self.assertEqual(1, BugReport.objects.count())

    def test_description_is_required_and_bounded(self):
        for text, field in (("   ", "description"), ("가" * 2001, "description")):
            response = self.client.post(URL, data=json.dumps({"description": text}), content_type="application/json")
            self.assertEqual(400, response.status_code)
            self.assertEqual(field, response.json()["field"])
        self.assertEqual(0, BugReport.objects.count())

    def test_reports_are_rate_limited_per_account(self):
        for _ in range(USER_LIMIT):
            self.client.post(URL, data=json.dumps({"description": "반복"}), content_type="application/json",
                             **auth_headers(self.token))
        response = self.client.post(URL, data=json.dumps({"description": "반복"}), content_type="application/json",
                                    **auth_headers(self.token))
        self.assertEqual(429, response.status_code)

    def test_management_command_lists_shows_exports_and_triages(self):
        self.client.post(URL, {"description": "첫 줄\n둘째 줄", "context": json.dumps(self.context()),
                               "screenshot": image_upload()}, **auth_headers(self.token, self.room))
        report = BugReport.objects.get()
        output = io.StringIO()
        call_command("bug_reports", stdout=output)
        self.assertIn(f"#{report.pk}", output.getvalue())
        self.assertIn("첫 줄", output.getvalue())
        shown = io.StringIO()
        call_command("bug_reports", show=report.pk, stdout=shown)
        self.assertEqual("첫 줄\n둘째 줄", json.loads(shown.getvalue())["description"])
        with tempfile.TemporaryDirectory() as folder:
            call_command("bug_reports", export=folder, stdout=io.StringIO())
            rows = json.loads((Path(folder) / "reports.json").read_text(encoding="utf-8"))
            self.assertEqual(f"report-{report.pk}.jpg", rows[0]["screenshot"])
            self.assertTrue((Path(folder) / rows[0]["screenshot"]).is_file())
        call_command("bug_reports", set_status=[str(report.pk), "resolved"], stdout=io.StringIO())
        listed = io.StringIO()
        call_command("bug_reports", stdout=listed)
        self.assertIn("신고가 없습니다", listed.getvalue())
