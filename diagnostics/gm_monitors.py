"""Reviewed GM Class2 monitor caveats and comparisons of supplied numeric fields.

The manufacturer table's literal TID/CID labels are not wire-byte identities.
No requests, wire parsing, automatic scaling, ECU selection or health verdicts.
"""
import hashlib
import json
import math
import re

from . import catalog

REVIEWS = catalog.PACKAGE / "gm-class2-monitor-reviews.json"
FOLDER = "manufacturer-references/gm-class2-mode06"
KIND = "gm_class2_monitor_caveat"
LAYOUT = "j1850_class2_table"
LIMITS = ("Historical manufacturer caveats. Model, engine/VIN-code, variant and equipment "
          "qualifiers remain explicit. A match checks supplied claims, not the installed ECU. "
          "Numerical comparisons do not establish monitor support, completion, freshness or "
          "vehicle health. No wire parsing, CID-bit normalization, ratio scaling, connection or writes.")


def records(root):
    payload = REVIEWS.read_bytes()
    review = json.loads(payload)
    doc = review["document"]
    path = root / FOLDER / doc["file"]
    if not path.exists():
        return
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 2 * 1024 * 1024:
        raise ValueError("GM monitor evidence must be a bounded regular file")
    if hashlib.sha256(path.read_bytes()).hexdigest() != doc["sha256"]:
        raise ValueError("GM monitor evidence integrity failure")
    if review["schema_version"] != 1 or [r["footnote"] for r in review["rules"]] != list(range(1, 10)):
        raise ValueError("Expected nine reviewed GM footnotes")
    provenance = {**doc, "url": doc["url"], "review_file": REVIEWS.name,
                  "review_sha256": hashlib.sha256(payload).hexdigest(), "reviewed_at": review["reviewed_at"]}
    contexts = {}
    priority = set(catalog.scope()["nameplates"])
    for rule in review["rules"]:
        if type(rule["page"]) is not int or not 1 <= rule["page"] <= doc["pages"]:
            raise ValueError("GM footnote page outside document")
        if any(not re.fullmatch(r"[0-9A-F]{2}", pair[k]) for pair in rule["table_id_pairs"] for k in ("tid", "cid")):
            raise ValueError("Invalid reviewed GM table identifiers")
        row = {"kind": KIND, "scope": "GM:J1850-Class2", "key": f"GM-Class2-footnote-{rule['footnote']}",
               "definition": {**rule, "layout": LAYOUT, "review_limits": review["review_limits"],
                              "vehicle_engine_ECU_binding_verified": False, "healthy_reference": None,
                              "limits": LIMITS}, "vehicle_verified": False,
               "provenance": {**provenance, "page": rule["page"], "url": doc["url"] + f"#page={rule['page']}"}}
        yield row
        # Exact reviewed labels only. Do not infer models from an engine family,
        # equipment name, or a broad truck claim in other footnotes.
        for clause in rule["scope_clauses"]:
            for label in clause.get("model_labels", []):
                dataset = label.replace(" ", "-")
                if dataset not in priority:
                    continue
                for year in rule.get("model_years", []):
                    contexts.setdefault((dataset, year), []).append({"footnote": rule["footnote"], "page": rule["page"], "clause": clause})
    for (dataset, year), clauses in sorted(contexts.items()):
        yield {"kind": "vehicle_monitor_applicability", "scope": dataset,
               "key": f"GM-Class2:{dataset}:{year}", "vehicle_verified": False,
               "definition": {"dataset": dataset, "year": year, "source_scope_clauses": clauses,
                              "caveat_keys": sorted({f"GM-Class2-footnote-{r['footnote']}" for r in clauses}),
                              "vehicle_engine_ECU_binding_verified": False, "healthy_reference": None,
                              "limits": LIMITS}, "provenance": provenance}


def _clause(clause, supplied):
    missing, conflicts = [], []
    if "model_labels" in clause:
        if supplied["model_label"] is None:
            missing.append("model_label")
        elif supplied["model_label"] not in clause["model_labels"]:
            conflicts.append("model_label")
    if "engines" in clause:
        for field in ("engine_liters", "vin_engine_code"):
            if supplied[field] is None:
                missing.append(field)
        if not any((supplied["engine_liters"] is None or supplied["engine_liters"] == engine["liters"]) and
                   (supplied["vin_engine_code"] is None or supplied["vin_engine_code"] == engine["vin_engine_code"])
                   for engine in clause["engines"]):
            conflicts.append("engine_liters/vin_engine_code_pair")
    for field in ("variant", "truck", "parallel_hybrid"):
        if field in clause:
            if supplied[field] is None:
                missing.append(field)
            elif supplied[field] != clause[field]:
                conflicts.append(field)
    return {"clause": clause, "missing_fields": missing, "conflicts": conflicts}


def _assessment(rule, supplied, year, tid, cid, table_limit_type):
    if rule["footnote"] == 1:
        choices = [r for r in rule["table_rows"] if r["tid"] == tid and r["cid"] == cid]
        if table_limit_type is None:
            return {"status": "qualifiers_missing", "missing_fields": ["table_limit_type"], "table_rows": choices}
        return {"status": "source_format_only" if any(r["table_limit_type"] == table_limit_type for r in choices)
                else "source_scope_contradicted", "table_rows": choices}
    if year not in rule["model_years"]:
        return {"status": "source_scope_contradicted", "conflicts": ["model_year"]}
    clauses = [_clause(c, supplied) for c in rule["scope_clauses"]]
    matching = [c for c in clauses if not c["conflicts"] and not c["missing_fields"]]
    possible = [c for c in clauses if not c["conflicts"] and c["missing_fields"]]
    return {"status": "source_scope_matches_supplied_claims" if matching else
            "qualifiers_missing" if possible else "source_scope_contradicted",
            "matching_clauses": matching, "possible_clauses": possible, "clause_assessments": clauses}


def _interpret(rule, scope, raw_value, raw_limit, p0446_set, p0450_currently_active):
    result = {"source_value_validity": "not_established", "replacement_threshold": None,
              "candidate_comparison": None, "source_limit_direction_override": None}
    if scope["status"] not in ("source_scope_matches_supplied_claims", "source_format_only"):
        return {**result, "status": "scope_unresolved"}
    n = rule["footnote"]
    if n <= 3:
        return {**result, "status": "guidance_only"}
    if n == 4:
        return {**result, "status": "source_marks_values_invalid", "source_value_validity": "invalid_by_source"}
    if n == 5:
        result["source_limit_direction_override"] = "minimum"
        if raw_value is not None and raw_limit is not None:
            result["candidate_comparison"] = "above_source_lower_bound" if raw_value > raw_limit else (
                "below_source_lower_bound" if raw_value < raw_limit else "equality_not_specified_by_source")
        return {**result, "status": "source_direction_override"}
    if raw_limit is None:
        return {**result, "status": "missing_raw_limit"}
    if raw_limit != rule["trigger_raw_limit"]:
        return {**result, "status": "source_trigger_not_met"}
    if n == 6:
        if p0446_set is None or raw_value is None:
            return {**result, "status": "missing_P0446_set_status_or_raw_value"}
        if raw_value > raw_limit and not p0446_set:
            result["source_value_validity"] = "invalid_by_source"
        elif raw_value < raw_limit and p0446_set:
            result["source_value_validity"] = "may_be_invalid_by_source"
        return {**result, "status": "source_validity_caveat_evaluated"}
    if n == 7:
        threshold = rule["replacement_threshold"]
    else:
        if p0450_currently_active is None:
            return {**result, "status": "missing_P0450_current_active_status"}
        state = "currently_active" if p0450_currently_active else "not_currently_active"
        threshold = rule["replacement_thresholds"][state]
        if n == 9:
            groups = {c["clause"]["group"] for c in scope["matching_clauses"]}
            if len(groups) != 1:
                return {**result, "status": "source_group_ambiguous"}
            threshold = threshold[next(iter(groups))]
    result["replacement_threshold"] = dict(threshold, direction="maximum", inclusive=True)
    if raw_value is not None:
        result["candidate_comparison"] = "within_source_upper_bound" if raw_value <= threshold["raw"] else "exceeds_source_upper_bound"
    return {**result, "status": "source_replacement_threshold_selected"}


def inspect(root, year, tid, cid, layout, model_label=None, engine_liters=None, vin_engine_code=None,
            variant=None, truck=None, parallel_hybrid=None, table_limit_type=None,
            raw_value=None, raw_limit=None, p0446_set=None, p0450_currently_active=None):
    if type(year) is not int or not 2000 <= year <= 2026 or layout != LAYOUT:
        raise ValueError("Expected model year and explicit GM J1850/Class2 table layout")
    if any(not isinstance(v, str) or not re.fullmatch(r"[0-9A-Fa-f]{2}", v) for v in (tid, cid)):
        raise ValueError("Expected two hexadecimal byte table identifiers")
    tid, cid = tid.upper(), cid.upper()
    for name, value in (("model_label", model_label), ("variant", variant)):
        if value is not None and (not isinstance(value, str) or not re.fullmatch(r"[\x20-\x7E]{1,80}", value)):
            raise ValueError(f"Invalid {name}")
    if engine_liters is not None and (type(engine_liters) not in (int, float) or
                                     not math.isfinite(engine_liters) or not 0.5 <= engine_liters <= 10):
        raise ValueError("Invalid engine displacement")
    if vin_engine_code is not None and (not isinstance(vin_engine_code, str) or not re.fullmatch(r"[0-9A-Z]", vin_engine_code)):
        raise ValueError("Expected literal uppercase VIN engine-code character")
    for value in (truck, parallel_hybrid, p0446_set, p0450_currently_active):
        if value is not None and type(value) is not bool:
            raise ValueError("Equipment and DTC status must be explicit booleans")
    if table_limit_type is not None and table_limit_type not in ("0-High", "1-Low", "0-Low"):
        raise ValueError("Invalid literal table limit-type label")
    for value in (raw_value, raw_limit):
        if value is not None and (type(value) is not int or not 0 <= value <= 65535):
            raise ValueError("Expected an unsigned 16-bit extracted numeric field")
    supplied = {"model_label": model_label, "engine_liters": engine_liters, "vin_engine_code": vin_engine_code,
                "variant": variant, "truck": truck, "parallel_hybrid": parallel_hybrid}
    all_records = list(records(root))
    if not all_records:
        raise ValueError("Pinned GM manufacturer evidence is unavailable")
    results = []
    for row in all_records:
        if row["kind"] != KIND or {"tid": tid, "cid": cid} not in row["definition"]["table_id_pairs"]:
            continue
        rule = row["definition"]
        scope = _assessment(rule, supplied, year, tid, cid, table_limit_type)
        results.append({"source": row, "scope_assessment": scope,
                        "interpretation": _interpret(rule, scope, raw_value, raw_limit, p0446_set, p0450_currently_active)})
    return {"results": results, "supplied": {**supplied, "year": year, "layout": layout, "tid": tid, "cid": cid,
            "table_limit_type": table_limit_type, "raw_value": raw_value, "raw_limit": raw_limit,
            "p0446_set": p0446_set, "p0450_currently_active": p0450_currently_active},
            "wire_format_parsed": False, "test_completion_established": False,
            "vehicle_engine_ECU_binding_verified": False, "healthy_assessment": None,
            "live_vehicle_connection": False, "limits": LIMITS}
