"""Interpret pinned OBDb command/debug year filters without inferring fitment.

Independent implementation of the predicates documented by OBDb's tooling.
See NOTICE-OBDb-Year-Filters.txt for source versions, licenses and differences.
"""
import argparse
import hashlib
import json
from pathlib import Path

from . import catalog

POLICY = "obdb_year_filter_union_v1"
BASIS = [
    {"id": "obdb-vscode-tooling", "repository": "OBDb/vscode-obdb",
     "commit": "e009cf3bdfd6eb892c2a34a078643d7404e5acc8", "license": "Apache-2.0",
     "files": {"src/utils/debugFilterCalculator.ts": "a582a04707d57e156fa79d4a664fb2b57c9e95262ece46932cd4fcb47ef5d1e0",
               "src/utils/filterOptimizer.ts": "c4eda256c492189681de00635eeb12da42568029a625aec341eecf290920184d",
               "LICENSE": "0d542e0c8804e39aa7f37eb00da5a762149dc682d7829451287e11b938e94594"}},
    {"id": "obdb-signal-schema", "repository": "OBDb/.schemas",
     "commit": "bb631ab0d14170101ae6d2c2711a8a5b513a3b87", "license": "CC-BY-SA-4.0",
     "files": {"signals.json": "6918f176e1a59fe35aad89d2963264546b8acc63c34b66abe01a086a6c976c5b",
               "LICENSE": "8cb7fbf0c30ba8728f4d6d276238b43554f41f8b435e23141a54f58560f5844c"}},
]
LIMITS = ("Source filter membership only. OBDb's optimizer can include uncertain years; "
          "matching is not independently verified support, US engine/ECU fitment, a healthy "
          "range or programming eligibility. Missing restrictions remain unspecified here.")


def provenance():
    return [{"id": b["id"], "commit": b["commit"], "license": b["license"],
             "url": f"https://github.com/{b['repository']}/blob/{b['commit']}/" + next(iter(b["files"])),
             "sha256": next(iter(b["files"].values()))} for b in BASIS]


def evaluate(value, year):
    if type(year) is not int or not 0 <= year <= 9999:
        raise ValueError("Expected an integer year 0..9999")
    result = {"year": year, "source_filter": value, "policy": POLICY,
              "status": "source_year_filter_requires_review", "blocked": True,
              "predicate_allows_year": None, "matching_components": [],
              "range_mode": None, "vehicle_fitment_verified": False,
              "provenance": provenance(), "limits": LIMITS}
    if value is None:
        result.update(status="source_year_unspecified", blocked=False, predicate_allows_year=True)
        return result
    if not isinstance(value, dict) or set(value) - {"from", "to", "years"}:
        return result
    if any(type(v) is not int or not 0 <= v <= 9999 for k, v in value.items() if k in ("from", "to")):
        return result
    years = value.get("years", [])
    if (not isinstance(years, list) or len(years) > 4096
            or any(type(y) is not int or not 0 <= y <= 9999 for y in years)
            or len(set(years)) != len(years)):
        return result
    start, end = value.get("from"), value.get("to")
    matches = []
    if year in years:
        matches.append("explicit_year")
    if start is not None and end is not None:
        result["range_mode"] = "closed_range" if start <= end else "outside_gap_union"
        in_range = (start <= year <= end) if start <= end else (year <= end or year >= start)
        if in_range:
            matches.append("range")
    elif start is not None:
        result["range_mode"] = "lower_bound"
        if year >= start:
            matches.append("from")
    elif end is not None:
        result["range_mode"] = "upper_bound"
        if year <= end:
            matches.append("to")
    if start is None and end is None and not years:
        result.update(status="source_year_unspecified", blocked=False, predicate_allows_year=True)
        return result
    allowed = bool(matches)
    result.update(status="within_source_year_claim" if allowed else "outside_source_year_claim",
                  blocked=not allowed, predicate_allows_year=allowed, matching_components=matches)
    return result


def records(root):
    """One independently summarized reference; no metric/database duplication."""
    folders = [root / "references" / b["repository"].replace("/", "--") for b in BASIS]
    if not any(p.exists() for p in folders):
        return
    evidence = []
    for basis, folder in zip(BASIS, folders):
        for name, digest in basis["files"].items():
            path = folder / name
            if folder.is_symlink() or path.is_symlink() or not path.is_file() or path.stat().st_size > 2 * 1024 * 1024:
                raise ValueError("Missing or invalid bounded year-filter evidence")
            if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
                raise ValueError("Year-filter evidence integrity failure")
            evidence.append({"url": f"https://github.com/{basis['repository']}/blob/{basis['commit']}/{name}",
                             "sha256": digest, "license": basis["license"]})
    yield {"kind": "obdb_year_filter_semantics_reference", "scope": "OBDb", "key": POLICY,
           "definition": {"policy": POLICY, "facts": {
               "boundaries": "Inclusive lower/upper bounds; equal bounds select that single year",
               "ordered_bounds": "from <= to defines a closed interval",
               "inverted_bounds": "from > to selects year <= to OR year >= from",
               "year_list": "An explicit list is unioned with the range or one-sided bound",
               "empty_filter": "Upstream imposes no restriction; this catalog reports year applicability as unspecified",
               "debug_filter": "Same predicate, different purpose; membership marks source debug scope, not proven fitment",
               "optimizer": "Can include years with uncertain support, not only positively supported years"},
               "local_input_constraints": "Strict integer years 0..9999; at most 4096 distinct list entries; null bounds, unknown fields and malformed values stay unreviewed",
               "limits": LIMITS, "metric_rows_added": 0},
           "provenance": {"evidence": evidence, "implementation": "Independent predicate; upstream code is not executed by runtime tools"},
           "vehicle_verified": False}
    yield from validation_records(root)


def validation_records(root):
    """Retain malformed source fields without guessing a replacement year."""
    for path in sorted((root / "sources").glob("*/provenance.json")):
        folder = path.parent
        if folder.is_symlink() or path.is_symlink() or path.stat().st_size > 1024 * 1024:
            raise ValueError("Invalid year-filter source metadata")
        meta = json.loads(path.read_bytes())
        for name, limit in (("default.json", 32 * 1024 * 1024), ("LICENSE", 1024 * 1024)):
            source = folder / name
            if source.is_symlink() or not source.is_file() or source.stat().st_size > limit:
                raise ValueError("Invalid year-filter source evidence")
            if hashlib.sha256(source.read_bytes()).hexdigest() != meta["hashes"][name]:
                raise ValueError("Year-filter source snapshot integrity failure")
        for ci, request in enumerate(json.loads((folder / "default.json").read_bytes())["commands"]):
            for field in ("filter", "dbgfilter"):
                if field not in request:
                    continue
                check = evaluate(request[field], 2000)
                if check["status"] != "source_year_filter_requires_review":
                    continue
                pointer = f"/commands/{ci}/{field}"
                yield {"kind": "obdb_year_filter_validation_issue", "scope": meta["dataset"],
                       "key": meta["dataset"] + ":" + pointer,
                       "definition": {"dataset": meta["dataset"], "source_pointer": pointer,
                                      "source_field": field, "source_value": request[field],
                                      "signal_ids": [s.get("id") for s in request.get("signals", [])],
                                      "status": check["status"], "policy": POLICY,
                                      "proposed_correction": None, "automatically_modified": False,
                                      "limits": "Source field violates this interpreter's reviewed type/bounds constraints. Original value retained; no corrected model year or metric fitment inferred."},
                       "provenance": {**{k: meta[k] for k in ("id", "url", "commit", "license", "license_url")},
                                      "source_sha256": meta["hashes"]["default.json"]},
                       "vehicle_verified": False}


def compact(value, year):
    """Small annotation for plans which already retain the original request."""
    return {k: v for k, v in evaluate(value, year).items() if k not in ("source_filter", "provenance", "limits")}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("year", type=int)
    parser.add_argument("filter_json", help="A JSON filter object or null")
    args = parser.parse_args()
    print(json.dumps(evaluate(json.loads(args.filter_json), args.year), indent=2))
