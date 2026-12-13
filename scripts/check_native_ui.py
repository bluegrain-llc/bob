#!/usr/bin/env python3
"""Keep GarageAid UI and review surfaces native."""
import hashlib
from collections import defaultdict
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parent.parent
BROWSER_SUFFIXES = {".htm", ".html", ".mht", ".mhtml", ".css", ".scss", ".jsx", ".tsx", ".vue", ".svelte"}
BROWSER_SCRIPT = re.compile(r"\b(?:document\.(?:createElement|getElementById|querySelector)|window\.localStorage)\b")
RETIRED_PATH = re.compile(r"(?:^|[\s(\x60/])(?:\.impeccable/|(?:\.\./)*design/(?:[\w-]+/|[\w-]+\.html))")
SERVING_COMMAND = re.compile(r"(?:http\.server|serve)\b[^\n]*\bdesign(?:\b|/)|https?://[^\s)]+:190(?:8[0-9]|9[01])(?:[/\s)`]|$)")


# Recognize retired artifacts even if their paths or names change.
RETIRED_DIGESTS = defaultdict(set)
for line in Path(__file__).with_name("retired-native-ui-surface-sha256.txt").read_text(encoding="utf-8").splitlines():
    size, digest, _ = line.split(maxsplit=2)
    RETIRED_DIGESTS[int(size)].add(digest)
NATIVE_ATLAS = Path("android/app/src/main/res/drawable-nodpi/setup_atlas.png")
BACKOFFICE_ENTRYPOINTS = {
    Path("backoffice/web") / name for name in ("index.html", "style.css", "app.js")
}


def violations(root, paths):
    for path in sorted(set(paths)):
        file = root / path
        if not file.is_file():
            continue
        if path.parts[0] in {"design", ".impeccable"} or (
            path not in BACKOFFICE_ENTRYPOINTS and path.suffix.lower() in BROWSER_SUFFIXES
        ):
            yield f"{path}: GarageAid UI must use native Android source and captures."
        elif path != NATIVE_ATLAS and (digests := RETIRED_DIGESTS.get(file.stat().st_size)) and (
            hashlib.sha256(file.read_bytes()).hexdigest() in digests
        ):
            yield f"{path}: remove the relocated browser artifact."
        elif (path not in BACKOFFICE_ENTRYPOINTS
              and path.suffix.lower() in {".js", ".mjs", ".cjs", ".ts"}
              and BROWSER_SCRIPT.search(file.read_text(encoding="utf-8"))):
            yield f"{path}: browser UI scripts do not belong in GarageAid."
        elif path.suffix.lower() == ".md":
            continued = ""
            for number, line in enumerate(file.read_text(encoding="utf-8").splitlines(), start=1):
                # docs/design is the native product specification directory.
                pattern = r"(?:\.{1,2}/)*docs/design/" if path.parts[0] != "docs" else r"(?:\.{1,2}/)*(?:docs/)?design/(?=[\w-]+(?:/[\w.-]+)*\.md)"
                text = re.sub(pattern, "native-specification/", line)
                if not continued:
                    start = number
                text = continued + text
                continued = text[:-1] + " " if text.endswith("\\") else ""
                if not continued and (RETIRED_PATH.search(text) or SERVING_COMMAND.search(text)):
                    yield f"{path}:{start}: remove the retired browser surface or serving instructions."


def main():
    tracked = subprocess.check_output(
        ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"], cwd=ROOT,
    )
    errors = list(violations(ROOT, (Path(name.decode()) for name in tracked.split(b"\0") if name)))
    if errors:
        raise SystemExit("\n".join(errors))
    print("GarageAid native surface check passed.")


if __name__ == "__main__":
    main()
