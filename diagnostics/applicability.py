"""Keep generation claims, US configurations and replay evidence distinct.

Only ``fetch`` accesses the network. Importing YAML uses the data dependency;
runtime context lookup reads JSON in SQLite and needs no YAML package.
"""
import argparse
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
from urllib.error import HTTPError

from . import catalog, fixtures


def _file_sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while chunk := stream.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def fetch_one(root, dataset):
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", dataset):
        raise ValueError("Invalid dataset")
    source = root / "sources" / dataset
    meta = json.loads((source / "provenance.json").read_text())
    if meta["dataset"] != dataset or not re.fullmatch(r"[a-f0-9]{40}", meta["commit"]):
        raise ValueError("Invalid source identity")
    if meta["license"] != "CC-BY-SA-4.0" or hashlib.sha256((source / "LICENSE").read_bytes()).hexdigest() != meta["hashes"]["LICENSE"]:
        raise ValueError("Generation source license integrity failure")
    folder = root / "generations" / dataset
    manifest = folder / "manifest.json"
    if manifest.exists():
        old = json.loads(manifest.read_text())
        if old["commit"] == meta["commit"]:
            if old["status"] == "source_file_absent":
                return old
            if hashlib.sha256((folder / "generations.yaml").read_bytes()).hexdigest() != old["sha256"]:
                raise ValueError("Generation snapshot integrity failure")
            return old
    result = {"dataset": dataset, "commit": meta["commit"], "license": meta["license"],
              "license_url": meta["license_url"],
              "url": f"https://github.com/OBDb/{dataset}/blob/{meta['commit']}/generations.yaml",
              "retrieved_at": datetime.now(timezone.utc).isoformat()}
    try:
        payload = catalog.download(f"https://raw.githubusercontent.com/OBDb/{dataset}/{meta['commit']}/generations.yaml")
    except HTTPError as error:
        if error.code != 404:
            raise
        result["status"] = "source_file_absent"
    else:
        if len(payload) > 1024 * 1024:
            raise ValueError("Generation file exceeds limit")
        # Validate structure before retaining a new successful snapshot.
        compile_claims(payload, result)
        catalog.save(folder / "generations.yaml", payload)
        result.update(status="source_claims_imported", sha256=hashlib.sha256(payload).hexdigest())
    catalog.save(manifest, result)
    return result


def compile_claims(payload, provenance):
    source = fixtures.load_yaml(payload)
    if not isinstance(source, dict) or not isinstance(source.get("generations"), list):
        raise ValueError("Missing source generation list")
    if len(source["generations"]) > 1000:
        raise ValueError("Too many source generations")
    records = []
    for index, raw in enumerate(source["generations"]):
        if not isinstance(raw, dict):
            raise ValueError("Invalid generation entry")
        issues = []
        def year(value):
            if isinstance(value, str) and re.fullmatch(r"\d{4}", value) and 1800 <= int(value) <= 2199:
                return int(value)
            return None
        start, end = year(raw.get("start_year")), year(raw.get("end_year"))
        open_end = isinstance(raw.get("end_year"), str) and raw["end_year"].lower() in ("", "null", "~")
        if start is None or (end is None and not open_end) or (end is not None and start is not None and end < start):
            issues.append("invalid_or_missing_year_range")
        if not isinstance(raw.get("name"), str) or not raw["name"].strip():
            issues.append("missing_generation_name")
        if open_end:
            issues.append("open_end_is_not_current_generation_confirmation")
        records.append({"kind": "vehicle_generation_claim", "scope": provenance["dataset"],
                        "key": f"{provenance['dataset']}:{index}",
                        "definition": {"dataset": provenance["dataset"], "source_pointer": f"/generations/{index}",
                                       "name": raw.get("name"), "start_year": start, "end_year": end,
                                       "open_ended": open_end, "source_fields": raw,
                                       "source_references": source.get("references", []),
                                       "year_basis": "unspecified_source_years_not_confirmed_US_model_years",
                                       "market": "unspecified", "issues": issues,
                                       "ecu_fitment": "unknown", "engine_prose_parsed": False},
                        "provenance": dict(provenance), "vehicle_verified": False})
    for item in records:
        definition = item["definition"]
        if "invalid_or_missing_year_range" in definition["issues"]:
            continue
        overlaps = []
        for other in records:
            d = other["definition"]
            if item is other or "invalid_or_missing_year_range" in d["issues"]:
                continue
            start = max(2000, definition["start_year"], d["start_year"])
            end = min(2026, definition["end_year"] or 2026, d["end_year"] or 2026)
            if start <= end:
                overlaps.append({"source_pointer": d["source_pointer"], "years": list(range(start, end + 1))})
        definition["overlapping_source_claims"] = overlaps
        if overlaps:
            definition["issues"].append("overlapping_source_year_ranges")
    return records


def records(root):
    counts = Counter()
    for path in sorted((root / "generations").glob("*/manifest.json")):
        meta = json.loads(path.read_text())
        counts[meta["status"]] += 1
        source = json.loads((root / "sources" / path.parent.name / "provenance.json").read_text())
        if meta["dataset"] != path.parent.name or meta["commit"] != source["commit"]:
            raise ValueError("Generation and metric snapshots disagree")
        if meta["status"] == "source_file_absent":
            continue
        payload = (path.parent / "generations.yaml").read_bytes()
        if hashlib.sha256(payload).hexdigest() != meta["sha256"]:
            raise ValueError("Generation snapshot integrity failure")
        for item in compile_claims(payload, meta):
            counts["generation_claims"] += 1
            for issue in item["definition"]["issues"]:
                counts[issue] += 1
            yield item
    catalog.save(root / "generation-summary.json", {"counts": dict(counts), "catalog_ready_added": 0,
                 "limits": "Attributed generation claims only. Year basis and US market are unverified; prose is not an engine/ECU fitment mapping. Overlaps may reflect parallel variants, regional years or source errors."})


def review_records():
    path = catalog.PACKAGE / "vehicle-context-reviews.json"
    payload = path.read_bytes()
    for review in json.loads(payload)["reviews"]:
        yield {"kind": "vehicle_applicability_review", "scope": review["dataset"], "key": review["id"],
               "definition": review, "vehicle_verified": False,
               "provenance": {"evidence_type": "manual_primary_source_fact_review", "url": review["source"]["url"],
                              "locator": review["source"]["locator"], "reviewed_at": review["reviewed_at"],
                              "review_file": path.name, "review_sha256": hashlib.sha256(payload).hexdigest(),
                              "reuse": "Independently summarized facts; no upstream prose, images or blanket article redistribution grant"}}


def context(root, dataset, year, limit=20):
    if type(year) is not int or not 2000 <= year <= 2026 or type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Invalid year or limit")
    if not isinstance(dataset, str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", dataset):
        raise ValueError("Invalid dataset")
    generations, configurations, reviews, profiles, monitor_references, calibration_references, reader_references = [], [], [], [], [], [], []
    reader_profiles = []
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? AND scope=? ORDER BY key", ("vehicle_generation_claim", dataset)):
            item = json.loads(raw)
            d = item["definition"]
            # A date candidate is only a source claim, never evidence of fitment.
            if "invalid_or_missing_year_range" not in d["issues"] and d["start_year"] <= year <= (d["end_year"] or 2026):
                generations.append(item)
        args = ("us_test_vehicle_configuration", dataset, str(year))
        where = "kind=? AND json_extract(definition,'$.definition.priority_dataset')=? AND json_extract(definition,'$.definition.source_fields.year')=?"
        count = db.execute("SELECT COUNT(*) FROM records WHERE " + where, args).fetchone()[0]
        for (raw,) in db.execute("SELECT definition FROM records WHERE " + where + " ORDER BY key LIMIT ?", (*args, limit)):
            configurations.append(json.loads(raw))
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? AND scope=? AND json_extract(definition,'$.definition.year')=? ORDER BY key", ("vehicle_applicability_review", dataset, year)):
            reviews.append(json.loads(raw))
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? AND scope=? AND json_extract(definition,'$.definition.year')=? ORDER BY key", ("vehicle_monitor_applicability", dataset, year)):
            monitor_references.append(json.loads(raw))
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind IN ('manufacturer_calibration_package_reference','manufacturer_calibration_transition_reference','manufacturer_reported_ecm_part_reference') AND scope=? AND EXISTS (SELECT 1 FROM json_each(records.definition,'$.definition.model_years') WHERE value=?) ORDER BY key", (dataset, year)):
            item = json.loads(raw)
            if item["kind"] != "manufacturer_calibration_package_reference" or not item["definition"]["explicit_Canada_only_source_specification"]:
                calibration_references.append(item)
        for raw, in db.execute("SELECT definition FROM records WHERE kind='reader_app_vehicle_scope_reference' AND json_extract(definition,'$.definition.vehicle_scope.dataset')=? AND EXISTS (SELECT 1 FROM json_each(records.definition,'$.definition.vehicle_scope.model_years') WHERE value=?) ORDER BY key", (dataset, year)):
            reader_references.append(json.loads(raw))
        for raw, in db.execute("SELECT definition FROM records WHERE kind='reader_profile_reference' AND json_extract(definition,'$.definition.priority_dataset')=? AND json_extract(definition,'$.definition.source_tested_year')=? ORDER BY key", (dataset, year)):
            reader_profiles.append(json.loads(raw))
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? ORDER BY key", ("ecu_fingerprint_platform",)):
            item = json.loads(raw)
            if any(d.get("exact_priority_label") == dataset and year in d["source_year_claims"] for d in item["definition"]["explicit_car_docs"]):
                profiles.append(item)
    replay = {"status": "not_built", "metric_candidates": None, "command_candidates": None}
    if (root / "read-plans.sqlite3").exists():
        with closing(sqlite3.connect((root / "read-plans.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
            metrics, commands = db.execute("SELECT COUNT(*),COUNT(DISTINCT command_id) FROM plans WHERE dataset=? AND year=?", (dataset, year)).fetchone()
            replay = {"status": "source_replayed_candidates_only", "metric_candidates": metrics, "command_candidates": commands}
    return _finish_context(dataset, year, generations, configurations, count, reviews, replay, limit, profiles, monitor_references, calibration_references, reader_references, reader_profiles)


def _finish_context(dataset, year, generations, configurations, count, reviews, replay, limit, profiles=None, monitor_references=None, calibration_references=None, reader_references=None, reader_profiles=None):
    generations = [dict(g) for g in generations]
    for generation in generations:
        generation["context_status"] = "unverified_date_candidate"
        for review in reviews:
            binding = review["definition"].get("contradicted_claim", {})
            if binding.get("sha256") == generation["provenance"].get("sha256") and binding.get("source_pointer") == generation["definition"]["source_pointer"]:
                generation["context_status"] = "contradicted_by_primary_US_model_year_source"
                generation["contradicting_review"] = review["key"]
    warnings = ["generation_year_basis_and_US_market_unverified", "engine_configuration_to_metric_and_ECU_binding_missing", "not_vehicle_verified"]
    if len(generations) > 1:
        warnings.append("multiple_generation_claims_match_year")
    if any(g["definition"]["open_ended"] for g in generations):
        warnings.append("open_generation_range_may_be_stale")
    if not generations:
        warnings.append("no_generation_date_candidate")
    if not count:
        warnings.append("no_exact_priority_label_in_EPA_snapshot")
    if any(g["context_status"] == "contradicted_by_primary_US_model_year_source" for g in generations):
        warnings.append("generation_claim_contradicted_by_primary_source")
    if any(r["definition"]["finding"] == "parallel_variants_require_identification" for r in reviews):
        warnings.append("parallel_variants_require_identification")
    if any(r["definition"]["finding"] == "logger_US_year_claim_conflicts_with_primary_model_year" for r in reviews):
        warnings.append("logger_US_year_claim_conflicts_with_primary_model_year")
    if any(r["definition"]["finding"] == "logger_US_year_claim_requires_primary_model_year_review" for r in reviews):
        warnings.append("logger_US_year_claim_requires_primary_model_year_review")
    if reader_references:
        warnings.append("reader_app_source_claim_is_not_US_ECU_metric_fitment")
        if any(r["definition"]["vehicle_scope"]["market"].startswith("unspecified") for r in reader_references):
            warnings.append("reader_app_vehicle_claim_market_unspecified")
    if reader_profiles:
        warnings.append("reader_profile_single_source_vehicle_is_not_nameplate_ECU_fitment")
    return {"dataset": dataset, "year": year, "generation_date_candidates": generations,
            "primary_source_reviews": reviews,
            "manufacturer_monitor_references": monitor_references or [],
            "manufacturer_calibration_references": calibration_references or [],
            "reader_app_vehicle_scope_references": reader_references or [],
            "reader_profile_references": reader_profiles or [],
            "ecu_fingerprint_platform_references": profiles or [],
            "us_test_configurations": configurations, "configuration_count": count,
            "configurations_truncated": count > limit, "replay": replay,
            "metric_configuration_binding": "not_established", "catalog_ready": False,
            "warnings": warnings,
            "limits": "Generation dates, EPA configurations and metric examples are separate source evidence. Their shared nameplate/year does not bind any metric to an engine, trim or ECU. Empty results are source/mapping gaps, not proof the vehicle did not exist."}


def build(root):
    """Materialize the same context for GarageAid, auditing gaps without counting fitment."""
    generations, configurations, reviews, profiles, replayed = defaultdict(list), defaultdict(list), defaultdict(list), defaultdict(list), {}
    monitor_references = defaultdict(list)
    calibration_references = defaultdict(list)
    reader_references = defaultdict(list)
    reader_profiles = defaultdict(list)
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind IN ('vehicle_generation_claim','us_test_vehicle_configuration','vehicle_applicability_review','ecu_fingerprint_platform','vehicle_monitor_applicability','manufacturer_calibration_package_reference','manufacturer_calibration_transition_reference','manufacturer_reported_ecm_part_reference','reader_app_vehicle_scope_reference','reader_profile_reference') ORDER BY key"):
            item = json.loads(raw)
            d = item["definition"]
            if item["kind"] == "vehicle_generation_claim":
                generations[d["dataset"]].append(item)
            elif item["kind"] == "us_test_vehicle_configuration":
                configurations[(d["priority_dataset"], int(d["source_fields"]["year"]))].append(item)
            elif item["kind"] == "vehicle_applicability_review":
                reviews[(d["dataset"], d["year"])].append(item)
            elif item["kind"] == "vehicle_monitor_applicability":
                monitor_references[(d["dataset"], d["year"])].append(item)
            elif item["kind"] == "manufacturer_calibration_package_reference":
                if d["priority_dataset"] and not d["explicit_Canada_only_source_specification"]:
                    for year in d["model_years"]:
                        calibration_references[(d["priority_dataset"], year)].append(item)
            elif item["kind"] in ("manufacturer_calibration_transition_reference", "manufacturer_reported_ecm_part_reference"):
                if d["priority_dataset"]:
                    for year in d["model_years"]:
                        calibration_references[(d["priority_dataset"], year)].append(item)
            elif item["kind"] == "reader_app_vehicle_scope_reference":
                for year in d["vehicle_scope"]["model_years"]:
                    reader_references[(d["vehicle_scope"]["dataset"], year)].append(item)
            elif item["kind"] == "reader_profile_reference":
                if d["priority_dataset"]:
                    reader_profiles[(d["priority_dataset"], d["source_tested_year"])].append(item)
            else:
                keys = {(doc["exact_priority_label"], y) for doc in d["explicit_car_docs"] if doc.get("exact_priority_label") for y in doc["source_year_claims"]}
                for key in keys:
                    profiles[key].append(item)
    with closing(sqlite3.connect((root / "read-plans.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for dataset, year, metrics, commands in db.execute("SELECT dataset,year,COUNT(*),COUNT(DISTINCT command_id) FROM plans GROUP BY dataset,year"):
            replayed[(dataset, year)] = (metrics, commands)
    hashes = {p: _file_sha256(root / p) for p in ("references.sqlite3", "read-plans.sqlite3")}
    counts, gaps = Counter(), []
    temporary = root / "vehicle-context.build.sqlite3"
    temporary.unlink(missing_ok=True)
    with closing(sqlite3.connect(temporary)) as db:
        db.executescript("CREATE TABLE contexts(dataset TEXT,year INTEGER,search_text TEXT,context TEXT,PRIMARY KEY(dataset,year));")
        for dataset in catalog.scope()["nameplates"]:
            for year in range(2000, 2027):
                key = dataset, year
                matches = [g for g in generations[dataset] if "invalid_or_missing_year_range" not in g["definition"]["issues"] and g["definition"]["start_year"] <= year <= (g["definition"]["end_year"] or 2026)]
                configs = configurations[key]
                metrics, commands = replayed.get(key, (0, 0))
                replay = {"status": "source_replayed_candidates_only", "metric_candidates": metrics, "command_candidates": commands}
                value = _finish_context(dataset, year, matches, configs[:100], len(configs), reviews[key], replay, 100, profiles[key], monitor_references[key], calibration_references[key], reader_references[key], reader_profiles[key])
                value["build_input_sha256"] = hashes
                encoded = json.dumps(value, ensure_ascii=False)
                db.execute("INSERT INTO contexts VALUES(?,?,?,?)", (dataset, year, encoded, encoded))
                counts["priority_nameplate_year_contexts"] += 1
                counts["contexts_with_source_firmware_platform_reference"] += any(p["definition"]["firmware_entries"] for p in profiles[key])
                counts["contexts_with_manufacturer_monitor_reference"] += bool(monitor_references[key])
                counts["contexts_with_manufacturer_calibration_reference"] += bool(calibration_references[key])
                counts["contexts_with_reader_app_vehicle_scope_reference"] += bool(reader_references[key])
                counts["contexts_with_reader_profile_source_tested_vehicle_reference"] += bool(reader_profiles[key])
                if configs:
                    counts["EPA_listed_nameplate_years"] += 1
                    counts["EPA_listed_years_with_replayed_candidates"] += bool(metrics)
                    counts["EPA_listed_years_without_generation_date_candidate"] += not bool(matches)
                    counts["EPA_listed_years_with_multiple_generation_date_candidates"] += len(matches) > 1
                    counts["EPA_listed_years_with_primary_generation_contradiction"] += "generation_claim_contradicted_by_primary_source" in value["warnings"]
                    if not metrics:
                        gaps.append({"dataset": dataset, "year": year, "EPA_configuration_count": len(configs),
                                     "generation_date_candidate_count": len(matches), "replayed_metric_candidates": 0})
        db.commit()
    os.replace(temporary, root / "vehicle-context.sqlite3")
    summary = {"counts": dict(counts), "build_input_sha256": hashes,
               "older_US_source_gaps_first": sorted(gaps, key=lambda g: (g["year"] > 2007, g["year"], -g["EPA_configuration_count"], g["dataset"])),
               "metric_configuration_bindings_established": 0, "catalog_ready_added": 0,
               "limits": "This audit joins source evidence by nameplate/year for inspection only. It does not establish which engine or ECU produced an upstream metric example, nor catalog readiness."}
    catalog.save(root / "applicability-audit.json", summary)
    return {k: v for k, v in summary.items() if k != "older_US_source_gaps_first"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("fetch")
    sub.add_parser("build")
    query = sub.add_parser("context")
    query.add_argument("dataset")
    query.add_argument("year", type=int)
    args = parser.parse_args()
    if args.command == "fetch":
        names = [p.parent.name for p in sorted((args.root / "sources").glob("*/provenance.json")) if p.parent.name in catalog.scope()["nameplates"]]
        def fetch_result(name):
            try:
                return fetch_one(args.root, name)
            except (OSError, ValueError, KeyError) as error:
                return {"dataset": name, "status": "fetch_failed", "error": str(error)}
        with ThreadPoolExecutor(max_workers=8) as pool:
            result = list(pool.map(fetch_result, names))
        catalog.save(args.root / "generation-fetch-results.json", result)
        print(json.dumps(dict(Counter(r["status"] for r in result))))
    elif args.command == "build":
        print(json.dumps(build(args.root), indent=2))
    else:
        print(json.dumps(context(args.root, args.dataset, args.year), indent=2))


if __name__ == "__main__":
    main()
