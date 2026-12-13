"""Blind human review of LLM judge verdicts: sample, export reviewer sheets, then score agreement.

    python -m testbed.feature_eval.review export --dataset <name> --reviewers 리뷰어A 리뷰어B
    python -m testbed.feature_eval.review import --dataset <name> review-리뷰어A-*.json ...
    python -m testbed.feature_eval.review score --dataset <name>

`export` samples each feature's judged cases (every digest, 50 summaries, 20% of the rest; stratified
by the judge's overall verdict), writes one CSV per reviewer and feature, and builds a static review
site for Vercel. Sheets and site hold the same material the judge read, but no judge verdict or
reason, and `sample.json` holds only case IDs, so nothing in the review folder reveals the judge.
`import` writes answers downloaded from the site into the sheets. `score` reads the filled sheets,
takes the judge verdicts from the feature reports at that time, and reports reviewer-reviewer and
reviewer-judge agreement.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import os
import random
import shutil
from datetime import datetime, timezone
from pathlib import Path

from ..common.paths import BACKEND_ROOT, read_json, write_json
from ..common.run_context import PipelineContext
from .cases import FEATURES
from .judge import INSTRUCTIONS, Judge, criteria_for, judge_images, judge_material

DEFAULT_RATE = 0.2
DEFAULT_SEED = 20261127
# Team decision: digest has only one case per day, so every case is reviewed; summary has one case per
# post and reader, so a fixed 50 keeps the load reasonable. Other features use DEFAULT_RATE.
DEFAULT_SIZES = {"digest": "all", "summary": 50}
# Four reviewer slots; slots without answers are skipped at scoring, which needs at least two.
DEFAULT_REVIEWERS = ["reviewer_1", "reviewer_2", "reviewer_3", "reviewer_4"]
NOT_APPLICABLE = "-"
PASS_WORDS = {"pass", "p", "o", "통과", "true", "1"}
FAIL_WORDS = {"fail", "f", "x", "실패", "false", "0"}
# "판정 기준" is the exact criteria dict the judge received for that case (some cases get variant wording).
FIXED_COLUMNS = ("case_id", "판정 기준", "입력과 출력", "사진")
NOTE_COLUMN = "메모"


def report_digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def judged_rows(report):
    return [row for row in report["cases"] if row.get("judge") and "error" not in row]


def sample_size(total, rate, fixed=None):
    """`fixed` is a case count or "all"; otherwise `rate` of the cases, rounded up."""
    if not total:
        return 0
    if fixed == "all":
        return total
    if fixed is not None:
        return min(total, int(fixed))
    return min(total, max(1, math.ceil(total * rate)))


def stratified_sample(rows, size, seed):
    """`size` rows, split proportionally between judge all-pass and any-fail cases.

    Each non-empty group keeps at least one case when the sample has room, so the review always
    sees both kinds of verdict; the result is in a seeded random order.
    """
    rng = random.Random(seed)
    groups = {True: [], False: []}
    for row in rows:
        groups[all(v["pass"] for v in row["judge"]["verdicts"].values())].append(row)
    size = min(size, len(rows))
    failed = round(size * len(groups[False]) / len(rows)) if rows else 0
    if groups[False] and size > 1:
        failed = max(1, failed)
    if groups[True] and size > 1:
        failed = min(failed, size - 1)
    failed = min(failed, len(groups[False]))
    chosen = rng.sample(groups[False], failed) + rng.sample(groups[True], min(size - failed, len(groups[True])))
    rng.shuffle(chosen)
    return chosen


def feature_criteria(feature, rows):
    """Every wording of every criterion over the sampled cases, in first-seen order.

    One criterion name can have case-specific wording (stt `meaning_kept` for injection cases),
    so each name maps to its distinct texts; reviewers always read the per-case text.
    """
    criteria = {}
    for row in rows:
        for name, text in criteria_for(feature, row["case"], row["output"]).items():
            texts = criteria.setdefault(name, [])
            if text not in texts:
                texts.append(text)
    return criteria


def sheet_rows(feature, rows, criteria, output_root):
    for row in rows:
        applies = criteria_for(feature, row["case"], row["output"])
        material = judge_material(feature, row["case"], row["output"])
        images = [str(Path(path).resolve()) for path in judge_images(feature, row["case"], output_root)]
        values = {"case_id": row["case"]["id"],
                  "판정 기준": json.dumps(applies, ensure_ascii=False, indent=1),
                  "입력과 출력": json.dumps(material, ensure_ascii=False, indent=1),
                  "사진": "\n".join(images)}
        values.update({name: "" if name in applies else NOT_APPLICABLE for name in criteria})
        values[NOTE_COLUMN] = ""
        yield values


def unmatched_judge_inputs(feature, rows, report, output_root):
    """Case IDs whose judge verdict did not come from the input reviewers will see.

    The judge cache key hashes the instructions, criteria, material and photos, so a cached verdict
    under the key recomputed from today's code proves the judge read exactly that input. A report
    judged before a rubric or material change has no such entry and must be re-judged first.
    """
    cache_dir = output_root / "feature_eval" / "judge_cache"
    efforts = list(dict.fromkeys([None, os.getenv("JUDGE_AI_REASONING_EFFORT") or None]))
    judges = [Judge(cache_dir, model=report.get("judge_model"), reasoning_effort=effort) for effort in efforts]
    unmatched = []
    for row in rows:
        criteria = criteria_for(feature, row["case"], row["output"])
        material = judge_material(feature, row["case"], row["output"])
        images = judge_images(feature, row["case"], output_root)
        votes = row["judge"].get("votes", 1)
        expected = row["judge"]["verdicts"]

        def matches(judge):
            runs = []
            for vote in range(votes):
                path = cache_dir / f"{judge.cache_key(feature, criteria, material, images, vote)}.json"
                if not path.is_file():
                    return False
                runs.append(read_json(path)["verdicts"])
            if votes == 1:
                return runs[0] == expected
            return all([run[name]["pass"] for run in runs] == expected[name].get("votes") for name in criteria)

        if not any(matches(judge) for judge in judges):
            unmatched.append(row["case"]["id"])
    return unmatched


def write_sheet(path, columns, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8-sig", newline="") as handle:  # BOM so Excel opens Korean correctly
        writer = csv.DictWriter(handle, fieldnames=columns)
        writer.writeheader()
        writer.writerows(rows)


def read_sheet(path):
    with path.open(encoding="utf-8-sig", newline="") as handle:
        return list(csv.DictReader(handle))


def guide_text(dataset, reviewers, criteria_by_feature, counts):
    lines = [f"# Judge 검수 안내 ({dataset})", "",
             "- 각자 자기 폴더의 CSV만 엽니다. 다른 검수자의 답, judge 보고서(`<feature>.json`), "
             "judge_cache는 검수를 마칠 때까지 보지 않습니다.",
             "- 기준마다 칸에 `pass` 또는 `fail`을 적습니다. `-`는 그 case에 해당하지 않는 기준이니 그대로 둡니다.",
             "- 판정은 아래 '판정 규칙'과 case마다 `판정 기준` 칸의 문구만 따릅니다. judge가 받은 글과 같습니다.",
             "- 판단 근거가 애매하거나 fail이면 `메모`에 짧게 적어 주세요.",
             "- `사진` 칸의 경로로 사진을 열어 확인합니다.", "",
             f"검수자: {', '.join(reviewers)}", "",
             "## 판정 규칙 (judge 지시문 원문)", "", INSTRUCTIONS.strip(), ""]
    for feature, criteria in criteria_by_feature.items():
        lines += [f"## {feature} ({counts[feature]}건)", ""]
        for name, texts in criteria.items():
            lines += [f"- `{name}`: {text}" + (" (일부 case 전용 문구)" if index else "")
                      for index, text in enumerate(texts)]
        lines.append("")
    return "\n".join(lines)


def export(output_root, dataset, reviewers, *, rate=DEFAULT_RATE, sizes=None, seed=DEFAULT_SEED,
           features=FEATURES, force=False, check_judge_inputs=True):
    if len(set(reviewers)) < 2:
        raise ValueError("서로 다른 검수자가 2명 이상 필요합니다.")
    sizes = DEFAULT_SIZES if sizes is None else sizes
    review_dir = output_root / "feature_eval" / "review"
    if (review_dir / "sample.json").exists() and not force:
        raise RuntimeError(f"이미 검수 샘플이 있습니다: {review_dir}. 새로 만들려면 --force를 쓰세요.")
    sample = {"schema_version": 1, "dataset": dataset, "created_at": datetime.now(timezone.utc).isoformat(),
              "rate": rate, "sizes": dict(sizes), "seed": seed, "reviewers": list(reviewers), "features": {}}
    criteria_by_feature, counts, site_cases = {}, {}, {}
    for feature in features:
        report_path = output_root / "feature_eval" / f"{feature}.json"
        if not report_path.is_file():
            continue
        report = read_json(report_path)
        rows = judged_rows(report)
        chosen = stratified_sample(rows, sample_size(len(rows), rate, sizes.get(feature)), f"{seed}:{feature}")
        if not chosen:
            continue
        if check_judge_inputs:
            unmatched = unmatched_judge_inputs(feature, chosen, report, output_root)
            if unmatched:
                raise ValueError(f"{feature}: judge가 지금 검수자에게 보여 줄 입력과 다른 입력으로 판정한 case가 있습니다 "
                                 f"({len(unmatched)}건, 예: {', '.join(unmatched[:3])}). 기준이나 입력 구성이 바뀐 뒤라면 "
                                 "feature_eval을 --reuse-outputs로 다시 채점한 뒤 export하세요.")
        criteria = feature_criteria(feature, chosen)
        columns = [*FIXED_COLUMNS, *criteria, NOTE_COLUMN]
        sheet = list(sheet_rows(feature, chosen, criteria, output_root))
        for reviewer in reviewers:
            write_sheet(review_dir / reviewer / f"{feature}.csv", columns, sheet)
        sample["features"][feature] = {"report_sha256": report_digest(report_path), "judged_cases": len(rows),
                                       "judge_input_verified": check_judge_inputs,
                                       "case_ids": [row["case"]["id"] for row in chosen]}
        criteria_by_feature[feature], counts[feature] = criteria, len(chosen)
        site_cases[feature] = [{
            "id": row["case"]["id"],
            "material": judge_material(feature, row["case"], row["output"]),
            "criteria": criteria_for(feature, row["case"], row["output"]),
            "images": [Path(path) for path in judge_images(feature, row["case"], output_root)],
        } for row in chosen]
    if not sample["features"]:
        raise FileNotFoundError("judge 판정이 있는 feature 보고서가 없습니다. 먼저 feature_eval을 judge와 함께 실행하세요.")
    sample["sample_id"] = sample_id(sample)
    write_json(review_dir / "sample.json", sample)
    (review_dir / "GUIDE.md").write_text(guide_text(dataset, reviewers, criteria_by_feature, counts), encoding="utf-8")
    build_site(review_dir / "site", sample, criteria_by_feature, site_cases)
    return review_dir, counts


def sample_id(sample):
    """Short ID tying downloaded answers to this exact sample."""
    key = {feature: meta["case_ids"] for feature, meta in sample["features"].items()}
    return hashlib.sha256(json.dumps([sample["created_at"], sample["seed"], key], sort_keys=True).encode()).hexdigest()[:12]


def build_site(site_dir, sample, criteria_by_feature, site_cases):
    """A static, judge-free review page for Vercel; answers stay in the reviewer's browser until downloaded."""
    # Rebuild everything except `.vercel/`, which links the folder to its Vercel project for redeploys.
    if site_dir.exists():
        for child in site_dir.iterdir():
            if child.name != ".vercel":
                shutil.rmtree(child) if child.is_dir() else child.unlink()
    (site_dir / "images").mkdir(parents=True)
    copied = {}

    def publish(path):
        if path not in copied:
            name = hashlib.sha256(path.read_bytes()).hexdigest()[:16] + path.suffix.lower()
            shutil.copyfile(path, site_dir / "images" / name)
            copied[path] = f"images/{name}"
        return copied[path]

    data = {
        "sample_id": sample["sample_id"], "dataset": sample["dataset"], "reviewers": sample["reviewers"],
        "not_applicable": NOT_APPLICABLE, "note_column": NOTE_COLUMN, "instructions": INSTRUCTIONS.strip(),
        "features": [{"name": feature,
                      "cases": [{**case, "images": [publish(path) for path in case["images"] if path.is_file()]}
                                for case in site_cases[feature]]}
                     for feature in sample["features"]],
    }
    payload = json.dumps(data, ensure_ascii=False).replace("</", "<\\/")
    template = (Path(__file__).with_name("review_site.html")).read_text(encoding="utf-8")
    (site_dir / "index.html").write_text(template.replace("__REVIEW_DATA__", payload), encoding="utf-8")
    # The page holds family test data: keep it out of search engines and other sites' frames.
    write_json(site_dir / "vercel.json", {"headers": [{"source": "/(.*)", "headers": [
        {"key": "X-Robots-Tag", "value": "noindex, nofollow"},
        {"key": "X-Frame-Options", "value": "DENY"},
        {"key": "Cache-Control", "value": "no-store"}]}]})


def import_answers(output_root, answer_file):
    """Writes a reviewer's downloaded answers into their CSV sheets, which `score` reads."""
    review_dir = output_root / "feature_eval" / "review"
    sample = read_json(review_dir / "sample.json")
    answers = read_json(answer_file)
    if answers.get("sample_id") != sample["sample_id"]:
        raise ValueError("다른 검수 샘플의 답안입니다. 지금 배포된 사이트에서 받은 파일인지 확인하세요.")
    reviewer = answers.get("reviewer")
    if reviewer not in sample["reviewers"]:
        raise ValueError(f"샘플에 없는 검수자입니다: {reviewer}")
    filled = 0
    for feature, meta in sample["features"].items():
        path = review_dir / reviewer / f"{feature}.csv"
        rows = read_sheet(path)
        given = answers.get("answers", {}).get(feature, {})
        for row in rows:
            for column, value in (given.get(row["case_id"]) or {}).items():
                if column == NOTE_COLUMN:
                    row[column] = str(value)
                elif column in row and row[column] != NOT_APPLICABLE and parse_verdict(str(value)) in (True, False):
                    row[column] = "pass" if parse_verdict(str(value)) else "fail"
                    filled += 1
        write_sheet(path, list(rows[0]), rows)
    return reviewer, filled


def parse_verdict(value):
    text = (value or "").strip().lower()
    if text in PASS_WORDS:
        return True
    if text in FAIL_WORDS:
        return False
    if text == NOT_APPLICABLE:
        return NOT_APPLICABLE
    return None


def kappa(first, second):
    """Cohen's kappa for two lists of booleans; None when chance agreement is already total."""
    n = len(first)
    if not n:
        return None
    observed = sum(a == b for a, b in zip(first, second)) / n
    p1, p2 = sum(first) / n, sum(second) / n
    expected = p1 * p2 + (1 - p1) * (1 - p2)
    return None if expected == 1 else (observed - expected) / (1 - expected)


def agreement(first, second):
    n = len(first)
    return {"n": n, "agreement": (sum(a == b for a, b in zip(first, second)) / n) if n else None,
            "kappa": kappa(first, second)}


def fleiss_kappa(items, reviewers):
    """Fleiss' kappa over pass/fail labels from every reviewer; None when it is undefined."""
    n, count = len(reviewers), len(items)
    if n < 2 or not count:
        return None
    passes = [sum(item["human"][name] for name in reviewers) for item in items]
    observed = sum((k * k + (n - k) * (n - k) - n) / (n * (n - 1)) for k in passes) / count
    p_pass = sum(passes) / (count * n)
    expected = p_pass ** 2 + (1 - p_pass) ** 2
    return None if expected == 1 else (observed - expected) / (1 - expected)


def versus_judge(pairs):
    """Agreement of (human label, judge label) pairs and which way the judge leans when they differ."""
    human, judge = [h for h, _ in pairs], [j for _, j in pairs]
    return {**agreement(human, judge),
            "judge_too_lenient": sum(h is False and j is True for h, j in pairs),  # people fail, judge passes
            "judge_too_strict": sum(h is True and j is False for h, j in pairs)}


def summarize(items, reviewers):
    """Agreement figures for one group of reviewed items (a criterion, a feature, or everything)."""
    pairs = {f"{a}|{b}": agreement([i["human"][a] for i in items], [i["human"][b] for i in items])
             for index, a in enumerate(reviewers) for b in reviewers[index + 1:]}
    rates = [pair["agreement"] for pair in pairs.values() if pair["agreement"] is not None]
    result = {"items": len(items), "reviewers": {
        "count": len(reviewers), "fleiss_kappa": fleiss_kappa(items, reviewers),
        "mean_pairwise_agreement": sum(rates) / len(rates) if rates else None, "pairs": pairs}}
    for name in reviewers:
        result[f"{name}_vs_judge"] = agreement([i["human"][name] for i in items], [i["judge"] for i in items])
    majority, ties = [], 0
    for item in items:
        passes = sum(item["human"].values())
        if passes * 2 == len(reviewers):
            ties += 1  # 2 vs 2 has no majority, so it is not compared with the judge
        else:
            majority.append((passes * 2 > len(reviewers), item["judge"]))
    result["majority_vs_judge"] = {**versus_judge(majority), "ties": ties}
    result["unanimous_vs_judge"] = versus_judge([(next(iter(i["human"].values())), i["judge"])
                                                 for i in items if len(set(i["human"].values())) == 1])
    return result


def active_reviewers(review_dir, sample):
    """Reviewers who filled at least one verdict; empty slots are left out of scoring."""
    active = []
    for name in sample["reviewers"]:
        for feature in sample["features"]:
            path = review_dir / name / f"{feature}.csv"
            if path.is_file() and any(parse_verdict(value) in (True, False)
                                      for row in read_sheet(path) for column, value in row.items()
                                      if column not in (*FIXED_COLUMNS, NOTE_COLUMN)):
                active.append(name)
                break
    return active


def collect(output_root, sample, *, allow_incomplete=False):
    review_dir = output_root / "feature_eval" / "review"
    reviewers = active_reviewers(review_dir, sample)
    if len(reviewers) < 2:
        raise ValueError(f"답안을 낸 검수자가 2명 이상이어야 합니다 (지금 {len(reviewers)}명: {', '.join(reviewers) or '없음'}).")
    items, problems, stale = [], [], []
    for feature, meta in sample["features"].items():
        report_path = output_root / "feature_eval" / f"{feature}.json"
        if report_digest(report_path) != meta["report_sha256"]:
            stale.append(feature)
        judged = {row["case"]["id"]: row for row in judged_rows(read_json(report_path))}
        sheets = {name: {row["case_id"]: row for row in read_sheet(review_dir / name / f"{feature}.csv")}
                  for name in reviewers}
        for case_id in meta["case_ids"]:
            row = judged.get(case_id)
            if row is None:
                problems.append(f"{feature}/{case_id}: 보고서에 judge 판정이 없습니다.")
                continue
            verdicts = row["judge"]["verdicts"]
            for criterion, verdict in verdicts.items():
                human, notes, missing = {}, {}, False
                for name in reviewers:
                    filled = sheets[name].get(case_id, {})
                    value = parse_verdict(filled.get(criterion))
                    if value is None or value == NOT_APPLICABLE:
                        problems.append(f"{name}: {feature}/{case_id}/{criterion} 칸이 비었거나 pass/fail이 아닙니다.")
                        missing = True
                    human[name] = value
                    notes[name] = (filled.get(NOTE_COLUMN) or "").strip()
                if missing:
                    continue
                items.append({"feature": feature, "case_id": case_id, "criterion": criterion,
                              "human": human, "notes": notes, "judge": verdict["pass"],
                              "judge_reason": verdict.get("reason", "")})
    if problems and not allow_incomplete:
        shown = "\n".join(problems[:20]) + (f"\n… 외 {len(problems) - 20}건" if len(problems) > 20 else "")
        raise ValueError(f"검수가 끝나지 않았습니다 ({len(problems)}칸).\n{shown}")
    return reviewers, items, problems, stale


def score(output_root, *, allow_incomplete=False):
    review_dir = output_root / "feature_eval" / "review"
    sample = read_json(review_dir / "sample.json")
    reviewers, items, problems, stale = collect(output_root, sample, allow_incomplete=allow_incomplete)
    by_feature = {}
    for feature in sample["features"]:
        rows = [i for i in items if i["feature"] == feature]
        criteria = dict.fromkeys(i["criterion"] for i in rows)
        by_feature[feature] = {**summarize(rows, reviewers),
                               "criteria": {c: summarize([i for i in rows if i["criterion"] == c], reviewers)
                                            for c in criteria}}
    disagreements = [{key: item[key] for key in ("feature", "case_id", "criterion", "human", "notes", "judge", "judge_reason")}
                     for item in items if len(set(item["human"].values()) | {item["judge"]}) > 1]
    result = {"schema_version": 2, "scored_at": datetime.now(timezone.utc).isoformat(),
              "dataset": sample["dataset"], "reviewers": reviewers,
              "empty_slots": [name for name in sample["reviewers"] if name not in reviewers],
              # Reports re-run after export no longer match what the reviewers saw.
              "stale_reports": stale, "incomplete_cells": len(problems),
              "overall": summarize(items, reviewers), "features": by_feature, "disagreements": disagreements}
    write_json(review_dir / "agreement.json", result)
    return review_dir / "agreement.json", result


def percent(value):
    return "-" if value is None else f"{value:.0%}"


def number(value):
    return "-" if value is None else f"{value:.2f}"


def format_summary(result):
    lines = [f"검수자 {len(result['reviewers'])}명: {', '.join(result['reviewers'])}",
             "feature | 항목 | 검수자 간 Fleiss κ (평균 쌍 일치) | 다수결 vs judge 일치(κ) | 만장일치 vs judge 일치 | judge 관대/엄격"]
    rows = [("전체", result["overall"]), *result["features"].items()]
    for name, data in rows:
        r, m, u = data["reviewers"], data["majority_vs_judge"], data["unanimous_vs_judge"]
        lines.append(f"{name} | {data['items']} | {number(r['fleiss_kappa'])} ({percent(r['mean_pairwise_agreement'])}) | "
                     f"{percent(m['agreement'])} ({number(m['kappa'])}) | {percent(u['agreement'])} ({u['n']}건) | "
                     f"{m['judge_too_lenient']}/{m['judge_too_strict']}")
    if result["empty_slots"]:
        lines.append("답안이 없어 뺀 검수자: " + ", ".join(result["empty_slots"]))
    if result["stale_reports"]:
        lines.append("주의: 샘플을 만든 뒤 다시 실행된 보고서가 있습니다: " + ", ".join(result["stale_reports"]))
    lines.append(f"판정이 어긋난 항목 {len(result['disagreements'])}건은 agreement.json의 disagreements에 있습니다.")
    return lines


def parse_sizes(values):
    sizes = {}
    for value in values:
        feature, _, size = value.partition("=")
        if feature not in FEATURES or not (size == "all" or size.isdigit() and int(size) > 0):
            raise SystemExit(f"--size는 FEATURE=N 또는 FEATURE=all 형식입니다: {value}")
        sizes[feature] = size if size == "all" else int(size)
    return sizes


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("export", "import", "score"):
        command = sub.add_parser(name)
        command.add_argument("--dataset", required=True, help="datasets/ 아래 폴더 이름 또는 config 경로")
        command.add_argument("--output", help="pipeline output 폴더. 기본값: testbed/output/<dataset_name>")
    sub.choices["export"].add_argument("--reviewers", nargs="+", default=DEFAULT_REVIEWERS,
                                       help="검수자 이름(폴더 이름으로 씀). 기본 4칸, 채점에는 답안을 낸 2명 이상이 필요")
    sub.choices["export"].add_argument("--rate", type=float, default=DEFAULT_RATE,
                                       help="--size로 정하지 않은 feature에서 검수할 비율")
    sub.choices["export"].add_argument("--size", action="append", default=[], metavar="FEATURE=N|all",
                                       help=f"feature별 검수 건수. 기본값: {DEFAULT_SIZES}")
    sub.choices["export"].add_argument("--seed", type=int, default=DEFAULT_SEED)
    sub.choices["export"].add_argument("--force", action="store_true", help="기존 검수 샘플을 덮어씀")
    sub.choices["import"].add_argument("files", nargs="+", type=Path, help="검수 사이트에서 받은 답안 JSON")
    sub.choices["score"].add_argument("--allow-incomplete", action="store_true", help="빈 칸을 빼고 채점")
    args = parser.parse_args()
    context = PipelineContext.create(args.dataset, output=args.output, backend=BACKEND_ROOT)
    try:
        if args.command == "export":
            review_dir, counts = export(context.output, context.dataset_name, args.reviewers, rate=args.rate,
                                        sizes={**DEFAULT_SIZES, **parse_sizes(args.size)},
                                        seed=args.seed, force=args.force)
            for feature, count in counts.items():
                print(f"{feature}: {count}건")
            print(f"검수 시트: {review_dir} (안내: GUIDE.md)")
            print(f"배포용 사이트: {review_dir / 'site'}")
        elif args.command == "import":
            for path in args.files:
                reviewer, filled = import_answers(context.output, path)
                print(f"{reviewer}: {filled}칸을 시트에 반영했어요.")
        else:
            path, result = score(context.output, allow_incomplete=args.allow_incomplete)
            print("\n".join(format_summary(result)))
            print(f"저장: {path}")
    except (FileNotFoundError, RuntimeError, ValueError) as error:
        raise SystemExit(str(error)) from error


if __name__ == "__main__":
    main()
