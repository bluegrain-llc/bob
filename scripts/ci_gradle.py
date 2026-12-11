"""Retry CI builds only when Maven Central throttles a dependency download."""

import re
import subprocess
import sys
import time


MAVEN_RATE_LIMIT = re.compile(
    r"Could not (?:GET|HEAD) 'https://repo\.maven\.apache\.org/maven2/[^']+'\. "
    r"Received status code 429 from server:"
)


def run_attempt(command):
    throttled = False
    with subprocess.Popen(
        command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, errors="replace",
    ) as process:
        for line in process.stdout:
            print(line, end="", flush=True)
            throttled |= bool(MAVEN_RATE_LIMIT.search(line))
        return process.wait(), throttled


def run(command):
    for attempt in range(3):
        code, throttled = run_attempt(command)
        if code == 0 or not throttled or attempt == 2:
            return code
        delay = 30 * (attempt + 1)
        print(f"Maven Central rate limited a download; retrying build in {delay}s "
              f"(attempt {attempt + 2}/3).", flush=True)
        time.sleep(delay)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Usage: python3 scripts/ci_gradle.py <gradle command> [arguments...]")
    code = run(sys.argv[1:])
    sys.exit(code if code >= 0 else 128 - code)
