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
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, content in samples.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content)
            self.assertEqual(4, len(list(violations(root, map(Path, samples)))))

    def test_relocated_browser_image_is_rejected_but_native_atlas_is_kept(self):
        image = b"retired browser atlas fixture"
        relocated = Path("docs/previews/renamed.png")
        digest = hashlib.sha256(image).hexdigest()
        with tempfile.TemporaryDirectory() as directory, patch("check_native_ui.RETIRED_IMAGE_DIGESTS", {digest}):
            root = Path(directory)
            for name in (relocated, NATIVE_ATLAS):
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(image)
            self.assertEqual([f"{relocated}: remove the relocated browser review image."],
                             list(violations(root, (relocated, NATIVE_ATLAS))))

    def test_keeps_native_sources_and_product_documents(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "README.md").write_text("Read [app views](docs/design/app-views.md).")
            (root / "icon.xml").write_text("<vector />")
            self.assertEqual([], list(violations(root, map(Path, ("README.md", "icon.xml")))))
