from django.conf import settings
from django.db import models


class BugReport(models.Model):
    """A tester's problem report, with the app's own context so it can be matched to server logs.

    `context` holds only controlled metadata (app/device versions, screen, recent telemetry IDs);
    the user's words are in `description`, and a screenshot only when they chose to send one.
    """

    STATUSES = [("new", "new"), ("triaged", "triaged"), ("resolved", "resolved")]

    user = models.ForeignKey(settings.AUTH_USER_MODEL, null=True, blank=True, on_delete=models.SET_NULL)
    room = models.ForeignKey("families.FamilyRoom", null=True, blank=True, on_delete=models.SET_NULL)
    description = models.TextField()
    screen = models.CharField(max_length=40, blank=True)
    app_version = models.CharField(max_length=40, blank=True)
    device = models.CharField(max_length=120, blank=True)
    os_version = models.CharField(max_length=40, blank=True)
    elder_mode = models.BooleanField(null=True)
    source = models.CharField(max_length=40, blank=True)
    failed_task = models.CharField(max_length=40, blank=True)
    failure_cause = models.CharField(max_length=20, blank=True)
    context = models.JSONField(default=dict, blank=True)
    screenshot = models.CharField(max_length=200, blank=True)
    request_id = models.CharField(max_length=36, blank=True)
    status = models.CharField(max_length=12, choices=STATUSES, default="new", db_index=True)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)

    class Meta:
        ordering = ["-created_at", "-pk"]
