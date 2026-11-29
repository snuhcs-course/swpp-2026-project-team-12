import json
import tempfile
import unittest
from pathlib import Path

from testbed.feature_eval import review


def stt_row(index, passed):
    case = {"id": f"stt-{index}", "post_author_name": "미영", "recognized": f"말 {index}", "expected": f"말 {index}",
            "note": "", "type": "direct"}
    verdicts = {name: {"pass": passed, "reason": "판정 이유"} for name in ("meaning_kept", "no_additions", "direct_speech")}
    return {"case": case, "output": {"text": f"말 {index}"}, "checks": {}, "judge": {"model": "m", "verdicts": verdicts}}


class FeatureReviewTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        rows = [stt_row(i, passed=i % 4 != 0) for i in range(20)] + [{"case": {"id": "broken"}, "error": "Boom"}]
        self.report = self.root / "feature_eval" / "stt.json"
        self.report.parent.mkdir(parents=True)
        self.report.write_text(json.dumps({"cases": rows}, ensure_ascii=False), encoding="utf-8")

    def tearDown(self):
        self.temp.cleanup()

    def fill(self, name, verdict):
        path = self.root / "feature_eval" / "review" / name / "stt.csv"
        rows = review.read_sheet(path)
        for row in rows:
            for criterion in ("meaning_kept", "no_additions", "direct_speech"):
                row[criterion] = verdict(row["case_id"], criterion)
        review.write_sheet(path, list(rows[0]), rows)

    def test_sample_is_a_fifth_of_judged_cases_with_both_verdicts(self):
        rows = [stt_row(i, passed=i % 4 != 0) for i in range(20)]
        chosen = review.stratified_sample(rows, review.sample_size(len(rows), 0.2), "seed")
        self.assertEqual(4, len(chosen))
        self.assertEqual(1, sum(not row["judge"]["verdicts"]["meaning_kept"]["pass"] for row in chosen))
        self.assertEqual(chosen, review.stratified_sample(rows, 4, "seed"))
        self.assertEqual(1, review.sample_size(3, 0.2))
        self.assertEqual(0, review.sample_size(0, 0.2))
        self.assertEqual(7, review.sample_size(7, 0.2, "all"))
        self.assertEqual(50, review.sample_size(400, 0.2, 50))
        self.assertEqual(3, review.sample_size(3, 0.2, 50))

    def test_export_is_blind_and_identical_for_both_reviewers(self):
        review_dir, counts = review.export(self.root, "test", ["A", "B"], features=("stt",), check_judge_inputs=False)
        self.assertEqual({"stt": 4}, counts)
        sheet_a = (review_dir / "A" / "stt.csv").read_text(encoding="utf-8-sig")
        self.assertEqual(sheet_a, (review_dir / "B" / "stt.csv").read_text(encoding="utf-8-sig"))
        for text in (sheet_a, (review_dir / "sample.json").read_text(encoding="utf-8"),
                     (review_dir / "GUIDE.md").read_text(encoding="utf-8")):
            self.assertNotIn("판정 이유", text)
            self.assertNotIn('"pass"', text)
        self.assertNotIn("broken", sheet_a)
        with self.assertRaises(RuntimeError):
            review.export(self.root, "test", ["A", "B"], features=("stt",), check_judge_inputs=False)
        with self.assertRaises(ValueError):
            review.export(self.root, "test", ["A", "A"], features=("stt",), check_judge_inputs=False, force=True)

    def test_score_measures_reviewer_and_judge_agreement(self):
        review.export(self.root, "test", ["A", "B"], features=("stt",), check_judge_inputs=False)
        judged = {row["case"]["id"]: row for row in json.loads(self.report.read_text(encoding="utf-8"))["cases"]}
        truth = lambda case_id, criterion: "pass" if judged[case_id]["judge"]["verdicts"][criterion]["pass"] else "fail"
        self.fill("A", truth)
        with self.assertRaises(ValueError):  # only one reviewer has answered
            review.score(self.root)
        self.fill("B", lambda case_id, criterion: "fail" if criterion == "direct_speech" else truth(case_id, criterion))
        path, result = review.score(self.root)
        self.assertTrue(path.is_file())
        overall = result["overall"]
        self.assertEqual(12, overall["items"])
        self.assertEqual(1.0, overall["A_vs_judge"]["agreement"])
        unanimous = result["features"]["stt"]["criteria"]["direct_speech"]["unanimous_vs_judge"]
        self.assertEqual(1, unanimous["n"])  # only the case the judge failed has both reviewers agreeing
        self.assertEqual(3, result["features"]["stt"]["criteria"]["direct_speech"]["majority_vs_judge"]["ties"])
        self.assertEqual(3, len([d for d in result["disagreements"] if d["criterion"] == "direct_speech"]))
        self.assertEqual([], result["stale_reports"])

    def test_four_reviewer_slots_score_with_majority_and_skip_empty_slots(self):
        review_dir, _ = review.export(self.root, "test", review.DEFAULT_REVIEWERS, features=("stt",), check_judge_inputs=False)
        self.assertEqual(4, len([path for path in review_dir.iterdir() if path.is_dir() and path.name != "site"]))
        page = (review_dir / "site" / "index.html").read_text(encoding="utf-8")
        self.assertTrue(all(name in page for name in review.DEFAULT_REVIEWERS))
        first, second, third, _ = review.DEFAULT_REVIEWERS
        self.fill(first, lambda *_: "pass"); self.fill(second, lambda *_: "pass")
        self.fill(third, lambda _case, criterion: "fail" if criterion == "no_additions" else "pass")
        _, result = review.score(self.root)
        self.assertEqual([first, second, third], result["reviewers"])
        self.assertEqual(["reviewer_4"], result["empty_slots"])
        criteria = result["features"]["stt"]["criteria"]
        majority = criteria["no_additions"]["majority_vs_judge"]
        self.assertEqual((4, 0), (majority["n"], majority["ties"]))  # 2 pass vs 1 fail is a majority
        self.assertEqual(0, criteria["no_additions"]["unanimous_vs_judge"]["n"])
        self.assertEqual(3, len(result["overall"]["reviewers"]["pairs"]))

    def test_fleiss_kappa_matches_known_values(self):
        items = [{"human": {"a": x, "b": y, "c": z}} for x, y, z in
                 [(True, True, True), (False, False, False), (True, True, False), (True, False, False)]]
        # Per item agreement 1, 1, 1/3, 1/3 → P̄ = 2/3; p(pass) = 1/2 → Pe = 1/2; κ = 1/3.
        self.assertAlmostEqual(1 / 3, review.fleiss_kappa(items, ["a", "b", "c"]))
        self.assertIsNone(review.fleiss_kappa(items[:1], ["a", "b", "c"]))
        self.assertIsNone(review.fleiss_kappa(items, ["a"]))

    def test_site_is_judge_free_and_downloaded_answers_import_into_sheets(self):
        review_dir, _ = review.export(self.root, "test", ["A", "B"], features=("stt",), check_judge_inputs=False)
        site = review_dir / "site"
        page = (site / "index.html").read_text(encoding="utf-8")
        self.assertNotIn("판정 이유", page)
        self.assertNotIn("__REVIEW_DATA__", page)
        self.assertIn("noindex", (site / "vercel.json").read_text(encoding="utf-8"))
        sample = json.loads((review_dir / "sample.json").read_text(encoding="utf-8"))
        self.assertIn(sample["sample_id"], page)
        case_ids = sample["features"]["stt"]["case_ids"]
        answers = {"sample_id": sample["sample_id"], "reviewer": "A", "answers": {"stt": {
            case_id: {"meaning_kept": "pass", "no_additions": "fail", "direct_speech": "pass", "메모": "덧붙임"}
            for case_id in case_ids}}}
        answer_file = self.root / "a.json"
        answer_file.write_text(json.dumps(answers, ensure_ascii=False), encoding="utf-8")
        self.assertEqual(("A", 12), review.import_answers(self.root, answer_file))
        sheet = review.read_sheet(review_dir / "A" / "stt.csv")
        self.assertEqual({"fail"}, {row["no_additions"] for row in sheet})
        self.assertEqual({"덧붙임"}, {row["메모"] for row in sheet})
        answer_file.write_text(json.dumps({**answers, "sample_id": "other"}), encoding="utf-8")
        with self.assertRaises(ValueError):
            review.import_answers(self.root, answer_file)

    def test_export_requires_the_judge_to_have_read_the_shown_input(self):
        from testbed.feature_eval.judge import Judge, criteria_for, judge_material
        rows = json.loads(self.report.read_text(encoding="utf-8"))["cases"][:20]
        cache = self.root / "feature_eval" / "judge_cache"
        cache.mkdir()
        judge = Judge(cache, model=None)
        for row in rows[1:]:  # the judge cache has the exact input for every case but the first
            key = judge.cache_key("stt", criteria_for("stt", row["case"], row["output"]),
                                  judge_material("stt", row["case"], row["output"]), [])
            (cache / f"{key}.json").write_text(json.dumps({"verdicts": row["judge"]["verdicts"]}), encoding="utf-8")
        report = {"judge_model": judge.model}
        self.assertEqual(["stt-0"], review.unmatched_judge_inputs("stt", rows, report, self.root))
        changed = json.loads(json.dumps(rows[1])); changed["output"]["text"] = "다른 출력"
        self.assertEqual(["stt-1"], review.unmatched_judge_inputs("stt", [changed], report, self.root))

    def test_reviewers_get_the_judge_instructions_and_per_case_criteria(self):
        from testbed.feature_eval.judge import INSTRUCTIONS
        review_dir, _ = review.export(self.root, "test", ["A", "B"], features=("stt",), check_judge_inputs=False)
        page = (review_dir / "site" / "index.html").read_text(encoding="utf-8")
        guide = (review_dir / "GUIDE.md").read_text(encoding="utf-8")
        first_rule = INSTRUCTIONS.strip().splitlines()[0]
        self.assertIn(first_rule, page)
        self.assertIn(first_rule, guide)
        sheet = review.read_sheet(review_dir / "A" / "stt.csv")
        self.assertEqual({"meaning_kept", "no_additions", "direct_speech"}, set(json.loads(sheet[0]["판정 기준"])))

    def test_rerun_report_is_flagged_as_stale(self):
        review.export(self.root, "test", ["A", "B"], features=("stt",), check_judge_inputs=False)
        self.fill("A", lambda *_: "pass"); self.fill("B", lambda *_: "통과")
        self.report.write_text(self.report.read_text(encoding="utf-8") + "\n", encoding="utf-8")
        _, result = review.score(self.root)
        self.assertEqual(["stt"], result["stale_reports"])

    def test_kappa_handles_chance_and_perfect_agreement(self):
        self.assertEqual(1.0, review.kappa([True, False], [True, False]))
        self.assertIsNone(review.kappa([True, True], [True, True]))
        self.assertAlmostEqual(0.0, review.kappa([True, False, True, False], [True, True, False, False]))


if __name__ == "__main__":
    unittest.main()
