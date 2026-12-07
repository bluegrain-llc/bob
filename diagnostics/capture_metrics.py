"""Bind selected retained response bytes to an exact pinned source formula.

Decoding is an attributed candidate, not engine/ECU compatibility or a trusted
vehicle measurement. Saving derived evidence is an explicit operator action.
"""
import argparse
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3

from . import captures, catalog, commands, decode, year_filters

LIMITS = "Exact retained bytes interpreted with one explicitly selected source formula. Vehicle/engine labels, origin, source debug/year claims and missing acquisition qualifications remain visible. This does not verify installed software, engine/ECU metric fitment, trusted measurement accuracy, health, update eligibility or programming support. No car connection is opened."


def _sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def definition(root, dataset, pointer, source_sha256):
    if not isinstance(dataset, str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", dataset):
        raise ValueError("Invalid definition dataset")
    match = re.fullmatch(r"/commands/(0|[1-9][0-9]{0,5})/signals/(0|[1-9][0-9]{0,5})", pointer) if isinstance(pointer, str) else None
    if match is None or not isinstance(source_sha256, str) or not re.fullmatch(r"[a-f0-9]{64}", source_sha256):
        raise ValueError("Expected an exact source pointer and lowercase SHA-256")
    folder = root / "sources" / dataset
    for file, limit in (("default.json", 32 * 1024 * 1024), ("provenance.json", 1024 * 1024), ("LICENSE", 1024 * 1024)):
        path = folder / file
        if path.is_symlink() or not path.is_file() or path.stat().st_size > limit:
            raise ValueError("Missing or invalid bounded source evidence")
    meta = json.loads((folder / "provenance.json").read_bytes())
    payload = (folder / "default.json").read_bytes()
    if (meta["dataset"] != dataset or meta["id"] != "obdb:" + dataset
            or not re.fullmatch(r"[a-f0-9]{40}", meta["commit"])
            or meta["license"] != "CC-BY-SA-4.0"
            or hashlib.sha256(payload).hexdigest() != source_sha256 or meta["hashes"]["default.json"] != source_sha256
            or _sha(folder / "LICENSE") != meta["hashes"]["LICENSE"]):
        raise ValueError("Pinned formula source/license integrity failure")
    source = json.loads(payload)
    try:
        expected = catalog.definition_record(meta, source, *map(int, match.groups()))
    except (IndexError, KeyError, TypeError) as error:
        raise ValueError("Source definition pointer is unavailable") from error
    with closing(sqlite3.connect((root / "catalog.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("SELECT definition FROM definitions WHERE dataset=? AND json_extract(definition,'$.pointer')=?", (dataset, pointer)).fetchall()
    if len(rows) != 1 or json.loads(rows[0][0]) != expected:
        raise ValueError("Compiled formula disagrees with pinned source location")
    return expected


def _year_filter(value, year):
    assessment = year_filters.evaluate(value, year)
    return assessment["status"], assessment["blocked"]


def derive(root, owner, capture_id, event_index, message_index, definition_dataset, definition_pointer, source_sha256, catalog_root=None):
    summary, events = captures.load(root, capture_id, owner)
    if type(event_index) is not int or not 0 <= event_index < len(events):
        raise ValueError("Invalid capture event index")
    event = events[event_index]
    messages = event["capture"]["messages"]
    if type(message_index) is not int or not 0 <= message_index < len(messages):
        raise ValueError("Select one complete reply by its absolute message index")
    selected = messages[message_index]
    source = definition(catalog_root if catalog_root is not None else root, definition_dataset, definition_pointer, source_sha256)
    request = source["request"]
    reasons, warnings = [], []
    year_assessment = year_filters.evaluate(request.get("filter"), summary["vehicle_claim"]["year"])
    if year_assessment["blocked"]:
        reasons.append(year_assessment["status"])
    if request.get("dbg"):
        warnings.append("source_debug_definition")
    if "dbgfilter" in request:
        warnings.append("source_debug_filter_present")
    standard = definition_dataset == "SAEJ1979" and isinstance(request.get("cmd"), dict) and set(request["cmd"]) == {"01"}
    if not standard and definition_dataset != summary["vehicle_claim"]["dataset"]:
        reasons.append("definition_dataset_differs_from_claimed_vehicle")
    try:
        expected_request = next(k + v for k, v in request["cmd"].items()) if len(request["cmd"]) == 1 else None
        if expected_request != event["request_hex"]:
            reasons.append("request_does_not_match_source")
        if not expected_request or expected_request[:2] not in ("01", "21", "22"):
            reasons.append("source_service_not_supported_for_signal_binding")
        if any(k in request for k in ("din", "dout")):
            reasons.append("source_diagnostic_session_evidence_missing")
        if standard:
            # Standard Service 01 formula grammar is independent of the source
            # template's 7E0/7E8 CAN addresses and applies to selected application
            # bytes on legacy protocols too. No OEM or engine fitment follows.
            address_status = "standard_Service01_formula_template_addresses_not_vehicle_binding"
            if event["observation"].get("receive_extension") is not None or "eax" in request:
                reasons.append("extended_address_standard_formula_requires_review")
        else:
            address = commands.capture_addressing(commands.identity(request))
            actual = event["observation"]
            address_status = "explicit_source_and_capture_addresses_compared"
            if (actual["protocol"] not in ((6, 8) if address["protocol"] == 6 else (7, 9))
                    or actual.get("transmit_id") != address["transmit_id"]
                    or (address["receive_id"] is not None and selected["ecu"] != address["receive_id"])):
                reasons.append("source_CAN_addressing_disagrees_or_is_missing")
            if address.get("receive_extension") != actual.get("receive_extension"):
                reasons.append("source_receive_extension_disagrees")
            if "transmit_extension" in address:
                reasons.append("outgoing_extension_evidence_not_retained")
            if "t" in address["qualifiers"] or "fc" in address["qualifiers"]:
                warnings.append("source_timing_or_flow_control_qualification_unverified")
            if address["receive_id"] is None:
                warnings.append("source_has_no_exact_receive_id")
    except (ValueError, TypeError, KeyError, StopIteration):
        address_status = "unsupported_source_addressing"
        reasons.append("source_request_or_addressing_requires_review")
    if selected.get("status") != "positive_response" or "signal_bytes" not in selected:
        reasons.append("selected_reply_is_not_matching_positive_signal_data")
    if source["decoder_issue"] is not None:
        reasons.append("source_format_not_supported_by_decoder")
    result = None
    if not reasons:
        try:
            result = decode.decode_signal(source["signal"], selected["signal_bytes"])
        except (ValueError, TypeError, KeyError, OverflowError) as error:
            reasons.append("response_cannot_be_decoded: " + str(error))
    identity_events = [{"event_index": e["index"], "request": e["request_hex"],
                        "complete_reply_indices_from_same_address": [i for i, m in enumerate(e["capture"]["messages"]) if m["ecu"] == selected["ecu"]]}
                       for e in events if e["observation"]["protocol"] == event["observation"]["protocol"] and e["observation"].get("receive_extension") == event["observation"].get("receive_extension") and e["request_hex"] in ("0904", "0906")]
    return {"capture_id": capture_id, "event_index": event_index, "message_index": message_index,
            "vehicle_claim": summary["vehicle_claim"], "origin": summary["origin"], "observed_at": event["observation"]["observed_at"],
            "protocol": event["observation"]["protocol"], "ecu": selected["ecu"], "request": event["request_hex"],
            "payload": selected["payload"], "signal_bytes": selected.get("signal_bytes"),
            "event_capture_complete": event["capture"]["capture_complete"],
            "incomplete_stream_count": len(event["capture"]["incomplete"]),
            "incomplete_stream_preview": event["capture"]["incomplete"][:20],
            "definition": source, "source_year_status": year_assessment["status"], "source_year_assessment": year_assessment,
            "source_debug_year_assessment": year_filters.evaluate(request["dbgfilter"], summary["vehicle_claim"]["year"]) if "dbgfilter" in request else None,
            "year_filter_implementation_sha256": _sha(Path(year_filters.__file__)), "address_status": address_status,
            "status": "blocked" if reasons else "decoded_source_candidate", "blocked_reasons": reasons, "warnings": warnings,
            "decoded": result, "same_address_calibration_event_references": identity_events,
            "matching_reply_count_in_event": sum(m["ecu"] == selected["ecu"] and m.get("status") == "positive_response" for m in messages),
            "raw_capture_integrity_verified": True, "source_integrity_verified": True,
            "legacy_checksum_verified": selected.get("checksum_checked_by_this_module"),
            "vehicle_verified": False, "trusted_measurement_validation": False, "metric_configuration_binding": "not_established",
            "live_vehicle_connection": False, "programming_supported": False, "healthy_assessment": None,
            "decoder_sha256": _sha(Path(decode.__file__)), "binding_implementation_sha256": _sha(Path(__file__)), "limits": LIMITS}


def save(root, owner, **selectors):
    result = derive(root, owner, **selectors)
    payload = json.dumps({"schema_version": 1, "owner": owner, "result": result}, sort_keys=True, ensure_ascii=False, allow_nan=False).encode()
    derivation_id = captures.publish_json(root / "capture-metrics", payload)
    indexed = {**result, "derivation_id": derivation_id}
    database = root / "capture-metrics.sqlite3"
    if database.is_symlink():
        raise ValueError("Derived index must not be a symlink")
    descriptor = os.open(database, os.O_CREAT | os.O_WRONLY, 0o600)
    os.close(descriptor)
    os.chmod(database, 0o600)
    with closing(sqlite3.connect(database)) as db, db:
        db.execute("CREATE TABLE IF NOT EXISTS measurements(derivation_id TEXT PRIMARY KEY,owner TEXT,dataset TEXT,year INTEGER,search_text TEXT,result TEXT)")
        db.execute("CREATE INDEX IF NOT EXISTS measurements_owner ON measurements(owner,dataset,year)")
        raw = json.dumps(indexed, ensure_ascii=False, allow_nan=False)
        db.execute("INSERT OR REPLACE INTO measurements VALUES(?,?,?,?,?,?)", (derivation_id, owner, result["vehicle_claim"]["dataset"], result["vehicle_claim"]["year"], raw, raw))
    return indexed


def search(root, owner, query="", dataset=None, year=None, limit=20, catalog_root=None):
    captures.owner_key(owner)
    if not isinstance(query, str) or len(query) > 256 or len(query.split()) > 8 or type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Invalid derived measurement search bounds")
    if dataset is not None and (not isinstance(dataset, str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", dataset)):
        raise ValueError("Invalid derived vehicle dataset")
    if year is not None and (type(year) is not int or not 2000 <= year <= 2099):
        raise ValueError("Invalid derived vehicle year")
    database = root / "capture-metrics.sqlite3"
    if not database.exists():
        return []
    clauses, values = ["owner=?"], [owner]
    for field, value in (("dataset", dataset), ("year", year)):
        if value is not None:
            clauses.append(field + "=?")
            values.append(value)
    for word in query.split():
        clauses.append("search_text LIKE ? ESCAPE '\\'")
        values.append("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
    results, size = [], 0
    with closing(sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for derivation_id, raw in db.execute("SELECT derivation_id,result FROM measurements WHERE " + " AND ".join(clauses) + " ORDER BY derivation_id LIMIT ?", (*values, limit)):
            if not re.fullmatch(r"[a-f0-9]{64}", derivation_id):
                raise ValueError("Invalid derived content ID")
            payload = captures._read(root / "capture-metrics" / (derivation_id + ".json"))
            if hashlib.sha256(payload).hexdigest() != derivation_id:
                raise ValueError("Derived evidence integrity failure")
            item = json.loads(payload)
            result = {**item["result"], "derivation_id": derivation_id}
            if item["owner"] != owner or result != json.loads(raw):
                raise ValueError("Derived owner/index integrity failure")
            captures.load(root, result["capture_id"], owner)
            src = result["definition"]
            if definition(catalog_root if catalog_root is not None else root, src["dataset"], src["pointer"], src["source_sha256"]) != src:
                raise ValueError("Stored source definition disagrees with pinned evidence")
            size += len(raw.encode())
            if size > 512 * 1024:
                raise ValueError("Derived results exceed response bounds; narrow query")
            results.append(result)
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("--catalog-root", type=Path, help="Read formula evidence here; keep private captures/results under --root")
    subcommands = parser.add_subparsers(dest="command", required=True)
    run = subcommands.add_parser("derive")
    run.add_argument("capture_id")
    run.add_argument("--owner", required=True, type=captures.owner_key)
    run.add_argument("--event-index", type=int, required=True)
    run.add_argument("--message-index", type=int, required=True)
    run.add_argument("--definition-dataset", required=True)
    run.add_argument("--definition-pointer", required=True)
    run.add_argument("--source-sha256", required=True)
    run.add_argument("--save", action="store_true")
    lookup = subcommands.add_parser("search")
    lookup.add_argument("--owner", required=True, type=captures.owner_key)
    lookup.add_argument("--query", default="")
    args = vars(parser.parse_args())
    root, command, owner = args.pop("root"), args.pop("command"), args.pop("owner")
    if command == "derive":
        result = (save if args.pop("save") else derive)(root, owner, **args)
    else:
        result = search(root, owner, **args)
    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
