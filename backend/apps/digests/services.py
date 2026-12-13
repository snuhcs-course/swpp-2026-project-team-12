from datetime import datetime, timedelta

from django.db.models import Q
from django.utils import timezone

from integrations.ai import provider

from .models import Digest


def cutoff(room, date):
    """Return the room's scheduled digest boundary in the configured time zone."""
    return timezone.make_aware(datetime.combine(date, room.digest_time))


def render_text(digest, posts):
    """Use the source posts' rule-based, viewer-specific names and relationships."""
    authors = {post["author_id"]: post for post in posts}
    return "\n\n".join(
        f'[{author["relationship"]} - {author["author_name"]}] {summary["text"]}'
        for summary in digest.summaries
        if (author := authors.get(summary["author_id"])) is not None
    )


def render_speech(digest, posts):
    """The digest as read aloud: each paragraph opens with whose news it is, in plain words.

    TTS models of the v3/v4 family treat bracketed text as a delivery direction and do not
    read it, so the "[관계 - 이름]" tag of render_text would be silently dropped.
    """
    authors = {post["author_id"]: post for post in posts}
    paragraphs = []
    for summary in digest.summaries:
        author = authors.get(summary["author_id"])
        if author is None:
            continue
        relationship, name = author["relationship"], author["author_name"]
        if relationship == "나":
            opener = "내 소식이에요."
        elif relationship in ("", "가족", name):
            opener = f"{name}의 소식이에요."
        else:
            opener = f"{relationship} {name}의 소식이에요."
        paragraphs.append(f"{opener} {summary['text']}")
    return "\n\n".join(paragraphs)


def generate_digest(room, date, retry=False):
    """Generate one cached digest for a room and day after its cutoff."""
    end = cutoff(room, date)
    now = timezone.now()
    if end > now:
        return None

    obj, _ = Digest.objects.get_or_create(room=room, date=date)
    reclaim_before = now - timedelta(minutes=2)
    # A later time can include posts that arrived after an earlier empty result.
    # Keep completed summaries and historical windows unchanged.
    extend_empty = (
        date == timezone.localtime(now).date()
        and obj.status == "empty"
        and obj.window_end is not None
        and obj.window_end < end
    )
    # Older caches have no author IDs; rebuild once in the original time window.
    upgrade = obj.status == "ready" and not obj.summaries
    if obj.status == "processing" and obj.updated_at >= reclaim_before:
        return obj
    if (
        obj.status not in {"pending", "processing"}
        and not extend_empty
        and not upgrade
        and not (retry and obj.status == "failed")
    ):
        return obj

    eligible = Q(status="pending") | Q(status="processing", updated_at__lt=reclaim_before)
    if extend_empty:
        eligible |= Q(status="empty", window_end__lt=end)
    if upgrade:
        eligible |= Q(status="ready", summaries=[])
    if retry:
        eligible |= Q(status="failed")
    claimed = Digest.objects.filter(pk=obj.pk).filter(eligible).update(status="processing", updated_at=now)
    if not claimed:
        obj.refresh_from_db()
        return obj

    previous = room.digests.filter(date=date - timedelta(days=1), window_end__isnull=False).first()
    start = obj.window_start or (previous.window_end if previous else cutoff(room, date - timedelta(days=1)))
    end = end if extend_empty else obj.window_end or end
    posts = list(
        room.posts.filter(kind="news", created_at__gte=start, created_at__lt=end)
        .select_related("author")
        .order_by("created_at")
    )
    obj.window_start, obj.window_end = start, end
    obj.posts.set(posts)
    if not posts:
        obj.status, obj.text, obj.summaries = "empty", "", []
    else:
        try:
            obj.summaries = provider.summarize(posts)
            obj.text, obj.status = "", "ready"
        except provider.AIUnavailable:
            obj.status = "failed"
    obj.save()
    return obj
