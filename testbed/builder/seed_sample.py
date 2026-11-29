"""Seed a small sample family room for alpha/beta testing.

Keeps the dataset's whole family (members, generations, family tree) but adds only the chosen
posts. Usernames, the invitation code and the room name are changed so the sample room never
reuses a room or accounts already seeded from the same dataset (for example the HE room).

Posts are saved through the app's own save path, so the construction worker generates their
descriptions and Graphiti memory as it does for real posts. No AI call is made here.
"""
from __future__ import annotations

import argparse
import copy
from datetime import datetime, timedelta, timezone
from pathlib import Path

from ..common.django_adapter import TalkDockDjangoAdapter
from ..common.paths import BACKEND_ROOT
from ..common.run_context import PipelineContext, ensure_seedable_manifest

KST = timezone(timedelta(hours=9))


def sample_manifest(manifest, feed_keys, invite_code, room_name, prefix, newest_days_ago=1, now=None):
    """A copy of manifest with renamed accounts and room, and only feed_keys as events (in that order).

    Dates keep their spacing; the newest chosen post is moved to newest_days_ago days before now,
    so the sample feed looks recent. newest_days_ago=None keeps the original dates.
    """
    sample = copy.deepcopy(manifest)
    family = sample["family"]
    rename = {member["username"]: f"{prefix}{member['username']}" for member in family["members"]}
    for member in family["members"]:
        member["username"] = rename[member["username"]]
    tree = family["tree"]
    tree["owner_id"] = rename[tree["owner_id"]]
    for link in tree.get("parents", []):
        link["parent_id"], link["child_id"] = rename[link["parent_id"]], rename[link["child_id"]]
    for link in tree.get("partnerships", []):
        link["first_id"], link["second_id"] = rename[link["first_id"]], rename[link["second_id"]]
    family["invite_code"], family["name"] = invite_code, room_name

    by_key = {event["feed_key"]: event for event in sample["events"]}
    missing = [key for key in feed_keys if key not in by_key]
    if missing:
        raise ValueError(f"데이터셋에 없는 게시물입니다: {', '.join(missing)}")
    events = [by_key[key] for key in feed_keys]
    for event in events:
        event["author_username"] = rename[event["author_username"]]
    if newest_days_ago is not None and events:
        times = [datetime.fromisoformat(event["created_at"]) for event in events]
        target = (now or datetime.now(KST)) - timedelta(days=newest_days_ago)
        shift = target - max(times)
        for event, original in zip(events, times):
            event["created_at"] = (original + shift).isoformat()
    sample["events"] = events
    return sample, rename


def seed_sample(dataset, feed_keys, invite_code, room_name, prefix="alpha_", newest_days_ago=1,
                database=None, media_root=None, backend=BACKEND_ROOT, output=None,
                adapter_class=TalkDockDjangoAdapter):
    context = PipelineContext.create(dataset, output=output, backend=backend)
    manifest = ensure_seedable_manifest(context)
    sample, rename = sample_manifest(manifest, feed_keys, invite_code, room_name, prefix, newest_days_ago)
    adapter = adapter_class(
        backend_path=context.backend,
        database=Path(database or context.backend / "db.sqlite3").resolve(),
        media_root=Path(media_root or context.backend / "media").resolve(),
        settings_module=context.settings_module,
    )
    try:
        adapter.setup()
        # Image paths stay relative to the original manifest's folder.
        result = adapter.seed(sample, context.manifest, sample["events"])
    finally:
        adapter.close()
    credentials = manifest.get("credentials", {})
    return {**result, "invite_code": invite_code, "room_name": room_name,
            "room_password": credentials.get("room_password", "Family-Test-2026!"),
            "member_password": credentials.get("default_password", "Member-Test-2026!"),
            "members": {rename[m["username"]]: m["name"] for m in manifest["family"]["members"]}}


def main():
    parser = argparse.ArgumentParser(description="데이터셋 가족 전체와 고른 게시물만 넣은 샘플 가족방을 만듭니다.")
    parser.add_argument("--dataset", required=True, help="datasets/ 아래 폴더 이름 또는 config 경로")
    parser.add_argument("--events", required=True, help="넣을 게시물 feed_key, 쉼표로 구분 (예: basil-core,tomato-core)")
    parser.add_argument("--invite-code", required=True, help="샘플 가족방 초대 코드 (기존 방과 겹치지 않게)")
    parser.add_argument("--room-name", required=True)
    parser.add_argument("--username-prefix", default="alpha_", help="계정 이름 앞에 붙일 문자열 (기존 계정과 구분)")
    parser.add_argument("--newest-days-ago", type=int, default=1,
                        help="가장 최근 게시물을 며칠 전으로 옮길지. -1이면 원래 날짜 유지")
    parser.add_argument("--database", help="기본값: backend/db.sqlite3")
    parser.add_argument("--media-root", help="기본값: backend/media")
    parser.add_argument("--backend", default=str(BACKEND_ROOT))
    parser.add_argument("--output", help="build 결과 폴더. 기본값: testbed/output/<dataset_name>")
    args = parser.parse_args()
    keys = [key.strip() for key in args.events.split(",") if key.strip()]
    result = seed_sample(args.dataset, keys, args.invite_code, args.room_name, args.username_prefix,
                         None if args.newest_days_ago < 0 else args.newest_days_ago,
                         args.database, args.media_root, args.backend, args.output)
    print(f"가족방 {result['family_id']} '{result['room_name']}': 게시물 {len(result['post_ids'])}개")
    print(f"초대 코드 {result['invite_code']} / 가족방 비밀번호 {result['room_password']}")
    print("구성원 계정 (비밀번호 동일): " + ", ".join(f"{name}={username}" for username, name in result["members"].items()))


if __name__ == "__main__":
    main()
