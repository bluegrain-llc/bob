"""Legacy Service 06 observations: one TID/TLT-CID/value/limit per reply.

Raw words remain unsigned containers. Manufacturer scaling, signed exceptions
and table-ID associations are separate reviewed facts, never guessed here.
"""
from collections import Counter
import hashlib
import json
import re

from . import catalog, decode

REVIEWS = catalog.PACKAGE / "legacy-mode06-review.json"
FOLDER = "protocol-references/j1979-2002"
KIND = "legacy_obd_monitor_reference"
PROTOCOLS = (1, 2, 3, 4, 5)
BITMAP_BASES = tuple(range(0, 256, 32))
LIMITS = ("Legacy J1850/ISO9141/ISO14230 Service 06 layout only. Keep each ECU, reply, "
          "raw TLT/CID byte, low-seven component ID and reported limit direction separate. "
          "Manufacturer table IDs, signedness/scaling exceptions and sensor names are not selected. "
          "No automatic limit pairing/comparison, test completion, freshness, health, "
          "engine/ECU fitment or actual adapter compatibility is established. "
          "ELM text retains its unchecked checksum; decoding opens no connection or write.")


def _review():
    payload = REVIEWS.read_bytes()
    review = json.loads(payload)
    if review["schema_version"] != 1:
        raise ValueError("Unsupported legacy Mode06 review schema")
    return review, hashlib.sha256(payload).hexdigest()


def records(root):
    review, digest = _review()
    doc = review["document"]
    path = root / FOLDER / doc["file"]
    if not path.exists():
        return
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 10 * 1024 * 1024:
        raise ValueError("Legacy Mode06 source must be a bounded regular PDF")
    if hashlib.sha256(path.read_bytes()).hexdigest() != doc["sha256"]:
        raise ValueError("Legacy Mode06 source integrity failure")
    keys = set()
    for entry in review["references"]:
        if entry["key"] in keys or entry["page"] not in doc["reviewed_pdf_pages_one_based"]:
            raise ValueError("Invalid reviewed legacy Mode06 reference")
        keys.add(entry["key"])
        yield {"kind": KIND, "scope": "OBD:J1850-ISO9141-ISO14230:Service06", "key": entry["key"],
               "definition": {**entry["facts"], "protocols": list(PROTOCOLS), "healthy_reference": None,
                              "vehicle_engine_ECU_binding_verified": False}, "vehicle_verified": False,
               "provenance": {**doc, "url": doc["url"] + f"#page={entry['page']}",
                              "page": entry["page"], "section": entry["section"],
                              "review_file": REVIEWS.name, "review_sha256": digest,
                              "reviewed_at": review["reviewed_at"]}}


def _validate(protocol, requested_tid):
    if type(protocol) is not int or protocol not in PROTOCOLS:
        raise ValueError("Expected legacy ELM protocol 1..5; CAN uses a different Mode06 layout")
    if requested_tid is not None and (type(requested_tid) is not int or not 0 <= requested_tid <= 255):
        raise ValueError("Expected a requested TID byte")


def decode_payload(payload, protocol, requested_tid=None):
    """Interpret one complete application reply, including 46 (or 7F 06)."""
    _validate(protocol, requested_tid)
    if not isinstance(payload, str) or not re.fullmatch(r"(?:[0-9A-Fa-f]{2}){1,7}", payload):
        raise ValueError("Expected one legacy Mode06 application reply of at most seven bytes")
    data = bytes.fromhex(payload)
    review, digest = _review()
    doc = review["document"]
    common = {"payload": data.hex().upper(), "protocol": protocol,
              "layout": "legacy_tid_tltcid_value_limit", "healthy_assessment": None,
              "test_completion_established": False, "freshness_established": False,
              "vehicle_engine_ECU_binding_verified": False, "manufacturer_table_ID_binding_established": False,
              "engineering_values": None, "limit_comparison_performed": False,
              "live_vehicle_connection": False,
              "layout_source": {"url": doc["url"] + "#page=25", "sha256": doc["sha256"],
                                "revision": doc["title"], "section": "5.6", "review_sha256": digest,
                                "source_PDF_rechecked_by_this_decode": False}, "limits": LIMITS}
    if data[:2] == b"\x7F\x06":
        if len(data) != 3:
            raise ValueError("Malformed legacy Service06 negative response")
        return {**common, "status": "negative_response", "kind": "negative_response",
                "negative_response_code": f"{data[2]:02X}", "request_tid_echoed": False}
    if len(data) != 7 or data[0] != 0x46:
        raise ValueError("Expected 46, TID, TLT/CID, test value and one limit: exactly seven bytes")
    tid, combined = data[1:3]
    if requested_tid is not None and tid != requested_tid:
        raise ValueError("Response TID disagrees with the requested TID")
    result = {**common, "status": "positive_response", "tid": f"{tid:02X}"}
    if tid in BITMAP_BASES:
        if combined != 0xFF:
            raise ValueError("Legacy Mode06 availability reply requires FF filler byte")
        bitmap = data[3:]
        return {**result, "kind": "availability", "filler_byte": "FF", "bitmap": bitmap.hex().upper(),
                "advertised_tids": decode.supported_pids(tid, bitmap),
                "next_bitmap_tid": f"{tid + 32:02X}" if tid < 0xE0 and bitmap[-1] & 1 else None,
                "reserved_out_of_byte_bits_set": ["100"] if tid == 0xE0 and bitmap[-1] & 1 else []}
    return {**result, "kind": "test", "wire_tltcid": f"{combined:02X}",
            "wire_component_id_low7": f"{combined & 0x7F:02X}",
            "reported_limit_type": "minimum" if combined & 0x80 else "maximum",
            "raw_unsigned": {"test_value": int.from_bytes(data[3:5], "big"),
                             "limit": int.from_bytes(data[5:7], "big")}}


def annotate(capture, protocol, requested_tid):
    """Keep malformed/negative/unmatched replies alongside other ECU observations."""
    _validate(protocol, requested_tid)
    keys = []
    for message in capture["messages"]:
        message["legacy_monitor_response"] = None
        if message.get("status") != "does_not_match_request":
            try:
                result = decode_payload(message["payload"], protocol, requested_tid)
                message["legacy_monitor_response"] = result
                if result["kind"] == "test":
                    keys.append((message["ecu"], result["tid"], result["wire_tltcid"]))
            except ValueError as error:
                message["legacy_monitor_decode_issue"] = str(error)
    counts = Counter(keys)
    for message in capture["messages"]:
        result = message["legacy_monitor_response"]
        if result is not None and result["kind"] == "test":
            result["duplicate_observation_key"] = counts[(message["ecu"], result["tid"], result["wire_tltcid"])] > 1
    return capture


def decode_input(protocol, payload=None, text=None, requested_tid=None):
    _validate(protocol, requested_tid)
    if (payload is None) == (text is None):
        raise ValueError("Supply exactly one application reply or ATH1 ELM text")
    if payload is not None:
        return decode_payload(payload, protocol, requested_tid)
    if requested_tid is None:
        raise ValueError("Legacy ELM text requires the explicitly requested TID")
    from . import elm
    capture = elm.parse_response(text, protocol, f"06{requested_tid:02X}")
    return {"capture": annotate(capture, protocol, requested_tid), "live_vehicle_connection": False,
            "healthy_assessment": None, "all_ECU_replies_received": None, "limits": LIMITS}
