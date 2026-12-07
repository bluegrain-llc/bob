"""Reviewed Ford monitor facts and conversion of supplied raw numeric values.

No Mode 06 wire parser, request generator, vehicle connection or fault verdict.
J1850 TID/CID and CAN MID/TID namespaces remain separate.
"""
from contextlib import closing
import hashlib
import json
import re
import sqlite3

from . import catalog, decode

REVIEWS = catalog.PACKAGE / "ford-obd-reviews.json"
LAYOUTS = ("j1850_tid_cid", "can_mid_tid")


def compile_records():
    payload = REVIEWS.read_bytes()
    reviewed = json.loads(payload)
    if reviewed["schema_version"] != 1:
        raise ValueError("Unsupported Ford review schema")
    records, keys = [], set()
    for entry in reviewed["monitor_tests"] + reviewed["applicability_facts"]:
        document = reviewed["documents"][entry["document"]]
        page = entry["page"]
        if type(page) is not int or not 1 <= page <= document["pages"]:
            raise ValueError("Ford document page outside reviewed scope")
        year = document["model_year"]
        if entry in reviewed["monitor_tests"]:
            layout, a, b = entry["layout"], entry["id_a"], entry["id_b"]
            if layout not in LAYOUTS or not all(re.fullmatch(r"[0-9A-F]{2}", v) for v in (a, b)):
                raise ValueError("Invalid reviewed Ford monitor IDs")
            kind, scope, key = "ford_monitor_test_reference", f"Ford:{year}:{layout}", f"{year}:{layout}:{a}:{b}"
            conversion = entry.get("signal")
            if conversion and (layout != "j1850_tid_cid" or entry.get("decoder_issue") or decode.format_issue(conversion)):
                raise ValueError("Invalid or unresolved Ford conversion cannot be enabled")
            if not conversion and not entry.get("decoder_issue"):
                raise ValueError("Missing conversion must retain its reason")
        else:
            kind, scope, key = "vehicle_monitor_applicability", entry["dataset"], entry["id"]
            if scope not in catalog.scope()["nameplates"]:
                raise ValueError("Ford applicability fact needs an exact priority dataset")
        if (kind, key) in keys:
            raise ValueError("Duplicate Ford reference")
        keys.add((kind, key))
        definition = dict(entry, year=year, fuel=document["fuel"], healthy_reference=None,
                          vehicle_engine_ECU_binding_verified=False, read_request=None,
                          limits="Reviewed document claim only. Exact year/system/engine qualifiers apply. Raw numeric conversion does not parse bus bytes, establish test completion, select a limit direction or diagnose a fault.")
        records.append({"kind": kind, "scope": scope, "key": key, "definition": definition,
                        "vehicle_verified": False,
                        "provenance": {"provider": "Ford Motor Company", "url": document["url"] + f"#page={page}",
                                       "document": entry["document"], "page": page,
                                       "model_year": year, "revision_note": document["revision_note"],
                                       "review_file": REVIEWS.name, "review_sha256": hashlib.sha256(payload).hexdigest(),
                                       "reviewed_at": reviewed["reviewed_at"], "license": "copyrighted_reference_facts_only",
                                       "evidence_capture": reviewed["evidence_capture"]}})
    return records


def inspect(root, year, layout, id_a, id_b, raw_values=None):
    if type(year) is not int or not 2000 <= year <= 2026 or layout not in LAYOUTS:
        raise ValueError("Expected model year and explicit Ford monitor ID layout")
    if not all(isinstance(v, str) and re.fullmatch(r"[0-9A-Fa-f]{2}", v) for v in (id_a, id_b)):
        raise ValueError("Expected two hexadecimal byte IDs")
    key = f"{year}:{layout}:{id_a.upper()}:{id_b.upper()}"
    if raw_values is not None and (not isinstance(raw_values, list) or not 1 <= len(raw_values) <= 32 or
                                   any(type(v) is not int or not 0 <= v <= 65535 for v in raw_values)):
        raise ValueError("Expected 1..32 unsigned 16-bit raw numeric values")
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = [json.loads(r[0]) for r in db.execute("SELECT definition FROM records WHERE kind=? AND key=? LIMIT 2", ("ford_monitor_test_reference", key))]
    if len(rows) != 1:
        raise ValueError("No unique reviewed Ford monitor reference for this year/layout/ID pair")
    row = rows[0]
    definition = row["definition"]
    decoded = None
    if raw_values is not None:
        if definition.get("decoder_issue") or not definition.get("signal"):
            raise ValueError("Ford conversion unresolved: " + definition.get("decoder_issue", "missing reviewed conversion"))
        decoded = [{"supplied_raw_unsigned": value, **decode.decode_signal(definition["signal"], value.to_bytes(2, "big"))} for value in raw_values]
    return {"source": row, "decoded_values": decoded, "wire_format_parsed": False,
            "test_completion_established": False, "limit_comparison_performed": False,
            "vehicle_engine_ECU_binding_verified": False, "live_vehicle_connection": False,
            "limits": "Supply numeric test/limit fields already extracted by a correct driver. Values remain in caller order; no value/min/max roles are inferred. A source conversion does not establish monitor applicability or vehicle health."}
