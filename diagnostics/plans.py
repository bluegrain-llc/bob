"""Compile source-backed vehicle-year metric read plans, without connecting.

Passing upstream examples establish a candidate for the recorded configuration.
They do not identify every engine/trim, CAN bitrate, ECU software or healthy range.
"""
import argparse
from collections import Counter, defaultdict
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import sqlite3

from . import catalog, commands, fixtures, year_filters


def support_reports(root):
    """Retain both positive and negative reports, without smoothing conflicts."""
    claims = defaultdict(list)
    for path in sorted((root / "fixtures").glob("*/manifest.json")):
        manifest = json.loads(path.read_text())
        for name, digest in manifest["hashes"].items():
            if not name.endswith("/command_support.yaml"):
                continue
            payload = (path.parent / name).read_bytes()
            if hashlib.sha256(payload).hexdigest() != digest:
                raise ValueError("Support report integrity failure: " + name)
            report = fixtures.load_yaml(payload)
            year = int(PurePosixPath(name).parts[2])
            if str(report.get("model_year")) != str(year):
                raise ValueError("Support report year disagrees with its path")
            for status in ("supported", "unsupported"):
                for ecu, entries in report.get(status + "_commands_by_ecu", {}).items():
                    for entry in entries:
                        command_id, _, signals = entry.partition(":")
                        claims[(manifest["dataset"], year, command_id)].append({
                            "status": status, "source_ecu": ecu, "signal_ids": signals.split(",") if signals else [],
                            "source_url": f"https://github.com/OBDb/{manifest['dataset']}/blob/{manifest['commit']}/{name}",
                            "source_sha256": digest, "license": manifest["license"]})
    return claims


def build(root):
    definitions = {}
    with closing(sqlite3.connect((root / "catalog.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM definitions"):
            item = json.loads(raw)
            definitions[(item["dataset"], item["pointer"])] = item
    claims = support_reports(root)
    candidates, command_counts = {}, defaultdict(Counter)
    missing_bindings = 0
    with closing(sqlite3.connect((root / "fixture-evidence.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for dataset, year, cid, status, count in db.execute("SELECT dataset,year,command_id,status,COUNT(*) FROM evidence GROUP BY dataset,year,command_id,status"):
            command_counts[(dataset, year, cid)][status] = count
        for (raw,) in db.execute("SELECT evidence FROM evidence WHERE status IN ('matched','unmatched')"):
            example = json.loads(raw)
            for result in example["results"]:
                if result["status"] != "matched_source_expected":
                    continue
                for pointer in result["matching_definition_pointers"]:
                    dataset = result["formula_dataset"]
                    definition = definitions.get((dataset, pointer))
                    if definition is None:
                        missing_bindings += 1
                        continue
                    # Bind the exact snapshot and qualified command, never only
                    # a pointer whose meaning may have changed after a rebuild.
                    provenance = definition["provenance"]
                    if dataset != "SAEJ1979" and f"/blob/{provenance['commit']}/" not in example["source_url"]:
                        raise ValueError("Fixture and formula snapshots disagree")
                    if not any(attempt.get("definition_pointer") == pointer
                               and attempt.get("definition_sha256") == fixtures.definition_digest(definition)
                               for attempt in result["decoded_attempts"]):
                        raise ValueError("Replay formula snapshot missing or changed; rerun fixture audit")
                    key = (example["dataset"], example["year"], example["command_id"], dataset, pointer)
                    if key not in candidates:
                        addressing = commands.capture_addressing(example["command_id"])
                        if not addressing["standard"] and commands.identity(definition["request"]) != example["command_id"]:
                            raise ValueError("Replayed definition has a different qualified command")
                        candidates[key] = {"definition": definition, "addressing": addressing, "passing": 0, "nonnull": 0, "sources": {}, "observed_receive_ids": set()}
                    candidate = candidates[key]
                    candidate["passing"] += 1
                    candidate["nonnull"] += any(v.get("definition_pointer") == pointer and v.get("value") is not None for v in result["decoded_attempts"])
                    if example.get("matched_response_ecu") is not None:
                        candidate["observed_receive_ids"].add(example["matched_response_ecu"])
                    if len(candidate["sources"]) < 3:
                        candidate["sources"][example["source_url"]] = {k: example[k] for k in ("source_url", "source_sha256", "license", "case_index")}
    database = root / "read-plans.sqlite3"
    temporary = root / "read-plans.build.sqlite3"
    temporary.unlink(missing_ok=True)
    totals, years, names, year_statuses = Counter(), defaultdict(set), set(), Counter()
    filter_implementation_sha256 = hashlib.sha256(Path(year_filters.__file__).read_bytes()).hexdigest()
    with closing(sqlite3.connect(temporary)) as db:
        db.executescript("CREATE TABLE plans(dataset TEXT,year INTEGER,signal_id TEXT,command_id TEXT,search_text TEXT,plan TEXT); CREATE INDEX plan_lookup ON plans(dataset,year,signal_id);")
        for (vehicle, year, cid, formula_dataset, pointer), item in sorted(candidates.items()):
            definition, address = item["definition"], item["addressing"]
            signal, request = definition["signal"], definition["request"]
            reports = list(claims.get((vehicle, year, cid), []))
            if address["standard"] and cid != address["request"]:
                reports += claims.get((vehicle, year, address["request"]), [])
            warnings = ["engine_trim_and_ecu_software_unknown", "bus_bitrate_not_established_by_capture", "not_physically_verified_here"]
            if request.get("dbg"):
                warnings.append("source_debug_command")
            if "dbgfilter" in request:
                warnings.append("source_debug_filter_present")
            year_assessment = year_filters.compact(request.get("filter"), year)
            year_statuses[year_assessment["status"]] += 1
            if year_assessment["blocked"]:
                warnings.append(year_assessment["status"])
            elif year_assessment["status"] == "source_year_unspecified":
                warnings.append("source_year_applicability_unspecified")
            if any(c["status"] == "unsupported" for c in reports):
                warnings.append("upstream_unsupported_report_for_this_year")
            case_counts = dict(command_counts[(vehicle, year, cid)])
            if case_counts.get("unmatched") or case_counts.get("capture_parse_error") or case_counts.get("response_not_uniquely_decodable"):
                warnings.append("some_command_examples_did_not_replay_cleanly")
            if not item["nonnull"]:
                warnings.append("only_null_or_unattributed_examples")
            qualifiers = address["qualifiers"]
            transport_gaps = []
            if "t" in qualifiers:
                transport_gaps.append("source_specific_adapter_timeout")
            if address["request"].startswith(("21", "22")) and address["receive_id"] is None:
                transport_gaps.append("explicit_enhanced_receive_id_missing")
            read_request = {"hex": address["request"], "transmit_id": address["transmit_id"], "receive_id": address["receive_id"]}
            for field in ("transmit_extension", "receive_extension"):
                if field in address:
                    read_request[field] = address[field]
            if "fc" in qualifiers:
                read_request["force_flow_control"] = True
            plan = {"dataset": vehicle, "year": year, "signal_id": signal["id"], "name": signal.get("name"),
                    "command_id": cid, "status": "source_replayed_candidate", "definition": definition,
                    "read_request": read_request,
                    "adapter": {"bus": "classic_CAN", "identifier_bits": 29 if address["protocol"] == 7 else 11,
                                "bitrate": None, "generic_elm_may_work": True,
                                "current_tcp_driver_transport_gaps": transport_gaps,
                                "physical_adapter_verified": False},
                    "evidence": {"passing_signal_examples": item["passing"], "nonnull_passing_examples": item["nonnull"],
                                 "observed_receive_ids": sorted(item["observed_receive_ids"]),
                                 "command_case_counts": case_counts, "fixture_sources": list(item["sources"].values()), "support_reports": reports},
                    "source_year_assessment": year_assessment,
                    "source_debug_year_assessment": year_filters.compact(request["dbgfilter"], year) if "dbgfilter" in request else None,
                    "year_filter_semantics_reference": {"kind": "obdb_year_filter_semantics_reference", "key": year_filters.POLICY,
                                                        "implementation_sha256": filter_implementation_sha256},
                    "warnings": warnings, "healthy_reference": None, "auto_execute": False,
                    "applicability": "Recorded source examples only; no inference to other engines, trims, ECU software or years"}
            search = " ".join(str(signal.get(k, "")) for k in ("id", "name", "path", "description", "suggestedMetric"))
            db.execute("INSERT INTO plans VALUES(?,?,?,?,?,?)", (vehicle, year, signal["id"], cid, search, json.dumps(plan)))
            totals["metric_year_candidates"] += 1
            if formula_dataset == "SAEJ1979":
                totals["standard_metric_year_candidates"] += 1
            else:
                totals["enhanced_metric_year_candidates"] += 1
            if item["nonnull"]:
                totals["candidates_with_nonnull_examples"] += 1
            if transport_gaps:
                totals["candidates_requiring_driver_changes"] += 1
            names.add(vehicle)
            years[vehicle].add(year)
        db.commit()
    os.replace(temporary, database)
    summary = {"counts": dict(totals), "nameplates": len(names), "nameplate_years": sum(len(v) for v in years.values()),
               "years_by_nameplate": {k: sorted(v) for k, v in sorted(years.items())},
               "support_report_claims": sum(len(v) for v in claims.values()), "missing_definition_bindings": missing_bindings,
               "source_year_assessments": dict(year_statuses), "year_filter_policy": year_filters.POLICY,
               "year_filter_basis": year_filters.provenance(), "year_filter_implementation_sha256": filter_implementation_sha256,
               "catalog_ready": False, "vehicle_verified": 0,
               "remaining": ["engine/generation/ECU-software applicability", "actual bus/interface requirements", "unsupported transports and mismatches", "deployed backend catalog configuration", "physical validation"],
               "limits": "Candidate counts and example years do not establish nameplate-wide catalog readiness or healthy limits"}
    catalog.save(root / "read-plan-summary.json", summary)
    return {k: v for k, v in summary.items() if k != "years_by_nameplate"}


def search(root, dataset, year, query="", limit=20):
    if type(year) is not int or not 2000 <= year <= 2026 or type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Invalid year or limit")
    clauses, values = ["dataset=?", "year=?"], [dataset, year]
    for word in query.split():
        clauses.append("search_text LIKE ? ESCAPE '\\'")
        values.append("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
    with closing(sqlite3.connect((root / "read-plans.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        return [json.loads(row[0]) for row in db.execute("SELECT plan FROM plans WHERE " + " AND ".join(clauses) + " ORDER BY signal_id,command_id LIMIT ?", (*values, limit))]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("build")
    find = sub.add_parser("search")
    find.add_argument("dataset")
    find.add_argument("year", type=int)
    find.add_argument("query", nargs="?", default="")
    args = parser.parse_args()
    print(json.dumps(build(args.root) if args.command == "build" else search(args.root, args.dataset, args.year, args.query), indent=2))


if __name__ == "__main__":
    main()
