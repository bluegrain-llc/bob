from pathlib import Path
import tempfile
import unittest

from check_native_ui import violations


class NativeSurfaceTest(unittest.TestCase):
    def test_reintroduced_mockups_and_serving_instructions_fail(self):
        samples = {
            "design/metrics/screenshot.png": "",
            ".impeccable/review/metrics.md": "Browser review",
            "preview/index.html": "<html></html>",
            "docs/design/preview.md": "python3 -m http.server 19080 --directory design/metrics",
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, content in samples.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content)
            self.assertEqual(4, len(list(violations(root, map(Path, samples)))))

    def test_keeps_native_sources_and_product_documents(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "README.md").write_text("Read [app views](docs/design/app-views.md).")
            (root / "icon.xml").write_text("<vector />")
            self.assertEqual([], list(violations(root, map(Path, ("README.md", "icon.xml")))))
