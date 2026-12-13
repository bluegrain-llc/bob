import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from check_native_ui import NATIVE_ATLAS, violations


class NativeSurfaceTest(unittest.TestCase):
    def test_reintroduced_mockups_and_serving_instructions_fail(self):
        samples = {
            "design/metrics/screenshot.png": "",
            ".impeccable/review/metrics.md": "Browser review",
            "preview/index.html": "<html></html>",
            "docs/design/preview.md": "python3 -m http.server 19080 --directory design/metrics",
            "docs/review.md": "Open the [principles view](http://192.168.0.100:19091/?page=principles).",
            "docs/serving.md": "python3 -m http.server 19091 --bind 0.0.0.0 \\" + "\n  --directory design/system-review",
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, content in samples.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content)
            self.assertEqual(len(samples), len(list(violations(root, map(Path, samples)))))

    def test_relocated_browser_files_are_rejected_but_native_atlas_is_kept(self):
        fixtures = {
            Path("docs/previews/renamed.png"): b"retired browser atlas fixture",
            Path("docs/previews/review.md"): b"retired browser review without a serving link",
            Path("docs/previews/pages.js"): b"globalThis.browserPages = [];",
            Path("docs/previews/renamed.txt"): b"retired browser atlas fixture",
        }
        digests = {}
        for content in fixtures.values():
            digests.setdefault(len(content), set()).add(hashlib.sha256(content).hexdigest())
        with tempfile.TemporaryDirectory() as directory, patch("check_native_ui.RETIRED_DIGESTS", digests):
            root = Path(directory)
            for name, content in {**fixtures, NATIVE_ATLAS: fixtures[Path("docs/previews/renamed.png")]}.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content)
            self.assertEqual([f"{path}: remove the relocated browser artifact." for path in sorted(fixtures)],
                             list(violations(root, (*fixtures, NATIVE_ATLAS))))

    def test_allows_only_backoffice_runtime_entrypoints(self):
        files = {
            "backoffice/web/index.html": "<main></main>",
            "backoffice/web/style.css": "body { margin: 0; }",
            "backoffice/web/app.js": "document.querySelector('main');",
            "backoffice/web/preview.html": "<main>Preview</main>",
            "android/preview.js": "document.querySelector('main');",
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, content in files.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content)
            self.assertEqual(
                ["android/preview.js", "backoffice/web/preview.html"],
                [error.split(":", 1)[0] for error in violations(root, map(Path, files))],
            )
            retired = files["backoffice/web/index.html"].encode()
            with patch("check_native_ui.RETIRED_DIGESTS", {len(retired): {hashlib.sha256(retired).hexdigest()}}):
                self.assertEqual(
                    ["backoffice/web/index.html: remove the relocated browser artifact."],
                    list(violations(root, [Path("backoffice/web/index.html")])),
                )

    def test_keeps_native_sources_and_product_documents(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "README.md").write_text("Read [app views](docs/design/app-views.md).")
            (root / "icon.xml").write_text("<vector />")
            self.assertEqual([], list(violations(root, map(Path, ("README.md", "icon.xml")))))
