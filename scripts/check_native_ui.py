#!/usr/bin/env python3
"""Keep GarageAid UI and review surfaces native."""
import hashlib
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parent.parent
BROWSER_SUFFIXES = {".htm", ".html", ".mht", ".mhtml", ".css", ".scss", ".jsx", ".tsx", ".vue", ".svelte"}
BROWSER_SCRIPT = re.compile(r"\b(?:document\.(?:createElement|getElementById|querySelector)|window\.localStorage)\b")
RETIRED_PATH = re.compile(r"(?:^|[\s(\x60/])(?:\.impeccable/|(?:\.\./)*design/(?:[\w-]+/|[\w-]+\.html))")
SERVING_COMMAND = re.compile(r"(?:http\.server|serve)\b[^\n]*\bdesign(?:\b|/)|https?://[^\s)]+:1908[0-9](?:[/\s)`]|$)")


# Recognize the retired review images even if their paths or names change.
RETIRED_IMAGE_DIGESTS = {
    "0d3026dfe90075f1ea9c354e9fc8c2d52374ab69461e60f062c846495513d876",  # advanced.png
    "108fbd96bd44b4ed80eda894899550cd48a11166df0569442bb15f0078c2613e",  # app-view.png
    "5e9516dde6f26a8aa6cb0c101360f28c042b578f0428d627c5aa1e2a23482750",  # appearance.png
    "67639306a866e72f1d6f58fc2bd65999fb8b9ed59f4e4207be94a97bb127e70f",  # camera-recovery.png
    "0ed28b90c658df070b26b15cf13f722f8001f024014c6e4a3644dbaf92f8d790",  # configuration.png
    "153e5990ae6127275576746d448586b59f7ac767b8424eb72ab8f19b345a8da4",  # connections.png
    "8682ac15188de13a762567c6544998dfafb29efb58a49b50e9bb605efc95a0e3",  # devices.png
    "31514ca4a20d8126a9e75aa5e935e5c25c6ec494e96ac50d55e7f3a5d7a6600c",  # guide-atlas.png
    "107db97e87bc92b7014329ccd6b9c35ffb58e3d33b14a5cfc65978cf103edbbf",  # helper-name.png
    "616161340cd6e501c8680ea6671219eaaf50e0523dcc9098b4bc7988917e6733",  # limits.png
    "22a551168bcb4f10fd11b0bed1f12f11d1bc22212beee9c618d12de8a1802a6f",  # obd-connection.png
    "c0822f6913ce85745358dd3f87fd259c3a0c51abf5f7cb37dc51279f4168da3d",  # permissions.png
    "25a0a4a98f72ee6379f956aeab7b4c9f209de7f5a53206a7d39358e435e80a3a",  # recognition.png
    "54182e5daacecbb5bf28e2b21c76cabddcca72a8ec530c4eab55e21137478478",  # settings-help.png
    "338c0c3cd8aef69db420cf684c2dcd1694948346de0469024be76ec7ddfaf38d",  # storage.png
    "6f4035592e23647e2e78fba08a2355fe31af8d47ce8e02b86f6386bd6a7d0487",  # tts.png
    "4485025f87d5c2e7db483f5bfafcf07b45d40ba761ce872b8fb648b537e86765",  # voice-check.png
    "0c4978c2d745dfe245209a146a70c5146cd7871041b0e138d6642123c4807815",  # voice-settings.png
}
NATIVE_ATLAS = Path("android/app/src/main/res/drawable-nodpi/setup_atlas.png")


def violations(root, paths):
    for path in sorted(set(paths)):
        file = root / path
        if not file.is_file():
            continue
        if path.parts[0] in {"design", ".impeccable"} or path.suffix.lower() in BROWSER_SUFFIXES:
            yield f"{path}: GarageAid UI must use native Android source and captures."
        elif path.suffix.lower() in {".png", ".jpg", ".jpeg", ".webp", ".gif"} and path != NATIVE_ATLAS:
            if hashlib.sha256(file.read_bytes()).hexdigest() in RETIRED_IMAGE_DIGESTS:
                yield f"{path}: remove the relocated browser review image."
        elif path.suffix.lower() in {".js", ".mjs", ".cjs", ".ts"} and BROWSER_SCRIPT.search(file.read_text(encoding="utf-8")):
            yield f"{path}: browser UI scripts do not belong in GarageAid."
        elif path.suffix.lower() == ".md":
            for number, line in enumerate(file.read_text(encoding="utf-8").splitlines(), start=1):
                # docs/design is the native product specification directory.
                pattern = r"(?:\.{1,2}/)*docs/design/" if path.parts[0] != "docs" else r"(?:\.{1,2}/)*(?:docs/)?design/(?=[\w-]+(?:/[\w.-]+)*\.md)"
                text = re.sub(pattern, "native-specification/", line)
                if RETIRED_PATH.search(text) or SERVING_COMMAND.search(text):
                    yield f"{path}:{number}: remove the retired browser surface or serving instructions."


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
