"""Browser check of the review page: the case's input materials must render as readable text.

Runs the generated page in headless Chromium (Playwright when installed, otherwise a local
Chrome or Edge with --dump-dom) and skips when no browser is available.
"""
import json
import locale
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from testbed.feature_eval import review

EDGE_OR_CHROME = [
    os.environ.get("CHROME_PATH", ""),
    shutil.which("google-chrome") or "", shutil.which("chromium") or "", shutil.which("chromium-browser") or "",
    shutil.which("msedge") or "",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
]


def rendered_dom(page: Path) -> str:
    """The page's DOM after its scripts ran."""
    try:
        from playwright.sync_api import sync_playwright
    except ImportError:
        sync_playwright = None
    if sync_playwright is not None:
        with sync_playwright() as p:
            browser = p.chromium.launch()
            try:
                tab = browser.new_page()
                tab.goto(page.as_uri())
                return tab.content()
            finally:
                browser.close()
    binary = next((path for path in EDGE_OR_CHROME if path and Path(path).is_file()), None)
    if binary is None:
        raise unittest.SkipTest("no headless Chromium, Chrome or Edge available")
    with tempfile.TemporaryDirectory() as profile:
        result = subprocess.run([binary, "--headless", "--disable-gpu", "--no-first-run", f"--user-data-dir={profile}",
                                 "--dump-dom", page.as_uri()], capture_output=True, timeout=60)
    # Chrome prints UTF-8; Edge on Windows may print the console code page (e.g. cp949).
    try:
        return result.stdout.decode("utf-8")
    except UnicodeDecodeError:
        return result.stdout.decode(locale.getpreferredencoding(False), errors="replace")


class ReviewSiteBrowserTest(unittest.TestCase):
    def test_case_materials_render_as_readable_text(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            case = {"id": "stt-1", "post_author_name": "미영", "recognized": "내일 병원 같이 가자",
                    "expected": "내일 병원 같이 가자", "note": "", "type": "direct"}
            verdicts = {name: {"pass": True, "reason": "r"} for name in ("meaning_kept", "no_additions", "direct_speech")}
            row = {"case": case, "output": {"text": "내일 병원 같이 가자"}, "checks": {},
                   "judge": {"model": "m", "verdicts": verdicts}}
            report = root / "feature_eval" / "stt.json"
            report.parent.mkdir(parents=True)
            report.write_text(json.dumps({"cases": [row]}, ensure_ascii=False), encoding="utf-8")
            review_dir, _ = review.export(root, "test", ["A", "B"], features=("stt",), sizes={"stt": "all"},
                                          check_judge_inputs=False)
            site = review_dir / "site" / "index.html"
            sample_id = json.loads((review_dir / "sample.json").read_text(encoding="utf-8"))["sample_id"]
            # Skip the reviewer picker: open the page as reviewer A.
            page = site.with_name("as-reviewer.html")
            pick = f"<script>localStorage.setItem('review:{sample_id}:who', 'A');</script>"
            page.write_text(site.read_text(encoding="utf-8").replace("<head>", "<head>" + pick, 1), encoding="utf-8")

            dom = rendered_dom(page)

        self.assertIn("stt · 1/1", dom, "the case card did not render")
        self.assertNotIn("[object HTML", dom)
        # The input materials (the recognized speech) are visible before the output section.
        before_output = dom.split('class="output"', 1)[0]
        self.assertIn("내일 병원 같이 가자", re.sub(r"<script.*?</script>", "", before_output, flags=re.S))


if __name__ == "__main__":
    unittest.main()
