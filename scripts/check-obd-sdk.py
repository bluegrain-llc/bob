"""Validate the reviewed script SDK snapshot without private-repo credentials."""
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
lock = json.loads((ROOT / "android/obd-script-lock.json").read_text())
assert lock["schema"] == 1
expected = {
    "android/obd-script-runtime/src/main/java/com/bluegrain/obdscript/Json.java",
    "android/obd-script-runtime/src/main/java/com/bluegrain/obdscript/RhinoHost.java",
    "android/obd-script-runtime/src/main/java/com/bluegrain/obdscript/Trust.java",
    "android/app/src/main/assets/obd/scripts/standard-elm.payload.json",
}
assert set(lock["files"]) == expected, "Unexpected SDK snapshot paths"
for relative, digest in lock["files"].items():
    assert hashlib.sha256((ROOT / relative).read_bytes()).hexdigest() == digest, relative
tree = hashlib.sha256(json.dumps(lock["files"], sort_keys=True, separators=(",", ":")).encode()).hexdigest()
assert tree == lock["source_tree_sha256"], "SDK tree digest mismatch"
print("Verified reviewed OBD SDK snapshot:", tree)
