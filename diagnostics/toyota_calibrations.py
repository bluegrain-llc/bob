"""Exact historical Toyota calibration transitions, never update execution."""
import argparse
from contextlib import closing
import hashlib
import json
from pathlib import Path
import re
import sqlite3

from . import catalog

REVIEWS = catalog.PACKAGE / "toyota-calibration-reviews.json"
FOLDER = "manufacturer-references/toyota-calibrations"
KIND = "manufacturer_calibration_transition_reference"
DATASETS = ("Toyota-Avalon", "Toyota-Camry", "Toyota-Sienna", "Toyota-Venza")


def records(root):
    payload = REVIEWS.read_bytes()
    review = json.loads(payload)
    doc = review["document"]
    pdf = root / FOLDER / doc["file"]
    if not pdf.exists():
        return
    if hashlib.sha256(pdf.read_bytes()).hexdigest() != doc["sha256"]:
        raise ValueError("Toyota calibration PDF integrity failure")
    for index, row in enumerate(review["configurations"], 1):
        if row["dataset"] not in DATASETS or not row["model_years"] or any(type(y) is not int or not 2000 <= y <= 2026 for y in row["model_years"]):
            raise ValueError("Invalid reviewed Toyota configuration")
        for field in ("previous_calibration_ids", "new_calibration_ids"):
            if not row[field] or any(not re.fullmatch(r"[0-9A-Z]{8}", value) for value in row[field]):
                raise ValueError("Invalid reviewed Toyota calibration identifiers")
        definition = {**row, "priority_dataset": row["dataset"] if row["dataset"] in catalog.scope()["nameplates"] else None,
                      "engine": doc["engine"], "module": doc["module"], "market": doc["market"],
                      "bulletin": doc["bulletin"], "revision": doc["revision"],
                      "target_DTCs": doc["target_DTCs"], "other_DTCs_disqualify_this_bulletin": doc["other_DTCs_disqualify_this_bulletin"],
                      "installed_software_identity_verified": False, "metric_compatibility_established": False,
                      "update_currentness_established": False, "programming_supported": False,
                      "limits": "Selected historical bulletin configuration and calibration identifiers only. New means new in this revision, not current/latest software. Matching one ID does not validate acquisition, hardware, other calibration components, VIN, update eligibility, metric support or a repair diagnosis."}
        yield {"kind": KIND, "scope": row["dataset"], "key": f"{doc['bulletin']}:{doc['revision']}:{index}",
               "definition": definition, "vehicle_verified": False,
               "provenance": {"url": doc["url"], "sha256": doc["sha256"], "revision_date": doc["revision_date"],
                              "table_page_one_based": doc["calibration_table_page"], "DTC_condition_page_one_based": doc["DTC_condition_page"],
                              "review_file": REVIEWS.name, "review_sha256": hashlib.sha256(payload).hexdigest(),
                              "source_row_one_based_after_header": index, "reuse": doc["reuse"]}}


def match(root, dataset, year, calibration_ids, engine=None, drivetrain=None, dtcs=None):
    if dataset not in DATASETS or type(year) is not int or not 2000 <= year <= 2026:
        raise ValueError("Invalid Toyota dataset/year")
    if (not isinstance(calibration_ids, list) or not 1 <= len(calibration_ids) <= 64
            or any(not isinstance(v, str) or not re.fullmatch(r"[\x20-\x7E]{1,16}", v) for v in calibration_ids)):
        raise ValueError("Expected 1..64 exact printable ASCII calibration IDs from one ECU; preserve case and padding spaces")
    if any(not isinstance(v, str) or not 1 <= len(v) <= 64 for v in (engine, drivetrain) if v is not None):
        raise ValueError("Expected exact engine/drivetrain source text")
    if dtcs is not None and (not isinstance(dtcs, list) or len(dtcs) > 1000 or any(not isinstance(c, str) or not re.fullmatch(r"[PCBU][0-3][0-9A-F]{3}", c) for c in dtcs)):
        raise ValueError("Expected exact SAE DTC identifiers")
    candidates = []
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? AND scope=? ORDER BY key", (KIND, dataset)):
            row = json.loads(raw)
            d = row["definition"]
            if year not in d["model_years"] or (engine is not None and engine != d["engine"]) or (drivetrain is not None and drivetrain != d["drivetrain"]):
                continue
            observations = [{"index": i, "calibration_id": value, "source_role": "previous" if value in d["previous_calibration_ids"] else "new_in_this_bulletin_revision"}
                            for i, value in enumerate(calibration_ids) if value in d["previous_calibration_ids"] or value in d["new_calibration_ids"]]
            if not observations:
                continue
            rule = ("not_evaluated" if dtcs is None else "not_met_other_DTCs_present" if set(dtcs) - set(d["target_DTCs"]) and d["other_DTCs_disqualify_this_bulletin"]
                    else "observed_DTC_rule_met" if set(dtcs) & set(d["target_DTCs"]) else "not_met_no_target_DTC")
            matched = {v["index"] for v in observations}
            candidates.append({"source": row, "matching_ID_observations": observations,
                               "unmatched_ID_observation_indices": [i for i in range(len(calibration_ids)) if i not in matched],
                               "DTC_rule_status": rule, "engine_filter_supplied": engine is not None,
                               "drivetrain_filter_supplied": drivetrain is not None})
    return {"dataset": dataset, "year": year, "candidates": candidates, "candidate_count": len(candidates),
            "supplied_calibration_ids": calibration_ids, "vehicle_verified": False, "installed_ECU_identity_verified": False,
            "update_eligibility_established": False, "metric_compatibility_established": False, "programming_supported": False,
            "limits": "Caller must associate IDs with one ECU and correctly identified vehicle. Exact comparison only, no integer/prefix/case/space normalization or inference from unknown IDs. A satisfied DTC rule is one bulletin condition, not an update recommendation. Old/new IDs and other ECU components must not be mixed into one invented software identity."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("command", choices=["fetch"])
    args = parser.parse_args()
    doc = json.loads(REVIEWS.read_text())["document"]
    path = args.root / FOLDER / doc["file"]
    if not path.exists():
        catalog.save(path, catalog.download(doc["url"]))
    print(json.dumps({"reviewed_configuration_records": len(list(records(args.root))), "catalog_ready_added": 0}, indent=2))


if __name__ == "__main__":
    main()
