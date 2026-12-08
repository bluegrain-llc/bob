"""Subaru SSM2 K-line read framing and exact-ECU source profiles.

No serial/device connection, ECU writes, continuous polling or CAN SSM transport.
Frame layout checked against RomRaider/docs/ssm_info.txt and FreeSSM's protocol
reference. Synthetic tests and published examples are not physical validation.
"""
from contextlib import closing
import json
import re
import sqlite3
import xml.etree.ElementTree as ET

from . import catalog, expressions
import hashlib

WIDTHS = {"uint8": (1, False), "int8": (1, True), "uint16": (2, False), "int16": (2, True), "uint32": (4, False), "int32": (4, True)}


def _frame(payload):
    if not 1 <= len(payload) <= 255:
        raise ValueError("SSM data length outside bounds")
    body = bytes([0x80, 0x10, 0xF0, len(payload)]) + payload
    return (body + bytes([sum(body) & 255])).hex().upper()


def init_request():
    return _frame(b"\xBF")


def read_request(addresses):
    if not isinstance(addresses, list) or not 1 <= len(addresses) <= 84 or len(set(addresses)) != len(addresses):
        raise ValueError("Expected 1..84 unique SSM byte addresses")
    if any(type(a) is not int or not 0 <= a <= 0xFFFFFF for a in addresses):
        raise ValueError("SSM address outside 24-bit range")
    return _frame(b"\xA8\x00" + b"".join(a.to_bytes(3, "big") for a in addresses))


def response_frame(response):
    if not isinstance(response, str) or not 12 <= len(response) <= 2048:
        raise ValueError("Expected one SSM engine response as hex")
    try:
        data = bytes.fromhex(response)
    except ValueError as error:
        raise ValueError("Malformed SSM frame hex") from error
    if len(data) < 6 or data[:3] != b"\x80\xF0\x10" or len(data) != data[3] + 5 or not data[3]:
        raise ValueError("SSM frame has wrong source/destination or length")
    if sum(data[:-1]) & 255 != data[-1]:
        raise ValueError("SSM frame checksum mismatch")
    return data[4:-1]


def init_response(response):
    payload = response_frame(response)
    if payload[0] != 0xFF or len(payload) not in (41, 57, 105):
        raise ValueError("Expected SSM2 init reply with SYS ID, five-byte ROM ID and 32/48/96 flag bytes")
    return {"system_id": payload[1:4].hex().upper(), "ecu_id": payload[4:9].hex().upper(),
            "capability_bytes": payload[9:].hex().upper(), "vehicle_verified": False}


def read_response(response, addresses):
    # Validate the request contract, including uniqueness, before binding bytes.
    read_request(addresses)
    payload = response_frame(response)
    if payload[0] != 0xE8 or len(payload) != len(addresses) + 1:
        raise ValueError("SSM read reply command/length disagrees with address list")
    return {address: byte for address, byte in zip(addresses, payload[1:])}


def compile_records(payload, provenance):
    root = ET.fromstring(payload)
    review_path = catalog.PACKAGE / "vehicle-context-reviews.json"
    review_payload = review_path.read_bytes()
    year_reviews = [r for r in json.loads(review_payload)["reviews"]
                    if r["finding"] in ("logger_US_year_claim_conflicts_with_primary_model_year",
                                        "logger_US_year_claim_requires_primary_model_year_review")]
    for protocol in root.findall("./logprotocols/logprotocol"):
        if protocol.get("type") != "SSM":
            continue
        ecus = protocol.findall("ecu")
        bases = {e.get("type"): e for e in ecus if e.get("id") == "base"}
        def resolve(ecu, trail=()):
            if len(trail) > 16 or ecu.get("type") in trail:
                raise ValueError("SSM inheritance cycle")
            parameters = {}
            if parent := ecu.get("include"):
                if parent not in bases:
                    raise ValueError("Unknown SSM base definition")
                parameters.update(resolve(bases[parent], (*trail, ecu.get("type"))))
            for parameter in ecu.findall("parameter"):
                parameters[parameter.get("id")] = parameter
            return parameters
        for ecu in ecus:
            if "(US)" not in ecu.get("name", "") or not re.fullmatch(r"[0-9A-F]{10}", ecu.get("id", "")):
                continue
            year_label = re.search(r"\bMY(\d{2}(?:/\d{2})*)\b", ecu.get("name", ""))
            year_claims = [2000 + int(y) if int(y) <= 29 else 1900 + int(y) for y in year_label[1].split("/")] if year_label else []
            issues = []
            for review in year_reviews:
                words = review["facts"].get("source_profile_name_contains", [])
                if (words and all(word in ecu.get("name", "") for word in words)
                        and review["year"] in year_claims):
                    status = ("contradicted_for_US_model_year" if review["finding"] == "logger_US_year_claim_conflicts_with_primary_model_year"
                              else "requires_US_model_year_review")
                    issues.append({"source_claimed_year": review["year"], "status": status,
                                   "review_id": review["id"], "primary_source": review["source"],
                                   "review_sha256": hashlib.sha256(review_payload).hexdigest(),
                                   "limits": "Original logger labels and ROM IDs are preserved; no substitute model-year fitment is inferred"})
            for parameter in resolve(ecu).values():
                source = dict(parameter.attrib)
                issue = None
                try:
                    if source.get("type") == "bool":
                        raise ValueError("Switch bit extraction is not supported; retain the source definition without decoding")
                    width, signed = WIDTHS[source["storagetype"]]
                    if parameter.findall("alt"):
                        raise ValueError("Alternate RAM addresses require ECU-specific selection")
                    offset = int(source["offset"].removeprefix("#"), 16)
                    addresses = list(range(offset, offset + width))
                    request = read_request(addresses)
                    expressions.parse(source["expr"])
                    byte, bit = int(source["byte"]), int(source["bit"])
                    if not 1 <= byte <= 96 or not 1 <= bit <= 8:
                        raise ValueError("Invalid source capability bit")
                except (ValueError, KeyError) as error:
                    issue, addresses, request, width, signed, byte, bit = str(error), [], None, None, None, None, None
                definition = {"ecu": dict(ecu.attrib), "source_claimed_model_years": year_claims,
                              "model_year_claim_issues": issues,
                              "year_applicability_verified": False, "parameter": source, "addresses": addresses,
                              "read_request": request, "storage": {"byte_count": width, "signed": signed, "byte_order": "big"},
                              "capability": {"byte_one_based": byte, "bit_one_based_lsb": bit}, "decoder_issue": issue,
                              "adapter": {"bus": "SSM2_K_line", "baud": 4800, "serial": "8N1", "generic_elm_compatibility": "not_established",
                                          "requires": "Interface that explicitly supports raw SSM2 K-line; do not send binary frames as ordinary ELM OBD commands"},
                              "status": "source_ecu_profile_requires_identity_and_capability_match", "healthy_reference": None,
                              "limits": "Source US model description is an applicability claim. Exact ROM ID and capability bits must match. No healthy threshold, all-trim/year support or physical validation here."}
                yield {"kind": "ssm_ecu_metric", "scope": "Subaru:" + ecu.get("name"), "key": ecu.get("id") + ":" + source["id"],
                       "definition": definition, "provenance": provenance, "vehicle_verified": False}


def supported(definition, capabilities):
    if definition["decoder_issue"]:
        return False
    byte = definition["capability"]["byte_one_based"] - 1
    bit = definition["capability"]["bit_one_based_lsb"] - 1
    if byte >= len(capabilities):
        return None
    return bool(capabilities[byte] & (1 << bit))


def profile(root, init_capture, query="", limit=20):
    if type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("limit must be 1..100")
    identity = init_response(init_capture)
    capabilities = bytes.fromhex(identity["capability_bytes"])
    clauses = ["kind='ssm_ecu_metric'", "json_extract(definition,'$.definition.ecu.id')=?"]
    values = [identity["ecu_id"]]
    for word in query.split():
        clauses.append("search_text LIKE ? ESCAPE '\\'")
        values.append("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        total = db.execute("SELECT COUNT(*) FROM records WHERE kind='ssm_ecu_metric' AND json_extract(definition,'$.definition.ecu.id')=?", (identity["ecu_id"],)).fetchone()[0]
        rows = [json.loads(r[0]) for r in db.execute("SELECT definition FROM records WHERE " + " AND ".join(clauses) + " ORDER BY key LIMIT ?", (*values, limit))]
    for row in rows:
        row["capability_advertised"] = supported(row["definition"], capabilities)
        row["live_read_performed"] = False
    return {"identity": identity, "profile_found": bool(total), "matching_profile_metric_records": total, "metrics": rows,
            "limits": "Only supplied capture and source definitions were checked. No ECU was connected or read here."}


def decode_metric(definition, init_capture, request_addresses, response):
    if definition["parameter"].get("type") == "bool":
        raise ValueError("Switch bit extraction is not supported")
    identity = init_response(init_capture)
    if identity["ecu_id"] != definition["ecu"]["id"]:
        raise ValueError("SSM ROM ID does not match the metric profile")
    if supported(definition, bytes.fromhex(identity["capability_bytes"])) is not True:
        raise ValueError("Metric capability is not advertised by this init capture")
    data = read_response(response, request_addresses)
    try:
        selected = bytes(data[a] for a in definition["addresses"])
    except KeyError as error:
        raise ValueError("Read reply does not contain every metric address") from error
    spec = definition["storage"]
    raw = int.from_bytes(selected, spec["byte_order"], signed=spec["signed"])
    value = expressions.evaluate(definition["parameter"]["expr"], raw)
    return {"ecu_id": identity["ecu_id"], "parameter": definition["parameter"]["id"], "raw": raw, "value": value,
            "source_unit_label": definition["parameter"].get("metric"), "healthy_assessment": None, "vehicle_verified": False,
            "capture_pairing": "Caller supplies the request/capture association; SSM replies carry no address echo or transaction identifier"}


def decode_recorded(root, init_capture, parameter, request_addresses, response):
    identity = init_response(init_capture)
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = [json.loads(row[0]) for row in db.execute("SELECT definition FROM records WHERE kind='ssm_ecu_metric' AND json_extract(definition,'$.definition.ecu.id')=? AND json_extract(definition,'$.definition.parameter.id')=? LIMIT 2", (identity["ecu_id"], parameter))]
    if len(rows) != 1:
        raise ValueError("No unique exact-ECU metric definition in this catalog")
    result = decode_metric(rows[0]["definition"], init_capture, request_addresses, response)
    result["provenance"] = rows[0]["provenance"]
    return result
