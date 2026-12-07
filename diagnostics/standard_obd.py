"""Per-response standard OBD support/readiness evidence, without vehicle writes.

Only Service 01 support bitmaps and PID 01 are interpreted. PID 41 has different
semantics and is deliberately outside this decoder's reviewed scope.
"""
from collections import defaultdict
import json
import re

from . import decode, elm

BITMAP_PIDS = tuple(range(0, 0x100, 0x20))
PIDS = (*BITMAP_PIDS, 1)
SOURCES = [
    {"url": "https://github.com/brendan-w/python-OBD/blob/a378bdd81d58c67d08050e4244173a9a7dbda73d/obd/decoders.py#L280",
     "sha256": "7a167d553e38338415853de03d5877622550d3ded4038aaa3f8f8c724357b1e3",
     "license": "GPL-2.0-or-later", "scope": "PID 01 bit layout and incomplete-bit polarity"},
    {"url": "https://github.com/brendan-w/python-OBD/blob/a378bdd81d58c67d08050e4244173a9a7dbda73d/obd/codes.py#L2108",
     "sha256": "926e454460e1af1c570050485f4f9d2b959adc24a861fbf2dbc020b332ef4f8e",
     "license": "GPL-2.0-or-later", "scope": "Spark/compression monitor labels; unnamed positions stay uninterpreted"},
    {"url": "https://github.com/secdev/scapy/blob/9192d1460fdf2770526394e3f26d2ea1e26f7409/scapy/contrib/automotive/obd/pid/pids_00_1F.py#L17",
     "sha256": "7f2b0814d9418c2df8fe38f26fb681c9d5350925dbd20e61765c0c8187ba18af",
     "license": "GPL-2.0-only", "scope": "PID 00 bitmap bit order only. Its PID 01 layout disagrees with python-OBD and is NOT used for readiness."},
]
BASE = ("misfire", "fuel_system", "components")
SPARK = ("catalyst", "heated_catalyst", "evaporative_system", "secondary_air_system", None,
         "oxygen_sensor", "oxygen_sensor_heater", "egr_vvt_system")
COMPRESSION = ("nmhc_catalyst", "nox_scr_aftertreatment", None, "boost_pressure", None,
               "exhaust_gas_sensor", "pm_filter", "egr_vvt_system")
LIMITS = ("One ECU's reported standard-emissions capability/readiness, not enhanced OEM support, "
          "engine/ECU fitment, successful sensor acquisition, a healthy vehicle, inspection eligibility "
          "or proof of a recent code clear. No vehicle connection, DTC clearing or programming. "
          "Outgoing address-extension and diagnostic-session evidence is not retained. "
          "PID 41 and OBDonUDS are outside this decoder's reviewed scope.")


def validate_pid(pid):
    if pid is not None and (type(pid) is not int or pid not in PIDS):
        raise ValueError("Expected Service 01 PID 01 or a support bitmap 00..E0 in steps of 20 hex")


def decode_payload(payload, requested_pid=None):
    validate_pid(requested_pid)
    if not isinstance(payload, str) or not re.fullmatch(r"(?:[0-9A-Fa-f]{2}){1,4095}", payload):
        raise ValueError("Expected one complete bounded application payload as hex")
    data = bytes.fromhex(payload)
    common = {"payload": data.hex().upper(), "vehicle_verified": False,
              "catalog_ready": False, "healthy_assessment": None, "inspection_pass": None,
              "layout_sources": SOURCES, "limits": LIMITS}
    if data[:2] == b"\x7F\x01":
        if len(data) != 3:
            raise ValueError("Malformed Service 01 negative response")
        return {**common, "status": "negative_response", "negative_response_code": f"{data[2]:02X}"}
    if len(data) != 6 or data[0] != 0x41:
        raise ValueError("Expected 41, PID and exactly four data bytes")
    pid = data[1]
    validate_pid(pid)
    if requested_pid is not None and pid != requested_pid:
        raise ValueError("Service/PID does not match the request")
    result = {**common, "status": "positive_response", "pid": pid, "data_hex": data[2:].hex().upper()}
    if pid in BITMAP_PIDS:
        bitmap = int.from_bytes(data[2:], "big")
        advertised = set(decode.supported_pids(pid, data[2:]))
        reported = [{"pid": f"{pid + offset:02X}", "advertised": f"{pid + offset:02X}" in advertised}
                    for offset in range(1, min(32, 255 - pid) + 1)]
        return {**result, "kind": "supported_pid_bitmap", "reported_pids": reported,
                "advertised_pids": [p["pid"] for p in reported if p["advertised"]],
                "next_bitmap_pid": f"{pid + 32:02X}" if pid < 0xE0 and bitmap & 1 else None,
                "terminal_reserved_bit_set": pid == 0xE0 and bool(bitmap & 1)}
    a, b, c, d = data[2:]
    compression = bool(b & 8)
    monitors = []
    def monitor(name, support, incomplete, location):
        return {"name": name, "bit_location": location, "support_bit": bool(support),
                "incomplete_bit": bool(incomplete),
                "supported": bool(support) if name else None,
                "complete": not bool(incomplete) if name and support else None,
                "status": ("uninterpreted_bit_position" if name is None else
                           "not_supported" if not support else "incomplete" if incomplete else "complete"),
                "unsupported_incomplete_bit_set": bool(name and not support and incomplete)}
    for bit, name in enumerate(BASE):
        monitors.append(monitor(name, b & (1 << bit), b & (1 << (bit + 4)), f"B{bit}/B{bit + 4}"))
    for bit, name in enumerate(COMPRESSION if compression else SPARK):
        monitors.append(monitor(name, c & (1 << bit), d & (1 << bit), f"C{bit}/D{bit}"))
    return {**result, "kind": "monitor_status_since_DTCs_cleared", "MIL_commanded_on": bool(a & 128),
            "reported_emissions_DTC_count": a & 127,
            "monitor_layout": "compression_ignition" if compression else "spark_ignition",
            "reserved_B7_set": bool(b & 128), "monitors": monitors,
            "supported_incomplete_monitors": [m["name"] for m in monitors if m["status"] == "incomplete"],
            "uninterpreted_set_positions": [m["bit_location"] for m in monitors
                                            if m["name"] is None and (m["support_bit"] or m["incomplete_bit"])]}


def annotate(capture, request):
    """Add optional interpretations, retaining each malformed/negative reply."""
    raw = elm.request_bytes(request)
    if raw[0] != 1 or raw[1] not in PIDS:
        return capture
    for message in capture["messages"]:
        message["standard_observation"] = None
        if message.get("status") != "does_not_match_request":
            try:
                message["standard_observation"] = decode_payload(message["payload"], raw[1])
            except ValueError as error:
                message["standard_decode_issue"] = str(error)
    return capture


def decode_input(protocol, payload=None, text=None, requested_pid=None, receive_extension=None):
    if type(protocol) is not int or not 1 <= protocol <= 9:
        raise ValueError("Expected classic ELM protocol 1..9")
    validate_pid(requested_pid)
    if (payload is None) == (text is None):
        raise ValueError("Supply exactly one of payload or ATH1 ELM text")
    if payload is not None:
        if receive_extension is not None:
            raise ValueError("Address extension applies only to ELM text")
        return decode_payload(payload, requested_pid)
    if requested_pid is None:
        raise ValueError("ELM text requires the explicitly requested PID")
    capture = elm.parse_response(text, protocol, f"01{requested_pid:02X}", receive_extension)
    return {"capture": annotate(capture, f"01{requested_pid:02X}"), "limits": LIMITS}


def retained_profile(root, owner, capture_id, protocol, ecu, receive_extension=None):
    """Audit one selected ECU's observations; never union different ECUs/routes."""
    from . import captures
    if type(protocol) is not int or not 1 <= protocol <= 9:
        raise ValueError("Expected classic ELM protocol 1..9")
    width = elm.CAN_PROTOCOLS.get(protocol, 6)
    if not isinstance(ecu, str) or not re.fullmatch(r"[0-9A-F]{" + str(width) + "}", ecu):
        raise ValueError("Expected an uppercase complete response address for this protocol")
    if protocol in elm.CAN_PROTOCOLS and int(ecu, 16) > (0x7FF if width == 3 else 0x1FFFFFFF):
        raise ValueError("Selected CAN response address exceeds the protocol range")
    if receive_extension is not None and (protocol not in elm.CAN_PROTOCOLS or type(receive_extension) is not int or not 0 <= receive_extension <= 255):
        raise ValueError("Invalid receive extension")
    summary, events = captures.load(root, capture_id, owner)
    routes, absent, incomplete, count = {}, [], [], 0
    for event in events:
        obs = event["observation"]
        request = elm.request_bytes(event["request_hex"])
        if (obs["protocol"] != protocol or obs.get("receive_extension") != receive_extension
                or request[0] != 1 or request[1] not in PIDS):
            continue
        route = {k: obs.get(k) for k in ("transmit_id", "receive_id", "receive_extension")}
        matching = [(i, m) for i, m in enumerate(event["capture"]["messages"]) if m["ecu"] == ecu]
        partial = [m for m in event["capture"]["incomplete"] if m["ecu"] == ecu]
        incomplete.extend({"event_index": event["index"], **m} for m in partial)
        key = tuple(route.values())
        group = routes.setdefault(key, {"route": route, "observations": [], "bitmap_attempts": []})
        if request[1] in BITMAP_PIDS:
            group["bitmap_attempts"].append({"event_index": event["index"], "pid": request[1],
                                             "reply_count": len(matching), "incomplete_count": len(partial)})
        if not matching:
            absent.append({"event_index": event["index"], "request": event["request_hex"], "route": route,
                           "adapter_messages": event["capture"]["adapter_messages"]})
            continue
        for index, message in matching:
            count += 1
            if count > 256:
                raise ValueError("Selected ECU exceeds 256 replies; split the source bundle for this audit")
            item = {"event_index": event["index"], "message_index": index,
                    "observed_at": obs["observed_at"], "requested_pid": request[1],
                    "status": message["status"], "payload": message["payload"], "decoded": None}
            if message["status"] != "does_not_match_request":
                try:
                    item["decoded"] = decode_payload(message["payload"], request[1])
                    # Common source/limit fields appear once in the envelope.
                    for field in ("layout_sources", "limits"):
                        item["decoded"].pop(field)
                except ValueError as error:
                    item["decode_issue"] = str(error)
            group["observations"].append(item)
    for group in routes.values():
        blocks = defaultdict(list)
        for obs in group["observations"]:
            if obs["requested_pid"] in BITMAP_PIDS:
                blocks[obs["requested_pid"]].append(obs)
        advertised, not_advertised, last_event, pid = [], [], -1, 0
        while True:
            attempts = [a for a in group["bitmap_attempts"] if a["pid"] == pid]
            if len(attempts) != 1:
                status = "missing_bitmap_observation" if not attempts else "multiple_bitmap_requests_no_selection"
                break
            if attempts[0]["incomplete_count"]:
                status = "incomplete_bitmap_reply"
                break
            candidates = blocks[pid]
            if len(candidates) != 1:
                status = "no_selected_ECU_bitmap_reply" if not candidates else "multiple_bitmap_replies_no_selection"
                break
            item = candidates[0]
            decoded = item["decoded"]
            if not decoded or decoded["status"] != "positive_response":
                status = "bitmap_reply_not_decodable_positive"
                break
            if item["event_index"] <= last_event:
                status = "bitmap_observations_out_of_chain_order"
                break
            last_event = item["event_index"]
            for value in decoded["reported_pids"]:
                (advertised if value["advertised"] else not_advertised).append(value["pid"])
            if decoded["next_bitmap_pid"] is None:
                status = "terminal_reserved_bit_set" if decoded["terminal_reserved_bit_set"] else "reported_chain_end_reached"
                break
            pid = int(decoded["next_bitmap_pid"], 16)
        group["support_chain"] = {"status": status, "advertised_pids": advertised,
                                  "not_advertised_pids_in_observed_chain": not_advertised,
                                  "stopped_at_bitmap_pid": f"{pid:02X}",
                                  "meaning": "One supplied capture, same protocol/address/declared route only; no authenticated ECU or session identity. Unobserved ranges remain unknown."}
    result = {"capture_id": capture_id, "raw_integrity_verified": True, "vehicle_claim": summary["vehicle_claim"],
              "origin": summary["origin"], "protocol": protocol, "ecu": ecu, "receive_extension": receive_extension,
              "routes": list(routes.values()), "events_without_selected_ECU_reply": absent, "incomplete": incomplete,
              "timestamps_nondecreasing_in_capture_order": summary["timestamps_nondecreasing_in_capture_order"],
              "layout_sources": SOURCES, "vehicle_verified": False, "catalog_ready": False, "limits": LIMITS}
    if len(json.dumps(result).encode()) > 512 * 1024:
        raise ValueError("Standard profile exceeds 512 KiB; split the source bundle")
    return result
