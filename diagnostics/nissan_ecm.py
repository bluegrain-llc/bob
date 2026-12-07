"""Exact historical reported-ECM-part-number references; no programming."""
import argparse
from contextlib import closing
import hashlib
import json
from pathlib import Path
import re
import sqlite3

from . import catalog

REVIEWS = catalog.PACKAGE / "nissan-ecm-reviews.json"
FOLDER = "manufacturer-references/nissan-r0606"
KIND = "manufacturer_reported_ecm_part_reference"
DATASETS = ("Nissan-Altima", "Nissan-Sentra")
LIMITS = ("Historical CONSULT-II reported ECM part numbers, current in the 2006 table only. "
          "These are not automatically hardware labels, Mode09 CALIDs, ROM ECUIDs or firmware file IDs. "
          "No updated target numbers are supplied by this reviewed table. Unknown IDs do not mean "
          "already updated or ineligible. Current official campaign/VIN and update verification is required; "
          "no live identity, metric applicability, repair diagnosis or programming support is established.")


def records(root):
    payload = REVIEWS.read_bytes()
    review = json.loads(payload)
    doc, policy = review["document"], review["later_policy_update"]
    if not any((root / FOLDER / item["file"]).exists() for item in (doc, policy)):
        return
    for evidence in (doc, policy):
        path = root / FOLDER / evidence["file"]
        if path.is_symlink() or not path.is_file() or path.stat().st_size > 2 * 1024 * 1024:
            raise ValueError("Nissan ECM evidence must be a bounded regular file")
        if hashlib.sha256(path.read_bytes()).hexdigest() != evidence["sha256"]:
            raise ValueError("Nissan ECM evidence integrity failure")
    seen = set()
    configs = review["configurations"]
    if len(configs) != 10:
        raise ValueError("Expected the ten reviewed Nissan Chart A rows")
    for index, row in enumerate(configs, 1):
        if (row["dataset"] not in DATASETS or row["model_years"] != [2003] or row["engine"] != "QR25DE"
                or row["source_row_one_based"] != index or row["transmission"] not in ("A/T", "M/T")):
            raise ValueError("Invalid reviewed Nissan configuration")
        ids = row["reported_ecm_part_numbers"]
        if not ids or any(not re.fullmatch(r"23710-[0-9A-Z]{5}", part) or part in seen for part in ids) or len(set(ids)) != len(ids):
            raise ValueError("Invalid or duplicate reviewed Nissan ECM part number")
        seen.update(ids)
        for field in ("ascd", "immobilizer"):
            if row[field] is not None and type(row[field]) is not bool:
                raise ValueError("Invalid reviewed equipment qualifier")
    if len(seen) != 54:
        raise ValueError("Expected 54 distinct reviewed Nissan reported ECM numbers")
    for index, row in enumerate(configs, 1):
        definition = {**row, "priority_dataset": row["dataset"], "market": doc["market"],
                      "module": doc["module"], "bulletin": doc["bulletin"], "campaign": doc["campaign"],
                      "identity_type": doc["identity_type"], "source_number_role": "current_in_historical_table",
                      "updated_target_part_numbers": [], "later_policy_update": policy,
                      "configuration_notes": review["configuration_notes"],
                      "metric_compatibility_established": False, "installed_ECU_identity_verified": False,
                      "update_eligibility_established": False, "programming_supported": False, "limits": LIMITS}
        yield {"kind": KIND, "scope": row["dataset"], "key": f"{doc['bulletin']}:{doc['revision_date']}:{index:02}",
               "definition": definition, "vehicle_verified": False,
               "provenance": {"url": doc["url"], "sha256": doc["sha256"], "revision_date": doc["revision_date"],
                              "table_page_one_based": doc["table_page_one_based"],
                              "applicability_page_one_based": doc["applicability_page_one_based"],
                              "review_file": REVIEWS.name, "review_sha256": hashlib.sha256(payload).hexdigest(),
                              "source_row_one_based_after_header": index,
                              "later_policy_evidence": {k: policy[k] for k in ("url", "sha256", "date", "page_one_based")},
                              "reuse": doc["reuse"]}}


def match(root, dataset, year, part_numbers, engine=None, transmission=None, gears=None, ascd=None, immobilizer=None):
    if dataset not in DATASETS or type(year) is not int or not 2000 <= year <= 2026:
        raise ValueError("Invalid Nissan dataset/year")
    if (not isinstance(part_numbers, list) or not 1 <= len(part_numbers) <= 64
            or any(not isinstance(v, str) or not re.fullmatch(r"[\x20-\x7E]{1,32}", v) for v in part_numbers)):
        raise ValueError("Expected 1..64 exact printable reported ECM part numbers from one ECU")
    if engine is not None and (not isinstance(engine, str) or not re.fullmatch(r"[\x20-\x7E]{1,32}", engine)):
        raise ValueError("Expected exact engine source text")
    if transmission is not None and transmission not in ("A/T", "M/T"):
        raise ValueError("Expected A/T or M/T")
    if gears is not None and (type(gears) is not int or not 1 <= gears <= 10):
        raise ValueError("Invalid gear count")
    if any(type(v) is not bool for v in (ascd, immobilizer) if v is not None):
        raise ValueError("Equipment qualifiers must be explicit booleans")
    candidates, conflicting, matched, rejected, scope_rows = [], [], set(), set(), 0
    supplied = {"engine": engine, "transmission": transmission, "gears": gears, "ascd": ascd, "immobilizer": immobilizer}
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for raw, in db.execute("SELECT definition FROM records WHERE kind=? AND scope=? ORDER BY key", (KIND, dataset)):
            row = json.loads(raw)
            d = row["definition"]
            if year not in d["model_years"]:
                continue
            scope_rows += 1
            observations = [{"index": i, "part_number": value} for i, value in enumerate(part_numbers)
                            if value in d["reported_ecm_part_numbers"]]
            if not observations:
                continue
            checks = {k: "unspecified_in_source" if d.get(k) is None else "matches_source" if d[k] == v else "conflicts_with_source"
                      for k, v in supplied.items() if v is not None}
            item = {"source": row, "matching_part_observations": observations, "configuration_checks": checks,
                    "source_unknown_qualifiers": [k for k in supplied if d.get(k) is None],
                    "supplied_source_unknown_qualifiers": [k for k, status in checks.items() if status == "unspecified_in_source"]}
            if "conflicts_with_source" in checks.values():
                conflicting.append(item)
                rejected.update(o["index"] for o in observations)
            else:
                candidates.append(item)
                matched.update(o["index"] for o in observations)
    return {"dataset": dataset, "year": year, "reviewed_scope_available": bool(scope_rows),
            "supplied_part_numbers": part_numbers, "candidates": candidates, "candidate_count": len(candidates),
            "conflicting_configuration_candidates": conflicting,
            "observations": [{"index": i, "part_number": v, "status": "matched_historical_reference" if i in matched else
                              "historical_part_match_with_configuration_conflict" if i in rejected else "not_found_in_reviewed_vehicle_scope"}
                             for i, v in enumerate(part_numbers)],
            "vehicle_verified": False, "installed_ECU_identity_verified": False,
            "metric_compatibility_established": False, "update_eligibility_established": False,
            "programming_supported": False, "compiled_reference_source_files_rechecked": False, "limits": LIMITS}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("command", choices=("fetch", "audit"))
    args = parser.parse_args()
    review = json.loads(REVIEWS.read_text())
    if args.command == "fetch":
        for doc in (review["document"], review["later_policy_update"]):
            path = args.root / FOLDER / doc["file"]
            if not path.exists():
                payload = catalog.download(doc["url"])
                if hashlib.sha256(payload).hexdigest() != doc["sha256"]:
                    raise ValueError("Nissan document changed; review before adopting")
                catalog.save(path, payload)
    rows = list(records(args.root))
    print(json.dumps({"reviewed_configuration_rows": len(rows),
                      "distinct_reported_ECM_part_numbers": len({p for row in rows for p in row["definition"]["reported_ecm_part_numbers"]}),
                      "catalog_ready_added": 0}, indent=2))


if __name__ == "__main__":
    main()
