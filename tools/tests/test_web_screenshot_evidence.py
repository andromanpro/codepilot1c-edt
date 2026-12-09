# SPDX-License-Identifier: AGPL-3.0-only
import hashlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest

from PIL import Image


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "web_scenario", ROOT / "bundles/com.codepilot1c.core/resources/test-client/web_scenario.py"
)
web = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(web)


class Page:
    def __init__(self, before, after=None):
        self.layouts = iter([before, after or before])
        capture = io.BytesIO()
        Image.new("RGB", (80, 60), "white").save(capture, "PNG")
        self.png = capture.getvalue()

    def evaluate(self, script, names):
        return next(self.layouts)

    def screenshot(self, *, scale, timeout):
        assert scale == "css"
        return self.png


class WebScreenshotEvidenceTest(unittest.TestCase):
    def test_exact_rectangles_are_drawn_only_on_a_copy(self):
        located = {"name": "Path", "state": "located", "id": "form1_Path", "rect": [10, 10, 30, 30]}
        missing = {"name": "Missing", "state": "missing"}
        layout = {"viewport": [80, 60], "scroll": [0, 0], "elements": [located, missing]}
        page = Page(layout)
        with tempfile.TemporaryDirectory() as output:
            evidence = web._highlight(page, ["Path", "Missing"], Path(output), 1, 200)
            self.assertFalse(evidence["complete"])
            self.assertEqual(evidence["elements"], [located, missing])
            original, annotated = evidence["artifacts"]
            self.assertEqual(Path(original["path"]).read_bytes(), page.png)
            self.assertEqual(annotated["source_sha256"], hashlib.sha256(page.png).hexdigest())
            with Image.open(annotated["path"]) as image:
                self.assertEqual(image.size, (80, 60))
                self.assertNotEqual(image.getpixel((10, 10)), (255, 255, 255))
                self.assertEqual(image.getpixel((40, 40)), (255, 255, 255))

    def test_scroll_between_observations_preserves_the_unmarked_frame(self):
        before = {"viewport": [80, 60], "scroll": [0, 0], "elements": []}
        page = Page(before, dict(before, scroll=[0, 20]))
        with tempfile.TemporaryDirectory() as output:
            result = web._highlight(page, ["Path"], Path(output), 1, 200)
            self.assertEqual("layout_changed", result["state"])
            self.assertEqual(1, len(result["artifacts"]))
            self.assertFalse(result["complete"])


if __name__ == "__main__":
    unittest.main()
