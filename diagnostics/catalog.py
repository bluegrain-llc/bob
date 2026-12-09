"""Download attributed OBDb snapshots, retain evidence, and build a searchable catalog.

Run from the repository root: python3 -m diagnostics.catalog fetch
Network access occurs only in fetch. Search/build/status are offline.
"""
import argparse
from contextlib import closing, contextmanager
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import tempfile
import urllib.request

from .decode import format_issue

PACKAGE = Path(__file__).resolve().parent
DEFAULT_ROOT = PACKAGE.parent / "artifacts" / "obd-catalog"


@contextmanager
def database_build(destination):
    """Publish only this builder's complete database, leaving readers intact."""
    with tempfile.NamedTemporaryFile(dir=destination.parent, prefix=destination.stem + ".build.", suffix=".sqlite3", delete=False) as stream:
        temporary = Path(stream.name)
    try:
        with closing(sqlite3.connect(temporary)) as db:
            yield db
            db.commit()
        with temporary.open("rb") as stream:
            os.fsync(stream.fileno())
        os.replace(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    data = value if isinstance(value, bytes) else (json.dumps(value, indent=2, ensure_ascii=False) + "\n").encode()
    temp = None
    try:
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as f:
            temp = Path(f.name)
            f.write(data)
        os.replace(temp, path)
    finally:
        if temp is not None:
            temp.unlink(missing_ok=True)


def download(url):
    req = urllib.request.Request(url, headers={"User-Agent": "GarageAid-OBD-Catalog/1.0"})
    with urllib.request.urlopen(req, timeout=30) as response:
        data = response.read(32 * 1024 * 1024 + 1)
    if len(data) > 32 * 1024 * 1024:
        raise ValueError("Source exceeds download limit")
    return data


def scope():
    return json.loads((PACKAGE / "scope.json").read_text())


@contextmanager
def _source_snapshots(root):
    import fcntl
    root.mkdir(parents=True, exist_ok=True)
    with (root / ".catalog-sources.lock").open("a+b") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        for backup in sorted(root.glob(".source-previous-*")):
            folder = root / "sources" / backup.name.removeprefix(".source-previous-")
            if folder.exists():
                shutil.rmtree(backup, ignore_errors=True)
            else:
                folder.parent.mkdir(parents=True, exist_ok=True)
                os.replace(backup, folder)
        yield


def _publish_source(root, name, content, license_data, metadata):
    folder = root / "sources" / name
    backup = root / (".source-previous-" + name)
    with tempfile.TemporaryDirectory(dir=root, prefix=".source-refresh-") as temporary:
        stage = Path(temporary) / "snapshot"
        save(stage / "default.json", content)
        save(stage / "LICENSE", license_data)
        save(stage / "provenance.json", metadata)
        with _source_snapshots(root):
            if backup.exists():
                raise OSError("Previous source backup could not be removed")
            folder.parent.mkdir(parents=True, exist_ok=True)
            if folder.exists():
                os.replace(folder, backup)
            try:
                os.replace(stage, folder)
            except BaseException:
                if backup.exists():
                    os.replace(backup, folder)
                raise
            if backup.exists():
                shutil.rmtree(backup, ignore_errors=True)


def _signal_search_text(signal):
    text = " ".join(str(signal.get(k, "")) for k in ("id", "name", "path", "description", "suggestedMetric"))
    text.encode("utf-8")
    return text


def _source_document(content):
    parsed = json.loads(content)
    if not isinstance(parsed, dict) or not isinstance(parsed.get("commands"), list):
        raise ValueError("No command list")
    for command in parsed["commands"]:
        if not isinstance(command, dict) or not isinstance(command.get("signals", []), list):
            raise ValueError("Expected command objects with signal lists")
        for signal in command.get("signals", []):
            if (not isinstance(signal, dict)
                    or ("id" in signal and not isinstance(signal["id"], str))
                    or ("name" in signal and not isinstance(signal["name"], str))
                    or ("fmt" in signal and not isinstance(signal["fmt"], dict))):
                raise ValueError("Expected signal objects with string IDs/names and format objects")
            _signal_search_text(signal)
    if not isinstance(parsed.get("ecu", []), list) or any(not isinstance(ecu, dict) for ecu in parsed.get("ecu", [])):
        raise ValueError("Expected an ECU object list")
    if not isinstance(parsed.get("synthetics", []), list):
        raise ValueError("Expected a synthetic list")
    return parsed


def fetch_one(root, name):
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", name):
        raise ValueError("Invalid source name")
    folder = root / "sources" / name
    # Verify the last complete immutable snapshot before reusing it.
    try:
        with _source_snapshots(root):
            if (folder / "provenance.json").exists():
                try:
                    old = json.loads((folder / "provenance.json").read_text())
                    if all(hashlib.sha256((folder / f).read_bytes()).hexdigest() == digest for f, digest in old["hashes"].items()):
                        _source_document((folder / "default.json").read_bytes())
                        return old
                except (OSError, ValueError, KeyError, RecursionError):
                    pass
        remote = f"https://github.com/OBDb/{name}.git"
        result = subprocess.run(["git", "-c", "credential.helper=", "ls-remote", remote, "refs/heads/main"],
                                capture_output=True, text=True, timeout=35, check=True,
                                env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
        commit = result.stdout.split()[0]
        if not re.fullmatch(r"[a-f0-9]{40}", commit):
            raise ValueError("No immutable commit found")
        base = f"https://raw.githubusercontent.com/OBDb/{name}/{commit}"
        content = download(base + "/signalsets/v3/default.json")
        parsed = _source_document(content)
        license_data = download(base + "/LICENSE")
        if b"Attribution-ShareAlike 4.0" not in license_data:
            raise ValueError("Expected source license not found")
        metadata = {"id": f"obdb:{name}", "provider": "OBDb", "dataset": name,
                    "repository": f"https://github.com/OBDb/{name}", "commit": commit,
                    "url": base + "/signalsets/v3/default.json", "license": "CC-BY-SA-4.0",
                    "license_url": base + "/LICENSE", "notice": parsed.get("notice"),
                    "fetched_at": datetime.now(timezone.utc).isoformat(),
                    "scope": {"nameplate_or_make": name, "year_applicability": "per-command filters; absent filters mean unknown, not universal"},
                    "information_types": ["requests", "signal_decoding", "units", "ECU_hints", "year_filters", "synthetics"],
                    "signals": sum(len(c.get("signals", [])) for c in parsed["commands"]),
                    "commands": len(parsed["commands"]), "synthetics": len(parsed.get("synthetics", [])),
                    "status": "snapshot_imported", "vehicle_verified": False,
                    "hashes": {"default.json": hashlib.sha256(content).hexdigest(), "LICENSE": hashlib.sha256(license_data).hexdigest()}}
        _publish_source(root, name, content, license_data, metadata)
        return metadata
    except (OSError, ValueError, IndexError, RecursionError, subprocess.SubprocessError) as error:
        return {"id": f"obdb:{name}", "dataset": name, "status": "fetch_failed", "error": str(error)}


def definition_record(meta, source, command_index, signal_index):
    """Compile one source location identically for indexing and later binding."""
    command = source["commands"][command_index]
    signal = command["signals"][signal_index]
    return {"dataset": meta["dataset"], "signal": signal,
            "request": {k: v for k, v in command.items() if k != "signals"},
            "ecu_candidates": [e for e in source.get("ecu", []) if e.get("hdr") == command.get("hdr")],
            "provenance": {k: meta[k] for k in ("id", "url", "commit", "license", "license_url")},
            "source_sha256": meta["hashes"]["default.json"], "pointer": f"/commands/{command_index}/signals/{signal_index}",
            "support_status": "source_definition_unverified", "healthy_reference": None,
            "decoder_issue": format_issue(signal)}


def build(root):
    with _source_snapshots(root):
        return _build(root)


def _build(root):
    root.mkdir(parents=True, exist_ok=True)
    database = root / "catalog.sqlite3"
    rejected, rejected_sources, datasets = [], [], []
    with database_build(database) as db:
        db.executescript("""CREATE TABLE definitions(id INTEGER PRIMARY KEY, dataset TEXT, signal_id TEXT,
          name TEXT, search_text TEXT, definition TEXT);
          CREATE INDEX definition_lookup ON definitions(dataset,signal_id);
          CREATE TABLE synthetics(dataset TEXT, definition TEXT);
          CREATE TABLE sources(id TEXT PRIMARY KEY, metadata TEXT);""")
        for path in sorted((root / "sources").glob("*/provenance.json")):
            meta = json.loads(path.read_text())
            for filename, digest in meta["hashes"].items():
                if hashlib.sha256((path.parent / filename).read_bytes()).hexdigest() != digest:
                    raise ValueError(f"Snapshot integrity failure: {meta['dataset']}/{filename}")
            try:
                source = _source_document((path.parent / "default.json").read_bytes())
            except (ValueError, RecursionError) as error:
                rejected_sources.append({"dataset": meta["dataset"], "error": str(error)})
                continue
            db.execute("INSERT INTO sources VALUES(?,?)", (meta["id"], json.dumps(meta)))
            datasets.append(meta)
            for ci, command in enumerate(source["commands"]):
                for si, signal in enumerate(command.get("signals", [])):
                    if not isinstance(signal, dict) or not signal.get("id"):
                        rejected.append({"dataset": meta["dataset"], "pointer": f"/commands/{ci}/signals/{si}"})
                        continue
                    item = definition_record(meta, source, ci, si)
                    text = _signal_search_text(signal)
                    db.execute("INSERT INTO definitions(dataset,signal_id,name,search_text,definition) VALUES(?,?,?,?,?)",
                               (meta["dataset"], signal["id"], signal.get("name", ""), text, json.dumps(item)))
            for synthetic in source.get("synthetics", []):
                db.execute("INSERT INTO synthetics VALUES(?,?)", (meta["dataset"], json.dumps(synthetic)))
        total = db.execute("SELECT COUNT(*) FROM definitions").fetchone()[0]
        debug = db.execute("SELECT COUNT(*) FROM definitions WHERE json_extract(definition,'$.request.dbg') = 1").fetchone()[0]
        years = db.execute("SELECT COUNT(*) FROM definitions WHERE json_type(definition,'$.request.filter') IS NOT NULL").fetchone()[0]
        decoder_issues = db.execute("SELECT COUNT(*) FROM definitions WHERE json_extract(definition,'$.decoder_issue') IS NOT NULL").fetchone()[0]
        db.commit()
    targets = scope()["nameplates"]
    counts = {d["dataset"]: d["signals"] for d in datasets}
    present = [n for n in targets if counts.get(n, 0) > 0]
    report = {"scope": scope(), "snapshots": len(datasets), "definition_records": total,
              "source_debug_records": debug, "records_with_applicability_filter": years,
              "records_with_decoder_issue": decoder_issues,
              "source_present": {"numerator": len(present), "denominator": len(targets), "fraction": len(present) / len(targets)},
              "catalog_ready": {"numerator": None, "denominator": len(targets), "fraction": None,
                                "status": "not_audited",
                                "reason": "Run diagnostics.readiness build to inspect evidence gates; nameplate-wide configuration readiness remains unestablished"},
              "vehicle_verified": 0, "missing_or_empty": [n for n in targets if n not in present],
              "datasets": [{"dataset": k, "signals": v} for k, v in sorted(counts.items())],
              "rejected_signals": rejected, "rejected_sources": rejected_sources}
    save(root / "coverage.json", report)
    return {k: v for k, v in report.items() if k not in ("scope", "datasets")}


def search(root, query, dataset=None, limit=20):
    if type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("limit must be 1..100")
    clauses, values = [], []
    for word in query.split():
        clauses.append("search_text LIKE ? ESCAPE '\\'")
        values.append("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
    if dataset:
        clauses.append("dataset=?")
        values.append(dataset)
    with closing(sqlite3.connect((root / "catalog.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("SELECT definition FROM definitions WHERE " + (" AND ".join(clauses) or "1") + " ORDER BY dataset,signal_id LIMIT ?", (*values, limit))
        return [json.loads(row[0]) for row in rows]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    sub = parser.add_subparsers(dest="command", required=True)
    fetch = sub.add_parser("fetch")
    fetch.add_argument("datasets", nargs="*")
    sub.add_parser("build")
    sub.add_parser("status")
    find = sub.add_parser("search")
    find.add_argument("query")
    find.add_argument("--dataset")
    find.add_argument("--limit", type=int, default=20)
    args = parser.parse_args()
    if args.command == "fetch":
        names = args.datasets or list(dict.fromkeys(scope()["nameplates"] + scope()["supplemental_datasets"]))
        results = []
        with ThreadPoolExecutor(max_workers=8) as pool:
            futures = [pool.submit(fetch_one, args.root, name) for name in names]
            for future in as_completed(futures):
                result = future.result()
                results.append(result)
                if len(results) % 20 == 0:
                    print(json.dumps({"processed": len(results), "total": len(names)}), flush=True)
        save(args.root / "source-registry.json", sorted(results, key=lambda r: r["id"]))
        result = {"coverage": build(args.root), "failures": [r for r in results if r["status"] == "fetch_failed"]}
    elif args.command == "build":
        result = build(args.root)
    elif args.command == "search":
        result = search(args.root, args.query, args.dataset, args.limit)
    else:
        result = json.loads((args.root / "coverage.json").read_text())
    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
