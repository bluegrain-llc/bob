"""Audit current read-plan evidence and expose actionable model/year gaps.

Passing a source/replay gate does not establish engine/ECU fitment. This audit
does not turn missing configuration evidence into a numeric coverage score.
Only ``build`` writes derived indexes; querying is offline and read-only.
"""
import argparse
from collections import Counter, defaultdict
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3

from . import catalog, commands, decode, elm, expressions, ssm, supplemental_inventory, xgauge, year_filters

POLICY_PATH = catalog.PACKAGE / "catalog-readiness-policy.json"
POLICY = json.loads(POLICY_PATH.read_bytes())

LIMITS = ("Audited OBDb read-plan candidates only; Subaru SSM, GM VPW and other reference-only "
          "families are outside this audit's candidate denominator. Source snapshots are checked "
          "at build time; replay counts are compiled upstream examples, not re-executed or physical "
          "tests here. Engine/generation/ECU metric bindings and actual bus/adapter requirements "
          "remain unestablished. Physical validation is not required for data preparation; live evidence is separate. "
          "Prepared-data fractions do not establish complete model-wide metric coverage, health or programming eligibility.")


def sha(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while block := stream.read(1024 * 1024):
            digest.update(block)
    return digest.hexdigest()


class Sources:
    def __init__(self, root):
        self.root, self.cache, self.hashes = root, {}, {}

    def expected(self, definition):
        dataset, pointer = definition["dataset"], definition["pointer"]
        if not isinstance(dataset, str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", dataset):
            raise ValueError("Invalid formula dataset")
        match = re.fullmatch(r"/commands/(0|[1-9][0-9]*)/signals/(0|[1-9][0-9]*)", pointer)
        if match is None:
            raise ValueError("Invalid formula pointer")
        if dataset not in self.cache:
            folder = self.root / "sources" / dataset
            for name, limit in (("default.json", 32 * 1024 * 1024), ("LICENSE", 1024 * 1024), ("provenance.json", 1024 * 1024)):
                path = folder / name
                if folder.is_symlink() or path.is_symlink() or not path.is_file() or path.stat().st_size > limit:
                    raise ValueError("Missing or invalid bounded formula evidence")
                self.hashes[f"sources/{dataset}/{name}"] = sha(path)
            meta = json.loads((folder / "provenance.json").read_bytes())
            if (meta["dataset"] != dataset or meta["license"] != "CC-BY-SA-4.0"
                    or not re.fullmatch(r"[a-f0-9]{40}", meta["commit"])
                    or any(self.hashes[f"sources/{dataset}/{name}"] != meta["hashes"][name] for name in ("default.json", "LICENSE"))):
                raise ValueError("Formula source/license integrity failure")
            source = json.loads((folder / "default.json").read_bytes())
            self.cache[dataset] = meta, source
        meta, source = self.cache[dataset]
        try:
            expected = catalog.definition_record(meta, source, *map(int, match.groups()))
        except (IndexError, KeyError, TypeError) as error:
            raise ValueError("Unavailable source definition") from error
        if definition != expected:
            raise ValueError("Read plan disagrees with current pinned formula")
        return expected


def debug_scope(request, year):
    """Apply reviewed year predicates to debug scope, without asserting fitment."""
    result = {"status": "pass", "reason": "no_debug_scope", "filter_assessment": None}
    if "dbg" in request and type(request["dbg"]) is not bool:
        result.update(status="unknown", reason="malformed_debug_flag")
    elif request.get("dbg"):
        result.update(status="unknown", reason="explicit_debug_flag")
    elif "dbgfilter" in request:
        assessment = year_filters.evaluate(request["dbgfilter"], year)
        result["filter_assessment"] = assessment
        if assessment["status"] == "outside_source_year_claim":
            result["reason"] = "outside_source_debug_years"
        else:
            result.update(status="unknown", reason="inside_or_unresolved_source_debug_years")
    return result


def gates(plan, definition):
    """Check observed source gates; never infer a vehicle binding from a year."""
    result = {"source_integrity": "pass"}
    request = definition["request"]
    standard = definition["dataset"] == "SAEJ1979"
    if plan["signal_id"] != definition["signal"]["id"]:
        raise ValueError("Read plan signal disagrees with source")
    if not standard and commands.identity(request) != plan["command_id"]:
        raise ValueError("Read plan qualified command disagrees with source")
    address = commands.capture_addressing(plan["command_id"])
    command = request.get("cmd")
    if not isinstance(command, dict) or len(command) != 1 or next(k + v for k, v in command.items()) != address["request"]:
        raise ValueError("Read plan request disagrees with formula")
    if standard and (set(command) != {"01"} or len(address["request"]) != 4):
        raise ValueError("Unsupported standard formula service")
    expected_read = {"hex": address["request"], "transmit_id": address["transmit_id"], "receive_id": address["receive_id"]}
    for field in ("transmit_extension", "receive_extension"):
        if field in address:
            expected_read[field] = address[field]
    if "fc" in address["qualifiers"]:
        expected_read["force_flow_control"] = True
    if plan["read_request"] != expected_read:
        raise ValueError("Read plan address contract disagrees with command")
    result["decoder_format"] = "blocked" if decode.format_issue(definition["signal"]) else "pass"
    fmt = definition["signal"].get("fmt", {})
    result["quantity_metadata"] = "pass" if (isinstance(fmt.get("unit"), str) and fmt["unit"].strip() or
                                               isinstance(fmt.get("map"), dict) and bool(fmt["map"])) else "unknown"
    try:
        elm.request_bytes(address["request"])
        result["read_request_definition"] = "pass"
    except ValueError:
        result["read_request_definition"] = "blocked"

    result["source_review_flags"] = debug_scope(request, plan["year"])["status"]
    assessment = year_filters.evaluate(request.get("filter"), plan["year"])
    result["source_year_claim"] = "blocked" if assessment["blocked"] else "pass" if assessment["status"] == "within_source_year_claim" else "unknown"
    evidence = plan["evidence"]
    counts = [evidence[k] for k in ("passing_signal_examples", "nonnull_passing_examples")]
    if any(type(v) is not int or v < 0 for v in counts) or counts[1] > counts[0]:
        raise ValueError("Invalid compiled replay counts")
    result["nonnull_compiled_example"] = "pass" if counts[1] else "unknown"
    reports = evidence["support_reports"]
    if any(c.get("status") not in ("supported", "unsupported") for c in reports):
        raise ValueError("Invalid compiled support report")
    result["support_reports"] = ("blocked" if any(c["status"] == "unsupported" for c in reports)
                                 else "pass" if reports else "unknown")
    observed = evidence["observed_receive_ids"]
    if standard or address["receive_id"] is None or not observed:
        result["explicit_response_route"] = "unknown"
    else:
        result["explicit_response_route"] = "pass" if set(observed) == {address["receive_id"]} else "blocked"
    # The current acquisition path has stricter constraints than the command
    # parser. Keep session and outgoing-extension gaps even if an old plan did
    # not include them in its transport_gaps array.
    driver_gaps = list(plan["adapter"]["current_tcp_driver_transport_gaps"])
    if "transmit_extension" in address:
        driver_gaps.append("outgoing_extension")
    if any(k in request for k in ("din", "dout")):
        driver_gaps.append("diagnostic_session")
    result["implemented_acquisition"] = "blocked" if driver_gaps else "pass"
    # No current read-plan schema carries a reviewed configuration binding or
    # independent bus/adapter proof. Extra unrecognized fields cannot promote it.
    result["configuration_metric_binding"] = "unknown"
    result["vehicle_bus_adapter_evidence"] = "unknown"
    return result


def data_preparation(checked):
    """Source data readiness; actual hardware/vehicle validation is separate."""
    missing = [name for name in POLICY["required_candidate_gates"] if checked.get(name) != "pass"]
    missing += [name for name, rejected in POLICY["reject_candidate_gates"].items() if checked.get(name) in rejected]
    return {"ready_for_live_validation": not missing, "blocking_or_missing_data_gates": sorted(set(missing)),
            "year_basis": "explicit_source_year_claim" if checked.get("source_year_claim") == "pass" else
                          "recorded_year_nonnull_upstream_example" if checked.get("nonnull_compiled_example") == "pass" else "not_established",
            "physical_validation_required": False, "policy": POLICY["id"]}


def _fraction(numerator, denominator):
    return {"numerator": numerator, "denominator": denominator,
            "fraction": numerator / denominator if denominator else None}


def _observed_years(root, targets):
    path = root / "references.sqlite3"
    if not path.exists():
        return set()
    years = set()
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind='us_test_vehicle_configuration'"):
            row = json.loads(raw)["definition"]
            dataset, year = row.get("priority_dataset"), row.get("source_fields", {}).get("year")
            if dataset in targets and isinstance(year, str) and re.fullmatch(r"20[0-9]{2}", year) and 2000 <= int(year) <= 2026:
                years.add((dataset, int(year)))
    return years


def build(root):
    if json.loads(POLICY_PATH.read_bytes()) != POLICY:
        raise ValueError("Readiness policy changed; reload the module before building")
    configuration = catalog.scope()
    targets = configuration["nameplates"]
    start, end = configuration["model_year_from"], configuration["model_year_through"]
    inputs = {"read-plans.sqlite3": sha(root / "read-plans.sqlite3"),
              "scope.json": sha(catalog.PACKAGE / "scope.json"),
              "readiness.py": sha(Path(__file__)), "year_filters.py": sha(Path(year_filters.__file__)),
              "elm.py": sha(Path(elm.__file__)), "commands.py": sha(Path(commands.__file__)),
              "decode.py": sha(Path(decode.__file__)),
              "supplemental_inventory.py": sha(Path(supplemental_inventory.__file__)),
              "xgauge.py": sha(Path(xgauge.__file__)),
              "xgauge-reviews.json": sha(catalog.PACKAGE / "xgauge-reviews.json"),
              "ssm.py": sha(Path(ssm.__file__)), "expressions.py": sha(Path(expressions.__file__)),
              "catalog-readiness-policy.json": sha(POLICY_PATH)}
    if (root / "references.sqlite3").exists():
        inputs["references.sqlite3"] = sha(root / "references.sqlite3")
    observed_years = _observed_years(root, targets)
    supplemental_years, supplemental_summary = supplemental_inventory.collect(root, targets)
    source = Sources(root)
    grouped = defaultdict(lambda: {"candidates": 0, "gates": defaultdict(Counter), "examples": [], "blocked_examples": [], "prepared_data_candidates": 0, "prepared_enhanced_candidates": 0})
    totals, all_gates, outside, year_assessments = Counter(), defaultdict(Counter), Counter(), Counter()
    prepared_years, enhanced_years = set(), set()
    with closing(sqlite3.connect((root / "read-plans.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for dataset, year, signal, cid, raw in db.execute("SELECT dataset,year,signal_id,command_id,plan FROM plans ORDER BY dataset,year,signal_id,command_id"):
            plan = json.loads(raw)
            if (plan["dataset"], plan["year"], plan["signal_id"], plan["command_id"]) != (dataset, year, signal, cid) or type(year) is not int or not start <= year <= end:
                raise ValueError("Plan row and payload scope disagree")
            expected = source.expected(plan["definition"])
            checked = gates(plan, expected)
            totals["all_read_plan_candidates_checked"] += 1
            if dataset not in targets:
                outside[dataset] += 1
                continue
            row = grouped[(dataset, year)]
            row["candidates"] += 1
            preparation = data_preparation(checked)
            if preparation["ready_for_live_validation"]:
                row["prepared_data_candidates"] += 1
                totals["prepared_data_candidates"] += 1
                prepared_years.add((dataset, year))
                if expected["dataset"] != "SAEJ1979":
                    row["prepared_enhanced_candidates"] += 1
                    totals["prepared_enhanced_candidates"] += 1
                    enhanced_years.add((dataset, year))
            totals["priority_read_plan_candidates_checked"] += 1
            year_assessment = year_filters.evaluate(expected["request"].get("filter"), year)["status"]
            year_assessments[year_assessment] += 1
            for gate, status in checked.items():
                row["gates"][gate][status] += 1
                all_gates[gate][status] += 1
            sample = {"signal_id": signal, "command_id": cid, "formula_dataset": expected["dataset"],
                      "definition_pointer": expected["pointer"], "source_sha256": expected["source_sha256"],
                      "source_year_filter": expected["request"].get("filter"),
                      "source_debug_assessment": debug_scope(expected["request"], year),
                      "source_year_assessment": year_assessment, "gates": checked, "data_preparation": preparation}
            slot = row["blocked_examples"] if "blocked" in checked.values() else row["examples"]
            if len(slot) < 2:
                slot.append(sample)
    inputs.update(source.hashes)
    for filename, digest in source.hashes.items():
        if sha(root / filename) != digest:
            raise ValueError("Source evidence changed during audit")
    for name, digest in inputs.items():
        if name.startswith("sources/"):
            continue
        path = root / name if name.endswith(".sqlite3") else catalog.PACKAGE / name
        if sha(path) != digest:
            raise ValueError("Readiness input changed during audit: " + name)
    database, temporary = root / "readiness.sqlite3", root / "readiness.build.sqlite3"
    temporary.unlink(missing_ok=True)
    with closing(sqlite3.connect(temporary)) as db:
        db.execute("CREATE TABLE readiness(dataset TEXT,year INTEGER,search_text TEXT,audit TEXT,PRIMARY KEY(dataset,year))")
        for dataset in targets:
            for year in range(start, end + 1):
                row = grouped.get((dataset, year), {"candidates": 0, "gates": {}, "examples": [], "blocked_examples": [], "prepared_data_candidates": 0, "prepared_enhanced_candidates": 0})
                value = {"dataset": dataset, "year": year, "status": "configuration_readiness_not_established",
                         "candidate_count": row["candidates"], "gate_counts": row["gates"],
                         "candidate_examples": row["examples"], "blocked_candidate_examples": row["blocked_examples"],
                         "catalog_ready": None, "vehicle_verified": False,
                         "additional_source_definitions": list(supplemental_years.get((dataset, year), {}).values()),
                         "data_preparation": {"ready_for_live_validation": row["prepared_data_candidates"] > 0,
                                              "prepared_candidate_count": row["prepared_data_candidates"],
                                              "prepared_enhanced_candidate_count": row["prepared_enhanced_candidates"],
                                              "physical_validation_required": False, "policy": POLICY["id"],
                                              "scope": "At least one prepared definition, not complete model/year coverage"},
                         "live_validation": {"required_for_catalog_data_readiness": False, "status": "not_assessed_here"},
                         "coverage_strategy": configuration.get("coverage_strategy"),
                         "remaining": ["reviewed generation/engine/ECU-to-metric binding", "vehicle bus and adapter requirements"],
                         "year_filter_policy": year_filters.POLICY, "year_filter_basis": year_filters.provenance(),
                         "limits": LIMITS, "build_inputs": {k: v for k, v in inputs.items() if not k.startswith("sources/")}}
                if not row["candidates"]:
                    value["remaining"].insert(0, "no compiled OBDb source-replayed metric candidate for this nameplate/year")
                text = json.dumps(value, ensure_ascii=False)
                db.execute("INSERT INTO readiness VALUES(?,?,?,?)", (dataset, year, text, text))
        db.commit()
    os.replace(temporary, database)
    report = {"status": "partial_evidence_audit_configuration_readiness_unestablished", "counts": dict(totals),
              "priority_nameplate_years_with_candidates": len(grouped),
              "priority_nameplate_years_audited": len(targets) * (end - start + 1),
              "gate_counts": all_gates, "nonpriority_datasets_checked": outside,
              "source_year_assessments": year_assessments,
              "year_filter_policy": year_filters.POLICY, "year_filter_basis": year_filters.provenance(),
              "formula_datasets_checked": len(source.cache), "input_sha256": inputs,
              "catalog_ready": {"numerator": None, "denominator": len(targets), "fraction": None,
                                "status": "not_established", "reason": "No complete configuration-level target audit; source gates are measured separately"},
              "coverage_strategy": configuration.get("coverage_strategy"), "limits": LIMITS}
    report["data_preparation_policy"] = POLICY
    report["additional_source_inventory"] = supplemental_summary
    report["data_preparation"] = {
        "imported_candidate_data_ready": _fraction(totals["prepared_data_candidates"], totals["priority_read_plan_candidates_checked"]),
        "fixed_scope_year_slots_with_prepared_data": _fraction(len(prepared_years), len(targets) * (end - start + 1)),
        "fixed_scope_year_slots_with_prepared_enhanced_data": _fraction(len(enhanced_years), len(targets) * (end - start + 1)),
        "EPA_listed_years_with_prepared_data": _fraction(len(observed_years & prepared_years), len(observed_years)),
        "EPA_listed_years_with_prepared_enhanced_data": _fraction(len(observed_years & enhanced_years), len(observed_years)),
        "EPA_listed_2000_2007_years_with_prepared_data": _fraction(
            sum(year <= 2007 for _, year in observed_years & prepared_years), sum(year <= 2007 for _, year in observed_years)),
        "physical_validation_required": False, "complete_target_coverage_established": False, "limits": POLICY["coverage_limits"]}
    catalog.save(root / "readiness-summary.json", report)
    coverage_path = root / "coverage.json"
    if coverage_path.is_file():
        coverage = json.loads(coverage_path.read_text())
        coverage["scope"] = configuration
        coverage["catalog_ready"] = report["catalog_ready"]
        coverage["readiness_audit"] = {k: report[k] for k in ("status", "counts", "priority_nameplate_years_with_candidates", "gate_counts", "data_preparation", "data_preparation_policy", "additional_source_inventory", "limits")}
        catalog.save(coverage_path, coverage)
    return {k: v for k, v in report.items() if k != "input_sha256"}


def query(root, dataset, year):
    if dataset not in catalog.scope()["nameplates"] or type(year) is not int or not 2000 <= year <= 2026:
        raise ValueError("Expected a priority dataset and model year 2000..2026")
    with closing(sqlite3.connect((root / "readiness.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        row = db.execute("SELECT audit FROM readiness WHERE dataset=? AND year=?", (dataset, year)).fetchone()
    return json.loads(row[0]) if row else None


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("build")
    find = sub.add_parser("query")
    find.add_argument("dataset")
    find.add_argument("year", type=int)
    args = parser.parse_args()
    print(json.dumps(build(args.root) if args.command == "build" else query(args.root, args.dataset, args.year), indent=2))
