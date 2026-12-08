"""Import pinned OBDb year/ECU response evidence and check our decoder.

Requires the optional requirements-data.txt dependency to read YAML; ordinary
catalog search and MCP tools remain standard-library-only. BaseLoader retains
hex responses as strings and constructs no Python objects from YAML tags.
"""
import argparse
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed
from contextlib import closing
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import sqlite3
import tarfile

from . import catalog, commands, decode, elm


def definition_digest(definition):
    return hashlib.sha256(json.dumps(definition, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def fetch_one(root, dataset):
    folder = root / "sources" / dataset
    try:
        metadata = json.loads((folder / "provenance.json").read_text())
        target = root / "fixtures" / dataset
        manifest_path = target / "manifest.json"
        if manifest_path.exists():
            old = json.loads(manifest_path.read_text())
            if old["commit"] == metadata["commit"] and all(hashlib.sha256((target / p).read_bytes()).hexdigest() == digest for p, digest in old["hashes"].items()):
                return old
        archive = folder / "source.tar.gz"
        # Existing archives are research downloads, so validate their expected
        # top-level immutable commit before accepting selected members.
        content = archive.read_bytes() if archive.exists() else catalog.download(f"https://codeload.github.com/OBDb/{dataset}/tar.gz/{metadata['commit']}")
        hashes, size = {}, 0
        with tarfile.open(fileobj=io.BytesIO(content), mode="r:gz") as tar:
            for member in tar:
                parts = PurePosixPath(member.name).parts
                if not member.isfile() or len(parts) < 5 or parts[0] != f"{dataset}-{metadata['commit']}":
                    continue
                if parts[1:3] != ("tests", "test_cases") or not parts[3].isdigit():
                    continue
                year = int(parts[3])
                if not 2000 <= year <= 2026 or not member.name.endswith((".yaml", ".yml")):
                    continue
                if ".." in parts or member.size > 2 * 1024 * 1024:
                    raise ValueError("Fixture path or member size outside limits")
                size += member.size
                if size > 128 * 1024 * 1024:
                    raise ValueError("Expanded fixture snapshot exceeds limit")
                path = PurePosixPath(*parts[1:]).as_posix()
                data = tar.extractfile(member).read()
                catalog.save(target / path, data)
                hashes[path] = hashlib.sha256(data).hexdigest()
        result = {"dataset": dataset, "commit": metadata["commit"], "archive_sha256": hashlib.sha256(content).hexdigest(),
                  "license": metadata["license"], "license_url": metadata["license_url"], "hashes": hashes,
                  "years": sorted({int(PurePosixPath(p).parts[2]) for p in hashes}),
                  "files": len(hashes), "status": "fixtures_imported", "vehicle_verified_here": False}
        catalog.save(manifest_path, result)
        return result
    except (OSError, ValueError, KeyError, tarfile.TarError, EOFError) as error:
        return {"dataset": dataset, "status": "fetch_failed", "error": str(error)}


def load_yaml(payload):
    import yaml
    try:
        result = yaml.load(payload, Loader=getattr(yaml, "CBaseLoader", yaml.BaseLoader))
    except yaml.YAMLError as error:
        raise ValueError("Invalid source YAML: " + str(error)) from error
    seen, count = set(), 0
    def check(value, depth=0):
        nonlocal count
        count += 1
        if count > 100000 or depth > 32:
            raise ValueError("YAML fixture exceeds structural bound")
        if isinstance(value, (list, dict)):
            if id(value) in seen:
                raise ValueError("Aliased or recursive YAML container is unsupported")
            seen.add(id(value))
            children = value.values() if isinstance(value, dict) else value
            for item in children:
                check(item, depth + 1)
    check(result)
    return result


def audit(root):
    """Replay exact qualified classic-CAN command/address definitions."""
    definitions = defaultdict(list)
    with closing(sqlite3.connect((root / "catalog.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM definitions"):
            item = json.loads(raw)
            request = item["request"]
            command = request.get("cmd", {})
            if len(command) == 1:
                service, suffix = next(iter(command.items()))
                if item["dataset"] == "SAEJ1979":
                    definitions[(item["dataset"], service + suffix, item["signal"]["id"])].append(item)
                else:
                    try:
                        key = commands.identity(request)
                    except (ValueError, TypeError, KeyError):
                        continue
                    definitions[(item["dataset"], key, item["signal"]["id"])].append(item)
    counts, datasets, issues = Counter(), {}, []
    evidence_database = root / "fixture-evidence.sqlite3"
    temporary_database = root / "fixture-evidence.build.sqlite3"
    temporary_database.unlink(missing_ok=True)
    with closing(sqlite3.connect(temporary_database)) as db:
        db.executescript("DROP TABLE IF EXISTS evidence; CREATE TABLE evidence(dataset TEXT, year INTEGER, command_id TEXT, status TEXT, evidence TEXT); CREATE INDEX evidence_lookup ON evidence(dataset,year,command_id);")
        for manifest_path in sorted((root / "fixtures").glob("*/manifest.json")):
            manifest = json.loads(manifest_path.read_text())
            dataset = manifest["dataset"]
            by_year = defaultdict(Counter)
            for path, digest in manifest["hashes"].items():
                filename = manifest_path.parent / path
                payload = filename.read_bytes()
                if hashlib.sha256(payload).hexdigest() != digest:
                    raise ValueError("Fixture integrity failure: " + str(filename))
                if "/commands/" not in path:
                    continue
                year = int(PurePosixPath(path).parts[2])
                try:
                    fixture = load_yaml(payload)
                    command_id = fixture["command_id"]
                    try:
                        addressing = commands.capture_addressing(command_id)
                    except ValueError:
                        addressing = None
                    special = addressing is None
                    for ci, case in enumerate(fixture.get("test_cases", [])):
                        outcome = {"dataset": dataset, "year": year, "command_id": command_id,
                                   "case_index": ci, "status": "unsupported_addressing_or_protocol" if special else "pending",
                                   "source_url": f"https://github.com/OBDb/{dataset}/blob/{manifest['commit']}/{path}",
                                   "source_sha256": digest, "license": manifest["license"], "results": [],
                                   "evidence_type": "upstream_fixture_replayed_not_vehicle_test_here"}
                        if not special:
                            protocol, receive_id = addressing["protocol"], addressing["receive_id"]
                            command_hex = addressing["request"]
                            try:
                                response = elm.parse_response(case["response"], protocol, command_hex, addressing.get("receive_extension"))
                            except (ValueError, TypeError, KeyError) as error:
                                response = None
                                outcome.update(status="capture_parse_error", reason=str(error))
                            matching = [m for m in response["messages"] if (receive_id is None or m["ecu"] == receive_id.upper()) and m.get("status") == "positive_response"] if response else []
                            outcome["addressing"] = addressing
                            if response is None:
                                pass
                            elif not response["capture_complete"] or len(matching) != 1 or "signal_bytes" not in matching[0]:
                                outcome["status"] = "response_not_uniquely_decodable"
                            else:
                                outcome["matched_response_ecu"] = matching[0]["ecu"]
                                for signal_id, expected in case.get("expected_values", {}).items():
                                    formula_dataset = "SAEJ1979" if addressing["standard"] else dataset
                                    formula_key = command_hex if addressing["standard"] else command_id
                                    variants = definitions.get((formula_dataset, formula_key, signal_id), [])
                                    matches, attempts = [], []
                                    if not isinstance(expected, str):
                                        outcome["results"].append({"signal_id": signal_id, "status": "unsupported_expected_value", "expected": expected})
                                        continue
                                    for variant in variants:
                                        try:
                                            value = decode.decode_signal(variant["signal"], matching[0]["signal_bytes"])
                                            if expected.lower() in ("null", "~"):
                                                equal = value["value"] is None
                                            elif value["enumeration"] is not None:
                                                enum = value["enumeration"]
                                                equal = str(enum.get("value", enum) if isinstance(enum, dict) else enum).lower() == expected.lower()
                                            elif expected.lower() in ("true", "false") and variant["signal"]["fmt"]["len"] == 1:
                                                equal = value["value"] == int(expected.lower() == "true")
                                            else:
                                                import math
                                                equal = value["value"] is not None and math.isclose(value["value"], float(expected), rel_tol=1e-5, abs_tol=1e-4)
                                            attempts.append({"definition_pointer": variant["pointer"], "definition_sha256": definition_digest(variant), **value})
                                            if equal:
                                                matches.append(variant["pointer"])
                                        except (ValueError, TypeError, KeyError, OverflowError):
                                            pass
                                    outcome["results"].append({"signal_id": signal_id, "expected": expected,
                                        "status": "matched_source_expected" if matches else "definition_missing" if not variants else "mismatch_or_unsupported",
                                        "matching_definition_pointers": matches, "formula_dataset": formula_dataset,
                                        "decoded_attempts": attempts})
                                results = outcome["results"]
                                outcome["status"] = "matched" if results and all(r["status"] == "matched_source_expected" for r in results) else "unmatched"
                        counts[outcome["status"]] += 1
                        by_year[year][outcome["status"]] += 1
                        db.execute("INSERT INTO evidence VALUES(?,?,?,?,?)", (dataset, year, command_id, outcome["status"], json.dumps(outcome)))
                except (ValueError, TypeError, KeyError, AttributeError) as error:
                    issues.append({"dataset": dataset, "path": path, "reason": str(error)})
            datasets[dataset] = {str(year): dict(value) for year, value in sorted(by_year.items())}
        db.commit()
    os.replace(temporary_database, evidence_database)
    result = {"counts": dict(counts), "datasets": datasets, "issues": issues,
              "limits": "Only exact command/address matches replayed. Passing fixtures prove consistency with upstream examples, not all engines/ECUs in a year, healthy thresholds, or live vehicle compatibility.",
              "catalog_goal_completed": False}
    catalog.save(root / "fixture-audit.json", result)
    return {"counts": result["counts"], "datasets": len(datasets), "issues": len(issues)}


def query(root, dataset, year, command_id=None, limit=20):
    if type(year) is not int or not 2000 <= year <= 2026 or type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Invalid model year or limit")
    clauses, values = ["dataset=?", "year=?"], [dataset, year]
    if command_id:
        clauses.append("command_id=?")
        values.append(command_id)
    with closing(sqlite3.connect((root / "fixture-evidence.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        return [json.loads(r[0]) for r in db.execute("SELECT evidence FROM evidence WHERE " + " AND ".join(clauses) + " ORDER BY command_id LIMIT ?", (*values, limit))]


def metadata_audit(root):
    """Inventory retained fixture metadata without inferring shared vehicles."""
    top, case_keys, totals, manifests, extra_fields, mode09 = Counter(), Counter(), Counter(), [], [], []
    known = {"model_year", "supported_commands_by_ecu", "unsupported_commands_by_ecu", "command_id", "test_cases"}
    for path in sorted((root / "fixtures").glob("*/manifest.json")):
        raw_manifest = path.read_bytes()
        meta = json.loads(raw_manifest)
        dataset = path.parent.name
        if meta.get("status") != "fixtures_imported":
            # Snapshot statuses are source facts, not counts of audited files.
            if not meta.get("hashes"):
                continue
        if meta.get("dataset") != dataset or not re.fullmatch(r"[a-f0-9]{40}", meta.get("commit", "")):
            raise ValueError("Invalid fixture manifest identity")
        manifests.append({"dataset": dataset, "commit": meta["commit"], "sha256": hashlib.sha256(raw_manifest).hexdigest(), "files": len(meta["hashes"])})
        for name, expected in sorted(meta["hashes"].items()):
            parts = PurePosixPath(name).parts
            if (not parts or PurePosixPath(name).is_absolute() or ".." in parts or len(parts) < 4
                    or parts[:2] != ("tests", "test_cases") or not parts[2].isdigit()
                    or not 2000 <= int(parts[2]) <= 2026):
                raise ValueError("Invalid fixture metadata path")
            payload = (path.parent / name).read_bytes()
            if hashlib.sha256(payload).hexdigest() != expected:
                raise ValueError("Fixture metadata audit integrity failure: " + name)
            source = load_yaml(payload)
            if not isinstance(source, dict) or any(not isinstance(k, str) for k in source):
                raise ValueError("Invalid fixture metadata object")
            totals["files"] += 1
            top.update(source.keys())
            unknown = sorted(set(source) - known)
            if unknown:
                extra_fields.append({"dataset": dataset, "path": name, "pointer": "", "keys": unknown, "sha256": expected})
            cases = source.get("test_cases", [])
            if not isinstance(cases, list):
                raise ValueError("Invalid fixture test case list")
            for index, case in enumerate(cases):
                if not isinstance(case, dict) or any(not isinstance(k, str) for k in case):
                    raise ValueError("Invalid fixture case metadata object")
                totals["response_cases"] += 1
                case_keys.update(case.keys())
                unknown = sorted(set(case) - {"response", "expected_values"})
                if unknown:
                    extra_fields.append({"dataset": dataset, "path": name, "pointer": f"/test_cases/{index}", "keys": unknown, "sha256": expected})
            command = source.get("command_id")
            if isinstance(command, str):
                try:
                    address = commands.capture_addressing(command)
                except ValueError:
                    # Identity-service discovery is advisory, independent of
                    # whether the current transport codec supports the command.
                    address = None
                if (address and address["request"].startswith("09")) or re.search(r"\.09[0-9A-Fa-f]{2}(?:\||$)", command):
                    mode09.append({"dataset": dataset, "path": name, "command_id": command, "sha256": expected})
    result = {"counts": dict(totals), "manifest_count": len(manifests), "manifests": manifests,
              "top_level_keys": dict(top), "test_case_keys": dict(case_keys),
              "unreviewed_metadata_fields": extra_fields, "mode09_files": mode09,
              "engine_ECU_metric_bindings_established": 0, "catalog_ready_added": 0,
              "limits": "All retained, hash-checked fixture files only; no remote refresh or exhaustive upstream schema claim. Extra fields and identity-service files are leads for review, not verified identities. Files grouped by model year may aggregate different cars; no shared VIN, engine, ECU or capture session is inferred. No Mode 09 files does not exclude proprietary identity services."}
    catalog.save(root / "fixture-metadata-audit.json", result)
    return {"counts": result["counts"], "manifest_count": len(manifests), "unreviewed_metadata_field_locations": len(extra_fields),
            "mode09_files": len(mode09), "engine_ECU_metric_bindings_established": 0}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["fetch", "audit", "metadata-audit"])
    parser.add_argument("datasets", nargs="*")
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    if args.command == "fetch":
        selected = args.datasets or catalog.scope()["nameplates"]
        results = []
        with ThreadPoolExecutor(max_workers=6) as pool:
            jobs = [pool.submit(fetch_one, args.root, dataset) for dataset in selected]
            for future in as_completed(jobs):
                results.append(future.result())
                if len(results) % 20 == 0:
                    print(json.dumps({"processed": len(results), "total": len(selected)}), flush=True)
        catalog.save(args.root / "fixture-fetch.json", results)
        result = {"datasets": len(results), "files": sum(r.get("files", 0) for r in results), "failures": [r for r in results if r["status"] == "fetch_failed"]}
    elif args.command == "metadata-audit":
        result = metadata_audit(args.root)
    else:
        result = audit(args.root)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
