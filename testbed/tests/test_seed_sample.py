from datetime import datetime, timedelta, timezone

from testbed.builder.seed_sample import sample_manifest

KST = timezone(timedelta(hours=9))


def manifest():
    members = [{"username": "week_jimin", "name": "지민", "generation": 0},
               {"username": "week_sunhee", "name": "선희", "generation": 2}]
    return {"family": {"name": "원래 방", "invite_code": "TST1005", "members": members,
                       "tree": {"owner_id": "week_jimin",
                                "parents": [{"parent_id": "week_sunhee", "child_id": "week_jimin"}],
                                "partnerships": []}},
            "events": [{"feed_key": "a", "author_username": "week_jimin", "created_at": "2026-10-12T09:00:00+09:00"},
                       {"feed_key": "b", "author_username": "week_sunhee", "created_at": "2026-10-14T13:00:00+09:00"},
                       {"feed_key": "c", "author_username": "week_jimin", "created_at": "2026-10-20T09:00:00+09:00"}]}


def test_sample_keeps_the_family_renames_accounts_and_picks_posts_in_order():
    original = manifest()
    sample, rename = sample_manifest(original, ["b", "a"], "ALPHA12", "알파 가족", "alpha_", newest_days_ago=None)
    family = sample["family"]
    assert [m["username"] for m in family["members"]] == ["alpha_week_jimin", "alpha_week_sunhee"]
    assert family["tree"]["owner_id"] == "alpha_week_jimin"
    assert family["tree"]["parents"] == [{"parent_id": "alpha_week_sunhee", "child_id": "alpha_week_jimin"}]
    assert (family["invite_code"], family["name"]) == ("ALPHA12", "알파 가족")
    assert [e["feed_key"] for e in sample["events"]] == ["b", "a"]
    assert [e["author_username"] for e in sample["events"]] == ["alpha_week_sunhee", "alpha_week_jimin"]
    assert sample["events"][0]["created_at"] == "2026-10-14T13:00:00+09:00"  # dates kept when not shifting
    assert original["family"]["invite_code"] == "TST1005"  # the source manifest is untouched
    assert rename["week_jimin"] == "alpha_week_jimin"


def test_newest_post_moves_to_the_requested_day_and_spacing_is_kept():
    now = datetime(2026, 11, 30, 12, 0, tzinfo=KST)
    sample, _ = sample_manifest(manifest(), ["a", "b"], "ALPHA12", "알파 가족", "alpha_", newest_days_ago=1, now=now)
    first, second = (datetime.fromisoformat(e["created_at"]) for e in sample["events"])
    assert second == now - timedelta(days=1)
    assert second - first == timedelta(days=2, hours=4)


def test_unknown_post_is_rejected():
    try:
        sample_manifest(manifest(), ["missing"], "ALPHA12", "알파 가족", "alpha_")
    except ValueError as error:
        assert "missing" in str(error)
    else:
        raise AssertionError("an unknown feed_key must be rejected")
