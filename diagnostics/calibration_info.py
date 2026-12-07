"""Bounded CAN Mode 09 calibration ID/CVN observations, without ECU writes."""
from collections import defaultdict
import re

from . import elm

LAYOUT_SOURCE = {
    "url": "https://github.com/secdev/scapy/blob/9192d1460fdf2770526394e3f26d2ea1e26f7409/scapy/contrib/automotive/obd/iid/iids.py#L118",
    "sha256": "2ae05d61195ef2dfabc9abdd60649abcbea0707123b325cef6498e1cfbbe66af",
    "scope": "OBD_IID04/06 count and fixed-width field declarations only; no source scanner/code execution",
    "license": "GPL-2.0-only; see NOTICE-CAN-Monitor-Sources.txt for upstream attribution",
}


def _validate(protocol, requested_pid):
    if type(protocol) is not int or protocol not in elm.CAN_PROTOCOLS:
        raise ValueError("Calibration information decoder requires CAN protocol 6..9; legacy sequencing is separate")
    if requested_pid is not None and (type(requested_pid) is not int or requested_pid not in (4, 6)):
        raise ValueError("Expected requested PID 4 or 6")


def decode_payload(payload, protocol, requested_pid=None):
    _validate(protocol, requested_pid)
    if not isinstance(payload, str) or not re.fullmatch(r"(?:[0-9A-Fa-f]{2}){1,4095}", payload):
        raise ValueError("Expected one complete application payload as bounded hex, without headers/PCI")
    data = bytes.fromhex(payload)
    if data[:2] == b"\x7F\x09":
        if len(data) != 3:
            raise ValueError("Malformed Mode 09 negative response")
        return {"status": "negative_response", "negative_response_code": f"{data[2]:02X}", "records": [],
                "vehicle_verified": False, "software_authenticity_established": False}
    if len(data) < 3 or data[0] != 0x49 or data[1] not in (4, 6) or (requested_pid is not None and data[1] != requested_pid):
        raise ValueError("Mode 09 service/PID does not match the decoder/request")
    pid, count = data[1:3]
    width = 16 if pid == 4 else 4
    if len(data) != 3 + count * width:
        raise ValueError("Mode 09 record count/length disagrees; no partial tail is accepted")
    records, duplicates = [], defaultdict(list)
    for index in range(count):
        raw = data[3 + index * width:3 + (index + 1) * width]
        item = {"index": index, "raw_hex": raw.hex().upper()}
        if pid == 4:
            text = raw.rstrip(b"\x00")
            valid = bool(text) and all(0x20 <= b <= 0x7E for b in text)
            item.update(calibration_id=text.decode("ascii") if valid else None,
                        trailing_NUL_padding_bytes=len(raw) - len(text),
                        text_issue=None if valid else "empty_or_nonprintable_identifier_preserved_raw")
        else:
            item.update(calibration_verification_number_hex=raw.hex().upper())
        records.append(item)
        duplicates[raw.hex()].append(index)
    return {"status": "positive_response", "pid": pid, "reported_count": count, "records": records,
            "layout_source": dict(LAYOUT_SOURCE),
            "duplicate_raw_record_indices": [v for v in duplicates.values() if len(v) > 1],
            "vehicle_verified": False, "software_authenticity_established": False,
            "limits": "CAN count-plus-fixed-width source layout only. CALID raw bytes, order, case and spaces are retained; only trailing NUL padding is excluded from display text. Unknown text remains raw. CVNs are opaque four-byte values, not authenticity verdicts. No CALID/CVN pairing across responses or ECUs is inferred."}


def decode_input(protocol, payload=None, text=None, requested_pid=None, receive_extension=None):
    if (payload is None) == (text is None):
        raise ValueError("Supply exactly one of payload or ELM text")
    # Validate protocol/PID even for empty/no-data captures.
    _validate(protocol, requested_pid)
    if payload is not None:
        if receive_extension is not None:
            raise ValueError("Address extension applies only to ELM text")
        return decode_payload(payload, protocol, requested_pid)
    capture = elm.parse_response(text, protocol, f"09{requested_pid:02X}" if requested_pid is not None else None, receive_extension)
    for message in capture["messages"]:
        if message.get("status") == "does_not_match_request":
            message["calibration_information"] = None
        else:
            message["calibration_information"] = decode_payload(message["payload"], protocol, requested_pid)
    return {"capture": capture, "vehicle_verified": False, "software_authenticity_established": False,
            "limits": "Supplied ATH1 captures only. ECUs, duplicate replies and incomplete streams remain separate; no selected vehicle identity or CALID/CVN pairing is inferred. No connection is opened."}
