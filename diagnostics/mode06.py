"""CAN Mode 06 source definitions and bounded supplied-response decoding.

Literal source tables are inspected without importing their modules. No upstream
scanner or service executor is run. Caller-supplied application responses retain
the 46 service byte; ISO-TP framing must already be removed.
"""
import ast
from collections import Counter
from contextlib import closing
import hashlib
import json
import math
import re
import sqlite3

from . import catalog, decode

PY_REPO = "brendan-w/python-OBD"
SCAPY_REPO = "secdev/scapy"
UNIT_PATH = "obd/UnitsAndScaling.py"
SCAPY_PATH = "scapy/contrib/automotive/obd/mid/mids.py"
REVIEWED = {UNIT_PATH: "3e15bd3d85330a6e4dd9bfbf4ed0933470df071a42d6748c8f650df39d88ce22",
            SCAPY_PATH: "1e05a7e9c4ad2ee260293ff24faebfd5cc0ae4606b3bc20cb11efc3e80ee6f1c"}
BITMAP_BASES = set(range(0, 256, 32))
CAN_PROTOCOLS = {6, 7, 8, 9}


def _unit_name(node):
    if isinstance(node, ast.Attribute) and isinstance(node.value, ast.Name) and node.value.id == "Unit":
        return node.attr
    if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Div):
        return _unit_name(node.left) + "/" + _unit_name(node.right)
    if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Pow) and ast.literal_eval(node.right) == 2:
        return _unit_name(node.left) + "^2"
    raise ValueError("Unsupported source unit expression")


def parse_units(payload):
    tree = ast.parse(payload)
    tables = [n.value for n in tree.body if isinstance(n, ast.Assign) and any(isinstance(t, ast.Name) and t.id == "UAS_IDS" for t in n.targets)]
    if len(tables) != 1 or not isinstance(tables[0], ast.Dict):
        raise ValueError("Expected one literal UAS_IDS source table")
    units = {}
    for key, node in zip(tables[0].keys, tables[0].values):
        uid = ast.literal_eval(key)
        if type(uid) is not int or not 0 <= uid <= 255 or uid in units:
            raise ValueError("Invalid or duplicate unit/scaling ID")
        if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and node.func.id == "UAS" and len(node.args) == 3:
            signed, factor = (ast.literal_eval(v) for v in node.args[:2])
            keywords = {k.arg: ast.literal_eval(k.value) for k in node.keywords}
            if set(keywords) - {"offset"} or len(keywords) != len(node.keywords):
                raise ValueError("Unsupported UAS keywords")
            offset = keywords.get("offset", 0)
            if type(signed) is not bool or any(type(v) not in (int, float) or not math.isfinite(v) for v in (factor, offset)) or factor <= 0:
                raise ValueError("Invalid UAS numeric conversion")
            units[uid] = {"kind": "numeric", "signed": signed, "factor": factor, "offset": offset,
                          "unit": _unit_name(node.args[2]), "decoder_issue": None, "source_line": node.lineno}
        elif uid == 0x2E and ast.unparse(node) == "lambda _bytes: any([bool(x) for x in _bytes])":
            units[uid] = {"kind": "boolean_0_or_1", "unit": "boolean", "decoder_issue": None,
                          "source_line": node.lineno, "limits": "Only raw 0/1 have agreed Boolean meanings; other encodings remain unresolved."}
        else:
            units[uid] = {"kind": "unresolved", "decoder_issue": "Source expression requires review", "source_line": node.lineno}
    return units


def parse_scapy(payload):
    tree = ast.parse(payload)
    functions = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == "_unit_and_scaling_fields"]
    if len(functions) != 1 or len(functions[0].body) != 1 or not isinstance(functions[0].body[0], ast.Return):
        raise ValueError("Unexpected Scapy scaling function")
    conversions = {}
    for pair in functions[0].body[0].value.elts:
        call, condition = pair.elts
        compare = condition.body if isinstance(condition, ast.Lambda) else None
        if not isinstance(compare, ast.Compare) or len(compare.ops) != 1 or not isinstance(compare.ops[0], ast.Eq) or ast.unparse(compare.left) != "pkt.unit_and_scaling_id":
            raise ValueError("Nonliteral Scapy unit selector")
        uid = ast.literal_eval(compare.comparators[0])
        if type(uid) is not int or not 0 <= uid <= 255 or uid in conversions:
            raise ValueError("Invalid Scapy unit ID")
        if not isinstance(call, ast.Call) or not isinstance(call.func, ast.Name):
            raise ValueError("Unsupported Scapy field")
        if call.func.id == "ScalingField":
            kw = {k.arg: ast.literal_eval(k.value) for k in call.keywords}
            if kw.get("fmt") not in ("H", "h") or set(kw) - {"fmt", "scaling", "offset", "unit"}:
                raise ValueError("Unsupported Scapy scaling fields")
            conversions[uid] = {"kind": "numeric", "signed": kw["fmt"] == "h", "factor": kw.get("scaling", 1),
                                "offset": kw.get("offset", 0), "unit": kw.get("unit"), "source_line": call.lineno}
        elif call.func.id == "ShortEnumField" and uid == 0x2E and ast.literal_eval(call.args[2]) == {0: "false", 1: "true"}:
            conversions[uid] = {"kind": "boolean_0_or_1", "source_line": call.lineno}
        else:
            raise ValueError("Unreviewed Scapy field type")
    labels = {}
    for cls in tree.body:
        if not isinstance(cls, ast.ClassDef):
            continue
        for node in cls.body:
            if not isinstance(node, ast.Assign):
                continue
            for target in node.targets:
                if isinstance(target, ast.Name) and (cls.name, target.id) in (("OBD_MIDXX", "standardized_test_ids"), ("OBD_S06_PR_Record", "on_board_monitoring_ids")):
                    labels[target.id] = ast.literal_eval(node.value)
    return conversions, labels


def compile_records(root):
    py_folder = root / "references" / PY_REPO.replace("/", "--")
    scapy_folder = root / "references" / SCAPY_REPO.replace("/", "--")
    if not (py_folder / UNIT_PATH).exists() or not (scapy_folder / SCAPY_PATH).exists():
        return []
    def source(folder, repo, path, license_name):
        meta = json.loads((folder / "metadata.json").read_text())
        payload = (folder / path).read_bytes()
        digest = hashlib.sha256(payload).hexdigest()
        if meta["repository"] != repo or not re.fullmatch(r"[a-f0-9]{40}", meta["commit"]) or digest != meta["hashes"][path] or digest != REVIEWED[path]:
            raise ValueError("Reviewed Mode 06 source integrity failure; inspect changed definitions")
        return payload, {"repository": repo, "commit": meta["commit"], "path": path, "sha256": digest,
                         "url": f"https://github.com/{repo}/blob/{meta['commit']}/{path}", "license": license_name}
    py_payload, py_source = source(py_folder, PY_REPO, UNIT_PATH, "GPL-2.0-or-later")
    sc_payload, sc_source = source(scapy_folder, SCAPY_REPO, SCAPY_PATH, "GPL-2.0-only")
    units, (other, labels) = parse_units(py_payload), parse_scapy(sc_payload)
    records = []
    for uid, definition in units.items():
        item = dict(definition, unit_and_scaling_id=f"{uid:02X}", cross_source=other.get(uid),
                    vehicle_fitment_verified=False, standard_revision_verified=False)
        comparison = other.get(uid)
        if comparison and definition["kind"] == comparison["kind"] == "numeric":
            if any(definition[k] != comparison[k] for k in ("signed", "factor", "offset")):
                item["decoder_issue"] = "Pinned sources disagree on signedness, factor or offset; conversion requires review"
        records.append({"kind": "obd_monitor_unit_reference", "scope": "CAN:source_unit_table", "key": f"{uid:02X}",
                        "definition": item, "provenance": dict(py_source, line=definition["source_line"], comparison=sc_source), "vehicle_verified": False})
    for name, kind in (("on_board_monitoring_ids", "obd_monitor_id_reference"), ("standardized_test_ids", "obd_monitor_test_id_reference")):
        for code, description in labels[name].items():
            records.append({"kind": kind, "scope": "CAN:Scapy_source_label", "key": f"{code:02X}",
                            "definition": {"id": f"{code:02X}", "source_label": description,
                                           "limits": "Source-version label only; not a verified standard revision, engine or ECU interpretation. OEM test IDs remain manufacturer-specific."},
                            "provenance": sc_source, "vehicle_verified": False})
    return records


def _definitions(root):
    result = {}
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind='obd_monitor_unit_reference'"):
            row = json.loads(raw)
            if row["key"] in result:
                raise ValueError("Ambiguous catalog unit/scaling ID")
            result[row["key"]] = row
    return result


def decode_payload(root, payload, protocol, requested_mid=None, *, _raw_only=False):
    if type(protocol) is not int or protocol not in CAN_PROTOCOLS:
        raise ValueError("Mode 06 decoder requires a CAN protocol number 6..9; legacy TID/CID is separate")
    if requested_mid is not None and (type(requested_mid) is not int or not 0 <= requested_mid <= 255):
        raise ValueError("Expected one byte requested MID")
    if not isinstance(payload, str) or len(payload) > 32768 or not re.fullmatch(r"[0-9A-Fa-f\s]+", payload):
        raise ValueError("Expected bounded application response hex with service byte")
    raw = bytes.fromhex(payload)
    if not 1 <= len(raw) <= 4095:
        raise ValueError("Application response exceeds classic ISO-TP bounds")
    result = {"protocol": protocol, "payload": raw.hex().upper(), "requested_mid": requested_mid,
              "status": "positive_response", "records": [], "test_completion_established": False,
              "healthy_assessment": None, "vehicle_verified": False,
              "limits": "CAN Mode 06 grammar and source-table conversion only. Test completion, operating conditions, calibration identity and source label revision remain unverified. A numeric comparison is not a fault diagnosis."}
    if raw[:2] == b"\x7F\x06":
        if len(raw) != 3:
            raise ValueError("Malformed Mode 06 negative response")
        return dict(result, status="negative_response", negative_response_code=f"{raw[2]:02X}")
    if raw[0] != 0x46 or len(raw) == 1:
        raise ValueError("Expected service 46 and at least one complete record")
    units = None
    offset = 1
    while offset < len(raw):
        mid = raw[offset]
        size = 5 if mid in BITMAP_BASES else 9
        if len(raw) - offset < size:
            raise ValueError("Truncated Mode 06 record; no tail bytes are discarded")
        data = raw[offset:offset + size]
        offset += size
        if requested_mid is not None and mid != requested_mid:
            raise ValueError("Response MID disagrees with the requested MID")
        record = {"mid": f"{mid:02X}", "raw_record": data.hex().upper()}
        if size == 5:
            supported = decode.supported_pids(mid, data[1:])
            record.update(kind="availability", bitmap=data[1:].hex().upper(),
                          supported_mids=supported,
                          reserved_out_of_byte_bits=["100"] if mid == 0xE0 and data[-1] & 1 else [])
        else:
            if units is None and not _raw_only:
                units = _definitions(root)
            tid, uid = data[1:3]
            fields = {name: int.from_bytes(data[start:start + 2], "big") for name, start in (("test_value", 3), ("minimum", 5), ("maximum", 7))}
            unit = units.get(f"{uid:02X}") if units is not None else None
            record.update(kind="test", tid=f"{tid:02X}", unit_and_scaling_id=f"{uid:02X}", raw_unsigned=fields,
                          unit_source=unit, decoded=None, numeric_within_reported_limits=None)
            d = unit["definition"] if unit else None
            if _raw_only:
                record["status"] = "raw_words_only_no_unit_conversion"
            elif not d or d.get("decoder_issue"):
                record["status"] = "unknown_unit" if not d else "unresolved_source_conversion"
            elif d["kind"] == "boolean_0_or_1":
                if any(v not in (0, 1) for v in fields.values()):
                    record["status"] = "unresolved_boolean_encoding"
                else:
                    record.update(status="decoded_boolean", decoded={k: bool(v) for k, v in fields.items()}, unit="boolean")
            elif d["kind"] == "numeric":
                converted = {}
                for name, value in fields.items():
                    signed = value - 65536 if d["signed"] and value >= 32768 else value
                    converted[name] = signed * d["factor"] + d["offset"]
                valid_range = converted["minimum"] <= converted["maximum"]
                record.update(status="decoded_numeric" if valid_range else "inverted_reported_limits", decoded=converted, unit=d["unit"],
                              numeric_within_reported_limits=converted["minimum"] <= converted["test_value"] <= converted["maximum"] if valid_range else None)
            else:
                record["status"] = "unresolved_source_conversion"
        result["records"].append(record)
    if len({r["kind"] for r in result["records"]}) > 1:
        raise ValueError("Availability and test records must belong to separate Mode 06 responses")
    keys = [(r["kind"], r["mid"], r.get("tid")) for r in result["records"]]
    counts = Counter(keys)
    for record, key in zip(result["records"], keys):
        record["duplicate_record_key"] = counts[key] > 1
    result["duplicate_record_keys_present"] = any(v > 1 for v in counts.values())
    return result


def decode_raw_payload(payload, protocol, requested_mid=None):
    """Parse CAN monitor grammar without loading unit tables or comparing limits."""
    result = decode_payload(None, payload, protocol, requested_mid, _raw_only=True)
    return dict(result, unit_conversion_performed=False, limit_comparison_performed=False,
                vehicle_engine_ECU_binding_verified=False, freshness_established=False,
                live_vehicle_connection=False,
                limits="Raw CAN Service06 observations only. UAS ID is retained without conversion. "
                       "No manufacturer selection, limit/health verdict, completion or freshness proof.")


def annotate(capture, protocol, requested_mid):
    """Attach bounded raw interpretations; retain separate ECU/error/duplicate replies."""
    if type(protocol) is not int or protocol not in CAN_PROTOCOLS:
        raise ValueError("Expected classic CAN protocol 6..9")
    if type(requested_mid) is not int or not 0 <= requested_mid <= 255:
        raise ValueError("Expected a requested MID byte")
    keys = []
    for message in capture["messages"]:
        message["can_monitor_response"] = None
        if message.get("status") != "does_not_match_request":
            try:
                result = decode_raw_payload(message["payload"], protocol, requested_mid)
                message["can_monitor_response"] = result
                keys.extend((message["ecu"], r["mid"], r["tid"]) for r in result["records"] if r["kind"] == "test")
            except ValueError as error:
                message["can_monitor_decode_issue"] = str(error)
    counts = Counter(keys)
    for message in capture["messages"]:
        result = message["can_monitor_response"]
        if result is not None:
            for record in result["records"]:
                if record["kind"] == "test":
                    record["duplicate_record_key"] = counts[(message["ecu"], record["mid"], record["tid"])] > 1
            result["duplicate_record_keys_present"] = any(r.get("duplicate_record_key") for r in result["records"])
    return capture


def decode_input(root, protocol, payload=None, text=None, requested_mid=None, receive_extension=None):
    """Decode one application response or an ATH1 capture, keeping ECUs separate."""
    if (payload is None) == (text is None):
        raise ValueError("Supply exactly one of payload or ELM text")
    if payload is not None:
        if receive_extension is not None:
            raise ValueError("Address extension belongs to CAN framing, not an application payload")
        return decode_payload(root, payload, protocol, requested_mid)
    from . import elm
    if type(protocol) is not int or protocol not in CAN_PROTOCOLS:
        raise ValueError("Mode 06 capture requires CAN protocol 6..9")
    if requested_mid is not None and (type(requested_mid) is not int or not 0 <= requested_mid <= 255):
        raise ValueError("Expected one byte requested MID")
    capture = elm.parse_response(text, protocol, f"06{requested_mid:02X}" if requested_mid is not None else None, receive_extension)
    decoded = []
    for message in capture["messages"]:
        item = {"ecu": message["ecu"], "payload": message["payload"], "monitor_response": None}
        if message.get("status") == "does_not_match_request":
            item["status"] = "does_not_match_request"
        else:
            item["monitor_response"] = decode_payload(root, message["payload"], protocol, requested_mid)
            item["status"] = item["monitor_response"]["status"]
        decoded.append(item)
    return {"capture": capture, "ecu_responses": decoded, "capture_complete": capture["capture_complete"],
            "vehicle_verified": False, "healthy_assessment": None,
            "limits": "ECU responses and incomplete ISO-TP streams stay separate; no combined vehicle verdict or test completion is inferred."}
