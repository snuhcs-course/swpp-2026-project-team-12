"""Bug reports sent from the app's 문제 신고 screen.

Reports work without a valid login too (a tester may be stuck on the login screen), so the
endpoint is anonymous and attaches the account only when the bearer token is valid.
"""
import json
import logging
from datetime import timedelta

from django.core.files.storage import default_storage
from django.http import JsonResponse
from django.utils import timezone

from apps.accounts.models import AccessToken
from apps.api import APIError, api, body
from apps.families.models import Membership
from apps.posts.services import prepare_image
from integrations.telemetry import context as telemetry_context

from .models import BugReport

MAX_DESCRIPTION = 2000
# Spam guard: per account, and one shared budget for reports sent without a login.
USER_LIMIT, ANONYMOUS_LIMIT, WINDOW = 10, 30, timedelta(minutes=10)
TEXT_FIELDS = {"screen": 40, "app_version": 40, "device": 120, "os_version": 40,
               "source": 40, "failed_task": 40, "failure_cause": 20}
# Same controlled metadata the app's telemetry may send; never free text from the user or exceptions.
EVENT_FIELDS = {"name", "feature", "operation_id", "stage", "result", "attempt", "duration_ms", "route",
                "method", "http_status", "request_id", "error_code", "reason", "at"}
MAX_EVENTS = 40


def reporter(request):
    header = request.headers.get("Authorization", "")
    token = AccessToken.from_raw(header[7:]) if header.startswith("Bearer ") else None
    return token.user if token else None


def reported_room(request, user):
    raw = request.headers.get("X-Family-Room", "")
    if user is None or not (raw.isascii() and raw.isdigit() and len(raw) <= 18):
        return None
    membership = Membership.objects.select_related("room").filter(user=user, room_id=int(raw)).first()
    return membership.room if membership else None


def clean_text(value, limit):
    return value.strip()[:limit] if isinstance(value, str) else ""


def clean_event(event):
    if not isinstance(event, dict):
        return None
    cleaned = {}
    for key in EVENT_FIELDS & event.keys():
        value = event[key]
        if isinstance(value, bool) or isinstance(value, int):
            cleaned[key] = value
        elif isinstance(value, str):
            cleaned[key] = value[:80]
    return cleaned or None


def read_payload(request):
    if request.content_type == "multipart/form-data":
        try:
            meta = json.loads(request.POST.get("context") or "{}")
        except ValueError as error:
            raise APIError("신고 내용을 다시 보내 주세요.") from error
        return request.POST.get("description", ""), meta, request.FILES.get("screenshot")
    data = body(request)
    return data.get("description", ""), data.get("context") or {}, None


@api("POST", anonymous=True)
def create(request):
    description, meta, screenshot = read_payload(request)
    description = description.strip() if isinstance(description, str) else ""
    if not description:
        raise APIError("어떤 문제가 있었는지 적어 주세요.", field="description")
    if len(description) > MAX_DESCRIPTION:
        raise APIError("신고 내용은 2,000자까지 적을 수 있어요.", field="description")
    if not isinstance(meta, dict):
        raise APIError("신고 내용을 다시 보내 주세요.")

    user = reporter(request)
    recent = BugReport.objects.filter(created_at__gte=timezone.now() - WINDOW)
    if user is not None and recent.filter(user=user).count() >= USER_LIMIT \
            or user is None and recent.filter(user__isnull=True).count() >= ANONYMOUS_LIMIT:
        raise APIError("신고가 너무 많이 들어왔어요. 잠시 후 다시 보내 주세요.", 429)

    fields = {name: clean_text(meta.get(name), limit) for name, limit in TEXT_FIELDS.items()}
    elder_mode = meta.get("elder_mode") if isinstance(meta.get("elder_mode"), bool) else None
    events = meta.get("recent_events") if isinstance(meta.get("recent_events"), list) else []
    context = {"recent_events": [e for e in map(clean_event, events[-MAX_EVENTS:]) if e]}

    saved = ""
    if screenshot is not None:
        image = prepare_image(screenshot)  # re-encodes, so only a real image is stored
        saved = default_storage.save(timezone.localtime().strftime("reports/%Y/%m/") + image.name, image)
    try:
        report = BugReport.objects.create(
            user=user, room=reported_room(request, user), description=description, elder_mode=elder_mode,
            context=context, screenshot=saved, request_id=telemetry_context.get().get("request_id", "")[:36], **fields)
    except Exception:
        if saved:
            try:
                default_storage.delete(saved)
            except Exception:
                logging.getLogger(__name__).exception("Could not clean up a failed report screenshot")
        raise
    return JsonResponse({"id": report.pk}, status=201)
